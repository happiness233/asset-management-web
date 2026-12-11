/**
 * 客服工单 SSE 提醒（v5.83）。
 *
 * 为什么不用原生 EventSource：它只能把 token 塞在 URL 上（会落进访问日志），
 * 也带不上管理模式的 X-Admin-Mode 头。这里用 fetch + ReadableStream，
 * 复用 request.ts 同一套 header 约定，且能在断线后自动重连。
 *
 * 服务端事件只带 metadata（type / ticketId / at），正文一律回 REST 详情读取——
 * 前端不要在这里解析或渲染消息内容。
 */
import { getToken, clearAuth } from '@/utils/auth-storage'
import { API_BASE_URL } from '@/utils/api-mode'
import { getAdminViewMode } from '@/utils/admin-mode'

export interface CsSseEvent {
  /** NEW_TICKET / MESSAGE / STATUS */
  type: 'NEW_TICKET' | 'MESSAGE' | 'STATUS' | string
  ticketId: number
  at: string
}

export interface CsSseOptions {
  /** user = /api/cs/events；admin = /api/admin/cs/events */
  scope: 'user' | 'admin'
  onEvent: (event: CsSseEvent) => void
  /** 是否连接由调用方控制（例如面板打开 / 有对应权限） */
  enabled?: () => boolean
}

/** 返回 detach 函数；断线会退避重连，直到 detach 被调用 */
export function connectCsSse(options: CsSseOptions): () => void {
  let stopped = false
  let controller: AbortController | null = null
  let reconnectTimer: number | undefined
  let refreshTimer: number | undefined
  let attempt = 0

  const enabled = () => (options.enabled ? options.enabled() : true) && !!getToken()

  async function connect() {
    if (stopped || !enabled()) return
    controller = new AbortController()
    try {
      const headers: Record<string, string> = { Accept: 'text/event-stream' }
      const token = getToken()
      if (token) headers.Authorization = `Bearer ${token}`
      if (options.scope === 'admin' && getAdminViewMode() === 'MANAGEMENT') {
        headers['X-Admin-Mode'] = 'MANAGEMENT'
      }
      const path = options.scope === 'admin' ? '/admin/cs/events' : '/cs/events'
      const response = await fetch(`${API_BASE_URL}${path}`, {
        headers,
        signal: controller.signal,
        cache: 'no-store',
        credentials: 'same-origin'
      })
      if (response.status === 401) {
        clearAuth()
        return
      }
      if (!response.ok || !response.body) throw new Error(`SSE ${response.status}`)
      attempt = 0
      // 主动重连，避开代理的 idle 超时（服务端 emitter 5 分钟过期）
      refreshTimer = window.setTimeout(() => {
        controller?.abort()
      }, 55000)
      await readStream(response.body)
    } catch {
      // 断线重连由下面的 finally 统一安排
    } finally {
      if (refreshTimer) window.clearTimeout(refreshTimer)
      refreshTimer = undefined
      controller = null
      if (!stopped && enabled()) {
        const delay = Math.min(30000, 1000 * Math.pow(2, attempt++))
        reconnectTimer = window.setTimeout(() => void connect(), delay)
      }
    }
  }

  async function readStream(body: ReadableStream<Uint8Array>) {
    const reader = body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    try {
      while (true) {
        const { done, value } = await reader.read()
        if (done || stopped) break
        buffer += decoder.decode(value, { stream: true })
        // SSE 以空行分帧；逐行取 data: 字段，兼容一个 chunk 多帧 / 半帧
        let idx: number
        while ((idx = buffer.indexOf('\n\n')) >= 0) {
          const frame = buffer.slice(0, idx)
          buffer = buffer.slice(idx + 2)
          const line = frame.split('\n').find((l) => l.startsWith('data:'))
          if (!line) continue
          try {
            const payload = JSON.parse(line.slice(5).trim()) as CsSseEvent
            if (payload && payload.ticketId) options.onEvent(payload)
          } catch {
            // hello 帧是字符串，忽略即可
          }
        }
      }
    } finally {
      reader.releaseLock()
    }
  }

  void connect()

  // 页面被卸载/进后台缓存时要主动断开：浏览器单域名只有 6 个并发连接，
  // SSE 不关会把连接池占满，后续所有接口都排不上队（表现为整页一直转圈）。
  const onPageHide = () => {
    stopped = true
    controller?.abort()
    controller = null
  }
  window.addEventListener('pagehide', onPageHide)

  return () => {
    stopped = true
    window.removeEventListener('pagehide', onPageHide)
    if (reconnectTimer) window.clearTimeout(reconnectTimer)
    if (refreshTimer) window.clearTimeout(refreshTimer)
    controller?.abort()
    controller = null
  }
}
