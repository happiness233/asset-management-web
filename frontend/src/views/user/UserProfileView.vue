<script setup lang="ts">
/**
 * 账号资料：基本信息展示 + 改密 + 注销申请
 *
 * 昵称/单位名称走 `PUT /api/portal/my/profile` 真正落库，保存后从 /auth/me 重新拉一次，
 * 保证本地与库一致、刷新不回退。真实姓名由实名认证审核通过后同步（只读）；
 * 手机号换绑需验证当前手机（接口已留，短信通道未接入时前端给出提示）。
 * 改密强制二次验证：原密码 + 当前手机验证码；短信通道未接入时锁定入口并说明原因，
 * 接入后自动解锁。改密、资料、换绑都受功能开关 `账号资料` 约束（个人 USER_PROFILE / 企业 ENT_PROFILE）。
 */
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { useUserStore } from '@/stores/user'
import {
  changePassword, requestAccountCancel, withdrawAccountCancel, updateMyProfile,
  fetchSmsChannel, sendPasswordCode, type SmsChannel
} from '@/api'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureForRole, featureLock } from '@/utils/features'
import { accountProfile, loadAccountProfiles } from '@/utils/account-profile'

const userStore = useUserStore()

/**
 * 账号资料的功能码按身份选：个人 USER_PROFILE、企业 ENT_PROFILE。
 * 停用期间改密与注销都会被服务端拒（423），页面上先把按钮锁住并说明原因。
 */
const profileCode = computed(() => featureForRole('USER_PROFILE', userStore.isEnterprise) || 'USER_PROFILE')
const profileLock = computed(() => featureLock(profileCode.value))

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
/** 账号类型展示：名称/能力标签由后端下发，身份码不变 */
const typeProfile = computed(() => accountProfile(userStore.isEnterprise ? 'ENTERPRISE' : 'PERSONAL'))

// ---------------- 修改密码 ----------------
const pwdVisible = ref(false)
const pwdSubmitting = ref(false)
const pwdFormRef = ref<FormInstance>()
const pwdForm = ref({ oldPassword: '', newPassword: '', confirmPassword: '', code: '' })

/**
 * 改密强制二次验证：必须验证当前绑定手机后才能改密码。
 * 短信通道未接入（configured=false）时锁定改密入口并展示服务端给出的原因；
 * 接入后无需改前端代码即可自动解锁。忘记密码是独立通道，不受此锁影响。
 */
const smsChannel = ref<SmsChannel | null>(null)
const smsConfigured = computed(() => smsChannel.value?.configured === true)
const smsLockReason = computed(() =>
  smsChannel.value?.reason || '短信通道尚未接入通信服务商，验证码暂无法下发'
)
const codeSending = ref(false)
const codeCountdown = ref(0)
let codeTimer: ReturnType<typeof setInterval> | null = null

function startCodeCountdown(seconds: number) {
  codeCountdown.value = seconds
  if (codeTimer) clearInterval(codeTimer)
  codeTimer = setInterval(() => {
    if (codeCountdown.value > 0) codeCountdown.value--
    else if (codeTimer) { clearInterval(codeTimer); codeTimer = null }
  }, 1000)
}

async function onSendPwdCode() {
  if (codeCountdown.value > 0 || codeSending.value) return
  codeSending.value = true
  try {
    const r = await sendPasswordCode()
    startCodeCountdown(r.resendSeconds || 60)
    ElMessage.success(`验证码已发送至当前绑定手机，${r.expireSeconds || 300} 秒内有效`)
  } catch (e) {
    ElMessage.error((e as Error).message || smsLockReason.value)
  } finally {
    codeSending.value = false
  }
}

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
  confirmPassword: [{ validator: validatePwdConfirm, trigger: 'blur' }],
  code: [{ required: true, message: '请输入手机验证码', trigger: 'blur' }]
}

