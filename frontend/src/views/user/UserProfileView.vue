<script setup lang="ts">
/**
 * 账号资料：基本信息展示 + 改密 + 注销申请
 *
 * 昵称/单位名称走 `PUT /api/portal/my/profile` 真正落库，保存后从 /auth/me 重新拉一次，
 * 保证本地与库一致、刷新不回退。真实姓名由实名认证审核通过后同步（只读）；
 * 手机号换绑需验证当前手机（接口已留，短信通道未接入时前端给出提示）。
 * 改密、资料、换绑都受功能开关 `账号资料` 约束（个人 USER_PROFILE / 企业 ENT_PROFILE）。
 */
import { ref, computed } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { changePassword, requestAccountCancel, withdrawAccountCancel, updateMyProfile } from '@/api'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureForRole, featureLock } from '@/utils/features'

const userStore = useUserStore()

/**
 * 账号资料的功能码按身份选：个人 USER_PROFILE、企业 ENT_PROFILE。
 * 停用期间改密与注销都会被服务端拒（423），页面上先把按钮锁住并说明原因。
 */
const profileCode = computed(() => featureForRole('USER_PROFILE', userStore.isEnterprise) || 'USER_PROFILE')
const profileLock = computed(() => featureLock(profileCode.value))

/**
 * 资产发布的展示口径：个人账号是"企业专属"而不是"未开通"——
 * 后者会让用户以为补个手续就能开通，实际平台只对企业开放。
 */
const publishMeta = computed<{ label: string; type: 'success' | 'warning' | 'info'; hint: string }>(() => {
  if (userStore.canPublish) return { label: '已开通', type: 'success', hint: '可发布资产与法拍场次' }
  if (userStore.isEnterprise) return { label: '待认证', type: 'warning', hint: '企业资质审核通过后自动开放' }
  return { label: '企业专属', type: 'info', hint: '个人账号不支持发布，企业认证后可发布' }
})
const router = useRouter()
const formRef = ref<FormInstance>()
const saving = ref(false)

/** 管理员密码不由本人自助修改：按层级给出不同去处 */
const adminPwdTip = computed(() => {
  if (userStore.isSystemAdmin) {
    return {
      title: '请前往后台修改密码',
      desc: '在「运营后台 → 管理员」找到自己的账号，点击「重置密码」并输入动态口令完成修改；修改后其他会话会自动失效。'
    }
  }
  if (userStore.isSuperAdmin) {
    return {
      title: '请联系系统管理员修改密码',
      desc: '超级管理员不能自助改密，避免越权操作。请由系统管理员在后台发起重置，重置需另一名高级管理员复核后生效。'
    }
  }
  return {
    title: '请联系上级管理员修改密码',
    desc: '运营管理员不能自助改密，请联系超级管理员或系统管理员在后台重置，复核通过后生效。'
  }
})

const form = ref({
  nickname: userStore.user?.nickname || '',
  company: userStore.user?.company || ''
})
// 真实姓名来自实名认证审核通过后的同步值；手机号换绑需验证当前手机，暂未开放
const realName = computed(() => userStore.user?.realName || '')
const phone = computed(() => userStore.user?.phone || '')
const identityVerified = computed(() => userStore.user?.identityStatus === 'APPROVED')

// ---------------- 修改密码 ----------------
const pwdVisible = ref(false)
const pwdSubmitting = ref(false)
const pwdFormRef = ref<FormInstance>()
const pwdForm = ref({ oldPassword: '', newPassword: '', confirmPassword: '' })

function validateNewPassword(_r: unknown, value: string, callback: (e?: Error) => void) {
  if (!value) return callback(new Error('请输入新密码'))
  if (value.length < 8 || value.length > 32) return callback(new Error('密码长度 8-32 位'))
  if (!/^(?=.*[A-Za-z])(?=.*\d).+$/.test(value)) {
    return callback(new Error('密码需同时包含字母和数字'))
  }
  if (!/[^A-Za-z0-9]/.test(value)) {
    return callback(new Error('密码需包含至少一个特殊字符'))
  }
  if (value === pwdForm.value.oldPassword) {
    return callback(new Error('新密码不能与原密码相同'))
  }
  callback()
}

