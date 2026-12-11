<script setup lang="ts">
/**
 * 「最近给这个账号发过什么」
 *
 * 为什么放在详情抽屉里：发站内信是对象型操作，主入口就该跟着对象走。
 * 发之前先看历史，能避免重复触达、也避免"刚驳回又发一条欢迎消息"这类事故。
 * 数据源是操作日志 SEND_MESSAGE（后台发送时已留痕），不另建一份消息副本。
 */
import { ref, watch } from 'vue'
import { fetchOperationLogs, type OperationLog } from '@/api'

const props = defineProps<{ accountName: string }>()
const rows = ref<OperationLog[]>([])

async function load() {
  if (!props.accountName) { rows.value = []; return }
  const logs = await fetchOperationLogs({
    type: 'SEND_MESSAGE',
    keyword: props.accountName
  })
  rows.value = logs.slice(0, 3)
}

watch(() => props.accountName, () => { void load() }, { immediate: true })
</script>

<template>
  <div class="sent-history">
    <h3 class="sec-title">最近发送记录</h3>
    <div v-if="rows.length" class="sent-list">
      <div v-for="r in rows" :key="r.id" class="sent-line">
        <span class="sent-time">{{ r.createdAt }}</span>
        <span class="sent-detail">{{ r.detail }}</span>
        <span class="sent-by">{{ r.operator }}</span>
      </div>
    </div>
    <div v-else class="sent-empty">暂无发送记录</div>
  </div>
</template>

<style scoped>
.sec-title {
  font-size: 13px;
  font-weight: 600;
  margin: 16px 0 8px;
  color: var(--ap-text);
}

.sent-list {
  border: 1px solid var(--ap-border);
  border-radius: 6px;
  overflow: hidden;
}

.sent-line {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 10px;
  font-size: 12px;
  border-bottom: 1px solid var(--ap-border);
}

.sent-line:last-child {
  border-bottom: none;
}

.sent-time {
  color: #9ca3af;
  white-space: nowrap;
}

.sent-detail {
  flex: 1;
  color: var(--ap-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sent-by {
  color: #9ca3af;
  white-space: nowrap;
}

.sent-empty {
  font-size: 12px;
  color: #9ca3af;
  padding: 6px 0;
}
</style>
