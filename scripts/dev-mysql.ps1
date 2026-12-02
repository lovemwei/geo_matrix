<#
.SYNOPSIS
  本地开发用的独立 MySQL 8.0.35 实例（不依赖 Docker）。

.DESCRIPTION
  项目铁律：不使用 Docker。本脚本用本机 MySQL 8.0.35 的二进制文件，
  在 ASCII 路径下初始化一份独立数据目录并监听 127.0.0.1:3307，
  与系统已有的 3306 实例互不影响。

  注意：数据目录必须是纯 ASCII 路径。mysqld 通过 ANSI 参数解析路径，
  含中文的项目路径会被截断（曾导致 datadir 落到 D:\Work\iTence\GEO\）。

.PARAMETER Action
  start（默认）/ stop / status / init

.EXAMPLE
  pwsh -File scripts/dev-mysql.ps1 status
  pwsh -File scripts/dev-mysql.ps1 start
#>
[CmdletBinding()]
param(
    [ValidateSet('start', 'stop', 'status', 'init')]
    [string]$Action = 'start',
    [string]$BaseDir = 'D:\java\mysql-8.0.35-winx64',
    [string]$InstanceDir = 'D:\Work\iTence\GEO-matrix-local\mysql',
    [int]$Port = 3307,
    [string]$Database = 'geo_matrix',
    [string]$TestDatabase = 'geo_matrix_test',
    [string]$AppUser = 'geo_matrix',
    [string]$AppPassword = 'geo_matrix_dev_2026'
)

$ErrorActionPreference = 'Stop'
$mysqld = Join-Path $BaseDir 'bin\mysqld.exe'
$mysql = Join-Path $BaseDir 'bin\mysql.exe'
$dataDir = Join-Path $InstanceDir 'data'
$logDir = Join-Path $InstanceDir 'logs'
$pidFile = Join-Path $logDir 'mysqld.pid'
$errorLog = Join-Path $logDir 'mysqld.err'

function Test-Port {
    param([int]$TargetPort)
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $null = $client.ConnectAsync('127.0.0.1', $TargetPort).Wait(500)
        return $client.Connected
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

function Get-InstanceProcess {
    if (Test-Path $pidFile) {
        $instancePid = (Get-Content $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
        if ($instancePid) {
            $fromPidFile = Get-Process -Id ([int]$instancePid) -ErrorAction SilentlyContinue
            if ($fromPidFile) { return $fromPidFile }
        }
    }
    # 兼容旧实例：没有 pid 文件时按命令行匹配端口或数据目录
    $candidate = Get-CimInstance Win32_Process -Filter "Name = 'mysqld.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -and ($_.CommandLine -match "--port=$Port\b" -or $_.CommandLine -match [regex]::Escape($InstanceDir)) } |
        Select-Object -First 1
    if ($candidate) { return Get-Process -Id $candidate.ProcessId -ErrorAction SilentlyContinue }
    return $null
}

function Wait-PortClosed {
    param([int]$TargetPort, [int]$Attempts = 30)
    for ($i = 0; $i -lt $Attempts; $i++) {
        if (-not (Test-Port $TargetPort)) { return $true }
        Start-Sleep -Milliseconds 400
    }
    return $false
}

function Initialize-Instance {
    if (-not (Test-Path $mysqld)) { throw "未找到 mysqld：$mysqld" }
    if (-not (Test-Path $dataDir)) { New-Item -ItemType Directory -Force -Path $dataDir | Out-Null }
    if (-not (Test-Path $logDir)) { New-Item -ItemType Directory -Force -Path $logDir | Out-Null }
    if (Test-Path (Join-Path $dataDir 'mysql')) {
        Write-Host "数据目录已存在，跳过初始化：$dataDir"
        return
    }
    & $mysqld --no-defaults --initialize-insecure --basedir="$BaseDir" --datadir="$dataDir" --log-error=(Join-Path $logDir 'init.err')
    if ($LASTEXITCODE -ne 0) { throw "初始化失败，查看 $(Join-Path $logDir 'init.err')" }
    Write-Host "已初始化数据目录：$dataDir"
}

function Start-Instance {
    if (Test-Port $Port) {
        Write-Host "端口 $Port 已在监听，实例可能已启动。用 status 查看。"
        return
    }
    Initialize-Instance
    $arguments = @(
        '--no-defaults',
        "--basedir=$BaseDir",
        "--datadir=$dataDir",
        "--port=$Port",
        '--bind-address=127.0.0.1',
        '--mysqlx=0',
        "--log-error=$errorLog",
        "--pid-file=$pidFile"
    )
    $process = Start-Process -FilePath $mysqld -ArgumentList $arguments -WindowStyle Hidden -PassThru
    for ($attempt = 0; $attempt -lt 40; $attempt++) {
        if (Test-Port $Port) { break }
        Start-Sleep -Milliseconds 500
    }
    if (-not (Test-Port $Port)) { throw "实例未在 $Port 就绪，查看 $errorLog" }
    Write-Host "实例已启动：127.0.0.1:$Port（pid $($process.Id)）"

    & $mysql -h 127.0.0.1 -P $Port -u root --default-character-set=utf8mb4 -e @"
CREATE DATABASE IF NOT EXISTS $Database CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS $TestDatabase CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS '$AppUser'@'%' IDENTIFIED WITH mysql_native_password BY '$AppPassword';
CREATE USER IF NOT EXISTS '$AppUser'@'localhost' IDENTIFIED WITH mysql_native_password BY '$AppPassword';
GRANT ALL PRIVILEGES ON $Database.* TO '$AppUser'@'%';
GRANT ALL PRIVILEGES ON $Database.* TO '$AppUser'@'localhost';
GRANT ALL PRIVILEGES ON $TestDatabase.* TO '$AppUser'@'%';
GRANT ALL PRIVILEGES ON $TestDatabase.* TO '$AppUser'@'localhost';
FLUSH PRIVILEGES;
"@ 2>$null
    if ($LASTEXITCODE -ne 0) { throw '建库或建账号失败，检查 root 是否仍为空密码' }
    Write-Host "库与账号就绪：$Database / $TestDatabase，用户 $AppUser"
}

function Stop-Instance {
    $process = Get-InstanceProcess
    if (-not $process) {
        Write-Host "未发现监听 $Port 的本地实例进程。"
        return
    }
    # 先用 SQL 正常关闭，等待端口释放；超时再强制结束进程
    & $mysql -h 127.0.0.1 -P $Port -u root -e 'SHUTDOWN;' 2>$null
    if (-not (Wait-PortClosed -TargetPort $Port)) {
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        $null = Wait-PortClosed -TargetPort $Port
    }
    Remove-Item $pidFile -ErrorAction SilentlyContinue
    Write-Host '实例已停止。'
}

function Show-Status {
    $process = Get-InstanceProcess
    $listening = Test-Port $Port
    Write-Host "实例目录：$InstanceDir"
    Write-Host "端口 $Port 监听：$listening"
    if ($process) { Write-Host "进程：$($process.Id)（$($process.ProcessName)）" } else { Write-Host '进程：未发现（可能不是本脚本启动）' }
    if ($listening) {
        & $mysql -h 127.0.0.1 -P $Port -u $AppUser "-p$AppPassword" -e 'SELECT VERSION() AS version, @@port AS port; SHOW DATABASES;' 2>$null
    }
}

switch ($Action) {
    'init' { Initialize-Instance }
    'start' { Start-Instance }
    'stop' { Stop-Instance }
    'status' { Show-Status }
}
