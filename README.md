# Winget Monitor

Winget Monitor runs a single `winget upgrade --accept-source-agreements` scan and writes a JSON report. It lists available updates without installing them. Use the included Windows launcher for scheduled scans.

## Requirements

- Windows with Windows PowerShell (`powershell.exe`) and [WinGet](https://github.com/microsoft/winget-cli) available to the account running the scan.
- **English WinGet output.** The parser reads English column headers and messages. Localized output is unsupported and can produce an `invalid_output` failure.
- JDK 21 to build. The packaged launcher needs Java 21 or later on `PATH` or via `JAVA_HOME`.

## Build and run on Windows

From the repository root in PowerShell, use the Gradle wrapper to build, test and assemble the distribution.

```powershell
.\gradlew.bat build installDist
```

Run the packaged launcher and inspect the exit code and report.

```powershell
.\build\install\winget-monitor\bin\winget-monitor.bat
$LASTEXITCODE
Get-Content -Raw "$HOME\.winget-monitor" | ConvertFrom-Json
```

To deploy, copy the entire `build\install\winget-monitor` directory to a stable location such as `C:\Tools\winget-monitor`. Keep `bin` and `lib` together. The launcher loads the application and its dependencies from `lib`.

For a one-off development run, use `.\gradlew.bat run`.

## Schedule scans with Task Scheduler

1. Open **Task Scheduler** and select **Create Task**. Choose the Windows account that has WinGet and Java available and whose applications you want to check.
2. On **Triggers**, add a schedule such as daily at a fixed time.
3. On **Actions**, select **Start a program**. For the example deployment above, set **Program/script** to `cmd.exe` and **Add arguments** to `/d /c C:\Tools\winget-monitor\bin\winget-monitor.bat`.
4. Save the task and select **Run**. Check **Last Run Result** and the timestamp in the report under the task account's home directory.

## Reading the results

The monitor writes the report and log in the home directory of the account running the scan (normally `%USERPROFILE%`).

- `.winget-monitor` contains the latest JSON report. Each scan replaces the previous report.
- `.winget-monitor.log` records the same messages shown in the console, with UTC timestamps and log levels. Logback rotates the file on the first scan of each new UTC day and keeps seven days of archives named `.winget-monitor.YYYY-MM-DD.log`.

Check `status` before reading the update list. The UTC `timestamp` marks the start of the scan. Each update's `version` is the available version from WinGet's **Available** column.

A successful scan exits with code `0` and writes `"status": "ok"`. A confirmed scan with zero updates has `"updateCount": 0` and `"updates": []`.

```json
{
  "timestamp": "2023-05-15T10:30:45.123Z",
  "status": "ok",
  "updateCount": 2,
  "updates": [
    {
      "name": "Mozilla Firefox",
      "version": "112.0.1",
      "source": "winget"
    },
    {
      "name": "Visual Studio Code",
      "version": "1.77.3",
      "source": "winget"
    }
  ]
}
```

A failed or incomplete scan exits with code `1` and writes `"status": "failed"` with an error code and message. A failed report omits `updateCount` and `updates`. Readers should check `status` before using the update list.

```json
{
  "timestamp": "2023-05-15T10:30:45.123Z",
  "status": "failed",
  "error": {
    "code": "incomplete_sources",
    "message": "Failed when searching source; results will not be included: msstore"
  }
}
```

Error codes are `command_unavailable` when PowerShell could not start, `command_failed` when WinGet failed, `incomplete_sources` for recognized source warnings, and `invalid_output` for unrecognized or malformed output.

If the monitor cannot write the report, it exits with code `1` and an older report may remain. Check the exit code, log and timestamp when using the file in automation.

## Tests

Run `bash ./gradlew test` on Linux or `.\gradlew.bat test` on Windows with Java 21. JUnit checks parsing and JSON output. On Linux, it also launches the installed distribution and uses `WINGET_MONITOR_POWERSHELL` to point the CLI at a test stub or a missing executable. These tests use temporary home directories.

On Windows with WinGet installed, run `.\gradlew.bat installDist` followed by `pwsh -File .\scripts\windows-smoke.ps1` to check the packaged CLI against real WinGet. On a disposable runner, add `-TestUpgrade` to run the CLI before and after installing hexyl 0.15.0 and verify that hexyl is the only update added. GitHub Actions runs the Linux suite and Windows smoke check on pull requests and manual runs of the **Tests** workflow. Pushes to `main` run the Linux suite.

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.

## Contributing

Contributions are welcome! Please feel free to submit a Pull Request.

## Disclaimer

This project was mostly created with AI-assisted coding using Junie, Jetbrains AI and ChatGPT. The AI tools were used to help with code generation, problem-solving, commit messages, and documentation.
