/**
 * 账号级只读（sys_user.read_only = 1）在前端的统一口径。
 *
 * 为什么单独一个文件：
 *   - 服务端已拦两道（写操作 403 / 敏感读 403），前端只是「别让人白点一次」；
 *   - 后台各页面的写按钮原本挂在**功能开关锁**（featureLock）上，这里提供一个包装，
 *     把「功能停用/维护中」与「账号只读」合并成同一个 locked 语义，页面不用写两份判断。
 *
 * 用法一（有功能开关锁的按钮）：
 *   const editLock = computed(() => withReadOnly(featureLock('ADMIN_LISTING_EDIT')))
 *   <el-button :disabled="editLock.locked" :title="editLock.shortTip">
 *
 * 用法二（纯写操作，没有对应开关）：
 *   const ro = useReadOnly()   // ro.disabled / ro.tip
 *   <el-button :disabled="ro.disabled" :title="ro.tip">
 */
import { computed, reactive } from 'vue'
import { useUserStore } from '@/stores/user'
import type { FeatureLock } from '@/utils/features'

/** 只读账号点写操作时给出的统一文案（与服务端 403 提示保持一致） */
export const READONLY_TIP = '当前账号为只读权限，不能执行该操作'

/**
 * 把只读合并进功能开关锁。
 * 注意：只影响 `locked` 与 `shortTip`，其余字段（state/reason/eta/bannerTip）保持原样，
 * 页面上的「维护中」横幅仍按真实开关状态展示，不会被只读改写。
 */
export function withReadOnly(lock: FeatureLock): FeatureLock {
  if (!useUserStore().isReadOnly) return lock
  return {
    ...lock,
    locked: true,
    shortTip: lock.locked ? lock.shortTip : READONLY_TIP
  }
}

/** 只读状态 + 按钮禁用/提示，一次取好（用于没有功能开关锁的写按钮）
 *
 * 用 reactive 包一层：`ro.disabled` 在模板与脚本里都直接是 boolean，
 * 不需要写 `ro.disabled.value`（普通对象里的 ref 在模板中不会自动解包）。
 */
export function useReadOnly() {
  const isReadOnly = computed(() => useUserStore().isReadOnly)
  return reactive({
    isReadOnly,
    disabled: computed(() => isReadOnly.value),
    tip: computed(() => (isReadOnly.value ? READONLY_TIP : ''))
  })
}
