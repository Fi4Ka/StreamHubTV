<#
.SYNOPSIS
    Builds, signs, verifies, and publishes a StreamHub TV release with mandatory SHA256SUMS.txt
    and post-publish live OTA verification.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^v\d+\.\d+\.\d+$')]
    [string]$Tag,

    [Parameter(Mandatory = $true)]
    [string]$NotesFile,

    [string]$Repo = 'Fi4Ka/StreamHubTV',
    [string]$SigningInfoPath = 'D:\Android\keys\streamhub-signing-info.txt',
    [string]$PackDir = 'D:\StreamHubTV_4PDA_Pack',
    [string]$ExpectedCertSha256 = '838feb192690b3c2c95294871b4d77d02a82e6e1d85068323d3d5d14cbcd12cf',
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

if (-not (Test-Path $NotesFile)) {
    throw "Release notes file not found: $NotesFile"
}
if (-not (Test-Path $SigningInfoPath)) {
    throw "Signing info file not found: $SigningInfoPath"
}

$versionNoV = $Tag.TrimStart('v')
$apkName = "StreamHubTV-$Tag-release.apk"
$destApk = Join-Path $PackDir $apkName
$destSums = Join-Path $PackDir 'SHA256SUMS.txt'

if (-not $SkipBuild) {
    $env:JAVA_HOME = 'D:\Android\jdk-17'
    $env:ANDROID_HOME = 'D:\Android'
    $env:REQUIRE_RELEASE_SIGNING = 'true'
    Get-Content $SigningInfoPath | ForEach-Object {
        if ($_ -match '^([^=]+)=(.*)$') {
            Set-Item -Path "Env:$($matches[1].Trim())" -Value $matches[2].Trim()
        }
    }

    Write-Host ">>> Running full verification gate & signed release build for $Tag..." -ForegroundColor Cyan
    & .\gradlew.bat verifyNoGms detekt :core:domain:test testDebugUnitTest :app-tv:lintDebug :app-tv:assembleRelease --no-daemon --no-build-cache
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle build/verification failed with exit code $LASTEXITCODE"
    }

    $builtApk = Join-Path $PSScriptRoot '..\app-tv\build\outputs\apk\release\app-tv-release.apk'
    if (-not (Test-Path $builtApk)) {
        throw "Built release APK not found at $builtApk"
    }
    New-Item -ItemType Directory -Force -Path $PackDir | Out-Null
    Copy-Item -Force $builtApk $destApk
}

if (-not (Test-Path $destApk)) {
    throw "Target release APK not found: $destApk"
}

# 1. Verify permanent signing certificate SHA-256
$apksigner = Get-ChildItem 'D:\Android\build-tools' -Recurse -Filter 'apksigner.bat' |
    Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
$certOutput = (& $apksigner verify --print-certs $destApk 2>$null) | Out-String
if ($certOutput -notmatch $ExpectedCertSha256) {
    throw "APK signing certificate does NOT match permanent release cert ($ExpectedCertSha256)!"
}
Write-Host ">>> APK signing certificate verified: $ExpectedCertSha256" -ForegroundColor Green

# 2. Generate and validate SHA256SUMS.txt (mandatory for GitHubReleaseUpdater OTA)
$apkHash = (Get-FileHash -Path $destApk -Algorithm SHA256).Hash.ToLowerInvariant()
if ($apkHash -notmatch '^[0-9a-f]{64}$') {
    throw "Unexpected SHA-256 format: $apkHash"
}
$sumsContent = "$apkHash  $apkName`n"
[System.IO.File]::WriteAllText($destSums, $sumsContent, [System.Text.UTF8Encoding]::new($false))
Write-Host ">>> Generated SHA256SUMS.txt: $($sumsContent.Trim())" -ForegroundColor Green

# 3. Publish GitHub Release with BOTH APK and SHA256SUMS.txt atomically
Write-Host ">>> Publishing GitHub Release $Tag to $Repo..." -ForegroundColor Cyan
& gh release create $Tag $destApk $destSums --repo $Repo --title "StreamHub TV $Tag" --notes-file $NotesFile
if ($LASTEXITCODE -ne 0) {
    throw "gh release create failed with exit code $LASTEXITCODE"
}

# 4. Mandatory live post-publish OTA verification against GitHub API
Write-Host ">>> Running live OTA post-publish verification..." -ForegroundColor Cyan
Start-Sleep -Seconds 2
$rel = Invoke-RestMethod "https://api.github.com/repos/$Repo/releases/latest" `
    -Headers @{ 'User-Agent' = "StreamHubTV/$versionNoV"; 'Accept' = 'application/vnd.github+json' }

if ($rel.tag_name -ne $Tag) {
    throw "Latest release tag mismatch! Expected $Tag, got $($rel.tag_name)"
}
$remoteApk = $rel.assets | Where-Object { $_.name -eq $apkName } | Select-Object -First 1
$remoteSums = $rel.assets | Where-Object { $_.name -ieq 'SHA256SUMS.txt' } | Select-Object -First 1
if (-not $remoteApk) { throw "Published release is missing $apkName!" }
if (-not $remoteSums) { throw "Published release is missing SHA256SUMS.txt!" }

$tmpSums = Join-Path $env:TEMP "streamhub_verify_${Tag}_SHA256SUMS.txt"
Invoke-WebRequest -Uri $remoteSums.browser_download_url -OutFile $tmpSums -UseBasicParsing
$remoteLine = (Get-Content $tmpSums -Raw).Trim()
Remove-Item -Force $tmpSums -ErrorAction SilentlyContinue
if ($remoteLine -ne "$apkHash  $apkName") {
    throw "Remote SHA256SUMS.txt content mismatch! Got: '$remoteLine'"
}

Write-Host ">>> LIVE OTA VERIFICATION PASSED for $Tag ($apkName + SHA256SUMS.txt)!" -ForegroundColor Green
