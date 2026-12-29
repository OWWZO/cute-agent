#Requires -Version 7.0
<#
.SYNOPSIS
    启动 Java 后端（:8100），行为对齐 VS Code 调试器（Ctrl+F5）。

.DESCRIPTION
    流程：
      1. 结束占用 8100 端口的旧进程
      2. 增量编译（mvn -am，依赖模块的改动也会生效）
      3. 用「模块 target/classes + 依赖 jar」启动，不打包 jar

    依赖 classpath 缓存在 scripts/.classpath.txt；文件缺失、POM 更新或
    缓存中的依赖文件不存在时会自动重新解析，不安装工程模块。
#>

$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new()

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$Root = Split-Path -Parent $ScriptDir
Set-Location $Root

$Port = 8100
$CpCache = Join-Path $ScriptDir '.classpath.txt'
$MainClass = 'org.wwz.ai.Application'
$Modules = @(
    'Cute-agent-app', 'Cute-agent-trigger', 'Cute-agent-case', 'Cute-agent-domain',
    'Cute-agent-infrastructure', 'Cute-agent-api', 'Cute-agent-types'
)
$PomFiles = @((Join-Path $Root 'pom.xml')) +
    ($Modules | ForEach-Object { Join-Path (Join-Path $Root $_) 'pom.xml' })

function Write-Step([string]$Text) { Write-Host $Text -ForegroundColor Cyan }
function Write-Ok([string]$Text) { Write-Host "      $Text" -ForegroundColor DarkGray }
function Write-Fail([string]$Text) { Write-Host $Text -ForegroundColor Red }
function Get-CleanWrenchJar([string]$SourceJar) {
    $cacheDir = Join-Path $env:LOCALAPPDATA 'Cute-agent\dependency-cache'
    $cleanJar = Join-Path $cacheDir 'xfg-wrench-starter-design-framework-3.0.0-clean.jar'
    if ((Test-Path -LiteralPath $cleanJar) -and
        (Get-Item -LiteralPath $cleanJar).LastWriteTimeUtc -ge
        (Get-Item -LiteralPath $SourceJar).LastWriteTimeUtc) {
        return $cleanJar
    }

    New-Item -ItemType Directory -Path $cacheDir -Force | Out-Null
    $tempJar = "$cleanJar.tmp"
    Remove-Item -LiteralPath $tempJar -Force -ErrorAction SilentlyContinue

    $source = [IO.Compression.ZipFile]::OpenRead($SourceJar)
    $targetStream = [IO.File]::Open($tempJar, [IO.FileMode]::Create)
    $target = [IO.Compression.ZipArchive]::new(
        $targetStream, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($entry in $source.Entries) {
            # 该依赖是 fat jar，只保留 wrench 自身类，避免旧 Spring Boot 类泄漏进 Boot 4。
            if (-not $entry.FullName.StartsWith('cn/bugstack/')) { continue }
            $output = $target.CreateEntry(
                $entry.FullName, [IO.Compression.CompressionLevel]::Optimal)
            $inputStream = $entry.Open()
            $outputStream = $output.Open()
            try {
                $inputStream.CopyTo($outputStream)
            } finally {
                $outputStream.Dispose()
                $inputStream.Dispose()
            }
        }
    } finally {
        $target.Dispose()
        $targetStream.Dispose()
        $source.Dispose()
    }

    Move-Item -LiteralPath $tempJar -Destination $cleanJar -Force
    return $cleanJar
}
function Invoke-MavenWithFallback([string]$FailureMessage, [string[]]$MavenArgs) {
    & mvn -q -o @MavenArgs
    if ($LASTEXITCODE -eq 0) { return }

    Write-Ok '本地 Maven 插件缓存不完整，改用在线模式补全依赖 ...'
    & mvn -q @MavenArgs
    if ($LASTEXITCODE -ne 0) {
        Write-Fail $FailureMessage
        exit 1
    }
}

# ---------- 1. 停止旧进程 ----------
Write-Step "[1/3] 停止占用端口 $Port 的进程 ..."
$listener = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
    Select-Object -First 1
if ($listener) {
    Write-Ok "发现 PID $($listener.OwningProcess)，正在结束 ..."
    Stop-Process -Id $listener.OwningProcess -Force -ErrorAction SilentlyContinue
    # 等待端口真正释放，避免新进程绑定失败。
    for ($i = 0; $i -lt 20; $i++) {
        Start-Sleep -Milliseconds 500
        if (-not (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)) { break }
    }
} else {
    Write-Ok '端口空闲，继续。'
}

