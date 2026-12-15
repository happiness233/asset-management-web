<script setup lang="ts">
/**
 * 注册页
 *
 * 两种账号类型：
 * - 个人用户：用户名 + 密码 + 手机号 + 图形验证码，注册即生效
 * - 企业用户：额外需要「平台邀请码」，注册后进入企业资质审核；
 *             统一社会信用代码与资质材料在「认证中心」提交，审核通过后才具备发布权限
 *
 * v5.99：短信验证码入口保留，**状态由后端下发**（GET /api/auth/sms/channel）。
 *        通道未接入时输入框锁住并展示原因，接入通信服务商后自动可用；
 *        注册仍以图形验证码为准，通道开启时服务端会额外强制校验短信码。
 *        图形验证码由服务端生成图片与一次性 token，在服务端校验且用后即失效，
 *        前端绝不拿到答案（见《06-后端待实现清单》A7/A8）。
 */
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import {
  register, checkUsername, checkPhone, checkInviteCode,
  generateImageCaptcha, verifyImageCaptcha, type ImageCaptcha,
  fetchSmsChannel, sendSmsCode, passwordPolicyError, getSecurityPolicy,
  type SmsChannel, type UserType
} from '@/api'
import { useUserStore } from '@/stores/user'
import { loadFeatures, featureLock } from '@/utils/features'
import { accountProfile, loadAccountProfiles } from '@/utils/account-profile'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const formRef = ref<FormInstance>()
const loading = ref(false)
const success = ref(false)
const registeredName = ref('')
const isEnterpriseReg = ref(false)

const form = ref({
  userType: 'PERSONAL' as UserType,
  username: '',
  phone: '',
  password: '',
  confirmPassword: '',
  realName: '',
  company: '',
  /** 企业专属 */
  inviteCode: '',
  contactTitle: '',
  agree: false,
  /** 图形验证码输入（不区分大小写） */
  captchaCode: ''
})

// ---------------- 图形验证码 ----------------
const captcha = ref<ImageCaptcha | null>(null)

interface CaptchaDecor {
  rotations: number[]
  colors: string[]
  lines: string[]
  dots: { x: number; y: number }[]
}

const CAPTCHA_COLORS = ['#1d4ed8', '#0f766e', '#b45309', '#9d174d']
const decor = ref<CaptchaDecor>({ rotations: [], colors: [], lines: [], dots: [] })

function buildDecor(n: number): CaptchaDecor {
  const rand = (min: number, max: number) => min + Math.random() * (max - min)
  return {
    rotations: Array.from({ length: n }, () => rand(-18, 18)),
    colors: Array.from({ length: n }, () =>
      CAPTCHA_COLORS[Math.floor(Math.random() * CAPTCHA_COLORS.length)]),
    lines: Array.from({ length: 3 }, () =>
      `M ${rand(0, 20).toFixed(0)} ${rand(6, 34).toFixed(0)} L ${rand(95, 120).toFixed(0)} ${rand(6, 34).toFixed(0)}`),
    dots: Array.from({ length: 12 }, () => ({ x: rand(4, 116), y: rand(4, 36) }))
  }
}

/** 生成新验证码：注册失败、点击图片、页面加载都会调用，保证一次一码 */
async function refreshCaptcha() {
  const res = await generateImageCaptcha()
  captcha.value = res
  // 服务端只返回图片，答案在服务端
  decor.value = buildDecor(res.text?.length ?? 4)
  form.value.captchaCode = ''
  formRef.value?.clearValidate(['captchaCode'])
}

// ---------------- 校验 ----------------
async function validateUsername(_r: unknown, value: string, callback: (e?: Error) => void) {
  if (!value) return callback(new Error('请输入用户名'))
  if (!/^[a-zA-Z][a-zA-Z0-9_]{3,19}$/.test(value)) {
    return callback(new Error('4-20 位，字母开头，可含数字与下划线'))
  }
  const res = await checkUsername(value)
  if (!res.available) return callback(new Error('该用户名已被注册'))
  callback()
}

