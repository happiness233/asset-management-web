<script setup lang="ts">
/**
 * 账号类型能力标签管理弹窗（后台用户管理 / 企业管理共用）。
 *
 * 只改展示标签，不动权限。写操作后立即让前端账号类型配置缓存失效，
 * 下次进资料页/注册页就能看到新标签。
 */
import { ref, computed, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchAccountCapabilities, createAccountCapability, updateAccountCapability, deleteAccountCapability,
  type AdminAccountCapability
} from '@/api'
import { loadAccountProfiles } from '@/utils/account-profile'

const props = defineProps<{
  modelValue: boolean
  /** 打开时默认选中的类型 */
  accountCode?: 'PERSONAL' | 'ENTERPRISE'
}>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean]; changed: [] }>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const loading = ref(false)
const rows = ref<AdminAccountCapability[]>([])
const tab = ref<'PERSONAL' | 'ENTERPRISE'>(props.accountCode || 'PERSONAL')
const newLabel = ref('')
const newSort = ref<number>(99)
const adding = ref(false)

const shown = computed(() => rows.value.filter((r) => r.accountCode === tab.value))

async function load() {
  loading.value = true
  try {
    rows.value = await fetchAccountCapabilities()
  } catch (e) {
    ElMessage.error((e as Error).message || '加载能力标签失败')
  } finally {
    loading.value = false
  }
}

watch(() => props.modelValue, (v) => {
  if (v) {
    tab.value = props.accountCode || 'PERSONAL'
    load()
  }
})

/** 写操作后统一通知：刷新后端缓存由服务端清，这里刷新前端缓存 */
async function afterChange(message: string) {
  ElMessage.success(message)
  await loadAccountProfiles(true)
  emit('changed')
  await load()
}

async function onAdd() {
  const label = newLabel.value.trim()
  if (!label) { ElMessage.warning('请输入能力标签'); return }
  adding.value = true
  try {
    await createAccountCapability({ accountCode: tab.value, label, sortNo: newSort.value })
    newLabel.value = ''
    await afterChange('已新增能力标签')
  } catch (e) {
    ElMessage.error((e as Error).message || '新增失败')
  } finally {
    adding.value = false
  }
}

async function onUpdate(row: AdminAccountCapability) {
  try {
    await updateAccountCapability(row.id, {
      label: row.label.trim(), sortNo: row.sortNo, enabled: row.enabled
    })
    await afterChange('已保存')
  } catch (e) {
    ElMessage.error((e as Error).message || '保存失败')
    await load()
  }
}

async function onDelete(row: AdminAccountCapability) {
  try {
    await ElMessageBox.confirm(`删除能力标签「${row.label}」？删除后前台立即不再显示。`, '删除确认', {
      type: 'warning', confirmButtonText: '删除'
    })
  } catch { return }
  try {
    await deleteAccountCapability(row.id)
    await afterChange('已删除')
  } catch (e) {
    ElMessage.error((e as Error).message || '删除失败')
  }
}
</script>

<template>
  <el-dialog v-model="visible" title="账号类型能力标签" width="640px" destroy-on-close>
    <p class="tip">能力标签只控制前台展示，不影响权限。修改后所有页面立即生效。</p>

    <el-tabs v-model="tab">
      <el-tab-pane label="个人账号" name="PERSONAL" />
      <el-tab-pane label="企业账号" name="ENTERPRISE" />
    </el-tabs>

    <div v-loading="loading" class="list">
      <div v-for="row in shown" :key="row.id" class="row">
        <el-input v-model="row.label" size="small" class="label-input" maxlength="16" />
        <el-input-number v-model="row.sortNo" size="small" :min="0" :max="999" controls-position="right" class="sort-input" />
        <el-switch
          :model-value="row.enabled === 1"
          size="small"
          @change="(v: string | number | boolean) => { row.enabled = v ? 1 : 0; onUpdate(row) }"
        />
        <el-button size="small" type="primary" plain @click="onUpdate(row)">保存</el-button>
        <el-button size="small" type="danger" plain @click="onDelete(row)">删除</el-button>
      </div>
      <el-empty v-if="!loading && !shown.length" description="该账号类型暂无能力标签" :image-size="60" />
    </div>

    <div class="add-row">
      <el-input v-model="newLabel" size="small" placeholder="新能力标签，如 资产委托" maxlength="16"
        @keyup.enter="onAdd" />
      <el-input-number v-model="newSort" size="small" :min="0" :max="999" controls-position="right" />
      <el-button size="small" type="primary" :loading="adding" @click="onAdd">新增</el-button>
    </div>
  </el-dialog>
</template>

<style scoped>
.tip { margin: 0 0 12px; font-size: 12px; color: var(--ap-text-secondary); }
.list { min-height: 120px; max-height: 340px; overflow-y: auto; }
.row { display: flex; align-items: center; gap: 8px; padding: 6px 0; border-bottom: 1px solid var(--ap-border, #e5e7eb); }
.label-input { flex: 1; min-width: 0; }
.sort-input { width: 110px; flex: 0 0 110px; }
.add-row { display: flex; gap: 8px; align-items: center; margin-top: 16px; padding-top: 14px; border-top: 1px dashed var(--ap-border, #e5e7eb); }
.add-row .el-input { flex: 1; min-width: 0; }
.add-row .el-input-number { width: 110px; flex: 0 0 110px; }
</style>
