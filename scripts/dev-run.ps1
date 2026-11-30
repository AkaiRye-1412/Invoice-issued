# 开发期联调：后端（固定端口 18730）+ Vite 开发服务器（5173）
#
# 用法：在项目根执行  powershell -ExecutionPolicy Bypass -File scripts/dev-run.ps1
# 说明：开发期令牌固定为 dev-token（与 application.yml 默认值一致），便于浏览器直连调试；
#       打包后由 Electron 每次启动随机生成（02 §5.2 Q2 / Q3）。
#
# 脚本会等后端真的能响应 /api/system/health 才开前端：
# 若先起前端、后端没起来，每个 /api 都会被 Vite 代理转成 HTTP 500，
# 界面上全屏「请求失败（HTTP 500）」，反而看不出真正原因是后端没启动。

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

if ($alreadyListening) {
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
    Push-Location (Join-Path $root 'frontend')
    npm run dev
} finally {
    Pop-Location
    if ($null -ne $backend -and -not $backend.HasExited) {
        Stop-Process -Id $backend.Id -Force
        Write-Host '后端已停止' -ForegroundColor DarkGray
    }
}
