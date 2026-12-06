package app.gamenative.data

import app.gamenative.enums.PathType
import app.gamenative.utils.FileUtils
import app.gamenative.utils.SteamUtils
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.Path

@Serializable
data class SaveFilePattern(
    val root: PathType,
    val path: String,
    val pattern: String,
    val recursive: Int = 0,
    val uploadRoot: PathType = root,
    val uploadPath: String = path,
    val siblings: List<String> = emptyList(),
) {
    val prefix: String
        get() = SteamUtils.substituteSteamIdPlaceholders("%${root.name}%${path.replace("\\", "/")}")

    val substitutedPath: String
        get() = SteamUtils.substituteSteamIdPlaceholders(path).replace("\\", File.separator)

    /**
     * Files Steam syncs along with [file]: same folder and name, with the extension replaced by
     * each of [siblings] (quick.sav with "tga" -> quick.tga). Only files that exist are returned.
     */
    fun siblingFiles(file: Path): List<Path> {
        if (siblings.isEmpty()) return emptyList()
        val dir = file.parent?.toFile() ?: return emptyList()
        val stem = file.fileName.toString().substringBeforeLast('.')
        return siblings.mapNotNull { extension ->
            FileUtils.findFileCaseInsensitive(dir, "$stem.$extension")?.takeIf { it.isFile }?.toPath()
        }
    }
}
