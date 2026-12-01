import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { ApiError, api, initToken, openEventStream } from '../api/client'
import type { GrabLog, LogEntry, Progress, Status } from '../api/types'

const IDLE_STATUS: Status = { state: 'IDLE', canStart: true, canStop: false, progress: null, lastResult: null }

/** 抓取状态与进度（M6 的界面投影，见 06 §四）。 */
export const useGrabStore = defineStore('grab', () => {
  const status = ref<Status>({ ...IDLE_STATUS })
  const stageText = ref('就绪')
  const errorText = ref('')
  const connected = ref(false)
  const stopping = ref(false)
  const entries = ref<LogEntry[]>([])
  let stream: EventSource | null = null

  const progress = computed<Progress | null>(() => status.value.progress)
  const canStart = computed(() => status.value.canStart)
  const percent = computed(() => {
    const p = status.value.progress
    if (p && p.total > 0) {
      return Math.min(100, Math.round((p.current / p.total) * 100))
    }
    return status.value.state === 'IDLE' ? (status.value.lastResult ? 100 : 0) : 5
  })
  const indeterminate = computed(() =>
    ['PRECHECK', 'CONNECTING', 'SCANNING'].includes(status.value.state)
  )

  function describe(outcome: string, ok: number, fail: number, skip: number): string {
    switch (outcome) {
      case 'COMPLETED':
        return `抓取完成：成功 ${ok}，失败 ${fail}，跳过 ${skip}`
      case 'USER_STOPPED':
        return '已手动停止；已完成的保留，未处理的下次自动补上'
      case 'DISCONNECTED':
        return '连接中断，已完成部分已保留'
      case 'PRECHECK_FAIL':
        return '保存目录不可用，未开始下载'
      default:
        return '就绪'
    }
  }

  async function refresh(): Promise<void> {
    // connected 表示"后端可达"，不是"SSE 还开着"：
    // 抓取结束会主动 closeStream()，若把 connected 挂在 SSE 上，
    // 界面就会出现「抓取完成：成功 3」和「未连接」同时显示的怪状态。
    try {
      status.value = await api<Status>('/api/grab/status')
      connected.value = true
    } catch (error) {
      connected.value = false
      throw error
    }
    if (status.value.progress) {
      stageText.value = status.value.progress.stageText
    } else if (status.value.lastResult) {
      const r = status.value.lastResult
      stageText.value = describe(r.outcome, r.ok, r.fail, r.skip)
    } else {
      stageText.value = '就绪'
    }
  }

  function closeStream(): void {
    if (stream) {
      stream.close()
      stream = null
    }
  }

  /** 先订阅再 start，避免漏掉后端并发推送的第一个 stage（02 §2.2 关键点）。 */
  function connect(): void {
    closeStream()
    stream = openEventStream({
      open: () => {
        connected.value = true
      },
      error: () => {
        connected.value = false
      },
      stage: (data) => {
        stageText.value = data.stageText
        status.value = {
          ...status.value,
          state: data.stage,
          canStart: false,
          canStop: data.stage !== 'FINISHING'
        }
      },
      count: (data) => {
        status.value = {
          ...status.value,
          progress: { stage: 'DOWNLOADING', stageText: '下载附件…', ...data }
        }
      },
      done: () => void settle(),
      aborted: () => void settle()
    })
  }

  async function settle(): Promise<void> {
    closeStream()
    stopping.value = false
    errorText.value = ''
    await refresh()
    await loadLog()
  }

  /**
   * 停止后的兜底：SSE 的 aborted 事件可能因连接被顶掉/断开而送不到，
   * 只靠事件收口会让「正在停止…」永久卡住。这里主动轮询直到后端回到 IDLE，
   * 再走同一套 settle() 收口。正常 SSE 到达时会 settle 两次，settle 幂等无妨。
   */
  async function waitIdleThenSettle(): Promise<void> {
    const deadline = Date.now() + 30_000
    while (Date.now() < deadline) {
      await new Promise((resolve) => setTimeout(resolve, 400))
      try {
        const latest = await api<Status>('/api/grab/status')
        if (latest.state === 'IDLE') {
          await settle()
          return
        }
      } catch {
        // 轮询期间的连接抖动就重试，下一轮再判断
      }
    }
    await settle() // 超时也强制收口，至少把按钮恢复，不让界面卡死
  }

  function handle(error: unknown): void {
    if (error instanceof ApiError) {
      // 6002 / 6003 属"静默"错误：只纠正界面状态，不弹提示（06 §五）
      if (error.code === 6002 || error.code === 6003) return
      errorText.value = error.message
      return
    }
    errorText.value = '操作失败，请稍后重试'
  }

  async function loadLog(): Promise<void> {
    try {
      const data = await api<GrabLog>('/api/grab/log')
      entries.value = data.entries
    } catch (error) {
      if (error instanceof ApiError && error.code === 6003) {
        entries.value = []
        return
      }
      handle(error)
    }
  }

  async function init(): Promise<void> {
    await initToken()
    try {
      await refresh()
      if (status.value.state !== 'IDLE') {
        connect()
      }
    } catch (error) {
      handle(error)
    }
  }

  async function start(): Promise<void> {
    errorText.value = ''
    stopping.value = false
    entries.value = []
    connect()
    try {
      await api('/api/grab/start', { method: 'POST' })
      await refresh()
    } catch (error) {
      handle(error)
      closeStream()
      await refresh()
    }
  }

  async function stop(): Promise<void> {
    stopping.value = true
    try {
      await api('/api/grab/stop', { method: 'POST' })
      // 不干等 SSE：主动轮询到后端 IDLE 再收口，避免事件丢失时按钮卡死
      await waitIdleThenSettle()
    } catch (error) {
      // 6002/6003（无任务可停 / 无日志）说明任务其实已结束，按正常收口处理
      if (error instanceof ApiError && (error.code === 6002 || error.code === 6003)) {
        await settle()
        return
      }
      stopping.value = false
      handle(error)
      await refresh()
    }
  }

  return {
    status,
    stageText,
    errorText,
    connected,
    stopping,
    entries,
    progress,
    canStart,
    percent,
    indeterminate,
    init,
    start,
    stop,
    loadLog
  }
})
