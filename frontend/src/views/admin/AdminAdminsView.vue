<script setup lang="ts">
/**
 * 系统管理 → 管理员
 *
 * 三级角色：SYSTEM 系统管理员 > SUPER 超级管理员 > ADMIN 运营管理员
 *   · SYSTEM：账号治理唯一最高层，可管理 SUPER / ADMIN；账号本身受保护
 *   · SUPER ：业务最高权限，只能管理 ADMIN，不能新增或变更同级 SUPER
 *   · ADMIN ：仅使用业务功能，不能进入本页
 *
 * 权限治理（docs/06 §9.7）：
 *   · 会话以 token → 服务端会话表为准（api 的 actingAdmin），不信任前端传入角色
 *   · 模块级细粒度授权 + 临时授权到期回收 + 只读账号 + 数据范围（负责区域）
 *   · 停用/删除超管、重置他人密码走「双人复核 + MFA」；SYSTEM 可重置自己的密码
 *   · 权限变更通知本人与其他高级管理员；提供权限体检（孤儿账号 / 长期未登录）
 *   · 离线恢复码：SYSTEM 被锁死时由另一名高级管理员配合恢复
 */
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAdmins, createAdmin, updateAdmin, toggleAdmin, resetAdminPassword, deleteAdmin,
  requestApproval, fetchApprovals,
  needsDualApproval, getSecurityPolicy, updateSecurityPolicy,
  passwordPolicyError, generateRecoveryCode, fetchAdminHealth,
  fetchSecurityPolicy,
  fetchMfaStatus, startMfaBind, bindMfa, unbindMfa, regenerateMfaRecovery,
  fetchMfaDevices, trustMfaDevice, revokeMfaDevice, revokeAllMfaDevices,
  type TrustedDeviceVO,
  fetchAdminSessions, revokeAdminSession, revokeOtherSessions, type AdminSessionRow,
  forceDisableQuota, forceDisableAdmin, fetchForceDisableQuota, changePassword,
  REGION_LABELS, PERMISSION_LABELS, ADMIN_PERMISSIONS,
  type AccountRow, type AdminRole, type AdminPermission, type Region,
  type SensitiveAction, type SecurityPolicy, type AdminHealthItem
} from '@/api'
import { useUserStore } from '@/stores/user'
import { setMfaDeviceToken, clearMfaDeviceToken, isMfaDeviceTrusted, deviceLabel } from '@/utils/mfa-device'
import PageHeader from '@/components/PageHeader.vue'
import { qrDataUrl } from '@/utils/qr'
import EmptyState from '@/components/EmptyState.vue'

/** el-table 的行类型是 DefaultRow，这里收窄成 AccountRow */
function asRow(row: unknown): AccountRow {
  return row as AccountRow
}

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const loading = ref(true)
const rows = ref<AccountRow[]>([])

async function load() {
  loading.value = true
  try {
    // 进入本页先同步一次策略：管理员可能在别的设备改过阈值，页面判定要跟服务端一致
    await fetchSecurityPolicy().catch(() => { /* 读不到就先用缓存 */ })
    rows.value = await fetchAdmins()
    await refreshApprovalCount()
    await refreshQuota()
  } finally {
    loading.value = false
  }
}

// ---------------- 新增 / 编辑 ----------------
const formVisible = ref(false)
const editing = ref<AccountRow | null>(null)
const saving = ref(false)
const form = ref({
  username: '',
  nickname: '',
  phone: '',
  password: '',
  adminRole: 'ADMIN' as AdminRole
})

const ROLE_META: Record<AdminRole, { label: string; type: string; desc: string }> = {
  SYSTEM: { label: '系统管理员', type: 'danger', desc: '账号治理与审计的唯一最高层，可管理超级管理员；账号受保护' },
  SUPER: { label: '超级管理员', type: 'warning', desc: '业务最高权限，只能管理运营管理员，不能变更同级超管' },
  ADMIN: { label: '运营管理员', type: 'info', desc: '按模块授权使用业务功能（审核、资产、线索等）' }
}

/** 当前登录者能否管理这一行：同级互斥 + 自我保护 + SYSTEM 账号受保护 */
function canManage(input: unknown): boolean {
  const row = asRow(input)
  const meRole = userStore.user?.adminRole
  if (meRole !== 'SUPER' && meRole !== 'SYSTEM') return false
  // 系统管理员账号：他人不可变更；本人可维护自己的资料与密码
  if (row.adminRole === 'SYSTEM') return row.id === userStore.user?.id
  if (row.id === userStore.user?.id) return false
  if (row.adminRole === 'SUPER' && meRole !== 'SYSTEM') return false
  return true
}

/** 能否停用 / 删除：系统管理员账号与自己都不允许 */
function canDisable(input: unknown): boolean {
  const row = asRow(input)
  if (!canManage(row)) return false
  if (row.adminRole === 'SYSTEM') return false
  return row.id !== userStore.user?.id
}

/**
 * 模块权限配置：SYSTEM / SUPER 都可调整**运营管理员**的权限。
 * 以前只放给 SYSTEM，超级管理员明明分管运营管理员却改不了权限；
 * 服务端同样放开（但 SUPER 不能把「管理员治理」授予别人）。
 */
/**
 * 能否给这一行分配权限。
 *
 * 原来只判断 `isSuperAdmin`，结果**系统管理员反而看不到「权限」按钮**——
 * 而后端是允许 SYSTEM 管 SUPER / ADMIN 的（`assertCanManage`），
 * 等于最高层级的账号在界面上少了一条腿。这里按层级对齐：
 * SYSTEM 可配 SUPER / ADMIN（但不能改自己的层级别名），SUPER 只能配 ADMIN。
 */
function canConfigPermission(input: unknown): boolean {
  const row = asRow(input)
  if (!canManage(row)) return false
  if (userStore.isSystemAdmin) return row.adminRole !== 'SYSTEM'
  return userStore.isSuperAdmin && row.adminRole === 'ADMIN'
}

/** 系统管理员编辑自己：层级只读，不能改 */
const editingSystemSelf = computed(() => editing.value?.adminRole === 'SYSTEM')

/** 可授予的层级：SYSTEM 可创建 SUPER/ADMIN，SUPER 只能创建 ADMIN */
const roleOptions = computed(() => {
  const keys: AdminRole[] = userStore.isSystemAdmin ? ['SUPER', 'ADMIN'] : ['ADMIN']
  if (editingSystemSelf.value) keys.unshift('SYSTEM')
  return keys.map((k) => ({ value: k, label: ROLE_META[k].label, desc: ROLE_META[k].desc }))
})

function openCreate() {
  editing.value = null
  form.value = { username: '', nickname: '', phone: '', password: '', adminRole: 'ADMIN' }
  formVisible.value = true
}

function openEdit(row: AccountRow) {
  if (getSecurityPolicy().mfaForSensitive && !mfaBound.value) {
    openMfaWithNotice('修改管理员信息与权限需要动态口令。请先绑定，绑定后回到这里重试。')
    return
  }
  formMfa.value = ''
  refreshDeviceTrusted()
  editing.value = row
  form.value = {
    username: row.username,
    nickname: row.displayName,
    phone: row.phone || '',
    password: '',
    adminRole: (row.adminRole as AdminRole) || 'ADMIN'
  }
  formVisible.value = true
}

async function onSave() {
  const needMfa = getSecurityPolicy().mfaForSensitive
  if (editing.value && needMfa && !deviceTrusted.value && !formMfa.value.trim()) {
    ElMessage.warning('请输入动态口令（或备用恢复码）')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await updateAdmin(editing.value.id, {
        nickname: form.value.nickname,
        phone: form.value.phone,
        adminRole: form.value.adminRole,
        mfaCode: formMfa.value.trim() || undefined
      })
      // 改的是自己的资料时，顶栏显示名要立刻同步
      if (editing.value.id === userStore.user?.id) {
        userStore.patchUser({ nickname: form.value.nickname, phone: form.value.phone })
      }
      ElMessage.success('已保存')
    } else {
      await createAdmin({
        username: form.value.username,
        nickname: form.value.nickname,
        phone: form.value.phone,
        password: form.value.password,
        adminRole: form.value.adminRole
      })
      ElMessage.success('已新增管理员')
    }
    formVisible.value = false
    await load()
  } catch (e) {
    if (!handleTrustRejected(e)) ElMessage.error((e as Error).message || '保存失败')
  } finally {
    saving.value = false
  }
}

