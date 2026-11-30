import { spawn, type ChildProcess } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import http from 'node:http'
import { createServer } from 'node:net'
import path from 'node:path'

import { app, BrowserWindow, dialog, ipcMain } from 'electron'

/**
 * Electron 主进程（M0 骨架）。
 *
 * 职责边界（02 §2.1）：探测空闲端口 → 拉起 java -jar → 轮询健康检查 → 建窗口 → 退出时回收子进程。
 * 不执行业务逻辑；抓取状态只做转发，不维护第二份状态机（04 §2.5）。
 */

const isDev = !app.isPackaged
// 开发期用固定令牌，便于 Postman / 浏览器直连调试（02 §5.2 Q2）；打包后每次启动随机生成
const appToken = isDev ? 'dev-token' : randomBytes(24).toString('hex')

let backendPort = 0
let backend: ChildProcess | null = null
let mainWindow: BrowserWindow | null = null
let lastState = 'IDLE'
let stateTimer: NodeJS.Timeout | null = null
let quitting = false

function projectRoot(): string {
  return isDev ? path.resolve(__dirname, '..', '..') : path.dirname(app.getPath('exe'))
}

function jarPath(): string {
  return isDev
    ? path.join(projectRoot(), 'backend', 'target', 'invoice-grabber-0.1.0.jar')
    : path.join(process.resourcesPath, 'backend', 'invoice-grabber-0.1.0.jar')
}

function javaBinary(): string {
  return isDev ? 'java' : path.join(process.resourcesPath, 'runtime', 'bin', 'java.exe')
}

/** 探测一个空闲端口（Q3）：不写死端口，避免与其他程序冲突。 */
function findFreePort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const server = createServer()
    server.unref()
    server.once('error', reject)
    server.listen(0, '127.0.0.1', () => {
      const address = server.address()
      const port = typeof address === 'object' && address ? address.port : 0
      server.close(() => resolve(port))
    })
  })
}

function request(pathname: string, method = 'GET'): Promise<{ status: number; body: string }> {
  return new Promise((resolve, reject) => {
    const req = http.request(
      {
        host: '127.0.0.1',
        port: backendPort,
        path: pathname,
        method,
        timeout: 1500,
        headers: { 'X-App-Token': appToken }
      },
      (res) => {
        let body = ''
        res.setEncoding('utf8')
        res.on('data', (chunk) => (body += chunk))
        res.on('end', () => resolve({ status: res.statusCode ?? 0, body }))
      }
    )
    req.on('error', reject)
    req.on('timeout', () => req.destroy(new Error('timeout')))
    req.end()
  })
}

async function waitForBackend(): Promise<void> {
  const deadline = Date.now() + 30_000
  while (Date.now() < deadline) {
    try {
      const { status } = await request('/api/system/health')
      if (status === 200) return
    } catch {
      // 后端还没起来，继续等
    }
    await new Promise((resolve) => setTimeout(resolve, 300))
  }
  throw new Error('后端启动失败（30 秒内未就绪）')
}

function startBackend(): void {
  const args = ['-jar', jarPath(), `--server.port=${backendPort}`]
  backend = spawn(javaBinary(), args, {
    cwd: projectRoot(),
    windowsHide: true,
    env: { ...process.env, APP_TOKEN: appToken, APP_BASE_DIR: projectRoot() }
  })
  backend.stdout?.on('data', (data: Buffer) => process.stdout.write(`[backend] ${data}`))
  backend.stderr?.on('data', (data: Buffer) => process.stderr.write(`[backend:err] ${data}`))
  backend.on('exit', (code) => {
    backend = null
    if (code !== 0 && !quitting) {
      dialog.showErrorBox('后端进程已退出', `退出码 ${code}，请查看 logs/ 下的日志。`)
    }
  })
}

/** 抓取状态轮询：仅用于窗口关闭确认与桥接推送，数据源仍是后端。 */
function startStatePolling(): void {
  stateTimer = setInterval(async () => {
    try {
      const { status, body } = await request('/api/grab/status')
      if (status !== 200) return
      const state = (JSON.parse(body) as { data?: { state?: string } }).data?.state
      if (state && state !== lastState) {
        lastState = state
        mainWindow?.webContents.send('grab-state', state)
      }
    } catch {
      // 后端已退出或端口未就绪，忽略
    }
  }, 1500)
}

function createWindow(): void {
  mainWindow = new BrowserWindow({
    width: 620,
    height: 640,
    minWidth: 520,
    minHeight: 520,
    title: '发票抓取',
    backgroundColor: '#f5f6f8',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false
    }
  })

  const devUrl = process.env.VITE_DEV_SERVER_URL
  if (isDev && devUrl) {
    void mainWindow.loadURL(devUrl)
  } else if (isDev) {
    void mainWindow.loadFile(path.join(projectRoot(), 'frontend', 'dist', 'index.html'), {
      query: { port: String(backendPort) }
    })
  } else {
    void mainWindow.loadFile(path.join(process.resourcesPath, 'frontend', 'index.html'), {
      query: { port: String(backendPort) }
    })
  }

  // 抓取中关窗：先确认，再中止并收尾（D5）
  mainWindow.on('close', (event) => {
    if (lastState === 'IDLE' || !mainWindow) return
    event.preventDefault()
    const choice = dialog.showMessageBoxSync(mainWindow, {
      type: 'warning',
      buttons: ['停止并退出', '继续抓取'],
      defaultId: 0,
      cancelId: 1,
      title: '正在抓取',
      message: '当前还在抓取中，退出会先停止本轮。',
      detail: '已完成的文件会保留，未处理的附件下次运行自动补上。'
    })
    if (choice === 0) {
      void request('/api/grab/stop', 'POST').finally(() => {
        mainWindow?.destroy()
      })
    }
  })

  mainWindow.on('closed', () => {
    mainWindow = null
  })
}

ipcMain.handle('pick-folder', async () => {
  if (!mainWindow) return null
  const result = await dialog.showOpenDialog(mainWindow, {
    title: '选择保存目录',
    properties: ['openDirectory', 'createDirectory']
  })
  return result.canceled || result.filePaths.length === 0 ? null : result.filePaths[0]
})

ipcMain.handle('get-app-token', () => appToken)

app.whenReady().then(async () => {
  try {
    backendPort = await findFreePort()
    startBackend()
    await waitForBackend()
    console.log(`[main] 后端就绪：http://127.0.0.1:${backendPort}`)
    startStatePolling()
    createWindow()
  } catch (error) {
    dialog.showErrorBox('启动失败', error instanceof Error ? error.message : String(error))
    app.quit()
  }

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow()
  })
})

app.on('window-all-closed', () => {
  app.quit()
})

app.on('before-quit', () => {
  quitting = true
  if (stateTimer) clearInterval(stateTimer)
  backend?.kill()
})
