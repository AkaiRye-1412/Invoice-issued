import type { AbortedEvent, CountEvent, DoneEvent, StageEvent } from './types'

/** 后端业务错误：携带 04 §2.3 的 code，界面按 code 决定提示方式。 */
export class ApiError extends Error {
  readonly code: number

  constructor(code: number, message: string) {
    super(message)
    this.code = code
  }
}

let appToken = 'dev-token'

/**
 * 后端基址。
 * - Electron（file://）：端口由主进程拼在页面 URL 上（?port=xxxx），不新增桥接 API。
 * - 开发期（http://localhost:5173）：走 Vite 代理的 /api。
 */
export function serverBase(): string {
  if (location.protocol === 'file:') {
    const port = new URLSearchParams(location.search).get('port') ?? '18730'
    return `http://127.0.0.1:${port}`
  }
  return ''
}

/** 启动令牌只在渲染进程内存中持有，刷新后重新获取（04 §2.5）。 */
export async function initToken(): Promise<void> {
  const bridge = window.desktop
  if (bridge?.getAppToken) {
    try {
      appToken = await bridge.getAppToken()
    } catch {
      // 浏览器直开时没有桥接，沿用开发令牌
    }
  }
}

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await fetch(serverBase() + path, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      'X-App-Token': appToken,
      ...(init.headers ?? {})
    }
  })

  const body = (await response.json().catch(() => null)) as
    | { code: number; message: string; data: T }
    | null

  if (!response.ok) {
    // 后端没起来时 Vite 代理连不上目标，会直接回 500/502 且响应体不是 JSON。
    // 这种情况必须说清「后端没启动」，否则界面只会甩一串「请求失败（HTTP 500）」，
    // 用户看不出是自己没开后端（04 §2.3 只登记了业务 code，这属于连不通）。
    const message =
      body === null && response.status >= 500
        ? `后端服务未连接（HTTP ${response.status}），请确认后端已启动`
        : body?.message ?? `请求失败（HTTP ${response.status}）`
    throw new ApiError(body?.code ?? response.status, message)
  }
  if (!body || body.code !== 0) {
    throw new ApiError(body?.code ?? -1, body?.message ?? '后端返回格式异常')
  }
  return body.data
}

export interface StreamHandlers {
  open?: () => void
  error?: () => void
  stage?: (data: StageEvent) => void
  count?: (data: CountEvent) => void
  done?: (data: DoneEvent) => void
  aborted?: (data: AbortedEvent) => void
}

/**
 * 订阅 SSE。
 *
 * 注意：EventSource 无法自定义请求头，令牌走 query（04 §2.2）；
 * done / aborted 后必须由调用方 close()，否则浏览器会自动重连空转（04 §3.7 规则 3）。
 */
export function openEventStream(handlers: StreamHandlers): EventSource {
  const es = new EventSource(`${serverBase()}/api/grab/events?token=${encodeURIComponent(appToken)}`)

  const bind = <T>(name: string, fn?: (data: T) => void) => {
    if (!fn) return
    es.addEventListener(name, (event) => {
      const message = event as MessageEvent<string>
      fn(JSON.parse(message.data) as T)
    })
  }

  es.onopen = () => handlers.open?.()
  es.onerror = () => handlers.error?.()
  bind<StageEvent>('stage', handlers.stage)
  bind<CountEvent>('count', handlers.count)
  bind<DoneEvent>('done', handlers.done)
  bind<AbortedEvent>('aborted', handlers.aborted)
  return es
}
