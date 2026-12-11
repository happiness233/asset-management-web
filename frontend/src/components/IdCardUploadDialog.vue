<script setup lang="ts">
/**
 * 身份证正反面上传弹窗
 *
 * 为什么合成一个入口：认证页只放一个「上传身份证」卡片，点开后在弹窗里
 * 分「人像面 / 国徽面」两个位置，用户不用面对并排两个独立上传控件，
 * 但审核需要的两张材料一张都不会少。
 */
import { computed } from 'vue'
import FileUpload from '@/components/FileUpload.vue'

const props = defineProps<{
  modelValue: boolean
  front?: string
  back?: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'update:front', v: string): void
  (e: 'update:back', v: string): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const front = computed({
  get: () => props.front || '',
  set: (v: string) => emit('update:front', v || '')
})

const back = computed({
  get: () => props.back || '',
  set: (v: string) => emit('update:back', v || '')
})
</script>

<template>
  <el-dialog
    v-model="visible"
    title="上传身份证照片"
    width="720px"
    align-center
    class="ap-modal"
  >
    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="tip"
      title="请上传身份证正反面，两面齐全后才能提交实名认证"
    >
      <template #default>
        人像面用于核对姓名与身份证号；国徽面用于核对签发机关与有效期限。照片需完整、清晰、无遮挡。
      </template>
    </el-alert>

    <div class="idcard-grid">
      <section class="slot">
        <div class="slot-head">
          <b>人像面</b>
          <el-tag v-if="front" type="success" size="small" effect="plain">已上传</el-tag>
          <el-tag v-else type="warning" size="small" effect="plain">待上传</el-tag>
        </div>
        <p class="slot-desc">有姓名、性别、民族、住址、身份证号的一面</p>
        <FileUpload
          v-model="front"
          biz-type="ID_CARD"
          :accept="['jpg', 'jpeg', 'png']"
          :max-size-mb="5"
          button-text="上传人像面"
          tip="确保姓名与号码清晰可见"
        />
      </section>

      <section class="slot">
        <div class="slot-head">
          <b>国徽面</b>
          <el-tag v-if="back" type="success" size="small" effect="plain">已上传</el-tag>
          <el-tag v-else type="warning" size="small" effect="plain">待上传</el-tag>
        </div>
        <p class="slot-desc">有国徽、签发机关、有效期限的一面</p>
        <FileUpload
          v-model="back"
          biz-type="ID_CARD"
          :accept="['jpg', 'jpeg', 'png']"
          :max-size-mb="5"
          button-text="上传国徽面"
          tip="确保国徽与签发机关清晰可见"
        />
      </section>
    </div>

    <template #footer>
      <el-button type="primary" @click="visible = false">完成</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.tip {
  margin-bottom: 16px;
  align-items: flex-start;
}

.idcard-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}

.slot {
  padding: 14px;
  border: 1px solid var(--ap-border);
  border-radius: var(--ap-radius);
  background: #fafbfc;
}

.slot-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.slot-desc {
  margin: 0 0 10px;
  font-size: 12px;
  color: var(--ap-text-secondary);
  line-height: 1.6;
}

@media (max-width: 640px) {
  .idcard-grid {
    grid-template-columns: 1fr;
  }
}
</style>
