<script setup lang="ts">
/**
 * 文件上传组件（可复用）
 *
 * 用法：
 *   <FileUpload v-model="form.licenseUrl" biz-type="LICENSE" accept="jpg,png,pdf" />
 *   <FileUpload v-model="form.images" multiple biz-type="ASSET_IMAGE" accept="jpg,png" />
 *
 * 说明：uploadFile() 走 multipart 上传到服务端，返回可访问的文件 URL。
 */
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { uploadFile, type UploadResult } from '@/api'
import { thumbOf } from '@/utils/media'

const props = withDefaults(
  defineProps<{
    /** 单文件时为 string，多文件时为 string[] */
    modelValue: string | string[]
    /** 允许的扩展名 */
    accept?: string[]
    /** 单文件大小上限（MB） */
    maxSizeMb?: number
    /** 是否多文件 */
    multiple?: boolean
    /** 业务用途 */
    bizType?: 'ASSET_IMAGE' | 'LICENSE' | 'ID_CARD' | 'AUTH_LETTER' | 'OTHER'
    /** 按钮文案 */
    buttonText?: string
    /** 提示文案 */
    tip?: string
  }>(),
  {
    accept: () => ['jpg', 'jpeg', 'png', 'webp', 'pdf'],
    maxSizeMb: 10,
    multiple: false,
    bizType: 'OTHER',
    buttonText: '选择文件',
    tip: ''
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: string | string[]): void
}>()

const uploading = ref(false)

/**
 * 刚上传成功的裸 URL → 带签名的预览地址。
 *
 * 开启签名后 `/files/...` 裸链会 403，但业务表必须存裸 URL（签名会过期）。
 * 这里只在本次会话里做一层展示映射；刷新后数据来自详情接口，下发的本来就是签名 URL。
 */
const previewMap = ref<Record<string, string>>({})

/** 统一成数组处理 */
const files = computed<{ url: string; displayUrl: string; name: string }[]>(() => {
  const toRow = (url: string) => ({
    url,
    displayUrl: previewMap.value[url] || url,
    name: fileNameOf(url)
  })
  if (Array.isArray(props.modelValue)) return props.modelValue.map(toRow)
  return props.modelValue ? [toRow(props.modelValue)] : []
})

function fileNameOf(url: string): string {
  // 兼容历史 data URL / blob URL，这类地址无法还原原始文件名
  if (url.startsWith('data:')) return '已上传图片'
  if (url.startsWith('blob:')) return '已上传文件'
  const last = url.split('/').pop() || ''
  return last.length > 24 ? `${last.slice(0, 24)}…` : last || '文件'
}

/**
 * 是否是图片
 * 注意：data URL 没有文件名后缀，
 * 必须靠 `data:image/` 前缀判断，否则会被当成普通文件渲染成文档图标。
 */
function isImage(url?: string): boolean {
  if (!url) return false
  if (url.startsWith('data:image/')) return true
  if (url.startsWith('blob:')) return true
  return /\.(jpg|jpeg|png|webp|gif)(\?|$)/i.test(url)
}

/** 追加/替换值 */
function applyResult(result: UploadResult) {
  if (props.multiple) {
    const list = Array.isArray(props.modelValue) ? [...props.modelValue] : []
    list.push(result.url)
    emit('update:modelValue', list)
  } else {
    emit('update:modelValue', result.url)
  }
}

/** el-upload 自定义上传：统一走 uploadFile */
async function onUpload(options: { file: File }) {
  uploading.value = true
  try {
    const res = await uploadFile(options.file, {
      accept: props.accept,
      maxSizeMb: props.maxSizeMb,
      bizType: props.bizType
    })
    // 有缩略图就先用缩略图（签名只覆盖 path，追加 thumb=1 仍有效）；
    // 没有（PDF / 生成失败）就用原图预览地址
    if (res.previewUrl) {
      previewMap.value[res.url] = res.thumbUrl ? (thumbOf(res.previewUrl) as string) : res.previewUrl
    }
    applyResult(res)
    ElMessage.success(`已上传：${res.name}`)
  } catch (e) {
    ElMessage.error((e as Error).message || '上传失败')
  } finally {
    uploading.value = false
  }
}

/** 移除 */
function removeAt(index: number) {
  if (props.multiple) {
    const list = Array.isArray(props.modelValue) ? [...props.modelValue] : []
    list.splice(index, 1)
    emit('update:modelValue', list)
  } else {
    emit('update:modelValue', '')
  }
}

/** 校验前拦截（大小/格式在 uploadFile 内也已校验，这里提前给提示） */
function beforeUpload(file: File): boolean {
  const ext = (file.name.split('.').pop() || '').toLowerCase()
  if (!props.accept.includes(ext)) {
    ElMessage.error(`仅支持 ${props.accept.join(' / ')} 格式`)
    return false
  }
  if (file.size > props.maxSizeMb * 1024 * 1024) {
    ElMessage.error(`文件不能超过 ${props.maxSizeMb}MB`)
    return false
  }
  return true
}
</script>

<template>
  <div class="file-upload">
    <div v-if="files.length" class="file-list">
      <div v-for="(f, i) in files" :key="f.url + i" class="file-item">
        <img v-if="isImage(f.url)" :src="f.displayUrl" class="thumb" :alt="f.name" />
        <el-icon v-else class="doc-icon"><Document /></el-icon>
        <span class="file-name" :title="f.name">{{ f.name }}</span>
        <el-button text type="danger" size="small" @click="removeAt(i)">移除</el-button>
      </div>
    </div>

    <el-upload
      :show-file-list="false"
      :multiple="multiple"
      :before-upload="beforeUpload"
      :http-request="onUpload"
      :accept="accept.map((e) => '.' + e).join(',')"
      class="uploader"
    >
      <el-button :loading="uploading" :icon="'Plus'">{{ buttonText }}</el-button>
    </el-upload>

    <p v-if="tip" class="tip">{{ tip }}</p>
    <p v-else class="tip">
      支持 {{ accept.join(' / ') }}，单个文件不超过 {{ maxSizeMb }}MB
    </p>
  </div>
</template>

<style scoped>
.file-upload {
  width: 100%;
}

.file-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 10px;
}

.file-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border: 1px solid var(--ap-border);
  border-radius: var(--ap-radius);
  background: var(--ap-bg);
}

.thumb {
  width: 48px;
  height: 36px;
  object-fit: cover;
  border-radius: 4px;
  flex-shrink: 0;
  background: #eef2f7;
}

.doc-icon {
  font-size: 22px;
  color: var(--ap-primary);
  flex-shrink: 0;
}

.file-name {
  flex: 1;
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.uploader {
  display: inline-block;
}

.tip {
  margin: 6px 0 0;
  font-size: 12px;
  color: #9ca3af;
  line-height: 1.6;
}
</style>
