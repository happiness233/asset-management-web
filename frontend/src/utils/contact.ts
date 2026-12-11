/**
 * 联系方式。
 *
 * 邮箱在页面上以**图片**呈现（`/img/mail-on-*.png`），这里再用分段拼接生成 `mailto:`，
 * 目的是让完整地址不出现在 HTML 属性或 JS 字面量里 —— 静态爬虫按正则扫页面/源码抓不到，
 * 只能靠 OCR 识别图片，成本高得多。修改邮箱时记得同时重生成两张图。
 */
const PARTS = ['s19902770343', 'gmail', 'com']
const AT = String.fromCharCode(64)
const DOT = String.fromCharCode(46)

export const CONTACT_EMAIL = `${PARTS[0]}${AT}${PARTS[1]}${DOT}${PARTS[2]}`
export const CONTACT_MAILTO = `mailto:${CONTACT_EMAIL}`

/**
 * 复制邮箱到剪贴板。
 *
 * 优先用异步 Clipboard API（需要安全上下文 + 用户手势）；失败时退回
 * `document.execCommand('copy')` 的 textarea 方案，兼容旧浏览器 / 权限被限的嵌入式浏览器。
 * 不用 `mailto:` 跳转：没装邮件客户端的机器会打开空白页。
 */
export async function copyContactEmail(): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(CONTACT_EMAIL)
    return true
  } catch {
    // 继续用兜底方案
  }
  try {
    const ta = document.createElement('textarea')
    ta.value = CONTACT_EMAIL
    ta.setAttribute('readonly', '')
    ta.style.position = 'fixed'
    ta.style.top = '-1000px'
    ta.style.opacity = '0'
    document.body.appendChild(ta)
    ta.select()
    ta.setSelectionRange(0, ta.value.length)
    const ok = document.execCommand('copy')
    document.body.removeChild(ta)
    return ok
  } catch {
    return false
  }
}