async function validatePhone(_r: unknown, value: string, callback: (e?: Error) => void) {
  if (!value) return callback(new Error('请输入手机号'))
  if (!/^1[3-9]\d{9}$/.test(value)) return callback(new Error('手机号格式不正确'))
  const res = await checkPhone(value)
  if (!res.available) return callback(new Error('该手机号已注册'))
  callback()
}

async function validateInviteCode(_r: unknown, value: string, callback: (e?: Error) => void) {
  if (!value) return callback(new Error('企业注册需要平台邀请码'))
  const res = await checkInviteCode(value)
  if (!res.valid) return callback(new Error(res.message))
  callback()
}


function validateConfirm(_r: unknown, value: string, callback: (e?: Error) => void) {
  if (!value) return callback(new Error('请再次输入密码'))
  if (value !== form.value.password) return callback(new Error('两次输入的密码不一致'))
  callback()
}

/**
 * 密码强度：按服务端策略逐项打分，给用户实时反馈。
 * 与 passwordPolicyError / PasswordRules.assertStrong 同一套口径，避免指示器说"强"但提交被拒。
 * 4 项各 1 分：达标长度、字母+数字、特殊字符、长度≥12 或大小写混合。
 */
const passwordStrength = computed(() => {
  const pwd = form.value.password || ''
  const policy = getSecurityPolicy()
  if (!pwd) return { score: 0, label: '', level: '', checks: [] as { ok: boolean; text: string }[] }

  const checks = [
    { ok: pwd.length >= policy.passwordMinLength, text: `至少 ${policy.passwordMinLength} 位` },
    { ok: /[A-Za-z]/.test(pwd) && /\d/.test(pwd), text: '含字母与数字' },
    { ok: /[^A-Za-z0-9]/.test(pwd), text: '含特殊字符' },
    { ok: pwd.length >= 12 || (/[a-z]/.test(pwd) && /[A-Z]/.test(pwd)), text: '12 位以上或大小写混合' }
  ]
  const score = checks.filter((c) => c.ok).length
  const level = score <= 1 ? 'weak' : score === 2 ? 'fair' : score === 3 ? 'good' : 'strong'
  const label = { weak: '弱', fair: '一般', good: '强', strong: '很强' }[level]
  return { score, label, level, checks }
})

/** 密码强度校验：与服务端策略一致的最小长度/复杂度/禁弱口令 */
function validatePasswordStrong(_r: unknown, value: string, callback: (e?: Error) => void) {
  const err = passwordPolicyError(value)
  if (err) return callback(new Error(err))
  callback()
}

/** 单位名称：仅企业用户必填 */
function validateCompany(_r: unknown, value: string, callback: (e?: Error) => void) {
  if (!isEnt.value) return callback()
  if (!value || !value.trim()) return callback(new Error('请输入单位名称'))
  callback()
}

async function validateCaptcha(_r: unknown, value: string, callback: (e?: Error) => void) {
  if (!value) return callback(new Error('请输入图形验证码'))
  if (!captcha.value) return callback(new Error('图形验证码已失效，请点击图片刷新'))
  const res = await verifyImageCaptcha(captcha.value.id, value)
  if (!res.valid) return callback(new Error(res.message))
  callback()
}

// ---------------- 短信验证码（通道未接入时锁定并显示原因） ----------------
/**
 * 状态由后端下发，不在前端写死：
 * 现在 configured=false → 输入框锁住、按钮禁用、下方展示 reason；
 * 将来接上通信服务商（改 app.sms.* 配置）后，这里自动变为可用，不用改页面。
 */
const smsChannel = ref<SmsChannel | null>(null)
const smsCode = ref('')
const smsSending = ref(false)
const smsCountdown = ref(0)
let smsTimer: ReturnType<typeof setInterval> | undefined

const smsLocked = computed(() => !smsChannel.value?.configured)
const smsReason = computed(
  () => smsChannel.value?.reason || '短信通道尚未接入通信服务商，验证码暂无法下发'
)

async function loadSmsChannel() {
  try {
    smsChannel.value = await fetchSmsChannel()
  } catch {
    // 接口挂了也不能让注册页白屏：按"未接入"处理并给出通用原因
    smsChannel.value = {
      configured: false,
      reason: '短信通道状态获取失败，请使用图形验证码完成注册',
      codeMinutes: 5,
      resendSeconds: 60
    }
  }
}

