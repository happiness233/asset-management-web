/**
 * 与后端约定的通用类型定义
 */

/** 后端统一响应体：{ code, message, data } */
export interface ApiResult<T = unknown> {
  code: number
  message: string
  data: T
}

/** 发布形式 */
export type PublishType = 'SALE' | 'INVEST' | 'FORECLOSURE'

