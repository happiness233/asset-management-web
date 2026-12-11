<script setup lang="ts">
/**
 * 忘记密码（v5.100）
 *
 * 两条通道并存，同一页两个 Tab：
 *   ① 手机验证码重置（个人账号）：发码 → 验码换一次性票据 → 凭票改密。
 *      通道未接入时整块锁定并展示原因，默认落在人工 Tab。
 *   ② 人工核实（个人 + 企业）：提交申请 → 查进度 → 凭客服告知的重置码改密。
 *
 * 为什么企业账号只走人工：企业注册手机号常是经办人个人号，经办人离职后
 * 这个号仍能重置企业账号，风险不可接受。
 *
 * 两条通道终点一致（改密 + 踢掉所有会话 + 撤销信任设备 + 写审计），
 * 后端共用同一段逻辑，前端也只是两个入口。
 */
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  applyPasswordReset, fetchPasswordResetStatus, confirmPasswordReset,
  sendResetSmsCode, verifyResetSmsCode, confirmResetSms,
  passwordPolicyError, fetchSmsChannel,
  type PasswordResetStatusVO, type SmsChannel
} from '@/api'

const router = useRouter()

/** 通道：sms 手机验证码 / manual 人工核实 */
const channel = ref<'sms' | 'manual'>('manual')

// ---------------- 通道状态（未接入则锁定短信入口） ----------------
const smsChannel = ref<SmsChannel | null>(null)
const smsLocked = computed(() => !smsChannel.value?.configured)
const smsReason = computed(
  () => smsChannel.value?.reason || '短信通道尚未接入通信服务商，验证码暂无法下发'
)

onMounted(async () => {
  try {
    smsChannel.value = await fetchSmsChannel()
  } catch {
    smsChannel.value = {
      configured: false,
      reason: '短信通道状态获取失败，请使用人工核实',
      codeMinutes: 5,
      resendSeconds: 60
    }
  }
  // 能自助就默认自助，不能就默认落在唯一能用的那条路上
  if (smsChannel.value.configured) channel.value = 'sms'
})

// ---------------- ① 手机验证码自助重置 ----------------
const smsForm = reactive({ phone: '', code: '', password: '', password2: '' })
const smsSending = ref(false)
const smsVerifying = ref(false)
const smsConfirming = ref(false)
const smsCountdown = ref(0)
const smsTicket = ref<{ requestNo: string; ticket: string; expiresAt: string; tip: string } | null>(null)
let smsTimer: ReturnType<typeof setInterval> | undefined

const smsPasswordHint = computed(() => passwordPolicyError(smsForm.password) || '')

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
  if (smsLocked.value) return ElMessage.warning(smsReason.value)
  if (!/^1[3-9]\d{9}$/.test(smsForm.phone.trim())) return ElMessage.warning('请输入 11 位注册手机号')
  smsSending.value = true
  try {
    const r = await sendResetSmsCode(smsForm.phone.trim())
    ElMessage.success(r.message || '验证码已发送')
    startSmsCountdown(r.resendSeconds || smsChannel.value?.resendSeconds || 60)
  } catch (e) {
    ElMessage.error((e as Error).message || '发送失败')
  } finally {
    smsSending.value = false
  }
}

async function onVerifySms() {
  if (smsLocked.value) return ElMessage.warning(smsReason.value)
  if (!/^1[3-9]\d{9}$/.test(smsForm.phone.trim())) return ElMessage.warning('请输入 11 位注册手机号')
  if (!/^\d{6}$/.test(smsForm.code.trim())) return ElMessage.warning('请输入 6 位验证码')
  smsVerifying.value = true
  try {
    // 验码通过后拿到的是"一次性票据"，不是登录态：手机在手 ≠ 已登录
    smsTicket.value = await verifyResetSmsCode(smsForm.phone.trim(), smsForm.code.trim())
    ElMessage.success('验证通过，请设置新密码')
  } catch (e) {
    ElMessage.error((e as Error).message || '验证失败')
  } finally {
    smsVerifying.value = false
  }
}

