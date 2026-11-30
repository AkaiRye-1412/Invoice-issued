import { api } from './client'

export interface HealthView {
  version: string
  status: string
}

/**
 * 后端存活探针（04 §3.1 API-32，免令牌校验）。
 *
 * 首屏先探一次：后端没起来时只提示一句"未连接"，不要再去打配置/状态/SSE，
 * 否则一个接口弹一个「请求失败（HTTP 500）」，用户根本看不出是后端没开。
 */
export function health(): Promise<HealthView> {
  return api<HealthView>('/api/system/health')
}