# ---------- 2. 增量编译 ----------
Write-Step '[2/3] 编译改动过的源码 ...'
Invoke-MavenWithFallback -FailureMessage '[错误] 编译失败，请先修复上面的报错。' `
    -MavenArgs @('-pl', 'Cute-agent-app', '-am', 'compile', '-DskipTests')
Write-Ok '编译完成。'

# ---------- 3. 组装 classpath ----------
$cpStale = -not (Test-Path $CpCache)
if (-not $cpStale) {
    $cpTime = (Get-Item -LiteralPath $CpCache).LastWriteTimeUtc
    $cpStale = @($PomFiles | Where-Object {
        (Get-Item -LiteralPath $_).LastWriteTimeUtc -gt $cpTime
    }).Count -gt 0
}
if (-not $cpStale) {
    $cpEntries = (Get-Content -Raw -LiteralPath $CpCache).Trim() -split ';'
    $cpStale = @($cpEntries | Where-Object {
        $_ -and -not (Test-Path -LiteralPath $_ -PathType Leaf)
    }).Count -gt 0
}

if ($cpStale) {
    Write-Ok '依赖清单缺失或已过期，重新解析 classpath ...'
    Remove-Item -LiteralPath $CpCache -Force -ErrorAction SilentlyContinue
    # test scope：snakeyaml 通过它引入，runtime scope 会让 Spring 读不了 application.yml。
    # 输出必须是绝对路径，相对路径会落到模块目录下。
    Invoke-MavenWithFallback -FailureMessage '[错误] 解析 Maven classpath 失败。' `
        -MavenArgs @(
            '-pl', 'Cute-agent-app', 'dependency:build-classpath',
            "-Dmdep.outputFile=$CpCache", '-DincludeScope=test',
            '-DexcludeGroupIds=cn.bugstack.ai'
        )
}

$deps = (Get-Content -Raw $CpCache).Trim()
$wrenchJar = ($deps -split ';' | Where-Object {
    $_ -match 'xfg-wrench-starter-design-framework-[^\\/]+\.jar$'
} | Select-Object -First 1)
if ($wrenchJar) {
    $cleanWrenchJar = Get-CleanWrenchJar $wrenchJar
    $deps = ($deps -split ';' | ForEach-Object {
        if ($_ -eq $wrenchJar) { $cleanWrenchJar } else { $_ }
    }) -join ';'
}
# Snapshot module classes outside target/: the running JVM must not load
# from target/classes, otherwise a concurrent mvn compile/test in another
# terminal deletes class files under the live process (NoClassDefFoundError
# on lazily loaded inner classes, e.g. workspace files/list+stat 500).
$SnapshotRoot = Join-Path $env:LOCALAPPDATA 'Cute-agent\runtime-snapshot'
$snapshotClasses = @()
foreach ($module in $Modules) {
    $src = Join-Path $module 'target\classes'
    if (-not (Test-Path $src)) { continue }
    $dst = Join-Path $SnapshotRoot "$module\classes"
    New-Item -ItemType Directory -Path $dst -Force | Out-Null
    & robocopy $src $dst /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
    if ($LASTEXITCODE -ge 8) { Write-Fail "[error] snapshot copy failed: $module"; exit 1 }
    $snapshotClasses += $dst
}
$moduleClasses = $snapshotClasses -join ';'

Write-Step "[3/3] 启动后端 http://127.0.0.1:$Port ..."
# 工作目录保持在仓库根：SkillDirectoryResolver 从 user.dir 向上找 runtime\skills。
#
# Windows 的 CreateProcess 限制命令行约 32767 字符，而完整 classpath 有 35k+，
# 直接传 -cp 会报「文件名或扩展名太长」。改用 Java 9+ 的 @argfile。
# 注意：argfile 里被引号包住的值会把反斜杠当转义符，所以统一换成正斜杠。
$ArgsFile = Join-Path $ScriptDir '.java-args.txt'
$cp = ("$moduleClasses;$deps").Replace('\', '/')
@("-cp `"$cp`"", $MainClass) | Set-Content -Path $ArgsFile -Encoding ASCII

& java "@$ArgsFile"