async function onConfirmSms() {
  if (!smsTicket.value) return ElMessage.warning('请先验证手机号')
  const err = passwordPolicyError(smsForm.password)
  if (err) return ElMessage.warning(err)
  if (smsForm.password !== smsForm.password2) return ElMessage.warning('两次输入的密码不一致')
  smsConfirming.value = true
  try {
    await confirmResetSms({
      requestNo: smsTicket.value.requestNo,
      ticket: smsTicket.value.ticket,
      newPassword: smsForm.password
    })
    ElMessage.success('密码已重置，请用新密码登录')
    router.push('/login')
  } catch (e) {
    ElMessage.error((e as Error).message || '重置失败')
  } finally {
    smsConfirming.value = false
  }
}

function restartSms() {
  smsTicket.value = null
  smsForm.code = ''
  smsForm.password = ''
  smsForm.password2 = ''
}

// ---------------- ② 人工核实：三个步骤 ----------------
const manualStep = ref(0)

const applyForm = reactive({ username: '', contactPhone: '', identityTail: '', note: '' })
const applying = ref(false)
const appliedNo = ref('')

async function onApply() {
  if (!applyForm.username.trim()) return ElMessage.warning('请输入账号')
  if (!/^\d{11}$/.test(applyForm.contactPhone.trim())) return ElMessage.warning('请输入 11 位注册手机号')
  if (!/^[A-Za-z0-9]{4,}$/.test(applyForm.identityTail.trim())) {
    return ElMessage.warning('请输入证件后 4 位（身份证或统一社会信用代码）')
  }
  applying.value = true
  try {
    const r = await applyPasswordReset({
      username: applyForm.username.trim(),
      contactPhone: applyForm.contactPhone.trim(),
      identityTail: applyForm.identityTail.trim(),
      note: applyForm.note.trim() || undefined
    })
    appliedNo.value = r.requestNo
    // 编号同时填到后两步，省得用户来回抄
    statusForm.requestNo = r.requestNo
    confirmForm.requestNo = r.requestNo
    ElMessage.success('已提交，请等待客服核实')
  } catch (e) {
    ElMessage.error((e as Error).message || '提交失败，请稍后重试')
  } finally {
    applying.value = false
  }
}

async function copyNo() {
  try {
    await navigator.clipboard.writeText(appliedNo.value)
    ElMessage.success('申请编号已复制')
  } catch {
    ElMessage.warning('复制失败，请手动记录')
  }
}

const statusForm = reactive({ requestNo: '', phoneTail: '' })
const statusLoading = ref(false)
const statusInfo = ref<PasswordResetStatusVO | null>(null)

