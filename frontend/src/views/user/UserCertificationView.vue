<script setup lang="ts">
/**
 * 认证中心
 *
 * 两层认证互相独立：
 *   · 个人实名认证：所有用户（含企业经办人）都应完成 —— 姓名 + 身份证号
 *   · 企业资质认证：仅企业用户 —— 单位名称 + 统一社会信用代码 + 资质材料
 * 企业用户两者都要做：企业认证证明「公司能处置资产」，实名认证证明「经办人是谁」。
 *
 * 说明：统一社会信用代码在注册阶段不再采集，统一在这里提交与校验。
 */
import { ref, computed, inject } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import {
  fetchMyCertification, submitIdentityVerify, submitEnterpriseVerify, checkIdCardAvailable,
  type EnterpriseStatus, type IdentityStatus
} from '@/api'
import { useUserStore } from '@/stores/user'
import FileUpload from '@/components/FileUpload.vue'
import IdCardUploadDialog from '@/components/IdCardUploadDialog.vue'
import FeatureBanner from '@/components/FeatureBanner.vue'
import { featureLock, featureForRole } from '@/utils/features'

const userStore = useUserStore()

/**
 * 顶部横幅按身份选码：个人看 USER_CERT，企业看 ENT_CERT。
 * 不用同一个码，否则停用其中一方会让另一方也冒出维护提示。
 */
const certBannerCode = computed(() => featureForRole('USER_CERT', userStore.isEnterprise) || 'USER_CERT')

/**
 * 「提交企业资质」按钮：只锁资质提交，用户的实名提交不受影响。
 * 企业资质提交与认证中心共用 ENT_CERT——该页面除提交外没有别的写操作，
 * 父级只读即可实现"能看不能交"，不需要单独的"资质申请"开关。
 */
const applyLock = computed(() => featureLock('ENT_CERT'))
const refreshStats = inject<() => void>('ucRefresh')

const loading = ref(true)
const info = ref<{
  role: string
  userType: string
  identityStatus: IdentityStatus
  identityRejectReason?: string
  realName?: string
  idCardMasked: string
  idCardFrontUrl?: string
  idCardBackUrl?: string
  identitySubmittedAt?: string
  enterpriseStatus: EnterpriseStatus
  rejectReason?: string
  company?: string
  creditCode?: string
  contactTitle?: string
  inviteCode?: string
  licenseUrl?: string
  authLetterUrl?: string
  enterpriseSubmittedAt?: string
  phone?: string
  createdAt?: string
} | null>(null)

/** 状态文案与配色 */
function statusMeta(s: string) {
  switch (s) {
    case 'APPROVED': return { type: 'success' as const, text: '已认证' }
    case 'PENDING': return { type: 'warning' as const, text: '审核中' }
    case 'REJECTED': return { type: 'danger' as const, text: '未通过' }
    default: return { type: 'info' as const, text: '未认证' }
  }
}

const identityMeta = computed(() => statusMeta(info.value?.identityStatus || 'NONE'))
const enterpriseMeta = computed(() => statusMeta(info.value?.enterpriseStatus || 'NONE'))
const isEnterprise = computed(() => userStore.isEnterprise)

/** 认证完成度（用于顶部进度） */
const steps = computed(() => {
  const list = [
    {
      title: '完成实名认证',
      desc: '提交姓名与身份证号',
      done: info.value?.identityStatus === 'APPROVED',
      pending: info.value?.identityStatus === 'PENDING'
    }
  ]
  if (isEnterprise.value) {
    list.push({
      title: '完成企业资质认证',
      desc: '提交单位名称与统一社会信用代码',
      done: info.value?.enterpriseStatus === 'APPROVED',
      pending: info.value?.enterpriseStatus === 'PENDING'
    })
  }
  return list
})

const activeStep = computed(() => {
  const idx = steps.value.findIndex((s) => !s.done)
  return idx < 0 ? steps.value.length : idx
})

/** 是否可发布（与后端判定保持一致，此处仅作提示） */
const canPublish = computed(() => userStore.canPublish)

/**
 * 资产发布的展示口径。
 *
 * 原来只有「已开通 / 未开通」两态：个人用户看到"未开通"，会以为点一下就能开通，
 * 但平台本来就只对企业开放。这里按账号类型说清楚——个人是"企业专属"，
 * 企业未认证是"完成认证后开放"，避免给出不存在的期待。
 */
