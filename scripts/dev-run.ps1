# 开发期联调：后端（固定端口 18730）+ Vite 开发服务器（5173）
#
# 用法：在项目根执行  powershell -ExecutionPolicy Bypass -File scripts/dev-run.ps1
# 说明：开发期令牌固定为 dev-token（与 application.yml 默认值一致），便于浏览器直连调试；
#       打包后由 Electron 每次启动随机生成（02 §5.2 Q2 / Q3）。
#
# 脚本会等后端真的能响应 /api/system/health 才开前端：
# 若先起前端、后端没起来，每个 /api 都会被 Vite 代理转成 HTTP 500，
# 界面上全屏「请求失败（HTTP 500）」，反而看不出真正原因是后端没启动。
#
# 加 -Desktop 则改用 Electron 窗口打开（后端由 Electron 自拉起）：
#   powershell -ExecutionPolicy Bypass -File scripts/dev-run.ps1 -Desktop
# 浏览器预览拿不到系统目录选择框，「保存目录 → 选择…」在 Electron 下才真正可用。

param([switch]$Desktop)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $root 'backend\target\invoice-grabber-0.1.0.jar'
$port = 18730

if (-not (Test-Path $jar)) {
    Write-Host '未找到后端 jar，先构建：mvn -f backend/pom.xml -DskipTests package' -ForegroundColor Yellow
    exit 1
}

$env:APP_TOKEN = 'dev-token'
$env:APP_BASE_DIR = $root

$logDir = Join-Path $root 'logs'
New-Item -ItemType Directory -Path $logDir -Force | Out-Null
$outLog = Join-Path $logDir 'dev-backend.out.log'
$errLog = Join-Path $logDir 'dev-backend.err.log'

$backend = $null
$vite = $null
$alreadyListening = $false

$socket = New-Object Net.Sockets.TcpClient
try {
    $socket.Connect('127.0.0.1', $port)
    $alreadyListening = $true
} catch {
    $alreadyListening = $false
} finally {
    $socket.Close()
}

if ($Desktop) {
    Write-Host '桌面模式：后端由 Electron 按空闲端口拉起，本脚本只起前端与窗口' -ForegroundColor DarkGray
} elseif ($alreadyListening) {
    Write-Host "端口 $port 已有后端在监听，直接复用" -ForegroundColor DarkGray
} else {
    $backend = Start-Process -FilePath 'java' `
        -ArgumentList @('-jar', $jar, "--server.port=$port") `
        -WorkingDirectory $root -PassThru -WindowStyle Hidden `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog

    Write-Host "后端启动中 PID=$($backend.Id)，最多等 30 秒 ..." -ForegroundColor DarkGray

    $ready = $false
    for ($i = 0; $i -lt 60; $i++) {
        if ($backend.HasExited) { break }
        try {
            $resp = Invoke-WebRequest -Uri "http://127.0.0.1:$port/api/system/health" -UseBasicParsing -TimeoutSec 2
            if ($resp.StatusCode -eq 200) { $ready = $true; break }
        } catch {
            # 端口还没起来，继续等
        }
        Start-Sleep -Milliseconds 500
    }

    if (-not $ready) {
        Write-Host '后端没能启动，前端就不开了（否则只会看到一屏 HTTP 500）。' -ForegroundColor Red
        if (Test-Path $outLog) {
            Write-Host '--- 后端输出（末尾 40 行）---' -ForegroundColor DarkGray
            Get-Content $outLog -Tail 40
        }
        if (Test-Path $errLog) {
            $lines = Get-Content $errLog -Tail 20
            if ($lines) {
                Write-Host '--- 后端错误输出 ---' -ForegroundColor DarkGray
                $lines
            }
        }
        if (-not $backend.HasExited) { Stop-Process -Id $backend.Id -Force }
        exit 1
    }

    Write-Host "后端已就绪：http://127.0.0.1:$port/api/system/health" -ForegroundColor Green
}

try {
    if ($Desktop) {
        # Vite 只监听 ::1（IPv6 localhost），所以用 HTTP 探活而不是 TcpClient 连 127.0.0.1
        $viteAlive = $false
        try {
            $probe = Invoke-WebRequest -Uri 'http://localhost:5173' -UseBasicParsing -TimeoutSec 2
            $viteAlive = $probe.StatusCode -eq 200
        } catch {
            $viteAlive = $false
        }

        if ($viteAlive) {
            Write-Host '前端已在 5173 运行，直接复用（不重复起 Vite）' -ForegroundColor DarkGray
        } else {
            $vite = Start-Process -FilePath 'npm.cmd' -ArgumentList @('run', 'dev') `
                -WorkingDirectory (Join-Path $root 'frontend') -PassThru -WindowStyle Hidden

            $viteReady = $false
            for ($i = 0; $i -lt 120; $i++) {
                try {
                    $probe = Invoke-WebRequest -Uri 'http://localhost:5173' -UseBasicParsing -TimeoutSec 2
                    if ($probe.StatusCode -eq 200) { $viteReady = $true; break }
                } catch {
                    # 5173 还没起来，继续等
                }
                Start-Sleep -Milliseconds 500
            }
            if (-not $viteReady) {
                throw 'Vite 未能启动（http://localhost:5173 无响应）'
            }
            Write-Host '前端已就绪：http://localhost:5173' -ForegroundColor Green
        }

        Push-Location (Join-Path $root 'desktop')
        try {
            # 用 npm.cmd：部分机器的 ExecutionPolicy 会拦住 npm.ps1
            & npm.cmd run dev
        } finally {
            Pop-Location
        }
    } else {
        Push-Location (Join-Path $root 'frontend')
        try {
            npm run dev
        } finally {
            Pop-Location
        }
    }
} finally {
    if ($null -ne $vite -and -not $vite.HasExited) {
        # npm 会再拉起 node，按进程树杀，否则 Vite 会留在 5173 上
        & taskkill /T /F /PID $vite.Id 2>&1 | Out-Null
        Write-Host '前端已停止' -ForegroundColor DarkGray
    }
    if ($null -ne $backend -and -not $backend.HasExited) {
        Stop-Process -Id $backend.Id -Force
        Write-Host '后端已停止' -ForegroundColor DarkGray
    }
}