// ---------------- 权限与数据范围 ----------------
const permVisible = ref(false)
const permTarget = ref<AccountRow | null>(null)
const permSaving = ref(false)
const permForm = ref<AdminPermission[]>([])
const permReadOnly = ref(false)
const permExpire = ref('')
const permRegions = ref<Region[]>([])
/** 超管不能授予「管理员治理」：勾了也会被服务端剥掉，不如界面上就不给 */
const allPermissions = computed(() =>
  userStore.isSystemAdmin
    ? ADMIN_PERMISSIONS
    : ADMIN_PERMISSIONS.filter((p) => p.key !== 'ADMIN')
)

function openPermission(row: AccountRow) {
  if (getSecurityPolicy().mfaForSensitive && !mfaBound.value) {
    openMfaWithNotice('调整模块权限与数据范围需要动态口令。请先绑定，绑定后回到这里重试。')
    return
  }
  permMfa.value = ''
  refreshDeviceTrusted()
  permTarget.value = row
  permForm.value = [...(row.permissionsInEffect || [])]
    .filter((p) => userStore.isSystemAdmin || p !== 'ADMIN')
  permReadOnly.value = !!row.readOnly
  permExpire.value = (row.permissionExpireAt || '').slice(0, 10)
  permRegions.value = [...(row.scopeRegions || [])]
  permVisible.value = true
}

function toggleAllPermissions(checked: boolean) {
  permForm.value = checked ? allPermissions.value.map((p) => p.key) : []
}

async function onSavePermission() {
  if (!permTarget.value) return
  if (getSecurityPolicy().mfaForSensitive && !deviceTrusted.value && !permMfa.value.trim()) {
    ElMessage.warning('请输入动态口令（或备用恢复码）')
    return
  }
  permSaving.value = true
  try {
    await updateAdmin(permTarget.value.id, {
      permissions: permForm.value,
      readOnly: permReadOnly.value,
      permissionExpireAt: permExpire.value,
      scopeRegions: permRegions.value,
      mfaCode: permMfa.value.trim() || undefined
    })
    ElMessage.success('权限已保存，变更已通知本人')
    permVisible.value = false
    await load()
  } catch (e) {
    if (!handleTrustRejected(e)) ElMessage.error((e as Error).message || '保存失败')
  } finally {
    permSaving.value = false
  }
}

const regionOptions = Object.entries(REGION_LABELS).map(([value, label]) => ({ value, label }))

/** 表格里显示的权限摘要 */
function permissionTags(row: AccountRow): string[] {
  if (row.adminRole === 'SYSTEM' || row.adminRole === 'SUPER') return ['全部模块']
  if (row.permissionExpired) return []
  return (row.permissionsInEffect || []).map((p) => PERMISSION_LABELS[p])
}

function scopeText(row: AccountRow): string {
  if (!row.scopeRegions?.length) return '全部区域'
  return row.scopeRegions.map((r) => REGION_LABELS[r]).join('、')
}

// ---------------- 重置密码 ----------------
const resetVisible = ref(false)
const resetTarget = ref<AccountRow | null>(null)
const resetPassword = ref('')
const resetMfa = ref('')
const resetNeedsApproval = ref(false)
/** 编辑资料 / 权限变更的动态口令（与重置密码、复核各自独立，避免串用） */
const formMfa = ref('')
const permMfa = ref('')

function openReset(row: AccountRow) {
  // 双人复核路径的口令在复核弹窗里填，这里只拦"直接重置"
  const needsMfa = getSecurityPolicy().mfaForSensitive && !needsDualApproval('RESET_ADMIN_PWD', row)
  if (needsMfa && !mfaBound.value) {
    openMfaWithNotice('重置他人密码需要动态口令。请先绑定，绑定后回到这里重试。')
    return
  }
  resetTarget.value = row
  resetPassword.value = ''
  resetMfa.value = ''
  refreshDeviceTrusted()
  resetNeedsApproval.value = row.id !== userStore.user?.id
    && needsDualApproval('RESET_ADMIN_PWD', row)
  resetVisible.value = true
}

async function submitReset() {
  if (!resetTarget.value) return
  const pwdErr = passwordPolicyError(resetPassword.value)
  if (pwdErr) {
    ElMessage.error(pwdErr)
    return
  }
  if (getSecurityPolicy().mfaForSensitive && !resetNeedsApproval.value
    && !deviceTrusted.value && !resetMfa.value.trim()) {
    ElMessage.warning('请输入动态口令（或备用恢复码）')
    return
  }
  if (resetNeedsApproval.value) {
    // 双人复核：先把新密码放进复核单，由另一名高级管理员批准后执行
    const target = resetTarget.value
    resetVisible.value = false
    openApproval('RESET_ADMIN_PWD', target, `重置 @${target.username} 的登录密码`, {
      password: resetPassword.value
    })
    return
  }
  try {
    await resetAdminPassword(resetTarget.value.id, resetPassword.value, resetMfa.value)
    ElMessage.success('密码已重置')
    resetVisible.value = false
  } catch (e) {
    if (!handleTrustRejected(e)) ElMessage.error((e as Error).message || '操作失败')
  }
}

// ---------------- 停用 / 启用 / 删除（可能走复核） ----------------
const quota = ref(forceDisableQuota())
const toggleChoiceVisible = ref(false)
const toggleTarget = ref<AccountRow | null>(null)

async function refreshQuota() {
  try {
    // 真实模式走服务端：次数存在审计表里，清缓存 / 换浏览器都刷不出来
    quota.value = await fetchForceDisableQuota()
  } catch {
    quota.value = forceDisableQuota()
  }
}

async function onToggle(row: AccountRow) {
  const disable = row.status !== 'DISABLED'
  if (!disable) {
    // 启用不敏感，直接确认
    try {
      await ElMessageBox.confirm('确认恢复该管理员的登录权限？', '启用管理员', {
        type: 'warning', confirmButtonText: '确认启用'
      })
      await toggleAdmin(row.id, true, userStore.user?.id)
      ElMessage.success('已启用')
      await load()
    } catch (e) {
      if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
    }
    return
  }
  // 停用：SYSTEM 免复核直接执行；SUPER 可选用每日强制额度或提交复核
  if (userStore.isSystemAdmin) {
    try {
      await ElMessageBox.confirm(
        '系统管理员停用将直接生效，只记录审计日志。确认停用？',
        '停用管理员',
        { type: 'warning', confirmButtonText: '确认停用' }
      )
      await toggleAdmin(row.id, false, userStore.user?.id)
      ElMessage.success('已停用，操作已记入审计日志')
      await load()
    } catch (e) {
      if (e !== 'cancel') ElMessage.error((e as Error).message || '操作失败')
    }
    return
  }
  toggleTarget.value = row
  toggleChoiceVisible.value = true
}

async function onForceDisable() {
  if (!toggleTarget.value) return
  try {
    const res = await forceDisableAdmin(toggleTarget.value.id, userStore.user?.id)
    ElMessage.success(`已强制停用，今日剩余额度 ${res.remaining} 次`)
    toggleChoiceVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '强制停用失败')
  }
}

function submitToggleApproval() {
  if (!toggleTarget.value) return
  const target = toggleTarget.value
  toggleChoiceVisible.value = false
  openApproval('TOGGLE_ADMIN', target, `停用管理员 @${target.username}`, { enabled: false })
}

async function onDelete(row: AccountRow) {
  if (needsDualApproval('DELETE_ADMIN', row)) {
    openApproval('DELETE_ADMIN', row, `删除管理员 @${row.username}`, {})
    return
  }
  // 策略要求动态口令时，没绑定直接打开绑定窗口——与重置密码/编辑/权限保持一致，
  // 不要出现"有的入口弹窗、有的入口只飘一条提示"
  const needMfa = getSecurityPolicy().mfaForSensitive
  if (needMfa && !mfaBound.value) {
    openMfaWithNotice('删除管理员需要动态口令。请先绑定，绑定后回到这里重试。')
    return
  }
  try {
    let mfaCode: string | undefined
    refreshDeviceTrusted()
    if (needMfa && !deviceTrusted.value) {
      const { value } = await ElMessageBox.prompt(
        `删除后该管理员将无法登录（操作日志保留可追溯）。请输入动态口令确认删除 @${row.username}。`,
        '删除管理员',
        {
          type: 'error',
          confirmButtonText: '确认删除',
          cancelButtonText: '取消',
          inputPlaceholder: '6 位动态口令 / XXXX-XXXX 恢复码',
          inputValidator: (v: string) => (!!v && v.trim().length >= 6) || '请输入动态口令或备用恢复码'
        }
      )
      mfaCode = value.trim()
    } else {
      // 已信任设备：只需确认，不必再输一次码（服务端会认设备令牌）
      if (needMfa) {
        await ElMessageBox.confirm(
          `删除后该管理员将无法登录（操作日志保留可追溯）。本机已信任，无需输入口令，确认删除 @${row.username}？`,
          '删除管理员',
          { type: 'error', confirmButtonText: '确认删除' }
        )
      }
      await ElMessageBox.confirm(
        '删除后该管理员将直接从列表中移除并无法登录（操作日志保留可追溯）。确认删除？',
        '删除管理员',
        { type: 'error', confirmButtonText: '确认删除' }
      )
    }
    await deleteAdmin(row.id, mfaCode, userStore.user?.id)
    ElMessage.success(needMfa ? '已删除（二次验证通过）' : '已删除')
    await load()
    void refreshMfaStatus()
  } catch (e) {
    if (e !== 'cancel' && !handleTrustRejected(e)) {
      ElMessage.error((e as Error).message || '删除失败')
    }
  }
}

