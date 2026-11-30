# 后端测试入口（任意目录可执行，省得记 -f backend/pom.xml）
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File scripts/test.ps1
#   powershell -ExecutionPolicy Bypass -File scripts/test.ps1 -Filter GrabRunnerTest
#   powershell -ExecutionPolicy Bypass -File scripts/test.ps1 -Filter MailLiveTest -Live -Mail you@qq.com -AuthCode xxxx
#
# 说明：-Live 只打开外网用例的开关（INVOICE_TEST_NETWORK=1）；
#       不传 -Mail / -AuthCode 时，真实登录与真实扫描的用例仍会自动跳过。

param(
    [string]$Filter = '',
    [switch]$Live,
    [string]$Mail = '',
    [string]$AuthCode = ''
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$pom = Join-Path $root 'backend\pom.xml'

if (-not (Test-Path $pom)) {
    Write-Host "未找到 $pom，请确认脚本位于项目的 scripts 目录下" -ForegroundColor Red
    exit 1
}
if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    Write-Host 'PATH 里找不到 mvn，请先安装 Maven 3.9+ 或把 bin 目录加入 PATH' -ForegroundColor Red
    exit 1
}

if ($Live) { $env:INVOICE_TEST_NETWORK = '1' }
if ($Mail) { $env:INVOICE_TEST_MAIL = $Mail }
if ($AuthCode) { $env:INVOICE_TEST_AUTH_CODE = $AuthCode }

$mvnArgs = @('-f', $pom, 'test')
if ($Filter) { $mvnArgs += "-Dtest=$Filter" }

Write-Host ("执行：mvn " + ($mvnArgs -join ' ')) -ForegroundColor DarkGray
& mvn @mvnArgs
exit $LASTEXITCODE
