param([switch]$TestUpgrade)

$ErrorActionPreference = 'Stop'

function Invoke-MonitorReport {
    param([string]$ReportHome)

    New-Item -ItemType Directory -Path $ReportHome | Out-Null
    $env:JAVA_TOOL_OPTIONS = '"-Duser.home={0}"' -f $ReportHome
    & (Join-Path $PSScriptRoot '../build/install/winget-monitor/bin/winget-monitor.bat') | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Winget Monitor exited with code $LASTEXITCODE." }

    $reportPath = Join-Path $ReportHome '.winget-monitor'
    $report = [System.Text.Json.JsonDocument]::Parse([System.IO.File]::ReadAllText($reportPath)).RootElement
    [void]$report.GetProperty('timestamp').GetDateTimeOffset()
    if ($report.GetProperty('status').GetString() -ne 'ok') { throw 'Expected a successful scan report.' }
    $count = $report.GetProperty('updateCount').GetInt32()
    $updates = $report.GetProperty('updates')
    if ($updates.GetArrayLength() -ne $count) { throw 'Update count does not match the report.' }

    $names = @(
        foreach ($update in $updates.EnumerateArray()) {
            [void]$update.GetProperty('version').GetString()
            [void]$update.GetProperty('source').GetString()
            $update.GetProperty('name').GetString()
        }
    )

    $log = Get-Content -Raw -LiteralPath (Join-Path $ReportHome '.winget-monitor.log')
    if ($log -notmatch "(?m)Found $count updates\r?$") {
        throw "WinGet did not complete successfully. Log:`n$log"
    }
    [pscustomobject]@{ Count = $count; Names = $names }
}

$testHome = Join-Path ([System.IO.Path]::GetTempPath()) "winget-monitor-$([guid]::NewGuid())"
$previousJavaOptions = $env:JAVA_TOOL_OPTIONS
$previousPowerShell = $env:WINGET_MONITOR_POWERSHELL
New-Item -ItemType Directory -Path $testHome | Out-Null

try {
    $env:WINGET_MONITOR_POWERSHELL = $null
    $before = Invoke-MonitorReport -ReportHome (Join-Path $testHome 'before')
    if (-not $TestUpgrade) {
        Write-Output "WinGet smoke test passed with $($before.Count) updates."
        return
    }

    if ('hexyl' -in $before.Names) { throw 'hexyl already appears in the baseline update report.' }

    winget.exe install --id sharkdp.hexyl --exact --version 0.15.0 --source winget `
        --accept-source-agreements --accept-package-agreements --disable-interactivity
    if ($LASTEXITCODE -ne 0) { throw "Installing hexyl 0.15.0 failed with exit code $LASTEXITCODE." }

    $after = Invoke-MonitorReport -ReportHome (Join-Path $testHome 'after')
    $delta = $after.Count - $before.Count
    if ($delta -ne 1 -or (Compare-Object -ReferenceObject ($before.Names + 'hexyl') -DifferenceObject $after.Names)) {
        Write-Output 'WinGet package listing for hexyl'
        winget.exe list --id sharkdp.hexyl --exact --source winget --accept-source-agreements --disable-interactivity
        Write-Output 'WinGet upgrade listing'
        powershell.exe -NoProfile -Command '&{winget upgrade --accept-source-agreements; exit $LASTEXITCODE}' 2>&1 | Out-Host
        throw "Expected hexyl as the only added update. Before ($($before.Count)): $($before.Names -join ', '). After ($($after.Count)): $($after.Names -join ', ')."
    }
    Write-Output "WinGet smoke test passed: $($before.Count) updates before installation, $($after.Count) after (hexyl added)."
} finally {
    $env:JAVA_TOOL_OPTIONS = $previousJavaOptions
    $env:WINGET_MONITOR_POWERSHELL = $previousPowerShell
    Remove-Item -LiteralPath $testHome -Recurse -Force
}