const STATUS_META: Record<string, { label: string; type: 'success' | 'warning' | 'info' | 'danger' }> = {
  PENDING: { label: '待核实', type: 'warning' },
  APPROVED: { label: '已批准', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' },
  USED: { label: '已完成', type: 'info' },
  INVALID: { label: '未通过核实', type: 'danger' }
}

async function onQueryStatus() {
  if (!statusForm.requestNo.trim()) return ElMessage.warning('请输入申请编号')
  if (!/^\d{4}$/.test(statusForm.phoneTail.trim())) return ElMessage.warning('请输入手机号后 4 位')
  statusLoading.value = true
  try {
    statusInfo.value = await fetchPasswordResetStatus(
      statusForm.requestNo.trim(), statusForm.phoneTail.trim()
    )
  } catch (e) {
    statusInfo.value = null
    ElMessage.error((e as Error).message || '查询失败')
  } finally {
    statusLoading.value = false
  }
}

const confirmForm = reactive({ requestNo: '', phoneTail: '', code: '', password: '', password2: '' })
const confirming = ref(false)

const passwordHint = computed(() => passwordPolicyError(confirmForm.password) || '')

async function onConfirm() {
  if (!confirmForm.requestNo.trim()) return ElMessage.warning('请输入申请编号')
  if (!/^\d{4}$/.test(confirmForm.phoneTail.trim())) return ElMessage.warning('请输入手机号后 4 位')
  if (!/^\d{6}$/.test(confirmForm.code.trim())) return ElMessage.warning('请输入客服告知的 6 位重置码')
  const err = passwordPolicyError(confirmForm.password)
  if (err) return ElMessage.warning(err)
  if (confirmForm.password !== confirmForm.password2) return ElMessage.warning('两次输入的密码不一致')

  confirming.value = true
  try {
    await confirmPasswordReset({
      requestNo: confirmForm.requestNo.trim(),
      phoneTail: confirmForm.phoneTail.trim(),
      code: confirmForm.code.trim(),
      newPassword: confirmForm.password
    })
    ElMessage.success('密码已重置，请用新密码登录')
    router.push('/login')
  } catch (e) {
    ElMessage.error((e as Error).message || '重置失败')
  } finally {
    confirming.value = false
  }
}
</script>

<template>
  <div class="fp-page">
    <div class="fp-card ap-card">
      <h2 class="fp-title">找回密码</h2>
      <p class="fp-sub">
        个人账号可用手机验证码自助重置；企业账号需人工核实。重置成功后所有已登录设备会被强制下线。
      </p>

      <el-tabs v-model="channel">
        <!-- ============ 手机验证码自助 ============ -->
        <el-tab-pane name="sms">
          <template #label>
            <span class="fp-tab-label">
              手机验证码重置
              <el-tag v-if="smsLocked" size="small" type="info" effect="plain">未接入</el-tag>
              <el-tag v-else size="small" type="success" effect="plain">推荐</el-tag>
            </span>
          </template>

          <el-alert
            v-if="smsLocked"
            type="warning"
            :closable="false"
            show-icon
            :title="smsReason"
            class="fp-alert"
          >
            <div class="fp-alert-foot">
              自助通道暂不可用，请改用人工核实，客服核实后同样能重置密码。
              <el-button link type="primary" size="small" @click="channel = 'manual'">
                改用人工核实 →
              </el-button>
            </div>
          </el-alert>

          <!-- 第一步：手机号 + 验证码 -->
          <el-form v-if="!smsTicket" label-position="top" class="fp-form" @submit.prevent>
            <el-form-item label="注册手机号" required>
              <el-input
                v-model="smsForm.phone"
                :disabled="smsLocked"
                maxlength="11"
                placeholder="账号绑定的 11 位手机号"
              />
              <span class="fp-hint-muted">企业账号请使用「人工核实」通道</span>
            </el-form-item>

            <el-form-item label="短信验证码" required>
              <div class="fp-inline">
                <el-input
                  v-model="smsForm.code"
                  :disabled="smsLocked"
                  maxlength="6"
                  placeholder="6 位数字验证码"
                />
                <el-button
                  :disabled="smsLocked || smsCountdown > 0"
                  :loading="smsSending"
                  @click="onSendSms"
                >
                  {{ smsCountdown > 0 ? `${smsCountdown}s 后重发` : '获取验证码' }}
                </el-button>
              </div>
            </el-form-item>

            <el-button
              type="primary"
              size="large"
              class="fp-submit"
              :disabled="smsLocked"
              :loading="smsVerifying"
              @click="onVerifySms"
            >
              验证并继续
            </el-button>
            <p class="fp-tip">
              验证码只用于确认手机在你手上；验证通过后还需在 10 分钟内设置新密码。
            </p>
          </el-form>

          <!-- 第二步：凭票据设新密码 -->
          <div v-else class="fp-step2">
            <el-alert type="success" :closable="false" show-icon :title="smsTicket.tip" class="fp-alert" />
            <el-form label-position="top" class="fp-form" @submit.prevent>
              <el-form-item label="新密码" required>
                <el-input v-model="smsForm.password" type="password" show-password placeholder="登录新密码" />
                <span v-if="smsPasswordHint" class="fp-hint">{{ smsPasswordHint }}</span>
              </el-form-item>
              <el-form-item label="确认新密码" required>
                <el-input v-model="smsForm.password2" type="password" show-password placeholder="再输一次" />
              </el-form-item>
              <el-button
                type="primary"
                size="large"
                class="fp-submit"
                :loading="smsConfirming"
                @click="onConfirmSms"
              >
                重置密码
              </el-button>
              <el-button text size="small" class="fp-restart" @click="restartSms">
                重新验证手机号
              </el-button>
              <p class="fp-tip">重置成功后所有已登录设备会被强制下线，请用新密码重新登录。</p>
            </el-form>
          </div>
        </el-tab-pane>

        <!-- ============ 人工核实（个人 + 企业） ============ -->
        <el-tab-pane name="manual" label="人工核实">
          <el-steps :active="manualStep" simple class="fp-steps">
            <el-step title="提交申请" />
            <el-step title="查询进度" />
            <el-step title="重置密码" />
          </el-steps>

          <!-- 1. 提交申请 -->
          <div v-if="manualStep === 0">
            <el-form label-position="top" class="fp-form" @submit.prevent>
              <el-form-item label="账号" required>
                <el-input v-model="applyForm.username" placeholder="用户名（个人或企业账号）" maxlength="50" />
              </el-form-item>
              <el-form-item label="注册手机号" required>
                <el-input v-model="applyForm.contactPhone" placeholder="账号绑定的 11 位手机号" maxlength="11" />
              </el-form-item>
              <el-form-item label="证件后 4 位" required>
                <el-input v-model="applyForm.identityTail" placeholder="身份证后 4 位；企业也可填统一社会信用代码后 4 位" maxlength="8" />
              </el-form-item>
              <el-form-item label="补充说明">
                <el-input v-model="applyForm.note" type="textarea" :rows="2" maxlength="200" show-word-limit placeholder="选填，例如：原手机号已停用" />
              </el-form-item>
              <el-button type="primary" size="large" class="fp-submit" :loading="applying" @click="onApply">
                提交申请
              </el-button>
            </el-form>

            <el-alert v-if="appliedNo" type="success" :closable="false" class="fp-result">
              <template #title>
                申请编号：<b class="mono">{{ appliedNo }}</b>
                <el-button text type="primary" size="small" @click="copyNo">复制</el-button>
              </template>
              <div class="fp-tip">
                请记下编号。客服核实后会电话告知 6 位重置码，届时到第 3 步完成设置。
              </div>
            </el-alert>

            <div v-if="appliedNo" class="fp-step-nav">
              <el-button text type="primary" @click="manualStep = 1">下一步：查询进度 →</el-button>
            </div>
          </div>

          <!-- 2. 查询进度 -->
          <div v-else-if="manualStep === 1">
            <el-form label-position="top" class="fp-form" @submit.prevent>
              <el-form-item label="申请编号" required>
                <el-input v-model="statusForm.requestNo" placeholder="例如 PR20261120000123" maxlength="24" />
              </el-form-item>
              <el-form-item label="手机号后 4 位" required>
                <el-input v-model="statusForm.phoneTail" placeholder="提交时填写的手机号后 4 位" maxlength="4" />
              </el-form-item>
              <el-button type="primary" size="large" class="fp-submit" :loading="statusLoading" @click="onQueryStatus">
                查询
              </el-button>
            </el-form>

            <div v-if="statusInfo" class="fp-status">
              <div class="fp-status-row">
                <span class="fp-label">当前状态</span>
                <el-tag :type="STATUS_META[statusInfo.status]?.type || 'info'" size="small">
                  {{ statusInfo.statusText }}
                </el-tag>
              </div>
              <div class="fp-status-row">
                <span class="fp-label">提交时间</span>
                <span>{{ statusInfo.createdAt || '—' }}</span>
              </div>
              <div v-if="statusInfo.reviewedAt" class="fp-status-row">
                <span class="fp-label">核实时间</span>
                <span>{{ statusInfo.reviewedAt }}</span>
              </div>
              <el-alert v-if="statusInfo.remark" type="warning" :closable="false" class="fp-tip-box" :title="statusInfo.remark" />
              <p v-if="statusInfo.tip" class="fp-tip">{{ statusInfo.tip }}</p>
            </div>

            <div class="fp-step-nav">
              <el-button text @click="manualStep = 0">← 上一步</el-button>
              <el-button text type="primary" @click="manualStep = 2">下一步：重置密码 →</el-button>
            </div>
          </div>

          <!-- 3. 重置密码 -->
          <div v-else>
            <el-form label-position="top" class="fp-form" @submit.prevent>
              <el-form-item label="申请编号" required>
                <el-input v-model="confirmForm.requestNo" placeholder="提交申请时得到的编号" maxlength="24" />
              </el-form-item>
              <el-form-item label="手机号后 4 位" required>
                <el-input v-model="confirmForm.phoneTail" placeholder="提交时填写的手机号后 4 位" maxlength="4" />
              </el-form-item>
              <el-form-item label="6 位重置码" required>
                <el-input v-model="confirmForm.code" placeholder="客服电话告知的 6 位数字" maxlength="6" />
              </el-form-item>
              <el-form-item label="新密码" required>
                <el-input v-model="confirmForm.password" type="password" show-password placeholder="登录新密码" />
                <span v-if="passwordHint" class="fp-hint">{{ passwordHint }}</span>
              </el-form-item>
              <el-form-item label="确认新密码" required>
                <el-input v-model="confirmForm.password2" type="password" show-password placeholder="再输一次" />
              </el-form-item>
              <el-button type="primary" size="large" class="fp-submit" :loading="confirming" @click="onConfirm">
                设置新密码
              </el-button>
              <p class="fp-tip">重置成功后所有已登录设备会被强制下线，请用新密码重新登录。</p>
            </el-form>

            <div class="fp-step-nav">
              <el-button text @click="manualStep = 1">← 上一步</el-button>
            </div>
          </div>
        </el-tab-pane>
      </el-tabs>

      <div class="fp-foot">
        <router-link to="/login" class="link">← 返回登录</router-link>
      </div>
    </div>
  </div>
</template>

<style scoped>
.fp-page {
  min-height: 100vh;
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: 56px 20px 80px;
  background: #f4f6fa;
}

.fp-card {
  width: 100%;
  max-width: 560px;
  padding: 28px 32px 22px;
}

.fp-title {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 600;
}

.fp-sub {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--ap-text-secondary);
}

