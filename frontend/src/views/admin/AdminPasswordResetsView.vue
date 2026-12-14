<script setup lang="ts">
/**
 * 后台「密码找回」处理（v5.100）
 *
 * 两条来源共用一张表：
 *   · 人工核实（MANUAL）：看实名 / 资质 / 注册手机号，必要时回拨，确认是本人后生成重置码，
 *     电话或当面告知；重置码 10 分钟有效、错 5 次作废、明文只显示这一次。
 *   · 短信自助（SMS）：用户凭手机验证码自行重置，**无人值守**，这里只做留痕与事后追溯；
 *     这类记录状态多为「已完成」，默认的「待核实」筛选看不到，需切状态为全部。
 */
import { ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAdminPasswordResets, approvePasswordReset, rejectPasswordReset,
  type PasswordResetRowVO, type PasswordResetStatus
} from '@/api'
import { useReadOnly } from '@/utils/readonly'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import FilterBar from '@/components/FilterBar.vue'

/** 只读演示账号：能看待处理清单，不能核实/驳回/重新生成（服务端 403） */
const ro = useReadOnly()

const loading = ref(false)
const rows = ref<PasswordResetRowVO[]>([])
const total = ref(0)
const query = reactive({ status: 'PENDING', source: '', keyword: '', page: 1, size: 10 })

const STATUS_META: Record<PasswordResetStatus, { label: string; type: 'success' | 'warning' | 'info' | 'danger' }> = {
  PENDING: { label: '待核实', type: 'warning' },
  APPROVED: { label: '已批准', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' },
  USED: { label: '已完成', type: 'info' },
  INVALID: { label: '未通过核实', type: 'danger' }
}

const STATUS_OPTIONS: { value: string; label: string }[] = [
  { value: 'PENDING', label: '待核实' },
  { value: 'APPROVED', label: '已批准' },
  { value: 'REJECTED', label: '已驳回' },
  { value: 'USED', label: '已完成' },
  { value: 'INVALID', label: '未通过核实' },
  { value: 'ALL', label: '全部' }
]

/** 来源筛选：空 = 不限 */
const SOURCE_OPTIONS: { value: string; label: string }[] = [
  { value: '', label: '全部来源' },
  { value: 'MANUAL', label: '人工核实' },
  { value: 'SMS', label: '短信自助' }
]

function asRow(row: unknown): PasswordResetRowVO {
  return row as PasswordResetRowVO
}

async function load() {
  loading.value = true
  try {
    const res = await fetchAdminPasswordResets({
      status: query.status === 'ALL' ? undefined : query.status,
      source: query.source || undefined,
      keyword: query.keyword.trim() || undefined,
      page: query.page,
      size: query.size
    })
    rows.value = res.list
    total.value = res.total
  } catch (e) {
    ElMessage.error((e as Error).message || '加载失败')
  } finally {
    loading.value = false
  }
}

function onSearch() {
  query.page = 1
  load()
}

function onReset() {
  query.status = 'PENDING'
  query.source = ''
  query.keyword = ''
  query.page = 1
  load()
}

// ---------------- 批准 ----------------
const codeVisible = ref(false)
const approving = ref(false)
const approved = ref<{ code: string; expiresAt: string; username: string; phone: string } | null>(null)

async function onApprove(row: PasswordResetRowVO) {
  try {
    await ElMessageBox.confirm(
      `确认为「${row.username}」生成重置码？\n\n请先核实：① 注册手机号与本人一致；② 证件后四位与实名/资质资料一致（必要时电话回拨）。\n重置码 10 分钟有效，生成后请电话告知本人。`,
      '核实通过',
      { type: 'warning', confirmButtonText: '确认已核实' }
    )
  } catch {
    return
  }
  approving.value = true
  try {
    const r = await approvePasswordReset(row.id)
    approved.value = r
    codeVisible.value = true
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '生成失败')
  } finally {
    approving.value = false
  }
}

// ---------------- 驳回 ----------------
async function onReject(row: PasswordResetRowVO) {
  let remark = ''
  try {
    const { value } = await ElMessageBox.prompt(
      `驳回后用户会在查询页看到这条原因，请写清楚需要补充什么。`,
      `驳回：${row.username}`,
      {
        type: 'warning',
        confirmButtonText: '确认驳回',
        inputPlaceholder: '例如：注册手机号与提交手机号不一致，请用原号码重新提交',
        inputValidator: (v: string) => (!!v && v.trim().length >= 4) || '请填写至少 4 个字的原因'
      }
    )
    remark = value.trim()
  } catch {
    return
  }
  try {
    await rejectPasswordReset(row.id, remark)
    ElMessage.success('已驳回')
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '驳回失败')
  }
}

async function copyCode() {
  if (!approved.value) return
  try {
    await navigator.clipboard.writeText(approved.value.code)
    ElMessage.success('重置码已复制')
  } catch {
    ElMessage.warning('复制失败，请手动读出')
  }
}

onMounted(load)
</script>

