#Requires -Version 7.0
<#
.SYNOPSIS
    Reports what is eating RAM and disk on this machine, and reclaims the idle parts.

.DESCRIPTION
    This box has ~7.3 GB of RAM and runs Gradle, Rust, an Android emulator, an agent IDE and
    several dev servers. At that size the failure mode is not one hungry process but six of them
    at once: builds fail with LNK1318, the app ANRs on cold start, and Windows starts paging to a
    disk that is 99% full.

    `status`    is read-only. Always safe.
    `stop-idle` stops Gradle daemons only. Also safe.
    The emulator and dev servers are opt-in because stopping them kills work in progress.

.EXAMPLE
    pwsh scripts/dev-memory.ps1
    pwsh scripts/dev-memory.ps1 -Mode stop-idle
    pwsh scripts/dev-memory.ps1 -Mode stop-idle -IncludeEmulator -IncludeDevServers
#>
[CmdletBinding()]
param(
    [ValidateSet('status', 'stop-idle')]
    [string]$Mode = 'status',

    # Stops the Android emulator; the app running in it dies with it.
    [switch]$IncludeEmulator,

    # Stops `vite` / `tauri dev` servers started with bun or npm.
    [switch]$IncludeDevServers
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot

function Get-MemoryGroups {
    $names = 'java', 'qemu-system-x86_64', 'Orca', 'opencode', 'bun', 'node', 'cargo', 'rustc', 'MsMpEng'
    Get-Process -Name $names -ErrorAction SilentlyContinue |
        Group-Object Name |
        ForEach-Object {
            [pscustomobject]@{
                Name   = $_.Name
                Count  = $_.Count
                Memory = [math]::Round((($_.Group | Measure-Object WorkingSet64 -Sum).Sum) / 1MB)
            }
        } |
        Sort-Object Memory -Descending
}

function Show-Status {
    $os = Get-CimInstance Win32_OperatingSystem
    $totalMb = [math]::Round($os.TotalVisibleMemorySize / 1KB)
    $freeMb = [math]::Round($os.FreePhysicalMemory / 1KB)
    $usedPct = [math]::Round(100 * ($totalMb - $freeMb) / $totalMb)
    $disk = Get-PSDrive -Name C -ErrorAction SilentlyContinue
    $diskFreeGb = if ($disk) { [math]::Round($disk.Free / 1GB, 1) } else { '?' }

    "RAM   : {0} MB used of {1} MB ({2}%), {3} MB free" -f ($totalMb - $freeMb), $totalMb, $usedPct, $freeMb
    "Disk C: {0} GB free" -f $diskFreeGb
    ''
    Get-MemoryGroups | Format-Table Name, Count, Memory -AutoSize | Out-String

    $booted = $false
    try {
        $serial = (& adb devices 2>$null) -match '^(\S+)\s+device$' | ForEach-Object { $Matches[1] } | Select-Object -First 1
        $booted = [bool]$serial
        if ($booted) { "Emulator/device attached: $serial" }
    } catch { }

    $qemu = @(Get-Process -Name 'qemu-system-x86_64' -ErrorAction SilentlyContinue).Count
    if (-not $booted -and $qemu -gt 0) {
        "Emulator: qemu running ($qemu process) but adb sees no device - possibly booting or a zombie."
    } elseif (-not $booted) {
        'Emulator: not running'
    }

    $gradleDaemons = @(Get-Process -Name java -ErrorAction SilentlyContinue | Where-Object {
            $_.CommandLine -match 'GradleDaemon'
        }).Count
    "Gradle daemons: $gradleDaemons"
}

function Stop-GradleDaemons {
    $wrapper = Join-Path $repoRoot 'android\gradlew.bat'
    if (-not (Test-Path $wrapper)) {
        'No android/gradlew.bat found; skipping Gradle stop.'
        return
    }
    '[stop] Gradle daemons'
    & cmd /c "`"$wrapper`" --stop" 2>&1 | Select-String 'daemon|stop|Gradle' | ForEach-Object { "  $_" }
}

function Stop-Emulator {
    if (-not $IncludeEmulator) {
        'Emulator: left running (pass -IncludeEmulator to stop it).'
        return
    }
    $serial = (& adb devices 2>$null) -match '^(\S+)\s+device$' | ForEach-Object { $Matches[1] } | Select-Object -First 1
    if (-not $serial) {
        'Emulator: nothing attached.'
        return
    }
    "[stop] emulator $serial"
    & adb -s $serial emu kill 2>&1 | ForEach-Object { "  $_" }
}

function Stop-DevServers {
    if (-not $IncludeDevServers) {
        'Dev servers: left running (pass -IncludeDevServers to stop vite / tauri dev).'
        return
    }
    $servers = Get-CimInstance Win32_Process -Filter "Name IN ('bun.exe','node.exe')" |
        Where-Object { $_.CommandLine -match 'vite|tauri dev' }
    if (-not $servers) {
        'Dev servers: none found.'
        return
    }
    foreach ($server in $servers) {
        "[stop] PID $($server.ProcessId): $($server.CommandLine)"
        Stop-Process -Id $server.ProcessId -Force -ErrorAction SilentlyContinue
    }
}

Show-Status
if ($Mode -eq 'stop-idle') {
    ''
    Stop-GradleDaemons
    Stop-Emulator
    Stop-DevServers
    ''
    'After:'
    Show-Status
}
