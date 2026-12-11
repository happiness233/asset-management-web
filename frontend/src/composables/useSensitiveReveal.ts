import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { revealSensitive } from '@/api'
import { featureLock } from '@/utils/features'
import { withReadOnly } from '@/utils/readonly'

/**
 * 后台查看完整敏感信息（手机号 / 身份证号）的统一逻辑。
 *
 * 权限分级：
 *  - **超级管理员**：权限已足够，三个详情页抽屉打开即直接可见完整值，无需确认也无需点击。
 *  - 运营管理员：默认脱敏，点「查看完整」并确认一次。
 *  - 两者都会由 revealSensitive 写一条 REVEAL 操作日志（含操作人、对象、时间）。
 *
 * 注意：「写审计日志」≠「再鉴权」。前者是合规留痕，不该拦住超管；
 * 服务端仍按 token 做鉴权，前端确认框只是二次提醒（见 docs/06）。
 */
export function useSensitiveReveal() {
  const userStore = useUserStore()
  const revealed = ref<Record<string, string>>({})
  const isSuperAdmin = computed(() => userStore.isSuperAdmin)

  /**
   * 功能开关：`ADMIN_REVEAL` 被停用时，查看完整手机号/身份证的按钮要锁住。
   *
   * 它是「敏感读」——接口是 GET，所以只读模式对它无效（服务端按 OFF 处理）。
   * 这里必须用 `write: false`：按"读动作"调用，避免被 READONLY 误判成锁定。
   *
   * 账号级只读是另一道：`withReadOnly` 把 read_only=1 的账号也锁住，
   * 与服务端 FeatureSwitchInterceptor 对只读账号直接 403 的口径一致。
   */
  const revealLock = computed(() => withReadOnly(featureLock('ADMIN_REVEAL', { write: false })))

  const keyOf = (accountId: number, field: 'phone' | 'idCard') => `${accountId}:${field}`
  const valueOf = (accountId: number, field: 'phone' | 'idCard') =>
    revealed.value[keyOf(accountId, field)] || ''

  function reset() {
    revealed.value = {}
  }

  /** 超管免确认；其余角色确认一次。返回 false 表示用户取消 */
  async function confirmIfNeeded(label: string): Promise<boolean> {
    if (userStore.isSuperAdmin) return true
    try {
      await ElMessageBox.confirm(
        `查看完整${label}会记录到操作日志（含操作人与时间）。请确认因业务需要查看。`,
        '敏感信息查看确认',
        { type: 'warning', confirmButtonText: '确认查看' }
      )
      return true
    } catch {
      return false
    }
  }

  /** @returns 完整值；用户取消确认时返回空串 */
  async function reveal(
    accountId: number,
    field: 'phone' | 'idCard',
    label: string
  ): Promise<string> {
    const k = keyOf(accountId, field)
    if (revealed.value[k]) return revealed.value[k]
    if (revealLock.value.locked) {
      ElMessage.warning(revealLock.value.shortTip)
      return ''
    }
    if (!(await confirmIfNeeded(label))) return ''

    const value = await revealSensitive(accountId, field)
    revealed.value = { ...revealed.value, [k]: value }
    return value
  }

  /**
   * 单对象详情视图（审核中心 / 用户管理 / 企业管理抽屉）：
   * 超管打开抽屉即展示完整值，不再要求点「查看完整」；每个字段各写一条 REVEAL 日志。
   * 运营管理员不做自动展开，仍走「脱敏 → 点击查看 → 确认」。
   *
   * 多对象列表（线索表格、标的线索详情）不调用此方法：
   * 一次铺开 N 个人的完整手机号既无必要，也会把审计日志刷屏。
   */
  async function autoRevealForSuper(
    accountId: number,
    fields: ('phone' | 'idCard')[]
  ) {
    if (!userStore.isSuperAdmin || !accountId) return
    // 功能停用时不要自动去调接口：会连吃 423，把抽屉搞成一片报错
    if (revealLock.value.locked) return
    for (const field of fields) {
      await reveal(accountId, field, field === 'phone' ? '手机号' : '身份证号')
    }
  }

  return { isSuperAdmin, valueOf, reset, reveal, confirmIfNeeded, autoRevealForSuper, revealLock }
}