function openPwdDialog() {
  pwdForm.value = { oldPassword: '', newPassword: '', confirmPassword: '', code: '' }
  codeCountdown.value = 0
  if (codeTimer) { clearInterval(codeTimer); codeTimer = null }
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
        pwdForm.value.newPassword,
        pwdForm.value.code.trim()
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
      return { type: 'info' as const, text: '未申请', desc: '企业账号需通过邀请码注册并完成资质审核' }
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

onMounted(() => {
  loadCancelState()
  void loadAccountProfiles()
  fetchSmsChannel()
    .then((c) => { smsChannel.value = c })
    .catch(() => { smsChannel.value = { configured: false, reason: smsLockReason.value, codeMinutes: 5, resendSeconds: 60 } })
})

</script>

<template>
  <div class="profile">
    <!-- 账号资料维护中：改密与注销都会被服务端拒，先把原因摆在最上面 -->
    <FeatureBanner :feature="profileCode" />

    <!-- 档案头：头像 + 昵称 + 状态胶囊 + 注册时间 -->
    <div class="profile-hero">
      <div class="avatar">{{ (userStore.user?.nickname || userStore.user?.username || '?').slice(0, 1).toUpperCase() }}</div>
      <div class="hero-main">
        <div class="hero-line">
          <span class="hero-name">{{ userStore.user?.nickname || userStore.user?.username }}</span>
          <el-tag v-if="identityVerified" type="success" size="small" effect="light">已实名</el-tag>
          <el-tag v-else-if="userStore.isEnterprise" :type="entStatus.type" size="small" effect="light">{{ entStatus.text }}</el-tag>
        </div>
        <div class="hero-sub">
          {{ userStore.isAdmin ? userStore.roleLabel : typeProfile.name }}
          <span class="dot">·</span>
          {{ userStore.user?.createdAt ? '注册于 ' + userStore.user.createdAt.slice(0, 10) : '—' }}
        </div>
      </div>
    </div>

    <div class="profile-grid">
      <!-- 个人资料 -->
      <div class="ap-card info-card">
        <h2 class="card-title">个人资料</h2>
        <el-form ref="formRef" :model="form" :rules="rules" label-position="top" class="form">
          <el-form-item label="登录账号">
            <div class="field-static">{{ userStore.user?.username }}</div>
          </el-form-item>
          <el-form-item label="昵称" prop="nickname">
            <el-input v-model="form.nickname" placeholder="对外展示的名称" />
          </el-form-item>
          <el-form-item v-if="userStore.isEnterprise" label="单位名称">
            <el-input v-model="form.company" />
          </el-form-item>
          <el-form-item v-if="!userStore.isAdmin" label="真实姓名">
            <div class="field-static">
              <span>{{ realName || (identityVerified ? '—' : '完成实名认证后自动同步') }}</span>
              <el-tag v-if="identityVerified" type="success" size="small" effect="plain">已实名 · 锁定</el-tag>
              <el-tag v-else size="small" effect="plain">实名后同步</el-tag>
            </div>
          </el-form-item>
          <el-form-item label="手机号">
            <div class="field-static">
              <span>{{ phone ? phone.slice(0, 3) + '****' + phone.slice(-4) : '—' }}</span>
              <el-tag size="small" effect="plain">暂不可改</el-tag>
            </div>
            <div class="field-tip">换绑需验证当前手机验证码，短信通道尚未接入</div>
          </el-form-item>
          <el-form-item class="save-item">
            <el-button type="primary" :loading="saving" @click="onSave">保存资料</el-button>
          </el-form-item>
        </el-form>
      </div>

      <!-- 安全设置 / 管理员密码管理 -->
      <div class="ap-card info-card">
        <h2 class="card-title">安全设置</h2>

        <template v-if="!userStore.isAdmin">
          <div class="setting-row">
            <div class="setting-label">登录密码</div>
            <div class="setting-value">
              <template v-if="!smsConfigured">{{ smsLockReason }}，暂不可改密（忘记密码可用找回通道）</template>
              <template v-else-if="profileLock.locked">账号资料功能已暂停，暂不可改密</template>
              <template v-else>建议每 90 天更换一次，需验证当前手机</template>
            </div>
            <el-button size="small" :disabled="profileLock.locked || !smsConfigured" @click="openPwdDialog">
              {{ profileLock.locked ? '已暂停' : (smsConfigured ? '修改' : '未开放') }}
            </el-button>
          </div>
          <div class="setting-row">
            <div class="setting-label">换绑手机</div>
            <div class="setting-value">需验证当前手机，暂未开放</div>
            <el-button size="small" disabled>未开放</el-button>
          </div>
          <div class="setting-row">
            <div class="setting-label">实名认证</div>
            <div class="setting-value">{{ identityVerified ? '已完成，真实姓名已同步' : '未完成，可在认证中心提交' }}</div>
            <el-button size="small" @click="router.push('/my/certification')">
              {{ identityVerified ? '查看' : '去认证' }}
            </el-button>
          </div>
        </template>

        <template v-else>
          <el-alert type="info" :closable="false" show-icon :title="adminPwdTip.title">
            <template #default>{{ adminPwdTip.desc }}</template>
          </el-alert>
          <div v-if="userStore.isSystemAdmin" class="admin-pwd-action">
            <el-button type="primary" plain @click="router.push('/admin/admins')">前往后台修改</el-button>
          </div>
        </template>
      </div>
    </div>

    <!-- 账号类型：名称与能力标签来自后端统一下发 -->
    <div v-if="!userStore.isAdmin" class="ap-card account-strip">
      <div class="strip-info">
        <div class="strip-heading">
          <span class="strip-name">{{ typeProfile.name }}</span>
          <el-tag :type="userStore.isEnterprise ? 'warning' : 'primary'" size="small" effect="light">
            {{ typeProfile.badge }}
          </el-tag>
          <span class="strip-tagline">{{ typeProfile.tagline }}</span>
        </div>
        <div class="cap-tags">
          <span v-for="cap in typeProfile.capabilities" :key="cap" class="cap-tag">{{ cap }}</span>
        </div>
      </div>
    </div>

    <!-- 注销账号（管理员账号由 SYSTEM 在后台治理，不在此自助注销） -->
    <div v-if="!userStore.isAdmin" class="danger-zone">
      <div class="danger-head">
        <div>
          <div class="setting-label">注销账号</div>
          <div class="setting-value">
            注销后账号无法登录，已发布资产下架，历史数据按合规要求保留
            {{ userStore.isEnterprise ? '；企业账号请先处理在架资产与未结意向' : '' }}
          </div>
        </div>
        <el-button
          type="danger"
          plain
          :disabled="cancelStatus === 'PENDING' || profileLock.locked"
          @click="openCancelDialog"
        >申请注销</el-button>
      </div>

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
          <p class="cancel-line">账号可继续正常使用，如需再次申请可点击"申请注销"。</p>
        </template>
      </el-alert>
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
            placeholder="8-32 位，含字母、数字与特殊字符"
          />
        </el-form-item>
        <el-form-item label="确认密码" prop="confirmPassword">
          <el-input v-model="pwdForm.confirmPassword" type="password" show-password />
        </el-form-item>
        <el-form-item label="手机验证码" prop="code">
          <div class="pwd-code-row">
            <el-input
              v-model="pwdForm.code"
              maxlength="6"
              placeholder="当前绑定手机收到的 6 位验证码"
              :disabled="!smsConfigured"
            />
            <el-button
              size="small"
              :disabled="!smsConfigured || codeCountdown > 0 || codeSending"
              :loading="codeSending"
              @click="onSendPwdCode"
            >
              {{ codeCountdown > 0 ? codeCountdown + 's 后重发' : '获取验证码' }}
            </el-button>
          </div>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="!smsConfigured"
        type="warning"
        :closable="false"
        show-icon
        :title="smsLockReason"
        description="改密需验证当前手机，通道接入前请勿尝试；忘记密码请走找回密码通道。"
      />
      <el-alert
        v-else
        type="info"
        :closable="false"
        title="修改成功后建议重新登录；如非本人操作请立即联系平台客服。"
      />
      <template #footer>
        <el-button @click="pwdVisible = false">取消</el-button>
        <el-button type="primary" :loading="pwdSubmitting" :disabled="!smsConfigured" @click="onSubmitPwd">
          确认修改
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>


<style scoped>
.profile {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

/* 档案头 */
.profile-hero {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 18px 20px;
  background: var(--ap-card, #fff);
  border: 1px solid var(--ap-border, #e5e7eb);
  border-radius: var(--ap-radius, 10px);
}
.avatar {
  width: 52px;
  height: 52px;
  flex: 0 0 52px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 20px;
  font-weight: 600;
  color: #fff;
  background: #2563eb;
}
.hero-main { min-width: 0; }
.hero-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.hero-name { font-size: 17px; font-weight: 600; }
.hero-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--ap-text-secondary, #6b7280);
}
.dot { margin: 0 6px; opacity: .5; }

/* 两张并排卡片 */
.profile-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}
@media (max-width: 900px) {
  .profile-grid { grid-template-columns: 1fr; }
}
.info-card { min-width: 0; }
.card-title {
  margin: 0 0 18px;
  font-size: 15px;
  font-weight: 600;
  text-align: left;
}

/* 只读字段：文本展示，不再伪装成输入框 */
.field-static {
  min-height: 32px;
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 12px;
  border-radius: 6px;
  background: var(--ap-bg, #f9fafb);
  font-size: 13px;
}
.field-tip {
  margin-top: 4px;
  font-size: 11px;
  color: var(--ap-text-secondary, #9ca3af);
}
.save-item { margin-bottom: 0; }

/* 改密验证码：输入框 + 获取验证码按钮同一行 */
.pwd-code-row { display: flex; align-items: center; gap: 8px; width: 100%; }
.pwd-code-row .el-input { flex: 1; }

/* 安全设置行 */
.setting-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 0;
  border-bottom: 1px solid var(--ap-border, #e5e7eb);
}
.setting-row:last-child { border-bottom: 0; }
.setting-label {
  font-size: 13px;
  font-weight: 500;
  flex: 0 0 76px;
}
.setting-value {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--ap-text-secondary, #6b7280);
}

/* 账号类型横条 */
.account-strip { padding: 16px 18px; }
.strip-info { min-width: 0; }
.strip-heading { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.strip-name { font-size: 14px; font-weight: 600; }
.strip-tagline { font-size: 12px; color: var(--ap-text-secondary, #6b7280); }
.cap-tags { display: flex; gap: 6px; flex-wrap: wrap; margin-top: 10px; }
.cap-tag {
  font-size: 11px;
  padding: 3px 9px;
  border-radius: 5px;
  background: var(--ap-bg, #f9fafb);
  color: var(--ap-text-secondary, #6b7280);
  border: 1px solid var(--ap-border, #e5e7eb);
}

/* 注销危险区 */
.danger-zone {
  padding: 16px 18px;
  border: 1px solid #fecaca;
  border-radius: var(--ap-radius, 10px);
  background: #fff7f7;
}
.danger-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}
.danger-zone .setting-label { color: #b91c1c; text-align: left; }
.cancel-alert {
  margin-top: 14px;
  align-items: flex-start;
}
.cancel-dialog-alert {
  margin-bottom: 16px;
  align-items: flex-start;
}
.cancel-line { margin: 2px 0; line-height: 1.7; }

.admin-pwd-action { margin-top: 12px; }
</style>