function startSmsCountdown(seconds: number) {
  smsCountdown.value = Math.max(1, seconds)
  if (smsTimer) clearInterval(smsTimer)
  smsTimer = setInterval(() => {
    smsCountdown.value -= 1
    if (smsCountdown.value <= 0 && smsTimer) {
      clearInterval(smsTimer)
      smsTimer = undefined
    }
  }, 1000)
}

async function onSendSms() {
  if (smsLocked.value) {
    ElMessage.warning(smsReason.value)
    return
  }
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) {
    ElMessage.warning('请先填写正确的手机号')
    return
  }
  smsSending.value = true
  try {
    const res = await sendSmsCode(form.value.phone, 'REGISTER')
    ElMessage.success('验证码已发送，请注意查收')
    startSmsCountdown(res.resendSeconds || smsChannel.value?.resendSeconds || 60)
  } catch (e) {
    ElMessage.error((e as Error).message || '发送失败')
  } finally {
    smsSending.value = false
  }
}

const isEnt = computed(() => form.value.userType === 'ENTERPRISE')
/** 注册页账号类型展示：后端下发命名与能力，内部 userType 码不变 */
const personalProfile = computed(() => accountProfile('PERSONAL'))
const enterpriseProfile = computed(() => accountProfile('ENTERPRISE'))

/** 注册开关：个人与企业各自独立；停用的类型在类型卡上标记，表单换成维护提示 */
const regLock = computed(() => featureLock(isEnt.value ? 'REGISTER_ENTERPRISE' : 'REGISTER_PERSONAL'))
const personalPaused = computed(() => featureLock('REGISTER_PERSONAL').locked)
const enterprisePaused = computed(() => featureLock('REGISTER_ENTERPRISE').locked)

const rules = computed<FormRules>(() => ({
  username: [{ validator: validateUsername, trigger: 'blur' }],
  phone: [{ validator: validatePhone, trigger: 'blur' }],
  // 密码规则走服务端策略（passwordPolicyError），与改密/重置一致，不再硬编码 6-20 位
  password: [{ validator: validatePasswordStrong, trigger: 'blur' }],
  confirmPassword: [{ validator: validateConfirm, trigger: 'blur' }],
  // 注意：必填校验一律交给自定义 validator，不要再加 required: true，
  // 否则两项同时存在会导致标签前的必填星号错位
  // realName 选填（有独立实名认证流程），不设校验规则
  company: [{ validator: validateCompany, trigger: 'blur' }],
  inviteCode: isEnt.value ? [{ validator: validateInviteCode, trigger: 'blur' }] : [],
  captchaCode: [{ validator: validateCaptcha, trigger: 'blur' }]
}))

/** 切换账号类型时清空企业专属字段的校验状态 */
function onTypeChange() {
  formRef.value?.clearValidate(['realName', 'company', 'inviteCode'])
}

// ---------------- 提交 ----------------
async function onSubmit() {
  // 开关兜底：按钮已禁用，但缓存过期/状态刚变时仍要拦一道，文案与服务端一致
  if (regLock.value.locked) {
    ElMessage.warning(regLock.value.shortTip || '当前注册暂未开放')
    return
  }
  if (!formRef.value) return
  if (!form.value.agree) {
    ElMessage.warning('请先阅读并同意《用户服务协议》与《隐私政策》')
    return
  }
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    loading.value = true
    try {
      const res = await register({
        userType: form.value.userType,
        username: form.value.username,
        password: form.value.password,
        phone: form.value.phone,
        nickname: isEnt.value ? form.value.company : form.value.realName,
        realName: isEnt.value ? form.value.contactTitle : form.value.realName,
        company: isEnt.value ? form.value.company : undefined,
        inviteCode: isEnt.value ? form.value.inviteCode : undefined,
        contactTitle: isEnt.value ? form.value.contactTitle : undefined
      }, { id: captcha.value?.id || '', code: form.value.captchaCode },
      smsLocked.value ? undefined : smsCode.value.trim())
      userStore.setLoginState(res)
      registeredName.value = res.user.nickname
      isEnterpriseReg.value = res.user.role === 'ENTERPRISE'
      success.value = true
      ElMessage.success(isEnterpriseReg.value ? '注册成功，资质待审核' : '注册成功')
    } catch (e) {
      // 失败后强制换一张：验证码一次一码，且避免用户对着失效的图反复试
      await refreshCaptcha()
      ElMessage.error((e as Error).message || '注册失败')
    } finally {
      loading.value = false
    }
  })
}

