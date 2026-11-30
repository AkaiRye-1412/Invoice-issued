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
