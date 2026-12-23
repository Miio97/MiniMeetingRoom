param(
    [string]$JavaHome = 'C:/Program Files/Java/jdk-22',
    [ValidatePattern('^[0-9]{1,6}([.][0-9]{1,6}){2}$')][string]$AppVersion = '1.0.0',
    [switch]$Offline,
    [string]$UpdatePublicKey
)
. (Join-Path $PSScriptRoot 'common.ps1')
$taskJpackage = Join-Path $JavaHome 'bin/jpackage.exe'
if (-not (Test-Path -LiteralPath $taskJpackage)) {
    throw 'JavaHome must point to a full JDK with jpackage.'
}
if (-not $UpdatePublicKey) {
    $bundledKey = Join-Path $projectRoot 'src/main/resources/update-public.der'
    if (Test-Path -LiteralPath $bundledKey -PathType Leaf) { $UpdatePublicKey = $bundledKey }
}
if ($UpdatePublicKey) {
    $UpdatePublicKey = (Resolve-Path -LiteralPath $UpdatePublicKey -ErrorAction Stop).Path
    & (Join-Path $JavaHome 'bin/java.exe') (Join-Path $PSScriptRoot 'SignDesktopUpdate.java') check-public $UpdatePublicKey
    if ($LASTEXITCODE -ne 0) { throw 'Expected an Ed25519 public key in DER format.' }
} else {
    Write-Warning 'Desktop updates will be unavailable. For releases supply -UpdatePublicKey or src/main/resources/update-public.der.'
}

# Reuse the portable build and its explicit public-certificate allowlist.
$taskPortableOutput = $null
& (Join-Path $PSScriptRoot 'package-portable.ps1') -JavaHome $JavaHome -Roles Client -Offline:$Offline |
    Out-String -Stream |
    ForEach-Object {
        if ("$_" -match '^PORTABLE_OUTPUT=(.+)$') { $taskPortableOutput = $Matches[1] }
        $_ | Out-Host
    }
if (-not $taskPortableOutput) { throw 'Portable build did not produce an output directory.' }
$taskPortable = Join-Path $taskPortableOutput 'MiniMeetingRoom-Client-Windows-x64'
$taskInput = Join-Path $taskPortableOutput 'exe-input'
$taskDestination = Join-Path $taskPortableOutput 'exe'
New-Item -ItemType Directory -Path $taskInput | Out-Null
Copy-Item -LiteralPath (Join-Path $taskPortable 'app/MiniMeetingRoom.jar') -Destination $taskInput
if ($UpdatePublicKey) {
    Copy-Item -LiteralPath $UpdatePublicKey -Destination (Join-Path $taskPortableOutput 'update-public.der')
    & (Join-Path $JavaHome 'bin/jar.exe') --update --file (Join-Path $taskInput 'MiniMeetingRoom.jar') -C $taskPortableOutput update-public.der
    if ($LASTEXITCODE -ne 0) { throw 'Cannot bundle the Desktop update key.' }
}
Get-ChildItem -LiteralPath (Join-Path $taskPortable 'lib') -Filter '*.jar' |
    ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination $taskInput }
Copy-Item -LiteralPath (Join-Path $taskPortable 'javafx') -Destination (Join-Path $taskInput 'javafx') -Recurse

# jpackage expands $APPDIR at launch, so Java NIO paths also work when a
# shortcut or another application starts the EXE with a different working directory.
$taskArguments = @(
    '--type', 'app-image', '--name', 'MiniMeetingRoom',
    '--app-version', $AppVersion, '--vendor', 'MiniMeetingRoom',
    '--description', 'Mini Meeting Room Windows client',
    '--input', $taskInput, '--dest', $taskDestination,
    '--main-jar', 'MiniMeetingRoom.jar', '--main-class', 'client.Main',
    '--runtime-image', (Join-Path $taskPortable 'runtime'),
    '--java-options', '--module-path=$APPDIR/javafx',
    '--java-options', '--add-modules=javafx.controls,javafx.web',
    '--java-options', "-Dmmr.app.version=$AppVersion",
    '--java-options', '-Duser.dir=$APPDIR/..'
)
& $taskJpackage @taskArguments
if ($LASTEXITCODE -ne 0) { throw 'EXE packaging failed.' }
$taskImage = Join-Path $taskDestination 'MiniMeetingRoom'
New-Item -ItemType Directory -Path (Join-Path $taskImage 'minimeeting/record') -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $taskPortable 'config') -Destination (Join-Path $taskImage 'config') -Recurse
Copy-Item -LiteralPath (Join-Path $taskPortable 'tools') -Destination (Join-Path $taskImage 'tools') -Recurse
$taskReadme = @'
MINIMEETINGROOM - CLIENT WINDOWS x64
Giai nen TOAN BO ZIP vao thu muc co quyen ghi, sau do mo MiniMeetingRoom.exe.
Khong can cai Java, Maven hoac NetBeans. Khong chay truc tiep trong ZIP.
Giu nguyen app, runtime, config va tools ben canh MiniMeetingRoom.exe.
Ghi hinh can tools/ffmpeg.exe.
Video tu luu trong minimeeting/record/<ma-tai-khoan>. Mo Ban ghi > Mo thu muc de xem trong File Explorer.
Giu lai thu muc minimeeting/record khi cap nhat. Khong gui thu muc nay khi chia se goi ung dung.
May server phai dang chay va may nay phai co ket noi mang toi server.
Neu server dung Radmin VPN, hay ket noi cung mang Radmin voi server.
Tep tai truc tiep tu may gui. May gui can o trong phong va cho phep ket noi den qua mang Radmin.
Dia chi server nam trong config/auth-client.properties.
Khi doi server, can cap nhat host va chung chi cong khai phu hop.
Khong tat kiem tra TLS. Khong chep cau hinh rieng/keystore cua server vao goi client.
Du lieu dang nhap va quyen thiet bi duoc luu rieng theo tai khoan Windows.
'@
[IO.File]::WriteAllText((Join-Path $taskImage 'HUONG-DAN.txt'), $taskReadme, [Text.UTF8Encoding]::new($false))
$taskZip = Join-Path $taskPortableOutput 'MiniMeetingRoom-Client-EXE-Windows-x64.zip'
Compress-Archive -LiteralPath $taskImage -DestinationPath $taskZip -CompressionLevel Optimal
Get-FileHash -LiteralPath $taskZip -Algorithm SHA256 | Format-List
Write-Output "CLIENT_EXE=$taskImage/MiniMeetingRoom.exe"
Write-Output "CLIENT_EXE_ZIP=$taskZip"