function validatePwdConfirm(_r: unknown, value: string, callback: (e?: Error) => void) {
  if (!value) return callback(new Error('请再次输入新密码'))
  if (value !== pwdForm.value.newPassword) return callback(new Error('两次输入的密码不一致'))
  callback()
}

const pwdRules: FormRules = {
  oldPassword: [{ required: true, message: '请输入原密码', trigger: 'blur' }],
  newPassword: [{ validator: validateNewPassword, trigger: 'blur' }],
  confirmPassword: [{ validator: validatePwdConfirm, trigger: 'blur' }]
}

function openPwdDialog() {
  pwdForm.value = { oldPassword: '', newPassword: '', confirmPassword: '' }
  pwdVisible.value = true
}

async function onSubmitPwd() {
  if (!pwdFormRef.value) return
  await pwdFormRef.value.validate(async (valid) => {
    if (!valid) return
    pwdSubmitting.value = true
    try {
      await changePassword(
        userStore.user?.id ?? 0,
        pwdForm.value.oldPassword,
        pwdForm.value.newPassword
      )
      ElMessage.success('密码修改成功，其他设备已下线，请使用新密码登录')
      pwdVisible.value = false
      // 服务端会把会话版本 +1，本机这份 token 也已失效：主动清登录态，避免下一次请求莫名 401
      userStore.logout()
      router.push('/login')
    } catch (e) {
      ElMessage.error((e as Error).message || '修改失败')
    } finally {
      pwdSubmitting.value = false
    }
  })
}

const rules: FormRules = {
  nickname: [{ required: true, message: '请输入昵称', trigger: 'blur' }]
}

/** 企业资质状态展示 */
const entStatus = computed(() => {
  switch (userStore.enterpriseStatus) {
    case 'APPROVED':
      return { type: 'success' as const, text: '已认证', desc: '资质审核通过，可发布资产' }
    case 'PENDING':
      return { type: 'warning' as const, text: '审核中', desc: '平台正在审核你的企业资质，通常 1 个工作日内完成' }
    case 'REJECTED':
      return {
        type: 'danger' as const,
        text: '未通过',
        desc: userStore.user?.rejectReason || '资质材料不符合要求，请补充后重新提交'
      }
    default:
      return { type: 'info' as const, text: '未申请', desc: '企业用户需通过邀请码注册并完成资质审核' }
  }
})

async function onSave() {
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    saving.value = true
    try {
      // 真正落库：以前这里只调 patchUser 改 localStorage，刷新后会被 /auth/me 拉回旧值
      await updateMyProfile({
        nickname: form.value.nickname,
        company: form.value.company
      })
      await userStore.refreshProfile()
      ElMessage.success('资料已保存')
    } catch (e) {
      ElMessage.error((e as Error).message || '保存失败，请稍后重试')
    } finally {
      saving.value = false
    }
  })
}
// ---------------- 注销账号申请 ----------------
const cancelVisible = ref(false)
const cancelReason = ref('')
const cancelType = ref('不再使用平台')
const cancelConfirmed = ref(false)
const cancelTyped = ref('')
const cancelSubmitting = ref(false)

/** 注销原因选项 */
const CANCEL_REASONS = [
  '不再使用平台',
  '使用其他平台替代',
  '隐私顾虑，希望删除数据',
  '账号功能不符合预期',
  '个人 / 企业经营情况变化',
  '其他原因'
]

const cancelStatus = computed(() => userStore.user?.cancelStatus || 'NONE')

/** 冷静期剩余天数（申请后 7 天内可撤回） */
const cancelDaysLeft = computed(() => {
  const at = userStore.user?.cancelRequestedAt
  if (!at) return 0
  const t = new Date(at.replace(/-/g, '/')).getTime()
  const left = 7 - Math.floor((Date.now() - t) / 86400000)
  return Math.max(0, left)
})

async function loadCancelState() {
  await userStore.refreshProfile()
}

function openCancelDialog() {
  cancelReason.value = ''
  cancelType.value = '不再使用平台'
  cancelConfirmed.value = false
  cancelTyped.value = ''
  cancelVisible.value = true
}

