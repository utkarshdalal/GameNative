package app.gamenative.optimize

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

data class KeptRung(
    val rungId: String,
    val version: String,
    val order: Int,
    val leverClasses: List<String>,
    val appliedAt: Long,
    val levers: List<JSONObject>,
    val baseline: Metrics?,
    val visualCostId: String? = null,
    val visualCostEn: String? = null,
    /** The rung as the server sent it, so it can be put back on after a profile switch; null for rungs kept before v2. */
    val rung: JSONObject? = null,
    /** False while the profile is not the active one and its changes are off the game. */
    val applied: Boolean = true,
    /** The session before the step, the baseline again once the step is undone. */
    val before: Metrics? = null,
    /** Launches in a row on which the game had reset some of the rung's file or registry keys. */
    val resetCount: Int = 0,
    /** The game kept resetting a read-only file; reported as did_not_take, still kept. */
    val unstable: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("rung_id", rungId)
        put("version", version)
        put("order", order)
        put("lever_classes", JSONArray(leverClasses))
        put("applied_at", appliedAt)
        put("levers", JSONArray().apply { levers.forEach { put(it) } })
        put("baseline", baseline?.toJson() ?: JSONObject.NULL)
        visualCostId?.let { put("visual_cost_id", it) }
        visualCostEn?.let { put("visual_cost_en", it) }
        rung?.let { put("rung", it) }
        put("applied", applied)
        before?.let { put("before", it.toJson()) }
        if (resetCount > 0) put("reset_count", resetCount)
        if (unstable) put("unstable", true)
    }

    companion object {
        fun fromJson(o: JSONObject): KeptRung? {
            val id = o.optStringOrNull("rung_id") ?: return null
            return KeptRung(
                rungId = id,
                version = o.optStringOrNull("version").orEmpty(),
                order = o.optInt("order", 0),
                leverClasses = o.optJSONArray("lever_classes").strings(),
                appliedAt = o.optLong("applied_at", 0L),
                levers = o.optJSONArray("levers").objects(),
                baseline = Metrics.fromJson(o.optJSONObject("baseline")),
                visualCostId = o.optStringOrNull("visual_cost_id"),
                visualCostEn = o.optStringOrNull("visual_cost_en"),
                rung = o.optJSONObject("rung"),
                applied = o.optBoolean("applied", true),
                before = Metrics.fromJson(o.optJSONObject("before")),
                resetCount = o.optInt("reset_count", 0),
                unstable = o.optBoolean("unstable", false),
            )
        }
    }
}

