param(
    [ValidateSet('Start','Stop','Restart','Status')][string]$Action = 'Status',
    [ValidateSet('Server','Client','All')][string]$Role = 'All',
    [string]$SettingsPath = 'config/lan.properties',
    [switch]$Build
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
$projectJar = Join-Path $projectRoot 'target/MiniMeetingRoom-1.0-SNAPSHOT.jar'
$mediaBinary = Join-Path $projectRoot '.tools/bin/mmr-video.exe'

function Get-MeetingProcesses([string]$Kind) {
    $mainClass = if ($Kind -eq 'Server') { 'server.Main' } else { 'client.Main' }
    $classPattern = '(?:^|\s)' + [regex]::Escape($mainClass) + '(?:\s|$)'
    $snapshotPattern = [regex]::Escape((Join-Path $projectRoot '.runtime')) +
        '[\\/]lan-' + $Kind.ToLowerInvariant() + '-[a-f0-9]{32}[\\/]MiniMeetingRoom-1\.0-SNAPSHOT\.jar(?:[;"\s]|$)'
    @(Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
        Where-Object {
            $_.CommandLine -and $_.CommandLine -match $classPattern -and
            ($_.CommandLine.IndexOf($projectJar, [StringComparison]::OrdinalIgnoreCase) -ge 0 -or
                $_.CommandLine -match $snapshotPattern)
        })
}

function Stop-Meeting([string]$Kind) {
    $owned = @(Get-MeetingProcesses $Kind)
    if ($owned.Count -eq 0) { Write-Host "$Kind is already stopped."; return }
    foreach ($process in $owned) {
        $children = if ($Kind -eq 'Server') {
            @(Get-CimInstance Win32_Process -Filter "ParentProcessId=$($process.ProcessId)" |
                Where-Object { $_.ExecutablePath -eq $mediaBinary })
        } else { @() }
        # Recheck ownership immediately before stopping; never stop arbitrary Java apps.
        if (@(Get-MeetingProcesses $Kind | Where-Object { $_.ProcessId -eq $process.ProcessId }).Count -eq 0) { continue }
        Stop-Process -Id $process.ProcessId -ErrorAction Stop
        foreach ($child in $children) {
            $current = Get-CimInstance Win32_Process -Filter "ProcessId=$($child.ProcessId)"
            if ($current -and $current.ParentProcessId -eq $process.ProcessId -and $current.ExecutablePath -eq $mediaBinary) {
                Stop-Process -Id $child.ProcessId -ErrorAction Stop
            }
        }
        Write-Host "$Kind stopped (PID $($process.ProcessId))."
    }
}

function Start-Meeting([string]$Kind, [bool]$Rebuild) {
    $owned = @(Get-MeetingProcesses $Kind)
    if ($owned.Count -gt 0) {
        Write-Host "$Kind is already running (PID $($owned.ProcessId -join ', '))."
        return
    }
    $run = Join-Path $projectRoot ('target/meeting-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0,6))
    New-Item -ItemType Directory -Path $run | Out-Null
    $launcherScript = Join-Path $PSScriptRoot 'start-lan.ps1'
    $settingsFile = if ([IO.Path]::IsPathRooted($SettingsPath)) { $SettingsPath } else { Join-Path $projectRoot $SettingsPath }
    # EncodedCommand preserves spaces/quotes on Windows PowerShell 5.1.
    $command = "`$ProgressPreference = 'SilentlyContinue'; try { & '" + $launcherScript.Replace("'", "''") + "' -Role $Kind -SettingsPath '" + $settingsFile.Replace("'", "''") + "'"
    if (-not $Rebuild) { $command += ' -SkipBuild' }
    $command += ' } catch { [Console]::Error.WriteLine($_.Exception.Message); exit 1 }'
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
    $stdout = Join-Path $run 'stdout.log'
    $stderr = Join-Path $run 'stderr.log'
    $launcher = Start-Process -FilePath powershell.exe -ArgumentList @('-NoProfile','-ExecutionPolicy','Bypass','-OutputFormat','Text','-EncodedCommand',$encoded) `
        -WorkingDirectory $projectRoot -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr -PassThru
    Write-Host "${Kind} logs: $run"
    # start-lan may rebuild stale sources/styles even when -SkipBuild was passed.
    # Allow the build budget for either path; readiness still returns immediately.
    $deadline = (Get-Date).AddSeconds(180)
    do {
        $launcher.Refresh()
        if ($launcher.HasExited) {
            $details = (Get-Content -LiteralPath $stderr -Tail 18 -ErrorAction SilentlyContinue) -join [Environment]::NewLine
            if (-not $details) { $details = (Get-Content -LiteralPath $stdout -Tail 18 -ErrorAction SilentlyContinue) -join [Environment]::NewLine }
            throw "$Kind did not stay running.`n$details`nLogs: $stderr and $stdout."
        }
        $ready = @(Get-MeetingProcesses $Kind)
        if ($Kind -eq 'Server') {
            $ready = @($ready | Where-Object { (Get-Content -LiteralPath $stdout -Raw -ErrorAction SilentlyContinue) -match 'MMR_MEETING_SERVER_READY' })
        }
        if ($ready.Count -gt 0) {
            Write-Host "$Kind running (PID $($ready.ProcessId -join ', '))."
            return
        }
        Start-Sleep -Milliseconds 400
    } while ((Get-Date) -lt $deadline)
    throw "$Kind is still starting; inspect $stdout and $stderr before retrying."
}

if ($Action -eq 'Stop' -or $Action -eq 'Restart') {
    $stopRoles = if ($Role -eq 'All') { @('Client','Server') } else { @($Role) }
    foreach ($kind in $stopRoles) { Stop-Meeting $kind }
}
if ($Action -eq 'Start' -or $Action -eq 'Restart') {
    $startRoles = if ($Role -eq 'All') { @('Server','Client') } else { @($Role) }
    $buildPending = [bool]$Build
    foreach ($kind in $startRoles) {
        Start-Meeting $kind $buildPending
        $buildPending = $false
    }
}
if ($Action -eq 'Status') {
    $statusRoles = if ($Role -eq 'All') { @('Server','Client') } else { @($Role) }
    foreach ($kind in $statusRoles) {
        $owned = @(Get-MeetingProcesses $kind)
        if ($owned.Count -gt 0) { Write-Host "$Kind running (PID $($owned.ProcessId -join ', '))." }
        else { Write-Host "$Kind stopped." }
    }
}
