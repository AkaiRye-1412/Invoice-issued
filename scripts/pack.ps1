# 打包 Windows 安装包（一条命令出 exe）
#
# 用法（项目根或任意目录）：
#   powershell -ExecutionPolicy Bypass -File scripts/pack.ps1
#   powershell -ExecutionPolicy Bypass -File scripts/pack.ps1 -SkipRuntime   # 复用已有 jlink 运行时
#
# 做四件事：
#   1. 构建前端（vite build）与后端 jar（mvn package）
#   2. 用 jlink 生成精简 JRE（约 56MB）——只跑一次，之后 -SkipRuntime 复用
#   3. 把 jar / 前端 dist / 运行时复制到 desktop\pack（electron-builder 的 extraResources 来源）
#   4. electron-builder 出 NSIS 安装包，落到 dist\发票抓取-<版本>-安装包.exe
#
# 注意：输出目录放在 TEMP 下并带时间戳。electron-builder 解压 Electron 时会把
# win-unpacked.tmp 重命名为 win-unpacked，若目标已存在，Windows 上会报 EPERM，
# 而它的回退「删掉重来」会被本机的删除保护拦住（见 02 §5.9 D-4）。

param(
    [switch]$SkipRuntime,
    [switch]$SkipBackend
)

$ErrorActionPreference = 'Stop'

# electron / NSIS 打包工具都从 GitHub 下载，国内经常卡到 10 分钟超时才失败。
# 默认走 npmmirror，外部若已设置则尊重外部值。
if (-not $env:ELECTRON_MIRROR) {
    $env:ELECTRON_MIRROR = 'https://npmmirror.com/mirrors/electron/'
}
if (-not $env:ELECTRON_BUILDER_BINARIES_MIRROR) {
    $env:ELECTRON_BUILDER_BINARIES_MIRROR = 'https://npmmirror.com/mirrors/electron-builder-binaries/'
}
$root = Split-Path -Parent $PSScriptRoot
$desktop = Join-Path $root 'desktop'
$pack = Join-Path $desktop 'pack'

# 必须显式指定 UTF8：PowerShell 5.1 默认按系统 ANSI 读取，
# package.json 里的中文 description 会被截断成乱码，导致 ConvertFrom-Json 直接报错。
$pkg = Get-Content (Join-Path $desktop 'package.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$version = $pkg.version
Write-Host "打包 发票抓取 v$version" -ForegroundColor Cyan

# ---------- 1. 前端 ----------
Write-Host '[1/5] 构建前端 ...' -ForegroundColor DarkGray
Push-Location (Join-Path $root 'frontend')
try {
    & npm.cmd run build
    if ($LASTEXITCODE -ne 0) { throw '前端构建失败' }
} finally {
    Pop-Location
}

# ---------- 2. 后端 jar ----------
if ($SkipBackend) {
    Write-Host '[2/5] 跳过后端构建，复用现有 jar' -ForegroundColor DarkGray
} else {
    Write-Host '[2/5] 构建后端 jar ...' -ForegroundColor DarkGray
    Push-Location (Join-Path $root 'backend')
    try {
        # 不加 -o：首次打包可能缺依赖，让 Maven 自己决定要不要联网
        & mvn.cmd -q -DskipTests package
        if ($LASTEXITCODE -ne 0) { throw '后端构建失败' }
    } finally {
        Pop-Location
    }
}

$jar = Join-Path $root 'backend\target\invoice-grabber-0.1.0.jar'
if (-not (Test-Path $jar)) { throw "未找到后端 jar：$jar" }

# ---------- 3. 精简 JRE ----------
$runtime = Join-Path $pack 'runtime'
if ($SkipRuntime -and (Test-Path (Join-Path $runtime 'bin\java.exe'))) {
    Write-Host '[3/5] 跳过 jlink，复用已有运行时' -ForegroundColor DarkGray
} else {
    Write-Host '[3/5] jlink 生成运行时（约 1 分钟）...' -ForegroundColor DarkGray
    if (Test-Path $runtime) {
        Remove-Item -LiteralPath $runtime -Recurse -Force -ErrorAction SilentlyContinue
    }
    if (Test-Path $runtime) { throw "无法清空旧运行时目录：$runtime（可能被占用）" }
    # 注意：jlink --output 要求目标目录不存在，它会自己创建，这里绝不能预先 New-Item。
    # 模块清单：Spring Boot 内嵌 Tomcat + SQLite + JavaMail(TLS→jdk.crypto.ec) + JNA + 中文本地化
    & jlink.exe --add-modules java.base,java.compiler,java.datatransfer,java.desktop,java.instrument,java.logging,java.management,java.naming,java.net.http,java.prefs,java.rmi,java.scripting,java.security.jgss,java.security.sasl,java.sql,java.sql.rowset,java.transaction.xa,java.xml,jdk.crypto.cryptoki,jdk.crypto.ec,jdk.jfr,jdk.management,jdk.unsupported,jdk.zipfs,jdk.localedata --strip-debug --no-man-pages --no-header-files --compress=2 --output $runtime
    if ($LASTEXITCODE -ne 0) { throw 'jlink 失败（需要 JDK 17，JRE 没有 jlink）' }
}

# ---------- 4. 资源就位 ----------
Write-Host '[4/5] 收集资源到 desktop\pack ...' -ForegroundColor DarkGray
$packBackend = Join-Path $pack 'backend'
$packFrontend = Join-Path $pack 'frontend'
New-Item -ItemType Directory -Path $packBackend -Force | Out-Null
Copy-Item $jar (Join-Path $packBackend 'invoice-grabber-0.1.0.jar') -Force
if (Test-Path $packFrontend) {
    Remove-Item -LiteralPath $packFrontend -Recurse -Force -ErrorAction SilentlyContinue
}
Copy-Item (Join-Path $root 'frontend\dist') $packFrontend -Recurse -Force

# ---------- 5. electron-builder ----------
# 主进程 TS 必须先编译：electron-builder 的 files 只包含 dist/**，
# 改了 desktop/src 却没编译，会把旧的主进程代码打进安装包（踩过：disableHardwareAcceleration 没生效）。
Write-Host '[5/5] 编译 Electron 主进程 ...' -ForegroundColor DarkGray
Push-Location $desktop
try {
    & npm.cmd run build
    if ($LASTEXITCODE -ne 0) { throw 'Electron 主进程编译失败' }
} finally {
    Pop-Location
}

$out = Join-Path $env:TEMP ("invoice-grabber-pack-" + (Get-Date -Format 'yyyyMMdd-HHmmss'))
Write-Host "[5/5] electron-builder 输出到 $out" -ForegroundColor DarkGray
Push-Location $desktop
try {
    & npx.cmd electron-builder --win nsis "--config.directories.output=$out"
    if ($LASTEXITCODE -ne 0) { throw 'electron-builder 失败' }
} finally {
    Pop-Location
}

$setup = Get-ChildItem $out -Filter '*.exe' | Where-Object { $_.Name -notlike '*uninstaller*' } | Select-Object -First 1
if (-not $setup) { throw "没有找到安装包，检查 $out" }

$dist = Join-Path $root 'dist'
New-Item -ItemType Directory -Path $dist -Force | Out-Null
$target = Join-Path $dist ("发票抓取-$version-安装包.exe")
Copy-Item $setup.FullName $target -Force

Write-Host ''
Write-Host "完成：$target" -ForegroundColor Green
Write-Host ('大小：{0:N1} MB' -f ((Get-Item $target).Length / 1MB)) -ForegroundColor DarkGray
Write-Host "中间产物在 $out（可以删掉，占用约 500MB）" -ForegroundColor DarkGray
