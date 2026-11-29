package app.gamenative.optimize

import java.io.File
import java.nio.file.Files

/** Where a game's settings can live: the install folder, the Wine prefix and the prefix user's home. */
class PathRoots(
    val install: File?,
    val prefix: File?,
    val userHome: File?,
    val steamAccountId: Long? = null,
)

/**
 * Resolves the `{placeholder}/a/b` paths levers carry. Segments match case-insensitively. `*` is exactly one folder:
 * the newest one under which the rest of the path exists (for [resolve]'s createIfMissing, whose parent folder
 * exists). `**` is the newest file matching the rest of the path in any subfolder, each `**` spanning up to
 * [DEEP_SEARCH_DEPTH] folders. A segment holding `*` or `?` among other characters matches names within that one
 * segment: as a folder it is taken like `*`, as the last segment it is the newest matching file; such a path never
 * leads to a file to create. `{nameFrom:file}` is the folder named by the first line of that file in the folder
 * built so far, and `..` goes up one folder while staying inside the roots. `{dirOf:N}` starts at the folder of the
 * file lever N resolved to ([resolve]'s dirs). A path with an unknown placeholder, a wildcard nothing matches, or
 * one that leaves the prefix, the user home and the install folder resolves to null.
 */
object OptimizePaths {

    private const val EXE_SEARCH_DEPTH = 4
    private const val DEEP_SEARCH_DEPTH = 6
    internal const val MAX_LISTED_FOLDERS = 4096
    private const val NAME_FILE_MAX_BYTES = 256
    private const val USER_NAME = "xuser"

    private val PLACEHOLDER = Regex("^\\{([A-Za-z]+)(?::([^}]*))?\\}")
    private val NAME_FROM = Regex("^\\{nameFrom:([^{}]+)\\}$")
    private val NOT_IN_A_NAME = Regex("[\\x00-\\x1f\\x7f<>:\"/\\\\|?*{}]")

    private sealed class Seg {
        data class Name(val name: String) : Seg()
        object Up : Seg()
        data class NameFrom(val file: String) : Seg()
        object Star : Seg()
        object Deep : Seg()
        class Glob(val pattern: Regex) : Seg()

        val isWildcard: Boolean get() = this is Star || this is Deep || this is Glob
    }

    /**
     * How many folder listings one resolve may still make ([listed] so far, each folder listed once), and the roots a
     * `..`, a `{nameFrom}` file or a followed folder link must stay in. A search that runs out of listings
     * ([exhausted]) resolves to nothing rather than to what it found so far.
     */
    private class Walk(val roots: PathRoots, var folders: Int) {
        var exhausted = false
        var listed = 0
        private val listings = HashMap<String, Array<File>>()
        private val bases: List<String> by lazy { bases(roots).map { it.canonicalPath } }

        fun list(dir: File): Array<File> {
            listings[dir.path]?.let { return it }
            if (!dir.isDirectory) return emptyArray()
            if (folders <= 0) {
                exhausted = true
                return emptyArray()
            }
            folders--
            listed++
            return (dir.listFiles() ?: emptyArray()).also { listings[dir.path] = it }
        }

        /** The subfolders of [dir] a search may enter: a link to a folder only when its target is inside the roots. */
        fun dirs(dir: File): List<File> = list(dir).filter { it.isDirectory && (!Files.isSymbolicLink(it.toPath()) || within(it)) }

        /** [name] in [dir], matched case-insensitively when there is no exact match. */
        fun child(dir: File, name: String): File {
            val exact = File(dir, name)
            if (exact.exists()) return exact
            return list(dir).firstOrNull { it.name.equals(name, ignoreCase = true) } ?: exact
        }

        /** One of the roots or inside one. */
        fun within(dir: File): Boolean {
            val path = dir.canonicalPath
            return bases.any { path == it || path.startsWith(it + File.separator) }
        }

        /** Inside one of the roots, as [allowed]. */
        fun allowed(file: File): Boolean {
            val path = file.canonicalPath
            return bases.any { path.startsWith(it + File.separator) }
        }
    }

    fun resolve(
        roots: PathRoots,
        template: String,
        createIfMissing: Boolean = false,
        dirs: Map<Int, File> = emptyMap(),
        maxFolders: Int = MAX_LISTED_FOLDERS,
    ): File? = resolveCounted(roots, template, createIfMissing, dirs, maxFolders).first

    /** [resolve], and how many folders it listed. */
    internal fun resolveCounted(
        roots: PathRoots,
        template: String,
        createIfMissing: Boolean = false,
        dirs: Map<Int, File> = emptyMap(),
        maxFolders: Int = MAX_LISTED_FOLDERS,
    ): Pair<File?, Int> {
        val userName = roots.userHome?.name ?: USER_NAME
        val normalized = template.replace('\\', '/').replace("{userName}", userName)
        val match = PLACEHOLDER.find(normalized) ?: return null to 0
        val name = match.groupValues[1]
        val base = base(roots, name, match.groupValues[2], dirs) ?: return null to 0
        val rest = normalized.substring(match.range.last + 1)
        val segments = rest.split('/').filter { it.isNotEmpty() }.map { segment(it) ?: return null to 0 }
        // The forms served before the folder limit existed keep searching as they did.
        val walk = Walk(roots, if (name != "dirOf" && earlierForm(segments)) Int.MAX_VALUE else maxFolders)
        val create = createIfMissing && segments.none { it is Seg.Glob }
        val target = walkPath(walk, base, segments, create)
        if (target == null || walk.exhausted) return null to walk.listed
        return target.takeIf { walk.allowed(it) } to walk.listed
    }