onMounted(() => {
  // 支持 /register?type=enterprise 直接进入企业注册
  if (route.query.type === 'enterprise') {
    form.value.userType = 'ENTERPRISE'
  }
  refreshCaptcha()
  loadSmsChannel()
  void loadFeatures()
  void loadAccountProfiles()
})
</script>

<template>
  <div class="reg">
    <!-- 注册成功：整页只留成功卡片，不再显示注册流程与输入框 -->
    <div v-if="success" class="reg-success-page">
      <el-result
        :icon="isEnterpriseReg ? 'info' : 'success'"
        :title="isEnterpriseReg ? '企业账号注册成功' : '注册成功'"
        :sub-title="`欢迎你，${registeredName}`"
      >
        <template #extra>
          <p class="success-tip">
            <template v-if="isEnterpriseReg">
              账号已创建并自动登录。企业资质正在审核中（通常 1 个工作日内完成），<br />
              <b>审核通过后即可发布资产</b>；审核结果会在「系统消息」中通知你。<br />
              期间你可以正常浏览资产、提交意向与关注资产。
            </template>
            <template v-else>
              账号已创建并自动登录。<br />
              现在可以浏览资产、提交意向，或在个人中心查看处理进度。
            </template>
          </p>
          <el-button type="primary" @click="router.push('/my')">进入个人中心</el-button>
          <el-button @click="router.push('/listings')">去资产大厅</el-button>
        </template>
      </el-result>
    </div>

    <div v-else class="reg-box">
      <!-- 左侧：价值说明 -->
      <aside class="intro">
        <router-link to="/" class="brand">
          <span class="logo-mark">资</span>
          <span>资产处置平台</span>
        </router-link>

        <h2>注册账号，开启资产对接</h2>
        <ul class="benefits">
          <li>
            <el-icon><Search /></el-icon>
            <div>
              <b>全量资产随时查</b>
              <p>出售、招商、司法拍卖三类资产，按类型/地区/价格精准筛选</p>
            </div>
          </li>
          <li>
            <el-icon><Promotion /></el-icon>
            <div>
              <b>一键提交意向</b>
              <p>无需反复打电话，留资后由专属运营 1 个工作日内对接</p>
            </div>
          </li>
          <li>
            <el-icon><Clock /></el-icon>
            <div>
              <b>进度可追溯</b>
              <p>在「我的意向」查看每条线索的处理进度与跟进记录</p>
            </div>
          </li>
          <li>
            <el-icon><Bell /></el-icon>
            <div>
              <b>法拍不错过</b>
              <p>报名参拍、保证金与开拍时间提醒，风险提示一目了然</p>
            </div>
          </li>
        </ul>

        <p class="intro-foot">
          法拍信息以法院公告为准，平台不代收交易资金。
        </p>
      </aside>

      <!-- 右侧：注册表单 -->
      <main class="form-area">
        <!-- 公共：标题 + 账号类型选择。无论哪类被停用都要能切换，否则停一类就把另一类也锁死了 -->
        <h1>注册新账号</h1>
        <p class="sub">
          已有账号？
          <router-link to="/login" class="link">直接登录</router-link>
        </p>

        <div class="type-select" :data-usertype="form.userType">
          <div
            class="type-item"
            :class="{ active: form.userType === 'PERSONAL' }"
            @click="form.userType = 'PERSONAL'; onTypeChange()"
          >
            <el-icon class="type-icon"><User /></el-icon>
            <div>
              <b>{{ personalProfile.name }}</b>
              <p>{{ personalProfile.capabilities.join(' · ') }}</p>
              <span v-if="personalPaused" class="type-paused">暂停注册</span>
            </div>
          </div>
          <div
            class="type-item"
            :class="{ active: form.userType === 'ENTERPRISE' }"
            @click="form.userType = 'ENTERPRISE'; onTypeChange()"
          >
            <el-icon class="type-icon"><OfficeBuilding /></el-icon>
            <div>
              <b>{{ enterpriseProfile.name }}</b>
              <p>{{ enterpriseProfile.capabilities.join(' · ') }}</p>
              <span v-if="enterprisePaused" class="type-paused">暂停注册</span>
            </div>
          </div>
        </div>

        <!-- 当前选中类型被停用：整块表单换成维护提示，不再显示输入框与残留校验红字 -->
        <template v-if="regLock.locked">
          <div class="reg-paused">
            <div class="rp-icon" aria-hidden="true">
              <svg viewBox="0 0 48 48" fill="none">
                <circle cx="24" cy="24" r="16" stroke="currentColor" stroke-width="2"/>
                <path d="M24 15v10M24 30v.5" stroke="currentColor" stroke-width="3" stroke-linecap="round"/>
              </svg>
            </div>
            <h2 class="rp-title">注册暂停中</h2>
            <p class="rp-sub">{{ regLock.bannerTip || '当前类型注册暂未开放，已有账号可正常登录。' }}</p>
            <div v-if="regLock.reason" class="rp-box">
              <span class="rp-label">维护原因</span>
              <span class="rp-text">{{ regLock.reason }}</span>
            </div>
            <div v-if="regLock.eta" class="rp-box">
              <span class="rp-label">预计恢复</span>
              <span class="rp-text">{{ regLock.eta }}</span>
            </div>
            <div class="rp-actions">
              <router-link to="/login" class="rp-btn">已有账号，直接登录</router-link>
              <router-link to="/" class="rp-btn ghost">返回首页</router-link>
            </div>
          </div>
        </template>

        <template v-else>
          <!-- 企业注册说明 -->
          <el-alert
            v-if="isEnt"
            type="warning"
            :closable="false"
            show-icon
            class="ent-note"
          >
            <template #title>企业账号需持平台邀请码注册，注册后需通过资质审核</template>
            <template #default>
              邀请码由平台业务对接人定向发放。审核通过后你将获得 <b>发布资产</b> 的权限。
            </template>
          </el-alert>

          <el-form
            ref="formRef"
            :model="form"
            :rules="rules"
            label-position="top"
            class="reg-form"
            @submit.prevent
          >
            <el-form-item label="用户名" prop="username">
              <el-input
                v-model="form.username"
                size="large"
                placeholder="字母开头，4-20 位，用于登录"
                clearable
              />
            </el-form-item>

            <el-form-item v-if="isEnt" label="单位名称" prop="company">
              <el-input v-model="form.company" size="large" placeholder="营业执照上的单位全称" />
            </el-form-item>

            <el-form-item v-if="!isEnt" label="真实姓名（选填）" prop="realName">
              <el-input v-model="form.realName" size="large" placeholder="可稍后在认证中心完成实名认证" />
            </el-form-item>

            <el-form-item v-if="isEnt" label="平台邀请码" prop="inviteCode">
              <el-input
                v-model="form.inviteCode"
                size="large"
                placeholder="请输入业务对接人提供的邀请码"
                clearable
              />
            </el-form-item>

            <el-form-item v-if="isEnt" label="联系人职务">
              <el-input
                v-model="form.contactTitle"
                size="large"
                placeholder="如 资产部经理（选填）"
                clearable
              />
            </el-form-item>

            <el-form-item label="手机号" prop="phone">
              <el-input
                v-model="form.phone"
                size="large"
                placeholder="用于接收意向对接通知"
                maxlength="11"
                clearable
              />
            </el-form-item>

            <el-form-item label="密码" prop="password">
              <div class="password-field">
                <el-input
                  v-model="form.password"
                  type="password"
                  size="large"
                  show-password
                  placeholder="至少 8 位，含字母、数字与特殊字符"
                />
                <div v-if="form.password" class="strength-meter">
                  <div class="strength-bars">
                    <span
                      v-for="i in 4"
                      :key="i"
                      class="strength-bar"
                      :class="[passwordStrength.level, { filled: i <= passwordStrength.score }]"
                    />
                  </div>
                  <span class="strength-label" :class="passwordStrength.level">
                    强度：{{ passwordStrength.label }}
                  </span>
                </div>
                <div v-if="form.password" class="strength-tips">
                  <span
                    v-for="c in passwordStrength.checks"
                    :key="c.text"
                    :class="c.ok ? 'ok' : 'pending'"
                  >{{ c.ok ? '✓' : '○' }} {{ c.text }}</span>
                  <span v-if="!passwordPolicyError(form.password)" class="ok">✓ 可以用来注册</span>
                </div>
              </div>
            </el-form-item>

            <el-form-item label="确认密码" prop="confirmPassword">
              <el-input
                v-model="form.confirmPassword"
                type="password"
                size="large"
                show-password
                placeholder="请再次输入密码"
              />
            </el-form-item>

            <el-form-item label="图形验证码" prop="captchaCode">
              <div class="captcha-row">
                <el-input
                  v-model="form.captchaCode"
                  size="large"
                  placeholder="请输入图中字符"
                  maxlength="4"
                  clearable
                  @keyup.enter="onSubmit"
                />
                <div
                  v-if="captcha"
                  class="captcha-box"
                  :data-code="captcha.text"
                  title="看不清？点击换一张"
                  @click="refreshCaptcha"
                >
                  <!-- 真实模式：服务端渲染好的图片，页面拿不到答案 -->
                  <img
                    v-if="captcha.image"
                    :src="captcha.image"
                    class="captcha-img"
                    alt="图形验证码"
                  />
                  <svg v-else viewBox="0 0 120 40" width="120" height="40" aria-label="图形验证码">
                    <rect x="0" y="0" width="120" height="40" fill="#f1f5f9" />
                    <path
                      v-for="(d, i) in decor.lines"
                      :key="'line' + i"
                      :d="d"
                      stroke="#cbd5e1"
                      stroke-width="1"
                      fill="none"
                    />
                    <circle
                      v-for="(p, i) in decor.dots"
                      :key="'dot' + i"
                      :cx="p.x"
                      :cy="p.y"
                      r="1"
                      fill="#94a3b8"
                    />
                    <text
                      v-for="(ch, i) in (captcha.text || '').split('')"
                      :key="'ch' + i"
                      :x="12 + i * 27"
                      y="28"
                      :fill="decor.colors[i]"
                      :transform="`rotate(${decor.rotations[i]} ${18 + i * 27} 20)`"
                      font-family="Consolas, Monaco, monospace"
                      font-size="24"
                      font-weight="bold"
                    >{{ ch }}</text>
                  </svg>
                </div>
                <div v-else class="captcha-box captcha-loading">加载中…</div>
              </div>
              <p class="captcha-hint">点击图片可换一张，不区分大小写</p>
            </el-form-item>

            <!-- 短信通道：状态由后端下发。未接入时输入框锁住并展示原因；
                 接上通信服务商后自动可用，不需要改这一页 -->
            <el-form-item>
              <template #label>
                <span class="sms-label">
                  短信验证码
                  <el-tag v-if="smsLocked" size="small" type="info" effect="plain">未接入</el-tag>
                  <el-tag v-else size="small" type="success" effect="plain">已开启</el-tag>
                </span>
              </template>
              <div class="sms-row">
                <el-input
                  v-model="smsCode"
                  :disabled="smsLocked"
                  size="large"
                  maxlength="6"
                  placeholder="6 位数字验证码"
                />
                <el-button
                  size="large"
                  :disabled="smsLocked || smsCountdown > 0"
                  :loading="smsSending"
                  @click="onSendSms"
                >
                  {{ smsCountdown > 0 ? `${smsCountdown}s 后重发` : '获取验证码' }}
                </el-button>
              </div>
              <p class="sms-hint" :class="{ 'is-locked': smsLocked }">
                {{ smsLocked ? smsReason : '验证码 5 分钟内有效，注册时由服务端校验' }}
              </p>
            </el-form-item>


            <el-form-item>
              <el-checkbox v-model="form.agree">
                我已阅读并同意
                <a class="link" href="javascript:void(0)">《用户服务协议》</a>
                与
                <a class="link" href="javascript:void(0)">《隐私政策》</a>
              </el-checkbox>
            </el-form-item>

            <el-button
              type="primary"
              size="large"
              class="submit"
              :loading="loading"
              @click="onSubmit"
            >
              {{ isEnt ? '提交企业注册' : '注 册' }}
            </el-button>

            <el-alert type="info" :closable="false" class="note">
              <template #title>
                {{ smsLocked
                  ? '短信通道未接入，注册使用图形验证码。'
                  : '短信通道已开启，注册会同时校验图形与短信验证码。' }}
              </template>
            </el-alert>
          </el-form>
        </template>
      </main>
    </div>
  </div>
