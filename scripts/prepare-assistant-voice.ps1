# Optional local speech pack. Never run by Maven, Flutter or at application startup.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Desktop','Web','Both')][string]$Target,
    [string]$DesktopDirectory = (Join-Path $env:LOCALAPPDATA 'MiniMeetingRoom\voice-vn-0.4'),
    [string]$WebDirectory = (Join-Path $PSScriptRoot '..\web_client\web\assistant-assets')
)
$ErrorActionPreference = 'Stop'
$tempPack = Join-Path ([IO.Path]::GetTempPath()) ('mmr-voice-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempPack | Out-Null
function Get-VoiceArchive([string]$Url, [string]$Name, [string]$Digest, [string]$Subtree) {
    $archive = Join-Path $tempPack $Name
    Invoke-WebRequest -UseBasicParsing -Uri $Url -OutFile $archive
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath $archive).Hash -ne $Digest) { throw "Invalid SHA256 for $Name" }
    tar.exe -xf $archive -C $tempPack $Subtree
    if ($LASTEXITCODE -ne 0) { throw "Extraction failed for $Name" }
}
function Copy-VoicePack([string]$From, [string]$To) {
    if (Test-Path -LiteralPath $To) { throw "Directory already exists: $To" }
    Copy-Item -LiteralPath $From -Destination $To -Recurse
    Write-Output "Prepared $To"
}
try {
    Get-VoiceArchive 'https://alphacephei.com/vosk/models/vosk-model-small-vn-0.4.zip' 'vn.zip' 'EFE5C8494212110471A79BEFC48C79DA679E5B1FC52A4FFB500222FF86D622E5' 'vosk-model-small-vn-0.4'
    $model = Join-Path $tempPack 'model'
    Rename-Item -LiteralPath (Join-Path $tempPack 'vosk-model-small-vn-0.4') -NewName 'model'
    if ($Target -ne 'Web') {
        Get-VoiceArchive 'https://repo.maven.apache.org/maven2/com/alphacephei/vosk/0.3.45/vosk-0.3.45.jar' 'vosk.jar' '9E38E96E4448A41D889BB254B2F8424945554945C6E77E1CD97A3D8633FAC2BA' 'win32-x86-64'
        $native = Join-Path $tempPack 'win32-x86-64'
        Copy-Item -LiteralPath $model -Destination (Join-Path $native 'model') -Recurse
        Copy-VoicePack $native $DesktopDirectory
    }
    if ($Target -ne 'Desktop') {
        Get-VoiceArchive 'https://registry.npmjs.org/vosk-browser/-/vosk-browser-0.0.8.tgz' 'browser.tgz' 'FD16FC7E64C935D7A79CF07C8F67D84232B6485376A59144AF8A234979A9A4B4' 'package/dist/vosk.js'
        $webPack = Join-Path $tempPack 'package\dist'
        tar.exe -czf (Join-Path $webPack 'model.tar.gz') -C $tempPack model
        if ($LASTEXITCODE -ne 0) { throw 'Model compression failed' }
        Copy-VoicePack $webPack $WebDirectory
    }
} finally {
    $actual = [IO.Path]::GetFullPath($tempPack)
    if ((Split-Path -Parent $actual) -eq [IO.Path]::GetTempPath().TrimEnd('\') -and
            (Split-Path -Leaf $actual) -match '^mmr-voice-[0-9a-f]{32}$') {
        Remove-Item -LiteralPath $actual -Recurse -Force
    }
}
