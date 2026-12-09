$ErrorActionPreference = 'Stop'
$testHome = Join-Path ([System.IO.Path]::GetTempPath()) "winget-monitor-$([guid]::NewGuid())"
$previousJavaOptions = $env:JAVA_TOOL_OPTIONS
$previousPowerShell = $env:WINGET_MONITOR_POWERSHELL
New-Item -ItemType Directory -Path $testHome | Out-Null

try {
    $env:JAVA_TOOL_OPTIONS = '"-Duser.home={0}"' -f $testHome
    $env:WINGET_MONITOR_POWERSHELL = $null

    & (Join-Path $PSScriptRoot '../build/install/winget-monitor/bin/winget-monitor.bat')
    if ($LASTEXITCODE -ne 0) { throw "Winget Monitor exited with code $LASTEXITCODE." }

    $reportPath = Join-Path $testHome '.winget-monitor'
    $report = [System.Text.Json.JsonDocument]::Parse([System.IO.File]::ReadAllText($reportPath)).RootElement
    [void]$report.GetProperty('timestamp').GetDateTimeOffset()
    $count = $report.GetProperty('updateCount').GetInt32()
    $updates = $report.GetProperty('updates')
    if ($updates.GetArrayLength() -ne $count) { throw 'Update count does not match the report.' }

    foreach ($update in $updates.EnumerateArray()) {
        foreach ($field in 'name', 'version', 'source') {
            [void]$update.GetProperty($field).GetString()
        }
    }

    $log = Get-Content -Raw -LiteralPath (Join-Path $testHome '.winget-monitor.log')
    if ($log -notmatch "(?m)Found $count updates\r?$") {
        throw "WinGet did not complete successfully. Log:`n$log"
    }
    Write-Output "WinGet smoke test passed with $count updates."
} finally {
    $env:JAVA_TOOL_OPTIONS = $previousJavaOptions
    $env:WINGET_MONITOR_POWERSHELL = $previousPowerShell
    Remove-Item -LiteralPath $testHome -Recurse -Force
}
