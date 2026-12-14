<script setup lang="ts">
/**
 * 登录页
 *
 * 账号来自数据库，由 POST /api/auth/login 校验并返回 token。
 */
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { recoverSystemAccount, requestMyUnban } from '@/api'
import { loadFeatures, featureLock } from '@/utils/features'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const formRef = ref<FormInstance>()
const loading = ref(false)
const form = ref({ username: '', password: '' })

/** 登录开关：停用时主登录按钮锁显示「暂不开放」，改用下方独立的管理员入口 */
const loginLock = computed(() => featureLock('SITE_LOGIN'))
onMounted(() => { void loadFeatures() })

const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

/** 登录成功后的路由分流：主登录与管理入口共用 */
function afterLogin(res: Awaited<ReturnType<typeof userStore.login>>) {
  ElMessage.success(`欢迎回来，${res.user.nickname}`)
  const redirect = route.query.redirect as string | undefined
  if (redirect) {
    router.push(redirect)
  } else if (res.user.adminRole === 'SYSTEM') {
    // 职责分离：系统管理员登录后直接进入账号治理页，而不是业务工作台
    router.push('/admin/admins')
  } else {
    router.push(res.user.role === 'ADMIN' ? '/admin/dashboard' : '/')
  }
}

async function onLogin() {
  // 开关兜底：按钮已禁用，但缓存过期/状态刚变时仍要拦一道
  if (loginLock.value.locked) {
    ElMessage.warning(loginLock.value.shortTip || '登录暂不开放')
    return
  }
  if (!formRef.value) return
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    loading.value = true
    try {
      afterLogin(await userStore.login(form.value.username, form.value.password))
    } catch (e) {
      ElMessage.error((e as Error).message || '登录失败')
    } finally {
      loading.value = false
    }
  })
}

// ---------------- 系统管理员专用登录（登录开关停用时进后台改开关） ----------------
// 与「管理员应急恢复」彻底分开：这个是正常登录（只走 /auth/login），
// 应急恢复是忘记密码/被锁定时的双人重置密码。后端对 SITE_LOGIN 停用时仍放行 SYSTEM，
// 普通账号即使填进这里也会被 423 拒绝——所以入口可以公开，能力仅限 SYSTEM。
const adminLoginVisible = ref(false)
const adminLoading = ref(false)
const adminForm = ref({ username: '', password: '' })

async function onAdminLogin() {
  if (!adminForm.value.username.trim() || !adminForm.value.password) {
    ElMessage.warning('请输入系统管理员账号与密码')
    return
  }
  adminLoading.value = true
  try {
    const res = await userStore.login(adminForm.value.username, adminForm.value.password)
    if (res.user.adminRole !== 'SYSTEM') {
      ElMessage.error('该入口仅供系统管理员（SYSTEM）使用')
      await userStore.logout()
      return
    }
    adminLoginVisible.value = false
    afterLogin(res)
  } catch (e) {
    ElMessage.error((e as Error).message || '管理员登录失败')
  } finally {
    adminLoading.value = false
  }
}

// ---------------- 应急恢复（SYSTEM 被锁死时的离线双人恢复） ----------------
const recoverVisible = ref(false)
const recoverSaving = ref(false)
const recoverForm = ref({
  // 不预填账号：SYSTEM 账号名由平台自己决定
  username: '',
  code: '',
  approverUsername: '',
  approverPassword: '',
  newPassword: ''
})

async function submitRecover() {
  recoverSaving.value = true
  try {
    await recoverSystemAccount(recoverForm.value)
    ElMessage.success('系统管理员密码已重置并解除锁定，请使用新密码登录')
    recoverVisible.value = false
    form.value.username = recoverForm.value.username
    form.value.password = recoverForm.value.newPassword
  } catch (e) {
    ElMessage.error((e as Error).message || '恢复失败')
  } finally {
    recoverSaving.value = false
  }
}

// ---------------- 被封禁账号自助申诉 ----------------
const unbanVisible = ref(false)
const unbanSaving = ref(false)
const unbanForm = ref({ username: '', password: '', reason: '' })

function openUnban() {
  unbanForm.value = { username: form.value.username, password: '', reason: '' }
  unbanVisible.value = true
}

async function submitUnban() {
  if (!unbanForm.value.username.trim() || !unbanForm.value.password) {
    ElMessage.warning('请输入本人用户名与密码')
    return
  }
  if (!unbanForm.value.reason.trim()) {
    ElMessage.warning('请填写解封理由')
    return
  }
  unbanSaving.value = true
  try {
    await requestMyUnban(unbanForm.value.username, unbanForm.value.password, unbanForm.value.reason)
    ElMessage.success('解封申请已提交，请等待平台复核')
    unbanVisible.value = false
  } catch (e) {
    ElMessage.error((e as Error).message || '提交失败')
  } finally {
    unbanSaving.value = false
  }
}
</script>