data class PendingRung(
    val rung: Rung,
    val appliedAt: Long,
    val baseline: Metrics?,
    val shortSessions: Int,
    val levers: List<JSONObject>,
    /** Result the rung was judged with when it still has to be taken off before the next launch. */
    val revert: String? = null,
    /** File keys and registry values written, and those a relative rung left because they were already lower. */
    val appliedOps: Int? = null,
    val skippedOps: Int? = null,
    /** When a game session started with this step on trial; cleared once a session is judged. Set means judging never ran. */
    val trialStartedAt: Long? = null,
    /** Trial launches in a row that were never judged and left no sign of a crash. */
    val unjudged: Int = 0,
    /** Judged trial starts in a row that never showed the game's window. */
    val noWindowStarts: Int = 0,
    /** The apply report's optional fields (skipped_reasons, files, skipped_keys), sent with the judged outcome. */
    val applyDetail: JSONObject? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("rung", rung.raw)
        put("applied_at", appliedAt)
        put("baseline", baseline?.toJson() ?: JSONObject.NULL)
        put("short_sessions", shortSessions)
        put("levers", JSONArray().apply { levers.forEach { put(it) } })
        revert?.let { put("revert", it) }
        appliedOps?.let { put("applied_ops", it) }
        skippedOps?.let { put("skipped_ops", it) }
        trialStartedAt?.let { put("trial_started_at", it) }
        if (unjudged > 0) put("unjudged", unjudged)
        if (noWindowStarts > 0) put("no_window_starts", noWindowStarts)
        applyDetail?.let { put("apply_detail", it) }
    }

    fun toKept(newBaseline: Metrics?): KeptRung = KeptRung(
        rungId = rung.rungId,
        version = rung.version,
        order = rung.order,
        leverClasses = rung.leverClasses,
        appliedAt = appliedAt,
        levers = levers,
        baseline = newBaseline,
        visualCostId = rung.visualCostId,
        visualCostEn = rung.visualCostEn,
        rung = rung.raw,
        before = baseline,
    )

    companion object {
        fun fromJson(o: JSONObject?): PendingRung? {
            if (o == null) return null
            val rung = Rung.parse(o.optJSONObject("rung")) ?: return null
            return PendingRung(
                rung = rung,
                appliedAt = o.optLong("applied_at", 0L),
                baseline = Metrics.fromJson(o.optJSONObject("baseline")),
                shortSessions = o.optInt("short_sessions", 0),
                levers = o.optJSONArray("levers").objects(),
                revert = o.optStringOrNull("revert"),
                appliedOps = o.optIntOrNull("applied_ops"),
                skippedOps = o.optIntOrNull("skipped_ops"),
                trialStartedAt = o.optLongOrNull("trial_started_at"),
                unjudged = o.optInt("unjudged", 0),
                noWindowStarts = o.optInt("no_window_starts", 0),
                applyDetail = o.optJSONObject("apply_detail"),
            )
        }
    }
}

/**
 * A settings step whose files the game has not created yet in this container. Until [reported] it is neither applied
 * nor reported, and is tried again before each launch; [sessions] counts the sessions long enough to judge played
 * meanwhile. Once [reported] (file_missing), it is kept to notice the files appearing: an ended ladder then asks again
 * ([reopened], once).
 */
data class HeldRung(
    val rung: Rung,
    val heldAt: Long,
    val sessions: Int = 0,
    val reported: Boolean = false,
    val reopened: Boolean = false,
) {
    /** True when [other] is this step again: the same rung or a retry of it, or the same settings step number. */
    fun sameStep(other: Rung): Boolean =
        retryBase(other.rungId) == retryBase(rung.rungId) ||
            settingsStep(other.rungId, other.raw)?.let { it == settingsStep(rung.rungId, rung.raw) } == true

    fun toJson(): JSONObject = JSONObject().apply {
        put("rung", rung.raw)
        put("held_at", heldAt)
        put("sessions", sessions)
        if (reported) put("reported", true)
        if (reopened) put("reopened", true)
    }

    companion object {
        fun fromJson(o: JSONObject?): HeldRung? {
            val rung = Rung.parse(o?.optJSONObject("rung")) ?: return null
            return HeldRung(rung, o!!.optLong("held_at", 0L), o.optInt("sessions", 0), o.optBoolean("reported", false), o.optBoolean("reopened", false))
        }
    }
}

data class TriedRung(val rungId: String, val version: String, val result: String, val reason: String? = null) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("rung_id", rungId)
        put("version", version)
        put("result", result)
        reason?.let { put("judge_reason", it) }
    }

    companion object {
        fun fromJson(o: JSONObject): TriedRung? {
            val id = o.optStringOrNull("rung_id") ?: return null
            return TriedRung(id, o.optStringOrNull("version").orEmpty(), o.optString("result"), o.optStringOrNull("judge_reason"))
        }
    }
}

data class SkippedRung(val rungId: String, val version: String, val reason: String) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("rung_id", rungId)
        put("version", version)
        put("reason", reason)
    }

    companion object {
        fun fromJson(o: JSONObject): SkippedRung? {
            val id = o.optStringOrNull("rung_id") ?: return null
            return SkippedRung(id, o.optStringOrNull("version").orEmpty(), o.optStringOrNull("reason").orEmpty())
        }
    }
}

