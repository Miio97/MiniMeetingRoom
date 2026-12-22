param(
    [ValidateSet('Server', 'Client', 'Certificate')][string]$Role = 'Server',
    [string]$SettingsPath = 'config/lan.properties',
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')

function Read-LanProperties([string]$Path) {
    $values = @{}
    foreach ($line in [IO.File]::ReadAllLines($Path)) {
        if ($line -match '^\s*([^#!\s][^=]*?)\s*=\s*(.*)$') {
            $values[$Matches[1].Trim()] = $Matches[2].Trim()
        }
    }
    return $values
}

$settingsFile = if ([IO.Path]::IsPathRooted($SettingsPath)) {
    $SettingsPath
} else { Join-Path $projectRoot $SettingsPath }
if (-not (Test-Path -LiteralPath $settingsFile)) {
    if ($SettingsPath -ne 'config/lan.properties') { throw 'LAN settings file does not exist.' }
    New-Item -ItemType Directory -Path (Split-Path -Parent $settingsFile) -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'lan.properties.example') -Destination $settingsFile
}
$settings = Read-LanProperties $settingsFile
$serverIp = [System.Net.IPAddress]::None
if (-not [System.Net.IPAddress]::TryParse($settings['lan.host'], [ref]$serverIp) -or
        $serverIp.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork -or
        [System.Net.IPAddress]::IsLoopback($serverIp) -or $serverIp.Equals([System.Net.IPAddress]::Any)) {
    throw 'lan.host must be the server LAN IPv4 address.'
}
$bindIp = [System.Net.IPAddress]::None
if (-not [System.Net.IPAddress]::TryParse($settings['lan.bind'], [ref]$bindIp) -or
        $bindIp.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork) {
    throw 'lan.bind must be an IPv4 address (or 0.0.0.0).'
}
$used = @{}
foreach ($key in @('auth.port','signaling.port','file.transfer.port','web.port','web.ws.port',
        'media.control.port','media.port.min','media.port.max')) {
    $number = 0
    if (-not [int]::TryParse($settings[$key], [ref]$number) -or $number -lt 1 -or $number -gt 65535) {
        throw "Invalid port setting: $key"
    }
    $settings[$key] = $number
    if ($key -notlike 'media.port.*') {
        if ($used.ContainsKey($number)) { throw "TCP port reused by $key and $($used[$number])." }
        $used[$number] = $key
    }
}
if ($settings['media.port.max'] -le $settings['media.port.min']) { throw 'Invalid media UDP range.' }