async function submitCancel() {
  if (!cancelConfirmed.value) {
    ElMessage.warning('请先阅读并勾选注销说明')
    return
  }
  if (cancelTyped.value.trim() !== (userStore.user?.username || '')) {
    ElMessage.warning('请输入你的登录账号以确认')
    return
  }
  const reason = cancelType.value === '其他原因'
    ? cancelReason.value.trim()
    : cancelType.value + (cancelReason.value.trim() ? '：' + cancelReason.value.trim() : '')
  if (!reason) {
    ElMessage.warning('请填写注销原因')
    return
  }
  cancelSubmitting.value = true
  try {
    await requestAccountCancel(userStore.user!.id, reason)
    await userStore.refreshProfile()
    ElMessage.success('注销申请已提交，平台将在 1 个工作日内确认')
    cancelVisible.value = false
  } catch (e) {
    ElMessage.error((e as Error).message || '提交失败')
  } finally {
    cancelSubmitting.value = false
  }
}

async function withdrawCancel() {
  try {
    await ElMessageBox.confirm('撤回后账号将继续正常使用，确定撤回注销申请吗？', '撤回注销申请', {
      type: 'warning',
      confirmButtonText: '确定撤回'
    })
    await withdrawAccountCancel(userStore.user!.id)
    await userStore.refreshProfile()
    ElMessage.success('已撤回注销申请')
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '撤回失败')
  }
}

onMounted(() => { loadCancelState() })

</script>