const publishMeta = computed<{ label: string; type: 'success' | 'warning' | 'info'; hint: string }>(() => {
  if (canPublish.value) return { label: '已开通', type: 'success', hint: '可发布资产与法拍场次' }
  if (userStore.isEnterprise) return { label: '待认证', type: 'warning', hint: '企业资质审核通过后自动开放' }
  return { label: '企业专属', type: 'info', hint: '个人账号不支持发布，企业认证后可发布' }
})

async function load() {
  loading.value = true
  try {
    info.value = await fetchMyCertification(userStore.user?.id ?? 0)
  } finally {
    loading.value = false
  }
}

// ---------------- 实名认证表单 ----------------
const identityFormRef = ref<FormInstance>()
const identitySubmitting = ref(false)
const identityForm = ref({ realName: '', idCard: '', idCardFrontUrl: '', idCardBackUrl: '' })
/** 身份证正反面共用同一个上传弹窗 */
const idCardDialogVisible = ref(false)

/** 身份证：格式 + 唯一性（一证一号） */
async function validateIdCard(_r: unknown, value: string, callback: (e?: Error) => void) {
  const v = (value || '').trim().toUpperCase()
  if (!v) return callback(new Error('请输入身份证号'))
  if (!/^\d{17}[\dX]$/.test(v)) return callback(new Error('身份证号格式不正确（18 位）'))
  const res = await checkIdCardAvailable(v, userStore.user?.id ?? 0)
  if (!res.available) return callback(new Error(res.message))
  callback()
}

const identityRules: FormRules = {
  realName: [{ required: true, message: '请输入真实姓名', trigger: 'blur' }],
  idCard: [{ validator: validateIdCard, trigger: 'blur' }]
}

async function onSubmitIdentity() {
  if (!identityFormRef.value) return
  await identityFormRef.value.validate(async (valid) => {
    if (!valid) return
    if (!identityForm.value.idCardFrontUrl) {
      ElMessage.warning('请上传身份证人像面照片')
      return
    }
    if (!identityForm.value.idCardBackUrl) {
      ElMessage.warning('请上传身份证国徽面照片')
      return
    }
    identitySubmitting.value = true
    try {
      await submitIdentityVerify(
        userStore.user?.id ?? 0,
        identityForm.value.realName,
        identityForm.value.idCard.trim().toUpperCase(),
        identityForm.value.idCardFrontUrl,
        identityForm.value.idCardBackUrl
      )
      ElMessage.success('实名认证已提交，等待平台审核')
      await load()
      refreshStats?.()
    } catch (e) {
      ElMessage.error((e as Error).message || '提交失败')
    } finally {
      identitySubmitting.value = false
    }
  })
}

// ---------------- 企业资质表单 ----------------
const entFormRef = ref<FormInstance>()
const entSubmitting = ref(false)
const entForm = ref({
  company: '',
  creditCode: '',
  contactTitle: '',
  licenseUrl: '',
  authLetterUrl: ''
})

function validateCreditCode(_r: unknown, value: string, callback: (e?: Error) => void) {
  const v = (value || '').trim().toUpperCase()
  if (!v) return callback(new Error('请输入统一社会信用代码'))
  // 国标：18 位，字符集不含 I、O、S、V、Z
  if (!/^[0-9A-HJ-NPQRTUWXY]{18}$/.test(v)) {
    return callback(new Error('应为 18 位统一社会信用代码（不含字母 I、O、S、V、Z）'))
  }
  callback()
}

const entRules: FormRules = {
  company: [{ required: true, message: '请输入单位名称', trigger: 'blur' }],
  creditCode: [{ validator: validateCreditCode, trigger: 'blur' }]
}

