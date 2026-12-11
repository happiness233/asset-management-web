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

export const CONTACT_MAILTO = `mailto:${PARTS[0]}${AT}${PARTS[1]}${DOT}${PARTS[2]}`
