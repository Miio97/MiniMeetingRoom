param([switch]$SkipWebBuild)
. (Join-Path $PSScriptRoot 'common.ps1')
Push-Location -LiteralPath $projectRoot
try {
    $tlsInitializer = Join-Path $PSScriptRoot 'init-local-tls.ps1'
    if (Test-Path -LiteralPath $tlsInitializer -PathType Leaf) {
        & $tlsInitializer
    }
    & (Join-Path $PSScriptRoot 'init-go-toolchain.ps1')
    & (Join-Path $PSScriptRoot 'start-web-meeting-server.ps1') -SkipWebBuild:$SkipWebBuild
} finally { Pop-Location }
