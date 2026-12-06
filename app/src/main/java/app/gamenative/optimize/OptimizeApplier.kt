package app.gamenative.optimize

import android.content.Context
import app.gamenative.PluviaApp
import app.gamenative.api.SuggestionConfigKeys
import app.gamenative.api.SupportSuggestion
import app.gamenative.display.GamescopeScalingFilter
import app.gamenative.display.GamescopeSettings
import app.gamenative.powercontrol.PowerCap
import app.gamenative.powercontrol.PowerManager
import app.gamenative.ui.component.parsePositiveFpsLimit
import app.gamenative.ui.screen.support.SupportSuggestionApplier
import app.gamenative.ui.screen.support.WineRegistryText
import app.gamenative.utils.ContainerUtils
import com.winlator.container.Container
import com.winlator.container.ContainerData
import com.winlator.core.KeyValueSet
import com.winlator.core.envvars.EnvVars
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

sealed class ApplyOutcome {
    /**
     * [appliedOps] and [skippedOps] count file keys and registry values; a relative rung skips those already lower (a step with a distance: those with nowhere to go),
     * any rung the only_existing keys its file lacks. [detail] says why each key was skipped ([OptimizeApplier.OpCount.detail]).
     */
    data class Applied(val levers: List<JSONObject>, val appliedOps: Int = 0, val skippedOps: Int = 0, val detail: JSONObject? = null) : ApplyOutcome()

    /**
     * Every key was already at or below its target, or absent from its file with only_existing, or its file was not
     * there ([missingFiles] of the rung's files): nothing was written.
     */
    data class NoOp(val skippedOps: Int, val missingFiles: Int = 0, val detail: JSONObject? = null) : ApplyOutcome()

    data class Failed(val leversOk: Int, val failedIndex: Int, val reason: String) : ApplyOutcome()

    /** Nothing was written and nothing should be recorded; the rung can be asked for again later. */
    data class Deferred(val reason: String) : ApplyOutcome()
}

/** Applies a rung's levers all-or-nothing, keeping what each lever needs to be taken off again. */
object OptimizeApplier {

    const val SOURCE = "optimize"
    private val SCREEN_SIZE = Regex("^[0-9]{2,5}x[0-9]{2,5}$")

    private class LeverFailure(message: String) : Exception(message)

    const val SKIP_ABSENT = "absent"
    const val SKIP_NOT_LOWER = "not_lower"
    const val SKIP_AT_FLOOR = "at_floor"
    const val SKIP_UNREADABLE = "unreadable"
    const val SKIP_UNWRITABLE = "unwritable"
    const val SKIP_NO_FILE = "no_file"
    const val SKIP_UNSUPPORTED = "unsupported"

    const val MAX_SKIPPED_KEYS = 64

    /** Keys written and skipped, why each skipped one was, and per file or registry lever what was found and done. */
    internal class OpCount(var applied: Int = 0, var skipped: Int = 0, var missing: Int = 0) {
        val reasons = LinkedHashMap<String, Int>()
        val files = JSONArray()
        val skippedKeys = JSONArray()

        fun skip(lever: Int, section: String?, key: String, reason: String) {
            skipped++
            reasons[reason] = (reasons[reason] ?: 0) + 1
            if (skippedKeys.length() < MAX_SKIPPED_KEYS) {
                skippedKeys.put(
                    JSONObject().put("lever", lever).put("section", section ?: JSONObject.NULL).put("key", key).put("reason", reason),
                )
            }
        }

        /**
         * [path] is the lever's served path, [candidate] the index in its served candidate order of the one that led to
         * the file and [foundPath] that served candidate, both null when there is none. Paths are the served templates,
         * never resolved.
         */
        fun file(
            lever: Int,
            found: Boolean,
            created: Boolean,
            applied: Int,
            skipped: Int,
            candidate: Int? = null,
            path: String? = null,
            foundPath: String? = null,
        ) {
            files.put(
                JSONObject().put("lever", lever).put("found", found).put("created", created).put("applied", applied).put("skipped", skipped).apply {
                    if (path != null) put("path", path)
                    if (candidate != null) put("candidate", candidate)
                    if (foundPath != null) put("found_path", foundPath)
                },
            )
        }

        /** The outcome's optional apply fields: skipped_reasons, files and skipped_keys; null when there is nothing to say. */
        fun detail(): JSONObject? = JSONObject().apply {
            if (reasons.isNotEmpty()) put("skipped_reasons", JSONObject().apply { reasons.forEach { (k, v) -> put(k, v) } })
            if (files.length() > 0) put("files", files)
            if (skippedKeys.length() > 0) put("skipped_keys", skippedKeys)
        }.takeIf { it.length() > 0 }
    }

    /** A kept lever checked before a launch: the [record] to keep, how many keys the game had [reset], and whether its file is kept read-only. */
    data class Reverified(val record: JSONObject, val reset: Int, val readOnly: Boolean)

