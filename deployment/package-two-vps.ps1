# Package the prepared web and backend builds. The Linux hosts build their own images.
$ErrorActionPreference = 'Stop'
Push-Location "$PSScriptRoot/.."
try {
    $common = @('.dockerignore', 'deployment/HAI-VPS.md')
    $sql = Get-ChildItem -Path 'scripts/01[0-9]-*.sql' -File | Sort-Object Name
    if ($sql.Count -ne 12) { throw 'Review the migration list for the two-VPS guide.' }
    $backend = $common + @(
        'deployment/backend/Dockerfile', 'deployment/backend/.env.example',
        'deployment/backend/compose.yaml', 'deployment/backend/compose.two-vps.yaml',
        'deployment/backend/empty-database.sql', 'deployment/backend/server.properties.example',
        'deployment/stun-turn/turnserver.conf.example',
        'target/backend/backend.jar', 'web_client/build/web'
    ) + @($sql | ForEach-Object { "scripts/$($_.Name)" }) +
        @(Get-ChildItem target/backend/lib/*.jar | ForEach-Object { "target/backend/lib/$($_.Name)" })
    $media = $common + @(
        'deployment/sfu/Dockerfile', 'deployment/monitor/Dockerfile',
        'deployment/sfu-01/compose.yaml', 'deployment/sfu-01/.env.example',
        'media/video/go.mod', 'media/video/go.sum'
    ) + @(Get-ChildItem media/video/*.go -Exclude '*_test.go' | ForEach-Object { "media/video/$($_.Name)" }) +
        @(Get-ChildItem target/backend/lib/gson-*.jar | ForEach-Object { "target/backend/lib/$($_.Name)" }) +
        @(Get-ChildItem target/backend/classes/server/admin/HostMonitor*.class |
            ForEach-Object { "target/backend/classes/server/admin/$($_.Name)" })
    foreach ($required in 'web_client/build/web/main.dart.js', 'web_client/build/web/file_worker.js',
            'web_client/build/web/assistant-assets/vosk.js', 'web_client/build/web/assistant-assets/model.tar.gz',
            'web_client/build/web/scan-assets/reader.js', 'web_client/build/web/effects/models/vision_bundle.mjs',
            'target/backend/classes/server/admin/HostMonitor.class', 'target/backend/lib/gson-*.jar',
            'target/backend/lib/mysql-connector-j-*.jar', 'media/video/*.go') {
        if (!(Test-Path -Path $required -PathType Leaf)) { throw "Missing build input: $required" }
    }
    $bundles = [ordered]@{'mmr-vps1.tar.gz' = $backend; 'mmr-vps2.tar.gz' = $media}
    $sums = foreach ($entry in $bundles.GetEnumerator()) {
        $archive = "target/$($entry.Key)"
        & tar.exe -czf $archive -- @($entry.Value)
        if ($LASTEXITCODE) { throw "Cannot pack $archive" }
        $names = & tar.exe -tzf $archive
        if ($LASTEXITCODE -or ($names -match '(^|/)(\.env|config|storage|state)(/|$)|\.(key|pem|p12|private\.properties)$')) {
            throw "Check archive contents before use: $archive"
        }
        "$((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant())  $($entry.Key)"
    }
    [IO.File]::WriteAllText((Join-Path (Resolve-Path target) 'SHA256SUMS'), ($sums -join "`n") + "`n", [Text.Encoding]::ASCII)
    $sums
} finally {
    Pop-Location
}