.fp-tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.fp-alert {
  margin-bottom: 16px;
}

.fp-alert-foot {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.7;
}

.fp-form {
  padding-top: 4px;
}

.fp-submit {
  width: 100%;
  margin-top: 4px;
}

.fp-restart {
  display: block;
  margin: 6px auto 0;
}

.fp-inline {
  display: flex;
  gap: 10px;
  width: 100%;
}

.fp-inline :deep(.el-input) {
  flex: 1;
}

.fp-inline :deep(.el-button) {
  flex: 0 0 auto;
  white-space: nowrap;
}

.fp-steps {
  margin-bottom: 16px;
}

.fp-step2 {
  padding-top: 4px;
}

.fp-step-nav {
  margin-top: 14px;
  display: flex;
  justify-content: space-between;
}

.fp-result {
  margin-top: 14px;
}

.fp-tip {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--ap-text-secondary);
}

.fp-hint-muted {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.fp-hint {
  font-size: 12px;
  color: #b45309;
}

.fp-status {
  margin-top: 16px;
  padding: 14px 16px;
  border: 1px solid var(--ap-border);
  border-radius: 8px;
  background: #fafbfc;
  font-size: 13px;
}

.fp-status-row {
  display: flex;
  gap: 12px;
  align-items: center;
  margin-bottom: 8px;
}

.fp-label {
  flex: 0 0 72px;
  color: var(--ap-text-secondary);
}

.fp-tip-box {
  margin-top: 8px;
}

.fp-foot {
  margin-top: 18px;
  text-align: center;
  font-size: 13px;
}

.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
</style>
