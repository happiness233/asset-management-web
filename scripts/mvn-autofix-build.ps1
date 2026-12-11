# ===================================================================
#  资产处置平台 · Maven 离线构建自动补全
#  用途：本机处于受限网络环境（curl / Java 的 TLS 被拦截，但 PowerShell 可用）。
#        本脚本反复执行「离线构建 → 解析缺失构件 → 下载补全」，直到构建成功。
#
#  用法：
#     powershell -NoProfile -ExecutionPolicy Bypass -File scripts\mvn-autofix-build.ps1
#     可选参数 -MaxRounds 10   -Goal "clean package"
# ===================================================================

param(
    [int]$MaxRounds = 12,
    [string]$Goal = 'clean package',
    [string]$RepoUrl = 'https://repo.maven.apache.org/maven2',
    [string]$MvnCmd = 'C:\Users\yl\.m2\wrapper\dists\apache-maven-3.9.9-bin\4nf9hui3q3djbarqar9g711ggc\apache-maven-3.9.9\bin\mvn.cmd',
    [string]$Settings = 'G:\资产管理网\.mvn\settings.xml',
    [string]$ProjectDir = 'G:\资产管理网\backend',
    [string]$LogFile = 'G:\资产管理网\.tmp-build.log'
)

$ProgressPreference = 'SilentlyContinue'
$localRepo = Join-Path $env:USERPROFILE '.m2\repository'

function Invoke-MavenBuild {
    $args = @('-s', $Settings, '-o', '-B') + ($Goal -split ' ')
    Push-Location $ProjectDir
    try {
        & $MvnCmd @args *> $LogFile
        return $LASTEXITCODE
    } finally {
        Pop-Location
    }
}

function Get-MissingArtifacts {
    param([string]$Log)
    # 匹配：the artifact org.apache.maven.shared:maven-common-artifact-filters:jar:3.1.1 has not been downloaded
    $pattern = 'the artifact ([^:\s]+):([^:\s]+):(jar|pom):([0-9][^:\s]*) has not been downloaded'
    $result = @{}
    foreach ($m in [regex]::Matches($Log, $pattern)) {
        $g = $m.Groups[1].Value
        $a = $m.Groups[2].Value
        $v = $m.Groups[4].Value
        $key = "$g|$a|$v"
        if (-not $result.ContainsKey($key)) {
            $result[$key] = @{ g = $g; a = $a; v = $v }
        }
    }
    return $result.Values
}

function Get-MissingPlugins {
    param([string]$Log)
    # 匹配：Plugin org.apache.maven.plugins:maven-jar-plugin:3.3.0 or one of its dependencies could not be resolved
    $pattern = 'Plugin ([^:\s]+):([^:\s]+):([0-9][^:\s]*) or one of its dependencies could not be resolved'
    $result = @{}
    foreach ($m in [regex]::Matches($Log, $pattern)) {
        $key = "$($m.Groups[1].Value)|$($m.Groups[2].Value)|$($m.Groups[3].Value)"
        if (-not $result.ContainsKey($key)) {
            $result[$key] = @{ g = $m.Groups[1].Value; a = $m.Groups[2].Value; v = $m.Groups[3].Value }
        }
    }
    return $result.Values
}

