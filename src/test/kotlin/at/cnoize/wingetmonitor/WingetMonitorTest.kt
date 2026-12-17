package at.cnoize.wingetmonitor

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.Strictness
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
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
    assertEquals("ok", report.get("status").asString)
    assertEquals(expected.size, report.get("updateCount").asInt)
    assertEquals(gson.toJsonTree(expected), report.getAsJsonArray("updates"))
}

class WingetMonitorTest {
    @Test
    fun `reads available versions from the WinGet table`() {
        val windowsOutput = upgradeOutput().lineSequence().joinToString("\r\n")

        assertEquals(expectedUpgrades, parseWingetOutput(windowsOutput))
    }

    @Test
    fun `reads a colored table without a Source column`() {
        val output = """
            Name       Id           Version  Available
            ------------------------------------------
            Éditeur    Tools.Edit   1.0      2.0
            1 upgrade available.
        """.trimIndent().replace("Éditeur", "\u001b[32mÉditeur\u001b[0m")

        assertEquals(listOf(Update("Éditeur", "2.0", "winget")), parseWingetOutput(output))
    }

    @Test
    fun `rejects the entire scan when a later row is truncated`() {
        val output = upgradeOutput().substringBefore("PowerToys") + "PowerToys  "

        val error = assertThrows(ScanException::class.java) { parseWingetOutput(output) }

        assertEquals("invalid_output", error.code)
    }

    @ParameterizedTest
    @ValueSource(strings = [
        "No available upgrade found.",
        "No packages need an update.",
        "No installed package found matching input criteria.",
        "No updates available",
        "0 upgrades available."
    ])
    fun `recognizes confirmed empty results`(output: String) {
        assertEquals(emptyList<Update>(), parseWingetOutput(output))
    }

    @ParameterizedTest
    @ValueSource(strings = [
        "",
        " ",
        "Multiple installed packages found matching input criteria.",
        "Name Id Version Available",
        "Name Id Version Available\n-------------------------\nshort"
    ])
    fun `rejects output without a result`(output: String) {
        val error = assertThrows(ScanException::class.java) { parseWingetOutput(output) }

        assertEquals("invalid_output", error.code)
    }

    @Test
    fun `round trips escaped values and the supplied timestamp`() {
        val timestamp = "2026-01-15T12:34:56Z"
        val updates = listOf(Update("Tools \"Édition\"\\Suite", "2.0\npreview\t1\u000c", "winget"))

        val report = readReport(createJsonOutput(timestamp, updates))

        assertEquals(timestamp, report.get("timestamp").asString)
        assertUpdates(updates, report)
    }
}