enum class LadderState(val wireId: String) {
    IDLE("idle"),
    TRYING("trying"),
    PAUSED("paused"),
    DONE("done"),
    EXHAUSTED("exhausted"),

    /** The server has no safe change for the game yet; nothing is asked until [NoRuleHold] lets go. */
    WAITING("waiting"),
    ;

    companion object {
        fun fromWire(id: String?): LadderState = entries.firstOrNull { it.wireId == id } ?: IDLE
    }
}

/** One profile's ladder: what it kept, what it is trying and what it already tried. Kept across profile switches. */
data class ProfileLadder(
    val state: LadderState = LadderState.IDLE,
    val kept: List<KeptRung> = emptyList(),
    val pending: PendingRung? = null,
    val tried: List<TriedRung> = emptyList(),
    val noChangeStreak: Int = 0,
    /** Metrics of the last session on the current settings when the latest run record no longer reflects them. */
    val baselineOverride: Metrics? = null,
    val lastStatus: String? = null,
    /** Rungs the server offered that were not applied and never will be; the next request lists them. */
    val skipped: List<SkippedRung> = emptyList(),
    /** A settings step waiting for the game to create its files. */
    val held: HeldRung? = null,
    /** Asked again because a step's settings files may be there now: an end answer shows no second end card. */
    val quietEnd: Boolean = false,
    /** An ended ladder with a file_missing step already asked again once after a played session. */
    val filesRechecked: Boolean = false,
) {
    val hasApplied: Boolean get() = pending != null || kept.any { it.applied }

    /** True when [rung] makes a change this profile already kept or tried; [repeatReason] says why. */
    fun repeats(rung: Rung): Boolean = repeatReason(rung) != null

    /** Why [rung] repeats a change this ladder already kept or tried, or null when it is new. */
    fun repeatReason(rung: Rung): String? {
        // A step whose files were not there was never applied: the server may offer it again once they can be.
        val done = this.tried.filter { it.result != OptimizeJudge.FILE_MISSING }
        if (rung.version.isNotEmpty() && (kept.any { it.version == rung.version } || done.any { it.version == rung.version })) {
            return "version ${rung.version} already kept/tried"
        }
        if (kept.any { it.rungId == rung.rungId }) return "already kept"
        if (done.any { it.rungId == rung.rungId }) return "already tried"
        if (skipped.any { it.rungId == rung.rungId }) return "already skipped"
        // A step number is one level of the game's settings ladder whatever the phase: each level is tried once.
        val step = settingsStep(rung.rungId, rung.raw)?.takeUnless { rung.recovery }
        if (step != null) {
            if (kept.any { settingsStep(it.rungId, it.rung) == step }) return "step $step already kept"
            if (done.any { settingsStep(it.rungId, null) == step }) return "step $step already tried"
            if (skipped.any { settingsStep(it.rungId, null) == step }) return "step $step already skipped"
        }
        val levers = canonicalJson(rung.raw.optJSONArray("levers"))
        return if (kept.any { k -> k.rung?.let { canonicalJson(it.optJSONArray("levers")) == levers } == true }) "same levers already kept" else null
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("state", state.wireId)
        put("kept", JSONArray().apply { kept.forEach { put(it.toJson()) } })
        put("pending", pending?.toJson() ?: JSONObject.NULL)
        put("tried", JSONArray().apply { tried.forEach { put(it.toJson()) } })
        put("no_change_streak", noChangeStreak)
        put("baseline_override", baselineOverride?.toJson() ?: JSONObject.NULL)
        lastStatus?.let { put("last_status", it) }
        if (skipped.isNotEmpty()) put("skipped", JSONArray().apply { skipped.forEach { put(it.toJson()) } })
        held?.let { put("held", it.toJson()) }
        if (quietEnd) put("quiet_end", true)
        if (filesRechecked) put("files_rechecked", true)
    }

    companion object {
        fun fromJson(o: JSONObject): ProfileLadder = ProfileLadder(
            state = LadderState.fromWire(o.optStringOrNull("state")),
            kept = o.optJSONArray("kept").objects().mapNotNull { KeptRung.fromJson(it) },
            pending = PendingRung.fromJson(o.optJSONObject("pending")),
            tried = o.optJSONArray("tried").objects().mapNotNull { TriedRung.fromJson(it) },
            noChangeStreak = o.optInt("no_change_streak", 0),
            baselineOverride = Metrics.fromJson(o.optJSONObject("baseline_override")),
            lastStatus = o.optStringOrNull("last_status"),
            skipped = o.optJSONArray("skipped").objects().mapNotNull { SkippedRung.fromJson(it) },
            held = HeldRung.fromJson(o.optJSONObject("held")),
            quietEnd = o.optBoolean("quiet_end", false),
            filesRechecked = o.optBoolean("files_rechecked", false),
        )
    }
}

