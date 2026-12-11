<script setup lang="ts">
/**
 * 审核抽屉（企业资质 / 实名认证）
 *
 * 为什么放在审核中心里：
 *  从"待办"进来的审核不该再跳去用户/企业列表的抽屉，那等于把上下文又丢一次。
 *  这里只保留审核必需的信息（材料 + 关键字段 + 结论），不掺封禁、站内信等其它操作。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  fetchReviewTarget, reviewEnterprise, reviewIdentity, maskPhone,
  type AccountRow
} from '@/api'
import { useSensitiveReveal } from '@/composables/useSensitiveReveal'

const props = defineProps<{
  modelValue: boolean
  type: 'enterprise' | 'identity'
  accountId: number
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'done'): void
}>()

const loading = ref(false)
const submitting = ref(false)
const account = ref<AccountRow | null>(null)
const remark = ref('')

/** 完整敏感信息：超管打开抽屉即直接可见，运营管理员脱敏 + 点击查看；都写审计日志 */
const { isSuperAdmin, valueOf, reset, reveal, autoRevealForSuper, revealLock } = useSensitiveReveal()
const fullIdCard = computed(() => valueOf(props.accountId, 'idCard'))
const fullPhone = computed(() => valueOf(props.accountId, 'phone'))

const title = computed(() => (props.type === 'enterprise' ? '企业资质审核' : '实名认证审核'))

/** AccountRow 不暴露 userType，用企业专属字段判断 */
const isEnterprise = computed(
  () => !!(account.value?.company || account.value?.creditCode)
)

/** 材料完整性由服务端校验后才能通过 */
const missingMaterials = computed(() => {
  const a = account.value
  if (!a) return false
  return props.type === 'enterprise'
    ? !a.licenseUrl || !a.authLetterUrl
    : !a.idCardFrontUrl || !a.idCardBackUrl
})

/** 企业审核页展示经办人实名状态文案 */
const operatorIdentityText = computed(() => {
  const s = account.value?.identityStatus
  if (s === 'APPROVED') return '已通过'
  if (s === 'PENDING') return '待审核'
  if (s === 'REJECTED') return '已驳回'
  return '未提交'
})

/** 企业资质与经办人实名同时待审时，支持一次通过 */
const canApproveBoth = computed(
  () =>
    props.type === 'enterprise' &&
    account.value?.enterpriseStatus === 'PENDING' &&
    account.value?.identityStatus === 'PENDING'
)

async function load() {
  if (!props.accountId) return
  loading.value = true
  reset()
  remark.value = ''
  // 先清空：否则上一个审核对象的姓名/证件照会残留在这里，看起来像"这个人的材料"
  account.value = null
  try {
    const target = await fetchReviewTarget(props.accountId)
    account.value = target
    // 超管在审核场景需要核对姓名与号码一致性：手机号与身份证号都直接展示，不再要求点击
    const fields: ('phone' | 'idCard')[] = ['phone']
    // 企业资质审核也要核对经办人身份证（法定代表人/经办人是不是同一个人）
    if (target.idCardMasked) fields.push('idCard')
    // 自动展开失败（如未提交身份证号）不该让整个抽屉报错——材料本身仍可审核
    try {
      await autoRevealForSuper(props.accountId, fields)
    } catch {
      /* 静默：脱敏值仍在，审核人不依赖完整号码也能做结论 */
    }
  } catch (e) {
    // 之前这里没有 catch，接口失败（如缺少 USER 权限返回 403）只留一个空抽屉，
    // 看起来像"这个用户没提交材料"——必须把失败如实说出来
    ElMessage.error((e as Error).message || '加载审核材料失败')
  } finally {
    loading.value = false
  }
}

/** 运营管理员手动查看完整值 */
async function onRevealIdCard() {
  try {
    await reveal(props.accountId, 'idCard', '身份证号')
  } catch (e) {
    ElMessage.error((e as Error).message || '查看失败')
  }
}

async function onRevealPhone() {
  try {
    await reveal(props.accountId, 'phone', '手机号')
  } catch (e) {
    ElMessage.error((e as Error).message || '查看失败')
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) void load()
  }
)

function close() {
  emit('update:modelValue', false)
}

async function run(action: () => Promise<unknown>, successText: string) {
  submitting.value = true
  try {
    await action()
    ElMessage.success(successText)
    close()
    emit('done')
  } catch (e) {
    ElMessage.error((e as Error).message || '操作失败')
  } finally {
    submitting.value = false
  }
}

function approve() {
  const note = remark.value.trim()
  if (props.type === 'enterprise') {
    void run(() => reviewEnterprise(props.accountId, true, undefined, note), '企业资质已通过')
  } else {
    void run(() => reviewIdentity(props.accountId, true, undefined, note), '实名认证已通过')
  }
}

