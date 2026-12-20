package app.gamenative.gamefixes

import android.content.Context
import app.gamenative.data.GameSource
import com.winlator.container.Container
import com.winlator.container.ContainerFiles
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import timber.log.Timber

/** Sets [key] to [value] under `[section]` and keeps every other line. A missing section is added at the end. */
internal fun setIniKeyInSection(content: String, section: String, key: String, value: String): String {
    val eol = if (content.contains("\r\n")) "\r\n" else "\n"
    val lines = if (content.isEmpty()) mutableListOf() else content.split(eol).toMutableList()
    val trailingEol = lines.isNotEmpty() && lines.last().isEmpty()
    if (trailingEol) lines.removeAt(lines.lastIndex)

    val header = lines.indexOfFirst { it.trim().equals("[$section]", ignoreCase = true) }
    if (header < 0) {
        if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
        lines.add("[$section]")
        lines.add("$key=$value")
        return lines.joinToString(eol) + eol
    }

    var end = header + 1
    while (end < lines.size && !lines[end].trimStart().startsWith("[")) end++
    val keyLine = Regex("^\\s*${Regex.escape(key)}\\s*=.*$", RegexOption.IGNORE_CASE)
    val existing = (header + 1 until end).firstOrNull { keyLine.matches(lines[it]) }
    if (existing != null) {
        lines[existing] = "$key=$value"
    } else {
        lines.add(header + 1, "$key=$value")
    }
    return lines.joinToString(eol) + if (trailingEol || content.isEmpty()) eol else ""
}

/**
 * Sets keys of one section in an ini file at a path relative to the container's
 * `drive_c/`, on every launch. The file is created when it is missing, and all
 * other lines stay as the game wrote them.
 */
class PrefixIniKeyFix(
    private val driveCRelativePath: String,
    private val section: String,
    private val values: Map<String, String>,
) : GameFix {
    override fun apply(
        context: Context,
        gameId: String,
        installPath: String,
        installPathWindows: String,
        container: Container,
    ): Boolean {
        val target = File(container.rootDir, ".wine/drive_c/$driveCRelativePath")
        return runCatching {
            val current = ContainerFiles.resolve(container, "drive_c/$driveCRelativePath")
            val bytes = if (current?.isFile == true) current.readBytes() else ByteArray(0)
            val utf16 = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()
            val charset: Charset = if (utf16) StandardCharsets.UTF_16LE else StandardCharsets.UTF_8
            val original = String(bytes, if (utf16) 2 else 0, bytes.size - if (utf16) 2 else 0, charset)

            var updated = original
            for ((key, value) in values) {
                updated = setIniKeyInSection(updated, section, key, value)
            }
            if (updated == original) {
                return false
            }

            target.parentFile?.mkdirs()
            val body = updated.toByteArray(charset)
            target.writeBytes(if (utf16) byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + body else body)
            Timber.tag("GameFixes").i("Updated '${target.absolutePath}' for game $gameId")
            true
        }.getOrElse { error ->
            Timber.tag("GameFixes").w(error, "Failed to update '${target.absolutePath}' for game $gameId")
            false
        }
    }
}

class KeyedPrefixIniKeyFix(
    override val gameSource: GameSource,
    override val gameId: String,
    driveCRelativePath: String,
    section: String,
    values: Map<String, String>,
) : KeyedGameFix, GameFix by PrefixIniKeyFix(driveCRelativePath, section, values)