private val SETTINGS_STEP = Regex("""\.s(\d+)$""")
private val RETRY = Regex("""\.retry\d+$""")

/** The id a re-offered step (`<id>.retry<N>`) was first offered under; other ids as they are. */
internal fun retryBase(rungId: String): String = rungId.replace(RETRY, "")

/** The step number of a settings rung, from its raw step or else its id; null for other rungs. */
internal fun settingsStep(rungId: String, raw: JSONObject?): Int? {
    if (!rungId.startsWith("cfg.")) return null
    raw?.optIntOrNull("step")?.let { return it }
    return SETTINGS_STEP.find(rungId)?.groupValues?.get(1)?.toIntOrNull()
}

/** JSON text with object keys sorted at every level, so equal values compare equal whatever order they were written in. */
internal fun canonicalJson(value: Any?): String = when (value) {
    null, JSONObject.NULL -> "null"
    is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonicalJson(value.opt(it)) }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.opt(it)) }
    is String -> JSONObject.quote(value)
    else -> value.toString()
}

/** The container settings a next-rung answer was asked for; an answer is only used while they still hold. */
data class PrefetchKey(val executablePath: String, val dxwrapper: String, val fpsLimit: Int)

/** A next-rung answer fetched ahead of the launch that uses it: at exit, or after a launch that stopped waiting. */
data class PrefetchedRung(
    val rung: Rung,
    val fetchedAt: Long,
    val profile: OptimizeProfile,
    val key: PrefetchKey,
    /** Ids of the changes that were on when it was asked for. */
    val kept: List<String>,
    /** The server rules build that answered. */
    val rulesVersion: String? = null,
    /** It was asked for with ladder.prefer "cap", after a yes to the cap question. */
    val capAsked: Boolean = false,
) {
    /** Stale: no rules build said (an answer from before rules versions), or not the build of the newest server answer. */
    fun staleRules(lastRulesVersion: String?): Boolean =
        rulesVersion == null || (lastRulesVersion != null && rulesVersion != lastRulesVersion)

    /** [lastRulesVersion] is the rules build of the newest server answer. A cap rung is only used when it was asked for. */
    fun isUsable(nowMillis: Long, profile: OptimizeProfile, key: PrefetchKey, ladder: ProfileLadder, lastRulesVersion: String?): Boolean =
        nowMillis - fetchedAt in 0..MAX_AGE_MS &&
            !staleRules(lastRulesVersion) &&
            (!rung.isFpsCap || capAsked || rung.askFirst == false) &&
            !rung.isExpired(nowMillis) &&
            this.profile == profile &&
            this.key == key &&
            kept == keptIds(ladder) &&
            ladder.tried.none { it.rungId == rung.rungId && it.version == rung.version && it.result != OptimizeJudge.FILE_MISSING } &&
            !ladder.repeats(rung)

    fun toJson(): JSONObject = JSONObject().apply {
        put("rung", rung.raw)
        put("fetched_at", fetchedAt)
        put("profile", profile.wireId)
        put("executable_path", key.executablePath)
        put("dxwrapper", key.dxwrapper)
        put("fps_limit", key.fpsLimit)
        put("kept", JSONArray(kept))
        rulesVersion?.let { put("rules_version", it) }
        if (capAsked) put("cap_asked", true)
    }

    companion object {
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        fun keptIds(ladder: ProfileLadder): List<String> = ladder.kept.filter { it.applied }.map { it.rungId }

        fun fromJson(o: JSONObject?): PrefetchedRung? {
            if (o == null) return null
            val rung = Rung.parse(o.optJSONObject("rung")) ?: return null
            val profile = OptimizeProfile.fromWire(o.optStringOrNull("profile")).takeIf { it != OptimizeProfile.OFF } ?: return null
            return PrefetchedRung(
                rung = rung,
                fetchedAt = o.optLong("fetched_at", 0L),
                profile = profile,
                key = PrefetchKey(o.optString("executable_path"), o.optString("dxwrapper"), o.optInt("fps_limit", 0)),
                kept = o.optJSONArray("kept").strings(),
                rulesVersion = o.optStringOrNull("rules_version"),
                capAsked = o.optBoolean("cap_asked", false),
            )
        }
    }
}