</template>

<style scoped>
/* 密码强度指示 */
.password-field {
  width: 100%;
}

.strength-meter {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 8px;
}

.strength-bars {
  display: flex;
  flex: 1;
  gap: 4px;
}

.strength-bar {
  flex: 1;
  height: 4px;
  border-radius: 2px;
  background: #e2e8f0;
  transition: background 0.2s;
}

.strength-bar.filled.weak { background: #ef4444; }
.strength-bar.filled.fair { background: #f59e0b; }
.strength-bar.filled.good { background: #10b981; }
.strength-bar.filled.strong { background: #059669; }

.strength-label {
  font-size: 12px;
  white-space: nowrap;
}
.strength-label.weak { color: #ef4444; }
.strength-label.fair { color: #f59e0b; }
.strength-label.good { color: #10b981; }
.strength-label.strong { color: #059669; }

.strength-tips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.5;
}
.strength-tips .ok { color: #059669; }
.strength-tips .pending { color: #94a3b8; }

.reg {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #0f172a 0%, #1e3a8a 60%, #1d4ed8 100%);
  padding: 32px 24px;
}

.reg-box {
  width: 100%;
  max-width: 960px;
  background: #fff;
  border-radius: 12px;
  overflow: hidden;
  display: grid;
  grid-template-columns: 380px 1fr;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.32);
}

/* 注册成功：只留一张居中的白卡片，不显示注册流程与输入框 */
.reg-success-page {
  width: 100%;
  max-width: 620px;
  background: #fff;
  border-radius: 12px;
  padding: 48px 32px;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.32);
}

/* 左侧 */
.intro {
  background: linear-gradient(160deg, #1e293b 0%, #1e3a8a 100%);
  color: #e2e8f0;
  padding: 32px 28px;
  display: flex;
  flex-direction: column;
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 17px;
  font-weight: 600;
  color: #fff;
}

.logo-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: var(--ap-radius);
  background: var(--ap-primary);
  font-size: 16px;
}

.intro h2 {
  margin: 26px 0 20px;
  font-size: 20px;
  line-height: 1.5;
  color: #fff;
}

.benefits {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.benefits li {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}

.benefits .el-icon {
  font-size: 20px;
  color: #60a5fa;
  margin-top: 2px;
  flex-shrink: 0;
}

.benefits b {
  color: #fff;
  font-size: 14px;
}

.benefits p {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: #94a3b8;
}

.intro-foot {
  margin: auto 0 0;
  font-size: 12px;
  color: #64748b;
  line-height: 1.7;
}

/* 右侧 */
.form-area {
  padding: 32px 40px 28px;
}

/* 注册停用：整块表单换成维护提示 */
.reg-paused {
  padding: 24px 8px 8px;
  text-align: center;
}
.rp-icon {
  width: 64px; height: 64px; margin: 0 auto 18px;
  border-radius: 50%; display: grid; place-items: center;
  background: #eff6ff; color: var(--ap-primary, #1d4ed8);
}
.rp-icon svg { width: 34px; height: 34px; }
.rp-title { margin: 0 0 10px; font-size: 20px; }
.type-paused {
  display: inline-block; margin-top: 5px; padding: 2px 8px;
  border-radius: 10px; background: #fef3c7; color: #b45309;
  font-size: 11px; font-weight: 500;
}
.rp-sub {
  margin: 0 0 20px; font-size: 13px; line-height: 1.7;
  color: var(--ap-text-secondary);
}
.rp-box {
  display: flex; gap: 10px; align-items: flex-start; text-align: left;
  padding: 10px 12px; margin-bottom: 10px; border: 1px solid var(--ap-border);
  border-radius: 8px; background: #fafbfc; font-size: 13px; line-height: 1.6;
}
.rp-label { flex: 0 0 64px; color: var(--ap-text-secondary); }
.rp-text { flex: 1; color: var(--ap-text); }
.rp-actions { margin-top: 20px; display: flex; gap: 10px; justify-content: center; }
.rp-btn {
  display: inline-block; padding: 9px 20px; border-radius: 8px;
  background: var(--ap-primary, #1d4ed8); color: #fff; font-size: 13px; text-decoration: none;
}
.rp-btn.ghost { background: #fff; color: var(--ap-text); border: 1px solid var(--ap-border); }

.form-area h1 {
  margin: 0 0 6px;
  font-size: 22px;
}

.sub {
  margin: 0 0 20px;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.link {
  color: var(--ap-primary);
}

.link:hover {
  text-decoration: underline;
}

/* 账号类型 */
.type-select {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  margin-bottom: 20px;
}

.type-item {
  display: flex;
  gap: 10px;
  align-items: center;
  border: 1px solid var(--ap-border);
  border-radius: var(--ap-radius);
  padding: 12px 14px;
  cursor: pointer;
  transition: all 0.15s;
}

.type-item:hover {
  border-color: var(--ap-primary-light);
}

.type-item.active {
  border-color: var(--ap-primary);
  background: #eff6ff;
  box-shadow: 0 0 0 1px var(--ap-primary) inset;
}

.type-icon {
  font-size: 22px;
  color: var(--ap-primary);
}

.type-item b {
  font-size: 14px;
}

.type-item p {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.reg-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.sms-row {
  display: flex;
  gap: 10px;
  align-items: center;
  width: 100%;
}

.sms-row :deep(.el-input) {
  flex: 1;
}

.captcha-row {
  display: flex;
  gap: 10px;
  align-items: center;
  width: 100%;
}

.captcha-row :deep(.el-input) {
  flex: 1;
}

.captcha-box {
  flex: 0 0 120px;
  width: 120px;
  height: 40px;
  border: 1px solid var(--ap-border);
  border-radius: var(--ap-radius);
  overflow: hidden;
  cursor: pointer;
  line-height: 40px;
  text-align: center;
  background: #f1f5f9;
  user-select: none;
}

.captcha-box svg {
  display: block;
}

/* 服务端返回的图片验证码 */
.captcha-img {
  display: block;
  width: 120px;
  height: 40px;
  object-fit: cover;
}

.captcha-box.captcha-loading {
  cursor: default;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.captcha-hint,
.sms-hint {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
  line-height: 1.6;
}

/* 锁定时用暖色，和"填写提示"区分开：这不是用户做错了什么，是通道没接 */
.sms-hint.is-locked {
  color: var(--el-color-warning);
}

.sms-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.submit {
  width: 100%;
  margin-top: 4px;
}

.note {
  margin-top: 16px;
}

.ent-note {
  margin-bottom: 18px;
  align-items: flex-start;
}

.ent-note :deep(.el-alert__content) {
  line-height: 1.8;
}

.ent-note :deep(.el-alert__title) {
  font-size: 13px;
}

.success-tip {
  margin: 0 0 16px;
  color: var(--ap-text-secondary);
  line-height: 1.9;
}

@media (max-width: 880px) {
  .reg-box {
    grid-template-columns: 1fr;
    max-width: 520px;
  }
  .intro {
    padding: 24px;
  }
  .benefits,
  .intro-foot {
    display: none;
  }
  .intro h2 {
    margin: 16px 0 0;
    font-size: 17px;
  }
  .form-area {
    padding: 24px;
  }
}
</style>