function approveBoth() {
  const note = remark.value.trim()
  void run(async () => {
    await reviewEnterprise(props.accountId, true, undefined, note)
    // 经办人实名可能早就通过了（或还没提交），此时不能再调审核接口：
    // 服务端会回「该实名申请已处理过」，用户看到一条红条却什么也没错
    if (account.value?.identityStatus === 'PENDING') {
      await reviewIdentity(props.accountId, true, undefined, note)
    }
  }, '企业资质已通过' + (account.value?.identityStatus === 'PENDING' ? '，经办人实名一并通过' : ''))
}

function reject() {
  if (!remark.value.trim()) {
    ElMessage.warning('驳回必须填写原因，用户需要知道改什么')
    return
  }
  if (props.type === 'enterprise') {
    void run(() => reviewEnterprise(props.accountId, false, remark.value.trim()), '已驳回并通知企业')
  } else {
    void run(() => reviewIdentity(props.accountId, false, remark.value.trim()), '已驳回并通知用户')
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="title"
    width="780px" align-center class="ap-modal"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-loading="loading" class="review-drawer">
      <template v-if="account">
        <!-- 企业资质 -->
        <template v-if="type === 'enterprise'">
          <el-descriptions :column="1" border size="small" class="info">
            <el-descriptions-item label="单位名称">{{ account.company || account.displayName }}</el-descriptions-item>
            <el-descriptions-item label="统一社会信用代码">{{ account.creditCode || '—' }}</el-descriptions-item>
            <el-descriptions-item label="经办人">
              {{ account.realName || '未填' }}
              <el-tag
                size="small"
                :type="account.identityStatus === 'PENDING' ? 'warning' : 'success'"
                effect="plain"
                class="ml"
              >
                实名{{ operatorIdentityText }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="经办人身份证号">
              <span class="mono">{{ fullIdCard || account.idCardMasked || '未提交' }}</span>
              <el-button
                v-if="!fullIdCard && account.idCardMasked"
                text
                type="primary"
                size="small"
                :disabled="revealLock.locked"
                @click="onRevealIdCard"
              >{{ revealLock.locked ? '已停用' : '查看完整' }}</el-button>
            </el-descriptions-item>
            <el-descriptions-item label="联系电话">
              <span class="mono">{{ fullPhone || maskPhone(account.phone) }}</span>
              <el-button
                v-if="!fullPhone"
                text
                type="primary"
                size="small"
                :disabled="revealLock.locked"
                @click="onRevealPhone"
              >{{ revealLock.locked ? '已停用' : '查看完整' }}</el-button>
            </el-descriptions-item>
            <el-descriptions-item label="提交时间">
              {{ account.enterpriseSubmittedAt || account.createdAt }}
            </el-descriptions-item>
          </el-descriptions>

          <div class="sec-title">资质材料</div>
          <div class="materials">
            <div class="mat">
              <div class="mat-label">营业执照（副本）</div>
              <el-image
                v-if="account.licenseUrl"
                :src="account.licenseUrl"
                :preview-src-list="[account.licenseUrl]"
                fit="contain"
                class="mat-img"
                preview-teleported
              />
              <div v-else class="mat-empty">未上传</div>
            </div>
            <div class="mat">
              <div class="mat-label">经办人授权委托书</div>
              <el-image
                v-if="account.authLetterUrl"
                :src="account.authLetterUrl"
                :preview-src-list="[account.authLetterUrl]"
                fit="contain"
                class="mat-img"
                preview-teleported
              />
              <div v-else class="mat-empty">未上传</div>
            </div>
          </div>

          <!-- 经办人实名材料：企业资质与"具体是谁在办"是两件事，只审执照等于没审经办人 -->
          <div class="sec-title">经办人实名材料</div>
          <div class="materials">
            <div class="mat">
              <div class="mat-label">身份证人像面</div>
              <el-image
                v-if="account.idCardFrontUrl"
                :src="account.idCardFrontUrl"
                :preview-src-list="[account.idCardFrontUrl]"
                fit="contain"
                class="mat-img"
                preview-teleported
              />
              <div v-else class="mat-empty">未提交实名</div>
            </div>
            <div class="mat">
              <div class="mat-label">身份证国徽面</div>
              <el-image
                v-if="account.idCardBackUrl"
                :src="account.idCardBackUrl"
                :preview-src-list="[account.idCardBackUrl]"
                fit="contain"
                class="mat-img"
                preview-teleported
              />
              <div v-else class="mat-empty">未提交实名</div>
            </div>
          </div>
        </template>

        <!-- 实名认证 -->
        <template v-else>
          <el-descriptions :column="1" border size="small" class="info">
            <el-descriptions-item label="姓名">{{ account.realName || '—' }}</el-descriptions-item>
            <el-descriptions-item label="身份证号">
              <span class="mono" :class="{ 'id-full': fullIdCard }">
                {{ fullIdCard || account.idCardMasked || '—' }}
              </span>
              <el-button
                v-if="!fullIdCard && account.idCardMasked"
                text
                type="primary"
                size="small"
                :disabled="revealLock.locked"
                @click="onRevealIdCard"
              >{{ revealLock.locked ? '已停用' : '查看完整' }}</el-button>
              <span v-if="fullIdCard" class="hint">
                （{{ isSuperAdmin ? '超管直接可见' : '审核人可见' }} · 本次查看已留痕）
              </span>
              <span v-else class="hint">（查看完整号码会记入操作日志）</span>
            </el-descriptions-item>
            <el-descriptions-item label="手机号">
              <span class="mono">{{ fullPhone || maskPhone(account.phone) }}</span>
              <el-button
                v-if="!fullPhone"
                text
                type="primary"
                size="small"
                :disabled="revealLock.locked"
                @click="onRevealPhone"
              >{{ revealLock.locked ? '已停用' : '查看完整' }}</el-button>
            </el-descriptions-item>
            <el-descriptions-item label="账号类型">
              {{ isEnterprise ? `企业经办人 · ${account.company || ''}` : '个人用户' }}
            </el-descriptions-item>
            <el-descriptions-item label="提交时间">
              {{ account.identitySubmittedAt || account.createdAt }}
            </el-descriptions-item>
          </el-descriptions>

          <div class="idcard-materials">
            <div>
              <div class="sec-title">身份证人像面</div>
              <div class="materials single">
                <el-image
                  v-if="account.idCardFrontUrl"
                  :src="account.idCardFrontUrl"
                  :preview-src-list="[account.idCardFrontUrl]"
                  fit="contain"
                  class="mat-img wide"
                  preview-teleported
                />
                <div v-else class="mat-empty">未上传</div>
              </div>
            </div>
            <div>
              <div class="sec-title">身份证国徽面</div>
              <div class="materials single">
                <el-image
                  v-if="account.idCardBackUrl"
                  :src="account.idCardBackUrl"
                  :preview-src-list="[account.idCardBackUrl]"
                  fit="contain"
                  class="mat-img wide"
                  preview-teleported
                />
                <div v-else class="mat-empty">未上传</div>
              </div>
            </div>
          </div>
        </template>

        <el-alert
          v-if="missingMaterials"
          type="warning"
          :closable="false"
          show-icon
          class="tip"
          title="审核材料不完整"
          description="该项申请缺少必传材料，建议驳回并要求补齐后重新提交。"
        />
        <el-alert
          type="info"
          :closable="false"
          show-icon
          class="tip"
          title="审核通过后立即生效。"
        />

        <div class="sec-title">审核备注</div>
        <el-input
          v-model="remark"
          type="textarea"
          :rows="3"
          maxlength="200"
          show-word-limit
          placeholder="驳回必须填写原因（用户会收到通知）；通过时填写的补充说明会记入操作日志"
        />
      </template>
    </div>

    <template #footer>
      <div class="footer">
        <el-button :disabled="submitting" @click="reject">驳回</el-button>
        <el-button v-if="canApproveBoth" :loading="submitting" @click="approveBoth">一并通过</el-button>
        <el-button type="primary" :loading="submitting" @click="approve">通过</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.review-drawer {
  min-height: 200px;
}

.info {
  margin-bottom: 8px;
}

.ml {
  margin-left: 8px;
}

.hint {
  font-size: 12px;
  color: #9ca3af;
  margin-left: 4px;
}

.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.id-full {
  font-weight: 600;
  color: var(--ap-text);
}

.sec-title {
  font-size: 13px;
  font-weight: 600;
  margin: 16px 0 8px;
  color: var(--ap-text);
}

.materials {
  display: flex;
  gap: 12px;
}

.materials.single {
  display: block;
}

.idcard-materials {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.mat {
  flex: 1;
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  padding: 8px;
  background: #fafbfc;
}

.mat-label {
  font-size: 12px;
  color: var(--ap-text-secondary);
  margin-bottom: 6px;
}

.mat-img {
  width: 100%;
  height: 160px;
  background: #fff;
  border-radius: 4px;
  cursor: zoom-in;
}

.mat-img.wide {
  height: 220px;
}

.mat-empty {
  height: 160px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #cbd5e1;
  font-size: 13px;
}

.tip {
  margin: 16px 0 4px;
}

/* Element Plus 的 info 提示默认字色太浅，审核结论这类文字需要保证可读 */
:deep(.tip .el-alert__title),
:deep(.tip .el-alert__description) {
  color: var(--ap-text-secondary);
  font-weight: 400;
}

.footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
