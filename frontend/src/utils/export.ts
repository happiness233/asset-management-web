/**
 * 前端导出工具
 *
 * 说明：前端用 CSV（UTF-8 BOM）导出，Excel 可直接双击打开不乱码。
 * 大数据量场景后续可改为请求服务端导出接口返回 .xlsx。
 */

export interface ExportColumn<T> {
  /** 表头文字 */
  label: string
  /** 取值函数 */
  value: (row: T) => string | number | undefined | null
}

/** 简单 CSV 字段转义：包含逗号/引号/换行时用双引号包裹 */
function escapeCell(v: string | number | undefined | null): string {
  const s = v === null || v === undefined ? '' : String(v)
  if (/[",\n\r]/.test(s)) return `"${s.replace(/"/g, '""')}"`
  return s
}

/**
 * 导出 CSV（Excel 友好）
 * @param filename 不带扩展名
 */
export function exportToCsv<T>(filename: string, columns: ExportColumn<T>[], rows: T[]): void {
  const header = columns.map((c) => escapeCell(c.label)).join(',')
  const body = rows
    .map((row) => columns.map((c) => escapeCell(c.value(row))).join(','))
    .join('\r\n')

  // \uFEFF = BOM，Excel 识别为 UTF-8，中文不乱码
  const content = `\uFEFF${header}\r\n${body}`
  const blob = new Blob([content], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${filename}.csv`
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  // 释放内存
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

/** 生成带时间戳的文件名，避免覆盖 */
export function stampedName(prefix: string): string {
  const d = new Date()
  const p = (n: number) => String(n).padStart(2, '0')
  return `${prefix}_${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}_${p(d.getHours())}${p(d.getMinutes())}`
}