    suspend fun apply(
        context: Context,
        container: Container,
        roots: PathRoots,
        rungDir: File,
        rung: Rung,
        nowMillis: Long = System.currentTimeMillis(),
        reapply: Boolean = false,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): ApplyOutcome = withContext(Dispatchers.IO) {
        if (PluviaApp.xEnvironment != null) return@withContext ApplyOutcome.Deferred("game running")
        if (!reapply && rung.isExpired(nowMillis)) return@withContext ApplyOutcome.Deferred("expired")
        if (rung.levers.isEmpty()) return@withContext ApplyOutcome.Failed(0, -1, "no levers")
        rung.levers.indexOfFirst { it is Lever.Unknown }.takeIf { it >= 0 }?.let {
            return@withContext ApplyOutcome.Failed(0, it, "unknown lever ${rung.levers[it].type}")
        }
        val fileLever = rung.levers.indexOfFirst { it is Lever.EngineFile || it is Lever.Registry }
        if (fileLever >= 0) {
            val anticheat = OptimizeFiles.anticheat(container) ?: return@withContext ApplyOutcome.Deferred("game files not scanned yet")
            if (anticheat.isNotEmpty()) return@withContext ApplyOutcome.Failed(0, fileLever, "anti-cheat ${anticheat.joinToString()}")
        }

        rungDir.deleteRecursively()
        rungDir.mkdirs()
        val applied = mutableListOf<JSONObject>()
        val count = OpCount()
        val dirs = mutableMapOf<Int, File>()
        withContext(NonCancellable) {
            for ((i, lever) in rung.levers.withIndex()) {
                try {
                    applied += when (lever) {
                        is Lever.EngineFile -> applyFile(i, lever, roots, rungDir, rung.relative, count, dirs) ?: continue
                        is Lever.Registry -> applyRegistry(i, lever, container, rung.relative, count) ?: continue
                        is Lever.ContainerSet -> applyContainer(i, lever, context, container, onProgress)
                        // The bionic Turnip and wrapper are built without driconf files; Mesa still reads each option
                        // from an env var of the same name.
                        is Lever.Drirc -> if (Container.GLIBC.equals(container.containerVariant, ignoreCase = true)) {
                            applyDrirc(i, lever, container, rungDir)
                        } else {
                            val env = Lever.ContainerSet(lever.options.map { "envVars.${it.first}" to it.second })
                            applyContainer(i, env, context, container, onProgress)
                        }
                        is Lever.PowerCap -> applyPowerCap(i, lever, container, count) ?: continue
                        is Lever.Unknown -> throw LeverFailure("unknown lever")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag("Optimize").w(e, "Lever $i of ${rung.rungId} failed, taking the others off")
                    OptimizeReverter.revertLevers(context, container, applied)
                    rungDir.deleteRecursively()
                    return@withContext ApplyOutcome.Failed(i, i, e.message ?: e.javaClass.simpleName)
                }
            }
            if (applied.isEmpty() && (count.skipped > 0 || count.missing > 0)) {
                rungDir.deleteRecursively()
                ApplyOutcome.NoOp(count.skipped, count.missing, count.detail())
            } else {
                ApplyOutcome.Applied(applied, count.applied, count.skipped, count.detail())
            }
        }
    }

    /**
     * The file a lever writes: the first of its path and its alternatives that leads to an existing file (the newest of
     * those with [Lever.EngineFile.pickNewest]), else (when it may create the file) the first that leads to a missing
     * file in a folder that exists. [dirs] holds the folders of the files earlier levers of the rung resolved to. Null when none does.
     */
    internal fun leverFile(roots: PathRoots, lever: Lever.EngineFile, dirs: Map<Int, File> = emptyMap()): File? = leverTarget(roots, lever, dirs)?.file

    /** The file [leverFile] picks and the index of the candidate it came from. */
    internal data class LeverTarget(val file: File, val candidate: Int)

    internal fun leverTarget(roots: PathRoots, lever: Lever.EngineFile, dirs: Map<Int, File> = emptyMap()): LeverTarget? {
        var toCreate: LeverTarget? = null
        var newest: LeverTarget? = null
        for ((i, candidate) in lever.candidates.withIndex()) {
            val file = OptimizePaths.resolve(roots, candidate, lever.createIfMissing, dirs) ?: continue
            val creatable = lever.createIfMissing && !file.exists() && file.parentFile?.isDirectory == true && OptimizePaths.creatable(file)
            if (!file.isFile && !creatable) continue
            if (creatable) {
                if (toCreate == null) toCreate = LeverTarget(file, i)
            } else if (!lever.pickNewest) {
                return LeverTarget(file, i)
            } else if (newest == null || file.lastModified() > newest.file.lastModified()) {
                newest = LeverTarget(file, i)
            }
        }
        return newest ?: toCreate
    }

    /** Why a relative op with a distance has nothing to write: its value is off the ladder and not above the target, or there is no level to go to. */
    private fun stepSkip(current: String?, ladder: List<String?>, lowerIs: String?, down: Int): String =
        if (down != 0 && current != null && OptimizeRelative.levelOf(current, ladder, lowerIs) == null) SKIP_NOT_LOWER else SKIP_AT_FLOOR

    private fun quoted(s: String) = s.length >= 2 && s.startsWith('"') && s.endsWith('"')

    /**
     * An ini value the file keeps in double quotes (`speed="1.000000"`) is compared without them and written with them,
     * unless the op's value carries its own quotes.
     */
    private fun inQuotes(format: ConfigFormat, current: String?, op: FileOp): Boolean {
        val value = op.value ?: return false
        return format === IniFormat && current != null && quoted(current) && !quoted(value) && '"' !in value
    }

    /** [op] with its value in quotes when the file keeps that key's value in quotes. */
    private fun quotedLike(format: ConfigFormat, text: String, op: FileOp): FileOp =
        if (inQuotes(format, if (text.isBlank()) null else format.read(text, op), op)) op.copy(value = "\"${op.value}\"") else op

    /** The op to write for [op] (retargeted for a distance), or null and why it is skipped. */
    private fun decide(format: ConfigFormat, text: String, op: FileOp, relative: Boolean): Pair<FileOp?, String?> {
        val distance = op.down?.takeIf { !op.isDelete && op.ladder != null }
        if (!op.onlyExisting && distance == null && (!relative || op.isDelete)) return op to null
        val read = if (text.isBlank()) null else format.read(text, op)
        val present = read != null || (text.isNotBlank() && format.has(text, op))
        // A relative step never adds a key to a JSON file unless the op says so: a key that is not there is not
        // where the game reads its settings.
        val existingOnly = op.onlyExisting || (relative && format === JsonFormat && !op.create && !op.isDelete)
        if (!present && existingOnly) return null to SKIP_ABSENT
        if (op.isDelete) return op to null
        if (present && read == null) return null to SKIP_UNREADABLE
        val current = (if (inQuotes(format, read, op)) read!!.substring(1, read.length - 1) else read) ?: op.default
        return when {
            distance != null -> {
                val ladder = op.ladder!!
                OptimizeRelative.retarget(current, op.value!!, ladder, op.lowerIs, distance)?.let { op.copy(value = it) to null }
                    ?: (null to stepSkip(current, ladder, op.lowerIs, distance))
            }
            !relative -> op to null
            OptimizeRelative.shouldApply(current, op.value!!, op.ladder, op.lowerIs) -> op to null
            else -> null to SKIP_NOT_LOWER
        }
    }

    /**
     * Null when nothing was written: every op was skipped (relative or only_existing), or the file is not there and the
     * lever may not create it (its ops count as skipped and the file as missing, so the rung reports nothing to write
     * rather than failing). Each skipped op is counted with its reason in [count]. The folder of the file found or to
     * be created goes into [dirs] under [index], for the levers after it.
     */
    internal fun applyFile(
        index: Int,
        lever: Lever.EngineFile,
        roots: PathRoots,
        rungDir: File,
        relative: Boolean,
        count: OpCount,
        dirs: MutableMap<Int, File> = mutableMapOf(),
    ): JSONObject? {
        val format = ConfigFormats.forName(lever.format) ?: throw LeverFailure("unknown format ${lever.format}")
        val target = leverTarget(roots, lever, dirs)
        if (target == null || (!target.file.isFile && (!lever.createIfMissing || target.file.parentFile?.isDirectory != true))) {
            count.missing++
            lever.ops.forEach { count.skip(index, it.section, it.key, SKIP_NO_FILE) }
            count.file(index, found = false, created = false, applied = 0, skipped = lever.ops.size, path = lever.path)
            Timber.tag("Optimize").i("Lever $index: no file at ${lever.candidates.joinToString()}; ${lever.ops.size} ops skipped (no_file)")
            return null
        }
        val file = target.file
        if (file.isDirectory) throw LeverFailure("path is a folder")
        file.parentFile?.let { dirs[index] = it }
        val existed = file.isFile
        val wasWritable = !existed || file.canWrite()
        val bytes = if (existed) file.readBytes() else ByteArray(0)
        val codec = if (existed) TextCodecs.codecFor(bytes, lever.encoding) else TextCodecs.forNewFile(lever.encoding)
        val text = TextCodecs.decode(bytes, codec)
        // A served ini value may carry the file's comment ("1 ; on (1) or off (0)"): it is compared and written bare.
        val served = if (format === IniFormat) lever.ops.map { IniFormat.bareOp(it) } else lever.ops
        val decided = served.map { op ->
            val (kept, reason) = decide(format, text, op, relative)
            op to (kept?.let { quotedLike(format, text, it) } to reason)
        }
        val ops = ConfigFormats.writableOps(format, text, decided.mapNotNull { it.second.first })
        val skips = decided.mapNotNull { (op, d) ->
            val (kept, reason) = d
            when {
                kept == null -> op to (reason ?: SKIP_UNWRITABLE)
                ops.none { it === kept } -> op to if (text.isNotBlank() && format.has(text, kept)) SKIP_UNWRITABLE else SKIP_ABSENT
                else -> null
            }
        }
        skips.forEach { (op, reason) -> count.skip(index, op.section, op.key, reason) }
        count.applied += ops.size
        val created = !existed && ops.isNotEmpty()
        val chosen = target.candidate.takeIf { existed || created }
        count.file(
            index, found = existed, created = created, applied = ops.size, skipped = skips.size,
            candidate = chosen, path = lever.path, foundPath = chosen?.let { lever.candidates[it] },
        )
        val why = skips.groupingBy { it.second }.eachCount().entries.joinToString { "${it.key} ${it.value}" }
        Timber.tag("Optimize").i("Lever $index: ${file.absolutePath} exists=$existed, ${ops.size} applied, ${skips.size} skipped${if (why.isEmpty()) "" else " ($why)"}")
        if (ops.isEmpty()) return null
        val keys = JSONArray()
        ops.distinctBy { it.section to it.key }.forEach { op ->
            val prior = if (text.isBlank()) null else format.read(text, op)
            val last = ops.last { it.section == op.section && it.key == op.key }
            keys.put(
                JSONObject().apply {
                    put("section", op.section)
                    put("key", op.key)
                    put("prior", prior ?: JSONObject.NULL)
                    put("op", last.op)
                    put("value", last.value ?: JSONObject.NULL)
                    if (format === IniFormat && !last.isDelete && op.section.isNotEmpty() && op.section != IniFormat.ANY_SECTION &&
                        !IniFormat.hasSection(text, op.section)
                    ) {
                        put("created_section", true)
                    }
                },
            )
        }
        val newBytes = TextCodecs.encode(ConfigFormats.applyVerified(format, text, ops), codec)
        val backup = File(rungDir, "files/$index")
        if (existed) {
            backup.parentFile?.mkdirs()
            backup.writeBytes(bytes)
        }
        if (existed && !wasWritable) file.setWritable(true)
        OptimizeFiles.atomicWrite(file, newBytes)
        val written = file.readBytes()
        if (!written.contentEquals(newBytes)) {
            if (existed) OptimizeFiles.atomicWrite(file, bytes) else file.delete()
            if (existed && !wasWritable) file.setWritable(false, false)
            throw LeverFailure("file did not take")
        }
        if ((lever.readOnly || !wasWritable) && !file.setWritable(false, false)) Timber.tag("Optimize").w("Could not make ${file.name} read-only")
        return JSONObject().apply {
            put("type", Lever.TYPE_ENGINE_FILE)
            put("index", index)
            put("path", file.absolutePath)
            put("format", lever.format)
            put("encoding", lever.encoding)
            put("existed", existed)
            put("backup", if (existed) backup.absolutePath else JSONObject.NULL)
            put("sha_before", if (existed) OptimizeFiles.sha256(bytes) else JSONObject.NULL)
            put("sha_after", OptimizeFiles.sha256(written))
            put("keys", keys)
            put("read_only", lever.readOnly)
            put("was_writable", wasWritable)
        }
    }

    /**
     * Puts back the keys of a kept file or registry lever that the game has reset since it was written. The original
     * backup and priors stay, so taking the rung off still restores what the game had before. Null for other levers,
     * and when there is nothing to compare against.
     */
    /** Rechecks a kept lever [record], leaving out the keys in [skip] that a newer step writes. */
    internal fun reverify(container: Container, record: JSONObject, lever: Lever?, skip: Set<String> = emptySet()): Reverified? = when (record.optString("type")) {
        Lever.TYPE_ENGINE_FILE -> reverifyFile(record, lever, skip)
        Lever.TYPE_REGISTRY -> reverifyRegistry(OptimizeFiles.userHive(container), record, lever, skip)
        else -> null
    }

    internal fun reverifyFile(record: JSONObject, lever: Lever?, skip: Set<String> = emptySet()): Reverified? {
        val file = File(record.getString("path"))
        if (!file.isFile) return null
        val format = ConfigFormats.forName(record.optString("format")) ?: return null
        val path = record.getString("path")
        val written = OptimizeDrift.writtenOps(record, lever)?.filter { OptimizeDrift.fileKeyId(path, it) !in skip } ?: return null
        val readOnly = record.optBoolean("read_only", false)
        val keepReadOnly = readOnly || !record.optBoolean("was_writable", true)
        val bytes = file.readBytes()
        val codec = TextCodecs.codecFor(bytes, record.optString("encoding", "default"))
        val text = TextCodecs.decode(bytes, codec)
        val drifted = OptimizeDrift.fileDrift(format, text, written).let { ConfigFormats.writableOps(format, text, it) }
        if (drifted.isEmpty()) {
            if (keepReadOnly && file.canWrite()) file.setWritable(false, false)
            return Reverified(record, 0, readOnly)
        }
        val newBytes = TextCodecs.encode(ConfigFormats.applyVerified(format, text, drifted), codec)
        if (!file.canWrite()) file.setWritable(true)
        OptimizeFiles.atomicWrite(file, newBytes)
        val after = file.readBytes()
        if (!after.contentEquals(newBytes)) throw LeverFailure("file did not take")
        if (keepReadOnly) file.setWritable(false, false)
        return Reverified(JSONObject(record.toString()).put("sha_after", OptimizeFiles.sha256(after)), drifted.size, readOnly)
    }

    internal fun reverifyRegistry(hive: File, record: JSONObject, lever: Lever?, skip: Set<String> = emptySet()): Reverified? {
        if (!hive.isFile) return null
        val text = OptimizeFiles.readHive(hive)
        val key = record.getString("key")
        val drifted = OptimizeDrift.registryDrift(text, record).filter { OptimizeDrift.registryKeyId(key, it) !in skip }
        if (drifted.isEmpty()) return Reverified(record, 0, false)
        val entries = record.optJSONArray("values").objects()
        val values = (lever as? Lever.Registry)?.values.orEmpty()
        val changes = drifted.mapNotNull { name ->
            val entry = entries.first { it.getString("name") == name }
            val raw = when {
                entry.isNull("applied") -> null
                entry.has("raw") && !entry.isNull("raw") -> entry.getString("raw")
                else -> values.lastOrNull { it.name.equals(name, ignoreCase = true) && !it.delete }
                    ?.let { OptimizeFiles.encodeRegistryValue(it.type!!, it.data!!) } ?: return@mapNotNull null
            }
            WineRegistryText.Change(name, raw)
        }
        if (changes.isEmpty()) return Reverified(record, 0, false)
        OptimizeFiles.writeHive(hive, WineRegistryText.merge(text, key, changes, System.currentTimeMillis()).text)
        if (OptimizeDrift.registryDrift(OptimizeFiles.readHive(hive), record).any { name -> changes.any { it.name == name } }) {
            throw LeverFailure("registry values did not take")
        }
        return Reverified(record, changes.size, false)
    }

    /** Glibc Mesa reads $HOME/.drirc, and the guest HOME resolves to the container root. */
    private fun applyDrirc(index: Int, lever: Lever.Drirc, container: Container, rungDir: File): JSONObject {
        val file = OptimizeFiles.drirc(container)
        if (file.isDirectory) throw LeverFailure("drirc is a folder")
        val existed = file.isFile
        val bytes = if (existed) file.readBytes() else ByteArray(0)
        val merged = Driconf.merge(bytes.toString(Charsets.UTF_8), lever.executable, lever.options)
        val newBytes = merged.text.toByteArray(Charsets.UTF_8)
        val backup = File(rungDir, "files/$index")
        if (existed) {
            backup.parentFile?.mkdirs()
            backup.writeBytes(bytes)
        }
        OptimizeFiles.atomicWrite(file, newBytes)
        val written = file.readBytes()
        val now = runCatching { Driconf.read(written.toString(Charsets.UTF_8), lever.executable) }.getOrNull()
        if (!written.contentEquals(newBytes) || now == null || lever.options.any { (name, value) -> now[name] != value }) {
            if (existed) OptimizeFiles.atomicWrite(file, bytes) else file.delete()
            throw LeverFailure("drirc did not take")
        }
        return JSONObject().apply {
            put("type", Lever.TYPE_DRIRC)
            put("index", index)
            put("path", file.absolutePath)
            put("executable", lever.executable ?: JSONObject.NULL)
            put("existed", existed)
            put("backup", if (existed) backup.absolutePath else JSONObject.NULL)
            put("sha_before", if (existed) OptimizeFiles.sha256(bytes) else JSONObject.NULL)
            put("sha_after", OptimizeFiles.sha256(written))
            put(
                "keys",
                JSONArray().apply {
                    merged.priors.forEach { (name, prior) -> put(JSONObject().put("name", name).put("prior", prior ?: JSONObject.NULL)) }
                },
            )
        }
    }

    /** Stores the power setting for the next session; null, counted as skipped, when the device cannot apply it. */
    internal fun applyPowerCap(
        index: Int,
        lever: Lever.PowerCap,
        container: Container,
        count: OpCount,
        domains: Set<String> = PowerManager.powerCapDomains(),
    ): JSONObject? {
        val steps = lever.steps.filterKeys { it in domains }
        if (steps.isEmpty()) {
            count.skip(index, null, lever.steps.keys.sorted().joinToString(","), SKIP_UNSUPPORTED)
            return null
        }
        val prior = container.getExtra(PowerCap.EXTRA, "").takeIf { it.isNotEmpty() }
        val record = JSONObject().apply {
            put("type", Lever.TYPE_POWER_CAP)
            put("index", index)
            put("prior", prior ?: JSONObject.NULL)
        }
        container.putExtra(PowerCap.EXTRA, PowerCap.encode(steps))
        container.saveData()
        if (PowerCap.decode(container.getExtra(PowerCap.EXTRA, "")) != steps) {
            OptimizeReverter.revertPowerCap(container, record)
            throw LeverFailure("power setting did not take")
        }
        count.applied++
        return record
    }

    /** Null when a relative rung skipped every value of the lever and nothing was written. */
    private suspend fun applyRegistry(index: Int, lever: Lever.Registry, container: Container, relative: Boolean, count: OpCount): JSONObject? {
        if (!lever.hive.equals("HKCU", ignoreCase = true)) throw LeverFailure("hive ${lever.hive} not allowed")
        if (!lever.key.startsWith("Software\\", ignoreCase = true)) throw LeverFailure("key outside Software")
        val hive = OptimizeFiles.userHive(container)
        if (!hive.isFile) throw LeverFailure("user.reg missing")
        val values = if (!relative && lever.values.none { it.down != null }) {
            lever.values
        } else {
            val now = WineRegistryText.read(OptimizeFiles.readHive(hive), lever.key, lever.values.map { it.name })
            lever.values.mapNotNull { v ->
                if (v.delete) return@mapNotNull v
                val current = now[v.name]?.let { OptimizeFiles.decodeRegistryValue(v.type!!, it) }
                val distance = v.down?.takeIf { v.ladder != null }
                val (kept, reason) = when {
                    distance != null -> {
                        val ladder = v.ladder!!
                        OptimizeRelative.retarget(current, v.data!!, ladder, v.lowerIs, distance)?.let { v.copy(data = it) to null }
                            ?: (null to stepSkip(current, ladder, v.lowerIs, distance))
                    }
                    !relative -> v to null
                    OptimizeRelative.shouldApply(current, v.data!!, v.ladder, v.lowerIs) -> v to null
                    else -> null to SKIP_NOT_LOWER
                }
                if (kept == null) count.skip(index, null, v.name, reason ?: SKIP_NOT_LOWER)
                kept
            }
        }
        count.applied += values.size
        val skippedHere = lever.values.size - values.size
        if (values.isEmpty()) {
            count.file(index, found = true, created = false, applied = 0, skipped = skippedHere)
            Timber.tag("Optimize").i("Lever $index: registry ${lever.key}, 0 applied, $skippedHere skipped")
            return null
        }
        val changes = values.map { v ->
            WineRegistryText.Change(v.name, if (v.delete) null else OptimizeFiles.encodeRegistryValue(v.type!!, v.data!!))
        }
        val merged = WineRegistryText.merge(OptimizeFiles.readHive(hive), lever.key, changes, System.currentTimeMillis())
        count.file(index, found = merged.sectionExisted, created = !merged.sectionExisted, applied = values.size, skipped = skippedHere)
        Timber.tag("Optimize").i("Lever $index: registry ${lever.key}, ${values.size} applied, $skippedHere skipped")
        val record = JSONObject().apply {
            put("type", Lever.TYPE_REGISTRY)
            put("index", index)
            put("hive", "HKCU")
            put("key", lever.key)
            put("section_existed", merged.sectionExisted)
            put(
                "values",
                JSONArray().apply {
                    merged.priors.forEachIndexed { i, prior ->
                        put(
                            JSONObject().apply {
                                put("name", prior.name)
                                put("prior", prior.lines?.let { JSONArray(it) } ?: JSONObject.NULL)
                                put("applied", changes[i].raw?.let { WineRegistryText.canonical(it) } ?: JSONObject.NULL)
                                put("raw", changes[i].raw ?: JSONObject.NULL)
                            },
                        )
                    }
                },
            )
        }
        OptimizeFiles.writeHive(hive, merged.text)
        val check = WineRegistryText.read(OptimizeFiles.readHive(hive), lever.key, changes.map { it.name })
        changes.forEach { change ->
            val now = check[change.name]
            val ok = if (change.raw == null) {
                now == null
            } else {
                now != null && WineRegistryText.canonical(now) == WineRegistryText.canonical(change.raw)
            }
            if (!ok) {
                OptimizeReverter.revertLevers(null, container, listOf(record))
                throw LeverFailure("registry value ${change.name} did not take")
            }
        }
        return record
    }

    const val DXVK_CONFIG_KEY = "envVars.DXVK_CONFIG"
    private val DXVK_VALUE = Regex("^[^;\"\\[\\x00-\\x1f\\x7f]{1,128}$")

    /**
     * A dxwrapperConfig sub-key named like a DXVK option ("dxvk.numCompilerThreads"). DXVKHelper only turns its own
     * keys into DXVK settings, so these go into the container's DXVK_CONFIG instead, which DXVK reads last.
     */
    internal fun isDxvkOption(key: String): Boolean = key.startsWith("dxwrapperConfig.") && key.substringAfter('.').contains('.')

    private fun dxvkKey(part: String): String? = part.indexOf('=').takeIf { it > 0 }?.let { part.substring(0, it).trim() }

    /** A DXVK_CONFIG value's entries, and where its first per-exe section starts. */
    private fun dxvkGlobalParts(config: String): Pair<MutableList<String>, Int> {
        val parts = config.split(';').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        val firstSection = parts.indexOfFirst { it.startsWith("[") }.takeIf { it >= 0 } ?: parts.size
        return parts to firstSection
    }

    internal fun dxvkConfigGet(config: String, name: String): String? {
        val (parts, globalEnd) = dxvkGlobalParts(config)
        val part = parts.subList(0, globalEnd).lastOrNull { dxvkKey(it) == name } ?: return null
        return part.substringAfter('=').trim().removeSurrounding("\"")
    }

    /**
     * Sets or, for a null [value], removes [name] in a DXVK_CONFIG value, keeping every other entry as it was. The
     * entry is written `name=value`, no spaces around '=' and no quotes: the form DXVK reads from the environment.
     */
    internal fun dxvkConfigPut(config: String, name: String, value: String?): String {
        val (parts, globalEnd) = dxvkGlobalParts(config)
        val at = parts.subList(0, globalEnd).indexOfFirst { dxvkKey(it) == name }
        val entry = value?.let { "$name=$it" }
        when {
            entry == null -> if (at >= 0) parts.removeAt(at)
            at >= 0 -> parts[at] = entry
            else -> parts.add(globalEnd, entry)
        }
        return parts.joinToString(";")
    }

    /** Gamescope's upscale filter (linear, nearest, pixel, fsr, sgsr, nis), the container extra the QuickMenu writes. */
    const val SCALING_FILTER_KEY = GamescopeSettings.EXTRA_FILTER

    /** Gamescope's output size ("off", "device" or "WxH"), the container extra the Graphics tab writes. */
    const val OUTPUT_RESOLUTION_KEY = GamescopeSettings.EXTRA_OUTPUT_RESOLUTION

    /** Container keys stored as container extras, written and restored directly. */
    val EXTRA_KEYS = setOf(SCALING_FILTER_KEY, OUTPUT_RESOLUTION_KEY)

    /** [value] as an extra key stores it: a known filter id or output size, lower case; null when it is not one. */
    internal fun extraValue(key: String, value: String): String? {
        val v = value.trim().lowercase()
        return when (key) {
            SCALING_FILTER_KEY -> GamescopeScalingFilter.fromId(v)?.id
            OUTPUT_RESOLUTION_KEY -> v.takeIf {
                it == GamescopeSettings.OUTPUT_RESOLUTION_OFF || it == GamescopeSettings.OUTPUT_RESOLUTION_DEVICE || SCREEN_SIZE.matches(it)
            }
            else -> null
        }
    }

    /** The graphics driver's present mode; the launch derives MESA_VK_WSI_PRESENT_MODE from it. */
    const val PRESENT_MODE_KEY = "graphicsDriverConfig.presentMode"
    val PRESENT_MODES = setOf("fifo", "mailbox", "immediate")

    /** A container key as the server may send it, in the form the container stores: a bare presentMode is the driver's. */
    internal fun canonicalContainerKey(key: String): String = when {
        key == "presentMode" -> PRESENT_MODE_KEY
        key.startsWith("extras.") && key.removePrefix("extras.") in EXTRA_KEYS -> key.removePrefix("extras.")
        else -> key
    }

    /** The global "name = value" entries of a DXVK_CONFIG value a lever sets, quotes taken off; sections are not merged. */
    internal fun dxvkConfigEntries(config: String): List<Pair<String, String>> {
        val (parts, globalEnd) = dxvkGlobalParts(config)
        return parts.subList(0, globalEnd).mapNotNull { part ->
            val name = dxvkKey(part) ?: return@mapNotNull null
            name to part.substringAfter('=').trim().removeSurrounding("\"")
        }
    }

    /**
     * The DXVK options a lever sets, by DXVK name: dxwrapperConfig.dxvk.* keys and the entries of an
     * envVars.DXVK_CONFIG value. Both merge into the container's DXVK_CONFIG; neither replaces it.
     */
    internal fun dxvkOptions(set: List<Pair<String, String>>): List<Pair<String, String>> = set.flatMap { (key, value) ->
        when {
            isDxvkOption(key) -> listOf(key.substringAfter('.') to value)
            key == DXVK_CONFIG_KEY -> dxvkConfigEntries(value).ifEmpty { throw LeverFailure("DXVK_CONFIG has no entries") }
            else -> emptyList()
        }
    }

    /** [prior] DXVK_CONFIG with [options] set in it, every other entry and section kept. */
    internal fun dxvkMerged(prior: String?, options: List<Pair<String, String>>): String =
        options.fold(prior.orEmpty()) { config, (name, value) -> dxvkConfigPut(config, name, value) }

    internal fun liveValue(container: Container, live: ContainerData, key: String): String? =
        when (key) {
            "screenSize" -> container.screenSize
            in EXTRA_KEYS -> container.getExtra(key, "").takeIf { it.isNotEmpty() }
            else -> configValue(live, key)
        }

    internal fun configValue(live: ContainerData, key: String): String? = when {
        isDxvkOption(key) -> configValue(live, DXVK_CONFIG_KEY)?.let { dxvkConfigGet(it, key.substringAfter('.')) }
        key.startsWith("envVars.") -> {
            val env = EnvVars(live.envVars)
            val name = key.substringAfter('.')
            if (env.has(name)) env.get(name) else null
        }
        key.contains('.') -> KeyValueSet(SuggestionConfigKeys.configValueOf(live, key.substringBefore('.')).orEmpty())
            .firstOrNull { it[0] == key.substringAfter('.') }?.get(1)
        else -> SuggestionConfigKeys.configValueOf(live, key)
    }

    internal fun editFor(key: String, value: String?): SupportSuggestionApplier.Edit? = when {
        key.startsWith("envVars.") -> SupportSuggestionApplier.Edit(SupportSuggestion.ENV_KEY, key.substringAfter('.'), value)
        key.contains('.') -> SupportSuggestionApplier.Edit(key, null, value)
        value == null -> null
        else -> SupportSuggestionApplier.Edit(key, null, value)
    }

    internal fun isAllowedContainerKey(key: String): Boolean = when {
        key == "fpsLimit" || key == "screenSize" || key in EXTRA_KEYS -> true
        key.startsWith("envVars.") -> key.length > "envVars.".length
        key.contains('.') -> key.substringBefore('.') in SupportSuggestion.KV_PARENTS
        else -> key in SuggestionConfigKeys.APPLICABLE_CONFIG_KEYS && key != SupportSuggestion.ENV_KEY
    }

    internal fun applyFps(container: Container, value: String) {
        val target = parsePositiveFpsLimit(value.trim())
        if (target == null) {
            if (value.trim() != "0") throw LeverFailure("bad fps limit $value")
            container.putExtra(OptimizeFiles.FPS_LIMITER_ENABLED_EXTRA, false)
        } else {
            container.putExtra(OptimizeFiles.FPS_LIMITER_ENABLED_EXTRA, true)
            container.putExtra(OptimizeFiles.FPS_LIMITER_TARGET_EXTRA, target)
        }
    }

    private suspend fun applyContainer(
        index: Int,
        lever: Lever.ContainerSet,
        context: Context,
        container: Container,
        onProgress: (Float, String) -> Unit,
    ): JSONObject {
        val set = lever.set.map { (key, value) ->
            val canonical = canonicalContainerKey(key)
            canonical to if (canonical in EXTRA_KEYS) extraValue(canonical, value) ?: value else value
        }
        set.firstOrNull { !isAllowedContainerKey(it.first) }?.let { throw LeverFailure("container key ${it.first} not allowed") }
        set.firstOrNull { it.first == "screenSize" && !SCREEN_SIZE.matches(it.second) }?.let { throw LeverFailure("bad screen size") }
        set.firstOrNull { it.first in EXTRA_KEYS && extraValue(it.first, it.second) == null }
            ?.let { throw LeverFailure("bad ${it.first} value ${it.second}") }
        set.firstOrNull { it.first == PRESENT_MODE_KEY && it.second !in PRESENT_MODES }?.let { throw LeverFailure("bad present mode ${it.second}") }
        val dxvk = dxvkOptions(set)
        dxvk.firstOrNull { !DXVK_VALUE.matches(it.second) }?.let { throw LeverFailure("bad DXVK value for ${it.first}") }
        val live = ContainerUtils.toContainerData(container)
        val before = JSONArray()
        val edits = mutableListOf<SupportSuggestionApplier.Edit>()
        for ((key, value) in set) {
            if (isDxvkOption(key) || key == DXVK_CONFIG_KEY) continue
            if (key == "fpsLimit") {
                before.put(
                    JSONObject().apply {
                        put("key", key)
                        put("enabled", container.getExtra(OptimizeFiles.FPS_LIMITER_ENABLED_EXTRA))
                        put("target", container.getExtra(OptimizeFiles.FPS_LIMITER_TARGET_EXTRA))
                    },
                )
                continue
            }
            before.put(
                JSONObject().apply {
                    put("key", key)
                    put("value", liveValue(container, live, key) ?: JSONObject.NULL)
                },
            )
            if (key != "screenSize" && key !in EXTRA_KEYS) editFor(key, value)?.let { edits += it }
        }
        if (dxvk.isNotEmpty()) {
            val prior = configValue(live, DXVK_CONFIG_KEY)
            before.put(JSONObject().put("key", DXVK_CONFIG_KEY).put("value", prior ?: JSONObject.NULL))
            edits += SupportSuggestionApplier.Edit(SupportSuggestion.ENV_KEY, "DXVK_CONFIG", dxvkMerged(prior, dxvk))
        }
        val record = JSONObject().apply {
            put("type", Lever.TYPE_CONTAINER)
            put("index", index)
            put("before", before)
        }
        try {
            if (edits.isNotEmpty()) {
                val result = SupportSuggestionApplier.applyEdits(
                    context = context,
                    container = container,
                    live = live,
                    edits = edits,
                    onProgress = onProgress,
                    beforeSave = {},
                    source = SOURCE,
                )
                if (result != SupportSuggestionApplier.Result.Done) throw LeverFailure("container edit failed: $result")
            }
            var direct = false
            set.forEach { (key, value) ->
                when (key) {
                    "fpsLimit" -> { applyFps(container, value); direct = true }
                    "screenSize" -> { container.screenSize = value; direct = true }
                    in EXTRA_KEYS -> { container.putExtra(key, value); direct = true }
                }
            }
            if (direct) container.saveData()
            val now = ContainerUtils.toContainerData(container)
            set.forEach { (key, value) ->
                if (key == "fpsLimit" || isDxvkOption(key) || key == DXVK_CONFIG_KEY) return@forEach
                if (!liveValue(container, now, key).equals(value, ignoreCase = true)) throw LeverFailure("$key did not take")
            }
            val config = configValue(now, DXVK_CONFIG_KEY).orEmpty()
            dxvk.forEach { (name, value) ->
                if (dxvkConfigGet(config, name) != value) throw LeverFailure("DXVK option $name did not take")
            }
        } catch (e: Exception) {
            OptimizeReverter.revertLevers(context, container, listOf(record))
            throw e
        }
        return record
    }
}
