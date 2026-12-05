[CmdletBinding()]
param(
    [string]$PublicRepositoryPath = ''
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$propertiesPath = Join-Path $projectRoot 'keystore.properties'
$outputDirectory = Join-Path $projectRoot 'release-output'
$version = '1.1.0'
$versionCode = 2

if (-not (Test-Path -LiteralPath $propertiesPath)) {
    throw 'keystore.properties not found. Pocket Server releases must be signed with the existing key. Never create a new one.'
}

$androidSdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not (Test-Path -LiteralPath $androidSdk)) {
    throw 'Android SDK not found. Set ANDROID_HOME and run again.'
}
$env:ANDROID_HOME = $androidSdk
$env:ANDROID_SDK_ROOT = $androidSdk

Push-Location $projectRoot
try {
    & (Join-Path $projectRoot 'gradlew.bat') ':app:assembleRelease'
    if ($LASTEXITCODE -ne 0) { throw 'Gradle release build failed.' }
} finally {
    Pop-Location
}

$builtApk = Join-Path $projectRoot 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path -LiteralPath $builtApk)) { throw 'Signed APK was not produced.' }

$apksigner = Get-ChildItem (Join-Path $androidSdk 'build-tools') -Recurse -Filter 'apksigner.bat' |
    Sort-Object FullName -Descending |
    Select-Object -First 1 -ExpandProperty FullName
if (-not $apksigner) { throw 'apksigner was not found in the Android SDK.' }

& $apksigner verify --verbose --print-certs $builtApk
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }

New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
$versionedName = "pocket-server-v$version.apk"
$versionedApk = Join-Path $outputDirectory $versionedName
$latestApk = Join-Path $outputDirectory 'pocket-server-latest.apk'
Copy-Item -LiteralPath $builtApk -Destination $versionedApk -Force
Copy-Item -LiteralPath $builtApk -Destination $latestApk -Force

$hash = (Get-FileHash -LiteralPath $versionedApk -Algorithm SHA256).Hash.ToLowerInvariant()
$checksumPath = Join-Path $outputDirectory "$versionedName.sha256"
[System.IO.File]::WriteAllText($checksumPath, "$hash  $versionedName`n")
[System.IO.File]::WriteAllText((Join-Path $outputDirectory 'pocket-server-latest.apk.sha256'), "$hash  pocket-server-latest.apk`n")

$metadata = [ordered]@{
    name = 'Pocket Server'
    version = $version
    versionCode = $versionCode
    packageName = 'io.github.tanzir71.pocketserver'
    minimumAndroid = '7.0'
    sha256 = $hash
    sizeBytes = (Get-Item -LiteralPath $versionedApk).Length
    file = $versionedName
    builtAtUtc = [DateTime]::UtcNow.ToString('o')
}
$metadata | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $outputDirectory 'release.json') -Encoding utf8

if ($PublicRepositoryPath) {
    $resolvedPublicPath = [System.IO.Path]::GetFullPath($PublicRepositoryPath)
    $downloadsPath = Join-Path $resolvedPublicPath 'downloads'
    if (-not (Test-Path -LiteralPath (Join-Path $resolvedPublicPath 'index.html'))) {
        throw "Public repository was not recognized at $resolvedPublicPath"
    }
    New-Item -ItemType Directory -Path $downloadsPath -Force | Out-Null
    Copy-Item -LiteralPath $versionedApk -Destination (Join-Path $downloadsPath $versionedName) -Force
    Copy-Item -LiteralPath $latestApk -Destination (Join-Path $downloadsPath 'pocket-server-latest.apk') -Force
    Copy-Item -LiteralPath $checksumPath -Destination (Join-Path $downloadsPath "$versionedName.sha256") -Force
    Copy-Item -LiteralPath (Join-Path $outputDirectory 'pocket-server-latest.apk.sha256') -Destination (Join-Path $downloadsPath 'pocket-server-latest.apk.sha256') -Force
    Copy-Item -LiteralPath (Join-Path $outputDirectory 'release.json') -Destination (Join-Path $resolvedPublicPath 'release.json') -Force
    Write-Host "Copied public artifacts to $resolvedPublicPath"
}

Write-Host "Release ready: $versionedApk"
Write-Host "SHA-256: $hash"
