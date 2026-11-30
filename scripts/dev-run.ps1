# 开发期联调：后端（固定端口 18730）+ Vite 开发服务器（5173）
#
# 用法：在项目根执行  powershell -ExecutionPolicy Bypass -File scripts/dev-run.ps1
# 说明：开发期令牌固定为 dev-token（与 application.yml 默认值一致），便于浏览器直连调试；
#       打包后由 Electron 每次启动随机生成（02 §5.2 Q2 / Q3）。

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $root 'backend\target\invoice-grabber-0.1.0.jar'

if (-not (Test-Path $jar)) {
    Write-Host '未找到后端 jar，先构建：mvn -f backend/pom.xml -DskipTests package' -ForegroundColor Yellow
    exit 1
}

$env:APP_TOKEN = 'dev-token'
$env:APP_BASE_DIR = $root

$backend = Start-Process -FilePath 'java' `
    -ArgumentList @('-jar', $jar, '--server.port=18730') `
    -WorkingDirectory $root -PassThru -WindowStyle Hidden

Write-Host "后端已启动 PID=$($backend.Id)  http://127.0.0.1:18730/api/system/health" -ForegroundColor Green

try {
    Push-Location (Join-Path $root 'frontend')
    npm run dev
} finally {
    Pop-Location
    if (-not $backend.HasExited) {
        Stop-Process -Id $backend.Id -Force
        Write-Host '后端已停止' -ForegroundColor DarkGray
    }
}