async function onSubmitEnterprise() {
  if (!entFormRef.value) return
  await entFormRef.value.validate(async (valid) => {
    if (!valid) return
    // 资质材料必传校验（营业执照 + 授权委托书）
    if (!entForm.value.licenseUrl) {
      ElMessage.warning('请上传营业执照（副本）')
      return
    }
    if (!entForm.value.authLetterUrl) {
      ElMessage.warning('请上传经办人授权委托书')
      return
    }
    entSubmitting.value = true
    try {
      await submitEnterpriseVerify(userStore.user?.id ?? 0, {
        company: entForm.value.company,
        creditCode: entForm.value.creditCode.trim().toUpperCase(),
        contactTitle: entForm.value.contactTitle || undefined,
        licenseUrl: entForm.value.licenseUrl,
        authLetterUrl: entForm.value.authLetterUrl
      })
      ElMessage.success('企业资质已提交，等待平台审核')
      await load()
      refreshStats?.()
    } catch (e) {
      ElMessage.error((e as Error).message || '提交失败')
    } finally {
      entSubmitting.value = false
    }
  })
}

load().then(() => {
  // 用已有资料预填表单
  identityForm.value.realName = info.value?.realName || ''
  identityForm.value.idCardFrontUrl = info.value?.idCardFrontUrl || ''
  identityForm.value.idCardBackUrl = info.value?.idCardBackUrl || ''
  entForm.value.company = info.value?.company || ''
  entForm.value.creditCode = info.value?.creditCode || ''
  entForm.value.contactTitle = info.value?.contactTitle || ''
  entForm.value.licenseUrl = info.value?.licenseUrl || ''
  entForm.value.authLetterUrl = info.value?.authLetterUrl || ''
})
</script>

