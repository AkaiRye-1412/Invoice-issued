import { contextBridge, ipcRenderer } from 'electron'

/**
 * 安全桥：只暴露 04 §2.5 约定的三个 API，不给页面任何 Node 能力。
 */
contextBridge.exposeInMainWorld('desktop', {
  pickFolder: (): Promise<string | null> => ipcRenderer.invoke('pick-folder'),
  getAppToken: (): Promise<string> => ipcRenderer.invoke('get-app-token'),
  onGrabState: (callback: (state: string) => void): (() => void) => {
    const listener = (_event: Electron.IpcRendererEvent, state: string) => callback(state)
    ipcRenderer.on('grab-state', listener)
    return () => ipcRenderer.removeListener('grab-state', listener)
  }
})
