param([Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}$')][string]$Version)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/../scripts/common.ps1"
Push-Location "$PSScriptRoot/.."
try {
    if (!(Test-Path web_client/build/web/main.dart.js)) { throw 'Build Flutter Web first' }
    & (Resolve-Maven) -Pbackend package
    if ($LASTEXITCODE) { throw 'Backend build failed' }
    foreach ($role in 'backend','monitor','sfu') {
        $tag = "mmr/${role}:$Version"
        docker build --platform linux/amd64 -f "deployment/$role/Dockerfile" -t $tag .
        if ($LASTEXITCODE) { throw "Build failed for $role" }
        docker save --output "target/$role-$Version.tar" $tag
        if ($LASTEXITCODE) { throw "Export failed for $role" }
    }
} finally {
    Pop-Location
}