function Save-Artifact {
    param([string]$GroupId, [string]$ArtifactId, [string]$Version)

    $groupPath = $GroupId -replace '\.', '/'
    $relDir = (($groupPath -replace '/', '\')) + "\$ArtifactId\$Version"
    $dir = Join-Path $localRepo $relDir
    New-Item -ItemType Directory -Path $dir -Force | Out-Null

    foreach ($ext in @('pom', 'jar')) {
        $file = "$ArtifactId-$Version.$ext"
        $dest = Join-Path $dir $file
        if (Test-Path $dest) { continue }
        # pom 必须成功；jar 允许 404（部分构件如 BOM 只有 pom）
        $url = "$RepoUrl/$groupPath/$ArtifactId/$Version/$file"
        try {
            Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $dest -TimeoutSec 60
            Write-Host "    [下载] $file" -ForegroundColor Green
        } catch {
            if ($ext -eq 'pom') {
                Write-Host "    [失败] $file  ($url)" -ForegroundColor Red
                Remove-Item $dest -Force -ErrorAction SilentlyContinue
                return $false
            } else {
                Write-Host "    [无jar] $file（可能是 BOM/pom 类型构件）" -ForegroundColor DarkYellow
            }
        }
    }
    return $true
}

# 递归补全某个 POM 的父 POM（Apache 系构件普遍存在多层父 POM）
function Save-PomParents {
    param([string]$GroupId, [string]$ArtifactId, [string]$Version)
    return Save-PomParentsInner -GroupId $GroupId -ArtifactId $ArtifactId -Version $Version -Depth 0
}

function Save-PomParentsInner {
    param([string]$GroupId, [string]$ArtifactId, [string]$Version, [int]$Depth)

    if ($Depth -gt 6) { return }

    $groupPath = $GroupId -replace '\.', '/'
    $pomPath = Join-Path $localRepo ((($groupPath -replace '/', '\')) + "\$ArtifactId\$Version\$ArtifactId-$Version.pom")
    if (-not (Test-Path $pomPath)) { return }

    $content = Get-Content $pomPath -Raw -Encoding UTF8
    # 只取第一个 <parent> 段，避免误匹配 dependencyManagement 中的内容
    $m = [regex]::Match($content, '(?s)<parent>(.*?)</parent>')
    if (-not $m.Success) { return }

    $seg = $m.Groups[1].Value
    $pg = [regex]::Match($seg, '<groupId>\s*([^<\s]+)\s*</groupId>').Groups[1].Value
    $pa = [regex]::Match($seg, '<artifactId>\s*([^<\s]+)\s*</artifactId>').Groups[1].Value
    $pv = [regex]::Match($seg, '<version>\s*([^<\s]+)\s*</version>').Groups[1].Value
    if (-not $pg -or -not $pa -or -not $pv) { return }

    $pGroupPath = $pg -replace '\.', '/'
    $parentPom = Join-Path $localRepo ((($pGroupPath -replace '/', '\')) + "\$pa\$pv\$pa-$pv.pom")
    if (Test-Path $parentPom) {
        Save-PomParentsInner -GroupId $pg -ArtifactId $pa -Version $pv -Depth ($Depth + 1)
        return
    }

    Write-Host "    [父POM] $pg`:$pa`:$pv" -ForegroundColor Magenta
    $pDir = Split-Path $parentPom -Parent
    New-Item -ItemType Directory -Path $pDir -Force | Out-Null
    $url = "$RepoUrl/$pGroupPath/$pa/$pv/$pa-$pv.pom"
    try {
        Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $parentPom -TimeoutSec 60
        Write-Host "      [下载] $pa-$pv.pom" -ForegroundColor Green
        Save-PomParentsInner -GroupId $pg -ArtifactId $pa -Version $pv -Depth ($Depth + 1)
    } catch {
        Write-Host "      [失败] $url" -ForegroundColor Red
    }
}

# 解析「Failed to read artifact descriptor for g:a:jar:v」类错误
function Get-DescriptorFailures {
    param([string]$Log)
    $pattern = 'Failed to read artifact descriptor for ([^:\s]+):([^:\s]+):(?:jar|pom):([0-9][^:\s]*)'
    $result = @{}
    foreach ($m in [regex]::Matches($Log, $pattern)) {
        $key = "$($m.Groups[1].Value)|$($m.Groups[2].Value)|$($m.Groups[3].Value)"
        if (-not $result.ContainsKey($key)) {
            $result[$key] = @{ g = $m.Groups[1].Value; a = $m.Groups[2].Value; v = $m.Groups[3].Value }
        }
    }
    return $result.Values
}

Write-Host "==================== 离线构建自动补全 ====================" -ForegroundColor Cyan
Write-Host "项目: $ProjectDir"
Write-Host "目标: $Goal"
Write-Host ''

for ($round = 1; $round -le $MaxRounds; $round++) {
    Write-Host "---------- 第 $round 轮：执行离线构建 ----------" -ForegroundColor Cyan
    $code = Invoke-MavenBuild
    $log = Get-Content $LogFile -Raw -Encoding UTF8

    if ($code -eq 0) {
        Write-Host ''
        Write-Host "构建成功（第 $round 轮）" -ForegroundColor Green
        Get-Content $LogFile | Select-String -Pattern 'BUILD SUCCESS|Building jar|Tests run:' | ForEach-Object { Write-Host "  $_" }
        exit 0
    }

    $missing = @()
    $missing += Get-MissingArtifacts -Log $log
    $missing += Get-MissingPlugins -Log $log
    $missing += Get-DescriptorFailures -Log $log

    # 去重（同一构件可能被多种错误形式提及）
    $seen = @{}
    $unique = @()
    foreach ($it in $missing) {
        $k = "$($it.g)|$($it.a)|$($it.v)"
        if (-not $seen.ContainsKey($k)) { $seen[$k] = $true; $unique += $it }
    }
    $missing = $unique

    if ($missing.Count -eq 0) {
        Write-Host ''
        Write-Host '构建失败，但不是缺构件导致的（可能是代码/配置错误）。最后 20 行日志：' -ForegroundColor Red
        Get-Content $LogFile | Select-Object -Last 20
        exit 1
    }

    Write-Host "  发现 $($missing.Count) 个缺失构件，开始补全：" -ForegroundColor Yellow
    foreach ($item in $missing) {
        Write-Host "  - $($item.g):$($item.a):$($item.v)"
        Save-Artifact -GroupId $item.g -ArtifactId $item.a -Version $item.v | Out-Null
        # 同时递归补全其父 POM 链（Apache 系构件普遍需要）
        Save-PomParents -GroupId $item.g -ArtifactId $item.a -Version $item.v
    }
    # 清理 Maven 的下载失败标记，否则它会一直拒绝重试
    Get-ChildItem $localRepo -Recurse -Force -Filter '*.lastUpdated' -ErrorAction SilentlyContinue |
        Remove-Item -Force -ErrorAction SilentlyContinue
    Write-Host ''
}

Write-Host "达到最大轮次 $MaxRounds，仍未构建成功。请查看 $LogFile" -ForegroundColor Red
exit 1