    private fun earlierForm(segments: List<Seg>): Boolean {
        val deep = segments.indexOf(Seg.Deep)
        return segments.all { it is Seg.Name || it == Seg.Star || it == Seg.Deep } &&
            (deep < 0 || segments.subList(deep + 1, segments.size).none { it.isWildcard })
    }

    /** Whether a resolved path could be a file to create: a name holding a pattern character never is. */
    internal fun creatable(file: File): Boolean = '*' !in file.path && '?' !in file.path

    private fun segment(s: String): Seg? {
        NAME_FROM.find(s)?.let { return Seg.NameFrom(it.groupValues[1]) }
        return when {
            s == "." || s.contains('{') || s.contains('}') -> null
            s == ".." -> Seg.Up
            s == "*" -> Seg.Star
            s == "**" -> Seg.Deep
            s.contains('*') || s.contains('?') -> Seg.Glob(glob(s))
            else -> Seg.Name(s)
        }
    }

    private fun glob(s: String): Regex = Regex(
        s.map { c ->
            when (c) {
                '*' -> ".*"
                '?' -> "."
                else -> Regex.escape(c.toString())
            }
        }.joinToString(""),
        RegexOption.IGNORE_CASE,
    )

    private fun base(roots: PathRoots, name: String, arg: String, dirs: Map<Int, File>): File? {
        val home = roots.userHome
        val prefix = roots.prefix
        return when (name) {
            "localAppDataPath" -> home?.let { child(child(it, "AppData"), "Local") }
            "roamingAppDataPath" -> home?.let { child(child(it, "AppData"), "Roaming") }
            "localLowAppDataPath" -> home?.let { child(child(it, "AppData"), "LocalLow") }
            "documentsPath" -> home?.let { child(it, "Documents") }
            "userProfilePath" -> home
            "programDataPath" -> prefix?.let { child(child(it, "drive_c"), "ProgramData") }
            "systemDrive" -> prefix?.let { child(it, "drive_c") }
            "gameInstallPath" -> roots.install
            "steamUserdataPath" -> {
                val account = roots.steamAccountId ?: return null
                val steam = prefix?.let { listOf("drive_c", "Program Files (x86)", "Steam", "userdata").fold(it) { d, s -> child(d, s) } }
                    ?: return null
                child(steam, account.toString())
            }
            "exeDir" -> {
                val install = roots.install ?: return null
                if (arg.isEmpty()) return null
                findExeDir(install, arg)
            }
            "dirOf" -> arg.toIntOrNull()?.let { dirs[it] }?.takeIf { it.isDirectory }
            else -> null
        }
    }

