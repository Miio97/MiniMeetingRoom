param([switch]$SkipWebBuild)
. (Join-Path $PSScriptRoot 'common.ps1')
$previousWebEnabled = $env:MMR_WEB_ENABLED
$previousWebKeystore = $env:MMR_WEB_KEYSTORE
$previousWebPassword = $env:MMR_WEB_KEYSTORE_PASSWORD
Push-Location -LiteralPath $projectRoot
try {
    if (-not $SkipWebBuild) {
        & java scripts/PrepareScanner.java web
        if ($LASTEXITCODE -ne 0) { throw 'Cannot prepare the offline scanner.' }
        & java scripts/PrepareEffects.java web
        if ($LASTEXITCODE -ne 0) { throw 'Cannot prepare camera effects.' }
        & (Join-Path $PSScriptRoot 'prepare-assistant-voice.ps1') -Target Web
        Push-Location -LiteralPath (Join-Path $projectRoot 'web_client')
        try {
            & flutter pub get
            if ($LASTEXITCODE -ne 0) { throw 'Flutter dependencies failed.' }
            & flutter build web --release --no-web-resources-cdn
            if ($LASTEXITCODE -ne 0) { throw 'Flutter Web build failed.' }
        } finally { Pop-Location }
    } elseif (-not (Test-Path -LiteralPath (Join-Path $projectRoot 'web_client/build/web/index.html') -PathType Leaf)) {
        throw 'Flutter Web build is missing. Run this command without -SkipWebBuild first.'
    }
    if (-not $env:MMR_WEB_KEYSTORE) {
        & (Join-Path $PSScriptRoot 'init-web-tls.ps1')
    }
    $env:MMR_WEB_ENABLED = 'true'
    if (-not $env:MMR_WEB_KEYSTORE) { $env:MMR_WEB_KEYSTORE = 'config/web-dev.p12' }
    if (-not $env:MMR_WEB_KEYSTORE_PASSWORD) { $env:MMR_WEB_KEYSTORE_PASSWORD = 'changeit-web-local-only' }
    $maven = Resolve-Maven
    & $maven -B '-Dexec.mainClass=server.Main' compile exec:java
    if ($LASTEXITCODE -ne 0) { throw 'Web meeting server failed; no database migration was applied.' }
} finally {
    $env:MMR_WEB_ENABLED = $previousWebEnabled
    $env:MMR_WEB_KEYSTORE = $previousWebKeystore
    $env:MMR_WEB_KEYSTORE_PASSWORD = $previousWebPassword
    Pop-Location
}
