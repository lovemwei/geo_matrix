<#
.SYNOPSIS
  本地开发用 S3 兼容存储（s3proxy，Java 直接运行，不使用 Docker）。

.DESCRIPTION
  项目要求 S3 兼容对象存储。开发环境用 s3proxy 的 filesystem 后端代替云存储：
  与 S3 API 兼容（bucket / object / 预签名 URL），数据落在本地目录。
  API 侧照常配置 GEO_S3_*，生产换真实 S3 服务不需要改代码。

.PARAMETER Action
  start（默认）/ stop / status / config
.EXAMPLE
  pwsh -File scripts/dev-s3.ps1 start
#>
[CmdletBinding()]
param(
    [ValidateSet('start', 'stop', 'status', 'config')]
    [string]$Action = 'start',
    [string]$RootDir = 'D:\Work\iTence\GEO-matrix-local\s3',
    [int]$Port = 19000,
    [string]$AccessKey = 'geo',
    [string]$SecretKey = 'geo-matrix-dev-secret',
    [string]$Bucket = 'geo-media'
)

$ErrorActionPreference = 'Stop'
$jar = Join-Path $RootDir 's3proxy.jar'
$conf = Join-Path $RootDir 's3proxy.properties'
$dataDir = Join-Path $RootDir 'data'
$logFile = Join-Path $RootDir 's3proxy.log'
$pidFile = Join-Path $RootDir 's3proxy.pid'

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

function Write-Config {
    if (-not (Test-Path $RootDir)) { New-Item -ItemType Directory -Force -Path $RootDir | Out-Null }
    if (-not (Test-Path $dataDir)) { New-Item -ItemType Directory -Force -Path $dataDir | Out-Null }
    $basedir = $dataDir.Replace('\', '/')
    $lines = @(
        "s3proxy.endpoint=http://127.0.0.1:$Port",
        's3proxy.authorization=aws-v2-or-v4',
        "s3proxy.identity=$AccessKey",
        "s3proxy.credential=$SecretKey",
        'jclouds.provider=filesystem',
        "jclouds.filesystem.basedir=$basedir"
    )
    $lines | Set-Content -Path $conf -Encoding ASCII
}

function Start-Store {
    if (Test-Port $Port) {
        Write-Host "端口 $Port 已在监听，存储服务可能已启动。"
        return
    }
    if (-not (Test-Path $jar)) {
        throw "未找到 $jar；从 Maven Central 下载 s3proxy-4.3.0-jar-with-dependencies.jar"
    }
    Write-Config
    # 用 cmd start /b 完全脱离当前会话：外层脚本立刻退出，日志重定向到文件
    $cmdLine = 'start "" /b java -jar "' + $jar + '" --properties "' + $conf + '" >> "' + $logFile + '" 2>&1'
    Start-Process -FilePath 'cmd.exe' -ArgumentList @('/c', $cmdLine) -WindowStyle Hidden | Out-Null
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        if (Test-Port $Port) { break }
        Start-Sleep -Milliseconds 500
    }
    if (-not (Test-Port $Port)) { throw "存储服务未在 $Port 就绪，查看 $logFile" }
    Write-Host "S3 兼容存储已启动：http://127.0.0.1:$Port（bucket $Bucket，凭据 $AccessKey）"
    Write-Host 'API 环境变量：'
    Write-Host "  GEO_S3_ENDPOINT=http://127.0.0.1:$Port"
    Write-Host "  GEO_S3_ACCESS_KEY=$AccessKey"
    Write-Host "  GEO_S3_SECRET_KEY=$SecretKey"
    Write-Host "  GEO_S3_BUCKET=$Bucket"
}

function Stop-Store {
    $proc = $null
    if (Test-Path $pidFile) {
        $storedPid = (Get-Content $pidFile | Select-Object -First 1)
        if ($storedPid) { $proc = Get-Process -Id ([int]$storedPid) -ErrorAction SilentlyContinue }
    }
    if (-not $proc) {
        $candidate = Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -and $_.CommandLine -match 's3proxy\.jar' } | Select-Object -First 1
        if ($candidate) { $proc = Get-Process -Id $candidate.ProcessId -ErrorAction SilentlyContinue }
    }
    if (-not $proc) { Write-Host '未发现运行中的 s3proxy 进程。'; return }
    Stop-Process -Id $proc.Id -Force
    Remove-Item $pidFile -ErrorAction SilentlyContinue
    Write-Host '存储服务已停止。'
}

function Show-Status {
    Write-Host "目录：$RootDir"
    Write-Host "端口 $Port 监听：$(Test-Port $Port)"
    $proc = Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -and $_.CommandLine -match 's3proxy\.jar' } | Select-Object -First 1
    if ($proc) { Write-Host "进程：$($proc.ProcessId)" } else { Write-Host '进程：未发现' }
    if (Test-Port $Port) {
        try {
            $response = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/" -TimeoutSec 10 -SkipHttpErrorCheck
            Write-Host "HTTP：$($response.StatusCode)"
        } catch {
            Write-Host "HTTP 探测失败：$($_.Exception.Message)"
        }
    }
}

switch ($Action) {
    'config' { Write-Config; Write-Host "配置已写入 $conf" }
    'start' { Start-Store }
    'stop' { Stop-Store }
    'status' { Show-Status }
}
