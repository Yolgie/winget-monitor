package at.cnoize.wingetmonitor

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.Strictness
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

internal fun readReport(json: String): JsonObject = gson.fromJson(json, JsonObject::class.java)

internal fun upgradeOutput(): String =
    checkNotNull(WingetMonitorTest::class.java.getResource("/winget/upgrades.txt")).readText()

internal val expectedUpgrades = listOf(
    Update("Notepad++ (64-bit x64)", "8.7", "winget"),
    Update("PowerToys", "0.91.1", "winget")
)

internal fun assertUpdates(expected: List<Update>, report: JsonObject) {
    assertEquals(expected.size, report.get("updateCount").asInt)
    assertEquals(gson.toJsonTree(expected), report.getAsJsonArray("updates"))
}

class WingetMonitorTest {
    @Test
    fun `reads available versions from the WinGet table`() {
        val windowsOutput = upgradeOutput().lineSequence().joinToString("\r\n")

        assertEquals(expectedUpgrades, parseWingetOutput(windowsOutput))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "No available upgrade found.", "No updates available", "Name Id Version Available"])
    fun `returns no updates without a complete table`(output: String) {
        assertEquals(emptyList<Update>(), parseWingetOutput(output))
    }

    @Test
    fun `round trips escaped values and the supplied timestamp`() {
        val timestamp = "2026-01-15T12:34:56Z"
        val updates = listOf(Update("Tools \"Édition\"\\Suite", "2.0\npreview\t1", "winget"))

        val report = readReport(createJsonOutput(timestamp, updates))

        assertEquals(timestamp, report.get("timestamp").asString)
        assertUpdates(updates, report)
    }
}
