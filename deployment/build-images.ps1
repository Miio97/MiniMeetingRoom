param([Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}$')][string]$Version)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/../scripts/common.ps1"
Push-Location "$PSScriptRoot/.."
try {
    & java scripts/PrepareScanner.java web
    if ($LASTEXITCODE) { throw 'Scanner preparation failed' }
    & java scripts/PrepareEffects.java web
    if ($LASTEXITCODE) { throw 'Effects preparation failed' }
    & ./scripts/prepare-assistant-voice.ps1 -Target Web
    Push-Location web_client
    try {
        & flutter build web --release --no-web-resources-cdn
        if ($LASTEXITCODE) { throw 'Flutter web build failed' }
    } finally { Pop-Location }
    foreach ($asset in 'main.dart.js','index.html','meeting_io.js','file_worker.js',
            'assistant.js','assistant-pcm.js','assistant-assets/vosk.js','assistant-assets/model.tar.gz',
            'catchup.js','catchup-pcm.js','screen-scan.js','screen-scan.css','scan-worker.js',
            'scan-assets/vie.traineddata','scan-assets/eng.traineddata','scan-assets/reader.js',
            'scan-assets/zxing_reader.wasm','effects/models/vision_bundle.mjs',
            'effects/models/face_landmarker.task','effects/models/gesture_recognizer.task',
            'effects/models/pose_landmarker_lite.task') {
        $path = "web_client/build/web/$asset"
        if (!(Test-Path -LiteralPath $path -PathType Leaf) -or (Get-Item -LiteralPath $path).Length -eq 0) {
            throw "Missing web asset: $asset"
        }
    }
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
