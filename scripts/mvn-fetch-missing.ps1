# ===================================================================
#  资产处置平台 · Maven 缺失依赖补全脚本
#  用途：本机处于受限网络环境（curl / Java 的 TLS 被拦截，但 PowerShell 可用），
#        当 Maven 在线构建因缺少构件失败时，运行本脚本自动补全这些构件，
#        之后再执行 Maven 离线构建即可。
#
#  用法：
#     pwsh -NoProfile -ExecutionPolicy Bypass -File scripts\mvn-fetch-missing.ps1
#     或在本会话中：& 'G:\资产管理网\scripts\mvn-fetch-missing.ps1'
# ===================================================================

param(
    # 仓库地址，国内网络可换成 https://maven.aliyun.com/repository/public
    [string]$RepoUrl = 'https://repo.maven.apache.org/maven2',
    # Maven 本地仓库
    [string]$LocalRepo = (Join-Path $env:USERPROFILE '.m2\repository'),
    # Maven 安装目录（优先从 IDEA 内置 Maven 中复制构件，比下载快）
    [string]$IdeaMavenDir = 'C:\Program Files\JetBrains\IntelliJ IDEA 2026.1.3\plugins\maven\lib'
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

# ---------- 待补全的构件清单（groupPath, artifactId, version） ----------
# groupPath 是 groupId 的点号转斜杠形式，例如 org/apache/maven
$artifacts = @(
    @{ g = 'org/apache/maven/shared'; a = 'file-management';         v = '3.1.0' },
    @{ g = 'org/apache/maven';        a = 'maven-archiver';          v = '3.6.0' },
    @{ g = 'org/apache/maven/surefire'; a = 'maven-surefire-common'; v = '3.1.2' },
    @{ g = 'org/apache/maven/surefire'; a = 'surefire-api';          v = '3.1.2' },
    @{ g = 'org/apache/maven/surefire'; a = 'surefire-booter';       v = '3.1.2' },
    @{ g = 'org/apache/maven/surefire'; a = 'surefire-logger-api';   v = '3.1.2' },
    @{ g = 'org/apache/maven/surefire'; a = 'surefire-extensions-api'; v = '3.1.2' },
    @{ g = 'org/apache/maven/surefire'; a = 'surefire-extensions-spi'; v = '3.1.2' },
    @{ g = 'org/apache/maven/surefire'; a = 'surefire-shared-utils'; v = '3.1.2' },
    @{ g = 'org/apache/maven/surefire'; a = 'surefire-junit-platform'; v = '3.1.2' }
)

function Copy-FromIdeaMaven {
    param([string]$Artifact, [string]$Version, [string]$TargetDir)

    if (-not (Test-Path $IdeaMavenDir)) { return $false }
    # IDEA 内置 Maven 的构件命名形如 maven-archiver-3.6.0.jar，且不带版本子目录
    $candidates = Get-ChildItem $IdeaMavenDir -Recurse -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -like "$Artifact-$Version.*" }
    if (-not $candidates) { return $false }

    foreach ($c in $candidates) {
        Copy-Item $c.FullName (Join-Path $TargetDir $c.Name) -Force
    }
    return $true
}

$downloaded = 0
$copied = 0
$skipped = 0
$failed = @()

foreach ($item in $artifacts) {
    $relDir = ($item.g -replace '/', '\') + "\$($item.a)\$($item.v)"
    $targetDir = Join-Path $LocalRepo $relDir
    $jarPath = Join-Path $targetDir "$($item.a)-$($item.v).jar"
    $pomPath = Join-Path $targetDir "$($item.a)-$($item.v).pom"

    if ((Test-Path $jarPath) -and (Test-Path $pomPath)) {
        Write-Host "[跳过] 已存在  $($item.a):$($item.v)" -ForegroundColor DarkGray
        $skipped++
        continue
    }

    New-Item -ItemType Directory -Path $targetDir -Force | Out-Null

    # 1) 先尝试从 IDEA 内置 Maven 复制
    if (Copy-FromIdeaMaven -Artifact $item.a -Version $item.v -TargetDir $targetDir) {
        if ((-not (Test-Path $pomPath)) -and (Test-Path (Join-Path $targetDir "$($item.a)-$($item.v).pom"))) {
            Write-Host "[复制] $($item.a):$($item.v)  ← IDEA 内置 Maven" -ForegroundColor Cyan
            $copied++
            continue
        }
    }

    # 2) 从远程仓库下载 jar 与 pom
    $ok = $true
    foreach ($ext in @('jar', 'pom')) {
        $file = "$($item.a)-$($item.v).$ext"
        $dest = Join-Path $targetDir $file
        if (Test-Path $dest) { continue }
        $url = "$RepoUrl/$($item.g)/$($item.a)/$($item.v)/$file"
        try {
            Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $dest -TimeoutSec 60
        } catch {
            Write-Host "[失败] $file  ← $url" -ForegroundColor Red
            $failed += "$($item.a):$($item.v).$ext"
            $ok = $false
        }
    }
    if ($ok) {
        Write-Host "[下载] $($item.a):$($item.v)" -ForegroundColor Green
        $downloaded++
    }
}

Write-Host ''
Write-Host "==================== 补全结果 ===================="
Write-Host "  复制: $copied    下载: $downloaded    已存在: $skipped    失败: $($failed.Count)"
if ($failed.Count -gt 0) {
    Write-Host "  失败清单:" -ForegroundColor Red
    $failed | ForEach-Object { Write-Host "    - $_" -ForegroundColor Red }
    exit 1
}
Write-Host '  全部构件就绪，现在可以执行离线构建：'
Write-Host '  mvn.cmd -s G:\资产管理网\.mvn\settings.xml -o -B clean package'
exit 0