/** A card waiting to be shown once on the game or library screen after a session. */
data class OptimizeCard(
    val kind: String,
    val at: Long,
    val gameName: String? = null,
    val profile: OptimizeProfile? = null,
    val cls: String? = null,
    val rungId: String? = null,
    val outcome: String? = null,
    val fpsGainPct: Int? = null,
    val stutterDropPct: Int? = null,
    /** The session that produced the card. */
    val metrics: Metrics? = null,
    /** The fps a cap question proposes, or a kept cap holds on an after-card. */
    val capFps: Int? = null,
    /** On an after-card, the session before the step; [metrics] is the session after it. */
    val before: Metrics? = null,
    /** A first or cap card written without the server confirming it has a change for the game (it did not answer). */
    val unverified: Boolean = false,
    /** On an after-card the server judged: its judgement_server deltas, shown in place of the local comparison. */
    val serverDeltas: JSONObject? = null,
    /** On a first card: the frame rate the server expects the game to hold once tuned. */
    val expectedFps: Int? = null,
    /** On an after-card: the server's answer for the next step was that it has none, so there is nothing to keep going to. */
    val nothingNext: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind)
        put("at", at)
        gameName?.let { put("game_name", it) }
        profile?.let { put("profile", it.wireId) }
        cls?.let { put("class", it) }
        rungId?.let { put("rung_id", it) }
        outcome?.let { put("outcome", it) }
        fpsGainPct?.let { put("fps_gain_pct", it) }
        stutterDropPct?.let { put("stutter_drop_pct", it) }
        metrics?.let { put("metrics", it.toJson()) }
        capFps?.let { put("cap_fps", it) }
        before?.let { put("before", it.toJson()) }
        if (unverified) put("unverified", true)
        serverDeltas?.let { put("server_deltas", it) }
        expectedFps?.let { put("expected_fps", it) }
        if (nothingNext) put("nothing_next", true)
    }

    /** Equality ignores [serverDeltas]' identity: two cards with the same deltas text are the same card. */
    override fun equals(other: Any?): Boolean =
        other is OptimizeCard && copy(serverDeltas = null).fields() == other.copy(serverDeltas = null).fields() &&
            serverDeltas?.toString() == other.serverDeltas?.toString()

    override fun hashCode(): Int = copy(serverDeltas = null).fields().hashCode()

    private fun fields(): List<Any?> = listOf(kind, at, gameName, profile, cls, rungId, outcome, fpsGainPct, stutterDropPct, metrics, capFps, before, unverified, expectedFps, nothingNext)

    companion object {
        const val FIRST = "first"
        const val HELPED = "helped"
        const val NO_CHANGE = "no_change"
        const val WORSE = "worse"
        const val EXHAUSTED = "exhausted"
        const val DONE = "done"
        const val ENTITLEMENT = "entitlement"
        /** Asks whether to hold the game at [capFps]. */
        const val CAP = "cap"
        /** The server has no safe change for the game yet; it is checked again later. */
        const val NO_RULE = "no_rule"

        /** The session was too short to judge the step on trial; it stays on, and the card says how long to play. */
        const val SHORT = "short"

        const val OUTCOME_FPS = "fps"
        const val OUTCOME_STUTTER = "stutter"
        const val OUTCOME_STABLE = "stable"
        const val OUTCOME_COOLER = "cooler"

        /** On a worse card: the step crashed the game or kept it from reaching gameplay, and was taken off. */
        const val OUTCOME_CRASH = "crash"

        fun fromJson(o: JSONObject?): OptimizeCard? {
            if (o == null) return null
            val kind = o.optStringOrNull("kind") ?: return null
            return OptimizeCard(
                kind = kind,
                at = o.optLong("at", 0L),
                gameName = o.optStringOrNull("game_name"),
                profile = o.optStringOrNull("profile")?.let { OptimizeProfile.fromWire(it) }?.takeIf { it != OptimizeProfile.OFF },
                cls = o.optStringOrNull("class"),
                rungId = o.optStringOrNull("rung_id"),
                outcome = o.optStringOrNull("outcome"),
                fpsGainPct = o.optIntOrNull("fps_gain_pct"),
                stutterDropPct = o.optIntOrNull("stutter_drop_pct"),
                metrics = Metrics.fromJson(o.optJSONObject("metrics")),
                capFps = o.optIntOrNull("cap_fps"),
                before = Metrics.fromJson(o.optJSONObject("before")),
                unverified = o.optBoolean("unverified", false),
                serverDeltas = o.optJSONObject("server_deltas"),
                expectedFps = o.optIntOrNull("expected_fps"),
                nothingNext = o.optBoolean("nothing_next", false),
            )
        }
    }
}

