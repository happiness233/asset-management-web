<script setup lang="ts">
/**
 * 线索跟进面板（v5.84 起放在标的线索详情的居中弹窗里）
 *
 * 从 AdminLeadDetailView 抽出来：表格只负责汇总，弹窗只放"这个人聊到哪一步"，
 * 避免详情页把表格与表单写在同一层模板里，越改越乱。
 */
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  updateLeadStatus, LEAD_STATUS_LABELS, leadFollowLabel,
  type LeadVO, type LeadStatus
} from '@/api'
import { useReadOnly } from '@/utils/readonly'

const props = defineProps<{ lead: LeadVO }>()
const emit = defineEmits<{ (e: 'updated'): void }>()
/** 只读演示账号：可以看跟进记录，但不能保存（服务端同样 403） */
const ro = useReadOnly()

const FOLLOWABLE: LeadStatus[] = ['FOLLOWING', 'VALID', 'INVALID']
const TERMINAL: LeadStatus[] = ['DEAL', 'CLOSED', 'CANCELLED']
const isTerminal = (s: LeadStatus) => TERMINAL.includes(s)

/** 跟进方式统一用英文码，中文由 leadFollowLabel 出（库里历史数据两种写法都有） */
const FOLLOW_TYPE_OPTIONS = [
  { value: 'PHONE', label: '电话' },
  { value: 'WECHAT', label: '微信' },
  { value: 'VISIT', label: '到访' },
  { value: 'OTHER', label: '其他' }
]

const followType = ref('PHONE')
const status = ref<LeadStatus>('FOLLOWING')
const content = ref('')
const saving = ref(false)

watch(
  // 保存跟进后父页会重新拉数据，状态可能已推进；这里同步重置表单，避免下拉停留在旧状态
  () => [props.lead.id, props.lead.status],
  () => {
    followType.value = 'PHONE'
    status.value = isTerminal(props.lead.status)
      ? props.lead.status
      : (FOLLOWABLE.includes(props.lead.status) ? props.lead.status : 'FOLLOWING')
    content.value = ''
  },
  { immediate: true }
)

async function submit() {
  if (!content.value.trim()) {
    ElMessage.warning('请填写跟进内容')
    return
  }
  saving.value = true
  try {
    await updateLeadStatus(props.lead.id, status.value, content.value, followType.value)
    ElMessage.success('跟进记录已保存')
    content.value = ''
    emit('updated')
  } catch (e) {
    ElMessage.error((e as Error).message || '保存失败')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="follow-panel">
    <div class="block">
      <div class="block-title">客户留言</div>
      <div class="remark">{{ lead.remark || '（未填写）' }}</div>
    </div>

    <div class="block">
      <div class="block-title">跟进记录（{{ lead.follows?.length || 0 }}）</div>
      <div v-if="!lead.follows?.length" class="follow-empty">
        还没有跟进记录，建议 24 小时内首次联系
      </div>
      <el-timeline v-else class="timeline">
        <el-timeline-item
          v-for="(f, i) in lead.follows"
          :key="i"
          :timestamp="f.createdAt"
          placement="top"
        >
          <div class="follow-head">
            <el-tag size="small" effect="plain">{{ leadFollowLabel(f.followType) }}</el-tag>
            <span class="op">{{ f.operatorName }}</span>
          </div>
          <div class="follow-content">{{ f.content }}</div>
        </el-timeline-item>
      </el-timeline>
    </div>

    <div class="block">
      <div class="block-title">新增跟进</div>
      <el-form label-width="76px" class="follow-form">
        <el-form-item label="方式">
          <el-radio-group v-model="followType">
            <el-radio-button
              v-for="t in FOLLOW_TYPE_OPTIONS"
              :key="t.value"
              :value="t.value"
            >{{ t.label }}</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="!isTerminal(lead.status)" label="推进到">
          <div class="status-row">
            <el-select v-model="status" style="width: 180px">
              <el-option
                v-for="s in FOLLOWABLE"
                :key="s"
                :label="LEAD_STATUS_LABELS[s]"
                :value="s"
              />
            </el-select>
            <span class="hint">成交请用行内「成交」按钮（会锁定资产并关闭其他意向）</span>
          </div>
        </el-form-item>
        <el-form-item v-else label="状态">
          <span class="readonly">
            该意向已结束（{{ LEAD_STATUS_LABELS[lead.status] }}），不能修改状态；仍可补充沟通记录
          </span>
        </el-form-item>
        <el-form-item label="内容">
          <el-input
            v-model="content"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            placeholder="例如：已电话沟通，客户预算 310 万，约定周六看房"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" :disabled="ro.disabled" :title="ro.tip" @click="submit">保存跟进</el-button>
        </el-form-item>
      </el-form>
    </div>
  </div>
</template>

<style scoped>
.follow-panel {
  padding: 4px 8px 0;
}

.block {
  margin-bottom: 14px;
}

.block-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 8px;
  padding-left: 8px;
  border-left: 3px solid var(--ap-primary);
}

.remark {
  font-size: 13px;
  background: #fff;
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  padding: 10px 12px;
  line-height: 1.7;
}

.timeline {
  padding-left: 4px;
}

/* 空态用一条轻提示，不用大插画：弹窗里插画会吃掉半屏高度，反而看不清表单 */
.follow-empty {
  font-size: 13px;
  color: #9ca3af;
  background: #fafbfc;
  border: 1px dashed var(--ap-border);
  border-radius: 6px;
  padding: 12px 14px;
}

.follow-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.op {
  font-size: 12px;
  color: #9ca3af;
}

.follow-content {
  margin-top: 4px;
  font-size: 13px;
  line-height: 1.7;
}

.status-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.hint {
  font-size: 12px;
  color: #9ca3af;
}

.readonly {
  font-size: 13px;
  color: var(--ap-text-secondary);
  line-height: 1.6;
}

.follow-form {
  background: #fff;
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  padding: 12px 12px 0;
}
</style>
