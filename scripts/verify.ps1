# ===================================================================
#  按需验证脚本（代替每次手动跑 type-check + build + 全部测试）
#
#  用法：
#    .\scripts\verify.ps1                      # 默认 Quick：只做类型检查（最快）
#    .\scripts\verify.ps1 -Mode Build          # 类型检查 + 生产构建
#    .\scripts\verify.ps1 -Tests region,nav    # 只跑指定测试（可组合，最省）
#    .\scripts\verify.ps1 -Tests all           # 跑全部测试（不含 build）
#    .\scripts\verify.ps1 -Mode Full           # 全量：类型检查 + 构建 + 全部测试
#
#  设计目标：
#    ① 只输出 1 个汇总块（失败才展开明细），避免刷屏、节省 token
#    ② 完整日志写入 .verify.log，需要排查时再看
#    ③ 一次调用同时给出耗时，便于判断该不该再全量跑
# ===================================================================
param(
  [ValidateSet('Quick', 'Build', 'Full')]
  [string]$Mode = 'Quick',

  # 测试名单（短名，如 region,nav,admin-ops）或 all
  [string[]]$Tests = @(),

  # 输出完整日志
  [switch]$Verbose_,

  # 失败时展示多少行明细
  [int]$FailLines = 12
)

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $PSScriptRoot
$frontend = Join-Path $root 'frontend'
$scripts = Join-Path $root 'scripts'
$logFile = Join-Path $root '.verify.log'
$nodeExe = 'C:\Users\yl\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\node\bin\node.exe'

# 子进程（node 测试脚本）输出是 UTF-8，而 PowerShell 5.1 默认按 GBK 解码，
# 会把「通过 17/17」读成乱码，导致全部套件被误判失败。这里强制按 UTF-8 解码。
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { /* 非交互环境忽略 */ }
try { $OutputEncoding = [System.Text.Encoding]::UTF8 } catch { /* 同上 */ }

$log = New-Object System.Collections.Generic.List[string]
function Log([string]$line) {
  $script:log.Add($line)
  if ($Verbose_) { Write-Host $line }
}

$sw = [System.Diagnostics.Stopwatch]::StartNew()
$results = @()
$failDetail = @()

function Add-Result([string]$name, [bool]$ok, [string]$info) {
  $script:results += [pscustomobject]@{ Name = $name; Ok = $ok; Info = $info }
  if (-not $ok -and $info) { $script:failDetail += "  [$name] $info" }
}

# ---------------- 1. 类型检查 ----------------
if ($Mode -in @('Quick', 'Build', 'Full')) {
  Log '--- 类型检查 (vue-tsc) ---'
  Push-Location $frontend
  $out = & $nodeExe 'node_modules\vue-tsc\bin\vue-tsc.js' --noEmit 2>&1 | Out-String
  Pop-Location
  Log $out

  $errors = @($out -split "`n" | Where-Object { $_ -match 'error TS\d+' })
  if ($errors.Count -eq 0) {
    Add-Result 'type-check' $true '通过'
  } else {
    Add-Result 'type-check' $false ("$($errors.Count) 个错误：" + ($errors[0..([Math]::Min(2, $errors.Count - 1))] -join ' | '))
  }
}

# ---------------- 2. 生产构建 ----------------
if ($Mode -in @('Build', 'Full')) {
  Log '--- 构建 (vite build) ---'
  Push-Location $frontend
  $out = & $nodeExe 'node_modules\vite\bin\vite.js' build 2>&1 | Out-String
  Pop-Location
  $exit = $LASTEXITCODE
  Log $out

  # 以退出码为准：vite 会把告警写到 stderr，PS 5.1 的 2>&1 会把它包装成
  # NativeCommandError，只看文本容易把成功构建误判为失败。
  if ($exit -eq 0 -or $out -match 'built in ([\d\.]+)s') {
    $secs = if ($Matches -and $Matches[1]) { $Matches[1] } else { '?' }
    Add-Result 'build' $true "通过（$secs s）"
  } else {
    $err = @($out -split "`n" | Where-Object { $_ -match 'error|Error' }) -join ' | '
    Add-Result 'build' $false ($err.Substring(0, [Math]::Min(200, $err.Length)))
  }
}

