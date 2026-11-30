/**
 * 开发期用 Electron 窗口打开 Vite 开发服务器（http://localhost:5173）。
 *
 * 为什么要这个脚本，而不是直接 `electron .`：
 * 1. 需要把 VITE_DEV_SERVER_URL 传给主进程，否则 main.ts 会去 loadFile(frontend/dist)，
 *    改了代码不会热更新；
 * 2. 终端里可能残留 ELECTRON_RUN_AS_NODE=1，那样 electron 会退化成 Node 直接跑，
 *    窗口根本不出来（02 §5.9 D-3），必须显式删掉；
 * 3. Windows 下没有 cross-env，用 spawn 传 env 最省事。
 */
const { spawn } = require('node:child_process')
const path = require('node:path')

const electronBinary = require('electron')
const devUrl = process.env.VITE_DEV_SERVER_URL || 'http://localhost:5173'

const env = { ...process.env, VITE_DEV_SERVER_URL: devUrl }
delete env.ELECTRON_RUN_AS_NODE

console.log(`[desktop] 打开 ${devUrl}`)
const child = spawn(electronBinary, ['.'], {
  cwd: path.resolve(__dirname, '..'),
  stdio: 'inherit',
  env
})

child.on('exit', (code, signal) => {
  if (signal) {
    process.kill(process.pid, signal)
    return
  }
  process.exit(code ?? 0)
})
