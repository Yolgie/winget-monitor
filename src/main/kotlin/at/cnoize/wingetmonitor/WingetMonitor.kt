package at.cnoize.wingetmonitor

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Winget Update Monitor
 * 
 * A utility to check for available Windows program updates using winget.
 */
fun main() {
    val logger = Logger()
    val timestampStr = Instant.now().toString()

    logger.log("Starting Winget Update Monitor at $timestampStr")

    try {
        val wingetOutput = runWingetCommand(logger)
        val updates = parseWingetOutput(wingetOutput)
        val jsonOutput = createJsonOutput(timestampStr, updates)
        writeOutputFile(jsonOutput)

        logger.log("Found ${updates.size} updates")
        logger.log("Finished Winget Update Monitor")

        System.exit(0)
    } catch (e: ScanException) {
        logger.log("Scan failed (${e.code}): ${e.message}")
        try {
            writeOutputFile(createFailureJson(timestampStr, e))
        } catch (writeError: IOException) {
            logger.log("Could not write failed scan report: ${writeError.message}")
        }
        System.exit(1)
    } catch (e: Exception) {
        logger.log("Internal error: ${e.message}")
        e.printStackTrace()

        System.exit(1)
    }
}

/**
 * Runs the winget upgrade command and returns its output.
 * 
 * @param logger The logger instance to log messages
 * @throws ScanException if the command cannot be started or fails
 */