# ---------------- 3. 测试 ----------------
$allSuites = @('nav', 'dual-role', 'multitab', 'register', 'enterprise-flow', 'cert-persist', 'cache-clean', 'message-isolation', 'asset-review', 'review-center', 'admin-notices', 'auction-domain', 'admin-manage', 'admin-ops', 'lead-cards', 'my-leads', 'region', 'review-material', 'favorite-lead', 'publish-visible', 'persist-quota', 'cancel-request', 'message-reminder', 'deal-lock', 'lead-lock', 'delete-flows', 'admin-realdata')

$runSuites = @()
if ($Tests -contains 'all' -or $Mode -eq 'Full') {
  $runSuites = $allSuites
} elseif ($Tests.Count -gt 0) {
  $runSuites = $Tests
}

if ($runSuites.Count -gt 0) {
  $assertPass = 0
  $assertTotal = 0
  $suiteOk = 0

  foreach ($s in $runSuites) {
    $file = Join-Path $scripts "test-$s.mjs"
    if (-not (Test-Path $file)) {
      Add-Result "test-$s" $false '脚本不存在'
      continue
    }
    Log "--- 测试 test-$s.mjs ---"
    $out = & $nodeExe $file 2>&1 | Out-String
    Log $out

    # 基础设施抖动（Chrome 调试端口/页面未就绪）自动重试一次，不直接判失败
    if ($out -match '调试端口未就绪|页面未就绪') {
      Log "--- 重试 test-$s.mjs（上次为浏览器启动抖动）---"
      Start-Sleep -Seconds 3
      $out = & $nodeExe $file 2>&1 | Out-String
      Log $out
    }

    $m = [regex]::Match($out, '通过 (\d+)/(\d+)')
    if ($m.Success) {
      $p = [int]$m.Groups[1].Value
      $t = [int]$m.Groups[2].Value
      $assertPass += $p
      $assertTotal += $t
      if ($p -eq $t) { $suiteOk++ } else {
        $bad = ($out -split "`n" | Where-Object { $_ -match '✗' }) -join ' | '
        Add-Result "test-$s" $false "$p/$t  " + $bad.Substring(0, [Math]::Min(180, $bad.Length))
      }
    } elseif ($out -match '\[通过\]') {
      $assertPass++
      $assertTotal++
      $suiteOk++
    } else {
      $tail = ($out -split "`n" | Where-Object { $_.Trim() } | Select-Object -Last 2) -join ' | '
      Add-Result "test-$s" $false $tail
    }
  }

  if ($suiteOk -eq $runSuites.Count) {
    Add-Result 'tests' $true "$suiteOk/$($runSuites.Count) 套通过（$assertPass/$assertTotal 断言）"
  } else {
    Add-Result 'tests' $false "$suiteOk/$($runSuites.Count) 套通过（$assertPass/$assertTotal 断言）"
  }
}

# ---------------- 汇总（只打印这一块） ----------------
$sw.Stop()
$allOk = ($results | Where-Object { -not $_.Ok }).Count -eq 0

Write-Host ''
Write-Host ('=' * 58)
Write-Host (" 验证结果 " + $(if ($allOk) { '✅ 全部通过' } else { '❌ 有失败项' }) + "   用时 $([Math]::Round($sw.Elapsed.TotalSeconds, 1))s")
Write-Host ('=' * 58)
foreach ($r in $results) {
  $mark = if ($r.Ok) { '✓' } else { '✗' }
  Write-Host ("  {0} {1,-14} {2}" -f $mark, $r.Name, $r.Info)
}
if ($failDetail.Count -gt 0) {
  Write-Host ''
  Write-Host (' --- 失败明细（最多 ' + $FailLines + ' 行） ---')
  $failDetail | Select-Object -First $FailLines | ForEach-Object { Write-Host $_ }
}
Write-Host ('-' * 58)
Write-Host " 完整日志：$logFile"

# 日志落盘（只保留本次）
Set-Content -Path $logFile -Value ($log -join "`n") -Encoding UTF8

exit $(if ($allOk) { 0 } else { 1 })
