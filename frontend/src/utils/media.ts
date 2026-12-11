/**
 * 图片地址工具：把原图地址换成服务端缩略图地址。
 *
 * 约定（与后端 `ThumbnailFilter` 配套）：
 *   · 缩略图 = 原地址 + `thumb=1`，服务端按 path 找 `upload/thumb/` 下的 JPEG；
 *   · **签名只覆盖 path**，所以带 `?exp=&sig=` 的地址直接追加 `&thumb=1` 仍然验签通过，
 *     不需要为新字段重新签发；
 *   · 没有缩略图（PDF / WebP / 历史文件 / 生成失败）时服务端放行原图，前端不用判断存在性。
 *
 * 只处理 `/files/` 开头的图片地址：`data:` / `blob:` / 静态占位图原样返回。
 */
const IMAGE_EXT = /\.(jpe?g|png|bmp|gif)(\?|$)/i

export function thumbOf(url?: string | null): string | undefined {
  if (!url) return undefined
  if (!url.startsWith('/files/')) return url
  // PDF 等非图片没有缩略图，加了参数也只是多一次无效查询
  if (!IMAGE_EXT.test(url)) return url
  return url.includes('?') ? `${url}&thumb=1` : `${url}?thumb=1`
}

/**
 * 能否在浏览器里直接预览（决定渲染 `<el-image>` 还是"仅可下载"提示）。
 *
 * 之前四处抽屉都写成 `url.startsWith('data:')` —— 那是材料还以 base64 存业务表的年代。
 * v5.55 起材料是 `/files/...`，这个判定把所有证件照都归到"不可预览"，
 * 审核员只能看到一句提示，等于材料白传。这里统一按"是不是图片"判断。
 */
export function canPreviewImage(url?: string | null): boolean {
  if (!url) return false
  if (url.startsWith('data:image/')) return true
  if (url.startsWith('blob:')) return true
  return /^\/files\//.test(url) && IMAGE_EXT.test(url)
}
