package at.cnoize.wingetmonitor

import com.google.gson.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

@EnabledOnOs(OS.LINUX)
class WingetMonitorCliTest {
    @TempDir
    lateinit var tempDir: Path

    private val home get() = tempDir.resolve("test home")

    @Test
    fun `installed CLI rotates the previous UTC day's log before appending new messages`() {
        val yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1)
        val log = home.createDirectories().resolve(".winget-monitor.log")
        log.writeText("previous scan")
        log.setLastModifiedTime(FileTime.from(yesterday.atStartOfDay(ZoneOffset.UTC).toInstant()))

        val result = runMonitor(createPowerShellStub(), output = upgradeOutput())

        assertEquals(0, result.exitCode, result.log)
        assertEquals("previous scan", home.resolve(".winget-monitor.$yesterday.log").readText())
        assertFalse("previous scan" in result.log)
        assertTrue("INFO Found 2 updates" in result.log, result.log)
        assertTrue("INFO Found 2 updates" in tempDir.resolve("console.log").readText())
    }

    @Test
    fun `installed CLI writes available upgrades and logs success`() {
        val result = runMonitor(createPowerShellStub(), output = upgradeOutput())

        assertEquals(0, result.exitCode, result.log)
        assertUpdates(expectedUpgrades, result.report)
        assertTrue("Found 2 updates" in result.log, result.log)
    }

    @Test
    fun `a failed rescan replaces successful results and preserves the log history`() {
        val powershell = createPowerShellStub()
        val first = runMonitor(powershell, output = upgradeOutput())
        assertEquals(0, first.exitCode, first.log)
        assertUpdates(expectedUpgrades, first.report)

        val warning = "Failed in attempting to update the source: \"C:\\Dépôt\""
        val second = runMonitor(powershell, output = "${upgradeOutput()}\r\n$warning\r\n")

        assertFailedScan(second, "incomplete_sources")
        assertEquals(warning, second.report.getAsJsonObject("error").get("message").asString)
        val errorLine = second.log.lineSequence().single { "ERROR Scan failed" in it }
        assertTrue(errorLine.endsWith("ERROR Scan failed (incomplete_sources): $warning"), errorLine)
        assertTrue(errorLine.startsWith("[") && "Z] ERROR" in errorLine, errorLine)
        assertTrue(errorLine in tempDir.resolve("console.log").readText())

        // A UTC midnight between invocations can move the first scan to an archive.
        val archives = home.listDirectoryEntries(".winget-monitor.*.log").joinToString("") { it.readText() }
        assertTrue((archives + second.log).startsWith(first.log), second.log)
    }

    @Test
    fun `installed CLI writes an empty report when WinGet finds no upgrades`() {
        val result = runMonitor(createPowerShellStub(), output = "No available upgrade found.\n")

        assertEquals(0, result.exitCode, result.log)
        assertUpdates(emptyList(), result.report)
        assertTrue("Found 0 updates" in result.log, result.log)
    }

    @Test
    fun `installed CLI writes a failed report when PowerShell is missing`() {
        val result = runMonitor(tempDir.resolve("missing powershell.exe"))

        assertFailedScan(result, "command_unavailable")
    }

    @Test
    fun `installed CLI reports a nonzero command exit in the log`() {
        val result = runMonitor(createPowerShellStub(), output = upgradeOutput(), commandExitCode = 42)

        assertFailedScan(result, "command_failed")
        assertTrue("exit code 42" in result.report.getAsJsonObject("error").get("message").asString)
    }

    @Test
    fun `installed CLI writes a failed report for unrecognized output`() {
        val result = runMonitor(createPowerShellStub(), output = "Multiple installed packages found matching input criteria.")

        assertFailedScan(result, "invalid_output")
    }

    @Test
    fun `installed CLI rejects partial updates when WinGet reports a source failure`() {
        val warning = "Failed when searching source; results will not be included: msstore"
        val result = runMonitor(createPowerShellStub(), output = "\u001b[33m$warning\u001b[0m\n${upgradeOutput()}")

        assertFailedScan(result, "incomplete_sources")
        assertEquals(warning, result.report.getAsJsonObject("error").get("message").asString)
    }

    @Test
    fun `installed CLI rejects an empty result when a source could not refresh`() {
        val result = runMonitor(
            createPowerShellStub(),
            output = "Failed in attempting to update the source: winget\nNo packages need an update."
        )

        assertFailedScan(result, "incomplete_sources")
    }

    private fun assertFailedScan(result: RunResult, code: String) {
        assertEquals(1, result.exitCode, result.log)
        assertTrue("ERROR Scan failed ($code)" in result.log, result.log)
        assertEquals("failed", result.report.get("status").asString)
        assertEquals(code, result.report.getAsJsonObject("error").get("code").asString)
        assertFalse(result.report.has("updateCount"))
        assertFalse(result.report.has("updates"))
    }

    private fun createPowerShellStub(): Path {
        val stub = tempDir.resolve("stub powershell.exe")
        stub.writeText(
            """
            #!/bin/sh
            if [ "$#" -ne 3 ] || [ "$1" != '-NoProfile' ] || [ "$2" != '-Command' ] ||
                [ "$3" != '&{${'$'}global:LASTEXITCODE = 1; winget upgrade --accept-source-agreements; exit ${'$'}LASTEXITCODE}' ]; then
                exit 99
            fi
            printf '%s' "${'$'}WINGET_TEST_OUTPUT"
            exit "${'$'}WINGET_TEST_EXIT_CODE"
            """.trimIndent()
        )
        check(stub.toFile().setExecutable(true))
        return stub
    }

    private fun runMonitor(powershell: Path, output: String = "", commandExitCode: Int = 0): RunResult {
        home.createDirectories()
        val reportFile = home.resolve(".winget-monitor")
        if (!reportFile.exists()) {
            reportFile.writeText("""{"timestamp":"2026-01-15T12:34:56Z","updateCount":0,"updates":[]}""")
        }
        val console = tempDir.resolve("console.log")
        val launcher = Path.of(System.getProperty("wingetMonitor.installDir"), "bin", "winget-monitor")
        val builder = ProcessBuilder(launcher.toString())
            .redirectErrorStream(true)
            .redirectOutput(console.toFile())
        builder.environment().apply {
            put("JAVA_HOME", System.getProperty("java.home"))
            remove("JAVA_OPTS")
            remove("WINGET_MONITOR_OPTS")
            put("JAVA_TOOL_OPTIONS", "\"-Duser.home=$home\" -Duser.timezone=Europe/Vienna")
            put("WINGET_MONITOR_POWERSHELL", powershell.toString())
            put("WINGET_TEST_OUTPUT", output)
            put("WINGET_TEST_EXIT_CODE", commandExitCode.toString())
        }

        val before = Instant.now()
        val process = builder.start()
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS)) { "CLI timed out:\n${console.readText()}" }
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
            }
        }

        val report = readReport(reportFile.readText())
        val timestamp = Instant.parse(report.get("timestamp").asString)
        assertTrue(timestamp >= before && timestamp <= Instant.now(), "Unexpected report timestamp $timestamp")
        return RunResult(process.exitValue(), report, home.resolve(".winget-monitor.log").readText())
    }

    private data class RunResult(val exitCode: Int, val report: JsonObject, val log: String)
}