fun runWingetCommand(logger: Logger): String {
    // Installer flags such as --accept-package-agreements disable upgrade listing mode.
    val wingetCommand = "winget upgrade --accept-source-agreements"
    logger.log("Executing command: $wingetCommand")

    val powershell = System.getenv("WINGET_MONITOR_POWERSHELL") ?: "powershell.exe"
    val process = try {
        // A missing winget command leaves LASTEXITCODE unchanged.
        ProcessBuilder(
            powershell, "-NoProfile", "-Command",
            "&{\$global:LASTEXITCODE = 1; $wingetCommand; exit \$LASTEXITCODE}"
        ).redirectErrorStream(true).start()
    } catch (e: IOException) {
        throw ScanException("command_unavailable", "Could not start PowerShell: ${e.message}")
    }

    val output = try {
        process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (e: IOException) {
        throw ScanException("command_failed", "Could not read WinGet output: ${e.message}")
    }
    val exitCode = process.waitFor()
    if (exitCode != 0) {
        throw ScanException("command_failed", "WinGet command failed with exit code $exitCode.")
    }
    return output
}

/**
 * Parses a completed WinGet listing or throws when the scan result is unknown.
 */
fun parseWingetOutput(output: String): List<Update> {
    val lines = output.replace(terminalEscape, "").lines()
    for (line in lines) {
        val text = line.trim()
        if (text.startsWith("Failed when searching source; results will not be included:") ||
            text.startsWith("Failed in attempting to update the source:")
        ) {
            throw ScanException("incomplete_sources", text)
        }
    }

    val headerIndex = lines.indexOfFirst { upgradeHeader.matches(it.trim()) }
    if (headerIndex == -1) {
        if (lines.any { isNoUpdateMessage(it.trim()) }) {
            return emptyList()
        }
        throw ScanException("invalid_output", "WinGet did not return a recognized upgrade table or empty result.")
    }

    val separatorIndex = headerIndex + 1
    if (separatorIndex >= lines.size || !tableSeparator.matches(lines[separatorIndex].trim())) {
        throw ScanException("invalid_output", "The WinGet upgrade table has no valid separator.")
    }

    val headerLine = lines[headerIndex]
    val nameIndex = headerLine.indexOf("Name")
    val idIndex = headerLine.indexOf("Id")
    val versionIndex = headerLine.indexOf("Version")
    val availableIndex = headerLine.indexOf("Available")
    val sourceIndex = headerLine.indexOf("Source")
    val updates = mutableListOf<Update>()

    for (line in lines.drop(separatorIndex + 1)) {
        val text = line.trim()
        if (text.isEmpty()) continue
        if (upgradeSummary.matches(text) || text.startsWith("The following packages ") ||
            skippedPackages.matches(text)
        ) break

        if (line.length <= availableIndex) {
            throw ScanException("invalid_output", "The WinGet upgrade table contains an incomplete row.")
        }

        val name = line.substring(nameIndex, idIndex).trim()
        val id = line.substring(idIndex, versionIndex).trim()
        val versionEnd = if (sourceIndex < 0) line.length else minOf(sourceIndex, line.length)
        val version = line.substring(availableIndex, versionEnd).trim()
        if (name.isEmpty() || id.isEmpty() || version.isEmpty()) {
            throw ScanException("invalid_output", "The WinGet upgrade table contains an incomplete row.")
        }
        val source = if (sourceIndex in 0 until line.length) line.substring(sourceIndex).trim() else "winget"
        updates.add(Update(name, version, source))
    }

    if (updates.isEmpty()) {
        throw ScanException("invalid_output", "The WinGet upgrade table contains no package rows.")
    }
    return updates
}

private fun isNoUpdateMessage(text: String): Boolean =
    text.trimEnd('.') in noUpdateMessages || zeroUpgradeSummary.matches(text) || skippedPackages.matches(text)

private val noUpdateMessages = setOf(
    "No available upgrade found",
    "No available upgrades",
    "No updates available",
    "No applicable upgrade found",
    "No packages need an update",
    "No installed package found matching input criteria"
)
private val terminalEscape = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
private val upgradeHeader = Regex("""Name\s+Id\s+Version\s+Available(?:\s+Source)?""")
private val tableSeparator = Regex("-{3,}")
private val upgradeSummary = Regex("""\d+ upgrades? available\.?""")
private val zeroUpgradeSummary = Regex("""0 upgrades? available\.?""")
private val skippedPackages = Regex("""\d+ package\(s\) have (version numbers that cannot be determined|pins that prevent upgrade)\..*""")

/**
 * Creates a JSON string from the updates list.
 */
fun createJsonOutput(timestamp: String, updates: List<Update>): String {
    val sb = StringBuilder()
    sb.append("{\n")
    sb.append("  \"timestamp\": \"$timestamp\",\n")
    sb.append("  \"status\": \"ok\",\n")
    sb.append("  \"updateCount\": ${updates.size},\n")
    sb.append("  \"updates\": [\n")

    updates.forEachIndexed { index, update ->
        sb.append("    {\n")
        sb.append("      \"name\": \"${escapeJson(update.name)}\",\n")
        sb.append("      \"version\": \"${escapeJson(update.version)}\",\n")
        sb.append("      \"source\": \"${escapeJson(update.source)}\"\n")
        sb.append("    }")
        if (index < updates.size - 1) {
            sb.append(",")
        }
        sb.append("\n")
    }

    sb.append("  ]\n")
    sb.append("}")

    return sb.toString()
}

private fun createFailureJson(timestamp: String, error: ScanException): String =
    """
    {
      "timestamp": "$timestamp",
      "status": "failed",
      "error": {
        "code": "${error.code}",
        "message": "${escapeJson(error.message.orEmpty())}"
      }
    }
    """.trimIndent()

/**
 * Escapes special characters in JSON strings.
 */
fun escapeJson(str: String): String {
    return str.replace("\\", "\\\\")
             .replace("\"", "\\\"")
             .replace("\b", "\\b")
             .replace("\n", "\\n")
             .replace("\r", "\\r")
             .replace("\t", "\\t")
             .replace(jsonControlCharacter) { "\\u" + it.value.single().code.toString(16).padStart(4, '0') }
}

private val jsonControlCharacter = Regex("[\u0000-\u001f]")

/**
 * Writes the JSON output to the output file.
 */
fun writeOutputFile(content: String) {
    val userHome = System.getProperty("user.home")
    val outputFile = Paths.get(userHome, ".winget-monitor")

    val temporaryFile = Files.createTempFile(outputFile.toAbsolutePath().parent, ".winget-monitor-", ".tmp")
    try {
        Files.writeString(temporaryFile, content)
        try {
            Files.move(temporaryFile, outputFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temporaryFile, outputFile, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temporaryFile)
    }
}

/**
 * Data class representing an update.
 */
data class Update(
    val name: String,
    val version: String,
    val source: String
)

/**
 * Exception thrown when winget is not installed or fails to run.
 */
class ScanException(val code: String, message: String) : Exception(message)

/**
 * Logger class for handling log messages.
 */
class Logger {
    private val logFile = Paths.get(System.getProperty("user.home"), ".winget-monitor.log")

    /**
     * Logs a message to the log file.
     */
    fun log(message: String) {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        val logMessage = "[$timestamp] $message\n"

        System.out.print(logMessage)

        try {
            if (!Files.exists(logFile)) {
                Files.createFile(logFile)
            }

            Files.write(
                logFile,
                logMessage.toByteArray(),
                StandardOpenOption.APPEND
            )
        } catch (e: Exception) {
            System.err.println("Failed to write to log file: ${e.message}")
            System.err.println(logMessage)
        }
    }
}