// ---------------- 敏感操作复核 ----------------
const approvalTarget = ref<AccountRow | null>(null)
const approvalSaving = ref(false)
const approvalMfa = ref('')
const approvalDraft = ref<{
  action: SensitiveAction
  summary: string
  payload: { password?: string; enabled?: boolean }
} | null>(null)
const approvalDialogVisible = ref(false)

const approvalActionLabel = computed(() => {
  const a = approvalDraft.value?.action
  return a === 'DELETE_ADMIN' ? '删除管理员'
    : a === 'TOGGLE_ADMIN' ? '停用 / 启用管理员'
      : a === 'RESET_ADMIN_PWD' ? '重置管理员密码'
        : '敏感操作'
})

function openApproval(
  action: SensitiveAction,
  row: AccountRow,
  summary: string,
  payload: { password?: string; enabled?: boolean }
) {
  approvalTarget.value = row
  approvalDraft.value = { action, summary, payload }
  approvalMfa.value = ''
  refreshDeviceTrusted()
  approvalDialogVisible.value = true
}

async function submitApproval() {
  if (!approvalDraft.value || !approvalTarget.value) return
  if (getSecurityPolicy().mfaForSensitive && !deviceTrusted.value && !approvalMfa.value.trim()) {
    ElMessage.warning('请输入动态口令（或备用恢复码）')
    return
  }
  approvalSaving.value = true
  try {
    await requestApproval({
      action: approvalDraft.value.action,
      targetId: approvalTarget.value.id,
      targetName: `@${approvalTarget.value.username}`,
      summary: approvalDraft.value.summary,
      payload: approvalDraft.value.payload,
      mfaCode: approvalMfa.value
    })
    ElMessage.success('已提交复核，等待另一名高级管理员批准')
    approvalDialogVisible.value = false
    await refreshApprovalCount()
  } catch (e) {
    if (!handleTrustRejected(e)) ElMessage.error((e as Error).message || '提交失败')
  } finally {
    approvalSaving.value = false
  }
}

// ---- 复核队列：统一进「系统管理 → 敏感操作复核」页处理 ----
const approvalCount = ref(0)

async function refreshApprovalCount() {
  try {
    const list = await fetchApprovals()
    approvalCount.value = list.filter((r) => r.status === 'PENDING').length
  } catch {
    approvalCount.value = 0
  }
}

function openApprovals() {
  void router.push('/admin/approvals')
}

// ---------------- 权限体检 ----------------
const healthVisible = ref(false)
const healthRows = ref<AdminHealthItem[]>([])

async function openHealth() {
  healthVisible.value = true
  healthRows.value = await fetchAdminHealth()
}

// ---------------- 在线会话（服务端会话台账） ----------------
const sessionVisible = ref(false)
const sessionLoading = ref(false)
const sessionRows = ref<AdminSessionRow[]>([])

async function loadSessions() {
  sessionLoading.value = true
  try {
    sessionRows.value = await fetchAdminSessions()
  } catch (e) {
    ElMessage.error((e as Error).message || '加载在线会话失败')
  } finally {
    sessionLoading.value = false
  }
}

async function openSessions() {
  sessionVisible.value = true
  await loadSessions()
}