/**
 * The server answered no_rule or not_settings for the game: no first card and no next-rung request until [untilMillis],
 * or until the server's rules build is no longer [rulesVersion].
 */
data class NoRuleHold(val untilMillis: Long, val rulesVersion: String?, val status: String) {
    /** [currentRulesVersion] is the newest rules build any answer carried; null compares by time alone. */
    fun holds(nowMillis: Long, currentRulesVersion: String?): Boolean =
        nowMillis < untilMillis && (currentRulesVersion == null || rulesVersion == null || currentRulesVersion == rulesVersion)

    fun toJson(): JSONObject = JSONObject().apply {
        put("until", untilMillis)
        put("rules_version", rulesVersion ?: JSONObject.NULL)
        put("status", status)
    }

    companion object {
        const val DEFAULT_RETRY_SEC = 7 * 24 * 60 * 60

        fun of(response: NextRungResponse, nowMillis: Long): NoRuleHold = NoRuleHold(
            nowMillis + (response.retryAfterSec ?: DEFAULT_RETRY_SEC) * 1000L,
            response.effectiveRulesVersion,
            response.status,
        )

        fun fromJson(o: JSONObject?): NoRuleHold? {
            if (o == null || !o.has("until")) return null
            return NoRuleHold(o.optLong("until", 0L), o.optStringOrNull("rules_version"), o.optString("status"))
        }
    }
}

/** "Not now": no first card until [untilMillis], unless a session runs worse than [metrics]. */
data class CardSuppression(val untilMillis: Long, val metrics: Metrics?) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("until", untilMillis)
        put("metrics", metrics?.toJson() ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(o: JSONObject?): CardSuppression? {
            if (o == null || !o.has("until")) return null
            return CardSuppression(o.optLong("until", 0L), Metrics.fromJson(o.optJSONObject("metrics")))
        }
    }
}

