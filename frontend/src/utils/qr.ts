import qrcode from '@/vendor/qrcode-generator'

/**
 * 生成二维码（SVG data URL）。
 *
 * 用 SVG 而不是 canvas：<img> 直接显示、缩放不糊、深色背景下也能正常反色，
 * 也不需要等 canvas 绘制完成（弹窗刚打开就能看到图）。
 *
 * 纠错级别 M（约 15% 冗余）：绑定二维码通常在桌面上扫，屏幕反光/缩放都有，
 * M 在"码不臃肿"和"扫得出"之间比较平衡；纯数字密钥那种极小数据量下
 * M 级别也是 version 2~3，尺寸很小。
 */
export function qrDataUrl(text: string, cellSize = 4, margin = 2): string {
  const qr = qrcode(0, 'M') // 0 = 自动选择版本
  qr.addData(text)
  qr.make()
  const svg = qr.createSvgTag({ cellSize, margin })
  return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`
}

/** 二维码模块数（用于自检/日志，不参与渲染） */
export function qrModuleCount(text: string): number {
  const qr = qrcode(0, 'M')
  qr.addData(text)
  qr.make()
  return qr.getModuleCount()
}
