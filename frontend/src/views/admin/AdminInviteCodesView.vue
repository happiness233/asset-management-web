<script setup lang="ts">
/**
 * 后台：邀请码管理
 *
 * 为什么必须有：企业注册强依赖邀请码，若运营侧没有发放/作废入口，
 * 整条企业准入链路就断了（只能找开发改代码）。
 *
 * 规则：
 *   · 一码一企（使用后即绑定企业，不可再用）
 *   · 可设置有效期，过期自动失效
 *   · 仅「未使用」状态可作废；已使用的不可作废（需走企业封禁）
 */
import { ref, computed, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchInviteCodes, generateInviteCodes, voidInviteCode, deleteInviteCode,
  type InviteCode, type InviteCodeStatus
} from '@/api'
import { exportToCsv, stampedName } from '@/utils/export'
import { onMockDataChange } from '@/api'
import { useUserStore } from '@/stores/user'
import { useReadOnly } from '@/utils/readonly'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import FilterBar from '@/components/FilterBar.vue'

const userStore = useUserStore()
/** 账号级只读：能看邀请码清单，不能生成/作废/删除 */
const ro = useReadOnly()

const loading = ref(true)
const rows = ref<InviteCode[]>([])
const keyword = ref('')
const statusFilter = ref<'' | InviteCodeStatus>('')

const STATUS_META: Record<InviteCodeStatus, { label: string; type: string }> = {
  UNUSED: { label: '未使用', type: 'success' },
  USED: { label: '已使用', type: 'info' },
  VOID: { label: '已作废', type: 'danger' },
  EXPIRED: { label: '已过期', type: 'warning' }
}

const stat = computed(() => ({
  total: rows.value.length,
  unused: rows.value.filter((r) => r.status === 'UNUSED').length,
  used: rows.value.filter((r) => r.status === 'USED').length,
  invalid: rows.value.filter((r) => r.status === 'VOID' || r.status === 'EXPIRED').length
}))
const headerStats = computed(() => [
  { label: '未使用', value: stat.value.unused },
  { label: '已使用', value: stat.value.used },
  { label: '失效', value: stat.value.invalid }
])

async function load() {
  loading.value = true
  try {
    rows.value = await fetchInviteCodes({
      keyword: keyword.value || undefined,
      status: statusFilter.value || undefined
    })
  } finally {
    loading.value = false
  }
}

function onSearch() {
  load()
}
function onReset() {
  keyword.value = ''
  statusFilter.value = ''
  load()
}

function asCode(row: unknown): InviteCode {
  return row as InviteCode
}
function metaOf(row: unknown) {
  return STATUS_META[asCode(row).status]
}

// ---------------- 生成邀请码 ----------------
const genVisible = ref(false)
const genCount = ref(1)
const genDays = ref(90)
const genRemark = ref('')
const generating = ref(false)
const generatedCodes = ref<InviteCode[]>([])

function openGenerate() {
  genCount.value = 1
  genDays.value = 90
  genRemark.value = ''
  generatedCodes.value = []
  genVisible.value = true
}

async function confirmGenerate() {
  generating.value = true
  try {
    const created = await generateInviteCodes(genCount.value, genDays.value, genRemark.value)
    generatedCodes.value = created
    ElMessage.success(`已生成 ${created.length} 个邀请码`)
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '生成失败')
  } finally {
    generating.value = false
  }
}

/** 复制到剪贴板（失败时降级为手动复制提示） */
async function copyCode(code: string) {
  try {
    await navigator.clipboard.writeText(code)
    ElMessage.success(`已复制：${code}`)
  } catch {
    ElMessage.warning(`请手动复制：${code}`)
  }
}

async function copyAllGenerated() {
  const text = generatedCodes.value.map((c) => c.code).join('\n')
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(`已复制 ${generatedCodes.value.length} 个邀请码`)
  } catch {
    ElMessage.warning('复制失败，请手动选取')
  }
}

// ---------------- 删除 ----------------
/**
 * 删除邀请码（逻辑删除，从列表移除）
 * 已使用的码关联了企业，删除前提示可能丢失线索
 */