data class OptimizeLocalState(
    val activeProfile: OptimizeProfile? = null,
    val profiles: Map<OptimizeProfile, ProfileLadder> = emptyMap(),
    val never: Boolean = false,
    val card: OptimizeCard? = null,
    val suppression: CardSuppression? = null,
    val cardAction: String? = null,
    val entitlement: Entitlement? = null,
    val entitlementCheckedAt: Long = 0L,
    val outcomeQueue: List<JSONObject> = emptyList(),
    val prefetched: PrefetchedRung? = null,
    /** One-shot: the user said yes to the cap question, so the next next-rung request sends ladder.prefer "cap". */
    val capPreferred: Boolean = false,
    /** No cap question before this time ("Not now"). */
    val capSnoozedUntil: Long = 0L,
    /** The cap rung the question was last about; once declined, requests list it as skipped while the snooze lasts. */
    val capQuestionRung: SkippedRung? = null,
    /** The rules build of the newest server answer; a prefetched rung from another build is not used. */
    val lastRulesVersion: String? = null,
    /** The server had nothing for the game; set while it is not asked again. */
    val noRule: NoRuleHold? = null,
    /** How GPU work per frame followed the pixels of the last judged resolution step (verdict gpu_work_scaling). */
    val gpuWorkScaling: Double? = null,
    /** The rules build this game was last asked about at exit for a session its verdict alone would leave no card. */
    val exitAskedRulesVersion: String? = null,
) {
    val active: ProfileLadder? get() = activeProfile?.let { profiles[it] }

    val hasChanges: Boolean get() = profiles.values.any { it.hasApplied }

    fun ladder(profile: OptimizeProfile): ProfileLadder = profiles[profile] ?: ProfileLadder()

    fun withLadder(profile: OptimizeProfile, ladder: ProfileLadder): OptimizeLocalState = copy(profiles = profiles + (profile to ladder))

    fun toJson(): JSONObject = JSONObject().apply {
        put("v", VERSION)
        put("active_profile", activeProfile?.wireId ?: JSONObject.NULL)
        put("profiles", JSONObject().apply { profiles.forEach { (profile, ladder) -> put(profile.wireId, ladder.toJson()) } })
        put("never", never)
        put("card_pending", card?.toJson() ?: JSONObject.NULL)
        put("suppression", suppression?.toJson() ?: JSONObject.NULL)
        put("card_action", cardAction ?: JSONObject.NULL)
        put("entitlement", entitlement?.toJson() ?: JSONObject.NULL)
        put("entitlement_checked_at", entitlementCheckedAt)
        put("outcome_queue", JSONArray().apply { outcomeQueue.forEach { put(it) } })
        prefetched?.let { put("prefetched", it.toJson()) }
        if (capPreferred) put("ladder_prefer", PREFER_CAP)
        if (capSnoozedUntil > 0) put("cap_snoozed_until", capSnoozedUntil)
        capQuestionRung?.let { put("cap_question_rung", it.toJson()) }
        lastRulesVersion?.let { put("last_rules_version", it) }
        noRule?.let { put("no_rule", it.toJson()) }
        gpuWorkScaling?.let { put("gpu_work_scaling", it) }
        exitAskedRulesVersion?.let { put("exit_asked_rules_version", it) }
    }

    companion object {
        const val VERSION = 2
        const val MAX_QUEUE = 50
        const val MAX_TRIED = 200
        const val PREFER_CAP = "cap"

        private fun profileOf(id: String?): OptimizeProfile? = OptimizeProfile.fromWire(id).takeIf { it != OptimizeProfile.OFF }

        fun fromJson(o: JSONObject): OptimizeLocalState {
            if (o.optInt("v", 1) < 2 || !o.has("profiles")) return fromV1(o)
            val profilesJson = o.optJSONObject("profiles") ?: JSONObject()
            val profiles = buildMap<OptimizeProfile, ProfileLadder> {
                profilesJson.keys().forEach { key ->
                    val profile = profileOf(key) ?: return@forEach
                    profilesJson.optJSONObject(key)?.let { put(profile, ProfileLadder.fromJson(it)) }
                }
            }
            return OptimizeLocalState(
                activeProfile = profileOf(o.optStringOrNull("active_profile")),
                profiles = profiles,
                never = o.optBoolean("never", false),
                card = OptimizeCard.fromJson(o.optJSONObject("card_pending")),
                suppression = CardSuppression.fromJson(o.optJSONObject("suppression")),
                cardAction = o.optStringOrNull("card_action"),
                entitlement = Entitlement.fromJson(o.optJSONObject("entitlement")),
                entitlementCheckedAt = o.optLong("entitlement_checked_at", 0L),
                outcomeQueue = o.optJSONArray("outcome_queue").objects(),
                prefetched = PrefetchedRung.fromJson(o.optJSONObject("prefetched")),
                capPreferred = o.optStringOrNull("ladder_prefer") == PREFER_CAP,
                capSnoozedUntil = o.optLong("cap_snoozed_until", 0L),
                capQuestionRung = o.optJSONObject("cap_question_rung")?.let { SkippedRung.fromJson(it) },
                lastRulesVersion = o.optStringOrNull("last_rules_version"),
                noRule = NoRuleHold.fromJson(o.optJSONObject("no_rule")),
                gpuWorkScaling = o.optDoubleOrNull("gpu_work_scaling")?.coerceIn(OptimizeJudge.GPU_WORK_SCALING_MIN, OptimizeJudge.GPU_WORK_SCALING_MAX),
                exitAskedRulesVersion = o.optStringOrNull("exit_asked_rules_version"),
            )
        }

        /** v1 had one profile with one ladder; it becomes the active profile, still trying. */
        fun fromV1(o: JSONObject): OptimizeLocalState {
            val queue = o.optJSONArray("outcome_queue").objects()
            val kept = o.optJSONArray("kept").objects().mapNotNull { KeptRung.fromJson(it) }
            val pending = PendingRung.fromJson(o.optJSONObject("pending"))
            val profile = profileOf(o.optStringOrNull("profile"))
                ?: return OptimizeLocalState(outcomeQueue = queue)
            val lastStatus = o.optStringOrNull("last_status")
            val ladder = ProfileLadder(
                state = if (lastStatus == NextRungResponse.STATUS_EXHAUSTED && pending == null) LadderState.EXHAUSTED else LadderState.TRYING,
                kept = kept,
                pending = pending,
                tried = o.optJSONArray("tried").objects().mapNotNull { TriedRung.fromJson(it) },
                baselineOverride = Metrics.fromJson(o.optJSONObject("baseline_override")),
                lastStatus = lastStatus,
            )
            return OptimizeLocalState(activeProfile = profile, profiles = mapOf(profile to ladder), outcomeQueue = queue)
        }
    }
}