async function onRevokeSession(row: AdminSessionRow) {
  if (row.current) {
    ElMessage.warning('不能吊销当前正在使用的会话，请直接退出登录')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认让 @${row.username} 的这个登录立即失效？其他设备不受影响。`,
      '吊销会话', { type: 'warning', confirmButtonText: '确认吊销' }
    )
  } catch { return }
  try {
    await revokeAdminSession(row.id)
    ElMessage.success('会话已吊销，该设备的下一次请求会被要求重新登录')
    await loadSessions()
  } catch (e) {
    ElMessage.error((e as Error).message || '吊销失败')
  }
}

async function onRevokeOthers() {
  try {
    const n = await revokeOtherSessions()
    ElMessage.success(`已退出其他 ${n} 台设备`)
    await loadSessions()
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  }
}

// ---------------- 修改密码（管理员自助） ----------------
/**
 * 管理员也必须能自己改密码：密码轮换策略到期后服务端会拦掉写操作，
 * 如果只给用户端留入口，管理员会卡在「必须改密」和「没地方改」之间。
 * 强度校验读服务端策略（passwordPolicyError），与后端同一份阈值。
 */
const pwdVisible = ref(false)
const pwdSubmitting = ref(false)
const pwdForm = ref({ oldPassword: '', newPassword: '', confirmPassword: '' })

function openChangePwd() {
  pwdForm.value = { oldPassword: '', newPassword: '', confirmPassword: '' }
  pwdVisible.value = true
}

async function onSubmitPwd() {
  const f = pwdForm.value
  if (!f.oldPassword) {
    ElMessage.warning('请输入原密码')
    return
  }
  const err = passwordPolicyError(f.newPassword)
  if (err) {
    ElMessage.warning(err)
    return
  }
  if (f.newPassword !== f.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  pwdSubmitting.value = true
  try {
    await changePassword(userStore.user?.id ?? 0, f.oldPassword, f.newPassword)
    pwdVisible.value = false
    ElMessage.success('密码已修改，请用新密码重新登录')
    // 服务端 token_version +1，本机 token 已失效：主动清登录态，避免下一次请求莫名 401
    userStore.logout()
    router.push('/login')
  } catch (e) {
    ElMessage.error((e as Error).message || '修改失败')
  } finally {
    pwdSubmitting.value = false
  }
}

// ---------------- 我的动态口令（TOTP） ----------------
/**
 * 只有当前登录账号自己的口令，不能替别人绑：能重置他人口令等于绕开二次验证。
 * 绑定流程两步走——先生成密钥（此时还没生效），再输一次验证码证明客户端已正确录入。
 */
const mfaVisible = ref(false)
/** 打开绑定弹窗时的说明：解释"为什么突然让我绑定"，避免用户以为点错了 */
const mfaNotice = ref('')
const mfaLoading = ref(false)
const mfaBound = ref(false)
const mfaRequired = ref(false)
const mfaBoundAt = ref<string>()
const mfaSecret = ref('')
const mfaUri = ref('')
/** 密钥生成后立刻可扫：otpauth URI 编码成二维码，手机扫码比手抄 32 位密钥可靠得多 */
const mfaQr = computed(() => (mfaUri.value ? qrDataUrl(mfaUri.value) : ''))
const mfaCode = ref('')
const mfaSubmitting = ref(false)
/** 剩余恢复码数量（绑定后展示，用完提示重新生成） */
const recoveryRemaining = ref(0)
/** 刚签发的一次性恢复码：明文只出现这一次，关掉弹窗就再也看不到（与下面的「应急恢复码」不是一件事） */
const mfaRecoveryCodes = ref<string[]>([])
const mfaRecoveryVisible = ref(false)
/** 信任设备：策略给的天数 + 当前已信任的机器（v5.90） */
const trustedDeviceDays = ref(0)
const trustedDevices = ref<TrustedDeviceVO[]>([])
const trustedLoading = ref(false)
/**
 * 本机是否已信任设备。敏感操作弹窗据此把口令输入框锁掉——
 * 前端只是体验层，真正的放行仍然由服务端看 `X-Mfa-Device` 决定。
 */
const deviceTrusted = ref(false)
/** 已信任设备时口令输入框的占位文案（同时用于输入框与右侧说明） */
const TRUSTED_PLACEHOLDER = '已信任设备，当前无需输入'

/** 每次打开敏感操作弹窗时重新读一次：别的标签页可能刚撤销过 */
function refreshDeviceTrusted() {
  deviceTrusted.value = isMfaDeviceTrusted()
}

/**
 * 服务端拒绝二次验证时的兜底。
 *
 * 本地认为"已信任"、服务端却不认（过期、被撤销、账号不符）时，如果只弹一句
 * "请输入 6 位动态口令"，用户会盯着一个禁用的输入框不知道怎么办。
 * 这里清掉本地令牌、解锁输入框，并说明原因。
 */
function handleTrustRejected(e: unknown): boolean {
  if (!deviceTrusted.value) return false
  const msg = (e as Error)?.message || ''
  if (!/动态口令|恢复码|二次验证/.test(msg)) return false
  clearMfaDeviceToken()
  deviceTrusted.value = false
  ElMessage.warning('本机信任已失效（可能已过期或被撤销），请重新输入动态口令')
  return true
}
/** 本次信任要选多少天：只给 7/14/30 三档，且不能超过策略上限 */
const trustDays = ref(30)
const trustDayOptions = computed(() => {
  const max = trustedDeviceDays.value
  const presets = [7, 14, 30].filter((d) => d <= max)
  // 策略上限比 7 还小时，至少让用户能选到上限那一天
  return presets.length ? presets : (max > 0 ? [max] : [])
})

/**
 * 同步动态口令状态。
 *
 * <p>为什么要在进页面时就调：原来只有 `openMfa()` 里才拉状态，
 * 于是"未绑定"角标在点开弹窗前根本算不出来——`mfaRequired` 还是初始的 false，
 * 用户看到的是一个没有任何提示的按钮，点开才知道自己没绑。状态属于页面级信息，
 * 应该在挂载时就取回来；失败静默处理（角标不是关键路径，不该弹错误打断页面）。
 */
async function refreshMfaStatus(silent = true) {
  try {
    const st = await fetchMfaStatus()
    mfaBound.value = st.bound
    mfaRequired.value = st.required
    mfaBoundAt.value = st.boundAt
    recoveryRemaining.value = st.recoveryRemaining ?? 0
    trustedDeviceDays.value = st.trustedDeviceDays ?? 0
    // 默认选最大档，但不能超过策略上限
    if (trustedDeviceDays.value > 0) {
      trustDays.value = trustDayOptions.value[trustDayOptions.value.length - 1] ?? trustedDeviceDays.value
    }
    if (mfaBound.value && trustedDeviceDays.value > 0) await loadTrustedDevices()
  } catch (e) {
    if (!silent) ElMessage.error((e as Error).message || '加载动态口令状态失败')
  }
}

/** 需要口令但当前未绑定：直接打开绑定窗口，并说明"为什么突然让我绑定" */
function openMfaWithNotice(reason: string) {
  void openMfa(reason)
}

/**
 * @param notice 打开原因（从重置密码/编辑/权限入口跳过来时传）；工具栏直接打开则不传
 */
async function openMfa(notice = '') {
  mfaNotice.value = notice
  mfaVisible.value = true
  mfaSecret.value = ''
  mfaUri.value = ''
  mfaCode.value = ''
  mfaLoading.value = true
  try {
    await refreshMfaStatus(false)
  } finally {
    mfaLoading.value = false
  }
}

async function onStartMfa() {
  mfaSubmitting.value = true
  try {
    const secret = await startMfaBind()
    mfaSecret.value = secret.secret
    mfaUri.value = secret.otpauthUri
    ElMessage.success('密钥已生成，请在身份验证器中添加后输入 6 位口令完成绑定')
  } catch (e) {
    ElMessage.error((e as Error).message || '生成密钥失败')
  } finally {
    mfaSubmitting.value = false
  }
}

async function onBindMfa() {
  if (!/^\d{6}$/.test(mfaCode.value.trim())) {
    ElMessage.warning('请输入 6 位动态口令')
    return
  }
  mfaSubmitting.value = true
  try {
    const codes = await bindMfa(mfaCode.value.trim())
    mfaNotice.value = ''
    ElMessage.success('动态口令已绑定')
    await openMfa()
    if (codes.length) {
      mfaRecoveryCodes.value = codes
      mfaRecoveryVisible.value = true
    }
  } catch (e) {
    ElMessage.error((e as Error).message || '绑定失败')
  } finally {
    mfaSubmitting.value = false
  }
}

/** 拉取信任设备列表（失败静默：这是辅助信息，不该弹错打断） */
async function loadTrustedDevices() {
  trustedLoading.value = true
  try {
    trustedDevices.value = await fetchMfaDevices()
  } catch {
    trustedDevices.value = []
  } finally {
    trustedLoading.value = false
  }
}

/**
 * 信任当前设备：用输入框里的口令（或恢复码）证明手机在手上。
 * 令牌只在这一刻返回，立刻存本地并随请求头发给服务端。
 */
async function onTrustDevice() {
  const code = mfaCode.value.trim()
  if (!code) {
    ElMessage.warning('请先在「动态口令」输入框填写当前 6 位口令')
    return
  }
  mfaSubmitting.value = true
  try {
    const r = await trustMfaDevice(code, deviceLabel(), trustDays.value)
    setMfaDeviceToken(r.token, r.expiresAt)
    deviceTrusted.value = true
    mfaCode.value = ''
    ElMessage.success(`已信任当前设备 ${r.days} 天，期间敏感操作免输动态口令`)
    await loadTrustedDevices()
  } catch (e) {
    ElMessage.error((e as Error).message || '信任设备失败')
  } finally {
    mfaSubmitting.value = false
  }
}

async function onRevokeDevice(device: TrustedDeviceVO) {
  try {
    await ElMessageBox.confirm(
      `撤销后「${device.label || '该设备'}」下次敏感操作需要重新输入动态口令。确认撤销？`,
      '撤销信任设备',
      { type: 'warning', confirmButtonText: '撤销' }
    )
  } catch {
    return
  }
  try {
    await revokeMfaDevice(device.id)
    ElMessage.success('已撤销')
    await loadTrustedDevices()
  } catch (e) {
    ElMessage.error((e as Error).message || '撤销失败')
  }
}

async function onRevokeAllDevices() {
  try {
    await ElMessageBox.confirm('撤销后所有设备下次敏感操作都要重新验证。确认全部撤销？', '撤销全部信任设备', {
      type: 'warning', confirmButtonText: '全部撤销'
    })
  } catch {
    return
  }
  try {
    const n = await revokeAllMfaDevices()
    // 本机令牌也一起清掉：它很可能就是被撤销的其中之一
    clearMfaDeviceToken()
    deviceTrusted.value = false
    ElMessage.success(n > 0 ? `已撤销 ${n} 台设备` : '没有需要撤销的设备')
    await loadTrustedDevices()
  } catch (e) {
    ElMessage.error((e as Error).message || '撤销失败')
  }
}

async function onUnbindMfa() {
  if (!/^\d{6}$/.test(mfaCode.value.trim())) {
    ElMessage.warning('请输入当前 6 位动态口令后再解绑')
    return
  }
  mfaSubmitting.value = true
  try {
    await unbindMfa(mfaCode.value.trim())
    ElMessage.success('已解绑动态口令（恢复码与信任设备同时作废）')
    recoveryRemaining.value = 0
    clearMfaDeviceToken()
    deviceTrusted.value = false
    trustedDevices.value = []
    await openMfa()
  } catch (e) {
    ElMessage.error((e as Error).message || '解绑失败')
  } finally {
    mfaSubmitting.value = false
  }
}

/** 重新生成恢复码：需要当前口令，旧码立即作废 */
async function onRegenerateRecovery() {
  if (!mfaCode.value.trim()) {
    ElMessage.warning('请先输入当前 6 位动态口令')
    return
  }
  mfaSubmitting.value = true
  try {
    const codes = await regenerateMfaRecovery(mfaCode.value.trim())
    mfaRecoveryCodes.value = codes
    mfaRecoveryVisible.value = true
    await refreshMfaStatus()
  } catch (e) {
    ElMessage.error((e as Error).message || '生成恢复码失败')
  } finally {
    mfaSubmitting.value = false
  }
}

function copyRecoveryCodes() {
  const text = mfaRecoveryCodes.value.join('\n')
  navigator.clipboard?.writeText(text).then(
    () => ElMessage.success('恢复码已复制'),
    () => ElMessage.warning('复制失败，请手动选择')
  )
}

/** 下载成 txt：纸上抄 8 个码容易错，给个文件更稳 */
function downloadRecoveryCodes() {
  const header = [
    '资产处置平台 · 管理员动态口令备用恢复码',
    '每个码只能使用一次；用完后请在「我的动态口令」重新生成。',
    ''
  ].join('\n')
  const blob = new Blob([header + mfaRecoveryCodes.value.join('\n') + '\n'], { type: 'text/plain;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = 'asset-platform-recovery-codes.txt'
  a.click()
  URL.revokeObjectURL(a.href)
}

function copySecret() {
  navigator.clipboard?.writeText(mfaSecret.value).then(
    () => ElMessage.success('密钥已复制'),
    () => ElMessage.warning('复制失败，请手动选择')
  )
}

// ---------------- 安全策略 ----------------
const policyVisible = ref(false)
const policySaving = ref(false)
const policy = ref<SecurityPolicy>(getSecurityPolicy())

function openPolicy() {
  policy.value = getSecurityPolicy()
  policyVisible.value = true
}

async function onSavePolicy() {
  policySaving.value = true
  try {
    policy.value = await updateSecurityPolicy(policy.value)
    ElMessage.success('安全策略已保存')
    policyVisible.value = false
  } catch (e) {
    ElMessage.error((e as Error).message || '保存失败')
  } finally {
    policySaving.value = false
  }
}

// ---------------- 应急恢复码 ----------------
const recoveryVisible = ref(false)
const recoveryCode = ref('')
const recoveryLoading = ref(false)

async function onGenerateRecovery() {
  recoveryVisible.value = true
  recoveryCode.value = ''
  recoveryLoading.value = true
  try {
    recoveryCode.value = await generateRecoveryCode()
  } catch (e) {
    ElMessage.error((e as Error).message || '生成失败')
  } finally {
    recoveryLoading.value = false
  }
}

// ---------------- 状态 ----------------
function statusMeta(row: AccountRow) {
  if (row.lockedUntil && new Date(row.lockedUntil.replace(/-/g, '/')).getTime() > Date.now()) {
    return { label: '已锁定', type: 'danger' }
  }
  if (row.status === 'DISABLED') return { label: '已停用', type: 'danger' }
  return { label: '正常', type: 'success' }
}

onMounted(async () => {
  // 与列表并行，不阻塞首屏；角标据此显示"未绑定"
  void refreshMfaStatus()
  await load()
  if (route.query.tab === 'approvals') await openApprovals()
})
</script>

<template>
  <div class="admin-admins">
    <div class="ap-card">
      <PageHeader
        embedded
        title="管理员"
        desc="三级角色：系统管理员负责账号治理（可管理超管），超级管理员只能管理运营管理员，同级之间不可停用或删除；运营管理员按模块授权，可设只读与数据范围，关键操作需双人复核。"
      >
        <template #actions>
          <el-tag
            v-if="userStore.isSuperAdmin && !userStore.isSystemAdmin"
            size="small"
            type="warning"
            effect="plain"
          >强制停用额度 {{ quota.used }}/{{ quota.limit }}</el-tag>
          <el-tag v-else-if="userStore.isSystemAdmin" size="small" type="danger" effect="plain">
            停用 / 删除免复核 · 记日志
          </el-tag>
          <el-button @click="load">刷新</el-button>
          <el-button @click="openApprovals">
            敏感操作复核
            <span v-if="approvalCount" class="badge">{{ approvalCount }}</span>
          </el-button>
          <el-button @click="openHealth">权限体检</el-button>
          <el-button @click="openChangePwd">修改密码</el-button>
          <el-button @click="openSessions">在线会话</el-button>
          <el-tooltip
            :content="mfaRequired
              ? '安全策略要求敏感操作校验动态口令，请先绑定'
              : '未绑定：敏感操作若开启校验将无法通过，建议现在绑定'"
            placement="bottom"
          >
            <el-button @click="openMfa()">
              我的动态口令
              <span v-if="!mfaBound" class="badge">未绑定</span>
            </el-button>
          </el-tooltip>
          <el-button v-if="userStore.isSystemAdmin" @click="openPolicy">安全策略</el-button>
          <el-button v-if="userStore.isSystemAdmin" @click="onGenerateRecovery">恢复码</el-button>
          <el-button type="primary" @click="openCreate">新增管理员</el-button>
        </template>
      </PageHeader>

      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column label="管理员" min-width="180">
          <template #default="{ row }">
            <div class="cell-title">
              {{ row.displayName }}
              <el-tag
                :type="ROLE_META[(row.adminRole as AdminRole) || 'ADMIN'].type as never"
                size="small"
                effect="dark"
              >{{ ROLE_META[(row.adminRole as AdminRole) || 'ADMIN'].label }}</el-tag>
            </div>
            <div class="cell-sub">@{{ row.username }}</div>
          </template>
        </el-table-column>

        <el-table-column label="手机号" width="120">
          <template #default="{ row }">{{ row.phone || '—' }}</template>
        </el-table-column>

        <el-table-column label="模块权限" min-width="220">
          <template #default="{ row }">
            <div class="perm-tags">
              <el-tag
                v-for="t in permissionTags(asRow(row)).slice(0, 3)"
                :key="t"
                size="small"
                effect="plain"
                type="info"
              >{{ t }}</el-tag>
              <el-tag
                v-if="permissionTags(asRow(row)).length > 3"
                size="small"
                effect="plain"
              >+{{ permissionTags(asRow(row)).length - 3 }}</el-tag>
              <el-tag v-if="row.permissionExpired" size="small" type="danger">授权已到期</el-tag>
              <el-tag v-else-if="!permissionTags(asRow(row)).length && row.adminRole === 'ADMIN'" size="small" type="warning">
                未授权
              </el-tag>
              <el-tag v-if="row.readOnly" size="small" type="warning" effect="plain">只读</el-tag>
            </div>
            <div v-if="row.permissionExpireAt" class="cell-sub">
              有效期至 {{ row.permissionExpireAt }}
            </div>
          </template>
        </el-table-column>

        <el-table-column label="数据范围" width="130">
          <template #default="{ row }">
            <span class="cell-sub">{{ scopeText(asRow(row)) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="状态" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="statusMeta(asRow(row)).type as never" size="small">{{ statusMeta(asRow(row)).label }}</el-tag>
          </template>
        </el-table-column>

        <el-table-column label="最近登录" width="160">
          <template #default="{ row }">
            <div class="cell-sub">{{ row.lastLoginAt || '从未登录' }}</div>
            <div v-if="row.lastLoginIp" class="cell-sub">IP {{ row.lastLoginIp }}</div>
          </template>
        </el-table-column>

        <el-table-column label="创建时间" width="160">
          <template #default="{ row }">{{ row.createdAt || '—' }}</template>
        </el-table-column>

        <el-table-column label="操作" width="336" fixed="right">
          <template #default="{ row }">
            <template v-if="canManage(row)">
              <el-button text type="primary" size="small" @click="openEdit(asRow(row))">编辑</el-button>
              <el-button
                v-if="canConfigPermission(row)"
                text
                type="primary"
                size="small"
                @click="openPermission(asRow(row))"
              >权限</el-button>
              <el-button text type="warning" size="small" @click="openReset(asRow(row))">重置密码</el-button>
              <template v-if="canDisable(row)">
                <el-button
                  text
                  :type="row.status === 'DISABLED' ? 'success' : 'warning'"
                  size="small"
                  @click="onToggle(asRow(row))"
                >{{ row.status === 'DISABLED' ? '启用' : '停用' }}</el-button>
                <el-button text type="danger" size="small" @click="onDelete(asRow(row))">删除</el-button>
              </template>
            </template>
            <span v-else class="cell-sub">受层级保护</span>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>

      <div class="foot-note">
        审计日志只读、不可删除；删除的账号直接移出列表，操作记录保留可追溯。
      </div>
    </div>

    <!-- 新增 / 编辑 -->
    <el-dialog
      v-model="formVisible"
      :title="editing ? '编辑管理员' : '新增管理员'"
      width="520px"
      align-center
      class="ap-modal"
      destroy-on-close
    >
      <el-form label-width="92px">
        <el-form-item label="登录账号" required>
          <el-input
            v-model="form.username"
            :disabled="!!editing"
            placeholder="字母开头，4-20 位字母/数字/下划线"
          />
        </el-form-item>
        <el-form-item label="显示名称" required>
          <el-input v-model="form.nickname" placeholder="如：运营-张三" />
        </el-form-item>
        <el-form-item label="手机号">
          <el-input v-model="form.phone" maxlength="11" placeholder="选填" />
        </el-form-item>
        <el-form-item v-if="!editing" label="初始密码" required>
          <el-input v-model="form.password" show-password :placeholder="`至少 ${policy.passwordMinLength} 位，含字母、数字与特殊字符`" />
        </el-form-item>
        <el-form-item v-if="editing" label="动态口令">
          <el-input
            v-model="formMfa"
            maxlength="20"
            :disabled="deviceTrusted"
            :placeholder="deviceTrusted ? TRUSTED_PLACEHOLDER : getSecurityPolicy().mfaForSensitive ? '6 位口令 / XXXX-XXXX 恢复码' : '当前未启用口令校验，可留空'"
            style="width: 240px"
          />
          <span class="cell-sub" style="margin-left: 8px">
            {{ deviceTrusted ? '已信任本设备，当前无需输入' : '修改信息与权限属敏感操作' }}
          </span>
        </el-form-item>
        <el-form-item label="权限层级">
          <el-select v-model="form.adminRole" style="width: 100%" :disabled="editingSystemSelf">
            <el-option
              v-for="o in roleOptions"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
          <div class="cell-sub" style="margin-top: 4px">{{ ROLE_META[form.adminRole].desc }}</div>
          <div v-if="form.adminRole === 'ADMIN'" class="cell-sub">
            保存后可在「权限」里勾选模块、只读与负责区域（默认全部业务模块）。
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onSave">保存</el-button>
      </template>
    </el-dialog>

    <!-- 权限与数据范围 -->
    <el-dialog v-model="permVisible" title="模块权限与数据范围" width="720px" align-center class="ap-modal">
      <div class="perm-head">
        <div>
          <b>{{ permTarget?.displayName }}</b>
          <span class="cell-sub">@{{ permTarget?.username }}</span>
        </div>
        <div class="perm-head-actions">
          <el-button size="small" @click="toggleAllPermissions(true)">全选</el-button>
          <el-button size="small" @click="toggleAllPermissions(false)">全不选</el-button>
        </div>
      </div>

      <el-checkbox-group v-model="permForm" class="perm-grid">
        <el-checkbox v-for="p in allPermissions" :key="p.key" :value="p.key" class="perm-item">
          <span class="perm-label">{{ p.label }}</span>
          <span class="cell-sub">{{ p.desc }}</span>
        </el-checkbox>
      </el-checkbox-group>

      <el-form label-width="104px" class="perm-form">
        <el-form-item label="只读账号">
          <el-switch v-model="permReadOnly" />
          <span class="cell-sub" style="margin-left: 8px">可查看模块，不能执行写操作</span>
        </el-form-item>
        <el-form-item label="临时授权至">
          <el-date-picker
            v-model="permExpire"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="不填 = 长期有效"
            style="width: 220px"
          />
          <span class="cell-sub" style="margin-left: 8px">到期后权限自动回收</span>
        </el-form-item>
        <el-form-item label="数据范围">
          <el-select
            v-model="permRegions"
            multiple
            collapse-tags
            collapse-tags-tooltip
            placeholder="不选 = 全部区域"
            style="width: 100%"
          >
            <el-option v-for="r in regionOptions" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
          <div class="cell-sub" style="margin-top: 4px">配置后线索与资产只显示负责区域的数据</div>
        </el-form-item>
        <el-form-item label="动态口令">
          <el-input
            v-model="permMfa"
            maxlength="20"
            :disabled="deviceTrusted"
            :placeholder="deviceTrusted ? TRUSTED_PLACEHOLDER : '6 位口令 / XXXX-XXXX 恢复码'"
            style="width: 240px"
          />
          <span class="cell-sub" style="margin-left: 8px">
            {{ deviceTrusted ? '已信任本设备，当前无需输入' : '调整权限属敏感操作' }}
          </span>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="permVisible = false">取消</el-button>
        <el-button type="primary" :loading="permSaving" @click="onSavePermission">保存并通知本人</el-button>
      </template>
    </el-dialog>

    <!-- 重置密码 -->
    <el-dialog v-model="resetVisible" title="重置登录密码" width="520px" align-center class="ap-modal">
      <el-alert
        v-if="resetNeedsApproval"
        type="warning"
        :closable="false"
        show-icon
        title="重置他人密码属于关键操作，提交后需另一名高级管理员复核，通过后才会生效"
        class="mb12"
      />
      <el-form label-width="92px">
        <el-form-item label="账号">
          <span>@{{ resetTarget?.username }}（{{ resetTarget?.displayName }}）</span>
        </el-form-item>
        <el-form-item label="新密码" required>
          <el-input v-model="resetPassword" show-password :placeholder="`至少 ${policy.passwordMinLength} 位，含字母、数字与特殊字符`" />
        </el-form-item>
        <el-form-item v-if="!resetNeedsApproval" label="动态口令">
          <el-input
            v-model="resetMfa"
            maxlength="20"
            :disabled="deviceTrusted"
            :placeholder="deviceTrusted ? TRUSTED_PLACEHOLDER : '6 位口令 / XXXX-XXXX 恢复码'"
            style="width: 240px"
          />
          <span v-if="deviceTrusted" class="cell-sub" style="margin-left: 8px">
            已信任本设备，当前无需输入
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="resetVisible = false">取消</el-button>
        <el-button type="primary" @click="submitReset">
          {{ resetNeedsApproval ? '提交复核' : '确认重置' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 停用方式选择：强制停用（占用当日额度）或走复核 -->
    <el-dialog v-model="toggleChoiceVisible" title="停用管理员" width="560px" align-center class="ap-modal">
      <el-alert type="warning" :closable="false" show-icon class="mb12">
        <template #title>
          停用 @{{ toggleTarget?.username }}（{{ toggleTarget?.displayName }}）
        </template>
        <template #default>
          停用属于敏感操作。超级管理员每天有 {{ quota.limit }} 次强制停用额度（今日已用 {{ quota.used }} 次，剩余
          {{ quota.remaining }} 次），强制停用免复核但会记入审计日志；额度用完或希望留双人确认时，请提交敏感操作复核。
        </template>
      </el-alert>
      <div class="toggle-actions">
        <el-button
          type="warning"
          :disabled="quota.remaining <= 0"
          @click="onForceDisable"
        >强制停用（剩余 {{ quota.remaining }} 次）</el-button>
        <el-button type="primary" plain @click="submitToggleApproval">提交复核</el-button>
      </div>
      <template #footer>
        <el-button @click="toggleChoiceVisible = false">取消</el-button>
      </template>
    </el-dialog>

    <!-- 发起复核（MFA） -->
    <el-dialog v-model="approvalDialogVisible" title="敏感操作复核" width="560px" align-center class="ap-modal">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="敏感操作需第二人复核：提交后由另一名系统管理员或超级管理员批准，才会真正执行"
        class="mb12"
      />
      <el-form label-width="92px">
        <el-form-item label="操作">
          <el-tag type="warning" effect="plain">{{ approvalActionLabel }}</el-tag>
        </el-form-item>
        <el-form-item label="对象">
          <span>@{{ approvalTarget?.username }}（{{ approvalTarget?.displayName }}）</span>
        </el-form-item>
        <el-form-item label="说明">
          <span class="cell-sub">{{ approvalDraft?.summary }}</span>
        </el-form-item>
        <el-form-item label="动态口令" required>
          <el-input
            v-model="approvalMfa"
            maxlength="20"
            :disabled="deviceTrusted"
            :placeholder="deviceTrusted ? TRUSTED_PLACEHOLDER : '6 位口令 / XXXX-XXXX 恢复码'"
            style="width: 240px"
          />
          <span v-if="deviceTrusted" class="cell-sub" style="margin-left: 8px">
            已信任本设备，当前无需输入
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="approvalDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="approvalSaving" @click="submitApproval">提交复核</el-button>
      </template>
    </el-dialog>

    <!-- 复核队列已独立为「系统管理 → 敏感操作复核」页 -->

    <!-- 权限体检 -->
    <el-dialog v-model="healthVisible" title="权限体检" width="780px" align-center class="ap-modal">
      <div class="cell-sub mb12">
        检查孤儿账号、临时授权到期、长期未登录的高权限账号与锁定账号。建议每次权限调整后过一遍。
      </div>
      <el-table :data="healthRows" size="small" class="ap-table" max-height="420">
        <el-table-column label="层级" width="70" align="center">
          <template #default="{ row }">
            <el-tag :type="row.level === 'HIGH' ? 'danger' : 'warning'" size="small">{{ row.level }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="账号" min-width="150">
          <template #default="{ row }">
            {{ row.displayName }}<span class="cell-sub">@{{ row.username }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="issue" label="问题" min-width="240" />
        <el-table-column prop="suggestion" label="处理建议" min-width="240" />
      
        <template #empty>
          <EmptyState title="暂无数据" icon="inbox" compact />
        </template>
      </el-table>
      <el-empty v-if="!healthRows.length" description="未发现需要处理的权限问题" :image-size="80" />
      <template #footer>
        <el-button @click="healthVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- 在线会话 -->
    <el-dialog v-model="sessionVisible" title="在线会话" width="900px" align-center class="ap-modal">
      <el-alert
        type="info" :closable="false" show-icon
        title="这里列的是服务端登记的管理员登录；吊销某一条只会让那个 token 失效，其他设备不受影响"
        style="margin-bottom: 12px"
      />
      <el-table v-loading="sessionLoading" :data="sessionRows" stripe class="ap-table" size="small" max-height="420">
        <el-table-column label="账号" min-width="130">
          <template #default="{ row }">
            @{{ (row as AdminSessionRow).username }}
            <el-tag v-if="(row as AdminSessionRow).current" size="small" type="success" effect="plain">当前设备</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="层级" width="90">
          <template #default="{ row }">{{ (row as AdminSessionRow).adminRole }}</template>
        </el-table-column>
        <el-table-column label="IP" width="130">
          <template #default="{ row }">{{ (row as AdminSessionRow).ip || '—' }}</template>
        </el-table-column>
        <el-table-column label="设备" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">{{ (row as AdminSessionRow).userAgent || '—' }}</template>
        </el-table-column>
        <el-table-column label="最后活跃" width="160">
          <template #default="{ row }">{{ (row as AdminSessionRow).lastActiveAt || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="(row as AdminSessionRow).stale ? 'info' : 'success'" size="small" effect="plain">
              {{ (row as AdminSessionRow).stale ? '已失效' : '在线' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="96" align="center" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="!(row as AdminSessionRow).current"
              type="danger" plain size="small"
              @click="onRevokeSession(row as AdminSessionRow)"
            >踢下线</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无在线会话" :image-size="70" />
        </template>
      </el-table>
      <template #footer>
        <el-button @click="onRevokeOthers">退出其他设备</el-button>
        <el-button @click="sessionVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- 修改密码 -->
    <el-dialog v-model="pwdVisible" title="修改我的登录密码" width="460px" align-center class="ap-modal">
      <el-form label-width="90px">
        <el-form-item label="原密码">
          <el-input v-model="pwdForm.oldPassword" type="password" show-password placeholder="当前登录密码" />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input v-model="pwdForm.newPassword" type="password" show-password placeholder="按安全策略要求设置" />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input v-model="pwdForm.confirmPassword" type="password" show-password placeholder="再次输入新密码" />
        </el-form-item>
      </el-form>
      <p class="cell-sub">
        修改成功后所有设备（含当前页面）都会退出登录，请用新密码重新登录。
        若当前策略启用了密码轮换，改密后有效期会从今天重新计算。
      </p>
      <template #footer>
        <el-button @click="pwdVisible = false">取消</el-button>
        <el-button type="primary" :loading="pwdSubmitting" @click="onSubmitPwd">确认修改</el-button>
      </template>
    </el-dialog>

    <!-- 我的动态口令 -->
    <el-dialog v-model="mfaVisible" title="我的动态口令（TOTP）" width="560px" align-center class="ap-modal">
      <div v-loading="mfaLoading">
        <!-- 只保留一条提示：从具体操作跳转过来时说清"哪个操作需要"，
             直接点进来时给通用说明，避免两段话叠在一起各说各的 -->
        <el-alert
          v-if="mfaNotice || (mfaRequired && !mfaBound)"
          :type="mfaNotice ? 'info' : 'warning'"
          :closable="false"
          show-icon
          :title="mfaNotice || '敏感操作需要动态口令'"
          :description="mfaNotice
            ? '绑定后该操作即可继续；本页不会丢失，绑定完成再点一次即可。'
            : '当前安全策略要求关键操作校验动态口令。未绑定前无法执行「重置管理员密码」「删除管理员」「调整权限」等敏感操作。'"
          style="margin-bottom: 12px"
        />
        <template v-if="mfaBound">
          <p class="cell-sub">已绑定{{ mfaBoundAt ? '（' + mfaBoundAt + '）' : '' }}。</p>
          <el-form label-width="90px">
            <el-form-item label="动态口令">
              <el-input v-model="mfaCode" maxlength="20" placeholder="当前 6 位口令（或一个未使用的恢复码）" />
            </el-form-item>
          </el-form>
          <el-alert
            :type="recoveryRemaining ? 'info' : 'warning'"
            :closable="false"
            show-icon
            :title="recoveryRemaining
              ? '备用恢复码还剩 ' + recoveryRemaining + ' 个'
              : '备用恢复码已用完'"
            :description="recoveryRemaining
              ? '手机丢失时，可用恢复码代替动态口令通过二次验证；每个只能用一次。'
              : '建议重新生成一批并妥善保存，否则手机丢失后将无法通过二次验证。'"
            style="margin-bottom: 12px"
          />
          <div class="mfa-actions">
            <el-button :loading="mfaSubmitting" @click="onRegenerateRecovery">重新生成恢复码</el-button>
            <el-button v-if="mfaRecoveryCodes.length" @click="mfaRecoveryVisible = true">查看刚生成的</el-button>
          </div>

          <!-- 信任设备：让"每次都要掏手机"变成"这台机器一段时间内只验一次" -->
          <div v-if="trustedDeviceDays > 0" class="mfa-trust">
            <div class="mfa-trust-head">
              <b>信任设备</b>
              <span class="cell-sub">
                本机在有效期内免输口令；换设备、改密、解绑即失效，换网络会给本人发站内信
              </span>
            </div>
            <div class="mfa-trust-form">
              <span class="cell-sub">有效期</span>
              <el-radio-group v-model="trustDays" size="small">
                <el-radio-button v-for="d in trustDayOptions" :key="d" :value="d">{{ d }} 天</el-radio-button>
              </el-radio-group>
              <el-button size="small" :loading="mfaSubmitting" @click="onTrustDevice">信任当前设备</el-button>
            </div>
            <div v-loading="trustedLoading" class="mfa-device-list">
              <div v-for="d in trustedDevices" :key="d.id" class="mfa-device">
                <span class="mfa-device-name">{{ d.label || '未知设备' }}</span>
                <span class="cell-sub">
                  {{ d.ip || '—' }}
                  <template v-if="d.ipChanged">（最近使用 {{ d.lastIp }}）</template>
                  · 到期 {{ String(d.expiresAt || '').slice(0, 10) }}
                </span>
                <el-button link type="danger" size="small" @click="onRevokeDevice(d)">撤销</el-button>
              </div>
              <p v-if="!trustedDevices.length" class="cell-sub">
                还没有信任设备。在上面填写当前口令后点「信任当前设备」即可。
              </p>
              <el-button
                v-if="trustedDevices.length"
                link
                type="danger"
                size="small"
                @click="onRevokeAllDevices"
              >撤销全部</el-button>
            </div>
          </div>
          <p class="cell-sub">
            解绑后敏感操作将无法通过二次验证；如手机丢失，请联系系统管理员走线下流程清除密钥。
          </p>
        </template>
        <template v-else>
          <!-- 从具体操作跳过来时上面已经说明了"为什么"，这里不再重复讲一遍收益 -->
          <p v-if="!mfaNotice" class="cell-sub">
            绑定后，重置他人密码、修改与删除管理员、调整权限等动作会额外校验 6 位动态口令——
            即使密码泄露，别人也拿不到这一步。
          </p>
          <el-button v-if="!mfaSecret" :loading="mfaSubmitting" @click="onStartMfa">
            生成二维码
          </el-button>

          <div v-if="mfaSecret" class="mfa-bind">
            <div class="mfa-qr-col">
              <img v-if="mfaQr" :src="mfaQr" class="mfa-qr" alt="动态口令二维码" />
              <p class="cell-sub">用手机扫码添加</p>
            </div>
            <div class="mfa-guide">
              <ol class="mfa-steps">
                <li>打开 Google / Microsoft Authenticator 等身份验证器</li>
                <li>选择「扫描二维码」——扫不了就展开下面手动输入密钥</li>
                <li>把应用里显示的 6 位数字填进来，点右下角「完成绑定」</li>
              </ol>
              <el-input
                v-model="mfaCode"
                maxlength="6"
                size="large"
                placeholder="身份验证器中的当前 6 位口令"
              />
            </div>
          </div>

          <el-collapse v-if="mfaSecret" class="mfa-manual">
            <el-collapse-item title="扫码失败：手动输入密钥 / otpauth 链接" name="manual">
              <el-form label-width="90px">
                <el-form-item label="密钥">
                  <el-input :model-value="mfaSecret" readonly>
                    <template #append>
                      <el-button @click="copySecret">复制</el-button>
                    </template>
                  </el-input>
                </el-form-item>
                <el-form-item label="otpauth">
                  <el-input :model-value="mfaUri" readonly type="textarea" :rows="2" />
                </el-form-item>
              </el-form>
            </el-collapse-item>
          </el-collapse>
        </template>
      </div>
      <template #footer>
        <el-button @click="mfaVisible = false">关闭</el-button>
        <el-button
          v-if="mfaBound"
          type="danger"
          :loading="mfaSubmitting"
          @click="onUnbindMfa"
        >解绑</el-button>
        <el-button
          v-else-if="mfaSecret"
          type="primary"
          :loading="mfaSubmitting"
          @click="onBindMfa"
        >完成绑定</el-button>
      </template>
    </el-dialog>

    <!-- 恢复码：明文只出现这一次 -->
    <el-dialog
      v-model="mfaRecoveryVisible"
      title="请立即保存备用恢复码"
      width="560px"
      align-center
      class="ap-modal"
    >
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="这些码只显示这一次，关闭后无法再次查看"
        description="手机丢失或验证器被卸载时，用其中一个码代替 6 位动态口令通过二次验证。每个码只能用一次。"
        style="margin-bottom: 12px"
      />
      <div class="recovery-grid">
        <code v-for="c in mfaRecoveryCodes" :key="c">{{ c }}</code>
      </div>
      <template #footer>
        <el-button @click="copyRecoveryCodes">复制全部</el-button>
        <el-button @click="downloadRecoveryCodes">下载 txt</el-button>
        <el-button type="primary" @click="mfaRecoveryVisible = false">我已保存</el-button>
      </template>
    </el-dialog>

    <!-- 安全策略 -->
    <el-dialog v-model="policyVisible" title="安全策略" width="600px" align-center class="ap-modal">
      <el-form label-width="150px">
        <el-form-item label="空闲超时（分钟）">
          <el-input-number v-model="policy.idleMinutes" :min="0" :max="240" />
          <span class="cell-sub" style="margin-left: 8px">0 = 不超时</span>
        </el-form-item>
        <el-form-item label="连续失败锁定次数">
          <el-input-number v-model="policy.maxFailedAttempts" :min="3" :max="10" />
        </el-form-item>
        <el-form-item label="锁定时长（分钟）">
          <el-input-number v-model="policy.lockMinutes" :min="1" :max="120" />
        </el-form-item>
        <el-form-item label="密码最小长度">
          <el-input-number v-model="policy.passwordMinLength" :min="6" :max="32" />
        </el-form-item>
        <el-form-item label="密码最长使用天数">
          <el-input-number v-model="policy.passwordMaxAgeDays" :min="0" :max="365" />
          <span class="cell-sub" style="margin-left: 8px">0 = 不限制；超期在权限体检中提醒</span>
        </el-form-item>
        <el-form-item label="要求特殊字符">
          <el-switch v-model="policy.requireComplexity" />
        </el-form-item>
        <el-form-item label="关键操作校验 MFA">
          <el-switch v-model="policy.mfaForSensitive" />
        </el-form-item>
        <el-form-item label="信任设备天数">
          <el-input-number v-model="policy.trustedDeviceDays" :min="0" :max="90" />
          <span class="cell-sub" style="margin-left: 8px">
            0 = 关闭；开启后绑定口令的管理员可让本机在这段时间内免输口令
          </span>
        </el-form-item>
        <el-form-item label="关键操作双人复核">
          <el-switch v-model="policy.dualApproval" />
          <span class="cell-sub" style="margin-left: 8px">关闭后停用/删除超管、重置密码可单人执行（不推荐）</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="policyVisible = false">取消</el-button>
        <el-button type="primary" :loading="policySaving" @click="onSavePolicy">保存</el-button>
      </template>
    </el-dialog>

    <!-- 应急恢复码 -->
    <el-dialog v-model="recoveryVisible" title="离线应急恢复码" width="560px" align-center class="ap-modal">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="仅在系统管理员忘记密码或被锁定时使用；恢复需另一名高级管理员的账号密码（双人）"
        class="mb12"
      />
      <div v-loading="recoveryLoading" class="recovery-box">
        <div class="cell-sub">恢复码只显示一次，请离线保存（打印或密码管理器）。重新生成后旧码立即失效。</div>
        <div v-if="recoveryCode" class="recovery-code">{{ recoveryCode }}</div>
        <el-empty v-else-if="!recoveryLoading" description="尚未生成" :image-size="60" />
      </div>
      <div class="cell-sub">
        登录页 →「应急恢复」入口：输入 SYSTEM 账号、本恢复码、另一名高级管理员账号密码与新密码即可重置并解锁。
      </div>
      <template #footer>
        <el-button @click="recoveryVisible = false">关闭</el-button>
        <el-button type="primary" :loading="recoveryLoading" @click="onGenerateRecovery">重新生成</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 14px;
}

.head-actions {
  display: flex;
  gap: 8px;
  white-space: nowrap;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  margin-left: 4px;
  border-radius: 8px;
  background: #ef4444;
  color: #fff;
  font-size: 10px;
  line-height: 1;
}

.perm-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.foot-note {
  margin-top: 12px;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.perm-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.perm-head-actions {
  display: flex;
  gap: 8px;
}

.perm-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 4px 12px;
  margin-bottom: 12px;
}

.perm-item {
  height: auto;
  align-items: flex-start;
  padding: 6px 0;
}

.perm-label {
  font-size: 13px;
  color: var(--ap-text);
  margin-right: 6px;
}

.perm-form {
  border-top: 1px dashed var(--ap-border);
  padding-top: 12px;
}

.mb12 {
  margin-bottom: 12px;
}

.toggle-actions {
  display: flex;
  gap: 10px;
  justify-content: flex-end;
}

.recovery-box {
  padding: 12px 0;
}

.recovery-code {
  margin-top: 10px;
  padding: 12px 16px;
  border-radius: 8px;
  background: #0f172a;
  color: #f8fafc;
  font-family: Consolas, Monaco, monospace;
  font-size: 20px;
  letter-spacing: 2px;
  text-align: center;
}
/* ---- 恢复码 ---- */
.mfa-trust {
  margin: 14px 0 10px;
  padding: 12px 14px;
  border: 1px solid var(--ap-border);
  border-radius: 8px;
  background: #fafbfc;
}

.mfa-trust-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.mfa-trust-head .cell-sub {
  flex: 1 1 auto;
}

.mfa-trust-form {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.mfa-device-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: stretch;
}

/* 「撤销全部」是行内按钮，别被 flex 拉伸成整行居中 */
.mfa-device-list > .el-button {
  align-self: flex-start;
  margin-top: 2px;
}

.mfa-device {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 8px;
  background: #fff;
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  font-size: 12px;
}

.mfa-device-name {
  font-weight: 500;
  color: var(--ap-text-primary);
}

.mfa-device .cell-sub {
  flex: 1 1 auto;
}

.mfa-actions {
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
}

.recovery-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 10px;
}

.recovery-grid code {
  padding: 10px 12px;
  border-radius: 8px;
  background: #0f172a;
  color: #f8fafc;
  font-family: Consolas, Monaco, monospace;
  font-size: 16px;
  letter-spacing: 1.5px;
  text-align: center;
}

/* ---- 动态口令二维码绑定 ---- */
.mfa-bind {
  display: flex;
  gap: 20px;
  margin-top: 14px;
  align-items: flex-start;
}

.mfa-qr-col {
  flex: 0 0 168px;
  text-align: center;
}

/* 二维码必须白底深码：深色主题下直接放进卡片会糊成一片，扫不出来 */
.mfa-qr {
  width: 168px;
  height: 168px;
  padding: 8px;
  border-radius: 10px;
  background: #fff;
  border: 1px solid #e5e7eb;
  display: block;
}

.mfa-guide {
  flex: 1;
  min-width: 0;
}

.mfa-steps {
  margin: 0 0 12px;
  padding-left: 18px;
  color: #64748b;
  font-size: 13px;
  line-height: 1.9;
}

.mfa-manual {
  margin-top: 10px;
  border-top: none;
}
</style>
