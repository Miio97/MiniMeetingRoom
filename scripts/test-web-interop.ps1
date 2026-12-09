. (Join-Path $PSScriptRoot 'common.ps1')
Push-Location -LiteralPath $projectRoot
try {
    & (Join-Path $PSScriptRoot 'build-video-engine.ps1')
    if ($LASTEXITCODE -ne 0) { throw 'Build the Pion SFU before running interop.' }
    Push-Location -LiteralPath (Join-Path $projectRoot 'web_client')
    try {
        & flutter build web --release --no-web-resources-cdn --target=test/browser/interop_app.dart --output=build/interop
        if ($LASTEXITCODE -ne 0) { throw 'Build the Flutter interoperability app first.' }
    } finally { Pop-Location }
    Write-Host 'Open the MMR_WEB_INTEROP_OPEN URL printed below, then click Kiem chung media within 3 minutes.'
    $maven = Resolve-Maven
    & $maven '-Dtest=server.web.BrowserMediaInteropTest' '-Dmmr.web.interop=true' test
    if ($LASTEXITCODE -ne 0) { throw 'Browser/JavaFX media interop failed.' }
} finally { Pop-Location }