<template>
  <div class="profile">
    <!-- 账号资料维护中：改密与注销都会被服务端拒，先把原因摆在最上面 -->
    <FeatureBanner :feature="profileCode" />

    <!-- 基本信息 -->
    <div class="ap-card">
      <h2 class="title">基本信息</h2>
      <p class="desc">
        {{ userStore.isAdmin ? '用于后台登录与安全通知，请确保手机号可用' : '用于意向对接与通知，请确保手机号可用' }}
      </p>

      <el-form ref="formRef" :model="form" :rules="rules" label-width="100px" class="form">
        <el-form-item label="登录账号">
          <el-input :model-value="userStore.user?.username" disabled />
          <span class="hint">登录账号不可修改</span>
        </el-form-item>
        <el-form-item label="昵称" prop="nickname">
          <el-input v-model="form.nickname" placeholder="对外展示的名称" />
        </el-form-item>
        <el-form-item v-if="!userStore.isAdmin" label="真实姓名">
          <el-input :model-value="realName" disabled :placeholder="identityVerified ? '—' : '完成实名认证后自动同步'" />
          <span class="hint">
            {{ identityVerified ? '由实名认证同步，不能自行修改' : '完成实名认证后自动同步，不能自行修改' }}
          </span>
        </el-form-item>
        <el-form-item label="手机号">
          <el-input :model-value="phone" disabled />
          <span class="hint">换绑需验证当前手机验证码，短信通道尚未接入，暂未开放</span>
        </el-form-item>
        <el-form-item v-if="userStore.isEnterprise" label="单位名称">
          <el-input v-model="form.company" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" @click="onSave">保存修改</el-button>
          <el-button v-if="!userStore.isAdmin" :disabled="profileLock.locked" @click="openPwdDialog">
            {{ profileLock.locked ? '改密已暂停' : '修改密码' }}
          </el-button>
        </el-form-item>
      </el-form>
    </div>

    <!-- 管理员：密码不由本人自助修改 -->
    <div v-if="userStore.isAdmin" class="ap-card">
      <h2 class="title">密码管理</h2>
      <p class="desc">管理员密码不在此自助修改，以免越权与审计断链。</p>
      <el-alert type="info" :closable="false" show-icon :title="adminPwdTip.title">
        <template #default>{{ adminPwdTip.desc }}</template>
      </el-alert>
      <div v-if="userStore.isSystemAdmin" class="admin-pwd-action">
        <el-button type="primary" plain @click="router.push('/admin/admins')">前往后台修改</el-button>
      </div>
    </div>

    <!-- 账号安全（普通用户 / 企业） -->
    <div v-if="!userStore.isAdmin" class="ap-card">
      <h2 class="title">账号安全</h2>
      <p class="desc">定期修改密码，避免账号被盗用</p>
      <div class="security-row">
        <div>
          <b>登录密码</b>
          <p class="security-tip">建议每 90 天更换一次，密码至少 8 位，需包含字母、数字与特殊字符</p>
        </div>
        <el-button :disabled="profileLock.locked" @click="openPwdDialog">
          {{ profileLock.locked ? '改密已暂停' : '修改密码' }}
        </el-button>
      </div>
    </div>


    <!-- 注销账号（用户与企业通用；管理员账号由 SYSTEM 在后台治理，不在此自助注销） -->
    <div v-if="!userStore.isAdmin" class="ap-card danger-card">
      <h2 class="title">注销账号</h2>
      <p class="desc">
        注销后账号将无法登录，已发布的资产会下架，历史数据按合规要求保留{{ userStore.isEnterprise ? '；企业账号注销前请先处理在架资产与未结意向' : '' }}
      </p>

      <!-- 申请中 -->
      <el-alert
        v-if="cancelStatus === 'PENDING'"
        type="warning"
        :closable="false"
        show-icon
        class="cancel-alert"
        title="注销申请已提交，等待平台确认"
      >
        <template #default>
          <p class="cancel-line">申请时间：{{ userStore.user?.cancelRequestedAt }}</p>
          <p class="cancel-line">申请原因：{{ userStore.user?.cancelReason }}</p>
          <p class="cancel-line">
            冷静期内（剩余 {{ cancelDaysLeft }} 天）账号仍可正常使用，也可以随时撤回；
            平台确认后账号将无法登录。
          </p>
          <el-button size="small" :disabled="profileLock.locked" @click="withdrawCancel">撤回注销申请</el-button>
        </template>
      </el-alert>

      <!-- 被驳回 -->
      <el-alert
        v-else-if="cancelStatus === 'REJECTED'"
        type="info"
        :closable="false"
        show-icon
        class="cancel-alert"
        title="上次注销申请未通过"
      >
        <template #default>
          <p v-if="userStore.user?.cancelReviewRemark" class="cancel-line">
            原因：{{ userStore.user?.cancelReviewRemark }}
          </p>
          <p class="cancel-line">账号可继续正常使用，如需再次申请可点击下方按钮。</p>
        </template>
      </el-alert>

      <div class="danger-row">
        <div>
          <b>申请注销账号</b>
          <p class="security-tip">
            提交后进入 7 天冷静期，平台审核确认后才正式注销；期间可随时撤回
          </p>
        </div>
        <el-button
          type="danger"
          plain
          :disabled="cancelStatus === 'PENDING' || profileLock.locked"
          @click="openCancelDialog"
        >申请注销</el-button>
      </div>
    </div>

    <!-- 注销申请弹窗 -->
    <el-dialog v-model="cancelVisible" title="申请注销账号" width="520px" destroy-on-close>
      <el-alert type="warning" :closable="false" show-icon class="cancel-dialog-alert">
        <template #title>注销前请确认以下后果</template>
        <template #default>
          <p class="cancel-line">· 账号将无法登录，且用户名、手机号在注销期间不可被重新注册</p>
          <p class="cancel-line">· {{ userStore.isEnterprise ? '企业已发布的资产会被下架，未结意向需自行处理' : '已提交的意向将无法继续跟进' }}</p>
          <p class="cancel-line">· 历史订单与操作记录按合规要求保留，不会立即删除</p>
          <p class="cancel-line">· 提交后有 7 天冷静期，期间可撤回</p>
        </template>
      </el-alert>

      <el-form label-width="88px" class="cancel-form">
        <el-form-item label="注销原因" required>
          <el-select v-model="cancelType" style="width: 100%">
            <el-option v-for="r in CANCEL_REASONS" :key="r" :label="r" :value="r" />
          </el-select>
        </el-form-item>
        <el-form-item label="补充说明">
          <el-input
            v-model="cancelReason"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="选填，可补充具体原因，便于平台改进服务"
          />
        </el-form-item>
        <el-form-item label="确认账号">
          <el-input v-model="cancelTyped" :placeholder="'请输入登录账号：' + (userStore.user?.username || '')" />
        </el-form-item>
        <el-form-item label=" ">
          <el-checkbox v-model="cancelConfirmed">
            我已了解上述后果，确认申请注销该账号
          </el-checkbox>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="cancelVisible = false">取消</el-button>
        <el-button type="danger" :loading="cancelSubmitting" :disabled="profileLock.locked" @click="submitCancel">
          提交注销申请
        </el-button>
      </template>
    </el-dialog>

    <!-- 账号类型与认证（管理员不涉及前台账号类型与认证） -->
    <div v-if="!userStore.isAdmin" class="ap-card">
      <h2 class="title">账号类型与认证</h2>
      <p class="desc">不同账号类型可使用的功能不同</p>

      <el-descriptions :column="2" border class="desc-table">
        <el-descriptions-item label="账号类型">
          <el-tag :type="userStore.isEnterprise ? 'warning' : 'info'" effect="plain" size="small">
            {{ userStore.isEnterprise ? '企业 / 机构' : '个人用户' }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="角色">
          {{ userStore.roleLabel }}
        </el-descriptions-item>
        <el-descriptions-item label="资产发布">
          <el-tag :type="publishMeta.type" size="small">{{ publishMeta.label }}</el-tag>
          <span v-if="!userStore.canPublish" class="cell-sub" style="margin-left: 8px">{{ publishMeta.hint }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="注册时间">
          {{ userStore.user?.createdAt || '-' }}
        </el-descriptions-item>
        <template v-if="userStore.isEnterprise">
          <el-descriptions-item label="企业资质">
            <el-tag :type="entStatus.type" size="small">{{ entStatus.text }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="邀请码">
            {{ userStore.user?.inviteCode || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="统一社会信用代码" :span="2">
            {{ userStore.user?.creditCode || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="资质说明" :span="2">
            {{ entStatus.desc }}
          </el-descriptions-item>
        </template>
      </el-descriptions>
    </div>

    <!-- 修改密码弹窗 -->
    <el-dialog v-if="!userStore.isAdmin" v-model="pwdVisible" title="修改密码" width="460px" destroy-on-close>
      <el-form ref="pwdFormRef" :model="pwdForm" :rules="pwdRules" label-width="90px">
        <el-form-item label="原密码" prop="oldPassword">
          <el-input v-model="pwdForm.oldPassword" type="password" show-password />
        </el-form-item>
        <el-form-item label="新密码" prop="newPassword">
          <el-input
            v-model="pwdForm.newPassword"
            type="password"
            show-password
            placeholder="6-20 位，需包含字母和数字"
          />
        </el-form-item>
        <el-form-item label="确认密码" prop="confirmPassword">
          <el-input v-model="pwdForm.confirmPassword" type="password" show-password />
        </el-form-item>
      </el-form>
      <el-alert
        type="info"
        :closable="false"
        title="修改成功后建议重新登录；如非本人操作请立即联系平台客服。"
      />
      <template #footer>
        <el-button @click="pwdVisible = false">取消</el-button>
        <el-button type="primary" :loading="pwdSubmitting" @click="onSubmitPwd">
          确认修改
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>


<style scoped>
.danger-card {
  border-color: #fecaca;
}

.danger-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px;
  border: 1px dashed #fecaca;
  border-radius: var(--ap-radius);
  background: #fff7f7;
}

.cancel-alert {
  margin-bottom: 14px;
  align-items: flex-start;
}

.cancel-dialog-alert {
  margin-bottom: 16px;
  align-items: flex-start;
}

.cancel-line {
  margin: 2px 0;
  line-height: 1.7;
}

.profile {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.title {
  margin: 0;
  font-size: 17px;
}

.desc {
  margin: 6px 0 18px;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.form {
  max-width: 520px;
}

.admin-pwd-action {
  margin-top: 12px;
}

.hint {
  margin-left: 10px;
  font-size: 12px;
  color: #9ca3af;
}

.security-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  padding: 14px 16px;
  background: var(--ap-bg);
  border-radius: var(--ap-radius);
}

.security-row b {
  font-size: 14px;
}

.security-tip {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.desc-table {
  margin-bottom: 16px;
}

.upgrade {
  align-items: flex-start;
}

.upgrade :deep(.el-alert__content) {
  line-height: 1.8;
}
</style>