    private fun findExeDir(install: File, exe: String): File? {
        val wanted = exe.replace('\\', '/').substringAfterLast('/')
        var level = listOf(install)
        for (depth in 0..EXE_SEARCH_DEPTH) {
            for (dir in level) {
                if (dir.listFiles()?.any { it.isFile && it.name.equals(wanted, ignoreCase = true) } == true) return dir
            }
            level = level.flatMap { dir -> dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() }.orEmpty() }
            if (level.isEmpty()) break
        }
        return null
    }

    internal fun child(dir: File, name: String): File {
        val exact = File(dir, name)
        if (exact.exists()) return exact
        return dir.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: exact
    }

    /** One named segment: a folder or file name, `..`, or the name a file holds. Null when it cannot be taken. */
    private fun step(walk: Walk, dir: File, seg: Seg): File? = when (seg) {
        is Seg.Name -> walk.child(dir, seg.name)
        Seg.Up -> dir.parentFile?.takeIf { walk.within(it) }
        is Seg.NameFrom -> nameIn(walk, dir, seg.file)?.let { walk.child(dir, it) }
        Seg.Star, Seg.Deep, is Seg.Glob -> null
    }

    private fun named(walk: Walk, start: File, segments: List<Seg>): File? {
        var dir = start
        for (seg in segments) dir = step(walk, dir, seg) ?: return null
        return dir
    }

    private fun walkPath(walk: Walk, start: File, segments: List<Seg>, createIfMissing: Boolean): File? {
        if (segments.none { it.isWildcard }) return named(walk, start, segments)
        return wild(walk, start, segments, createIfMissing)
    }

    /** A path with a wildcard: only a match that exists (or can be created next to an existing folder) counts. */
    private fun wild(walk: Walk, start: File, segments: List<Seg>, createIfMissing: Boolean): File? {
        val at = segments.indexOfFirst { it.isWildcard }
        if (at < 0) {
            val target = named(walk, start, segments) ?: return null
            return target.takeIf { usable(it, createIfMissing) }
        }
        val head = named(walk, start, segments.subList(0, at)) ?: return null
        val rest = segments.subList(at + 1, segments.size)
        return when (val seg = segments[at]) {
            Seg.Deep -> if (rest.any { it.isWildcard }) {
                newestMatch(walk, head, segments.subList(at, segments.size))
            } else {
                deepNewest(walk, head, rest)
            }
            Seg.Star -> {
                val dirs = walk.dirs(head).sortedByDescending { it.lastModified() }
                if (rest.isEmpty()) dirs.firstOrNull() else dirs.firstNotNullOfOrNull { wild(walk, it, rest, createIfMissing) }
            }
            is Seg.Glob -> {
                if (rest.isEmpty()) {
                    walk.list(head).filter { it.isFile && seg.pattern.matches(it.name) && walk.allowed(it) }.maxByOrNull { it.lastModified() }
                } else {
                    walk.dirs(head).filter { seg.pattern.matches(it.name) }.sortedByDescending { it.lastModified() }
                        .firstNotNullOfOrNull { wild(walk, it, rest, createIfMissing) }
                }
            }
            is Seg.Name, Seg.Up, is Seg.NameFrom -> null
        }
    }

    private fun usable(file: File, createIfMissing: Boolean): Boolean =
        file.isFile || (createIfMissing && !file.exists() && file.parentFile?.isDirectory == true)

    private fun deepNewest(walk: Walk, start: File, rest: List<Seg>): File? {
        if (rest.isEmpty()) return null
        val found = mutableListOf<File>()
        var level = listOf(start)
        for (depth in 0..DEEP_SEARCH_DEPTH) {
            for (dir in level) {
                val candidate = named(walk, dir, rest)
                if (candidate?.isFile == true && walk.allowed(candidate)) found += candidate
            }
            if (depth == DEEP_SEARCH_DEPTH) break
            level = level.flatMap { walk.dirs(it) }
            if (level.isEmpty()) break
        }
        return found.maxByOrNull { it.lastModified() }
    }

    /** The newest existing file matching [segments] below [start], every wildcard taking each folder it may. */
    private fun newestMatch(walk: Walk, start: File, segments: List<Seg>): File? {
        val found = mutableListOf<File>()
        collect(walk, start, segments, found)
        return found.distinctBy { it.path }.maxByOrNull { it.lastModified() }
    }

    private fun collect(walk: Walk, dir: File, segments: List<Seg>, found: MutableList<File>) {
        if (segments.isEmpty()) {
            if (dir.isFile && walk.allowed(dir)) found += dir
            return
        }
        val rest = segments.subList(1, segments.size)
        when (val seg = segments[0]) {
            Seg.Deep -> {
                var level = listOf(dir)
                for (depth in 0..DEEP_SEARCH_DEPTH) {
                    level.forEach { collect(walk, it, rest, found) }
                    if (depth == DEEP_SEARCH_DEPTH) break
                    level = level.flatMap { walk.dirs(it) }
                    if (level.isEmpty()) break
                }
            }
            Seg.Star -> walk.dirs(dir).forEach { collect(walk, it, rest, found) }
            is Seg.Glob -> (if (rest.isEmpty()) walk.list(dir).toList() else walk.dirs(dir))
                .filter { seg.pattern.matches(it.name) }.forEach { collect(walk, it, rest, found) }
            is Seg.Name, Seg.Up, is Seg.NameFrom -> step(walk, dir, seg)?.let { collect(walk, it, rest, found) }
        }
    }

    /** The plain folder name on the first line of [fileName] in [dir]; null when the file is missing or holds anything else. */
    private fun nameIn(walk: Walk, dir: File, fileName: String): String? {
        if (!plainName(fileName)) return null
        val file = walk.child(dir, fileName)
        if (!file.isFile || !walk.allowed(file)) return null
        val bytes = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(NAME_FILE_MAX_BYTES)
                var n = 0
                while (n < buf.size) {
                    val read = input.read(buf, n, buf.size - n)
                    if (read < 0) break
                    n += read
                }
                buf.copyOf(n)
            }
        }.getOrNull() ?: return null
        val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val end = text.indexOfFirst { it == '\n' || it == '\r' }
        if (end < 0 && bytes.size == NAME_FILE_MAX_BYTES) return null
        val name = (if (end < 0) text else text.substring(0, end)).trim()
        return name.takeIf { plainName(it) }
    }

    private fun plainName(name: String): Boolean = name.isNotEmpty() && name != "." && name != ".." && !NOT_IN_A_NAME.containsMatchIn(name)

    private fun inside(root: File, file: File): Boolean {
        val rootPath = root.canonicalPath
        val path = file.canonicalPath
        return path.startsWith(rootPath + File.separator)
    }

    private fun bases(roots: PathRoots): List<File> {
        val bases = listOfNotNull(roots.prefix, roots.userHome, roots.install).toMutableList()
        roots.userHome?.listFiles()?.filter { it.isDirectory }?.let { bases += it }
        return bases
    }

    /** Folders under the user home count through their link targets, since Wine links Documents and friends out. */
    fun allowed(roots: PathRoots, file: File): Boolean = bases(roots).any { inside(it, file) }
}