<template>
  <div class="login">
    <div class="login-box">
      <div class="brand">
        <span class="logo-mark">资</span>
        <div>
          <h1>资产处置平台</h1>
          <p>出售 · 招商 · 司法拍卖</p>
        </div>
      </div>

      <el-alert
        v-if="route.query.needAdmin"
        type="warning"
        :closable="false"
        show-icon
        title="该页面需要管理员权限，请使用管理员账号登录"
        class="need-admin"
      />
      <el-alert
        v-if="route.query.idle"
        type="warning"
        :closable="false"
        show-icon
        title="登录已超时或账号状态已变更，请重新登录"
        class="need-admin"
      />

      <!-- 登录停用：不显示输入框，整块换成维护提示；管理员入口保留在维护块内 -->
      <div v-if="loginLock.locked" class="login-paused">
        <div class="lp-icon" aria-hidden="true">
          <svg viewBox="0 0 48 48" fill="none">
            <circle cx="24" cy="24" r="16" stroke="currentColor" stroke-width="2"/>
            <path d="M24 15v10M24 30v.5" stroke="currentColor" stroke-width="3" stroke-linecap="round"/>
          </svg>
        </div>
        <h2 class="lp-title">登录暂停中</h2>
        <p class="lp-sub">{{ loginLock.bannerTip || '登录暂不开放，请稍后再试。' }}</p>
        <div v-if="loginLock.reason" class="lp-box">
          <span class="lp-label">维护原因</span>
          <span class="lp-text">{{ loginLock.reason }}</span>
        </div>
        <div v-if="loginLock.eta" class="lp-box">
          <span class="lp-label">预计恢复</span>
          <span class="lp-text">{{ loginLock.eta }}</span>
        </div>
        <el-button type="primary" class="lp-admin-btn" @click="adminLoginVisible = true">
          系统管理员登录 →
        </el-button>
        <p class="lp-hint">仅系统管理员可借此进入后台调整开关</p>
      </div>

      <el-form v-else ref="formRef" :model="form" :rules="rules" label-position="top" @keyup.enter="onLogin">
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" size="large" placeholder="请输入用户名" clearable>
            <template #prefix><el-icon><User /></el-icon></template>
          </el-input>
        </el-form-item>

        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            size="large"
            placeholder="请输入密码"
            show-password
          >
            <template #prefix><el-icon><Lock /></el-icon></template>
          </el-input>
        </el-form-item>

        <el-button type="primary" size="large" class="submit" :loading="loading" @click="onLogin">
          登 录
        </el-button>
      </el-form>

      <!-- 注册已接通真实接口，两种模式下都保留入口 -->
      <div class="reg-entry">
        还没有账号？
        <router-link to="/register" class="link">免费注册</router-link>
        <span class="sep">·</span>
        <router-link to="/forgot-password" class="link">忘记密码？</router-link>
      </div>
      <div class="reg-entry unban-entry">
        <el-button text type="primary" size="small" @click="openUnban">账号被封禁？申请解封</el-button>
      </div>

      <div class="back">
        <router-link to="/">← 返回首页</router-link>
        <!-- /api/auth/recover-system：SYSTEM 被锁死时唯一能自救的入口 -->
        <el-button
          text
          type="primary"
          size="small"
          class="recover-link"
          @click="recoverVisible = true"
        >
          管理员应急恢复
        </el-button>
      </div>
    </div>

    <!-- 系统管理员专用登录：登录开关停用时进后台改开关，与应急恢复（重置密码）分开 -->
    <el-dialog v-model="adminLoginVisible" title="系统管理员登录" width="440px" align-center class="ap-modal">
      <el-alert type="info" :closable="false" class="admin-login-tip">
        <template #title>仅系统管理员（SYSTEM）可用；用于站点登录停用时进入后台调整开关。</template>
      </el-alert>
      <el-form label-width="88px" @keyup.enter="onAdminLogin">
        <el-form-item label="管理员账号">
          <el-input v-model="adminForm.username" placeholder="SYSTEM 管理员登录账号" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="adminForm.password" type="password" show-password placeholder="请输入密码" autocomplete="current-password" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="adminLoginVisible = false">取消</el-button>
        <el-button type="primary" :loading="adminLoading" @click="onAdminLogin">登录</el-button>
      </template>
    </el-dialog>

    <!-- 应急恢复：恢复码 + 另一名高级管理员（双人） -->
    <el-dialog v-model="recoverVisible" title="管理员应急恢复" width="560px" align-center class="ap-modal">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="用于系统管理员忘记密码或被锁定：恢复码由系统管理员在后台「管理员管理」页生成并离线保存，需另一名高级管理员确认（双人）"
        class="need-admin"
      />
      <el-form label-width="112px">
        <el-form-item label="系统管理员账号">
          <el-input v-model="recoverForm.username" placeholder="系统管理员（SYSTEM）登录账号" />
        </el-form-item>
        <el-form-item label="恢复码">
          <el-input v-model="recoverForm.code" placeholder="RC-XXXX-XXXX-XXXX" />
        </el-form-item>
        <el-form-item label="复核管理员">
          <el-input v-model="recoverForm.approverUsername" placeholder="超级管理员（SUPER）账号，不能是本人" />
        </el-form-item>
        <el-form-item label="复核人密码">
          <el-input v-model="recoverForm.approverPassword" type="password" show-password placeholder="用于确认复核人身份" />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input v-model="recoverForm.newPassword" type="password" show-password placeholder="至少 8 位，含字母、数字与特殊字符" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="recoverVisible = false">取消</el-button>
        <el-button type="primary" :loading="recoverSaving" @click="submitRecover">确认恢复</el-button>
      </template>
    </el-dialog>

    <!-- 被封禁账号自助申诉：匿名，凭本人凭据提交，复核仍在后台 -->
    <el-dialog v-model="unbanVisible" title="申请解封" width="560px" align-center class="ap-modal">
      <p class="unban-tip">账号被封禁期间无法登录，请填写本人用户名与登录密码，并说明解封理由。申请提交后由平台复核，结果会通过站内信通知。</p>
      <el-form label-width="96px">
        <el-form-item label="用户名">
          <el-input v-model="unbanForm.username" placeholder="本人登录账号" />
        </el-form-item>
        <el-form-item label="登录密码">
          <el-input v-model="unbanForm.password" type="password" show-password placeholder="仅用于核验本人身份" />
        </el-form-item>
        <el-form-item label="解封理由">
          <el-input v-model="unbanForm.reason" type="textarea" :rows="3" placeholder="请说明情况与后续使用承诺" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="unbanVisible = false">取消</el-button>
        <el-button type="primary" :loading="unbanSaving" @click="submitUnban">提交申请</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.login {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #0f172a 0%, #1e3a8a 60%, #1d4ed8 100%);
  padding: 24px;
}

