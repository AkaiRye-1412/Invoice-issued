import { spawn, type ChildProcess } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { appendFileSync, mkdirSync } from 'node:fs'
import http from 'node:http'
import { createServer } from 'node:net'
import path from 'node:path'

import { app, BrowserWindow, dialog, ipcMain, Menu } from 'electron'

/**
 * Electron 主进程（M0 骨架）。
 *
 * 职责边界（02 §2.1）：探测空闲端口 → 拉起 java -jar → 轮询健康检查 → 建窗口 → 退出时回收子进程。
 * 不执行业务逻辑；抓取状态只做转发，不维护第二份状态机（04 §2.5）。
 */

const isDev = !app.isPackaged

/**
 * 关闭硬件加速（必须在 app ready 之前）。
 *
 * <p>本机（远程桌面 / 无独立显卡环境）的 GPU 进程会连续崩溃，Electron 直接
 * `FATAL: GPU process isn't usable. Goodbye.` 退出，表现为双击图标闪一下就没。
 * 开发期靠命令行 `--disable-gpu` 规避，打包后没有人替我们传这个参数，
 * 所以在这里写死。界面是纯表单 + 日志列表，软渲染完全够用。
 */
app.disableHardwareAcceleration()
// 部分机器的沙箱初始化失败也会导致启动即退，与开发期启动参数保持一致
app.commandLine.appendSwitch('no-sandbox')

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

/**
 * 主进程启动日志。
 *
 * <p>Windows 的 GUI 进程没有控制台，打包版的 console 输出直接丢失——后端起不来时
 * 只能看到一句「启动失败」，没有路径、没有错误码。这里把 spawn 参数、后端 stdout/stderr
 * 都落到 `%APPDATA%\发票抓取\logs\desktop.log`，出问题让用户把这个文件发过来即可。
 */
function trace(message: string): void {
  try {
    const dir = path.join(app.getPath('userData'), 'logs')
    mkdirSync(dir, { recursive: true })
    appendFileSync(path.join(dir, 'desktop.log'), `${new Date().toISOString()} ${message}\n`)
  } catch {
    // 日志本身失败就算了，不能因为写不了日志把启动搞崩
  }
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

let spawnFailed = false

function startBackend(): void {
  const java = javaBinary()
  const jar = jarPath()
  const args = ['-jar', jar, `--server.port=${backendPort}`]
  trace(`[spawn] ${java} ${args.join(' ')} (cwd=${projectRoot()})`)

  backend = spawn(java, args, {
    cwd: projectRoot(),
    windowsHide: true,
    env: { ...process.env, APP_TOKEN: appToken, APP_BASE_DIR: projectRoot() }
  })
  backend.stdout?.on('data', (data: Buffer) => {
    process.stdout.write(`[backend] ${data}`)
    trace(`[backend] ${String(data).trimEnd()}`)
  })
  backend.stderr?.on('data', (data: Buffer) => {
    process.stderr.write(`[backend:err] ${data}`)
    trace(`[backend:err] ${String(data).trimEnd()}`)
  })
  backend.on('error', (error: Error) => {
    // 找不到 java.exe 时只会触发 error、不触发 exit；不接住的话后端静默不启动，
    // 最终表现为「等了 30 秒说后端启动失败」，看不出真正原因
    spawnFailed = true
    trace(`[spawn-error] ${error.message}`)
    backend = null
    dialog.showErrorBox(
      '无法启动后端进程',
      `${error.message}\n\n安装目录可能不完整：需要 resources\\runtime\\bin\\java.exe ` +
        `与 resources\\backend\\invoice-grabber-0.1.0.jar。`
    )
  })
  backend.on('exit', (code) => {
    backend = null
    if (spawnFailed) return
    trace(`[exit] code=${code}`)
    if (code !== 0 && !quitting) {
      dialog.showErrorBox('后端进程已退出', `退出码 ${code}，请查看日志：\n${path.join(app.getPath('userData'), 'logs')}`)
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
  // 生产环境去掉默认的 File/Edit/View/Window/Help 菜单：这是单窗口工具，
  // 菜单里全是开发者项（Reload、Toggle DevTools），留着只会让人误点
  if (!isDev) Menu.setApplicationMenu(null)

  try {
    backendPort = await findFreePort()
    startBackend()
    await waitForBackend()
    trace(`[ready] port=${backendPort}`)
    console.log(`[main] 后端就绪：http://127.0.0.1:${backendPort}`)
    startStatePolling()
    createWindow()
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error)
    trace(`[fatal] ${message}`)
    dialog.showErrorBox('启动失败', `${message}\n\n日志：${path.join(app.getPath('userData'), 'logs')}`)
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