async function onDelete(row: InviteCode) {
  const tip = row.status ===
    'USED'
      ? '该邀请码已绑定企业「' + (row.boundCompany || '-') + '」，删除后列表中不再显示该记录。确认删除？'
      : '删除后该邀请码将从列表中移除（不再显示）。确认删除？'
  try {
    await ElMessageBox.confirm(tip, 
      '删除邀请码',
      { type: 'warning', confirmButtonText: '确认删除' }
    )
    await deleteInviteCode(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error((e as Error).message || '删除失败')
  }
}

// ---------------- 作废 ----------------
const voidVisible = ref(false)
const voidTarget = ref<InviteCode | null>(null)
const voidReason = ref('')
const voiding = ref(false)

const VOID_REASONS = ['客户取消合作', '发放对象有误', '超过合作期限', '邀请码泄露风险']

function openVoid(row: unknown) {
  const r = asCode(row)
  if (r.status !== 'UNUSED') {
    ElMessage.warning(
      r.status === 'USED' ? '已使用的邀请码不可作废，如需限制请封禁对应企业' : '该邀请码已失效'
    )
    return
  }
  voidTarget.value = r
  voidReason.value = ''
  voidVisible.value = true
}

async function confirmVoid() {
  if (!voidTarget.value) return
  if (!voidReason.value.trim()) {
    ElMessage.warning('请填写作废原因')
    return
  }
  voiding.value = true
  try {
    await voidInviteCode(voidTarget.value.id, voidReason.value.trim())
    ElMessage.success('已作废')
    voidVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error((e as Error).message || '作废失败')
  } finally {
    voiding.value = false
  }
}

async function onExport() {
  if (!rows.value.length) {
    ElMessage.warning('没有可导出的数据')
    return
  }
  exportToCsv(
    stampedName('邀请码清单'),
    [
      { label: '邀请码', value: (r) => r.code },
      { label: '状态', value: (r) => STATUS_META[r.status].label },
      { label: '有效期至', value: (r) => r.expireAt },
      { label: '绑定企业', value: (r) => r.boundCompany || '' },
      { label: '备注', value: (r) => r.remark || '' },
      { label: '创建时间', value: (r) => r.createdAt },
      { label: '使用时间', value: (r) => r.usedAt || '' },
      { label: '作废原因', value: (r) => r.voidReason || '' }
    ],
    rows.value
  )
  ElMessage.success('已导出，可用 Excel 打开')
}

load()

// 数据变更通知：本页写操作后自动刷新列表/角标
onUnmounted(onMockDataChange(load))

</script>

<template>
  <div class="admin-invite">
    <PageHeader
      title="邀请码管理"
      desc="生成企业注册邀请码，跟踪使用与失效状态"
      :stats="headerStats"
    >
      <template #actions>
        <el-button @click="onExport">导出</el-button>
        <el-button type="primary" :disabled="ro.disabled" :title="ro.tip" @click="openGenerate">+ 生成邀请码</el-button>
      </template>
    </PageHeader>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="explain"
      title="一码一企，使用后即绑定企业且不可重复使用"
    />

    <FilterBar @search="onSearch" @reset="onReset">
      <template #extra><el-button @click="load">刷新</el-button></template>
      <el-input
        v-model="keyword"
        placeholder="邀请码 / 备注 / 绑定企业"
        clearable
        style="width: 260px"
        @keyup.enter="onSearch"
        @clear="onSearch"
      />
      <el-select v-model="statusFilter" placeholder="状态" clearable style="width: 140px" @change="onSearch">
        <el-option label="未使用" value="UNUSED" />
        <el-option label="已使用" value="USED" />
        <el-option label="已作废" value="VOID" />
        <el-option label="已过期" value="EXPIRED" />
      </el-select>
    </FilterBar>

    <div class="ap-card">
      <el-table v-loading="loading" :data="rows" stripe class="ap-table" style="width: 100%">
        <el-table-column label="邀请码" width="160">
          <template #default="{ row }">
            <span class="code">{{ row.code }}</span>
            <el-button
              v-if="row.status === 'UNUSED'"
              text
              type="primary"
              size="small"
              @click="copyCode(row.code)"
            >复制</el-button>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="96" align="center">
          <template #default="{ row }">
            <el-tag :type="metaOf(row).type as never" size="small">{{ metaOf(row).label }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="expireAt" label="有效期至" width="120" />
        <el-table-column label="绑定企业 / 备注" min-width="220">
          <template #default="{ row }">
            <div v-if="row.boundCompany" class="bound">{{ row.boundCompany }}</div>
            <div class="cell-sub">{{ row.remark || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" width="158" />
        <el-table-column label="失效原因" min-width="150">
          <template #default="{ row }">{{ row.voidReason || (row.status === 'EXPIRED' ? '超过有效期' : '—') }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'UNUSED'"
              text
              type="danger"
              size="small"
              :disabled="ro.disabled"
              :title="ro.tip"
              @click="openVoid(row)"
            >作废</el-button>
            <el-button
              v-if="userStore.isSuperAdmin"
              text
              type="danger"
              size="small"
              :disabled="ro.disabled"
              :title="ro.tip"
              @click="onDelete(asCode(row))"
            >删除</el-button>
          </template>
        </el-table-column>
      
        <template #empty>
          <EmptyState title="没有符合条件的邀请码" hint="试试调整筛选条件" icon="search" compact />
        </template>
      </el-table>
    </div>

    <!-- 生成邀请码 -->
    <el-dialog v-model="genVisible" title="生成邀请码" width="520px" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="生成数量">
          <el-input-number v-model="genCount" :min="1" :max="20" />
          <span class="hint">单次最多 20 个</span>
        </el-form-item>
        <el-form-item label="有效期">
          <el-input-number v-model="genDays" :min="1" :max="365" />
          <span class="hint">天（自生成之日起）</span>
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="genRemark"
            placeholder="发放对象 / 用途，便于日后追溯"
            maxlength="100"
            show-word-limit
          />
        </el-form-item>
      </el-form>

      <div v-if="generatedCodes.length" class="generated">
        <div class="generated-head">
          <b>本次生成（请复制发给客户）</b>
          <el-button text type="primary" size="small" @click="copyAllGenerated">复制全部</el-button>
        </div>
        <div class="code-list">
          <el-tag
            v-for="c in generatedCodes"
            :key="c.id"
            class="code-tag"
            effect="plain"
            @click="copyCode(c.code)"
          >{{ c.code }}</el-tag>
        </div>
      </div>

      <template #footer>
        <el-button @click="genVisible = false">关闭</el-button>
        <el-button type="primary" :loading="generating" :disabled="ro.disabled" @click="confirmGenerate">
          生成
        </el-button>
      </template>
    </el-dialog>

    <!-- 作废 -->
    <el-dialog v-model="voidVisible" title="作废邀请码" width="500px" destroy-on-close>
      <template v-if="voidTarget">
        <el-alert type="warning" :closable="false" show-icon class="void-tip">
          <template #title>「{{ voidTarget.code }}」将被作废，无法再用于企业注册</template>
        </el-alert>
        <el-form label-width="88px">
          <el-form-item label="作废原因" required>
            <el-input
              v-model="voidReason"
              type="textarea"
              :rows="2"
              placeholder="请填写作废原因（会记入操作日志）"
              maxlength="200"
              show-word-limit
            />
          </el-form-item>
          <el-form-item label="常用原因">
            <div class="preset-list">
              <el-tag
                v-for="p in VOID_REASONS"
                :key="p"
                class="preset"
                :effect="voidReason === p ? 'dark' : 'plain'"
                @click="voidReason = p"
              >{{ p }}</el-tag>
            </div>
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="voidVisible = false">取消</el-button>
        <el-button type="danger" :loading="voiding" :disabled="ro.disabled" @click="confirmVoid">确认作废</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.admin-invite {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.page-head .ap-page-title {
  margin: 0;
}

.head-right {
  margin-left: auto;
  display: flex;
  gap: 10px;
}

.explain {
  align-items: flex-start;
}

.filter {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
}

.code {
  font-family: Consolas, Monaco, monospace;
  font-weight: 600;
  letter-spacing: 0.4px;
}

.bound {
  font-size: 13px;
}

.cell-sub {
  font-size: 12px;
  color: #9ca3af;
}

.hint {
  margin-left: 10px;
  font-size: 12px;
  color: var(--ap-text-secondary);
}

.generated {
  margin-top: 8px;
  padding: 12px 14px;
  background: var(--ap-bg);
  border-radius: var(--ap-radius);
}

.generated-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 10px;
  font-size: 13px;
}

.code-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.code-tag {
  cursor: pointer;
  font-family: Consolas, Monaco, monospace;
}

.void-tip {
  margin-bottom: 16px;
}

.preset-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.preset {
  cursor: pointer;
}
</style>