<template>
  <div v-loading="loading" class="cert">
    <!-- 认证进度 -->
    <div class="ap-card">
      <h2 class="title">认证中心</h2>
      <p class="desc">
        认证信息仅用于资质核验，平台严格保密。
      </p>
      <FeatureBanner :feature="certBannerCode" />

      <el-steps :active="activeStep" align-center finish-status="success" class="steps">
        <el-step
          v-for="s in steps"
          :key="s.title"
          :title="s.title"
          :description="s.desc"
        />
      </el-steps>

      <el-alert
        v-if="info && info.identityStatus !== 'APPROVED'"
        type="info"
        :closable="false"
        show-icon
        title="建议先完成实名认证"
        class="order-tip"
      >
      </el-alert>
    </div>

    <!-- 一、个人实名认证 -->
    <div class="ap-card">
      <div class="block-head">
        <div>
          <h3>个人实名认证</h3>
          <p class="sub">所有用户都需要完成，企业账号填写经办人信息</p>
        </div>
        <el-tag :type="identityMeta.type" effect="dark">{{ identityMeta.text }}</el-tag>
      </div>

      <!-- 已认证 -->
      <el-descriptions v-if="info?.identityStatus === 'APPROVED'" :column="2" border>
        <el-descriptions-item label="真实姓名">{{ info.realName }}</el-descriptions-item>
        <el-descriptions-item label="身份证号">{{ info.idCardMasked }}</el-descriptions-item>
        <el-descriptions-item label="认证状态">
          <el-tag type="success" size="small">已通过审核</el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="说明">如需修改认证信息，请联系平台客服</el-descriptions-item>
      </el-descriptions>

      <!-- 审核中 -->
      <el-alert
        v-else-if="info?.identityStatus === 'PENDING'"
        type="warning"
        :closable="false"
        show-icon
        title="实名认证审核中"
      >
        <template #default>
          <p class="submitted-line">
            已提交：<b>{{ info.realName || '—' }}</b>
            <template v-if="info.idCardMasked"> / <span class="mono">{{ info.idCardMasked }}</span></template>
          </p>
          <p v-if="info.identitySubmittedAt" class="submitted-line">
            提交时间：{{ info.identitySubmittedAt }}
          </p>
          <p class="submitted-line">
            平台将在 1 个工作日内完成审核，结果会通过「系统消息」通知你。
          </p>
        </template>
      </el-alert>

      <!-- 未认证 / 被驳回 -->
      <template v-else>
        <el-alert
          v-if="info?.identityStatus === 'REJECTED'"
          type="error"
          :closable="false"
          show-icon
          :title="`实名认证未通过：${info.identityRejectReason || '材料不符合要求'}`"
          class="reject"
        />
        <el-form
          ref="identityFormRef"
          :model="identityForm"
          :rules="identityRules"
          label-width="100px"
          class="form"
        >
          <el-form-item label="真实姓名" prop="realName">
            <el-input v-model="identityForm.realName" placeholder="须与身份证一致" />
          </el-form-item>
          <el-form-item label="身份证号" prop="idCard">
            <el-input
              v-model="identityForm.idCard"
              placeholder="18 位身份证号"
              maxlength="18"
            />
          </el-form-item>
          <el-form-item label="身份证照片">
            <div class="idcard-entry" role="button" tabindex="0" @click="idCardDialogVisible = true" @keydown.enter="idCardDialogVisible = true">
              <div class="idcard-previews">
                <div class="idcard-slot">
                  <span class="slot-label">人像面</span>
                  <img v-if="identityForm.idCardFrontUrl" :src="identityForm.idCardFrontUrl" alt="身份证人像面" />
                  <div v-else class="slot-empty">未上传</div>
                </div>
                <div class="idcard-slot">
                  <span class="slot-label">国徽面</span>
                  <img v-if="identityForm.idCardBackUrl" :src="identityForm.idCardBackUrl" alt="身份证国徽面" />
                  <div v-else class="slot-empty">未上传</div>
                </div>
              </div>
              <div class="idcard-entry-side">
                <el-button type="primary" plain size="small">
                  {{ identityForm.idCardFrontUrl && identityForm.idCardBackUrl ? '重新上传' : '上传身份证' }}
                </el-button>
                <p class="entry-tip">点击后分别上传人像面与国徽面</p>
              </div>
            </div>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="identitySubmitting" @click="onSubmitIdentity">
              提交实名认证
            </el-button>
            <span class="tip">提交后进入人工审核，通常 1 个工作日内完成</span>
          </el-form-item>
        </el-form>
      </template>
    </div>

    <!-- 二、企业资质认证（仅企业用户） -->
    <div v-if="isEnterprise" class="ap-card">
      <div class="block-head">
        <div>
          <h3>企业资质认证</h3>
          <p class="sub">企业账号专属，审核通过后可发布资产</p>
        </div>
        <el-tag :type="enterpriseMeta.type" effect="dark">{{ enterpriseMeta.text }}</el-tag>
      </div>

      <!-- 已认证 -->
      <template v-if="info?.enterpriseStatus === 'APPROVED'">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="单位名称">{{ info.company }}</el-descriptions-item>
          <el-descriptions-item label="统一社会信用代码">
            <span class="mono">{{ info.creditCode }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="经办人职务">{{ info.contactTitle || '-' }}</el-descriptions-item>
          <el-descriptions-item label="注册邀请码">
            <span class="mono">{{ info.inviteCode || '-' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="资产发布" :span="2">
            <el-tag :type="publishMeta.type" size="small">{{ publishMeta.label }}</el-tag>
            <span v-if="!canPublish" class="cell-sub" style="margin-left: 8px">{{ publishMeta.hint }}</span>
            <el-button
              v-if="canPublish"
              text
              type="primary"
              class="go-publish"
              @click="$router.push('/my/listings')"
            >
              去发布资产 →
            </el-button>
          </el-descriptions-item>
        </el-descriptions>
      </template>

      <!-- 审核中 -->
      <el-alert
        v-else-if="info?.enterpriseStatus === 'PENDING'"
        type="warning"
        :closable="false"
        show-icon
        title="企业资质审核中，暂时无法发布"
      >
        <template #default>
          <p class="submitted-line">
            已提交：<b>{{ info.company || '—' }}</b>
            <template v-if="info.creditCode"> / <span class="mono">{{ info.creditCode }}</span></template>
          </p>
          <p v-if="info.enterpriseSubmittedAt" class="submitted-line">
            提交时间：{{ info.enterpriseSubmittedAt }}
          </p>
          <p class="submitted-line">
            平台正在核验营业执照与授权委托书，通常 1 个工作日内完成。
          </p>
        </template>
      </el-alert>

      <!-- 未认证 / 被驳回 -->
      <template v-else>
        <el-alert
          v-if="info?.enterpriseStatus === 'REJECTED'"
          type="error"
          :closable="false"
          show-icon
          :title="`企业资质未通过：${info.rejectReason || '材料不符合要求'}`"
          class="reject"
        />
        <el-form
          ref="entFormRef"
          :model="entForm"
          :rules="entRules"
          label-width="140px"
          class="form"
        >
          <el-form-item label="单位名称" prop="company">
            <el-input v-model="entForm.company" placeholder="营业执照上的单位全称" />
          </el-form-item>
          <el-form-item label="统一社会信用代码" prop="creditCode">
            <el-input
              v-model="entForm.creditCode"
              placeholder="18 位，营业执照上的统一社会信用代码"
              maxlength="18"
            />
          </el-form-item>
          <el-form-item label="经办人职务">
            <el-input v-model="entForm.contactTitle" placeholder="如 资产部经理（选填）" />
          </el-form-item>
        </el-form>

        <h4 class="materials-title">资质材料</h4>
        <div class="materials">
          <el-form label-width="140px" class="form">
            <el-form-item label="营业执照（副本）" required>
              <FileUpload
                v-model="entForm.licenseUrl"
                biz-type="LICENSE"
                :accept="['jpg', 'jpeg', 'png']"
                button-text="上传营业执照"
                tip="需清晰可见单位名称、统一社会信用代码与登记机关；请上传图片，PDF 刷新后无法预览"
              />
            </el-form-item>
            <el-form-item label="经办人授权委托书" required>
              <FileUpload
                v-model="entForm.authLetterUrl"
                biz-type="AUTH_LETTER"
                :accept="['jpg', 'jpeg', 'png']"
                button-text="上传授权委托书"
                tip="需加盖单位公章，并注明经办人姓名、身份证号与授权范围；请上传图片"
              />
            </el-form-item>
          </el-form>
        </div>

        <el-button
          type="primary"
          class="submit-ent"
          :loading="entSubmitting"
          :disabled="applyLock.locked"
          @click="onSubmitEnterprise"
        >
          {{ applyLock.locked ? '资质提交暂停' : '提交企业资质认证' }}
        </el-button>
        <div v-if="applyLock.locked" class="feature-tip">{{ applyLock.shortTip }}</div>
      </template>
    </div>

    <IdCardUploadDialog
      v-model="idCardDialogVisible"
      v-model:front="identityForm.idCardFrontUrl"
      v-model:back="identityForm.idCardBackUrl"
    />
  </div>
</template>

<style scoped>
.submitted-line {
  margin: 2px 0;
  line-height: 1.7;
}

.cert {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.title {
  margin: 0;
  font-size: 17px;
}

.desc {
  margin: 6px 0 20px;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.steps {
  margin-bottom: 8px;
}

.order-tip {
  margin-top: 16px;
  align-items: flex-start;
}

.order-tip :deep(.el-alert__content) {
  line-height: 1.8;
}

.block-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 18px;
}

.block-head h3 {
  margin: 0;
  font-size: 16px;
}

.sub {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ap-text-secondary);
}

.form {
  max-width: 560px;
}

.tip {
  margin-left: 12px;
  font-size: 12px;
  color: #9ca3af;
}

.reject {
  margin-bottom: 16px;
  align-items: flex-start;
}

.mono {
  font-family: Consolas, Monaco, monospace;
}

.materials-title {
  margin: 20px 0 10px;
  font-size: 14px;
  padding-left: 8px;
  border-left: 3px solid var(--ap-primary);
}

.materials {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 20px;
}

.material {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 12px;
  border-radius: var(--ap-radius);
  background: var(--ap-bg);
  font-size: 13px;
}

.material .doc {
  color: var(--ap-primary);
}

.submit-ent {
  min-width: 200px;
}

.go-publish {
  margin-left: 12px;
}

.idcard-entry {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
  width: 100%;
  padding: 12px;
  border: 1px dashed #cbd5e1;
  border-radius: var(--ap-radius);
  background: #fafbfc;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}

.idcard-entry:hover,
.idcard-entry:focus-visible {
  border-color: var(--ap-primary);
  background: #f5f9ff;
  outline: none;
}

.idcard-previews {
  display: flex;
  gap: 12px;
}

.idcard-slot {
  width: 150px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.slot-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.idcard-slot img {
  width: 150px;
  height: 92px;
  object-fit: cover;
  border-radius: 4px;
  border: 1px solid var(--ap-border);
  background: #fff;
}

.slot-empty {
  width: 150px;
  height: 92px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px dashed var(--ap-border);
  border-radius: 4px;
  background: #fff;
  color: #b6bec9;
  font-size: 12px;
}

.idcard-entry-side {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.entry-tip {
  margin: 0;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.upgrade {
  align-items: flex-start;
}

.upgrade :deep(.el-alert__content) {
  line-height: 1.8;
}
</style>