.login-box {
  width: 560px;
  max-width: 100%;
  background: #fff;
  border-radius: 10px;
  padding: 32px;
  box-shadow: 0 20px 50px rgba(0, 0, 0, 0.28);
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 24px;
}

.logo-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 8px;
  background: var(--ap-primary);
  color: #fff;
  font-size: 22px;
  flex-shrink: 0;
}

.brand h1 {
  margin: 0;
  font-size: 19px;
  color: var(--ap-text);
}

.brand p {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.need-admin {
  margin-bottom: 16px;
}

.submit {
  width: 100%;
  margin-top: 4px;
}


.reg-entry .sep {
  margin: 0 6px;
  color: var(--ap-text-secondary);
}

.reg-entry {
  margin-top: 16px;
  text-align: center;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.link {
  color: var(--ap-primary);
  font-weight: 500;
}

.link:hover {
  text-decoration: underline;
}

.unban-entry {
  margin-top: 4px;
}

.unban-tip {
  margin: 0 0 16px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--ap-text-secondary);
}








.back {
  margin-top: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  font-size: 13px;
}

.recover-link {
  font-size: 12px;
}

.back a {
  color: var(--ap-text-secondary);
}

.back a:hover {
  color: var(--ap-primary);
}

/* 登录停用：整块换成维护提示 */
.login-paused { text-align: center; padding: 8px 4px 4px; }
.lp-icon {
  width: 60px; height: 60px; margin: 0 auto 16px;
  border-radius: 50%; display: grid; place-items: center;
  background: #eff6ff; color: var(--ap-primary, #1d4ed8);
}
.lp-icon svg { width: 32px; height: 32px; }
.lp-title { margin: 0 0 10px; font-size: 20px; }
.lp-sub {
  margin: 0 0 18px; font-size: 13px; line-height: 1.7;
  color: var(--ap-text-secondary);
}
.lp-box {
  display: flex; gap: 10px; align-items: flex-start; text-align: left;
  padding: 10px 12px; margin-bottom: 10px; border: 1px solid var(--ap-border);
  border-radius: 8px; background: #fafbfc; font-size: 13px; line-height: 1.6;
}
.lp-label { flex: 0 0 64px; color: var(--ap-text-secondary); }
.lp-text { flex: 1; color: var(--ap-text); }
.lp-admin-btn { width: 100%; margin-top: 10px; }
.lp-hint { margin: 10px 0 0; font-size: 12px; color: var(--ap-text-secondary); }
.admin-login-tip { margin-bottom: 16px; }
</style>