/** Reads and writes `<rootDir>/.gamenative/optimize/state.json`. Callers hold [OptimizeController.mutex]. */
class OptimizeStore(rootDir: File) {
    val dir = File(rootDir, ".gamenative/optimize")
    val file = File(dir, "state.json")

    fun read(): OptimizeLocalState {
        if (!file.isFile) return OptimizeLocalState()
        return try {
            OptimizeLocalState.fromJson(JSONObject(file.readText()))
        } catch (e: Exception) {
            Timber.tag("Optimize").w(e, "state.json unreadable, starting fresh")
            OptimizeLocalState()
        }
    }

    fun write(state: OptimizeLocalState) {
        dir.mkdirs()
        val tmp = File(dir, "state.json.tmp")
        tmp.writeText(state.toJson().toString())
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun safe(rungId: String): String = rungId.replace(Regex("[^A-Za-z0-9._-]"), "_")

    fun rungDir(profile: OptimizeProfile, rungId: String): File = File(dir, "${profile.wireId}-${safe(rungId)}")

    /** Drops a rung's backups, including where v1 kept them. */
    fun dropRungDir(profile: OptimizeProfile, rungId: String) {
        rungDir(profile, rungId).deleteRecursively()
        File(dir, safe(rungId)).takeIf { it.isDirectory }?.deleteRecursively()
    }
}