if ($Role -eq 'Server') {
    $localIPv4 = @([System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces() |
        Where-Object { $_.OperationalStatus -eq [System.Net.NetworkInformation.OperationalStatus]::Up } |
        ForEach-Object { $_.GetIPProperties().UnicastAddresses } |
        Where-Object { $_.Address.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork } |
        ForEach-Object { $_.Address.ToString() })
    foreach ($key in @('lan.host','lan.bind')) {
        if ($key -eq 'lan.bind' -and $bindIp.Equals([System.Net.IPAddress]::Any)) { continue }
        if ($localIPv4 -notcontains $settings[$key]) {
            throw "$key=$($settings[$key]) is not an active IP on this server. Run ipconfig, update lan.host and lan.bind in $settingsFile, and generate a certificate for the new IP. Active IPv4: $($localIPv4 -join ', ')."
        }
    }
}

$certificateName = 'lan-' + $serverIp.ToString().Replace('.', '-')
$keystore = Join-Path $projectRoot ("config/$certificateName.p12")
$certificate = Join-Path $projectRoot ("config/$certificateName.cer")
$privateSettings = Join-Path $projectRoot ("config/$certificateName.private.properties")

function Ensure-LanCertificate {
    $existing = @(@($keystore, $certificate, $privateSettings) | Where-Object { Test-Path -LiteralPath $_ })
    if ($existing.Count -gt 0 -and $existing.Count -ne 3) {
        throw 'LAN TLS files are incomplete. Existing files were preserved; choose a new LAN IP/prefix or repair the missing files.'
    }
    if ($existing.Count -eq 0) {
        $random = New-Object byte[] 32
        $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        try { $generator.GetBytes($random) } finally { $generator.Dispose() }
        $password = [Convert]::ToBase64String($random)
        $previousPassword = $env:MMR_LAN_TLS_PASSWORD
        $env:MMR_LAN_TLS_PASSWORD = $password
        try {
            $keytool = Resolve-Keytool
            & $keytool -genkeypair -alias minimeeting-lan -keyalg RSA -keysize 3072 -validity 365 `
                -dname "CN=$($serverIp.ToString()), OU=MiniMeeting LAN" `
                -ext "SAN=dns:localhost,ip:127.0.0.1,ip:$($serverIp.ToString())" `
                -ext 'EKU=serverAuth' -ext 'KU=digitalSignature,keyEncipherment' `
                -storetype PKCS12 -keystore $keystore -storepass:env MMR_LAN_TLS_PASSWORD -noprompt
            if ($LASTEXITCODE -ne 0) { throw 'LAN certificate generation failed.' }
            [IO.File]::WriteAllText($privateSettings, "tls.keystorePassword=$password`r`n", [Text.Encoding]::ASCII)
            & $keytool -exportcert -rfc -alias minimeeting-lan -keystore $keystore `
                -storepass:env MMR_LAN_TLS_PASSWORD -file $certificate
            if ($LASTEXITCODE -ne 0) { throw 'LAN public certificate export failed.' }
        } finally {
            $env:MMR_LAN_TLS_PASSWORD = $previousPassword
            $password = $null
        }
    }
    $publicCertificate = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2 $certificate
    try {
        if ($publicCertificate.NotAfter -lt (Get-Date).AddDays(1)) { throw 'LAN certificate is expired or about to expire.' }
        $san = @($publicCertificate.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.17' })
        if ($san.Count -ne 1 -or $san[0].Format($false) -notmatch [regex]::Escape($serverIp.ToString())) {
            throw 'LAN certificate does not contain lan.host in its SAN.'
        }
    } finally { $publicCertificate.Dispose() }
}

if ($Role -ne 'Client') { Ensure-LanCertificate }
elseif (-not (Test-Path -LiteralPath $certificate)) {
    throw "Copy the server public certificate to $certificate. Do not copy the private keystore/password."
}
if ($Role -eq 'Certificate') {
    Write-Host "Public certificate: $certificate"
    Write-Host "Private server keystore: $keystore"
    Write-Host "LAN settings and ports: $settingsFile"
    Write-Host 'Certificate trust stores and firewall settings were not changed.'
    return
}

if ($Role -eq 'Server') {
    # Pion uses loopback even when the client-facing services bind to the LAN IP.
    # Fail before starting Java or touching room state if an older server is running.
    foreach ($key in @('media.control.port','auth.port','signaling.port','file.transfer.port','web.port','web.ws.port')) {
        $address = if ($key -eq 'media.control.port') { [System.Net.IPAddress]::Loopback } else { $bindIp }
        $listener = New-Object System.Net.Sockets.TcpListener ($address, $settings[$key])
        $listener.Server.ExclusiveAddressUse = $true
        try {
            $listener.Start()
        } catch [System.Net.Sockets.SocketException] {
            if ($_.Exception.SocketErrorCode -eq [System.Net.Sockets.SocketError]::AddressAlreadyInUse) {
                throw "Port $($address):$($settings[$key]) ($key) is already in use. Stop the existing MiniMeeting backend/SFU before starting another server."
            }
            throw
        } finally { $listener.Stop() }
    }
}

$runtime = @{}
if ($Role -eq 'Server') {
    $privateValues = Read-LanProperties $privateSettings
    $tlsPassword = $privateValues['tls.keystorePassword']
    if (-not $tlsPassword) { throw 'Missing LAN keystore password in the server-only private settings.' }
    $runtime = @{
        MMR_WEB_ENABLED = 'true'
        MMR_AUTH_BIND = $settings['lan.bind']
        MMR_SIGNALING_BIND = $settings['lan.bind']
        MMR_FILE_TRANSFER_BIND = $settings['lan.bind']
        MMR_WEB_BIND = $settings['lan.bind']
        MMR_AUTH_PORT = $settings['auth.port'].ToString()
        MMR_SIGNALING_PORT = $settings['signaling.port'].ToString()
        MMR_FILE_TRANSFER_PORT = $settings['file.transfer.port'].ToString()
        MMR_WEB_PORT = $settings['web.port'].ToString()
        MMR_WEB_WS_PORT = $settings['web.ws.port'].ToString()
        MMR_MEDIA_CONTROL_PORT = $settings['media.control.port'].ToString()
        MMR_MEDIA_PORT_MIN = $settings['media.port.min'].ToString()
        MMR_MEDIA_PORT_MAX = $settings['media.port.max'].ToString()
        MMR_AUTH_KEYSTORE = $keystore
        MMR_AUTH_KEYSTORE_PASSWORD = $tlsPassword
        MMR_WEB_KEYSTORE = $keystore
        MMR_WEB_KEYSTORE_PASSWORD = $tlsPassword
        MMR_WEB_ORIGINS = "https://$($serverIp):$($settings['web.port']),https://localhost:$($settings['web.port']),http://localhost:8080"
        MMR_WEB_SIGNALING_URL = "wss://$($serverIp):$($settings['web.ws.port'])/signaling"
    }
} else {
    $runtime = @{
        MMR_WEB_PORT = $settings['web.port'].ToString()
        MMR_AUTH_HOST = $serverIp.ToString()
        MMR_SIGNALING_HOST = $serverIp.ToString()
        MMR_FILE_HOST = $serverIp.ToString()
        MMR_AUTH_PORT = $settings['auth.port'].ToString()
        MMR_SIGNALING_PORT = $settings['signaling.port'].ToString()
        MMR_FILE_PORT = $settings['file.transfer.port'].ToString()
        MMR_AUTH_CERTIFICATE = $certificate
    }
}
$previous = @{}
Push-Location -LiteralPath $projectRoot
try {
    foreach ($key in $runtime.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $runtime[$key], 'Process')
    }
    $jar = Join-Path $projectRoot 'target/MiniMeetingRoom-1.0-SNAPSHOT.jar'
    $needsBuild = -not $SkipBuild -or -not (Test-Path -LiteralPath $jar)
    if (-not $needsBuild) {
        # Start/Restart normally passes -SkipBuild. Reuse the JAR only while it
        # still contains the current Java sources, styles and other resources.
        $builtAt = (Get-Item -LiteralPath $jar).LastWriteTimeUtc
        $buildInputs = @((Get-Item -LiteralPath (Join-Path $projectRoot 'pom.xml')))
        $buildInputs += @(Get-ChildItem -LiteralPath (Join-Path $projectRoot 'src/main') -Recurse -File)
        $needsBuild = @($buildInputs | Where-Object { $_.LastWriteTimeUtc -gt $builtAt }).Count -gt 0
        if ($needsBuild) { Write-Host 'Source files or styles changed. Rebuilding the application before launch.' }
    }
    # copy-dependencies leaves obsolete versions in its output directory. Copy only
    # Maven's resolved runtime classpath, including the matching WebRTC native JAR.
    $pomHash = (Get-FileHash -LiteralPath (Join-Path $projectRoot 'pom.xml') -Algorithm SHA256).Hash
    $classpathFile = Join-Path $projectRoot "target/lan-$pomHash.classpath"
    $dependencies = @()
    if (-not $needsBuild -and (Test-Path -LiteralPath $classpathFile -PathType Leaf)) {
        $dependencies = @([IO.File]::ReadAllText($classpathFile).Trim().Split([IO.Path]::PathSeparator))
    }
    if ($needsBuild -or $dependencies.Count -eq 0 -or
            @($dependencies | Where-Object { -not [IO.File]::Exists($_) }).Count -gt 0) {
        $maven = Resolve-Maven
        $goals = @()
        if ($needsBuild) { $goals += 'package' }
        & $maven -q '-DskipTests' @goals dependency:build-classpath '-DincludeScope=runtime' "-Dmdep.outputFile=$classpathFile" '-Dmdep.regenerateFile=true'
        if ($LASTEXITCODE -ne 0) { throw 'Java build or runtime dependency resolution failed.' }
        $dependencies = @([IO.File]::ReadAllText($classpathFile).Trim().Split([IO.Path]::PathSeparator))
    }
    # Maven/IDE builds replace target artifacts. A live JVM must not lazily load
    # classes from a JAR that another build can rewrite underneath it.
    $runRoot = Join-Path $projectRoot ('.runtime/lan-' + $Role.ToLowerInvariant() + '-' + [guid]::NewGuid().ToString('N'))
    $runLibraries = Join-Path $runRoot 'lib'
    New-Item -ItemType Directory -Path $runLibraries -Force | Out-Null
    Copy-Item -LiteralPath $jar -Destination $runRoot
    foreach ($dependency in $dependencies) {
        Copy-Item -LiteralPath $dependency -Destination $runLibraries
    }
    $jar = Join-Path $runRoot 'MiniMeetingRoom-1.0-SNAPSHOT.jar'
    $libraries = $runLibraries
    $java = (Get-Command java.exe -ErrorAction Stop).Source
    $classpath = $jar + ';' + (Join-Path $libraries '*')
    if ($Role -eq 'Server') {
        Write-Host "MiniMeeting LAN: https://$($serverIp):$($settings['web.port'])"
        & $java -cp $classpath server.Main
    } else {
        $fx = Join-Path $runRoot 'javafx'
        New-Item -ItemType Directory -Path $fx -Force | Out-Null
        Get-ChildItem $libraries -Filter 'javafx-*-win.jar' | Copy-Item -Destination $fx
        & $java --module-path $fx --add-modules javafx.controls,javafx.web -cp $classpath client.Main
    }
    if ($LASTEXITCODE -ne 0) { throw "$Role exited with an error." }
} finally {
    foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
    $tlsPassword = $null
    Pop-Location
}
