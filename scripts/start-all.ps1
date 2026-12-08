#Requires -Version 7.0
<#
.SYNOPSIS
    一键启动完整开发环境：Python 工具运行时 + Java 后端 + 评测后端 + 前端。

.DESCRIPTION
    每个服务在独立的终端窗口中运行，日志实时滚动、按窗口标题区分：
      cute-python / cute-backend / cute-eval / cute-frontend

    关闭某个窗口即停止对应服务（其余不受影响）。
    每个子脚本会先停掉自己的端口，所以重复执行等价于「重启」。

    不用 Start-Job：作业内的 Write-Host 不会实时转发到控制台，
    看不到日志，等于白跑。
#>

$ErrorActionPreference = 'Stop'
$OutputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new()

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path

. (Join-Path $ScriptDir 'lib\wait-http.ps1')

function Get-PortOwnerIds {
    param([int[]]$Ports)
    return @(
        foreach ($port in $Ports) {
            Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue |
                Select-Object -ExpandProperty OwningProcess
        }
    ) | Sort-Object -Unique
}

function Wait-PortRestarted {
    param(
        [Parameter(Mandatory = $true)][int[]]$Ports,
        [int[]]$PreviousOwnerIds = @(),
        [int]$TimeoutSeconds = 30
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $current = @(Get-PortOwnerIds -Ports $Ports)
        # 端口已释放：旧进程确定退出，后续健康检查只会命中新进程。
        if ($current.Count -eq 0) {
            return
        }
        $stillOld = @($current | Where-Object { $PreviousOwnerIds -contains $_ })
        if ($stillOld.Count -eq 0) {
            return
        }
        Start-Sleep -Milliseconds 250
    }
    throw "端口 $($Ports -join '/') 仍被旧进程占用，无法确认新服务已启动"
}

function Start-ServiceWindow {
    param(
        [Parameter(Mandatory = $true)][string]$Title,
        [Parameter(Mandatory = $true)][string]$Script,
        [Parameter(Mandatory = $true)][int[]]$Ports
    )
    $previousOwners = @(Get-PortOwnerIds -Ports $Ports)
    $path = Join-Path $ScriptDir $Script
    # -NoExit 让窗口在脚本结束后停留：正常退出可看完整日志，报错可看堆栈。
    # 参数必须拼成单个字符串并手动加引号：-ArgumentList 传数组时 PowerShell
    # 只用空格连接，不会为含空格的路径（如 D:\Java Code\...）加引号，
    # 路径会被拆断导致脚本根本没跑起来。
    Start-Process -FilePath 'pwsh' `
        -ArgumentList "-NoProfile -NoExit -File `"$path`"" `
        -WindowStyle Normal
    Write-Host ("  已启动 {0}  {1}" -f $Title, $Script) -ForegroundColor DarkGray
    Wait-PortRestarted -Ports $Ports -PreviousOwnerIds $previousOwners
}

Write-Host '启动开发环境（每个服务一个窗口，关窗口即停止）' -ForegroundColor White

# Python 与评测后端互不依赖，可以并行启动。
Start-ServiceWindow -Title 'cute-python' -Script 'start-python.ps1' -Ports 1601, 1602
Start-ServiceWindow -Title 'cute-eval' -Script 'start-eval.ps1' -Ports 8765

try {
    Wait-HttpReady -Url 'http://127.0.0.1:1601/health' `
        -ServiceName 'cute-python (:1601)' -TimeoutSeconds 120
}
catch {
    Write-Host $_.Exception.Message -ForegroundColor Red
    Write-Host '请查看 cute-python 窗口；依赖安装可执行 uv sync。' -ForegroundColor Yellow
    throw
}
Write-Host '  python 已就绪' -ForegroundColor DarkGray

# 后端依赖 Python 的 embedding/table_rag，Python healthy 后才启动。
Start-ServiceWindow -Title 'cute-backend' -Script 'start-backend.ps1' -Ports 8100
try {
    Wait-HttpReady -Url 'http://127.0.0.1:8100/actuator/health' `
        -ServiceName 'cute-backend (:8100)' -TimeoutSeconds 240
}
catch {
    Write-Host $_.Exception.Message -ForegroundColor Red
    Write-Host '请查看 cute-backend 窗口；编译或端口问题优先看该窗口。' -ForegroundColor Yellow
    throw
}
Write-Host '  backend 已就绪' -ForegroundColor DarkGray

# 前端只依赖后端端口，最后启动并等待 Vite 真正可访问。
Start-ServiceWindow -Title 'cute-frontend' -Script 'start-frontend.ps1' -Ports 3000
try {
    Wait-HttpReady -Url 'http://127.0.0.1:3000' `
        -ServiceName 'cute-frontend (:3000)' -TimeoutSeconds 120
}
catch {
    Write-Host $_.Exception.Message -ForegroundColor Red
    Write-Host '请查看 cute-frontend 窗口；pnpm install 后再重试。' -ForegroundColor Yellow
    throw
}
Write-Host '  frontend 已就绪' -ForegroundColor DarkGray

Write-Host ''
Write-Host '  backend  http://127.0.0.1:8100' -ForegroundColor DarkGray
Write-Host '  eval     http://127.0.0.1:8765' -ForegroundColor DarkGray
Write-Host '  frontend http://localhost:3000' -ForegroundColor DarkGray
Write-Host '  python   :1601 (api) / :1602 (sandbox)' -ForegroundColor DarkGray
