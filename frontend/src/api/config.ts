import { api } from './client'
import type { ConfigSavePayload, ConfigSaved, ConfigView } from './types'

export function getConfig(): Promise<ConfigView> {
  return api<ConfigView>('/api/config')
}

export function saveConfig(payload: ConfigSavePayload): Promise<ConfigSaved> {
  return api<ConfigSaved>('/api/config', {
    method: 'PUT',
    body: JSON.stringify(payload)
  })
}
