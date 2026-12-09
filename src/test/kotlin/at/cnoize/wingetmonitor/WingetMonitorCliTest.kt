package at.cnoize.wingetmonitor

import com.google.gson.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

@EnabledOnOs(OS.LINUX)
class WingetMonitorCliTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `installed CLI writes available upgrades and logs success`() {
        val result = runMonitor(createPowerShellStub(), output = upgradeOutput())

        assertUpdates(expectedUpgrades, result.report)
        assertTrue("Found 2 updates" in result.log, result.log)
    }

    @Test
    fun `installed CLI writes an empty report when WinGet finds no upgrades`() {
        val result = runMonitor(createPowerShellStub(), output = "No available upgrade found.\n")

        assertUpdates(emptyList(), result.report)
        assertTrue("Found 0 updates" in result.log, result.log)
    }

    @Test
    fun `installed CLI writes an empty report when PowerShell is missing`() {
        val result = runMonitor(tempDir.resolve("missing powershell.exe"))

        assertUpdates(emptyList(), result.report)
        assertTrue("Cannot run program" in result.log, result.log)
    }

    @Test
    fun `installed CLI reports a nonzero command exit in the log`() {
        val result = runMonitor(createPowerShellStub(), output = upgradeOutput(), commandExitCode = 42)

        assertUpdates(emptyList(), result.report)
        assertTrue("Winget command failed with exit code 42" in result.log, result.log)
    }

    private fun createPowerShellStub(): Path {
        val stub = tempDir.resolve("stub powershell.exe")
        stub.writeText(
            """
            #!/bin/sh
            if [ "$#" -ne 2 ] || [ "$1" != '-Command' ] ||
                [ "$2" != '&{winget upgrade --accept-source-agreements --accept-package-agreements}' ]; then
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
        val home = tempDir.resolve("test home").createDirectory()
        val reportFile = home.resolve(".winget-monitor")
        reportFile.writeText("previous report")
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
            assertEquals(0, process.exitValue()) { console.readText() }
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
            }
        }

        val report = readReport(reportFile.readText())
        val timestamp = Instant.parse(report.get("timestamp").asString)
        assertTrue(timestamp >= before && timestamp <= Instant.now(), "Unexpected report timestamp $timestamp")
        return RunResult(report, home.resolve(".winget-monitor.log").readText())
    }

    private data class RunResult(val report: JsonObject, val log: String)
}