<template>
  <div class="pr-page">
    <PageHeader
      title="密码找回"
      desc="人工核实：确认本人身份后生成一次性重置码，电话或当面告知；短信自助：用户凭手机验证码自行重置，这里只做留痕，需把状态切到「全部」才看得到。"
    />

    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="pr-alert"
      title="重置码只显示一次（10 分钟有效、错 5 次作废）。核实前请对照实名/资质资料，避免被冒充者重置他人密码。"
    />

    <div class="ap-card">
      <FilterBar embedded @search="onSearch" @reset="onReset">
        <el-select v-model="query.status" style="width: 150px" @change="onSearch">
          <el-option v-for="o in STATUS_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="query.source" style="width: 140px" @change="onSearch">
          <el-option v-for="o in SOURCE_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-input
          v-model="query.keyword"
          placeholder="账号 / 申请编号 / 手机号"
          clearable
          style="width: 240px"
          @keyup.enter="onSearch"
        />
      </FilterBar>

      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column label="申请编号" width="180">
          <template #default="{ row }">
            <span class="mono">{{ row.requestNo }}</span>
          </template>
        </el-table-column>
        <el-table-column label="账号" min-width="170">
          <template #default="{ row }">
            <div class="cell-main">{{ row.username }}</div>
            <div class="cell-sub">
              {{ row.userType === 'ENTERPRISE' ? '企业' : '个人' }} · 证件 {{ row.identityTail || '—' }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="来源" width="105">
          <template #default="{ row }">
            <el-tag
              size="small"
              effect="plain"
              :type="asRow(row).source === 'SMS' ? 'success' : 'info'"
            >
              {{ asRow(row).sourceText || (asRow(row).source === 'SMS' ? '短信自助' : '人工核实') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="注册手机号" width="125">
          <template #default="{ row }">{{ row.contactPhone }}</template>
        </el-table-column>
        <el-table-column label="提交时间" width="160">
          <template #default="{ row }">{{ row.createdAt || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <el-tag :type="STATUS_META[asRow(row).status]?.type || 'info'" size="small" effect="plain">
              {{ asRow(row).statusText }}
            </el-tag>
            <div v-if="asRow(row).status === 'INVALID' && asRow(row).invalidReason" class="cell-sub">
              {{ asRow(row).invalidReason }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="备注 / 原因" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="cell-sub">{{ asRow(row).reviewRemark || asRow(row).note || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="170" fixed="right">
          <template #default="{ row }">
            <!-- 短信自助记录是用户自己走完的，后台不提供"重新生成"，否则会绕开手机验证 -->
            <template v-if="asRow(row).source !== 'SMS' && asRow(row).status === 'PENDING'">
              <el-button link type="primary" size="small" :loading="approving" :disabled="ro.disabled" :title="ro.tip" @click="onApprove(asRow(row))">
                核实通过
              </el-button>
              <el-button link type="danger" size="small" :disabled="ro.disabled" :title="ro.tip" @click="onReject(asRow(row))">驳回</el-button>
            </template>
            <el-button
              v-else-if="asRow(row).source !== 'SMS' && asRow(row).status === 'APPROVED'"
              link
              type="warning"
              size="small"
              :loading="approving"
              :disabled="ro.disabled"
              :title="ro.tip"
              @click="onApprove(asRow(row))"
            >重新生成</el-button>
            <span v-else-if="asRow(row).source === 'SMS'" class="cell-sub">用户自助，无需处理</span>
            <span v-else class="cell-sub">
              {{ asRow(row).reviewedBy ? '由 ' + asRow(row).reviewedBy + ' 处理' : '—' }}
            </span>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="没有符合条件的申请" hint="试试切换状态筛选" icon="search" compact />
        </template>
      </el-table>

      <div v-if="total > query.size" class="pager">
        <el-pagination
          v-model:current-page="query.page"
          :page-size="query.size"
          :total="total"
          layout="prev, pager, next, total"
          @current-change="load"
        />
      </div>
    </div>

    <!-- 一次性重置码 -->
    <el-dialog v-model="codeVisible" title="重置码已生成" width="480px" align-center class="ap-modal">
      <p class="code-lead">
        请电话联系 <b>{{ approved?.phone }}</b>（{{ approved?.username }}），告知以下 6 位重置码：
      </p>
      <div class="code-box">{{ approved?.code }}</div>
      <p class="code-tip">
        有效期至 {{ approved?.expiresAt }}；关闭后无法再次查看，用户输错 5 次即作废。
      </p>
      <template #footer>
        <el-button @click="copyCode">复制</el-button>
        <el-button type="primary" @click="codeVisible = false">已告知本人</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.pr-page {
  padding-bottom: 24px;
}

.ap-page-sub {
  margin: -6px 0 14px;
  font-size: 13px;
  color: var(--ap-text-secondary);
  line-height: 1.7;
}

.pr-alert {
  margin-bottom: 12px;
}

.filter-row {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.cell-main {
  font-size: 13px;
}

.cell-sub {
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}

.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
}

.code-lead {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.7;
}

.code-box {
  margin: 0 auto 12px;
  padding: 14px 0;
  text-align: center;
  font-size: 32px;
  font-weight: 700;
  letter-spacing: 8px;
  color: var(--ap-primary);
  background: #f5f8ff;
  border: 1px dashed #b6cdf7;
  border-radius: 10px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}

.code-tip {
  margin: 0;
  font-size: 12px;
  color: #b45309;
  line-height: 1.7;
}
</style>
