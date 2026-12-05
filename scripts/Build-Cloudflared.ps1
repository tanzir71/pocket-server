param(
    [string]$GoExecutable = "$PSScriptRoot\..\build\toolchains\go1.27.0\go\bin\go.exe",
    [string]$SourceDirectory = "$PSScriptRoot\..\build\cloudflared-source"
)

$ErrorActionPreference = 'Stop'
$repositoryRoot = (Resolve-Path "$PSScriptRoot\..").Path
$expectedCommit = 'fe70e951a3c52d92abf9f6c4248e32937b2f42fc'
$version = '2026.8.3-pocketserver.1'

if (-not (Test-Path -LiteralPath $GoExecutable -PathType Leaf)) {
    throw "Go 1.27.0 was not found at $GoExecutable. Pass -GoExecutable with a Go 1.26+ executable."
}
if (-not (Test-Path -LiteralPath "$SourceDirectory\.git" -PathType Container)) {
    throw "Clone cloudflare/cloudflared tag 2026.8.3 into $SourceDirectory first."
}

$actualCommit = (& git -C $SourceDirectory rev-parse HEAD).Trim()
if ($actualCommit -ne $expectedCommit) {
    throw "Expected cloudflared commit $expectedCommit but found $actualCommit."
}

$adapterSource = Join-Path $repositoryRoot 'cloudflared-android\pocket_android_dns.go'
$adapterTarget = Join-Path $SourceDirectory 'cmd\cloudflared\pocket_android_dns.go'
Copy-Item -LiteralPath $adapterSource -Destination $adapterTarget -Force

$targets = @(
    @{ Abi = 'arm64-v8a'; Arch = 'arm64'; Arm = '' },
    @{ Abi = 'armeabi-v7a'; Arch = 'arm'; Arm = '7' },
    @{ Abi = 'x86'; Arch = '386'; Arm = '' },
    @{ Abi = 'x86_64'; Arch = 'amd64'; Arm = '' }
)

$previousGoos = $env:GOOS
$previousGoarch = $env:GOARCH
$previousCgo = $env:CGO_ENABLED
$previousGoarm = $env:GOARM

Push-Location $SourceDirectory
try {
    $env:GOOS = 'linux'
    $env:CGO_ENABLED = '0'
    foreach ($target in $targets) {
        $env:GOARCH = $target.Arch
        $env:GOARM = $target.Arm
        $outputDirectory = Join-Path $repositoryRoot "app\src\main\jniLibs\$($target.Abi)"
        New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
        $outputFile = Join-Path $outputDirectory 'libcloudflared.so'
        & $GoExecutable build -mod=vendor -trimpath `
            -ldflags "-s -w -X main.Version=$version -X main.BuildType=release" `
            -o $outputFile ./cmd/cloudflared
        if ($LASTEXITCODE -ne 0) {
            throw "cloudflared build failed for $($target.Abi)."
        }
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $outputFile).Hash.ToLowerInvariant()
        Write-Host "$($target.Abi) $hash"
    }
} finally {
    $env:GOOS = $previousGoos
    $env:GOARCH = $previousGoarch
    $env:CGO_ENABLED = $previousCgo
    $env:GOARM = $previousGoarm
    Pop-Location
}
