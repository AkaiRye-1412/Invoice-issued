/** 与 04 §3 对应的前端数据类型。 */
export interface Progress {
  stage: string
  stageText: string
  current: number
  total: number
  ok: number
  fail: number
  skip: number
}

export interface LastResult {
  ok: number
  fail: number
  skip: number
  finishedAt: number
  outcome: string
}

export interface Status {
  state: string
  canStart: boolean
  canStop: boolean
  progress: Progress | null
  lastResult: LastResult | null
}

export interface LogEntry {
  level: 'ok' | 'fail' | 'skip' | 'info'
  text: string
}

export interface GrabLog {
  taskId: string
  finishedAt: number | null
  outcome: string | null
  entries: LogEntry[]
}

export interface CountEvent {
  current: number
  total: number
  ok: number
  fail: number
  skip: number
}

export interface StageEvent {
  stage: string
  stageText: string
}

export interface DoneEvent {
  ok: number
  fail: number
  skip: number
  finishedAt: number
}

export interface AbortedEvent {
  reason: 'USER_STOPPED' | 'DISCONNECTED' | 'PRECHECK_FAIL'
  ok: number
  fail: number
  skip: number
}

/** GET /api/config：授权码只给布尔值，永不回显明文（04 §3.2）。 */
export interface ConfigView {
  mailAccount: string
  hasAuthCode: boolean
  senders: string[]
  keywords: string[]
  dateFrom: number | null
  dateTo: number | null
  saveDir: string
}

/** PUT /api/config 请求体；authCode 为空串 = 保持库中原密文（评审 D4 例外由后端判定）。 */
export interface ConfigSavePayload {
  mailAccount: string
  authCode: string
  senders: string[]
  keywords: string[]
  dateFrom: number | null
  dateTo: number | null
  saveDir: string
}

export interface ConfigSaved {
  updatedAt: number
}
