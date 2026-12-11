# ===================================================================
#  前端开发服务器管理（自愈）
#
#  解决什么问题：
#    之前端口被残留的 vite 进程占住（strictPort 生效后会直接报错退出），
#    需要手工 taskkill /PID xxx /F。本脚本自动判断并清理，不会再占用冲突。
#
#  用法：
#    .\scripts\dev.ps1            # 启动（若已在运行则直接复用，不重复起）
#    .\scripts\dev.ps1 -Restart   # 强制重启（自动结束占用 5173 的旧 vite）
#    .\scripts\dev.ps1 -Stop      # 只停止
#    .\scripts\dev.ps1 -Status    # 只看状态
#
#  安全策略：只结束「命令行包含 vite 且监听 5173」的进程；
#            若 5173 被其他程序占用，只提示、不动它。
# ===================================================================
param(
  [switch]$Restart,
  [switch]$Stop,
  [switch]$Status
)

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $PSScriptRoot
$frontend = Join-Path $root 'frontend'
$nodeExe = 'C:\Users\yl\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\node\bin\node.exe'
$viteJs = Join-Path $frontend 'node_modules\vite\bin\vite.js'
$port = 5173
$url = "http://127.0.0.1:$port/"

function Get-ListenerOnPort {
  Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue |
    Select-Object -ExpandProperty OwningProcess -Unique
}

function Get-ProcessInfo([int]$procId) {
  Get-CimInstance Win32_Process -Filter "ProcessId=$procId" -ErrorAction SilentlyContinue
}

function Test-IsVite([int]$procId) {
  $p = Get-ProcessInfo $procId
  return ($p -and $p.CommandLine -and $p.CommandLine -match 'vite')
}

function Test-Serving {
  try {
    $r = Invoke-WebRequest -UseBasicParsing -Uri $url -TimeoutSec 4
    return $r.StatusCode -eq 200
  } catch { return $false }
}

function Stop-ViteOnPort {
  $pids = Get-ListenerOnPort
  if (-not $pids) { Write-Host "  5173 当前无监听"; return $true }
  $killed = $false
  foreach ($p in $pids) {
    if (Test-IsVite $p) {
      taskkill /F /T /PID $p 2>&1 | Out-Null
      Write-Host "  已结束旧的 vite 进程 PID=$p"
      $killed = $true
    } else {
      $info = Get-ProcessInfo $p
      Write-Host "  ⚠ 5173 被其他程序占用（PID=$p），为避免误杀未处理：" -ForegroundColor Yellow
      if ($info) { Write-Host "    $($info.CommandLine)" }
      Write-Host "    请自行确认后结束它，或改端口（localStorage 会按新 origin 隔离）"
    }
  }
  if ($killed) {
    for ($i = 0; $i -lt 20; $i++) {
      Start-Sleep -Milliseconds 250
      if (-not (Get-ListenerOnPort)) { return $true }
    }
    Write-Host "  等待端口释放超时，请重试" -ForegroundColor Yellow
    return $false
  }
  return $true
}

# ---------------- Status ----------------
if ($Status) {
  $pids = Get-ListenerOnPort
  if (-not $pids) {
    Write-Host "未运行（$port 无监听）"
  } else {
    Write-Host "监听 $port 的进程：$($pids -join ', ')"
    Write-Host "是否 vite：$((Test-IsVite $pids[0]))"
    Write-Host "能否访问：$(Test-Serving)"
  }
  exit 0
}

# ---------------- Stop ----------------
if ($Stop) {
  if (Stop-ViteOnPort) { Write-Host "已停止" } else { exit 1 }
  exit 0
}

# ---------------- Restart ----------------
if ($Restart) {
  Write-Host "重启前端开发服务器..."
  Stop-ViteOnPort | Out-Null
  Start-Sleep -Milliseconds 500
}

# ---------------- 已在运行则复用 ----------------
if (-not $Restart -and (Test-Serving)) {
  $pids = Get-ListenerOnPort
  Write-Host "已在运行，直接复用：$url （PID=$($pids -join ','))"
  Write-Host "如需重启：.\scripts\dev.ps1 -Restart"
  exit 0
}

# 端口被残留进程占着但服务不通 → 清理后重启
if (Get-ListenerOnPort) {
  Write-Host "检测到 5173 被占用但服务不可用，尝试清理..."
  if (-not (Stop-ViteOnPort)) { exit 1 }
}

# ---------------- 启动 ----------------
Write-Host ''
Write-Host '=========================================================='
Write-Host "  资产处置平台 - 前端开发服务器"
Write-Host "  地址：$url"
Write-Host "  停止：Ctrl + C（或另开窗口执行 .\scripts\dev.ps1 -Stop）"
Write-Host '=========================================================='
Write-Host ''

Push-Location $frontend
try {
  & $nodeExe $viteJs --port $port --open false
} finally {
  Pop-Location
}
