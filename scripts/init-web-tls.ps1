param([string]$Password = 'changeit-web-local-only')
. (Join-Path $PSScriptRoot 'common.ps1')
$keystore = Join-Path $projectRoot 'config/web-dev.p12'
$certificate = Join-Path $projectRoot 'config/web-dev.cer'
$keytool = Resolve-Keytool
New-Item -ItemType Directory -Path (Join-Path $projectRoot 'config') -Force | Out-Null
if (-not (Test-Path -LiteralPath $keystore)) {
    & $keytool -genkeypair -alias web-local -keyalg RSA -keysize 2048 -validity 365 `
        -dname 'CN=localhost' -ext 'SAN=dns:localhost,ip:127.0.0.1' -ext 'EKU=serverAuth' `
        -storetype PKCS12 -keystore $keystore -storepass $Password -noprompt
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create the new web-only development keystore.' }
}
if (-not (Test-Path -LiteralPath $certificate)) {
    & $keytool -exportcert -rfc -alias web-local -keystore $keystore -storepass $Password -file $certificate
    if ($LASTEXITCODE -ne 0) { throw 'Cannot export the web-only public development certificate.' }
}
Write-Host 'Web TLS files are ready. Existing auth/client TLS files were preserved.'
Write-Host 'For local browser trust, explicitly import config/web-dev.cer into the current-user trusted certificate store.'
