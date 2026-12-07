use crate::queue_delay::{delay_offset, QueueDelay, RttProber, QUEUE_GAIN, TARGET_QUEUE_MS};
use crate::store_dl::steam::cdn_client::{auth_status, AsyncCdnClient, AsyncFetchError, CdnClient, CdnConnection, FetchFailKind};
use crate::store_dl::steam::content_manifest::{ChunkData, ContentManifest};
use crate::store_dl::steam::depot_chunk::process_depot_chunk;
use crate::store_dl::steam::pb::ccontentserverdirectory::CContentServerDirectoryServerInfo;
use futures_util::stream::FuturesUnordered;
use futures_util::StreamExt;
use std::collections::{HashMap, HashSet, VecDeque};
use std::fs::{self, File, OpenOptions};
use std::future::Future;
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::task::Poll;
use std::thread;
use std::time::{Duration, Instant};
use tokio::sync::{Notify, Semaphore};

pub const DEPOT_FILE_FLAG_EXECUTABLE: u32 = 32;
pub const DEPOT_FILE_FLAG_DIRECTORY: u32 = 64;
pub const DEPOT_FILE_FLAG_SYMLINK: u32 = 512;
pub const MAX_CHUNK_ATTEMPTS: u32 = 5;
pub const SLOW_CHUNK_ROTATE_THRESHOLD_SECS: u64 = 8;
pub const SLOW_CHUNK_ROTATE_CONSECUTIVE_LIMIT: u32 = 3;

/// Floor for the in-flight byte budget — the pre-r4 fixed value, so no depot ever gets *less*
/// buffered memory than it had before the budget started scaling. See [`inflight_budget_bytes`].
pub const FETCH_INFLIGHT_BUDGET_FLOOR_BYTES: u64 = 24 * 1024 * 1024;

/// Hard ceiling for the in-flight byte budget. This is THE OOM guard (the #408 class): the budget
/// bounds outstanding chunk RESERVATIONS (dispatch → copy-complete), and every outstanding chunk
/// holds RAM — raw on the wire, or decoded bytes queued in its file's OrderedWriter (decoded can
/// exceed the raw reserve, so worst-case RAM is ~2× the budget). 256 MiB exists because the old
/// 96 MiB cap equalled the Blazing window size exactly: zero cushion meant every writer/head-of-line
/// jitter paused the fetch driver (the r4 stall class, seen on-device as constant budget_stalls).
/// The writer drains at card speed (measured 178 MB/s), so the queue only approaches the cap when
/// the network outruns the disk by a wide margin — the budget is the valve that then slows fetch.
pub const FETCH_INFLIGHT_BUDGET_HARD_CAP_BYTES: u64 = 256 * 1024 * 1024;

/// Assumed RAW (on-the-wire, still-compressed) size of one chunk when sizing the budget. Steam
/// chunks are ~1 MiB; this is the same nominal [`NOMINAL_CHUNK_RESERVE_BYTES`] uses at dispatch.
pub const TYPICAL_CHUNK_BYTES: u64 = NOMINAL_CHUNK_RESERVE_BYTES;

/// Headroom the budget carries over "one chunk per window slot" (3/2 = 1.5×), as a rational so the
/// arithmetic stays integer. The window is a count of concurrent *requests*; a slot's bytes are held
/// from DISPATCH until its WRITE completes, so at any instant some slots hold a fetched-but-not-yet-
/// written chunk while others hold a reservation for a fetch still on the wire. 1.5× covers that
/// overlap (and the occasional above-nominal chunk) without doubling the memory bound.
pub const BUDGET_HEADROOM_NUM: u64 = 3;
pub const BUDGET_HEADROOM_DEN: u64 = 2;

/// Byte budget for the *compressed* chunk bytes buffered in the fetch→process channel, scaled to the
/// window ceiling this depot can actually reach.
///
/// The decouple channel is bounded by BYTES, not chunk count: a count cap makes in-flight memory
/// swing wildly with chunk size (a 4-chunk cap is ~4 MB for 1 MB chunks but ~120 MB for 30 MB
/// chunks). Budgeting bytes keeps the heap bounded regardless of game size (the #408 OOM class) while
/// giving the fetch pool bandwidth-delay-product headroom so the socket stays busy while process
/// workers decompress+write.
///
/// r4: the r3 device run proved a fixed 24 MiB budget becomes the binding constraint the moment the
/// adaptive window works — a Blazing depot on a 1 Gbps line grew the window to 42 but the budget
/// admitted only ~24 chunks, so `in_flight` stalled at 23–28 with `budget_stalls` in the hundreds
/// and `host_stalls=0`. A budget that refuses slots the window has already decided are safe is not a
/// memory guard, it is a throttle. So the budget now scales WITH the same effective ceiling
/// [`window_bounds`] computes (tier ∧ hosts×per-host-cap ∧ hard cap) and is clamped between the old
/// fixed value and a hard cap. Low tiers are unaffected (Slow/Medium land on the floor); a fast link
/// gets a budget that stops binding before the window does.
///
/// Budget only the RAW bytes actually queued (reserved at DISPATCH, released on WRITE-COMPLETE); the
/// decoded expansion is transient inside a process worker and never accumulates. See
/// [`budget_admits`] for the single-chunk deadlock guard.
pub fn inflight_budget_bytes(effective_ceiling: usize) -> u64 {
    (effective_ceiling as u64)
        .saturating_mul(TYPICAL_CHUNK_BYTES)
        .saturating_mul(BUDGET_HEADROOM_NUM)
        .saturating_div(BUDGET_HEADROOM_DEN)
        .clamp(
            FETCH_INFLIGHT_BUDGET_FLOOR_BYTES,
            FETCH_INFLIGHT_BUDGET_HARD_CAP_BYTES,
        )
}

/// How often the parallel writer emits a per-server throughput line to the debug log.
const BANDWIDTH_LOG_INTERVAL_MS: u64 = 5_000;

/// Stall watchdog poll cadence (the watchdog itself runs in 100 ms slices so teardown is prompt).
const STALL_POLL: Duration = Duration::from_secs(5);
/// A: zero progress for this long → dump the full pipeline state (repeats every STALL_LOG_EVERY
/// while the stall persists). Progress = `bytes_written` advancing (write OR resume-verify).
const STALL_LOG_AFTER: Duration = Duration::from_secs(30);
const STALL_LOG_EVERY: Duration = Duration::from_secs(15);
/// B: the WRITE-side lease deadline. A fetched chunk holds a budget reservation from DISPATCH until
/// COPY-COMPLETE; fetch-side leases already die at the reqwest timeout, but a writer wedged in
/// pwrite (exFAT/FUSE) or an unfillable out-of-order gap holds its reservation FOREVER — the
/// signature being zero completions at err_rate=0 with the fetch window pinned at min. Zero
/// progress for this long is unambiguous (a 16 MiB coalesced pwrite is ~0.1 s on healthy media):
/// abort as a TRANSIENT error ("within timeout") so the store-level auto-retry resumes from the
/// on-disk snapshot instead of hanging forever.
const STALL_ABORT_AFTER: Duration = Duration::from_secs(120);
/// A write-stall dump is one logcat line; cap listed files so a huge depot can't spam it.
const STALL_DUMP_MAX_FILES: usize = 8;

/// Slack below which the free-space guard will not fail (guards against small statvfs imprecision).
const FREE_SPACE_MARGIN_BYTES: u64 = 64 * 1024 * 1024;

// ─── B2b async-fetch tuning ────────────────────────────────────────────────────────────────────
// The window/host/back-off knobs for the adaptive concurrency fetch driver. The important behaviours
// are structural (slow-start ramp → hold at plateau → back off on REAL errors, per-host cap, hard
// byte budget), not the exact numbers.
//
// r3 retune: the first device run pinned the window at the floor on a 1 Gbps link. The B2b controller
// shrank on throughput dips and latency jitter (normal CDN noise) as well as on errors, shrank a flat
// −6 on every single error, and only grew when throughput rose >10% in a 700 ms sample. The shrinks
// dominated, so the window ratcheted to the floor and stayed there. r3 makes growth eager and makes
// ERRORS the only shrink signal.

/// Max concurrent requests to any single CDN host. Steam throttles/resets per host, so a big window
/// is reached by spreading across MORE hosts first. Device A/B mapped the optimum: 6 → 25 MB/s,
/// 8 → 33 MB/s (fast hosts scale per-connection: alibaba 3.8 → 13.3), 12 → 25 MB/s (alibaba
/// DILUTED to 7.7 — a per-host shaper engages, and 128-wide windows bufferbloat RTT to 6 s).
/// 8 is the measured sweet spot; the adaptive window still shrinks on the first 429/reset.
pub const PER_HOST_CAP: usize = 8;
/// Initial in-flight window. Slow-start doubles from here, so this only sets how fast the first
/// couple of probes get useful — the ceiling still comes from the tier × hosts clamp.
pub const BOOTSTRAP_WINDOW: usize = 8;
/// Hard safety ceiling on the window regardless of tier (also clamped to distinct-hosts × per-host).
pub const WINDOW_HARD_CAP: usize = 256;
/// The window never shrinks below this (keeps a little pipelining even on a rough link).
pub const WINDOW_MIN_FLOOR: usize = 2;
/// Additive growth step once slow-start has ended (after the first real back-off).
pub const WINDOW_STEP_UP: usize = 4;
/// Slow-start multiplier: until the first back-off the window DOUBLES each healthy probe, so a fast
/// link reaches a useful window in seconds instead of never.
pub const WINDOW_SLOW_START_FACTOR: usize = 2;
/// Proportional shrink on a real error signal (never a flat step: a flat −6 slammed a small window
/// straight to the floor). Always at least −1 while above the floor.
pub const WINDOW_SHRINK_FACTOR: f64 = 0.75;
/// How often the adaptive window re-evaluates. Long enough (vs B2b's 700 ms) that one jittery sample
/// cannot drive a decision; decisions use the EWMA, not the raw sample.
pub const WINDOW_PROBE_INTERVAL_MS: u64 = 2_000;
/// After a back-off, hold the window (no growth) for this long — hysteresis against oscillation.
pub const WINDOW_COOLDOWN_MS: u64 = 3_000;
/// EWMA smoothing for the measured throughput samples (higher = more responsive).
pub const WINDOW_BPS_EWMA_ALPHA: f64 = 0.4;
/// Throughput above `best × (1 + this)` counts as a genuine improvement (keeps slow-start climbing).
pub const WINDOW_IMPROVE_EPS: f64 = 0.05;
/// Throughput below `best × (1 − this)` counts as falling — growth STOPS (hold). It never shrinks:
/// only real errors shrink.
pub const WINDOW_DECLINE_EPS: f64 = 0.15;
/// Error-rate thresholds over one probe window: above HIGH shrinks; growth needs at/below LOW
/// (in between = hold).
pub const WINDOW_ERR_RATE_HIGH: f64 = 0.10;
pub const WINDOW_ERR_RATE_LOW: f64 = 0.05;
/// Congestion shrink: a latency-EWMA this far above the run's MINIMUM latency-EWMA means the
/// window is over the link's real bandwidth-delay product — throughput can't rise, yet every
/// head-of-line chunk pays the bufferbloat delay. This is the shrink the error path can't
/// provide: device runs sat pinned at window 112-120 with err_rate=0.0% and rtt 4-10 s, while
/// the best day parked at ~50 for 33 MB/s. Trigger = 5x (the pathological device gap was
/// 10-20x; 3x false-fired on-device against a ~100-170 ms near-idle baseline — ordinary
/// BDP queuing at full speed legitimately runs 300-600 ms and shrinking there only sawtoothed
/// the window 24→6 with no throughput gain).
pub const WINDOW_LATENCY_CONGESTION_FACTOR: f64 = 5.0;
/// Congestion confirmation: the latency signal alone can't distinguish bufferbloat (queue full,
/// throughput capped) from ordinary BDP queuing (throughput still rising). On-device, HALF the
/// latency-only shrinks fired while throughput was ≥95% of EWMA and climbing — pure queuing.
/// Require the current sample to have DROPPED below this fraction of the throughput EWMA before
/// the shrink fires; a real congestion collapse always costs throughput.
const WINDOW_CONGESTION_BPS_CONFIRM: f64 = 0.9;
/// Don't judge congestion on a handful of completions — cold-start latencies are garbage.
const WINDOW_LATENCY_MIN_SAMPLES: u32 = 32;
/// Errors inside ONE probe interval that trigger an immediate (don't-wait-for-the-probe) shrink. A
/// single stray timeout no longer moves the window; a burst does. A 429 always shrinks immediately.
pub const WINDOW_ERR_BURST_IMMEDIATE: u32 = 3;
/// Consecutive non-improving probes still allowed to grow before declaring a plateau — throughput
/// lags a window change by a probe or two, so one flat sample must not stop the ramp.
pub const WINDOW_PLATEAU_PATIENCE: u32 = 2;
/// Once plateaued, re-arm the ramp this long later (doubling, capped) to re-probe for headroom if the
/// link improved. Bounded re-probing, not a creep: a weak link answers with errors and shrinks back.
pub const WINDOW_PLATEAU_REARM_MS: u64 = 30_000;
pub const WINDOW_PLATEAU_REARM_MAX_MS: u64 = 300_000;
/// Even when the window does not change, emit one `fetch-window` line every N probes so a stuck
/// window explains itself in the log (`reason=` says why it is not moving).
pub const WINDOW_LOG_EVERY_PROBES: u32 = 5;
/// Every Nth exploit dispatch is instead an exploration pick (epsilon-greedy ≈ 1/N) so a
/// demoted-but-recovered host is retried rather than starved forever. (Refinement #5.)
pub const SERVER_EXPLORE_EVERY: u64 = 8;
/// Reservation for a chunk whose compressed size the manifest didn't carry (keeps the byte budget
/// honest at dispatch time). Steam chunks are ~1 MiB.
pub const NOMINAL_CHUNK_RESERVE_BYTES: u64 = 1024 * 1024;
/// While the fetch pipe is busy, process at most this many consecutive verify-skips before yielding
/// the driver back to poll in-flight fetches — keeps a resume's local re-hash from starving the
/// socket. (During a pure verify pass with nothing in flight there is nothing to starve, so the
/// driver blasts straight through.)
pub const VERIFY_YIELD_BATCH: u32 = 256;
/// Extra host cooldown floor when a host answers 429 (rate-limited) — back off harder than a
/// one-off timeout.
pub const RATE_LIMIT_COOLDOWN_MS: u64 = 5_000;

/// Host cooldowns for consecutive "not answering" failures (3 s, 15 s, 60 s).
///
/// A host that times out or refuses to connect is gone, not slow: retrying it on the item backoff
/// ladder (which caps out at a few seconds) just steals slots. Values match the ladder WinNative
/// measured on a mainland connection, minus its 300 s last step - see [`FetchScheduler::on_error`];
/// they are deliberately below WinNative's 300 s top rung so a small pool cannot park itself for
/// minutes.
///
/// This is LIVENESS parking, not congestion control: the adaptive window and its LEDBAT
/// queueing-delay signal (`queue_delay.rs`, 40 ms target) still decide how much is in flight; this
/// only removes a non-answering host from rotation. 5xx/429/404 failures keep the pre-existing item
/// backoff, EWMA demotion and window reaction untouched.
/// Shared with the store engines' `fetch_core.rs` scheduler so both copies use one set of numbers.
pub const HOST_DOWN_COOLDOWNS_MS: [u64; 3] = [3_000, 15_000, 60_000];

/// Sink for engine-side download diagnostics (throughput lines, fallocate fallback notice). Wired by
/// the JNI layer to `android_log("GN_STEAM_DL", …)`; `None` in tests. Must be `Sync` — it is called
/// from the fetch/process pools and the reporter thread.
pub type DepotLogCallback<'a> = &'a (dyn Fn(&str) + Sync);

/// Resume/verify status line — for the UI status row. Args: (file path, 1-based index of the
/// file among the depot's verify candidates, total verify candidates in the depot).
pub type DepotStatusCallback<'a> = &'a (dyn Fn(&str, u32, u32) + Sync);

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct DepotWriteResult {
    pub files_written: u64,
    pub bytes_written: u64,
    pub error: String,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum DepotFileAction {
    Directory { path: String },
    Symlink { path: String, target: String },
    Regular { path: String, size: u64, mode: u32 },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ChunkWriteJob {
    pub file_idx: u32,
    pub chunk_idx: u32,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct DepotWritePlan {
    pub total_bytes: u64,
    pub files_written: u64,
    pub actions: Vec<DepotFileAction>,
    pub chunk_jobs: Vec<ChunkWriteJob>,
    pub worker_count: u32,
}

pub type DepotChunkProgressCallback<'a> = &'a (dyn Fn(u64, u64, bool) + Sync);

/// Synchronous CDN auth-token fetch (JavaSteam `SteamContent.getCDNAuthToken`), called
/// with (depot_id, host) when a host answers 401/403. Returns the token query fragment
/// to append, or None when unavailable. Called from worker threads; must not block
/// indefinitely (the Kotlin implementation bounds the CM round-trip).
pub type CdnAuthTokenRefresher = Arc<dyn Fn(u32, &str) -> Option<String> + Send + Sync>;

#[derive(Clone)]
pub struct DepotWriteOptions<'a> {
    pub cdn_auth_token: &'a str,
    pub timeout: Duration,
    /// Fetch-pool size (network parallelism) = the tier's `maxDownloads`.
    pub max_workers: u32,
    /// Process-pool size (decrypt+decompress+write parallelism) = the tier's `maxDecompress`.
    /// Defaults to [`Self::max_workers`]'s default so existing callers/tests keep their behaviour.
    pub max_process_workers: u32,
    pub cancel: Option<&'a AtomicBool>,
    pub on_progress: Option<DepotChunkProgressCallback<'a>>,
    /// Diagnostics sink (throughput / fetch-window lines). `None` = silent (tests).
    pub log: Option<DepotLogCallback<'a>>,
    /// Resume/verify status sink: fired once per file as its on-disk chunks are re-hashed.
    /// `None` = silent (tests).
    pub status: Option<DepotStatusCallback<'a>>,
    /// 401/403 recovery: fetch a fresh CDN auth token for the rejecting host and retry
    /// once (JavaSteam `requestCDNAuthToken` parity). `None` = no token retry.
    pub auth_token_refresher: Option<&'a CdnAuthTokenRefresher>,
    /// Live ranking of the ASSIGNED CDN servers from the background CDN probe
    /// (`cdn_probe::seed_from_cache` + `spawn_background_probe`); the scheduler reprioritizes
    /// from it mid-download. `None` = cold ranking (learn speeds as chunk completions).
    pub probe_hints: Option<Arc<crate::store_dl::steam::cdn_probe::ProbeHints>>,
    /// File indices ([`unchanged_files`]) this run must NOT touch: their bytes already match the
    /// manifest, so they get no chunk jobs, no re-hash and no finalize. Only the update path sets
    /// it, and only when the previous manifest is known good (see `depot_downloader`).
    pub trusted_files: Option<&'a [u32]>,
    /// `(file_idx, chunk_idx)` pairs ([`unchanged_chunks`]) whose bytes the previous manifest proves
    /// are already on disk: counted as verified without being re-hashed.
    pub trusted_chunks: Option<&'a [(u32, u32)]>,
}

impl Default for DepotWriteOptions<'_> {
    fn default() -> Self {
        Self {
            cdn_auth_token: "",
            timeout: CdnClient::default_timeout(),
            max_workers: 8,
            max_process_workers: 8,
            cancel: None,
            on_progress: None,
            log: None,
            status: None,
            auth_token_refresher: None,
            probe_hints: None,
            trusted_files: None,
            trusted_chunks: None,
        }
    }
}

impl DepotWriteResult {
    pub fn ok(&self) -> bool {
        self.error.is_empty()
    }

    pub fn success(files_written: u64, bytes_written: u64) -> Self {
        Self {
            files_written,
            bytes_written,
            error: String::new(),
        }
    }

    pub fn fail(error: impl Into<String>) -> Self {
        Self {
            error: error.into(),
            ..Default::default()
        }
    }
}

pub fn retry_backoff_millis(attempt: u32) -> u64 {
    if attempt == 0 {
        return 0;
    }
    (300u64 << (attempt - 1)).min(4000)
}

/// Cooldown for the Nth consecutive host-down failure (see [`HOST_DOWN_COOLDOWNS_MS`]); stops at the
/// last rung instead of extrapolating.
pub fn host_down_cooldown_millis(host_down_streak: u32) -> u64 {
    let idx = (host_down_streak.saturating_sub(1) as usize).min(HOST_DOWN_COOLDOWNS_MS.len() - 1);
    HOST_DOWN_COOLDOWNS_MS[idx]
}

pub fn chunk_attempt_server_indices(
    start_server_index: usize,
    server_count: usize,
    attempts: u32,
) -> Vec<usize> {
    if server_count == 0 || attempts == 0 {
        return Vec::new();
    }
    let mut out = Vec::with_capacity(attempts as usize);
    let mut server_index = start_server_index % server_count;
    for attempt in 0..attempts {
        if attempt > 0 && server_count > 1 {
            server_index = (server_index + 1) % server_count;
        }
        out.push(server_index);
    }
    out
}

pub fn should_rotate_after_slow_chunks(consecutive_slow_chunks: u32, server_count: usize) -> bool {
    server_count > 1 && consecutive_slow_chunks >= SLOW_CHUNK_ROTATE_CONSECUTIVE_LIMIT
}

/// Byte-budget admission test for the fetch→process channel. Always admits when nothing is in
/// flight (`in_flight == 0`) so a single chunk LARGER than the whole budget can never deadlock — it
/// simply waits until the channel drains, then goes through alone.
#[inline]
pub fn budget_admits(in_flight: u64, raw_len: u64, budget: u64) -> bool {
    in_flight == 0 || in_flight.saturating_add(raw_len) <= budget
}

/// Which queue entry a dispatch decision took, so the commit step pops exactly that entry.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum JobSource {
    /// `ready[idx]` — a fresh job (0 attempts spent).
    Ready(usize),
    /// `retry[idx]` — a retry whose backoff has elapsed.
    Retry(usize),
}

/// True when `job`'s chunk sits exactly at its file's copy cursor: the one chunk that can
/// unblock that file, and the only job the byte-budget gate admits over budget (it is copied
/// out the moment it lands, freeing itself and draining the chunks parked behind the gap).
fn is_head_of_line(manifest: &ContentManifest, cursors: &[AtomicU64], job: ChunkWriteJob) -> bool {
    manifest
        .files
        .get(job.file_idx as usize)
        .and_then(|f| f.chunks.get(job.chunk_idx as usize))
        .is_some_and(|chunk| {
            cursors
                .get(job.file_idx as usize)
                .is_some_and(|c| c.load(Ordering::Relaxed) == chunk.offset)
        })
}

/// The first dispatchable head-of-line job, preferring `retry` (oldest first) over fresh `ready`
/// jobs. Not-yet-due retries are skipped — their backoff is at most ~4 s, so waiting for one to
/// come due costs at most a probe tick.
fn find_head_of_line_job<F>(
    retry: &VecDeque<PendingChunk>,
    ready: &VecDeque<ChunkWriteJob>,
    now: Instant,
    head_of_line: F,
) -> Option<(ChunkWriteJob, u32, JobSource)>
where
    F: Fn(ChunkWriteJob) -> bool,
{
    if let Some((idx, p)) = retry
        .iter()
        .enumerate()
        .find(|(_, p)| p.not_before <= now && head_of_line(p.job))
    {
        return Some((p.job, p.attempts, JobSource::Retry(idx)));
    }
    ready
        .iter()
        .enumerate()
        .find(|(_, job)| head_of_line(**job))
        .map(|(idx, job)| (*job, 0u32, JobSource::Ready(idx)))
}

/// Byte-budget gate with the head-of-line rescue. `Ok(chosen)` = dispatch it; `Err(())` = the
/// budget refused a job that is NOT head-of-line and no head-of-line job is available, so the
/// caller records a budget stall and waits.
///
/// A picked job is admitted as-is when it fits the budget, or when it IS head-of-line (see the
/// dispatch site). When a NON-head-of-line job is refused, the queue front is simply the wrong
/// job: the budget is full of chunks parked behind some file's cursor gap, and the frontier chunk
/// that would free them may sit anywhere in `retry`/`ready`. Waiting there deadlocks — the budget
/// can only drain by writing past the very gap that chunk fills, and nothing is in flight to free
/// it (device depot 292031: `in_flight=0` with `reserved=191/192MiB`, `budget_stalls` climbing,
/// `host_stalls=0`, frontier chunk behind `retry`'s front). So substitute the head-of-line job:
/// it bypasses the budget by design and is, by definition, the work the writer is blocked on.
fn resolve_budget_gate<F>(
    picked: (ChunkWriteJob, u32, JobSource),
    reserve: u64,
    in_flight: u64,
    budget: u64,
    retry: &VecDeque<PendingChunk>,
    ready: &VecDeque<ChunkWriteJob>,
    now: Instant,
    head_of_line: F,
) -> Result<(ChunkWriteJob, u32, JobSource), ()>
where
    F: Fn(ChunkWriteJob) -> bool + Copy,
{
    if head_of_line(picked.0) || budget_admits(in_flight, reserve, budget) {
        return Ok(picked);
    }
    find_head_of_line_job(retry, ready, now, head_of_line).ok_or(())
}

/// Files whose on-disk bytes will be re-hashed (resume/verify candidates) — the denominator of
/// the UI's `Verifying Files (n/N)` counter.
///
/// A candidate must also have chunks: a preexisting file whose manifest entry has none gets no
/// chunk job, so no writer can ever report it — counting it would leave the counter stuck below
/// its own total (visible since the total is now published before the first chunk).
fn verify_file_total(manifest: &ContentManifest, files: &DepotFiles) -> u32 {
    (0..manifest.files.len())
        .filter(|&i| {
            files.needs_verify(i)
                && !files.all_chunks_trusted(i)
                // Trusted files (update delta) get no jobs, so no writer can report them: counting
                // them would leave the counter permanently below its own total.
                && !files.is_trusted(i)
                && manifest
                    .files
                    .get(i)
                    .is_some_and(|file| !file.chunks.is_empty())
        })
        .count() as u32
}

impl DepotFileAction {
    /// The absolute target path of this action.
    fn path(&self) -> &str {
        match self {
            DepotFileAction::Directory { path }
            | DepotFileAction::Symlink { path, .. }
            | DepotFileAction::Regular { path, .. } => path,
        }
    }
}

/// Case-folded relative-path key for a manifest entry: backslashes normalised, lowercased. Two
/// entries with the same key are the same object on the stores' case-insensitive filesystems (and
/// the writer re-spells to on-disk case anyway), so a case-only rename must NOT count as a removal.
pub fn folded_entry_key(name: &str) -> String {
    name.replace('\\', "/").to_lowercase()
}

/// Files the PREVIOUS manifest listed that `new` does not — the content an update removed.
///
/// Directories are excluded (they are pruned once empty by [`prune_removed_files`]), and every
/// entry of the new manifest — file, directory or symlink — counts as "still present", so a path
/// that merely changed kind is never deleted. Steam's client prunes exactly this set on an update.
pub fn removed_files(previous: &ContentManifest, new: &ContentManifest) -> Vec<String> {
    let present: std::collections::HashSet<String> =
        new.files.iter().map(|f| folded_entry_key(&f.filename)).collect();
    previous
        .files
        .iter()
        .filter(|f| (f.flags & DEPOT_FILE_FLAG_DIRECTORY) == 0)
        .filter(|f| !present.contains(&folded_entry_key(&f.filename)))
        .map(|f| f.filename.clone())
        .collect()
}

/// What a removed-content sweep did, for the log line (and for tests).
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct PruneStats {
    /// Files unlinked.
    pub deleted: u32,
    /// Already gone (a previous attempt, or the user deleted them) — not an error.
    pub missing: u32,
    /// Directories removed because the sweep emptied them.
    pub dirs_pruned: u32,
    /// Paths rejected by the safety rule (absolute / `..`, or a parent that resolves outside the
    /// install root) — never touched.
    pub unsafe_paths: u32,
    /// Paths another depot of the same app still lists: removed from THIS depot's manifest but
    /// owned elsewhere under the shared install dir, so kept.
    pub shared: u32,
    /// Unlink failed for another reason (in use, permissions, IO).
    pub failed: u32,
}

impl PruneStats {
    pub fn line(&self, depot_id: u32) -> String {
        format!(
            "depot-prune depot={depot_id} deleted={} missing={} dirs={} unsafe={} shared={} failed={}",
            self.deleted, self.missing, self.dirs_pruned, self.unsafe_paths, self.shared, self.failed
        )
    }
}

/// Delete `removed` (relative manifest paths) under `target_dir`, then prune any directory the
/// sweep emptied — bounded to `target_dir`. Never fails the run: an unsafe path is skipped, and a
/// failed unlink is counted and logged, because a leftover file is better than a failed update.
/// `protected` holds case-folded paths (`folded_entry_key`) that any depot of the run still
/// installs. Files in it are kept: depots share one install dir, so a path this depot dropped can
/// still belong to another depot that has it installed.
///
/// `retained_dirs` holds the case-folded paths of the directories the NEW manifest still declares:
/// the walk-up stops at one of them, so a directory this build expects is never removed just because
/// the sweep emptied it (a game that needs an empty `Mods/`, `config/`, … to exist).
#[allow(clippy::too_many_arguments)]
pub fn prune_removed_files(
    target_dir: &str,
    removed: &[String],
    protected: &std::collections::HashSet<String>,
    retained_dirs: &std::collections::HashSet<String>,
    log: Option<&(dyn Fn(&str) + Sync)>,
) -> PruneStats {
    let mut stats = PruneStats::default();
    let root = Path::new(target_dir);
    for name in removed {
        if !path_is_safe(name) {
            stats.unsafe_paths += 1;
            continue;
        }
        if protected.contains(&folded_entry_key(name)) {
            stats.shared += 1;
            continue;
        }
        // Re-spell to the on-disk case: the tree the writer built may differ in case from the
        // manifest we are diffing against (`Game/` vs `game/`).
        let rel = crate::store_dl::resolve_existing_case(target_dir, name);
        let path = std::path::PathBuf::from(join_target_path(target_dir, &rel));
        if !path.starts_with(root) {
            stats.unsafe_paths += 1;
            continue;
        }
        // `starts_with` is lexical: if a parent directory inside the install is a symlink pointing
        // out of it, the unlink would follow it. Walk the path from the root instead (no
        // `canonicalize` — see `resolve_within` for why mount aliases make it lie on Android).
        if resolve_within(target_dir, &path.to_string_lossy()).is_err() {
            stats.unsafe_paths += 1;
            if let Some(log) = log {
                log(&format!(
                    "depot-prune: '{}' resolves outside the install dir — kept",
                    path.display()
                ));
            }
            continue;
        }
        match fs::remove_file(&path) {
            Ok(()) => {
                stats.deleted += 1;
                // Walk up, removing only directories this sweep emptied; stop at the first
                // non-empty one (or at the install root).
                let mut dir = path.parent();
                while let Some(current) = dir {
                    if current == root || !current.starts_with(root) {
                        break;
                    }
                    // A directory the new manifest declares is not ours to remove, empty or not.
                    if let Ok(rel) = current.strip_prefix(root) {
                        if retained_dirs.contains(&folded_entry_key(&rel.to_string_lossy())) {
                            break;
                        }
                    }
                    if fs::remove_dir(current).is_err() {
                        break;
                    }
                    stats.dirs_pruned += 1;
                    dir = current.parent();
                }
            }
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => stats.missing += 1,
            Err(err) => {
                stats.failed += 1;
                if let Some(log) = log {
                    log(&format!(
                        "depot-prune: unlink '{}' failed: {err}",
                        path.display()
                    ));
                }
            }
        }
    }
    stats
}

/// Files whose bytes this update does NOT have to touch: present in `previous` with the SAME
/// path, size and content hash as `new`, so the manifest itself proves the on-disk bytes are the
/// ones the new build wants. Steam's client computes the same set and never re-hashes or
/// re-downloads these files — that is why a patch is fast there and why our update used to be
/// slow (it re-hashed the whole install against the new manifest).
///
/// Deliberately conservative, because the caller is trusting these files blindly:
/// - only regular files (`previous` and `new` entries must match on the exact path, so a
///   case-only rename is NOT trusted — the writer re-spells on write and that case is rare);
/// - both content hashes must be present and equal (an empty hash proves nothing);
/// - the size must match too.
///
/// The complement is the delta: everything else is re-hashed against the new manifest as usual,
/// which also covers files the user corrupted (that is what Verify is for).
pub fn unchanged_files(previous: &ContentManifest, new: &ContentManifest) -> Vec<u32> {
    // Exact path -> (size, content hash) of the previous build's regular files.
    let mut before: HashMap<&str, (u64, &[u8])> = HashMap::new();
    for file in &previous.files {
        if (file.flags & DEPOT_FILE_FLAG_DIRECTORY) != 0 || !file.linktarget.is_empty() {
            continue;
        }
        if file.sha_content.is_empty() {
            continue;
        }
        before.insert(file.filename.as_str(), (file.size, file.sha_content.as_slice()));
    }
    new.files
        .iter()
        .enumerate()
        .filter(|(_, file)| {
            (file.flags & DEPOT_FILE_FLAG_DIRECTORY) == 0
                && file.linktarget.is_empty()
                && !file.sha_content.is_empty()
        })
        .filter(|(_, file)| {
            before
                .get(file.filename.as_str())
                .is_some_and(|(size, sha)| {
                    *size == file.size && *sha == file.sha_content.as_slice()
                })
        })
        .map(|(idx, _)| idx as u32)
        .collect()
}

/// Chunks of the new manifest that sit at the same offset, with the same hash and size, in the same-path regular file of `previous`.
pub fn unchanged_chunks(previous: &ContentManifest, new: &ContentManifest) -> Vec<(u32, u32)> {
    let is_regular = |file: &crate::store_dl::steam::content_manifest::FileMapping| {
        (file.flags & DEPOT_FILE_FLAG_DIRECTORY) == 0 && file.linktarget.is_empty()
    };
    let mut before: HashMap<&str, HashMap<u64, (&[u8], u32)>> = HashMap::new();
    for file in previous.files.iter().filter(|file| is_regular(file)) {
        let chunks = file
            .chunks
            .iter()
            .filter(|chunk| !chunk.sha.is_empty())
            .map(|chunk| (chunk.offset, (chunk.sha.as_slice(), chunk.cb_original)))
            .collect();
        before.insert(file.filename.as_str(), chunks);
    }
    let mut out = Vec::new();
    for (file_idx, file) in new.files.iter().enumerate() {
        if !is_regular(file) {
            continue;
        }
        let Some(old) = before.get(file.filename.as_str()) else {
            continue;
        };
        for (chunk_idx, chunk) in file.chunks.iter().enumerate() {
            if chunk.sha.is_empty() || chunk.cb_original == 0 {
                continue;
            }
            if old.get(&chunk.offset).is_some_and(|(sha, cb)| {
                *sha == chunk.sha.as_slice() && *cb == chunk.cb_original
            }) {
                out.push((file_idx as u32, chunk_idx as u32));
            }
        }
    }
    out
}

pub fn depot_adler_hash(data: &[u8]) -> u32 {
    const BLOCK: usize = 5552;
    let mut a = 0u32;
    let mut b = 0u32;
    for chunk in data.chunks(BLOCK) {
        for byte in chunk {
            a += *byte as u32;
            b += a;
        }
        a %= 65521;
        b %= 65521;
    }
    a | (b << 16)
}

pub fn path_is_safe(rel: &str) -> bool {
    if rel.is_empty() || rel.starts_with('/') || rel.starts_with('\\') {
        return false;
    }
    let path = Path::new(rel);
    if path.is_absolute() {
        return false;
    }
    path.components().all(|component| {
        matches!(component, Component::Normal(_)) || matches!(component, Component::CurDir)
    }) && !path
        .components()
        .any(|component| matches!(component, Component::ParentDir | Component::Prefix(_)))
}

pub fn clamp_worker_count(max_workers: u32, outstanding_chunks: usize) -> u32 {
    if outstanding_chunks == 0 {
        return 0;
    }
    let requested = if max_workers == 0 { 1 } else { max_workers };
    requested.min(64).min(outstanding_chunks as u32)
}

pub fn plan_depot_write(
    manifest: &ContentManifest,
    depot_key: &[u8],
    server_count: usize,
    target_dir: &str,
    max_workers: u32,
) -> Result<DepotWritePlan, DepotWriteResult> {
    if manifest.metadata.filenames_encrypted {
        return Err(DepotWriteResult::fail(
            "write_depot: manifest filenames are still encrypted",
        ));
    }
    if depot_key.len() != 32 {
        return Err(DepotWriteResult::fail(
            "write_depot: bad depot key length",
        ));
    }
    if server_count == 0 {
        return Err(DepotWriteResult::fail("write_depot: no CDN servers"));
    }

    let mut plan = DepotWritePlan {
        total_bytes: manifest.files.iter().map(|file| file.size).sum(),
        ..Default::default()
    };

    // One cached resolver for the whole plan: metadata-bound, and this pass runs before the
    // driver loop (see `CaseResolver` — a per-file `resolve_existing_case` here is a stat per path
    // component, plus a directory scan for every not-yet-existing file).
    let mut resolver = crate::store_dl::CaseResolver::new();
    for (file_idx, file) in manifest.files.iter().enumerate() {
        if !path_is_safe(&file.filename) {
            return Err(DepotWriteResult::fail(
                format!("write_depot: unsafe path '{}'", file.filename),
            ));
        }
        // Re-spell to the on-disk case so Directory/Symlink actions land in the dir an earlier
        // depot already created (`Game/`) instead of mkdir-ing a duplicate (`game/`).
        let rel = resolver.resolve(target_dir, &file.filename);
        let path = join_target_path(target_dir, &rel);
        if !file.linktarget.is_empty() {
            // Path-traversal guard: symlinks are created up front (before any file write),
            // so an unchecked `sub -> ../../..` target lets a later `sub/x` write escape the
            // install dir. Validate the target with the same relative-path rule.
            if !crate::store_dl::rel_path_is_safe(&file.linktarget) {
                return Err(DepotWriteResult::fail(
                    format!("write_depot: unsafe linktarget '{}'", file.linktarget),
                ));
            }
            plan.actions.push(DepotFileAction::Symlink {
                path,
                target: file.linktarget.clone(),
            });
            plan.files_written += 1;
            continue;
        }
        if (file.flags & DEPOT_FILE_FLAG_DIRECTORY) != 0 {
            plan.actions.push(DepotFileAction::Directory { path });
            continue;
        }
        let mode = if (file.flags & DEPOT_FILE_FLAG_EXECUTABLE) != 0 {
            0o755
        } else {
            0o644
        };
        plan.actions.push(DepotFileAction::Regular {
            path,
            size: file.size,
            mode,
        });
        plan.files_written += 1;
        // Jobs per file in OFFSET order, not manifest order: the manifest's chunk list is NOT
        // sorted (observed on real depots), and the write pipeline appends each file strictly
        // front-to-back, so no write ever lands past the current EOF (no zero-fill).
        let mut by_offset: Vec<u32> = (0..file.chunks.len() as u32).collect();
        by_offset.sort_by_key(|&i| file.chunks[i as usize].offset);
        for chunk_idx in by_offset {
            plan.chunk_jobs.push(ChunkWriteJob {
                file_idx: file_idx as u32,
                chunk_idx,
            });
        }
    }
    plan.worker_count = clamp_worker_count(max_workers, plan.chunk_jobs.len());
    Ok(plan)
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// Per-server throughput measurement (atomic counters only — never a mutex on the fetch hot path).
// ─────────────────────────────────────────────────────────────────────────────────────────────

/// Lightweight per-CDN-server byte/duration accounting. Fetch workers `record()` the compressed
/// bytes served by the winning server (a lock-free atomic add); the reporter thread reads snapshots
/// and emits `overall MB/s + per-server MB/s` to the debug log. Feeds the tester clean before/after
/// numbers per lever and future adaptive tuning.
pub struct BandwidthMeter {
    start: Instant,
    total_bytes: AtomicU64,
    per_server_bytes: Vec<AtomicU64>,
    hosts: Vec<String>,
}

impl BandwidthMeter {
    pub fn new(servers: &[CContentServerDirectoryServerInfo]) -> Self {
        Self {
            start: Instant::now(),
            total_bytes: AtomicU64::new(0),
            per_server_bytes: servers.iter().map(|_| AtomicU64::new(0)).collect(),
            hosts: servers
                .iter()
                .map(|s| {
                    if s.vhost.is_empty() {
                        s.host.clone()
                    } else {
                        s.vhost.clone()
                    }
                })
                .collect(),
        }
    }

    #[inline]
    pub fn record(&self, server_idx: usize, bytes: u64) {
        self.total_bytes.fetch_add(bytes, Ordering::Relaxed);
        if let Some(counter) = self.per_server_bytes.get(server_idx) {
            counter.fetch_add(bytes, Ordering::Relaxed);
        }
    }

    /// Cumulative bytes served so far (feeds the adaptive window's throughput probe).
    #[inline]
    pub fn total_bytes(&self) -> u64 {
        self.total_bytes.load(Ordering::Relaxed)
    }

    /// A one-line snapshot for the debug log: overall MB/s + the busiest servers' MB/s.
    pub fn summary_line(&self, depot_id: u32) -> String {
        let secs = self.start.elapsed().as_secs_f64().max(0.001);
        let total = self.total_bytes.load(Ordering::Relaxed);
        let mb = |b: u64| (b as f64) / (1024.0 * 1024.0);
        let overall_mbps = mb(total) / secs;

        let mut per: Vec<(usize, u64)> = self
            .per_server_bytes
            .iter()
            .enumerate()
            .map(|(i, c)| (i, c.load(Ordering::Relaxed)))
            .filter(|(_, b)| *b > 0)
            .collect();
        per.sort_by(|a, b| b.1.cmp(&a.1));

        // `used` = how many of the pool's servers actually carried bytes. With a small window the
        // speed ranking piles onto one host, so this is the quick read on whether the fetch is
        // spread across the CDN pool or has degenerated to a single server.
        let used = per.len();
        let pool = self.per_server_bytes.len();
        let mut servers = String::new();
        for (i, bytes) in per.iter().take(6) {
            let host = self.hosts.get(*i).map(String::as_str).unwrap_or("?");
            servers.push_str(&format!(
                " [{host} {:.1}MB/s {:.0}MB]",
                mb(*bytes) / secs,
                mb(*bytes)
            ));
        }
        format!(
            "throughput depot={depot_id} overall={overall_mbps:.2}MB/s total={:.0}MB elapsed={secs:.0}s used={used}/{pool} servers:{servers}",
            mb(total)
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// B2b async fetch: adaptive concurrency window + speed-ranked, per-host-capped server selection.
// This state lives on (and is mutated only by) the single fetch-driver task, so it needs no locks;
// per-host caps are enforced with tokio Semaphores whose permits ride INSIDE the in-flight futures
// (RAII release on success, error, timeout, AND cancel/abort-drop).
// ─────────────────────────────────────────────────────────────────────────────────────────────

/// Distinct CDN host count (keyed on vhost|host) — the multiplier for the window's host ceiling.
fn distinct_host_count(servers: &[CContentServerDirectoryServerInfo]) -> usize {
    let mut keys: Vec<&str> = Vec::new();
    for s in servers {
        let key = if s.vhost.is_empty() {
            s.host.as_str()
        } else {
            s.vhost.as_str()
        };
        if !keys.contains(&key) {
            keys.push(key);
        }
    }
    keys.len().max(1)
}

/// Per-CDN-server health used to rank selection. `ewma_bps` smooths measured speed (a fast CDN can
/// throttle mid-download, so one sample is never trusted); `cooldown_until` demotes a host that just
/// errored. One row per DISTINCT host (see [`FetchScheduler::server_host`]), so duplicate directory
/// entries that share a host share their cooldown and ladder.
#[derive(Clone, Debug, Default)]
struct ServerHealth {
    ewma_bps: f64,
    samples: u32,
    /// Consecutive failures of ANY kind — drives the item backoff (`retry_backoff_millis`) and the
    /// `should_mark_bad` decision.
    consecutive_errors: u32,
    /// Consecutive "the host is not answering" failures (`Timeout`/`Connect`), kept apart from
    /// `consecutive_errors` so a 5xx burst cannot escalate the first blackhole failure to a
    /// one-minute park. Drives the host-down ladder in [`FetchScheduler::on_error`].
    host_down_streak: u32,
    /// When a host-down failure last advanced the ladder. Only an attempt DISPATCHED after this
    /// instant is fresh evidence: a request already in flight when the host cooled reports late and
    /// must not escalate 3 s → 15 s. An ANSWERED error (5xx/429) resets the streak but deliberately
    /// keeps this timestamp, so a queued timeout from before the answer cannot re-arm an expired
    /// park either.
    last_host_down_at: Option<Instant>,
    cooldown_until: Option<Instant>,
    /// Rolling (time, bytes) completion events for zombie detection: a trickling host resets the
    /// body-idle timeout forever, so liveness must be judged on THROUGHPUT, not on bytes-arrived.
    recent: VecDeque<(Instant, u64)>,
}

/// A SAMPLED host is a zombie when it holds ≥1 permit, has been quiet (no completion) for
/// `ZOMBIE_QUIET`, and completed < `ZOMBIE_MIN_BYTES` over `ZOMBIE_WINDOW`. Device evidence:
/// google2 parked at exactly 60 MB / 211 MB for 45–85 s at err_rate=0 — connections dribble just
/// enough to never trip the body-idle timeout, and (second run) it escaped the sweep by
/// holding only ONE permit — so the rule keys on SILENCE-WHILE-HOLDING, not permit count. The
/// quiet condition also kills the startup false-positive (a host that just completed a SMALL
/// chunk while its fresh connections warm up is arriving, not zombie). Zombies get a hard
/// cooldown + EWMA demotion and are marked bad for the CDN-probe cache.
const ZOMBIE_WINDOW: Duration = Duration::from_secs(20);
const ZOMBIE_QUIET: Duration = Duration::from_secs(10);
const ZOMBIE_MIN_BYTES: u64 = 512 * 1024;
const ZOMBIE_COOLDOWN: Duration = Duration::from_secs(30);

/// Speed-ranked, per-host-capped server picker. Cold hosts are probed first, then selection is
/// epsilon-greedy over the measured EWMA so a demoted-but-recovered host returns. Per-host caps key
/// on the host STRING (one `tokio::sync::Semaphore` each) so two directory entries that share a host
/// still share one cap — and likewise share ONE health row, so a failing hostname cannot be retried
/// through a duplicate entry while it is parked.
struct FetchScheduler {
    /// One row per DISTINCT host (indexed through [`Self::server_host`]), not per directory entry.
    health: Vec<ServerHealth>,
    /// server index → distinct-host index.
    server_host: Vec<usize>,
    /// distinct-host index → dialed address (for CDN-probe hint lookup).
    host_keys: Vec<String>,
    /// one semaphore per distinct host, each with `per_host_cap` permits.
    host_sems: Vec<Arc<Semaphore>>,
    per_host_cap: usize,
    dispatch_counter: u64,
    /// Per directory entry: the dispatch sequence number of its last pick. Entries that share a
    /// host have equal health, so this rotates between them instead of always dialling the same one.
    last_pick: Vec<u64>,
}

impl FetchScheduler {
    fn new(servers: &[CContentServerDirectoryServerInfo], per_host_cap: usize) -> Self {
        let mut host_keys: Vec<String> = Vec::new();
        let mut server_host: Vec<usize> = Vec::with_capacity(servers.len());
        for s in servers {
            let key = if s.vhost.is_empty() {
                s.host.clone()
            } else {
                s.vhost.clone()
            };
            let idx = host_keys.iter().position(|k| *k == key).unwrap_or_else(|| {
                host_keys.push(key);
                host_keys.len() - 1
            });
            server_host.push(idx);
        }
        let host_sems = host_keys
            .iter()
            .map(|_| Arc::new(Semaphore::new(per_host_cap.max(1))))
            .collect();
        Self {
            health: host_keys.iter().map(|_| ServerHealth::default()).collect(),
            server_host,
            host_keys,
            host_sems,
            per_host_cap,
            dispatch_counter: 0,
            last_pick: vec![0; servers.len()],
        }
    }

    /// Health row for a directory entry. Two entries that share a host share one row.
    fn server_health(&self, server_idx: usize) -> &ServerHealth {
        &self.health[self.server_host[server_idx]]
    }

    fn server_health_mut(&mut self, server_idx: usize) -> &mut ServerHealth {
        &mut self.health[self.server_host[server_idx]]
    }

    /// Apply CDN-probe results: seed the EWMA of never-sampled hosts with their measured probe
    /// throughput so exploitation starts from a sane ranking instead of cold guesses, and
    /// reprioritize mid-download when a fresh ranking lands. Hosts the probe couldn't reach (no
    /// result) are marked sampled at ~0 speed so the cold-start pick doesn't funnel the window
    /// into dead hosts; hosts marked bad are demoted. Live samples always win: a host with real
    /// download measurements keeps its own ranking.
    fn apply_probe_hints(&mut self, results: &[crate::store_dl::steam::cdn_probe::ProbeResult], bad: &[String]) {
        for i in 0..self.health.len() {
            let host = &self.host_keys[i];
            if bad.iter().any(|b| b == host) {
                let h = &mut self.health[i];
                h.ewma_bps *= 0.25;
                h.samples = h.samples.max(1); // keep the cold-start pick off it
                continue;
            }
            if self.health[i].samples > 0 {
                continue; // real download measurements outrank any probe
            }
            let probed = results.iter().find(|r| &r.host == host);
            let h = &mut self.health[i];
            h.ewma_bps = probed.map(|r| r.bytes_per_sec as f64).unwrap_or(1.0);
            h.samples = 1;
        }
    }

    fn host_sem(&self, server_idx: usize) -> &Arc<Semaphore> {
        &self.host_sems[self.server_host[server_idx]]
    }

    fn eligible(&self, server_idx: usize, now: Instant) -> bool {
        self.host_sem(server_idx).available_permits() > 0
            && self.server_health(server_idx)
                .cooldown_until
                .map_or(true, |t| t <= now)
    }

    /// Pick the server for the next request, or `None` if every host is at its cap or cooling down
    /// (the driver then waits for an in-flight request to complete).
    fn pick(&mut self, now: Instant) -> Option<usize> {
        // Health is per distinct host, but the returned value must be a directory entry (the URL is
        // per entry): rank entries by their shared host's row.
        let eligible: Vec<usize> = (0..self.server_host.len())
            .filter(|&i| self.eligible(i, now))
            .collect();
        if eligible.is_empty() {
            return None;
        }
        self.dispatch_counter = self.dispatch_counter.wrapping_add(1);
        let seq = self.dispatch_counter;
        // Duplicate directory entries share one health row, so without this tie-break the ranking
        // would always pick the lower entry index and never dial the others. Least-recently-picked
        // wins inside a host.
        let pick = if let Some(&cold) = eligible
            .iter()
            .filter(|&&i| self.server_health(i).samples == 0)
            .min_by_key(|&&i| self.last_pick[i])
        {
            cold
        } else if SERVER_EXPLORE_EVERY > 0 && seq % SERVER_EXPLORE_EVERY == 0 {
            eligible.iter().copied().min_by(|&a, &b| {
                self.server_health(a)
                    .samples
                    .cmp(&self.server_health(b).samples)
                    .then(self.last_pick[a].cmp(&self.last_pick[b]))
                    .then(a.cmp(&b))
            })?
        } else {
            eligible
                .iter()
                .copied()
                .max_by(|&a, &b| {
                    self.server_health(a)
                        .ewma_bps
                        .partial_cmp(&self.server_health(b).ewma_bps)
                        .unwrap_or(std::cmp::Ordering::Equal)
                        .then(
                            self.host_sem(a)
                                .available_permits()
                                .cmp(&self.host_sem(b).available_permits()),
                        )
                        // Prefer the least-recently-picked entry among equal hosts, then the lower
                        // index as the deterministic fallback.
                        .then(self.last_pick[b].cmp(&self.last_pick[a]))
                        .then(b.cmp(&a))
                })?
        };
        self.last_pick[pick] = seq;
        Some(pick)
    }

    fn on_success(&mut self, server_idx: usize, bytes: u64, elapsed: Duration, now: Instant) {
        let secs = elapsed.as_secs_f64().max(0.001);
        let bps = bytes as f64 / secs;
        let h = self.server_health_mut(server_idx);
        h.ewma_bps = if h.samples == 0 {
            bps
        } else {
            0.7 * h.ewma_bps + 0.3 * bps
        };
        h.samples = h.samples.saturating_add(1);
        h.consecutive_errors = 0;
        // The host answered: the streak restarts (the next fresh Timeout is 3 s again), but the
        // last-park timestamp is KEPT: a timeout queued before this success is stale evidence and
        // must not park the recovered host again.
        h.host_down_streak = 0;
        h.cooldown_until = None;
        h.recent.push_back((now, bytes));
    }

    /// Zombie sweep — see the `ZOMBIE_*` constants for the rule. Returns `(host_idx, held,
    /// quiet_secs)` for each zombie so the log line carries the evidence (device runs are the
    /// ground truth for tuning this); `host_idx` is a DISTINCT-host index (health/semaphore row),
    /// so a host shared by duplicate directory entries is judged once. In-flight count is per HOST
    /// (the semaphore's missing permits).
    fn check_zombies(&mut self, now: Instant) -> Vec<(usize, usize, u64)> {
        let mut zombies = Vec::new();
        let mut active_hosts = 0usize; // hosts currently holding permits
        for i in 0..self.health.len() {
            let held = self.per_host_cap - self.host_sems[i].available_permits();
            if held > 0 {
                active_hosts += 1;
            }
            let h = &mut self.health[i];
            while h
                .recent
                .front()
                .is_some_and(|&(t, _)| now.duration_since(t) > ZOMBIE_WINDOW)
            {
                h.recent.pop_front();
            }
            if held == 0 || h.samples == 0 || h.cooldown_until.is_some_and(|t| t > now) {
                continue;
            }
            // Quiet = age of the newest completion still tracked. Empty `recent` with samples>0
            // means the last completion is older than the window — quiet ≥ ZOMBIE_WINDOW.
            let quiet = h
                .recent
                .back()
                .map(|&(t, _)| now.duration_since(t))
                .unwrap_or(ZOMBIE_WINDOW);
            if quiet < ZOMBIE_QUIET {
                continue; // still arriving, however slowly — not a zombie
            }
            let done_bytes: u64 = h.recent.iter().map(|&(_, b)| b).sum();
            if done_bytes < ZOMBIE_MIN_BYTES {
                zombies.push((i, held, quiet.as_secs()));
            }
        }
        // Global-blip guard: many hosts going quiet SIMULTANEOUSLY is a link event (on-device:
        // 24+ connections across 10 hosts all silent for ~20 s, RTT ~5 s, then spontaneous
        // recovery), not per-host death. The connections are still recycled (cooldown + clean
        // slate) but the EWMA penalty is skipped — quartering EVERY host's ranking right after
        // a blip scrambles the known-good order exactly when recovery needs it most. ≥3 at once
        // is near-impossible for independent host deaths; ≥half the active pool likewise.
        let global_blip =
            zombies.len() >= 3 || (zombies.len() >= 2 && zombies.len() * 2 >= active_hosts);
        for &(i, _, _) in &zombies {
            let h = &mut self.health[i];
            h.cooldown_until = Some(now + ZOMBIE_COOLDOWN);
            if !global_blip {
                h.ewma_bps *= 0.25;
            }
            h.recent.clear(); // post-cooldown judgement starts clean
        }
        zombies
    }

    /// Record one failed attempt. `dispatched_at` is when THIS attempt was sent: the ladder only
    /// advances for requests dispatched after the current park began, so a late completion from the
    /// batch that was already in flight when the host cooled cannot escalate 3 s → 15 s → 60 s.
    fn on_error(
        &mut self,
        server_idx: usize,
        now: Instant,
        kind: FetchFailKind,
        dispatched_at: Instant,
    ) {
        let host_down = matches!(kind, FetchFailKind::Timeout | FetchFailKind::Connect);
        let h = self.server_health_mut(server_idx);
        h.consecutive_errors = h.consecutive_errors.saturating_add(1);
        if host_down {
            // Only a NEW attempt moves the ladder: one dispatched after the current park began.
            // Concurrent requests from the batch already in flight were dispatched before it, so
            // their (possibly late) timeouts are the same failure episode. They must neither
            // advance the ladder nor extend/re-arm a park that may already have expired.
            let new_attempt = h
                .last_host_down_at
                .map_or(true, |last| dispatched_at > last);
            if !new_attempt {
                h.ewma_bps *= 0.5;
                return;
            }
            h.host_down_streak = h.host_down_streak.saturating_add(1);
            h.last_host_down_at = Some(now);
        } else {
            // The host answered (5xx/429/404/...): it is not a blackhole, so a preceding error
            // burst must not escalate the next host-down failure. Keep `last_host_down_at`: a
            // timeout queued before the answer must not re-arm an expired park.
            h.host_down_streak = 0;
        }
        let mut backoff = retry_backoff_millis(h.consecutive_errors);
        if host_down {
            // "This host is not answering" is not the same failure as a 5xx: the item backoff caps
            // at a few seconds, which meant a blackholed CDN host was retried every <=4 s and kept
            // taking slots from hosts that do work. Escalate the host cooldown instead. The ladder
            // stops at a minute rather than WinNative's five: its pool was 4-16 assigned hosts and
            // could rotate around a parked one, while a small pool that cooled itself for minutes
            // would stall the whole depot.
            backoff = backoff.max(host_down_cooldown_millis(h.host_down_streak.max(1)));
        }
        if kind == FetchFailKind::RateLimited {
            backoff = backoff.max(RATE_LIMIT_COOLDOWN_MS);
        }
        // Never shorten an existing cooldown: a later error from another in-flight request must not
        // overwrite a host-down deadline with the shorter item backoff.
        let until = now + Duration::from_millis(backoff);
        h.cooldown_until = Some(h.cooldown_until.map_or(until, |t| t.max(until)));
        // Demote so ranking avoids it even after the cooldown expires, until it re-earns speed.
        h.ewma_bps *= 0.5;
    }
}

/// Why the window last moved (or refused to). Logged on every `fetch-window` line so the next device
/// run is self-diagnosing: a window sitting still now says whether it is at the ceiling, plateaued,
/// cooling down after an error, or being held back by errors.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum WindowReason {
    Start,
    GrowSlowStart,
    GrowThroughputUp,
    GrowProbe,
    HoldPlateau,
    HoldCooldown,
    HoldCeiling,
    HoldErrors,
    HoldThroughputDown,
    ShrinkCongestion,
    ShrinkQueueDelay,
    HoldQueueDelay,
    ShrinkRateLimited,
    ShrinkTimeout,
    ShrinkReset,
    ShrinkServerFault,
    ShrinkErrorRate,
    ShrinkErrorBurst,
}

impl WindowReason {
    fn code(self) -> &'static str {
        match self {
            WindowReason::Start => "start",
            WindowReason::GrowSlowStart => "grow:slow-start",
            WindowReason::GrowThroughputUp => "grow:throughput-up",
            WindowReason::GrowProbe => "grow:probe",
            WindowReason::HoldPlateau => "hold:plateau",
            WindowReason::HoldCooldown => "hold:cooldown",
            WindowReason::HoldCeiling => "hold:ceiling",
            WindowReason::HoldErrors => "hold:errors",
            WindowReason::HoldThroughputDown => "hold:throughput-down",
            WindowReason::ShrinkCongestion => "shrink:congestion",
            WindowReason::ShrinkQueueDelay => "shrink:queue",
            WindowReason::HoldQueueDelay => "hold:queue",
            WindowReason::ShrinkRateLimited => "shrink:429",
            WindowReason::ShrinkTimeout => "shrink:timeout",
            WindowReason::ShrinkReset => "shrink:reset",
            WindowReason::ShrinkServerFault => "shrink:5xx",
            WindowReason::ShrinkErrorRate => "shrink:err-rate",
            WindowReason::ShrinkErrorBurst => "shrink:err-burst",
        }
    }

    fn from_fail_kind(kind: FetchFailKind) -> Self {
        match kind {
            FetchFailKind::RateLimited => WindowReason::ShrinkRateLimited,
            FetchFailKind::Timeout => WindowReason::ShrinkTimeout,
            FetchFailKind::Connect => WindowReason::ShrinkReset,
            FetchFailKind::ServerFault => WindowReason::ShrinkServerFault,
            FetchFailKind::Auth | FetchFailKind::Other => WindowReason::ShrinkErrorBurst,
        }
    }
}

/// Adaptive in-flight window (r3). Slow-start doubles the window every healthy probe until the first
/// real back-off, then grows additively; it keeps growing while the error rate is low and throughput
/// is not falling, HOLDS once throughput plateaus, and shrinks PROPORTIONALLY only on real errors
/// (429 / timeout / connection reset / server fault). Throughput dips and latency jitter never shrink
/// it — that noise is exactly what pinned B2b at the floor.
///
/// Slow-connection safety is unchanged in kind: a thin pipe saturates and answers with timeouts and
/// resets (real errors → shrink + cooldown), plateaus early (→ hold, so growth simply stops), and is
/// still bounded by the per-host cap, the floor/ceiling, and the in-flight byte budget (which on a
/// thin link stays at its 24 MiB floor, since that budget is sized from the same effective ceiling).
/// `max` is the tier ceiling (already clamped to distinct-hosts × per-host-cap).
#[derive(Clone, Debug)]
struct AdaptiveWindow {
    current: usize,
    min: usize,
    max: usize,
    last_probe: Instant,
    last_bytes: u64,
    /// Raw throughput of the last probe sample (logged as `last=`).
    last_bps: f64,
    /// Smoothed throughput — the ONLY throughput signal decisions use.
    bps_ewma: f64,
    /// High-water smoothed throughput at the current regime (reset on a shrink).
    best_bps: f64,
    /// True until the first real back-off: growth is multiplicative.
    slow_start: bool,
    /// Consecutive non-improving probes that still grew (plateau patience).
    plateau_streak: u32,
    /// When the plateau hold started, and how long to hold before re-probing for headroom.
    plateau_since: Option<Instant>,
    plateau_rearm_ms: u64,
    ok_count: u32,
    err_count: u32,
    /// Dispatch attempts since the last probe that WANTED another slot but could not take one: the
    /// byte budget was full, or every CDN host was at its per-host cap / cooling down. These say
    /// whether the window is the binding constraint at all — a big window with a high `budget_stalls`
    /// is bounded by the byte budget, and a high `host_stalls` is bounded by hosts × per-host cap.
    /// Since r4 the budget is sized from the window ceiling, so `budget_stalls` should stay near zero
    /// — a spike means the budget is binding again and the headroom/hard cap needs revisiting.
    budget_stalls: u32,
    host_stalls: u32,
    last_budget_stalls: u32,
    last_host_stalls: u32,
    latency_ewma_ms: f64,
    /// Run minimum of `latency_ewma_ms`: the un-congested baseline the congestion shrink
    /// compares against (see `WINDOW_LATENCY_CONGESTION_FACTOR`).
    latency_min_ms: f64,
    cooldown_until: Option<Instant>,
    last_reason: WindowReason,
    last_err_rate: f64,
    probes_since_log: u32,
    /// Congestion shrinks never go below this: with per-conn-throttled CDN hosts, a window
    /// under the distinct-host count can't reduce queuing meaningfully — it only underfills
    /// the pipe (on-device: shrink-to-6 on a 16-host pool sawtoothed throughput). Error
    /// shrinks are unaffected (a storm still goes to `min`).
    congestion_floor: usize,
    /// Shared queueing-delay sample from the TCP-connect prober (LEDBAT, `queue_delay.rs`);
    /// `None` = no prober attached (tests, no hosts) → the classic logic runs untouched.
    queue: Option<Arc<QueueDelay>>,
    /// The sample polled on the latest probe tick, for the summary line.
    last_queue: Option<(f64, f64)>,
}

impl AdaptiveWindow {
    fn new(bootstrap: usize, min: usize, max: usize, now: Instant) -> Self {
        let max = max.max(1);
        let min = min.clamp(1, max);
        Self {
            current: bootstrap.clamp(min, max),
            min,
            max,
            last_probe: now,
            last_bytes: 0,
            last_bps: 0.0,
            bps_ewma: 0.0,
            best_bps: 0.0,
            slow_start: true,
            plateau_streak: 0,
            plateau_since: None,
            plateau_rearm_ms: WINDOW_PLATEAU_REARM_MS,
            ok_count: 0,
            err_count: 0,
            budget_stalls: 0,
            host_stalls: 0,
            last_budget_stalls: 0,
            last_host_stalls: 0,
            latency_ewma_ms: 0.0,
            latency_min_ms: 0.0,
            cooldown_until: None,
            last_reason: WindowReason::Start,
            last_err_rate: 0.0,
            probes_since_log: 0,
            congestion_floor: min,
            queue: None,
            last_queue: None,
        }
    }

    /// Attach the shared queueing-delay sample (LEDBAT shrink / growth veto).
    fn with_queue_delay(mut self, queue: Arc<QueueDelay>) -> Self {
        self.queue = Some(queue);
        self
    }

    /// Set the congestion-shrink floor (defaults to `min`). See the field doc.
    fn with_congestion_floor(mut self, floor: usize) -> Self {
        self.congestion_floor = floor.clamp(self.min, self.max);
        self
    }

    /// The dispatch loop wanted another in-flight slot but the byte budget was full.
    fn note_budget_stall(&mut self) {
        self.budget_stalls = self.budget_stalls.saturating_add(1);
    }

    /// The dispatch loop wanted another in-flight slot but every host was at cap or cooling.
    fn note_host_stall(&mut self) {
        self.host_stalls = self.host_stalls.saturating_add(1);
    }

    fn record_ok(&mut self, latency_ms: f64) {
        self.ok_count = self.ok_count.saturating_add(1);
        self.latency_ewma_ms = if self.latency_ewma_ms == 0.0 {
            latency_ms
        } else {
            0.8 * self.latency_ewma_ms + 0.2 * latency_ms
        };
        if self.latency_min_ms == 0.0 || self.latency_ewma_ms < self.latency_min_ms {
            self.latency_min_ms = self.latency_ewma_ms;
        }
    }

    /// Proportional shrink (never a flat step) + hysteresis cooldown, and slow-start ends here: from
    /// now on the window advances additively.
    fn shrink(&mut self, now: Instant, reason: WindowReason) {
        let scaled = (self.current as f64 * WINDOW_SHRINK_FACTOR).floor() as usize;
        // Always give up at least one slot while above the floor, so a factor that rounds to the same
        // value still makes progress.
        let next = scaled.min(self.current.saturating_sub(1)).max(self.min);
        self.apply_shrink(now, next, reason);
    }

    /// LEDBAT proportional shrink: `window × (1 + GAIN × off)` with off ∈ [-1, 0) — at most ~10%
    /// per probe tick. Floors at `min` (NOT `congestion_floor`): a queue over target means the
    /// bottleneck pipe IS full — unlike the per-conn-throttle case, a small window DOES drain it.
    fn shrink_queue(&mut self, now: Instant, queue_ms: f64) {
        let factor = 1.0 + QUEUE_GAIN * delay_offset(queue_ms);
        let scaled = (self.current as f64 * factor).floor() as usize;
        let next = scaled.min(self.current.saturating_sub(1)).max(self.min);
        self.apply_shrink(now, next, WindowReason::ShrinkQueueDelay);
    }

    fn apply_shrink(&mut self, now: Instant, next: usize, reason: WindowReason) {
        self.current = next.max(self.min);
        self.cooldown_until = Some(now + Duration::from_millis(WINDOW_COOLDOWN_MS));
        self.slow_start = false;
        // The old high-water mark was measured at a bigger window; keep it and we would read
        // "falling" forever and never recover. Re-baseline to what we are actually seeing.
        self.best_bps = self.bps_ewma;
        self.plateau_streak = 0;
        self.plateau_since = None;
        self.plateau_rearm_ms = WINDOW_PLATEAU_REARM_MS;
        self.last_reason = reason;
    }

    /// `multiplicative` doubles (slow-start); otherwise a single additive step. Doubling is reserved
    /// for probes where throughput actually ROSE — a link that is already saturated reports FLAT
    /// throughput, and doubling into a saturated thin pipe is exactly the flood the window exists to
    /// prevent. Flat-but-clean probes advance one step at a time.
    fn grow(&mut self, reason: WindowReason, multiplicative: bool) {
        let next = if multiplicative {
            self.current.saturating_mul(WINDOW_SLOW_START_FACTOR)
        } else {
            self.current + WINDOW_STEP_UP
        };
        self.current = next.min(self.max).max(self.min);
        self.last_reason = reason;
    }

    /// Record a fetch error. Back-off is REAL-ERROR-ONLY, and a single stray failure no longer moves
    /// the window: a rate-limit (429) shrinks immediately, otherwise it takes a burst inside one probe
    /// interval (the probe's error-rate check catches slower error storms). Returns `true` if the
    /// window changed, so the caller can log the back-off as it happens.
    fn record_err(&mut self, now: Instant, kind: FetchFailKind) -> bool {
        self.err_count = self.err_count.saturating_add(1);
        let immediate = kind == FetchFailKind::RateLimited
            || self.err_count >= WINDOW_ERR_BURST_IMMEDIATE;
        let cooling = self.cooldown_until.is_some_and(|t| now < t);
        if !immediate || cooling {
            return false;
        }
        let before = self.current;
        self.shrink(now, WindowReason::from_fail_kind(kind));
        if before != self.current {
            self.probes_since_log = 0;
            true
        } else {
            false
        }
    }

    /// Re-evaluate on the probe interval. Returns `true` when the caller should log (the window moved,
    /// or the heartbeat is due so a stuck window keeps explaining itself).
    fn maybe_probe(&mut self, now: Instant, total_bytes: u64) -> bool {
        let dt = now.duration_since(self.last_probe);
        if dt < Duration::from_millis(WINDOW_PROBE_INTERVAL_MS) {
            return false;
        }
        let secs = dt.as_secs_f64().max(0.001);
        let sample_bps = total_bytes.saturating_sub(self.last_bytes) as f64 / secs;
        self.bps_ewma = if self.bps_ewma == 0.0 {
            sample_bps
        } else {
            WINDOW_BPS_EWMA_ALPHA * sample_bps + (1.0 - WINDOW_BPS_EWMA_ALPHA) * self.bps_ewma
        };
        let events = self.ok_count + self.err_count;
        let err_rate = if events == 0 {
            0.0
        } else {
            self.err_count as f64 / events as f64
        };
        let before = self.current;
        let cooling = self.cooldown_until.is_some_and(|t| now < t);

        // The prober's queueing-delay sample for this tick (`None` until it warms up, or when
        // no prober is attached — the classic logic then runs untouched).
        let queue_ms = self.queue.as_ref().and_then(|q| q.sample());
        self.last_queue = queue_ms;

        if err_rate > WINDOW_ERR_RATE_HIGH {
            // A sustained error storm: shrink immediately.
            self.shrink(now, WindowReason::ShrinkErrorRate);
        } else if cooling {
            self.last_reason = WindowReason::HoldCooldown;
        } else if let Some((over, _)) = queue_ms.filter(|(q, _)| *q > TARGET_QUEUE_MS) {
            // LEDBAT: the bottleneck queue is over target — yield proportionally. Checked before
            // every growth path, so nothing grows into an over-target queue; the 3 s cooldown
            // (set by the shrink) gives the queue time to drain before the next decision. At the
            // floor we can only hold: a queue we cannot drain at min window is not ours.
            if self.current > self.min {
                self.shrink_queue(now, over);
            } else {
                self.last_reason = WindowReason::HoldQueueDelay;
            }
        } else if queue_ms.is_none()
            && self.ok_count >= WINDOW_LATENCY_MIN_SAMPLES
            && self.latency_min_ms > 0.0
            && self.latency_ewma_ms > WINDOW_LATENCY_CONGESTION_FACTOR * self.latency_min_ms
            && sample_bps < self.bps_ewma * WINDOW_CONGESTION_BPS_CONFIRM
        {
            // (Fallback only, while the TCP prober has no sample yet: its queueing-delay signal
            // is strictly cleaner — a connect carries no body, so its RTT inflation IS queueing.)
            // Bufferbloated at err_rate~0 AND paying for it in throughput: the window exceeds
            // the link's real BDP. The throughput confirmation distinguishes this from ordinary
            // BDP queuing (high RTT but still rising — shrinking THERE only sawtooths; on-device
            // half the latency-only shrinks were exactly that). Checked BEFORE the ceiling hold
            // (a pinned window is exactly what needs this) and after the cooldown (give the
            // queue 3 s to drain before shrinking again). `shrink` re-baselines best_bps and
            // ends slow-start — recovery is the normal probe path.
            self.shrink(now, WindowReason::ShrinkCongestion);
            // ...but never below the host-count floor: with per-conn-throttled hosts a
            // smaller window only underfills the pipe, it can't drain the queue faster.
            self.current = self.current.max(self.congestion_floor);
        } else if self.current >= self.max {
            self.last_reason = WindowReason::HoldCeiling;
        } else if err_rate > WINDOW_ERR_RATE_LOW {
            // Errors present but not a storm: stop growing, but do NOT shrink.
            self.last_reason = WindowReason::HoldErrors;
        } else {
            let improving = self.bps_ewma > self.best_bps * (1.0 + WINDOW_IMPROVE_EPS);
            let falling = self.bps_ewma < self.best_bps * (1.0 - WINDOW_DECLINE_EPS);
            if improving {
                self.best_bps = self.bps_ewma;
                self.plateau_streak = 0;
                self.plateau_since = None;
                self.plateau_rearm_ms = WINDOW_PLATEAU_REARM_MS;
                let doubling = self.slow_start;
                let reason = if doubling {
                    WindowReason::GrowSlowStart
                } else {
                    WindowReason::GrowThroughputUp
                };
                self.grow(reason, doubling);
            } else if falling {
                // Throughput dropped without errors (a CDN slowed, or we are past the useful
                // concurrency): HOLD. Shrinking here is what collapsed B2b to the floor.
                self.best_bps = self.bps_ewma.max(self.best_bps * (1.0 - WINDOW_DECLINE_EPS));
                self.last_reason = WindowReason::HoldThroughputDown;
            } else if self.plateau_streak < WINDOW_PLATEAU_PATIENCE {
                // Flat, but throughput lags a window change — spend a little patience before calling
                // it a plateau.
                self.plateau_streak += 1;
                // Additive even during slow-start: flat throughput can mean "already saturated".
                self.grow(WindowReason::GrowProbe, false);
            } else {
                // Plateau: more concurrency stopped helping. HOLD (correct behaviour on a slow link),
                // and re-arm the ramp later — with a doubling interval — in case the link improves.
                let since = *self.plateau_since.get_or_insert(now);
                if now.duration_since(since) >= Duration::from_millis(self.plateau_rearm_ms) {
                    self.plateau_streak = 0;
                    self.plateau_since = None;
                    self.plateau_rearm_ms =
                        (self.plateau_rearm_ms * 2).min(WINDOW_PLATEAU_REARM_MAX_MS);
                }
                self.last_reason = WindowReason::HoldPlateau;
            }
        }

        self.last_bytes = total_bytes;
        self.last_bps = sample_bps;
        self.last_probe = now;
        self.last_err_rate = err_rate;
        self.ok_count = 0;
        self.err_count = 0;
        self.last_budget_stalls = self.budget_stalls;
        self.last_host_stalls = self.host_stalls;
        self.budget_stalls = 0;
        self.host_stalls = 0;
        self.probes_since_log = self.probes_since_log.saturating_add(1);
        let changed = before != self.current;
        if changed || self.probes_since_log >= WINDOW_LOG_EVERY_PROBES {
            self.probes_since_log = 0;
            true
        } else {
            false
        }
    }

    fn cooldown_left_ms(&self, now: Instant) -> u64 {
        self.cooldown_until
            .map(|t| t.saturating_duration_since(now).as_millis() as u64)
            .unwrap_or(0)
    }

    fn summary_line(&self, depot_id: u32, in_flight_requests: usize, now: Instant) -> String {
        let mbps = |bps: f64| bps / (1024.0 * 1024.0);
        format!(
            "fetch-window depot={depot_id} window={} (min={} max={}) in_flight={in_flight_requests} \
last={:.2}MB/s ewma={:.2}MB/s best={:.2}MB/s reason={} cooldown={}ms err_rate={:.1}% \
phase={} rtt={:.0}ms queue={} rtt_base={} budget_stalls={} host_stalls={}",
            self.current,
            self.min,
            self.max,
            mbps(self.last_bps),
            mbps(self.bps_ewma),
            mbps(self.best_bps),
            self.last_reason.code(),
            self.cooldown_left_ms(now),
            self.last_err_rate * 100.0,
            if self.slow_start { "slow-start" } else { "steady" },
            self.latency_ewma_ms,
            self.last_queue.map(|(q, _)| format!("{q:.0}ms")).unwrap_or_else(|| "-".to_string()),
            self.last_queue.map(|(_, b)| format!("{b:.0}ms")).unwrap_or_else(|| "-".to_string()),
            self.last_budget_stalls,
            self.last_host_stalls
        )
    }
}

/// A chunk awaiting (re)dispatch: `attempts` already spent; not eligible before `not_before`.
#[derive(Clone, Copy, Debug)]
struct PendingChunk {
    job: ChunkWriteJob,
    attempts: u32,
    not_before: Instant,
}

/// Resolve credentials for the selected server just as a primary fetch does: prefer that
/// host's refreshed token, otherwise use the run token (which may legitimately be empty).
fn chunk_url_with_cached_token(
    cdn: &CdnClient,
    server: &CContentServerDirectoryServerInfo,
    depot_id: u32,
    chunk_sha: &[u8],
    auth_tokens: &Mutex<HashMap<String, String>>,
    cdn_auth_token: &str,
) -> Result<String, String> {
    let cached = auth_tokens
        .lock()
        .expect("auth tokens poisoned")
        .get(&server.host)
        .cloned();
    cdn.build_chunk_url(
        server,
        depot_id,
        chunk_sha,
        cached.as_deref().unwrap_or(cdn_auth_token),
    )
}

/// A conservative backup request is available only after this depot has demonstrated working
/// transfers. It never replaces the original deadline or treats a cancelled loser as a failure.
struct BackupControl {
    health: Mutex<Vec<(u32, Option<Instant>, Option<Instant>, f64)>>,
    active: AtomicBool,
    started: AtomicUsize,
    physical: AtomicUsize,
    window: AtomicUsize,
    tail: AtomicBool,
    chunks: Mutex<HashSet<(u32, u32)>>,
    failed_hosts: Mutex<HashSet<usize>>,
}

impl BackupControl {
    fn new(hosts: usize, window: usize) -> Self {
        Self {
            health: Mutex::new(vec![(0, None, None, 0.0); hosts]),
            active: AtomicBool::new(false),
            started: AtomicUsize::new(0),
            physical: AtomicUsize::new(0),
            window: AtomicUsize::new(window),
            tail: AtomicBool::new(false),
            chunks: Mutex::new(HashSet::new()),
            failed_hosts: Mutex::new(HashSet::new()),
        }
    }

    fn update(&self, sched: &FetchScheduler, window: usize, tail: bool) {
        self.window.store(window, Ordering::Relaxed);
        self.tail.store(tail, Ordering::Relaxed);
        let mut health = self.health.lock().expect("backup health poisoned");
        for (snapshot, host) in health.iter_mut().zip(&sched.health) {
            *snapshot = (
                host.samples,
                host.recent.iter().rev().nth(1).map(|(at, _)| *at),
                host.cooldown_until,
                host.ewma_bps,
            );
        }
    }

    /// Allow one small rescue above a full normal window, still bounded by the single-backup
    /// gate, per-host permits and explicit byte headroom within the hard memory cap.
    fn acquire<'a>(
        &'a self,
        original_host: usize,
        server_host: &[usize],
        host_sems: &[Arc<Semaphore>],
        reserved: &'a AtomicU64,
        budget: u64,
        reserve: u64,
        released: &'a Notify,
    ) -> Option<(usize, RequestLease<'a>)> {
        if reserve == 0
            || reserve > NOMINAL_CHUNK_RESERVE_BYTES
            || self.started.load(Ordering::Relaxed) >= 8
            || self.physical.load(Ordering::Relaxed) > self.window.load(Ordering::Relaxed)
            || self.active.load(Ordering::Relaxed)
        {
            return None;
        }
        let now = Instant::now();
        let health = self.health.lock().expect("backup health poisoned");
        let failed = self.failed_hosts.lock().expect("backup failures poisoned");
        let chosen = server_host
            .iter()
            .enumerate()
            .filter(|(_, host)| {
                let (samples, second_recent, cooling, _) = health[**host];
                **host != original_host
                    && !failed.contains(host)
                    && samples >= 2
                    && second_recent
                        .is_some_and(|at| now.duration_since(at) < Duration::from_secs(15))
                    && cooling.is_none_or(|until| until <= now)
                    && host_sems[**host].available_permits() > 0
            })
            .max_by(|(_, a), (_, b)| health[**a].3.total_cmp(&health[**b].3))
            .map(|(idx, host)| (idx, *host));
        drop(failed);
        drop(health);
        let (server_idx, host) = chosen?;
        let permit = host_sems[host].clone().try_acquire_owned().ok()?;
        let limit = budget
            .saturating_add(NOMINAL_CHUNK_RESERVE_BYTES)
            .min(FETCH_INFLIGHT_BUDGET_HARD_CAP_BYTES);
        let mut value = reserved.load(Ordering::Relaxed);
        loop {
            let total = value.checked_add(reserve).filter(|total| *total <= limit)?;
            match reserved.compare_exchange_weak(value, total, Ordering::Relaxed, Ordering::Relaxed)
            {
                Ok(_) => break,
                Err(actual) => value = actual,
            }
        }
        self.active.store(true, Ordering::Relaxed);
        self.started.fetch_add(1, Ordering::Relaxed);
        self.physical.fetch_add(1, Ordering::Relaxed);
        Some((
            server_idx,
            RequestLease {
                control: self,
                budget_released: released,
                reserved,
                backup_bytes: reserve,
                _permit: permit,
            },
        ))
    }
}

/// Return one complete successful chunk. A failed backup cannot discard the original attempt.
async fn first_successful_fetch<P, B>(
    primary: P,
    backup: B,
    backup_started: &AtomicBool,
) -> FetchDone
where
    P: Future<Output = FetchDone>,
    B: Future<Output = FetchDone>,
{
    let mut primary = std::pin::pin!(primary);
    let mut backup = std::pin::pin!(backup);
    let mut primary_error = None;
    let mut backup_failed = false;
    futures_util::future::poll_fn(|cx| {
        if primary_error.is_none() {
            if let Poll::Ready(done) = primary.as_mut().poll(cx) {
                if done.res.is_ok() || backup_failed || !backup_started.load(Ordering::Relaxed) {
                    return Poll::Ready(done);
                }
                primary_error = Some(done);
            }
        }
        if !backup_failed {
            if let Poll::Ready(done) = backup.as_mut().poll(cx) {
                if done.res.is_ok() {
                    return Poll::Ready(done);
                }
                backup_failed = true;
            }
        }
        if backup_failed {
            if let Some(done) = primary_error.take() {
                return Poll::Ready(done);
            }
        }
        Poll::Pending
    })
    .await
}

/// Tracks a physical request separately from logical chunk jobs. A backup carries a second byte
/// reservation until one request wins; dropping it releases that reservation and its host permit.
struct RequestLease<'a> {
    control: &'a BackupControl,
    budget_released: &'a Notify,
    reserved: &'a AtomicU64,
    backup_bytes: u64,
    _permit: tokio::sync::OwnedSemaphorePermit,
}

impl Drop for RequestLease<'_> {
    fn drop(&mut self) {
        self.control.physical.fetch_sub(1, Ordering::Relaxed);
        if self.backup_bytes > 0 {
            self.reserved
                .fetch_sub(self.backup_bytes, Ordering::Relaxed);
            self.control.active.store(false, Ordering::Relaxed);
        }
        self.budget_released.notify_one();
    }
}

/// The result the driver awaits for each dispatched fetch.
struct FetchDone {
    job: ChunkWriteJob,
    attempts: u32,
    reserve: u64,
    server_idx: usize,
    /// When this attempt was dispatched. The host-down ladder only advances for attempts that were
    /// sent after the previous park began; a late completion from the batch already in flight when
    /// the host cooled is not new evidence.
    started: Instant,
    elapsed: Duration,
    headers_elapsed: Option<Duration>,
    request_elapsed: Duration,
    res: Result<Vec<u8>, AsyncFetchError>,
}

/// Bytes to reserve against the in-flight budget for a chunk BEFORE it is fetched (compressed size
/// from the manifest, or a nominal fallback). Reserving at dispatch — not at enqueue — makes the byte
/// budget bound the TOTAL raw bytes in memory (being fetched + queued), the hard memory cap.
fn reserve_bytes(manifest: &ContentManifest, job: ChunkWriteJob) -> u64 {
    manifest
        .files
        .get(job.file_idx as usize)
        .and_then(|f| f.chunks.get(job.chunk_idx as usize))
        .map(|c| {
            if c.cb_compressed == 0 {
                NOMINAL_CHUNK_RESERVE_BYTES
            } else {
                c.cb_compressed as u64
            }
        })
        .unwrap_or(NOMINAL_CHUNK_RESERVE_BYTES)
}

/// Window bounds for a depot: `max` = the tier ceiling (`options.max_workers`) clamped to
/// distinct-hosts × per-host-cap and the hard cap; `min` = the floor; `bootstrap` = the start.
fn window_bounds(
    max_workers: usize,
    distinct_hosts: usize,
    per_host_cap: usize,
) -> (usize, usize, usize) {
    let host_ceiling = distinct_hosts.saturating_mul(per_host_cap).max(1);
    let max = max_workers.max(1).min(host_ceiling).min(WINDOW_HARD_CAP);
    let min = WINDOW_MIN_FLOOR.min(max).max(1);
    let bootstrap = BOOTSTRAP_WINDOW.clamp(min, max);
    (bootstrap, min, max)
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// Open-file table: one persistent handle per file + positioned (pwrite) writes.
// ─────────────────────────────────────────────────────────────────────────────────────────────

struct SlotState {
    /// `Some` while the file is open; `None` for non-regular files and after finalize (fd closed).
    handle: Option<Arc<File>>,
    opened: bool,
}

struct FileSlot {
    state: Mutex<SlotState>,
    /// Chunk jobs for this file not yet completed (verified-skip OR written). Whoever decrements it
    /// to zero owns the exactly-once finalize (set_len + fsync + close).
    remaining: AtomicUsize,
    size: u64,
    /// On-disk length before this pass began (resume detection + free-space accounting).
    preexisting_len: u64,
    path: String,
    mode: u32,
    is_regular: bool,
    /// Content already matches this manifest ([`unchanged_files`]): no chunk jobs were planned for
    /// it, and neither the drain assertion nor the finalize pass may touch it (finalize would
    /// otherwise create/truncate a file it never wrote). Atomic for the same reason as
    /// `remaining`: the table is shared immutably across the worker pool.
    trusted: AtomicBool,
    /// Every chunk of this file is a trusted chunk already within its pre-existing length.
    chunks_all_trusted: bool,
    /// A directory occupies this regular file's path: it has to go before the file can be written.
    /// Recorded here (the `stat` is already done) and removed later, once the free-space preflight
    /// has passed — a failed preflight must leave the old tree intact.
    blocking_dir: bool,
    /// The path is the regular file of this manifest's size, so "unchanged" can be believed. A
    /// deleted file, a directory in its place or a different length is not that file: those keep
    /// their chunk jobs and are revalidated (see `mark_trusted`).
    shape_ok: bool,
}

/// Per-depot open-file table. Handles are opened lazily on first touch and closed as soon as the
/// last chunk of a file lands, so the peak open-fd count is bounded by the worker concurrency (not
/// the file count) — safe for many-thousand-file games. All copies to a file are serialized through
/// its [`OrderedWriter`] queue and land at its cursor (the file simply expands); different files
/// copy fully in parallel.
struct DepotFiles {
    slots: Vec<FileSlot>,
    /// Sum of already-present bytes on disk (clamped to each file's size) — for the free-space guard.
    already_present_bytes: u64,
    trusted_chunks: std::collections::HashSet<(u32, u32)>,
    /// Install root, so a file's parent directory is proven to be inside it before the first open.
    base: String,
    /// Parent directories already proven to be inside the install root. Thousands of files share a
    /// few dozen directories, so the walk happens once per directory, not once per file.
    checked_parents: Mutex<std::collections::HashSet<String>>,
}

/// Normalize manifest file paths to case-insensitive (Windows / Android-storage) semantics:
/// directory components adopt the first-seen spelling so `Game/` and `game/` entries (e.g.
/// depots 16451/16452) merge into ONE on-disk directory even on case-sensitive storage, and
/// regular files whose full path differs only in case are the SAME on-disk file — the LAST
/// manifest entry wins (Steam's manifest-order last-writer-wins) and the rest are dropped so
/// two writers never race one inode. Directories and symlinks are never dropped. Runs once
/// right after filename decryption, before planning/journaling, so every downstream consumer
/// (chunk jobs, slots, resume markers) sees the same normalized list.
pub fn normalize_manifest_case_paths(manifest: &mut ContentManifest) {
    let is_regular = |f: &crate::store_dl::steam::content_manifest::FileMapping| {
        f.linktarget.is_empty() && (f.flags & DEPOT_FILE_FLAG_DIRECTORY) == 0
    };
    let paths: Vec<&str> = manifest.files.iter().map(|f| f.filename.as_str()).collect();
    let canon = crate::store_dl::canonicalize_case_paths(&paths);
    // Winner per case-folded key among REGULAR files (last in manifest order).
    let mut winner: std::collections::HashMap<&str, usize> = std::collections::HashMap::new();
    for (i, f) in manifest.files.iter().enumerate() {
        if is_regular(f) {
            winner.insert(canon.keys[i].as_str(), i);
        }
    }
    let mut kept = Vec::with_capacity(manifest.files.len());
    for (i, mut f) in std::mem::take(&mut manifest.files).into_iter().enumerate() {
        if is_regular(&f) && winner.get(canon.keys[i].as_str()) != Some(&i) {
            continue; // case-duplicate of a later entry — same on-disk file
        }
        f.filename = canon.paths[i].clone();
        kept.push(f);
    }
    manifest.files = kept;
}

impl DepotFiles {
    /// `plan` supplies every file's already-resolved (case-corrected) absolute path from
    /// [`plan_depot_write`] — resolving again here walked the tree a second time per file, all of
    /// it before the driver loop could report the first verify status (see [`CaseResolver`]).
    fn prepare(manifest: &ContentManifest, plan: &DepotWritePlan, target_dir: &str) -> Self {
        let mut slots = Vec::with_capacity(manifest.files.len());
        let mut already_present = 0u64;
        for (file_idx, file) in manifest.files.iter().enumerate() {
            let is_regular =
                file.linktarget.is_empty() && (file.flags & DEPOT_FILE_FLAG_DIRECTORY) == 0;
            // The plan pushes exactly one action per manifest file, in manifest order; fall back to
            // resolving on the spot only if that invariant is ever broken.
            let path = match plan.actions.get(file_idx) {
                Some(action) => action.path().to_string(),
                None => {
                    let rel = crate::store_dl::resolve_existing_case(target_dir, &file.filename);
                    join_target_path(target_dir, &rel)
                }
            };
            // One stat decides three things: how much is already on disk (free-space accounting),
            // whether a directory stands where this file must go (it has to be cleared before the
            // write, or the open fails with EISDIR — a cross-depot name clash or a stale layout),
            // and whether the bytes can be believed when the update delta calls this file unchanged
            // (a missing file, a directory in its place or a different length cannot).
            let (preexisting, blocking_dir, shape_ok) = if is_regular {
                // A link to a FILE is not that file: it is replaced before the write (see
                // `open_regular_file`), so nothing behind it counts as already on disk or trusted.
                let is_link = fs::symlink_metadata(&path)
                    .is_ok_and(|meta| meta.file_type().is_symlink());
                match fs::metadata(&path) {
                    Ok(meta) if meta.is_dir() => (0, true, false),
                    Ok(_) if is_link => (0, false, false),
                    Ok(meta) => (meta.len(), false, meta.is_file() && meta.len() == file.size),
                    Err(_) => (0, false, false),
                }
            } else {
                (0, false, false)
            };
            if is_regular {
                already_present += preexisting.min(file.size);
            }
            let mode = if (file.flags & DEPOT_FILE_FLAG_EXECUTABLE) != 0 {
                0o755
            } else {
                0o644
            };
            slots.push(FileSlot {
                state: Mutex::new(SlotState {
                    handle: None,
                    opened: false,
                }),
                remaining: AtomicUsize::new(if is_regular { file.chunks.len() } else { 0 }),
                trusted: AtomicBool::new(false),
                chunks_all_trusted: false,
                size: file.size,
                preexisting_len: preexisting,
                path,
                mode,
                is_regular,
                blocking_dir,
                shape_ok,
            });
        }
        Self {
            slots,
            base: target_dir.to_string(),
            checked_parents: Mutex::new(std::collections::HashSet::new()),
            already_present_bytes: already_present,
            trusted_chunks: std::collections::HashSet::new(),
        }
    }

    /// True when the update delta proved this file's bytes already match the manifest, so this run
    /// neither hashes nor touches it (and must not count it in the verify counter).
    fn is_trusted(&self, file_idx: usize) -> bool {
        self.slots
            .get(file_idx)
            .is_some_and(|slot| slot.trusted.load(Ordering::Relaxed))
    }

    /// Bytes this run credits as already present (the trusted files). Counted towards progress so a
    /// delta update's bar reflects "most of the install is already there" and still reaches its
    /// total — the jobs of these files were dropped, so nothing else would advance the counter.
    fn trusted_bytes(&self) -> u64 {
        self.slots
            .iter()
            .filter(|slot| slot.is_regular && slot.trusted.load(Ordering::Relaxed))
            .map(|slot| slot.size)
            .sum()
    }

    /// Flag the files the update delta proved unchanged, so every pass that would otherwise
    /// re-hash, re-download or finalize them leaves them alone.
    fn mark_trusted(&self, trusted: &[u32]) {
        for &idx in trusted {
            if let Some(slot) = self.slots.get(idx as usize) {
                // "Unchanged according to the manifests" is not enough: the bytes have to still be
                // the regular file of the manifest's size on disk. A deleted path, a directory in
                // its place or a truncated file keeps its chunk jobs and is revalidated — otherwise
                // the run would skip its jobs and finalize would skip the file, leaving it missing.
                if !slot.shape_ok {
                    continue;
                }
                slot.trusted.store(true, Ordering::Relaxed);
                // Nothing will decrement this: the file is not part of this run's job list.
                slot.remaining.store(0, Ordering::Relaxed);
            }
        }
    }

    /// Indices of the files this run may leave alone (the trusted set as actually applied).
    fn trusted_indices(&self) -> Vec<u32> {
        self.slots
            .iter()
            .enumerate()
            .filter(|(_, slot)| slot.trusted.load(Ordering::Relaxed))
            .map(|(idx, _)| idx as u32)
            .collect()
    }

    /// `make_parent_dirs` for the file path, with the containment answer cached per directory.
    fn create_parent_dirs(&self, path: &Path) -> Result<(), String> {
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                let key = parent.to_string_lossy().to_string();
                if !self
                    .checked_parents
                    .lock()
                    .expect("checked parent set poisoned")
                    .contains(&key)
                {
                    // The FILE path: the check covers its ancestors, and a file directly in the
                    // install root then checks the root against itself (a no-op).
                    ensure_ancestor_within(&self.base, &path.to_string_lossy())?;
                    self.checked_parents
                        .lock()
                        .expect("checked parent set poisoned")
                        .insert(key);
                }
            }
        }
        make_parent_dirs(path, &self.base)
    }

    /// Removes directories standing where this run must write a regular file. Deliberately separate
    /// from [`Self::prepare`]: the free-space preflight runs in between, and a failed preflight has
    /// to leave the old tree in place rather than trade it for a file that never gets written.
    fn clear_blocking_dirs(&self, target_dir: &str) -> Result<(), String> {
        for slot in &self.slots {
            if !slot.blocking_dir {
                continue;
            }
            ensure_ancestor_within(target_dir, &slot.path)?;
            // A symlink to a directory is not a directory: unlink the link, do not recurse through
            // it (the file opened through it would have failed with EISDIR, so it still has to go).
            let is_link = fs::symlink_metadata(&slot.path)
                .map(|meta| meta.file_type().is_symlink())
                .unwrap_or(false);
            let removed = if is_link {
                fs::remove_file(&slot.path)
            } else {
                fs::remove_dir_all(&slot.path)
            };
            removed.map_err(|err| {
                format!("write_depot: replace directory '{}': {err}", slot.path)
            })?;
        }
        Ok(())
    }

    fn mark_trusted_chunks(&mut self, manifest: &ContentManifest, pairs: &[(u32, u32)]) {
        self.trusted_chunks = pairs.iter().copied().collect();
        for (file_idx, file) in manifest.files.iter().enumerate() {
            let all = !file.chunks.is_empty()
                && (0..file.chunks.len())
                    .all(|chunk_idx| self.chunk_is_trusted(file_idx, chunk_idx, &file.chunks[chunk_idx]));
            if let Some(slot) = self.slots.get_mut(file_idx) {
                slot.chunks_all_trusted = all;
            }
        }
    }

    /// True when the update delta proved this chunk unchanged and the file was at least that long
    /// before this run started, so its bytes are on disk without re-hashing them.
    fn chunk_is_trusted(&self, file_idx: usize, chunk_idx: usize, chunk: &ChunkData) -> bool {
        if chunk.cb_original == 0
            || !self.trusted_chunks.contains(&(file_idx as u32, chunk_idx as u32))
        {
            return false;
        }
        let end = chunk.offset.saturating_add(chunk.cb_original as u64);
        self.slots
            .get(file_idx)
            .is_some_and(|slot| slot.is_regular && slot.preexisting_len >= end)
    }

    fn all_chunks_trusted(&self, file_idx: usize) -> bool {
        self.slots
            .get(file_idx)
            .is_some_and(|slot| slot.chunks_all_trusted)
    }

    /// A file needs its on-disk chunks verified only if something is already there (resume/verify).
    /// A fresh file has nothing to verify and re-reading pre-allocated zeros would be wasted IO.
    fn needs_verify(&self, file_idx: usize) -> bool {
        self.slots
            .get(file_idx)
            .map(|s| s.preexisting_len > 0)
            .unwrap_or(false)
    }

    /// Get the shared handle for a file, opening it on first touch. Thread-safe: the first caller
    /// opens, the rest clone the `Arc<File>`. NO file allocation happens here or anywhere else —
    /// files simply EXPAND as the in-order pipeline appends real bytes (see [`OrderedWriter`]).
    fn acquire(&self, file_idx: usize) -> Result<Arc<File>, String> {
        let slot = self
            .slots
            .get(file_idx)
            .ok_or_else(|| "write_depot: bad file index".to_string())?;
        let mut st = slot.state.lock().expect("slot state poisoned");
        if !st.opened {
            self.create_parent_dirs(Path::new(&slot.path))?;
            let file = open_regular_file(&slot.path, true)
                .map_err(|err| format!("write_depot: open '{}': {err}", slot.path))?;
            set_file_mode(Path::new(&slot.path), slot.mode)?;
            st.handle = Some(Arc::new(file));
            st.opened = true;
        }
        st.handle
            .as_ref()
            .map(Arc::clone)
            .ok_or_else(|| format!("write_depot: handle already closed for '{}'", slot.path))
    }

    /// Mark one chunk of a file done. The worker that lands the LAST chunk (`remaining` reaches 0)
    /// sets the file to its exact size, fsyncs it, and closes the shared handle — exactly once,
    /// never per-worker/per-chunk.
    fn complete_chunk(&self, file_idx: usize, handle: &Arc<File>) -> Result<(), String> {
        let slot = self
            .slots
            .get(file_idx)
            .ok_or_else(|| "write_depot: bad file index".to_string())?;
        if slot.remaining.fetch_sub(1, Ordering::AcqRel) == 1 {
            handle
                .set_len(slot.size)
                .map_err(|err| format!("write_depot: final truncate '{}': {err}", slot.path))?;
            handle
                .sync_all()
                .map_err(|err| format!("write_depot: final sync '{}': {err}", slot.path))?;
            // Drop the table's strong ref; the fd closes once the caller's `handle` clone drops.
            slot.state.lock().expect("slot state poisoned").handle = None;
        }
        Ok(())
    }

    /// After the pools join: finalize any regular file the counter path missed — a straggler still
    /// holding an open handle (a safety net; on success this is a no-op) and 0-chunk regular files
    /// (which have no chunk jobs to trigger `complete_chunk`).
    fn finalize_remaining(&self) -> Result<(), String> {
        for slot in &self.slots {
            // A trusted file was never opened by this run and must not be: the 0-chunk branch
            // below would CREATE it (a zero-filled file at the manifest's size) if the user
            // deleted it, which is exactly the silent-corruption case this must not introduce.
            if !slot.is_regular || slot.trusted.load(Ordering::Relaxed) {
                continue;
            }
            let mut st = slot.state.lock().expect("slot state poisoned");
            if let Some(handle) = st.handle.take() {
                handle.set_len(slot.size).map_err(|err| {
                    format!("write_depot: final truncate '{}': {err}", slot.path)
                })?;
                handle
                    .sync_all()
                    .map_err(|err| format!("write_depot: final sync '{}': {err}", slot.path))?;
            } else if !st.opened {
                // 0-chunk regular file (never touched by a worker): ensure it exists at exact size.
                self.create_parent_dirs(Path::new(&slot.path))?;
                let file = open_regular_file(&slot.path, false)
                    .map_err(|err| format!("write_depot: final open '{}': {err}", slot.path))?;
                file.set_len(slot.size).map_err(|err| {
                    format!("write_depot: final truncate '{}': {err}", slot.path)
                })?;
                file.sync_all()
                    .map_err(|err| format!("write_depot: final sync '{}': {err}", slot.path))?;
            }
        }
        Ok(())
    }
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// In-order per-file write state (the append-only pipeline).
// ─────────────────────────────────────────────────────────────────────────────────────────────

/// A decoded chunk that arrived ahead of its file's write cursor. `raw_len` is the compressed
/// size that was reserved against the in-flight byte budget at dispatch; it is freed only when
/// the chunk is actually copied to the target file, so buffered chunks still count against the
/// budget — that is the backpressure that caps the reorder cushion at the fetch-window size.
struct PendingDecoded {
    raw_len: u64,
    data: Vec<u8>,
}

/// One buffered entry in a file's ordered queue: either a decoded chunk awaiting its write
/// position, or an ALREADY-ON-DISK marker parked by the resume/verify skip. The marker carries
/// the verified region's length and lets the drain walk the cursor over it IN ORDER — the one
/// invariant this pipeline rests on. (Bumping the cursor directly at verify time assumed the
/// verified chunks form a contiguous prefix; that breaks after the first mismatch is dispatched
/// for re-download, and jumping the cursor past the unwritten gap strands the re-downloaded
/// chunk in `pending` forever behind it.)
enum PendingEntry {
    Data(PendingDecoded),
    Verified(u64),
}

/// Per-file in-order write state — the per-file sequential copy queue. Every chunk of a file is
/// copied to the target at exactly `cursor` — the current end of the contiguous prefix — so the
/// target file simply EXPANDS on each write (pure appends at EOF) on every storage type: no file
/// allocation of any kind, no sparse holes, no pwrite-past-EOF zero-fill (the exFAT/FUSE freeze).
/// Chunks that decode ahead of their position wait in `pending` (bounded by the fetch window);
/// the verified-prefix cursor also advances through here (resume), so a partially-downloaded
/// file is always a clean prefix on disk. Copying is sequential PER FILE (a file's queue is
/// drained by one worker at a time under its lock) while different files copy fully in parallel.
#[derive(Default)]
struct OrderedWriter {
    /// Next offset to write == bytes copied/verified so far. Mirrored lock-free in a
    /// `Vec<AtomicU64>` so the fetch driver can do its head-of-line budget-bypass check without
    /// blocking on a slow copy.
    cursor: u64,
    /// Out-of-order decoded chunks and verified markers awaiting their position, keyed by offset.
    pending: std::collections::BTreeMap<u64, PendingEntry>,
}

/// Max bytes of one coalesced write batch: the drain below concatenates a contiguous run of
/// decoded chunks into a SINGLE pwrite — 16× fewer FUSE/exFAT round trips than per-chunk writes,
/// which is where this pipeline's write-side CPU went. 16 MiB batches keep that win without
/// delaying any single chunk's copy by more than one card-write (~100 ms at peak card rate).
pub const COALESCE_WRITE_BYTES: u64 = 16 * 1024 * 1024;

/// Pop the buffered chunk sitting exactly at the cursor, if any. Only a chunk at `cursor` may
/// be copied out — anything beyond it would leave a hole, which is precisely what this pipeline
/// forbids. (Test-only: the production drain inlines this check to peek before removing.)
#[cfg(test)]
fn pop_contiguous(writer: &mut OrderedWriter) -> Option<PendingEntry> {
    let (&offset, _) = writer.pending.first_key_value()?;
    if offset != writer.cursor {
        return None;
    }
    writer.pending.remove(&offset)
}

/// Drain every entry now contiguous at the writer's cursor, in order: Verified markers advance
/// the cursor WITHOUT any write (their bytes are already on disk) and decoded chunks are
/// coalesced into single sequential pwrites (see COALESCE_WRITE_BYTES). `complete_chunk` runs
/// per entry in order, so whoever lands the file's last chunk — verified or downloaded — owns
/// the exactly-once finalize (set_len + fsync + close). Caller holds the writer lock.
#[allow(clippy::too_many_arguments)]
fn drain_contiguous(
    writer: &mut OrderedWriter,
    file_idx: usize,
    handle: &Arc<File>,
    files: &DepotFiles,
    cursors: &[AtomicU64],
    in_flight: &AtomicU64,
    budget_released: &Notify,
    bytes_written: &AtomicU64,
    total_bytes: u64,
    progress: Option<&(dyn Fn(u64, u64, bool) + Sync)>,
) -> Result<(), String> {
    loop {
        // Verified markers first: walk the cursor over bytes already on disk.
        loop {
            let at_cursor = matches!(
                writer.pending.first_key_value(),
                Some((&offset, PendingEntry::Verified(_))) if offset == writer.cursor
            );
            if !at_cursor {
                break;
            }
            let Some(PendingEntry::Verified(len)) = writer.pending.remove(&writer.cursor) else {
                unreachable!("verified marker at cursor");
            };
            writer.cursor += len;
            cursors[file_idx].store(writer.cursor, Ordering::Relaxed);
            files.complete_chunk(file_idx, handle)?;
            let total = bytes_written.fetch_add(len, Ordering::Relaxed) + len;
            if let Some(cb) = progress {
                cb(total, total_bytes, true);
            }
        }
        // Then one coalesced batch of decoded data at the cursor.
        let start = writer.cursor;
        let mut batch: Vec<PendingDecoded> = Vec::new();
        let mut batch_bytes = 0u64;
        while batch_bytes < COALESCE_WRITE_BYTES {
            let next_offset = writer.cursor + batch_bytes;
            let at_cursor = matches!(
                writer.pending.first_key_value(),
                Some((&offset, PendingEntry::Data(_))) if offset == next_offset
            );
            if !at_cursor {
                break;
            }
            let Some(PendingEntry::Data(entry)) = writer.pending.remove(&next_offset) else {
                unreachable!("data entry at cursor");
            };
            batch_bytes += entry.data.len() as u64;
            batch.push(entry);
        }
        if batch.is_empty() {
            // No marker walked and no data at the cursor: fully drained.
            break;
        }
        let batch_len = batch.len();
        let mut raw_total = 0u64;
        let buf = if batch_len == 1 {
            let entry = batch.pop().expect("one entry");
            raw_total = entry.raw_len;
            entry.data
        } else {
            let mut buf = Vec::with_capacity(batch_bytes as usize);
            for entry in batch {
                raw_total += entry.raw_len;
                buf.extend_from_slice(&entry.data);
            }
            buf
        };
        if let Err(err) = pwrite_all_at(handle, start, &buf) {
            in_flight.fetch_sub(raw_total, Ordering::Relaxed);
            return Err(format!("write_depot: write at offset {start}: {err}"));
        }
        writer.cursor += batch_bytes;
        cursors[file_idx].store(writer.cursor, Ordering::Relaxed);
        // Wake the fetch driver as soon as copy-complete frees budget. File finalization below
        // may fsync, and an unrelated slow network request must not delay the next dispatch.
        in_flight.fetch_sub(raw_total, Ordering::Relaxed);
        budget_released.notify_one();
        for _ in 0..batch_len {
            files.complete_chunk(file_idx, handle)?;
        }
        let total = bytes_written.fetch_add(batch_bytes, Ordering::Relaxed) + batch_bytes;
        if let Some(cb) = progress {
            cb(total, total_bytes, false);
        }
    }
    Ok(())
}

/// Success assertion, run BEFORE finalize: every regular file's cursor must sit at its exact
/// size with an empty reorder cushion. Catches a stranded-pending bug (verify-skip gap, lost
/// chunk, accounting slip) LOUDLY, before `finalize_remaining`'s set_len could paper over a
/// hole and leave a half-written file behind a successful-looking run.
fn assert_pipeline_drained(files: &DepotFiles, writers: &[Mutex<OrderedWriter>]) -> Result<(), String> {
    for (idx, slot) in files.slots.iter().enumerate() {
        // Trusted (update-delta unchanged) files have no jobs and were never written: their cursor
        // is legitimately 0 while the file holds the manifest's bytes already.
        if !slot.is_regular || slot.trusted.load(Ordering::Relaxed) {
            continue;
        }
        let writer = writers
            .get(idx)
            .ok_or_else(|| "write_depot: writer/slot index mismatch".to_string())?
            .lock()
            .expect("writer poisoned");
        if writer.cursor != slot.size || !writer.pending.is_empty() {
            return Err(format!(
                "write_depot: '{}' incomplete: cursor {}/{} bytes, {} chunk(s) stranded",
                slot.path,
                writer.cursor,
                slot.size,
                writer.pending.len()
            ));
        }
    }
    Ok(())
}

/// Driver-state snapshot published once per driver loop iteration for the stall watchdog (A).
/// Diagnostics only; lock is held for a handful of integer copies, never across I/O.
#[derive(Default)]
struct DriverSnapshot {
    next_job: usize,
    ready_len: usize,
    retry_len: usize,
    inflight_len: usize,
    /// Age of the oldest outstanding dispatch (completions pop the oldest entry, so this is an
    /// approximation under out-of-order completion — bounded by the reqwest timeout anyway).
    oldest_dispatch_ms: u64,
}

/// One unfinished file's stall state. `pending == None` means the writer mutex was HELD at sample
/// time — during a stall that is the wedge signal: a worker is parked inside the drain/pwrite for
/// exactly this file.
struct FileStall {
    file_idx: usize,
    cursor: u64,
    size: u64,
    pending: Option<usize>,
}

/// The A-dump: one line capturing WHERE the pipeline is stuck when zero progress is detected —
/// byte reservations vs budget, dispatch position, queue depths, in-flight request count, and the
/// unfinished files with cursor / parked-chunk depth / lock state.
fn stall_dump_line(
    depot_id: u32,
    idle: Duration,
    written: u64,
    total: u64,
    reserved: u64,
    budget: u64,
    jobs_len: usize,
    snap: &DriverSnapshot,
    files: &[FileStall],
) -> String {
    const MIB: u64 = 1024 * 1024;
    const MB: u64 = 1_000_000;
    let mut line = format!(
        "write-stall depot={depot_id} idle={}s written={}/{}MB reserved={}/{}MiB dispatched={}/{jobs_len} ready={} retry={} inflight_req={} oldest_req={}ms",
        idle.as_secs(),
        written / MB,
        total / MB,
        reserved / MIB,
        budget / MIB,
        snap.next_job,
        snap.ready_len,
        snap.retry_len,
        snap.inflight_len,
        snap.oldest_dispatch_ms,
    );
    for f in files {
        match f.pending {
            Some(pending) => line.push_str(&format!(
                " f{}={}/{}MB pending={pending}",
                f.file_idx,
                f.cursor / MB,
                f.size / MB
            )),
            None => line.push_str(&format!(
                " f{}={}/{}MB lock=HELD",
                f.file_idx,
                f.cursor / MB,
                f.size / MB
            )),
        }
    }
    line
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// Depot write entry point.
// ─────────────────────────────────────────────────────────────────────────────────────────────

pub fn write_depot_sequential(
    manifest: &ContentManifest,
    depot_key: &[u8],
    cdn: &CdnClient,
    servers: &[CContentServerDirectoryServerInfo],
    target_dir: &str,
    options: DepotWriteOptions<'_>,
) -> DepotWriteResult {
    let mut plan = match plan_depot_write(
        manifest,
        depot_key,
        servers.len(),
        target_dir,
        options.max_workers,
    ) {
        Ok(plan) => plan,
        Err(error) => return error,
    };

    let mut files = DepotFiles::prepare(manifest, &plan, target_dir);
    if let Some(trusted_chunks) = options.trusted_chunks {
        if !trusted_chunks.is_empty() {
            files.mark_trusted_chunks(manifest, trusted_chunks);
        }
    }
    if let Some(trusted) = options.trusted_files {
        files.mark_trusted(trusted);
    }
    // Update delta: drop the jobs of files the previous manifest proves unchanged, so this run never
    // re-hashes or re-downloads them (Steam's own update behaviour). Applied AFTER `prepare`, and by
    // the set it actually trusted: a file the delta called unchanged but whose shape on disk is not
    // that file (deleted, a directory in its place, a different length) must keep its jobs.
    if options.trusted_files.is_some() {
        // A set, not a linear scan: a big depot has ~10^5 chunk jobs and can have as many trusted
        // files, and this filter runs before a single byte moves.
        let trusted: std::collections::HashSet<u32> =
            files.trusted_indices().into_iter().collect();
        if !trusted.is_empty() {
            plan.chunk_jobs.retain(|job| !trusted.contains(&job.file_idx));
            plan.worker_count = clamp_worker_count(options.max_workers, plan.chunk_jobs.len());
        }
    }

    // Free-space guard using the EXACT manifest sizes (ground truth), minus what is already on disk.
    // Conservative: only fail when statvfs succeeds with a sane non-zero figure and the deficit
    // clearly exceeds the margin — a wrong statvfs must never false-fail a valid download.
    let needed = plan.total_bytes.saturating_sub(files.already_present_bytes);
    if let Some(available) = available_space_bytes(target_dir) {
        if available > 0 && available.saturating_add(FREE_SPACE_MARGIN_BYTES) < needed {
            return DepotWriteResult::fail(
                format!(
                    "write_depot: not enough free space (need {} MiB, have {} MiB)",
                    needed / (1024 * 1024),
                    available / (1024 * 1024)
                ),
            );
        }
    }

    // Report the verify/update phase as soon as its candidate count is known — before the layout
    // pass and before the first chunk of the driver loop — so the UI leaves its previous state and
    // shows the real denominator instead of staying silent through the remaining pre-pass. The
    // counter takes over from the driver below, one file at a time. An empty path is deliberate:
    // no single file is being hashed yet, and the UI string only renders `(n/N)`.
    if let Some(status) = options.status {
        let total = verify_file_total(manifest, &files);
        if total > 0 {
            status("", 0, total);
        }
    }

    // Preflight passed: now the directories standing in a file's place can go. Any failure here is
    // the run's failure, not a silent EISDIR later.
    if let Err(error) = files.clear_blocking_dirs(target_dir) {
        return DepotWriteResult::fail(error);
    }

    let layout = create_depot_layout(&plan, target_dir);
    if !layout.ok() {
        return layout;
    }

    let meter = BandwidthMeter::new(servers);
    let depot_id = manifest.metadata.depot_id;

    let result = if plan.worker_count > 1 && plan.chunk_jobs.len() > 1 && !servers.is_empty() {
        write_depot_parallel(
            manifest, depot_key, cdn, servers, &plan, &options, &files, &meter, target_dir,
        )
    } else {
        write_depot_single(
            manifest, depot_key, cdn, servers, &plan, &options, &files, &meter,
        )
    };

    if let Some(log) = options.log {
        log(&meter.summary_line(depot_id));
    }
    result
}

/// Single-connection path (1 worker or ≤1 chunk). No concurrency, so a plain positioned write is
/// race-free; still uses the held-handle table so it never re-opens per chunk.
#[allow(clippy::too_many_arguments)]
fn write_depot_single(
    manifest: &ContentManifest,
    depot_key: &[u8],
    cdn: &CdnClient,
    servers: &[CContentServerDirectoryServerInfo],
    plan: &DepotWritePlan,
    options: &DepotWriteOptions<'_>,
    files: &DepotFiles,
    meter: &BandwidthMeter,
) -> DepotWriteResult {
    let total_bytes = plan.total_bytes;
    let mut bytes_written = 0u64;
    let mut conn = cdn.open_connection();
    let mut last_verify_file: Option<usize> = None;
    // 1-based index of the file being re-hashed among the depot's verify candidates (files
    // with pre-existing on-disk bytes), for the UI status row.
    let mut verify_seen = 0u32;
    let verify_total = if options.status.is_some() {
        verify_file_total(manifest, files)
    } else {
        0
    };
    // Delta update: the trusted files' jobs were dropped, so nothing would ever advance the counter
    // for them. Credit their bytes up front (they ARE on disk) so the bar reaches its total and an
    // all-trusted depot still reports progress.
    // `verifying = true`, deliberately: these bytes were not downloaded, and that flag is what the
    // caller keys on for two separate things — it keeps them out of the "bytes downloaded" stat, and
    // it gates the background CDN probe, which must start only on the first REAL downloaded byte (a
    // depot whose every file is trusted has nothing to probe for).
    bytes_written += files.trusted_bytes();
    if let Some(on_progress) = options.on_progress {
        if bytes_written > 0 {
            on_progress(bytes_written, total_bytes, true);
        }
    }
    for (job_index, job) in plan.chunk_jobs.iter().enumerate() {
        if options
            .cancel
            .is_some_and(|cancel| cancel.load(Ordering::Relaxed))
        {
            return DepotWriteResult::fail("cancelled");
        }
        let file_idx = job.file_idx as usize;
        let file = match manifest.files.get(file_idx) {
            Some(file) => file,
            None => return DepotWriteResult::fail("bad file index"),
        };
        let chunk = match file.chunks.get(job.chunk_idx as usize) {
            Some(chunk) => chunk,
            None => return DepotWriteResult::fail("bad chunk index"),
        };
        if files.needs_verify(file_idx)
            && !files.all_chunks_trusted(file_idx)
            && last_verify_file != Some(file_idx)
        {
            // Resume/verify: report the file whose on-disk chunks are being re-hashed.
            last_verify_file = Some(file_idx);
            verify_seen += 1;
            if let Some(status) = options.status {
                status(&file.filename, verify_seen, verify_total);
            }
        }
        let handle = match files.acquire(file_idx) {
            Ok(handle) => handle,
            Err(error) => return DepotWriteResult::fail(error),
        };
        if files.needs_verify(file_idx)
            && (files.chunk_is_trusted(file_idx, job.chunk_idx as usize, chunk)
                || existing_chunk_matches(&handle, chunk))
        {
            bytes_written += chunk.cb_original as u64;
            if let Some(on_progress) = options.on_progress {
                on_progress(bytes_written, total_bytes, true);
            }
            if let Err(error) = files.complete_chunk(file_idx, &handle) {
                return DepotWriteResult::fail(error);
            }
            continue;
        }
        match fetch_process_write_chunk(
            cdn,
            Some(&mut conn),
            servers,
            manifest,
            file_idx,
            job.chunk_idx as usize,
            depot_key,
            &handle,
            options.cdn_auth_token,
            options.auth_token_refresher,
            // CDN-probe ranking picks the starting host when it has landed; else round-robin.
            options
                .probe_hints
                .as_ref()
                .and_then(|hints| hints.best_server_index(servers))
                .unwrap_or(job_index % servers.len()),
            options.timeout,
            Some(meter),
        ) {
            Ok(bytes) => {
                bytes_written += bytes;
                if let Some(on_progress) = options.on_progress {
                    on_progress(bytes_written, total_bytes, false);
                }
                if let Err(error) = files.complete_chunk(file_idx, &handle) {
                    return DepotWriteResult::fail(error);
                }
            }
            Err(error) => return DepotWriteResult::fail(error),
        }
    }

    if let Err(error) = files.finalize_remaining() {
        return DepotWriteResult::fail(error);
    }

    DepotWriteResult {
        files_written: plan.files_written,
        bytes_written,
        error: String::new(),
    }
}

/// Decoupled fetch→process depot writer with an IN-ORDER per-file append pipeline.
///
/// The **fetch side** is an async driver on ONE tokio current-thread runtime (built here so the rest
/// of the `.so` stays sync): it keeps up to an ADAPTIVE window of lightweight chunk requests in flight
/// (async tasks, not OS threads), fanned across CDN hosts with a per-host cap and speed-ranked
/// selection, dispatching jobs in per-file OFFSET order, and hands each fetched RAW (still-encrypted)
/// chunk to a byte-budget-bounded channel. A chunk already correct on disk is counted as verifying and
/// never fetched — it advances the file's copy cursor instead. The **process side** is a pool of OS
/// threads draining the channel: each decrypts+decompresses its chunk, enqueues it in the per-file
/// [`OrderedWriter`] copy queue, then drains the contiguous run at the cursor — every copy expands
/// the target file at EOF, so no file is ever allocated and no write can trigger a filesystem
/// zero-fill (the exFAT/FUSE freeze this design replaced). Copying is sequential per file, parallel
/// across files; each file finalizes exactly once as its last chunk lands.
///
/// Slow-connection safety is structural: growth stops the moment throughput plateaus (a thin link
/// plateaus almost immediately), the window shrinks proportionally on REAL errors (429 / timeout /
/// connection reset / 5xx) with a cooldown, it never exceeds the per-host cap or tier ceiling, and the
/// byte budget hard-bounds memory regardless of window. The budget cannot deadlock the pipeline: a
/// head-of-line chunk (offset == its file's cursor) is always admitted, so the gap everything waits
/// on is always in flight or retrying, and the reorder cushion is bounded by the window.
#[allow(clippy::too_many_arguments)]
fn write_depot_parallel(
    manifest: &ContentManifest,
    depot_key: &[u8],
    cdn: &CdnClient,
    servers: &[CContentServerDirectoryServerInfo],
    plan: &DepotWritePlan,
    options: &DepotWriteOptions<'_>,
    files: &DepotFiles,
    meter: &BandwidthMeter,
    target_dir: &str,
) -> DepotWriteResult {
    let total_bytes = plan.total_bytes;
    // See the single path: trusted (delta-unchanged) files keep their bytes on disk and have no
    // jobs, so their size seeds the counter or the bar stops short of its total (and the watchdog
    // would see a depot that never advances).
    let bytes_written = AtomicU64::new(files.trusted_bytes());
    let in_flight = AtomicU64::new(0);
    let budget_released = Notify::new();
    let fetched_pending = AtomicU64::new(0);
    let reported = AtomicU64::new(0);
    let last_written = Mutex::new(0u64);
    let driver_state: Mutex<DriverSnapshot> = Mutex::new(DriverSnapshot::default());
    let error_slot: Mutex<Option<String>> = Mutex::new(None);
    let reporter_done = AtomicBool::new(false);
    let jobs = &plan.chunk_jobs;

    // Per-file copy queues: decoded chunks are copied to the target strictly in offset order
    // (the file simply expands on each copy), so no file is ever allocated and no write can
    // trigger a filesystem zero-fill. `writers` is the mutex-guarded reorder cushion; `cursors`
    // is the lock-free mirror the fetch driver reads for its head-of-line budget bypass.
    let writers: Vec<Mutex<OrderedWriter>> =
        manifest.files.iter().map(|_| Mutex::new(OrderedWriter::default())).collect();
    let cursors: Vec<AtomicU64> = manifest.files.iter().map(|_| AtomicU64::new(0)).collect();

    let proc_count = (options.max_process_workers as usize).max(1).min(jobs.len());
    let cdn_auth_token = options.cdn_auth_token;
    let auth_token_refresher = options.auth_token_refresher;
    let auth_tokens: Mutex<HashMap<String, String>> = Mutex::new(HashMap::new());
    let timeout = options.timeout;
    let cancel = options.cancel;
    let progress = options.on_progress;
    let log = options.log;
    let status = options.status;
    let depot_id = manifest.metadata.depot_id;

    // Tier ceiling → adaptive window bounds (clamped to distinct-hosts × per-host-cap).
    let distinct_hosts = distinct_host_count(servers);
    let (bootstrap, win_min, win_max) =
        window_bounds(options.max_workers as usize, distinct_hosts, PER_HOST_CAP);
    // The in-flight byte budget is sized from the SAME effective ceiling the window is bounded by, so
    // memory stops being the thing that refuses a slot the window already decided is safe.
    let budget = inflight_budget_bytes(win_max);
    if let Some(log) = log {
        // One line per depot showing exactly how the ceiling was derived, so a low ceiling is
        // attributable to the tier or to the host count without guessing — and what byte budget that
        // ceiling bought, so a future `budget_stalls` spike is attributable too.
        log(&format!(
            "fetch-window depot={depot_id} init window={bootstrap} (min={win_min} max={win_max}) \
tier_max={} servers={} distinct_hosts={distinct_hosts} per_host_cap={PER_HOST_CAP} \
host_ceiling={} budget={}MiB reason=start",
            options.max_workers,
            servers.len(),
            distinct_hosts.saturating_mul(PER_HOST_CAP),
            budget / (1024 * 1024),
        ));
    }

    let fetched_pending = &fetched_pending;
    let reported = &reported;
    let last_written = &last_written;
    let pool_progress = move |total: u64, total_bytes: u64, verifying: bool| {
        let shown = {
            let mut last = last_written.lock().expect("progress lock poisoned");
            if !verifying {
                let delta = total.saturating_sub(*last);
                let prev = fetched_pending.load(Ordering::Relaxed);
                fetched_pending.store(prev.saturating_sub(delta), Ordering::Relaxed);
            }
            *last = (*last).max(total);
            (total + fetched_pending.load(Ordering::Relaxed)).min(total_bytes)
        };
        if let Some(cb) = progress {
            if verifying {
                cb(total, total_bytes, true);
            } else {
                let prev = reported.fetch_max(shown, Ordering::Relaxed);
                cb(prev.max(shown), total_bytes, false);
            }
        }
    };
    let pool_progress: Option<&(dyn Fn(u64, u64, bool) + Sync)> = Some(&pool_progress);
    let scope_result = thread::scope(|scope| -> DepotWriteResult {
        // Async(fetch) → sync(process) hand-off: a tokio unbounded mpsc. The fetch side uses the
        // non-blocking `send` (never parks a tokio worker); the process side drains with
        // `blocking_recv`. Memory is bounded not by channel capacity but by the RAW byte budget
        // enforced at DISPATCH. `rx` is created inside the scope, so it is shared as an owned `Arc`
        // clone per process worker.
        let (tx, rx) = tokio::sync::mpsc::unbounded_channel::<(ChunkWriteJob, Vec<u8>)>();
        let rx = Arc::new(Mutex::new(rx));
        // Reference bindings so the `move` workers capture Copy references, not the owned locals.
        let bytes_written = &bytes_written;
        let in_flight = &in_flight;
        let budget_released = &budget_released;
        let error_slot = &error_slot;
        let reporter_done = &reporter_done;
        let writers = &writers;
        let cursors = &cursors;

        // Periodic throughput reporter — atomics only, never on the fetch hot path.
        let reporter = if log.is_some() {
            Some(scope.spawn(move || loop {
                let mut waited = 0u64;
                while waited < BANDWIDTH_LOG_INTERVAL_MS {
                    if reporter_done.load(Ordering::Relaxed) {
                        return;
                    }
                    thread::sleep(Duration::from_millis(100));
                    waited += 100;
                }
                if reporter_done.load(Ordering::Relaxed) {
                    return;
                }
                if let Some(log) = log {
                    log(&meter.summary_line(depot_id));
                }
            }))
        } else {
            None
        };

        // ── Stall watchdog (A: state dump, B: write-lease deadline). Always runs, even with
        // logging off: the dump needs the log callback, the abort does not. ──
        let driver_state = &driver_state;
        let watchdog = scope.spawn(move || {
            let mut last_written = bytes_written.load(Ordering::Relaxed);
            let mut idle = Duration::ZERO;
            let mut last_dump_idle = Duration::ZERO;
            loop {
                let mut waited = Duration::ZERO;
                while waited < STALL_POLL {
                    if reporter_done.load(Ordering::Relaxed) {
                        return;
                    }
                    thread::sleep(Duration::from_millis(100));
                    waited += Duration::from_millis(100);
                }
                if reporter_done.load(Ordering::Relaxed)
                    || cancel.is_some_and(|c| c.load(Ordering::Relaxed))
                    || error_slot.lock().expect("err slot poisoned").is_some()
                {
                    return;
                }
                let written = bytes_written.load(Ordering::Relaxed);
                if written != last_written {
                    last_written = written;
                    idle = Duration::ZERO;
                    last_dump_idle = Duration::ZERO;
                    continue;
                }
                if written >= total_bytes {
                    return; // nothing left to write; the drain is someone else's wait
                }
                idle += STALL_POLL;
                if idle >= STALL_ABORT_AFTER {
                    record_first_error(
                        error_slot,
                        format!(
                            "write stall: no chunk completed within timeout ({}s idle, {} MiB \
                             reserved) — aborting depot so the store retry resumes from the snapshot",
                            idle.as_secs(),
                            in_flight.load(Ordering::Relaxed) / (1024 * 1024),
                        ),
                    );
                    return;
                }
                if idle >= STALL_LOG_AFTER && idle - last_dump_idle >= STALL_LOG_EVERY {
                    last_dump_idle = idle;
                    if let Some(log) = log {
                        let snap = driver_state.lock().expect("driver state poisoned");
                        let mut states = Vec::new();
                        for (idx, file) in manifest.files.iter().enumerate() {
                            let cursor = cursors
                                .get(idx)
                                .map(|c| c.load(Ordering::Relaxed))
                                .unwrap_or(0);
                            if cursor >= file.size {
                                continue;
                            }
                            // try_lock failure = a worker holds this writer = it is INSIDE the
                            // drain/pwrite for exactly this file (the wedge signal).
                            let pending = writers
                                .get(idx)
                                .map(|w| w.try_lock().ok().map(|g| g.pending.len()))
                                .unwrap_or(None);
                            states.push(FileStall {
                                file_idx: idx,
                                cursor,
                                size: file.size,
                                pending,
                            });
                            if states.len() >= STALL_DUMP_MAX_FILES {
                                break;
                            }
                        }
                        let line = stall_dump_line(
                            depot_id,
                            idle,
                            written,
                            total_bytes,
                            in_flight.load(Ordering::Relaxed),
                            budget,
                            jobs.len(),
                            &snap,
                            &states,
                        );
                        drop(snap);
                        log(&line);
                    }
                }
            }
        });

        // ── Process pool: decrypt + decompress + positioned-write each fetched chunk. ──
        // Unchanged from B2a except the receiver is a tokio mpsc drained with `blocking_recv`.
        let mut proc_handles = Vec::with_capacity(proc_count);
        for _ in 0..proc_count {
            let rx = Arc::clone(&rx);
            proc_handles.push(scope.spawn(move || {
                loop {
                    if cancel.is_some_and(|c| c.load(Ordering::Relaxed)) {
                        return;
                    }
                    if error_slot.lock().expect("err slot poisoned").is_some() {
                        return;
                    }
                    // Lock held only across the (fast) dequeue; the decode+write below runs unlocked.
                    let msg = {
                        let mut guard = rx.lock().expect("rx poisoned");
                        guard.blocking_recv()
                    };
                    let (job, raw) = match msg {
                        Some(item) => item,
                        None => return,
                    };
                    let raw_len = raw.len() as u64;
                    let file_idx = job.file_idx as usize;
                    let file = match manifest.files.get(file_idx) {
                        Some(file) => file,
                        None => {
                            in_flight.fetch_sub(raw_len, Ordering::Relaxed);
                            record_first_error(error_slot, "bad file index".to_string());
                            return;
                        }
                    };
                    let chunk = match file.chunks.get(job.chunk_idx as usize) {
                        Some(chunk) => chunk,
                        None => {
                            in_flight.fetch_sub(raw_len, Ordering::Relaxed);
                            record_first_error(error_slot, "bad chunk index".to_string());
                            return;
                        }
                    };
                    // Decode (decrypt + decompress) WITHOUT copying; the chunk then waits in the
                    // per-file copy queue until every chunk before it has landed.
                    let processed = process_depot_chunk(&raw, depot_key, chunk.crc, chunk.cb_original);
                    drop(raw);
                    if !processed.ok() {
                        in_flight.fetch_sub(raw_len, Ordering::Relaxed);
                        record_first_error(error_slot, format!("decode: {}", processed.error));
                        return;
                    }
                    let handle = match files.acquire(file_idx) {
                        Ok(handle) => handle,
                        Err(error) => {
                            in_flight.fetch_sub(raw_len, Ordering::Relaxed);
                            record_first_error(error_slot, error);
                            return;
                        }
                    };
                    // Enqueue, then drain the contiguous run at the cursor — the per-file
                    // sequential copy. One worker may copy several queued chunks here, batching
                    // the appends of a single file; other files copy in parallel. The writers
                    // mutex serializes this file, so the cursor only moves inside the drain.
                    let mut writer = writers[file_idx].lock().expect("writer poisoned");
                    writer.pending.insert(
                        chunk.offset,
                        PendingEntry::Data(PendingDecoded {
                            raw_len,
                            data: processed.data,
                        }),
                    );
                    if let Err(error) = drain_contiguous(
                        &mut writer,
                        file_idx,
                        &handle,
                        files,
                        cursors,
                        in_flight,
                        budget_released,
                        bytes_written,
                        total_bytes,
                        pool_progress,
                    ) {
                        record_first_error(error_slot, error);
                        return;
                    }
                }
            }));
        }

        // ── Async fetch driver: keep an adaptive window of requests in flight on one runtime. ──
        // `tx` is MOVED in and dropped when the driver returns, which closes the channel so the
        // process pool's `blocking_recv` returns `None` and its workers exit.
        match tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
        {
            Ok(rt) => {
                rt.block_on(run_async_fetch_driver(
                    manifest,
                    servers,
                    cdn,
                    files,
                    jobs,
                    writers,
                    cursors,
                    bytes_written,
                    in_flight,
                    budget_released,
                    error_slot,
                    cancel,
                    progress,
                    fetched_pending,
                    reported,
                    meter,
                    log,
                    status,
                    tx,
                    cdn_auth_token,
                    auth_token_refresher,
                    &auth_tokens,
                    options.probe_hints.as_ref(),
                    timeout,
                    total_bytes,
                    budget,
                    target_dir,
                    driver_state,
                    bootstrap,
                    win_min,
                    win_max,
                    depot_id,
                ));
            }
            Err(err) => {
                record_first_error(error_slot, format!("write_depot: tokio runtime: {err}"));
                drop(tx);
            }
        }

        for handle in proc_handles {
            let _ = handle.join();
        }
        reporter_done.store(true, Ordering::Relaxed);
        let _ = watchdog.join();
        if let Some(reporter) = reporter {
            let _ = reporter.join();
        }

        if cancel.is_some_and(|c| c.load(Ordering::Relaxed)) {
            return DepotWriteResult::fail("cancelled");
        }
        if let Some(error) = error_slot.lock().expect("err slot poisoned").take() {
            return DepotWriteResult::fail(error);
        }
        DepotWriteResult {
            files_written: plan.files_written,
            bytes_written: bytes_written.load(Ordering::Relaxed),
            error: String::new(),
        }
    });

    if !scope_result.ok() {
        return scope_result;
    }
    // Fail loudly if anything is stranded: every file's cursor must sit at its exact size with
    // an empty reorder cushion, BEFORE finalize_remaining's set_len could paper over a hole and
    // journal a corrupt depot (the verify-skip gap bug class). Resume trust is unsafe here.
    if let Err(error) = assert_pipeline_drained(&files, &writers) {
        return DepotWriteResult::fail(error);
    }
    if let Err(error) = files.finalize_remaining() {
        return DepotWriteResult::fail(error);
    }
    scope_result
}

/// Wake stalled dispatch without cancelling the requests being polled. Writers can release the
/// byte budget while the only remaining request is slow; retry/host deadlines and cancellation
/// also need attention without a completion. Notify stores a permit if the release races the wait.
async fn next_fetch_or_dispatch_wakeup<F>(
    inflight: &mut FuturesUnordered<F>,
    budget_released: &Notify,
    maintenance_interval: Duration,
) -> Option<F::Output>
where
    F: Future,
{
    let has_inflight = !inflight.is_empty();
    let mut next = std::pin::pin!(inflight.next());
    let mut released = std::pin::pin!(budget_released.notified());
    let mut tick = std::pin::pin!(tokio::time::sleep(maintenance_interval));
    futures_util::future::poll_fn(|cx| {
        // Always drive the network first, even when writes keep producing notifications.
        if has_inflight {
            if let Poll::Ready(done) = next.as_mut().poll(cx) {
                return Poll::Ready(done);
            }
        }
        if released.as_mut().poll(cx).is_ready() || tick.as_mut().poll(cx).is_ready() {
            return Poll::Ready(None);
        }
        Poll::Pending
    })
    .await
}

/// The async fetch driver — runs on one tokio current-thread runtime via `block_on`. It keeps an
/// adaptive window of chunk requests in flight in a [`FuturesUnordered`] (NOT spawned: the futures
/// borrow the depot state directly, and dropping the set ABORTS every in-flight request — that is the
/// cancel/error teardown). It dispatches jobs in per-file OFFSET order (each file's copy queue
/// absorbs completion reordering), skips already-correct chunks inline while advancing the per-file
/// copy cursor (resume/verify), reserves the byte budget at DISPATCH with a head-of-line bypass,
/// and hands raw chunks to the process pool. `tx` is dropped on return.
#[allow(clippy::too_many_arguments)]
async fn run_async_fetch_driver(
    manifest: &ContentManifest,
    servers: &[CContentServerDirectoryServerInfo],
    cdn: &CdnClient,
    files: &DepotFiles,
    jobs: &[ChunkWriteJob],
    writers: &[Mutex<OrderedWriter>],
    cursors: &[AtomicU64],
    bytes_written: &AtomicU64,
    in_flight: &AtomicU64,
    budget_released: &Notify,
    error_slot: &Mutex<Option<String>>,
    cancel: Option<&AtomicBool>,
    progress: Option<DepotChunkProgressCallback<'_>>,
    fetched_pending: &AtomicU64,
    reported: &AtomicU64,
    meter: &BandwidthMeter,
    log: Option<DepotLogCallback<'_>>,
    status: Option<DepotStatusCallback<'_>>,
    tx: tokio::sync::mpsc::UnboundedSender<(ChunkWriteJob, Vec<u8>)>,
    cdn_auth_token: &str,
    auth_token_refresher: Option<&CdnAuthTokenRefresher>,
    // Per-host CDN auth tokens issued after a 401/403 (see the fetch future below).
    auth_tokens: &Mutex<HashMap<String, String>>,
    // Live assigned-server ranking from the background CDN probe (drained once per update).
    probe_hints: Option<&Arc<crate::store_dl::steam::cdn_probe::ProbeHints>>,
    timeout: Duration,
    total_bytes: u64,
    budget: u64,
    install_dir: &str,
    driver_state: &Mutex<DriverSnapshot>,
    bootstrap: usize,
    win_min: usize,
    win_max: usize,
    depot_id: u32,
) {
    let async_client = match AsyncCdnClient::new(cdn.ca_bundle_path(), PER_HOST_CAP) {
        Ok(client) => client,
        Err(err) => {
            record_first_error(error_slot, format!("write_depot: {err}"));
            drop(tx);
            return;
        }
    };

    // LEDBAT queueing-delay signal: a TCP-connect prober on the assigned CDN hosts (stops on drop).
    let queue_delay = Arc::new(QueueDelay::new());
    let _rtt_prober = RttProber::spawn(
        servers.iter().map(|s| s.host.clone()).collect(),
        Arc::clone(&queue_delay),
    );
    let mut window = AdaptiveWindow::new(bootstrap, win_min, win_max, Instant::now())
        // win_max = distinct_hosts × PER_HOST_CAP (capped), so this recovers the host count:
        // the congestion shrink floors there (see the field doc).
        .with_congestion_floor(win_max / PER_HOST_CAP)
        .with_queue_delay(queue_delay);
    let mut sched = FetchScheduler::new(servers, PER_HOST_CAP);
    let server_host = sched.server_host.clone();
    let host_sems = sched.host_sems.clone();
    let backup_control = BackupControl::new(sched.health.len(), win_max);
    let mut inflight: FuturesUnordered<_> = FuturesUnordered::new();
    let mut ready: VecDeque<ChunkWriteJob> = VecDeque::new();
    let mut retry: VecDeque<PendingChunk> = VecDeque::new();
    let mut next_job = 0usize;
    let mut verify_since_yield: u32 = 0;
    // Resume/verify UI state, hoisted out of the driver loop so the reported file index is
    // monotonic across dispatch passes: 1-based index of the file being re-hashed among the
    // depot's verify candidates (files with pre-existing on-disk bytes).
    let mut last_verify_file: Option<usize> = None;
    let mut verify_seen = 0u32;
    let verify_total = if status.is_some() {
        verify_file_total(manifest, files)
    } else {
        0
    };
    let mut dispatch_ages: VecDeque<Instant> = VecDeque::new();
    let mut hints_generation = 0u64;
    let mut completed_since_probe = false;

    loop {
        if cancel.is_some_and(|c| c.load(Ordering::Relaxed))
            || error_slot.lock().expect("err slot poisoned").is_some()
        {
            break;
        }
        // CDN probe hints: apply the published server ranking exactly once per update
        // (cheap mutex read per loop turn; the ranking itself reprioritizes the scheduler).
        if let Some(hints) = probe_hints {
            if let Some((generation, results, bad)) = hints.take_update(hints_generation) {
                hints_generation = generation;
                sched.apply_probe_hints(&results, &bad);
                if let Some(log) = log {
                    let ranked = results
                        .iter()
                        .take(4)
                        .map(|r| {
                            format!("{} {:.1}MB/s", r.host, r.bytes_per_sec as f64 / 1_048_576.0)
                        })
                        .collect::<Vec<_>>()
                        .join(" ");
                    log(&format!(
                        "cdn-probe depot={depot_id} ranked={} bad={} top: {ranked}",
                        results.len(),
                        bad.len(),
                    ));
                }
            }
        }
        {
            let mut snap = driver_state.lock().expect("driver state poisoned");
            snap.next_job = next_job;
            snap.ready_len = ready.len();
            snap.retry_len = retry.len();
            snap.inflight_len = inflight.len();
            snap.oldest_dispatch_ms = dispatch_ages
                .front()
                .map(|t| t.elapsed().as_millis().min(u64::MAX as u128) as u64)
                .unwrap_or(0);
        }
        let probe_now = Instant::now();
        // A writer notification or maintenance tick is not a congestion measurement. Preserve
        // completion-driven window decisions instead of feeding idle ticks into the controller.
        if completed_since_probe {
            completed_since_probe = false;
            if window.maybe_probe(probe_now, meter.total_bytes()) {
                if let Some(log) = log {
                    log(&window.summary_line(depot_id, inflight.len(), probe_now));
                }
            }
        }

        backup_control.update(
            &sched,
            window.current,
            next_job >= jobs.len() && ready.is_empty(),
        );
        // ── Dispatch up to the current window ──
        let mut aborted = false;
        while inflight.len() < window.current
            && backup_control.physical.load(Ordering::Relaxed) < window.current
        {
            if cancel.is_some_and(|c| c.load(Ordering::Relaxed))
                || error_slot.lock().expect("err slot poisoned").is_some()
            {
                aborted = true;
                break;
            }
            let now = Instant::now();

            // Refill `ready` from fresh jobs, skipping already-correct chunks inline (resume/verify).
            while ready.is_empty()
                && next_job < jobs.len()
                && !retry.front().is_some_and(|p| p.not_before <= now)
            {
                let job = jobs[next_job];
                next_job += 1;
                let file_idx = job.file_idx as usize;
                if files.needs_verify(file_idx) {
                    if last_verify_file != Some(file_idx) && !files.all_chunks_trusted(file_idx) {
                        // Resume/verify: report the file whose on-disk chunks are being re-hashed.
                        last_verify_file = Some(file_idx);
                        verify_seen += 1;
                        if let (Some(status), Some(file)) = (status, manifest.files.get(file_idx)) {
                            status(&file.filename, verify_seen, verify_total);
                        }
                    }
                    let handle = match files.acquire(file_idx) {
                        Ok(handle) => handle,
                        Err(error) => {
                            record_first_error(error_slot, error);
                            aborted = true;
                            break;
                        }
                    };
                    let chunk = match manifest
                        .files
                        .get(file_idx)
                        .and_then(|f| f.chunks.get(job.chunk_idx as usize))
                    {
                        Some(chunk) => chunk,
                        None => {
                            record_first_error(error_slot, "bad chunk index".to_string());
                            aborted = true;
                            break;
                        }
                    };
                    if files.chunk_is_trusted(file_idx, job.chunk_idx as usize, chunk)
                        || existing_chunk_matches(&handle, chunk)
                    {
                        // Already on disk: park a Verified marker at the chunk's offset and let
                        // the normal drain walk the cursor over it IN ORDER. Never bump the
                        // cursor here directly — that assumed verified chunks form a contiguous
                        // prefix, which breaks once a mismatching chunk has been dispatched for
                        // re-download: later verified chunks would jump the cursor past the
                        // unwritten gap and strand the re-downloaded chunk in `pending` forever
                        // (finalize would then set_len over the hole and journal a corrupt
                        // depot).
                        let mut w = writers[file_idx].lock().expect("writer poisoned");
                        w.pending.insert(
                            chunk.offset,
                            PendingEntry::Verified(chunk.cb_original as u64),
                        );
                        if let Err(error) = drain_contiguous(
                            &mut w,
                            file_idx,
                            &handle,
                            files,
                            cursors,
                            in_flight,
                            budget_released,
                            bytes_written,
                            total_bytes,
                            progress,
                        ) {
                            record_first_error(error_slot, error);
                            aborted = true;
                            break;
                        }
                        drop(w);
                        verify_since_yield += 1;
                        // While the pipe is busy, don't let a long verify run starve in-flight
                        // fetches; with nothing in flight there is nothing to starve, so blast on.
                        if !inflight.is_empty() && verify_since_yield >= VERIFY_YIELD_BATCH {
                            break;
                        }
                        continue;
                    }
                }
                ready.push_back(job);
            }
            if aborted {
                break;
            }

            // Choose the next unit of work: a due retry first, else a fresh ready job.
            let picked = match retry.front() {
                Some(p) if p.not_before <= now => (p.job, p.attempts, JobSource::Retry(0)),
                _ => match ready.front() {
                    Some(&job) => (job, 0u32, JobSource::Ready(0)),
                    // nothing dispatchable now (verify yield, retry not due, or all done)
                    None => break,
                },
            };

            // Byte-budget gate (hard memory bound): reserve the compressed size at DISPATCH. The
            // gate also rescues the head-of-line job when the budget refuses a non-head-of-line
            // one (see `resolve_budget_gate`: refusing it and waiting deadlocks, because the
            // budget can only drain by writing past the gap that job fills).
            let picked_reserve = reserve_bytes(manifest, picked.0);
            let head_of_line = |job: ChunkWriteJob| is_head_of_line(manifest, cursors, job);
            let (job, attempts, source) = match resolve_budget_gate(
                picked,
                picked_reserve,
                in_flight.load(Ordering::Relaxed),
                budget,
                &retry,
                &ready,
                now,
                head_of_line,
            ) {
                Ok(chosen) => chosen,
                Err(()) => {
                    // Diagnostic only: the window wanted this slot, the memory budget refused it.
                    window.note_budget_stall();
                    break; // wait for a completion to free budget
                }
            };
            // Reserve for the job actually dispatched: a rescued head-of-line job may differ in
            // size from the picked one, and the fetch future reconciles `done.reserve` on arrival.
            let reserve = reserve_bytes(manifest, job);

            // Speed-ranked, per-host-capped server pick.
            let Some(server_idx) = sched.pick(now) else {
                // Diagnostic only: the window wanted this slot, hosts × per-host-cap refused it.
                window.note_host_stall();
                break; // every host at cap or cooling → wait for a completion
            };
            let permit = match sched.host_sem(server_idx).clone().try_acquire_owned() {
                Ok(permit) => permit,
                Err(_) => {
                    window.note_host_stall();
                    break; // raced to the cap; wait
                }
            };

            let chunk_sha = match manifest
                .files
                .get(job.file_idx as usize)
                .and_then(|f| f.chunks.get(job.chunk_idx as usize))
            {
                Some(chunk) => chunk.sha.clone(),
                None => {
                    record_first_error(error_slot, "bad chunk index".to_string());
                    aborted = true;
                    break;
                }
            };
            // A host previously issued a CDN auth token (after a 401/403) keeps it for
            // later chunks; otherwise the run's static token (usually empty).
            let host = servers[server_idx].host.clone();
            let cached_token = auth_tokens
                .lock()
                .expect("auth tokens poisoned")
                .get(&host)
                .cloned();
            let url = match cdn.build_chunk_url(
                &servers[server_idx],
                depot_id,
                &chunk_sha,
                cached_token.as_deref().unwrap_or(cdn_auth_token),
            ) {
                Ok(url) => url,
                Err(error) => {
                    record_first_error(error_slot, error);
                    aborted = true;
                    break;
                }
            };

            // Commit: remove the work item (its exact queue entry — the gate may have rescued a
            // head-of-line job from behind the front), reserve budget, launch the fetch future.
            match source {
                JobSource::Retry(idx) => {
                    retry.remove(idx);
                }
                JobSource::Ready(idx) => {
                    ready.remove(idx);
                }
            }
            in_flight.fetch_add(reserve, Ordering::Relaxed);
            verify_since_yield = 0;
            let async_client = &async_client;
            let control = &backup_control;
            let server_host = &server_host;
            let host_sems = &host_sems;
            control.physical.fetch_add(1, Ordering::Relaxed);
            let lease = RequestLease {
                control,
                budget_released,
                reserved: in_flight,
                backup_bytes: 0,
                _permit: permit,
            };
            let started = Instant::now();
            inflight.push(async move {
                let headers = AtomicU64::new(0);
                let primary_finished = AtomicBool::new(false);
                let backup_started = AtomicBool::new(false);
                let mut request_started = Instant::now();
                let primary = async {
                let _lease = lease;
                let mut res = async_client.fetch_url_async_with_timing(&url, timeout, Some(&headers), crate::store_dl::steam::cdn_client::MAX_WHOLE_BODY_BYTES).await;
                // 401/403: the CDN rejected the request's credentials (expired/missing
                // auth token). Request a fresh token for this host ONCE and retry inline
                // (JavaSteam `requestCDNAuthToken` parity). The refresher is a blocking
                // CM round-trip, so it runs on a blocking pool thread: the single-threaded
                // runtime keeps driving the other in-flight fetches while it waits. A token
                // another chunk already refreshed for this host is reused instead.
                if res.as_ref().is_err_and(|e| e.kind == FetchFailKind::Auth) {
                    if let Some(refresher) = auth_token_refresher {
                        let newer = auth_tokens
                            .lock()
                            .expect("auth tokens poisoned")
                            .get(&host)
                            .filter(|t| Some(t.as_str()) != cached_token.as_deref())
                            .cloned();
                        let fresh = match newer {
                            Some(token) => Some(token),
                            None => {
                                let refresher = refresher.clone();
                                let refresh_host = host.clone();
                                tokio::task::spawn_blocking(move || {
                                    (*refresher)(depot_id, &refresh_host)
                                })
                                .await
                                .unwrap_or(None)
                            }
                        };
                        if let Some(token) = fresh {
                            auth_tokens
                                .lock()
                                .expect("auth tokens poisoned")
                                .insert(host.clone(), token.clone());
                            if let Ok(retry_url) =
                                cdn.build_chunk_url(&servers[server_idx], depot_id, &chunk_sha, &token)
                            {
                                request_started = Instant::now();
                                // Disable the backup during/after authentication: it is not a
                                // silent HTTP request, and refreshed tokens must stay host-scoped.
                                headers.store(u64::MAX, Ordering::Relaxed);
                                res = async_client.fetch_url_async_with_timing(&retry_url, timeout, None, crate::store_dl::steam::cdn_client::MAX_WHOLE_BODY_BYTES).await;
                            }
                        }
                    }
                }
                primary_finished.store(true, Ordering::Relaxed);
                let header_ms = headers.load(Ordering::Relaxed);
                FetchDone {
                    job,
                    attempts: attempts + 1,
                    reserve,
                    server_idx,
                    started,
                    elapsed: started.elapsed(),
                    headers_elapsed: (header_ms > 0 && header_ms < u64::MAX).then(|| Duration::from_millis(header_ms)),
                    request_elapsed: request_started.elapsed(),
                    res,
                }
                };
                let backup = async {
                    tokio::time::sleep(Duration::from_secs(10)).await;
                    loop {
                        if primary_finished.load(Ordering::Relaxed) || headers.load(Ordering::Relaxed) != 0
                            || timeout.saturating_sub(started.elapsed()) < Duration::from_secs(1)
                            || control.chunks.lock().expect("backup chunks poisoned").contains(&(job.file_idx, job.chunk_idx))
                        {
                            return FetchDone { job, attempts: attempts + 1, reserve, server_idx, started,
                                elapsed: started.elapsed(), headers_elapsed: None, request_elapsed: started.elapsed(),
                                res: Err(AsyncFetchError { kind: FetchFailKind::Other, message: "backup not needed".into() }) };
                        }
                        let file_idx = job.file_idx as usize;
                        let chunk_offset = manifest.files[file_idx].chunks[job.chunk_idx as usize].offset;
                        let blocks_writes = cursors[file_idx].load(Ordering::Relaxed) == chunk_offset
                            && in_flight.load(Ordering::Relaxed) >= budget;
                        if control.tail.load(Ordering::Relaxed) || blocks_writes {
                            if let Some((idx, lease)) = control.acquire(server_host[server_idx], server_host, host_sems, in_flight, budget, reserve, budget_released) {
                                    if let Ok(backup_url) = chunk_url_with_cached_token(cdn, &servers[idx], depot_id, &chunk_sha, auth_tokens, cdn_auth_token) {
                                        if let Some(log) = log { log(&format!("fetch-backup depot={depot_id} original={} backup={} file={} chunk={} waited={}ms", servers[server_idx].host, servers[idx].host, job.file_idx, job.chunk_idx, started.elapsed().as_millis())); }
                                        control.chunks.lock().expect("backup chunks poisoned").insert((job.file_idx, job.chunk_idx));
                                        backup_started.store(true, Ordering::Relaxed);
                                        let remaining = timeout.saturating_sub(started.elapsed());
                                        let at = Instant::now();
                                        let backup_headers = AtomicU64::new(0);
                                        let res = async_client.fetch_url_async_with_timing(&backup_url, remaining, Some(&backup_headers), reserve).await;
                                        if res.is_err() {
                                            control.failed_hosts.lock().expect("backup failures poisoned").insert(server_host[idx]);
                                        }
                                        let header_ms = backup_headers.load(Ordering::Relaxed);
                                        drop(lease);
                                        return FetchDone { job, attempts: attempts + 1, reserve, server_idx: idx, started: at,
                                            elapsed: at.elapsed(), headers_elapsed: (header_ms > 0).then(|| Duration::from_millis(header_ms)), request_elapsed: at.elapsed(), res };
                                    }
                                drop(lease);
                            }
                        }
                        tokio::time::sleep(Duration::from_millis(250)).await;
                    }
                };
                first_successful_fetch(primary, backup, &backup_started).await
            });

            dispatch_ages.push_back(started);
        }
        if aborted {
            break;
        }

        // ── Nothing in flight? either finished, or waiting on budget / retry-not-due / host cooldown.
        if inflight.is_empty() {
            if next_job >= jobs.len() && ready.is_empty() && retry.is_empty() {
                break; // every chunk fetched or verified
            }
            tokio::time::sleep(Duration::from_millis(5)).await;
            continue;
        }

        // Writers can make room, or retry/host deadlines can expire, while every remaining
        // request is still pending. Revisit dispatch without dropping those in-flight futures.
        let Some(done) = next_fetch_or_dispatch_wakeup(
            &mut inflight,
            budget_released,
            Duration::from_millis(250),
        )
        .await
        else {
            continue;
        };
        completed_since_probe = true;
        dispatch_ages.pop_front();
        let now = Instant::now();
        if done.request_elapsed >= Duration::from_secs(5) || done.res.is_err() {
            if let Some(log) = log {
                let headers_ms = done
                    .headers_elapsed
                    .map(|d| d.as_millis().to_string())
                    .unwrap_or_else(|| "pending".to_string());
                let result = done
                    .res
                    .as_ref()
                    .map(|_| "ok".to_string())
                    .unwrap_or_else(|err| format!("{:?}", err.kind));
                log(&format!(
                    "fetch-sample depot={depot_id} host={} file={} chunk={} attempt={} elapsed={}ms headers={}ms request={}ms result={result}",
                    sched.host_keys[sched.server_host[done.server_idx]], done.job.file_idx, done.job.chunk_idx,
                    done.attempts, done.elapsed.as_millis(), headers_ms, done.request_elapsed.as_millis(),
                ));
            }
        }

        match done.res {
            Ok(raw) => {
                let raw_len = raw.len() as u64;
                meter.record(done.server_idx, raw_len);
                sched.on_success(done.server_idx, raw_len, done.elapsed, now);
                window.record_ok(done.elapsed.as_secs_f64() * 1000.0);
                // Reconcile the dispatch reservation to the actual raw size; the process pool then
                // subtracts the actual size on WRITE-COMPLETE, netting this chunk's budget to zero.
                if raw_len >= done.reserve {
                    in_flight.fetch_add(raw_len - done.reserve, Ordering::Relaxed);
                } else {
                    in_flight.fetch_sub(done.reserve - raw_len, Ordering::Relaxed);
                }
                let original = manifest.files[done.job.file_idx as usize].chunks
                    [done.job.chunk_idx as usize]
                    .cb_original as u64;
                let pending = fetched_pending.fetch_add(original, Ordering::Relaxed) + original;
                if let Some(cb) = progress {
                    let shown = (bytes_written.load(Ordering::Relaxed) + pending).min(total_bytes);
                    let prev = reported.fetch_max(shown, Ordering::Relaxed);
                    cb(prev.max(shown), total_bytes, false);
                }
                if tx.send((done.job, raw)).is_err() {
                    break; // process side gone
                }
            }
            Err(err) => {
                in_flight.fetch_sub(done.reserve, Ordering::Relaxed);
                sched.on_error(done.server_idx, now, err.kind, done.started);
                // Hang signature: repeated consecutive errors on one host (the body-idle timeout
                // makes a mid-body stall visible HERE). Mark it bad so the CDN probe re-probes a
                // replacement before the cache TTL expires.
                if crate::store_dl::steam::cdn_probe::should_mark_bad(
                    sched.server_health(done.server_idx).consecutive_errors,
                ) {
                    // The probe cache is keyed on the scheduler's effective host (vhost|host), not
                    // the raw `host` field; mark the same key so replacement probing is triggered.
                    let host = &sched.host_keys[sched.server_host[done.server_idx]];
                    crate::store_dl::steam::cdn_probe::mark_bad(install_dir, host);
                }
                if window.record_err(now, err.kind) {
                    if let Some(log) = log {
                        log(&window.summary_line(depot_id, inflight.len(), now));
                    }
                }
                // Preserve the existing per-chunk retry/rotation as fallback: up to
                // MAX_CHUNK_ATTEMPTS, each re-dispatch rotates to a different (non-cooling) host with
                // the same exponential backoff. A 5xx (CDN-side fault) does NOT burn an
                // attempt (JavaSteam retries server errors until cancel): the chunk keeps
                // rotating across hosts, and a total outage is still bounded by the
                // write-stall watchdog's 120s no-progress abort.
                let spent = if err.kind == FetchFailKind::ServerFault {
                    done.attempts.saturating_sub(1)
                } else {
                    done.attempts
                };
                if spent < MAX_CHUNK_ATTEMPTS {
                    let backoff = retry_backoff_millis(spent);
                    retry.push_back(PendingChunk {
                        job: done.job,
                        attempts: spent,
                        not_before: now + Duration::from_millis(backoff),
                    });
                } else {
                    let name = manifest
                        .files
                        .get(done.job.file_idx as usize)
                        .map(|f| f.filename.clone())
                        .unwrap_or_default();
                    record_first_error(
                        error_slot,
                        format!(
                            "write_depot: chunk for '{}' failed after {} attempts: {}",
                            name, MAX_CHUNK_ATTEMPTS, err.message
                        ),
                    );
                    break;
                }
            }
        }

        // Zombie sweep (every completion): catches hosts that TRICKLE — the failure mode the
        // body-idle timeout is blind to (err_rate stays 0% while a host parks its permits).
        for (z, held, quiet) in sched.check_zombies(now) {
            let host = &sched.host_keys[z];
            if let Some(log) = log {
                log(&format!(
                    "cdn-zombie depot={depot_id} host={host} held={held} quiet={quiet}s cooldown=30s"
                ));
            }
            crate::store_dl::steam::cdn_probe::mark_bad(install_dir, host);
        }
    }

    // Close the channel so the process pool drains and exits; dropping `inflight` aborts any
    // still-running requests (the cancel / error / final-failure teardown path).
    drop(tx);
    drop(inflight);
}

pub fn create_depot_layout(plan: &DepotWritePlan, target_dir: &str) -> DepotWriteResult {
    for action in &plan.actions {
        let result = match action {
            DepotFileAction::Directory { path } => create_directory(path, target_dir),
            DepotFileAction::Symlink { path, target } => create_symlink(path, target, target_dir),
            // Regular files are NOT pre-created: on FUSE/sdcardfs, one create+chmod
            // roundtrip per manifest file stalls the download start for large depots and
            // makes a later delete walk thousands of entries. [`DepotFiles::acquire`]
            // creates each file on first write; `finalize_remaining` creates 0-chunk ones.
            DepotFileAction::Regular { .. } => Ok(()),
        };
        if let Err(error) = result {
            return DepotWriteResult::fail(error);
        }
    }
    DepotWriteResult {
        files_written: plan.files_written,
        bytes_written: 0,
        error: String::new(),
    }
}

/// Positioned write to an already-open file handle. Uses `pwrite` (no shared seek cursor) so
/// concurrent writers to different offsets of the same file never race.
pub fn write_chunk_at(file: &File, offset: u64, data: &[u8]) -> Result<u64, String> {
    pwrite_all_at(file, offset, data)
        .map_err(|err| format!("write_depot: write at offset {offset}: {err}"))?;
    Ok(data.len() as u64)
}

pub fn process_and_write_chunk(
    file: &File,
    chunk: &ChunkData,
    raw_chunk: &[u8],
    depot_key: &[u8],
) -> Result<u64, String> {
    let processed = process_depot_chunk(raw_chunk, depot_key, chunk.crc, chunk.cb_original);
    if !processed.ok() {
        return Err(format!("decode: {}", processed.error));
    }
    write_chunk_at(file, chunk.offset, &processed.data)
}

/// Record the FIRST error seen by either pool; later workers must not clobber it.
fn record_first_error(slot: &Mutex<Option<String>>, err: String) {
    let mut guard = slot.lock().expect("err slot poisoned");
    if guard.is_none() {
        *guard = Some(err);
    }
}

/// Fetch ONE raw (still-encrypted, still-compressed) chunk from the CDN — the network half of
/// [`fetch_process_write_chunk`], split out for the decoupled two-pool writer. Same retry/rotation
/// as the fused path: [`MAX_CHUNK_ATTEMPTS`] tries, server rotation via
/// [`chunk_attempt_server_indices`], [`retry_backoff_millis`] backoff, and a fresh connection on
/// each retry. On success the winning server's byte count is recorded to the bandwidth meter.
#[allow(clippy::too_many_arguments)]
pub fn fetch_raw_chunk(
    cdn: &CdnClient,
    mut conn: Option<&mut CdnConnection>,
    servers: &[CContentServerDirectoryServerInfo],
    manifest: &ContentManifest,
    file_idx: usize,
    chunk_idx: usize,
    cdn_auth_token: &str,
    auth_token_refresher: Option<&CdnAuthTokenRefresher>,
    start_server_index: usize,
    timeout: Duration,
    meter: Option<&BandwidthMeter>,
) -> Result<Vec<u8>, String> {
    if servers.is_empty() {
        return Err("write_depot: no CDN servers".to_string());
    }
    let file = manifest
        .files
        .get(file_idx)
        .ok_or_else(|| "write_depot: bad file index".to_string())?;
    let chunk = file
        .chunks
        .get(chunk_idx)
        .ok_or_else(|| "write_depot: bad chunk index".to_string())?;
    let mut last_error = String::new();
    // Retry policy (JavaSteam `DepotDownloader` parity): only CLIENT/protocol errors burn
    // an attempt toward MAX_CHUNK_ATTEMPTS. A 401/403 gets ONE immediate same-host retry
    // with a freshly requested CDN auth token; a 5xx (CDN-side fault) rotates hosts for
    // free. Everything is still bounded absolutely by `max_total`.
    let mut burned = 0u32;
    let mut total = 0usize;
    let max_total =
        (MAX_CHUNK_ATTEMPTS as usize * servers.len().max(1)).max(MAX_CHUNK_ATTEMPTS as usize);
    let mut tokens: HashMap<usize, String> = HashMap::new();
    let mut server_idx = start_server_index % servers.len();
    while burned < MAX_CHUNK_ATTEMPTS && total < max_total {
        if total > 0 {
            thread::sleep(Duration::from_millis(retry_backoff_millis(burned.max(1))));
            if let Some(connection) = conn.as_deref_mut() {
                *connection = cdn.open_connection();
            }
        }
        total += 1;
        let token = tokens
            .get(&server_idx)
            .map(String::as_str)
            .unwrap_or(cdn_auth_token);
        let fetched = match conn.as_deref_mut() {
            Some(connection) => cdn.fetch_chunk_with_connection(
                connection,
                &servers[server_idx],
                manifest.metadata.depot_id,
                &chunk.sha,
                token,
                timeout,
            ),
            None => cdn.fetch_chunk(
                &servers[server_idx],
                manifest.metadata.depot_id,
                &chunk.sha,
                token,
                timeout,
            ),
        };
        if !fetched.ok() {
            last_error = fetched.error;
            if auth_status(fetched.http_status) {
                if let Some(refresher) = auth_token_refresher {
                    if !tokens.contains_key(&server_idx) {
                        if let Some(fresh) =
                            (**refresher)(manifest.metadata.depot_id, &servers[server_idx].host)
                        {
                            tokens.insert(server_idx, fresh);
                            continue; // immediate same-host retry with the fresh token
                        }
                    }
                }
                burned += 1; // token already tried or unavailable: count + rotate
            } else if !(500..600).contains(&fetched.http_status) {
                burned += 1; // 5xx rotates for free
            }
            server_idx = (server_idx + 1) % servers.len();
            continue;
        }
        if let Some(meter) = meter {
            meter.record(server_idx, fetched.data.len() as u64);
        }
        return Ok(fetched.data);
    }
    Err(format!(
        "write_depot: chunk for '{}' failed after {} attempts: {}",
        file.filename, MAX_CHUNK_ATTEMPTS, last_error
    ))
}

#[allow(clippy::too_many_arguments)]
pub fn fetch_process_write_chunk(
    cdn: &CdnClient,
    mut conn: Option<&mut CdnConnection>,
    servers: &[CContentServerDirectoryServerInfo],
    manifest: &ContentManifest,
    file_idx: usize,
    chunk_idx: usize,
    depot_key: &[u8],
    file_handle: &File,
    cdn_auth_token: &str,
    auth_token_refresher: Option<&CdnAuthTokenRefresher>,
    start_server_index: usize,
    timeout: Duration,
    meter: Option<&BandwidthMeter>,
) -> Result<u64, String> {
    if servers.is_empty() {
        return Err("write_depot: no CDN servers".to_string());
    }
    let file = manifest
        .files
        .get(file_idx)
        .ok_or_else(|| "write_depot: bad file index".to_string())?;
    let chunk = file
        .chunks
        .get(chunk_idx)
        .ok_or_else(|| "write_depot: bad chunk index".to_string())?;
    let mut last_error = String::new();
    // Same retry policy as fetch_raw_chunk: 401/403 → one same-host retry with a fresh
    // CDN auth token; 5xx rotates hosts without burning an attempt; bounded by max_total.
    let mut burned = 0u32;
    let mut total = 0usize;
    let max_total =
        (MAX_CHUNK_ATTEMPTS as usize * servers.len().max(1)).max(MAX_CHUNK_ATTEMPTS as usize);
    let mut tokens: HashMap<usize, String> = HashMap::new();
    let mut server_idx = start_server_index % servers.len();
    while burned < MAX_CHUNK_ATTEMPTS && total < max_total {
        if total > 0 {
            thread::sleep(Duration::from_millis(retry_backoff_millis(burned.max(1))));
            if let Some(connection) = conn.as_deref_mut() {
                *connection = cdn.open_connection();
            }
        }
        total += 1;
        let token = tokens
            .get(&server_idx)
            .map(String::as_str)
            .unwrap_or(cdn_auth_token);
        let fetched = match conn.as_deref_mut() {
            Some(connection) => cdn.fetch_chunk_with_connection(
                connection,
                &servers[server_idx],
                manifest.metadata.depot_id,
                &chunk.sha,
                token,
                timeout,
            ),
            None => cdn.fetch_chunk(
                &servers[server_idx],
                manifest.metadata.depot_id,
                &chunk.sha,
                token,
                timeout,
            ),
        };
        if !fetched.ok() {
            last_error = fetched.error;
            if auth_status(fetched.http_status) {
                if let Some(refresher) = auth_token_refresher {
                    if !tokens.contains_key(&server_idx) {
                        if let Some(fresh) =
                            (**refresher)(manifest.metadata.depot_id, &servers[server_idx].host)
                        {
                            tokens.insert(server_idx, fresh);
                            continue; // immediate same-host retry with the fresh token
                        }
                    }
                }
                burned += 1; // token already tried or unavailable: count + rotate
            } else if !(500..600).contains(&fetched.http_status) {
                burned += 1; // 5xx rotates for free
            }
            server_idx = (server_idx + 1) % servers.len();
            continue;
        }
        if let Some(meter) = meter {
            meter.record(server_idx, fetched.data.len() as u64);
        }
        match process_and_write_chunk(file_handle, chunk, &fetched.data, depot_key) {
            Ok(bytes) => return Ok(bytes),
            Err(error) => {
                last_error = error;
                burned += 1;
                server_idx = (server_idx + 1) % servers.len();
            }
        }
    }
    Err(format!(
        "write_depot: chunk for '{}' failed after {} attempts: {}",
        file.filename, MAX_CHUNK_ATTEMPTS, last_error
    ))
}

pub fn existing_chunk_matches(file: &File, chunk: &ChunkData) -> bool {
    if chunk.cb_original == 0 {
        return false;
    }
    let Ok(metadata) = file.metadata() else {
        return false;
    };
    let end = chunk.offset.saturating_add(chunk.cb_original as u64);
    if metadata.len() < end {
        return false;
    }
    let mut buf = vec![0u8; chunk.cb_original as usize];
    if pread_exact_at(file, chunk.offset, &mut buf).is_err() {
        return false;
    }
    depot_adler_hash(&buf) == chunk.crc
}

pub fn sync_file(path: impl AsRef<Path>) -> bool {
    OpenOptions::new()
        .read(true)
        .write(true)
        .open(path)
        .and_then(|file| file.sync_all())
        .is_ok()
}

pub fn finalize_regular_file(path: impl AsRef<Path>, size: u64) -> Result<(), String> {
    let path = path.as_ref();
    let file = OpenOptions::new()
        .write(true)
        .open(path)
        .map_err(|err| format!("write_depot: final open '{}': {err}", path.display()))?;
    file.set_len(size)
        .map_err(|err| format!("write_depot: final truncate '{}': {err}", path.display()))?;
    file.sync_all()
        .map_err(|err| format!("write_depot: final sync '{}': {err}", path.display()))
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// Positioned IO + free-space (platform helpers).
// ─────────────────────────────────────────────────────────────────────────────────────────────

#[cfg(unix)]
fn pwrite_all_at(file: &File, offset: u64, data: &[u8]) -> std::io::Result<()> {
    use std::os::unix::fs::FileExt;
    file.write_all_at(data, offset)
}

#[cfg(not(unix))]
fn pwrite_all_at(file: &File, offset: u64, data: &[u8]) -> std::io::Result<()> {
    use std::os::windows::fs::FileExt;
    let mut done = 0usize;
    while done < data.len() {
        let n = file.seek_write(&data[done..], offset + done as u64)?;
        if n == 0 {
            return Err(std::io::Error::new(
                std::io::ErrorKind::WriteZero,
                "seek_write wrote 0",
            ));
        }
        done += n;
    }
    Ok(())
}

#[cfg(unix)]
fn pread_exact_at(file: &File, offset: u64, buf: &mut [u8]) -> std::io::Result<()> {
    use std::os::unix::fs::FileExt;
    file.read_exact_at(buf, offset)
}

#[cfg(not(unix))]
fn pread_exact_at(file: &File, offset: u64, buf: &mut [u8]) -> std::io::Result<()> {
    use std::os::windows::fs::FileExt;
    let mut done = 0usize;
    while done < buf.len() {
        let n = file.seek_read(&mut buf[done..], offset + done as u64)?;
        if n == 0 {
            return Err(std::io::Error::new(
                std::io::ErrorKind::UnexpectedEof,
                "seek_read reached EOF",
            ));
        }
        done += n;
    }
    Ok(())
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn available_space_bytes(path: &str) -> Option<u64> {
    use std::ffi::CString;
    let c_path = CString::new(path).ok()?;
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    let rc = unsafe { libc::statvfs(c_path.as_ptr(), &mut st) };
    if rc != 0 {
        return None;
    }
    // Space available to an unprivileged process = f_bavail * f_frsize.
    Some((st.f_bavail as u64).saturating_mul(st.f_frsize as u64))
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn available_space_bytes(_path: &str) -> Option<u64> {
    None
}

fn join_target_path(target_dir: &str, rel: &str) -> String {
    if target_dir.ends_with('/') || target_dir.ends_with('\\') {
        format!("{target_dir}{rel}")
    } else {
        format!("{target_dir}/{rel}")
    }
}

fn create_directory(path: &str, target_dir: &str) -> Result<(), String> {
    // The manifest declares a directory here. A FILE of that (case-folded) name is stale — the
    // losing side of a name clash, or a layout that had a file there — and `create_dir_all` would
    // fail with EEXIST. A symlink that RESOLVES to a directory is left alone: `create_dir_all`
    // accepts it and the link may be another depot's entry, which an ordinary update must not
    // quietly replace. Two cases are still replaced: a dangling link, which `create_dir_all` cannot
    // get past, and a link whose target is OUTSIDE the install tree — keeping that one would let
    // the manifest's files be written beyond the root, which every removal path already refuses.
    // Checked before the stat and before `create_dir_all`: the entry may not exist at all, while an
    // ancestor is a link out of the tree — `create_dir_all` would then create the directory there.
    ensure_ancestor_within(target_dir, path)?;
    let resolved = fs::metadata(path); // follows links
    let is_dir = resolved.as_ref().map(|meta| meta.is_dir()).unwrap_or(false);
    let dangling = resolved.is_err() && fs::symlink_metadata(path).is_ok();
    let keep = is_dir && resolve_within(target_dir, path).is_ok();
    if !keep && (resolved.is_ok() || dangling) {
        fs::remove_file(path).map_err(|err| format!("write_depot: unlink '{path}': {err}"))?;
    }
    fs::create_dir_all(path).map_err(|err| format!("write_depot: mkdir '{path}': {err}"))
}

fn create_symlink(path: &str, target: &str, target_dir: &str) -> Result<(), String> {
    let path_ref = Path::new(path);
    make_parent_dirs(path_ref, target_dir)?;
    if let Ok(meta) = fs::symlink_metadata(path_ref) {
        // Same rule as the other two: whatever occupies the name, the manifest's kind wins.
        if meta.is_dir() {
            fs::remove_dir_all(path_ref)
                .map_err(|err| format!("write_depot: rmdir '{path}': {err}"))?;
        } else {
            fs::remove_file(path_ref)
                .map_err(|err| format!("write_depot: unlink '{path}': {err}"))?;
        }
    }
    create_platform_symlink(target, path_ref)
        .map_err(|err| format!("write_depot: symlink '{path}': {err}"))
}

/// Collapse `.` and `..` without touching the filesystem: a link target may point through either.
fn lexical_normalize(path: &Path) -> PathBuf {
    let mut out = PathBuf::new();
    for component in path.components() {
        match component {
            Component::CurDir => {}
            Component::ParentDir => {
                if !out.pop() {
                    out.push(component.as_os_str());
                }
            }
            other => out.push(other.as_os_str()),
        }
    }
    out
}

/// Where `path` lands once every symlink along it is followed, refusing to leave the install dir.
///
/// `path_is_safe` validated the manifest's relative spelling, which cannot see a link on disk, so the
/// path is walked from the install root one component at a time: a component that is missing cannot
/// be a link (everything below it is about to be created), and a component that IS a link is replaced
/// by its target, read with `read_link` and normalised lexically.
///
/// Deliberately no `canonicalize`: on Android storage the install root and a path below it can
/// resolve to different mount aliases for a tree that never leaves itself, and comparing the two
/// then refuses ordinary files — a download into
/// `…/Dave the Diver/DaveTheDiver_Data/StreamingAssets/aa/StandaloneWindows64` failed this way even
/// though nothing on that path is a symlink.
fn resolve_within(target_dir: &str, path: &str) -> Result<PathBuf, String> {
    let root = Path::new(target_dir);
    let relative = Path::new(path).strip_prefix(root).map_err(|_| {
        format!("write_depot: refusing '{path}': it is not under the install dir '{target_dir}'")
    })?;
    let mut current = root.to_path_buf();
    for component in relative.components() {
        match component {
            Component::CurDir => continue,
            Component::ParentDir => {
                if !current.pop() {
                    return Err(format!(
                        "write_depot: refusing '{path}': it climbs out of the install dir"
                    ));
                }
            }
            Component::Normal(name) => {
                current.push(name);
                let Ok(meta) = fs::symlink_metadata(&current) else {
                    continue; // not on disk yet, so nothing below it can be a link either
                };
                if meta.file_type().is_symlink() {
                    let target = fs::read_link(&current)
                        .map_err(|err| format!("write_depot: read link '{path}': {err}"))?;
                    let joined = if target.is_absolute() {
                        target
                    } else {
                        current.parent().unwrap_or(root).join(target)
                    };
                    current = lexical_normalize(&joined);
                }
            }
            _ => {}
        }
        if !current.starts_with(root) {
            return Err(format!(
                "write_depot: refusing '{path}': '{}' resolves outside the install dir '{target_dir}'",
                current.display()
            ));
        }
    }
    Ok(current)
}

/// A creation or a removal must not be redirected outside the install directory by a symlinked
/// ancestor. Checking only an existing direct parent would miss `alias/newdir` when `alias` is a
/// link out of the tree and the manifest never declares `alias` itself, so the whole path is walked.
fn ensure_ancestor_within(target_dir: &str, path: &str) -> Result<(), String> {
    match Path::new(path).parent() {
        // The entry itself may be a link that has to be REPLACED (that is the caller's job); only
        // the way to it has to stay inside the install dir.
        Some(parent) if !parent.as_os_str().is_empty() => {
            resolve_within(target_dir, &parent.to_string_lossy()).map(|_| ())
        }
        _ => Ok(()),
    }
}

fn make_parent_dirs(path: &Path, target_dir: &str) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            // A file whose parent directory the manifest does not declare is created through the
            // same check: mkdir follows a link, and so would the open that follows it.
            ensure_ancestor_within(target_dir, &path.to_string_lossy())?;
            fs::create_dir_all(parent)
                .map_err(|err| format!("write_depot: mkdir '{}': {err}", parent.display()))?;
        }
    }
    Ok(())
}

/// Opens the regular file the manifest declares at `path`, replacing a link that stands there.
/// Only the way TO the entry is checked against the install dir (`ensure_ancestor_within`): a link
/// as the entry itself would make the open write through it, possibly outside the tree, and the
/// manifest's kind wins anyway (the same rule as `create_directory` and `create_symlink`). The open
/// does not follow a link that appears in between either.
fn open_regular_file(path: &str, read: bool) -> std::io::Result<File> {
    if fs::symlink_metadata(path).is_ok_and(|meta| meta.file_type().is_symlink()) {
        fs::remove_file(path)?;
    }
    let mut options = OpenOptions::new();
    options.create(true).write(true).read(read).truncate(false);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(libc::O_NOFOLLOW);
    }
    options.open(path)
}

#[cfg(unix)]
fn create_platform_symlink(target: &str, path: &Path) -> std::io::Result<()> {
    std::os::unix::fs::symlink(target, path)
}

#[cfg(windows)]
fn create_platform_symlink(target: &str, path: &Path) -> std::io::Result<()> {
    std::os::windows::fs::symlink_file(target, path)
}

#[cfg(unix)]
fn set_file_mode(path: &Path, mode: u32) -> Result<(), String> {
    use std::os::unix::fs::PermissionsExt;
    let permissions = fs::Permissions::from_mode(mode);
    chmod_result(path, fs::set_permissions(path, permissions))
}

/// A volume that has no per-file permissions refuses chmod with EPERM. A USB drive that Android
/// mounts only at /mnt/media_rw/<uuid> is one: the kernel exFAT/vfat driver owns every file as root
/// with a mount-wide fmask, so the app may write the file but not change its mode. Through a
/// /storage view the same chmod is accepted and ignored. Such a mount is also noexec, so the mode
/// has no effect there and the file is kept as written.
#[cfg(unix)]
fn chmod_result(path: &Path, result: std::io::Result<()>) -> Result<(), String> {
    match result {
        Ok(()) => Ok(()),
        Err(err) if err.raw_os_error() == Some(libc::EPERM) => Ok(()),
        Err(err) => Err(format!("write_depot: chmod '{}': {err}", path.display())),
    }
}

#[cfg(not(unix))]
fn set_file_mode(_path: &Path, _mode: u32) -> Result<(), String> {
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store_dl::steam::crypto::{aes256_cbc_encrypt, aes256_ecb_encrypt_block, AES_BLOCK_BYTES};
    use std::path::PathBuf;

    #[cfg(unix)]
    #[test]
    fn chmod_refused_by_volume_keeps_the_file() {
        let path = Path::new("/mnt/media_rw/B004-C89B/game/bin.dll");
        let eperm = std::io::Error::from_raw_os_error(libc::EPERM);
        assert_eq!(chmod_result(path, Err(eperm)), Ok(()));
        assert_eq!(chmod_result(path, Ok(())), Ok(()));
    }

    #[cfg(unix)]
    #[test]
    fn chmod_failure_other_than_eperm_still_fails() {
        let path = Path::new("/data/game/bin.dll");
        let eacces = std::io::Error::from_raw_os_error(libc::EACCES);
        let err = chmod_result(path, Err(eacces)).unwrap_err();
        assert!(err.starts_with("write_depot: chmod '/data/game/bin.dll'"), "{err}");
    }

    #[test]
    fn depot_adler_uses_steam_zero_seed() {
        assert_eq!(depot_adler_hash(b""), 0);
        assert_eq!(depot_adler_hash(b"abc"), 0x024a_0126);
    }

    #[test]
    fn plan_layout_respells_dirs_to_on_disk_case() {
        // Cross-depot case merge: an earlier depot already created `Game/`; this depot's
        // manifest spells it `game/`. The layout pass must NOT mkdir a duplicate lowercase dir.
        let dir = temp_dir("plan_layout_respell_case");
        fs::create_dir_all(dir.join("Game/Data")).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "game".into(),
                    flags: DEPOT_FILE_FLAG_DIRECTORY,
                    ..Default::default()
                },
                // Nested: both existing levels re-spell, the missing tail keeps its spelling.
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "GAME/data/Sub".into(),
                    flags: DEPOT_FILE_FLAG_DIRECTORY,
                    ..Default::default()
                },
            ],
            signature: Vec::new(),
        };
        let plan = plan_depot_write(&manifest, &[1u8; 32], 1, dir.to_str().unwrap(), 4).unwrap();
        let result = create_depot_layout(&plan, dir.to_str().unwrap());
        assert!(result.ok(), "{}", result.error);
        assert!(dir.join("Game").is_dir());
        assert!(dir.join("Game/Data/Sub").is_dir(), "nested dir created under on-disk case");
        assert!(
            !dir.join("game").exists(),
            "layout must merge into the existing `Game/`, not mkdir `game/`"
        );
        assert!(
            !dir.join("Game/data").exists(),
            "nested layout must not mkdir a duplicate `data/` either"
        );
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn budget_gate_rescues_the_head_of_line_chunk_from_behind_the_queue_front() {
        // The device deadlock (depot 292031): the budget is full of chunks parked behind one
        // file's cursor gap, the picked job is a non-head-of-line retry, and the frontier chunk
        // sits BEHIND it in the retry queue. Dispatching nothing and waiting deadlocks.
        let now = Instant::now();
        let frontier = ChunkWriteJob {
            file_idx: 5,
            chunk_idx: 60,
        };
        let retry = VecDeque::from([
            PendingChunk {
                job: ChunkWriteJob {
                    file_idx: 5,
                    chunk_idx: 75,
                },
                attempts: 1,
                not_before: now,
            },
            PendingChunk {
                job: frontier,
                attempts: 1,
                not_before: now,
            },
        ]);
        let ready = VecDeque::from([ChunkWriteJob {
            file_idx: 6,
            chunk_idx: 0,
        }]);
        let picked = (retry[0].job, 1u32, JobSource::Retry(0));
        let chosen = resolve_budget_gate(
            picked,
            3 * MIB,
            191 * MIB,
            192 * MIB,
            &retry,
            &ready,
            now,
            |job| job == frontier,
        )
        .expect("the frontier chunk is dispatchable over budget");
        assert_eq!(chosen, (frontier, 1, JobSource::Retry(1)));
    }

    #[test]
    fn budget_gate_rescue_falls_through_to_a_fresh_ready_job() {
        let now = Instant::now();
        let frontier = ChunkWriteJob {
            file_idx: 6,
            chunk_idx: 40,
        };
        let retry = VecDeque::from([PendingChunk {
            job: ChunkWriteJob {
                file_idx: 5,
                chunk_idx: 75,
            },
            attempts: 1,
            not_before: now,
        }]);
        let ready = VecDeque::from([
            ChunkWriteJob {
                file_idx: 7,
                chunk_idx: 0,
            },
            frontier,
        ]);
        let picked = (retry[0].job, 1u32, JobSource::Retry(0));
        let chosen = resolve_budget_gate(
            picked,
            3 * MIB,
            191 * MIB,
            192 * MIB,
            &retry,
            &ready,
            now,
            |job| job == frontier,
        )
        .expect("a head-of-line job exists in ready");
        assert_eq!(chosen, (frontier, 0, JobSource::Ready(1)));
    }

    #[test]
    fn budget_gate_stalls_only_when_no_head_of_line_job_is_dispatchable() {
        let now = Instant::now();
        let retry = VecDeque::from([
            // Head-of-line, but its backoff has NOT elapsed: not selectable yet (a probe tick
            // later it is due, and the next pass rescues it).
            PendingChunk {
                job: ChunkWriteJob {
                    file_idx: 5,
                    chunk_idx: 60,
                },
                attempts: 1,
                not_before: now + Duration::from_secs(2),
            },
        ]);
        let ready = VecDeque::from([ChunkWriteJob {
            file_idx: 6,
            chunk_idx: 0,
        }]);
        let picked = (ready[0], 0u32, JobSource::Ready(0));
        let hol = |job: ChunkWriteJob| job.chunk_idx == 60;
        assert!(
            resolve_budget_gate(picked, 3 * MIB, 191 * MIB, 192 * MIB, &retry, &ready, now, hol).is_err(),
            "a not-yet-due retry must not be rescued early"
        );
        // Once due, the same state resolves.
        assert_eq!(
            resolve_budget_gate(
                picked,
                3 * MIB,
                191 * MIB,
                192 * MIB,
                &retry,
                &ready,
                now + Duration::from_secs(3),
                hol,
            )
            .expect("due now"),
            (
                ChunkWriteJob {
                    file_idx: 5,
                    chunk_idx: 60
                },
                1,
                JobSource::Retry(0)
            )
        );
    }

    #[test]
    fn budget_gate_admits_without_rescue_when_the_budget_allows_it() {
        let now = Instant::now();
        let job = ChunkWriteJob {
            file_idx: 5,
            chunk_idx: 75,
        };
        let ready = VecDeque::from([job]);
        // Fits the budget: dispatch as picked (no rescue scan, no stall).
        assert_eq!(
            resolve_budget_gate(
                (job, 0, JobSource::Ready(0)),
                MIB,
                0,
                192 * MIB,
                &VecDeque::new(),
                &ready,
                now,
                |_| false,
            )
            .expect("fits"),
            (job, 0, JobSource::Ready(0))
        );
        // Over budget but head-of-line: admitted as-is (it frees itself on arrival).
        assert_eq!(
            resolve_budget_gate(
                (job, 0, JobSource::Ready(0)),
                10 * MIB,
                191 * MIB,
                192 * MIB,
                &VecDeque::new(),
                &ready,
                now,
                |j| j == job,
            )
            .expect("head-of-line over budget"),
            (job, 0, JobSource::Ready(0))
        );
    }

    #[test]
    fn is_head_of_line_matches_a_chunk_at_the_file_cursor() {
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "Game/a.bin".into(),
                size: 300,
                chunks: vec![
                    ChunkData {
                        offset: 0,
                        cb_original: 100,
                        ..Default::default()
                    },
                    ChunkData {
                        offset: 100,
                        cb_original: 200,
                        ..Default::default()
                    },
                ],
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let cursors = vec![AtomicU64::new(100)];
        assert!(!is_head_of_line(
            &manifest,
            &cursors,
            ChunkWriteJob {
                file_idx: 0,
                chunk_idx: 0
            }
        ));
        assert!(is_head_of_line(
            &manifest,
            &cursors,
            ChunkWriteJob {
                file_idx: 0,
                chunk_idx: 1
            }
        ));
        // Out-of-range indices are not head-of-line (never rescued).
        assert!(!is_head_of_line(
            &manifest,
            &cursors,
            ChunkWriteJob {
                file_idx: 9,
                chunk_idx: 0
            }
        ));
    }

    #[test]
    fn verify_total_counts_only_candidates_that_have_chunks() {
        // A preexisting file whose manifest entry has no chunks gets no chunk job, so no writer can
        // ever report it: counting it left the (now early-published) counter below its own total.
        let dir = std::env::temp_dir().join(format!("gnverifytotal-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("data.bin"), b"abc").unwrap();
        fs::write(dir.join("blob.bin"), b"abcd").unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "data.bin".into(),
                    size: 3,
                    chunks: vec![ChunkData {
                        offset: 0,
                        cb_original: 3,
                        crc: depot_adler_hash(b"abc"),
                        ..Default::default()
                    }],
                    ..Default::default()
                },
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "blob.bin".into(),
                    size: 4,
                    chunks: Vec::new(),
                    ..Default::default()
                },
            ],
            signature: Vec::new(),
        };
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, base);
        assert!(
            files.needs_verify(0) && files.needs_verify(1),
            "both files have bytes on disk"
        );
        assert_eq!(
            verify_file_total(&manifest, &files),
            1,
            "only a candidate with chunk jobs can be reported by a writer"
        );
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn removed_files_diffs_the_previous_manifest_case_insensitively() {
        let file = |name: &str, dir: bool| crate::store_dl::steam::content_manifest::FileMapping {
            filename: name.into(),
            flags: if dir { DEPOT_FILE_FLAG_DIRECTORY } else { 0 },
            ..Default::default()
        };
        let manifest = |files: Vec<crate::store_dl::steam::content_manifest::FileMapping>| {
            ContentManifest {
                metadata: crate::store_dl::steam::content_manifest::Metadata {
                    filenames_encrypted: false,
                    ..Default::default()
                },
                files,
                signature: Vec::new(),
            }
        };
        // The old version: two files in Game/, a pak in bin/, one directory entry.
        let previous = manifest(vec![
            file("Game/keep.cfg", false),
            file("Game/gone.bin", false),
            file("bin/pak0.pk4", false),
            file("Game", true),
        ]);
        // The new version: keep.cfg survives, GONE.BIN is a pure case rename of gone.bin
        // (same file on the store's filesystem), the pak MOVED to a new directory, and Game/ is
        // still a directory.
        let new = manifest(vec![
            file("Game/keep.cfg", false),
            file("Game/GONE.bin", false),
            file("data/pak0.pk4", false),
            file("Game", true),
        ]);
        let removed = removed_files(&previous, &new);
        assert_eq!(
            removed,
            vec!["bin/pak0.pk4".to_string()],
            "only the genuinely removed path: a case-only rename and a directory entry survive"
        );
        // A path that stayed but changed kind is not a removal either.
        let new_kind = manifest(vec![file("Game/gone.bin", true), file("Game/keep.cfg", false)]);
        assert!(removed_files(&previous, &new_kind).contains(&"bin/pak0.pk4".to_string()));
        assert!(!removed_files(&previous, &new_kind).contains(&"Game/gone.bin".to_string()));
    }

    #[test]
    fn prune_removed_files_deletes_and_prunes_but_stays_inside_the_target() {
        let dir = std::env::temp_dir().join(format!("gnprune-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(dir.join("Game/Sub")).unwrap();
        fs::create_dir_all(dir.join("Keep")).unwrap();
        fs::write(dir.join("Game/Sub/gone.bin"), b"x").unwrap();
        fs::write(dir.join("Keep/stays.bin"), b"x").unwrap();
        let base = dir.to_string_lossy().into_owned();
        let collected: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());
        let logger = move |line: &str| collected.lock().unwrap().push(line.to_string());

        // A path another depot of the run still installs is never touched (kept out of the Game/
        // chain under test, so that chain still empties completely).
        let protected: std::collections::HashSet<String> =
            ["other/owned.bin".to_string()].into_iter().collect();
        fs::create_dir_all(dir.join("other")).unwrap();
        fs::write(dir.join("other/owned.bin"), b"x").unwrap();
        let stats = prune_removed_files(
            &base,
            &[
                "Game/Sub/gone.bin".to_string(),   // removed and emptied its directory chain
                "Game/never-existed.bin".to_string(), // already gone
                "../escape.bin".to_string(),       // unsafe: never touched
                "/abs.bin".to_string(),            // unsafe
                "other/owned.bin".to_string(),     // owned by another depot
            ],
            &protected,
            &std::collections::HashSet::new(),
            Some(&logger),
        );
        assert_eq!(stats.deleted, 1);
        assert_eq!(stats.missing, 1);
        assert_eq!(stats.unsafe_paths, 2);
        assert_eq!(stats.shared, 1, "another depot's file is kept");
        assert!(dir.join("other/owned.bin").exists());
        assert_eq!(stats.failed, 0);
        assert_eq!(stats.dirs_pruned, 2, "Game/Sub and then Game, both emptied");
        assert!(!dir.join("Game").exists(), "emptied directory chain pruned");
        assert!(dir.join("Keep/stays.bin").exists(), "unrelated content untouched");
        assert!(dir.exists(), "the install root itself is never removed");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn unchanged_files_trusts_only_identical_regular_files() {
        let f = |name: &str, size: u64, sha: &[u8]| crate::store_dl::steam::content_manifest::FileMapping {
            filename: name.into(),
            size,
            sha_content: sha.to_vec(),
            ..Default::default()
        };
        let manifest = |files: Vec<crate::store_dl::steam::content_manifest::FileMapping>| ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files,
            signature: Vec::new(),
        };
        let previous = manifest(vec![
            f("Game/same.bin", 10, b"SAME"),
            f("Game/changed.bin", 10, b"OLD"),
            f("Game/renamed.bin", 10, b"SAME"),
            f("Game/nohash.bin", 10, b""),
            f("bin", 0, b"SAME"), // still trusted: a regular entry, not a directory flag
        ]);
        let mut new = manifest(vec![
            f("Game/same.bin", 10, b"SAME"),       // identical -> trusted
            f("Game/changed.bin", 10, b"NEW"),     // content changed -> NOT trusted
            f("Game/renamed.bin", 10, b"SAME"),    // stays, but see the case test below
            f("Game/nohash.bin", 10, b""),         // no hash to compare -> NOT trusted
            f("Game/added.bin", 5, b"ADDED"),      // new file -> NOT trusted
        ]);
        new.files[2].filename = "Game/RENAMED.bin".into(); // case-only rename of the same content
        let trusted = unchanged_files(&previous, &new);
        assert_eq!(
            trusted,
            vec![0u32],
            "only the byte-identical same-path file is trusted; a content change, a case-only \
rename, a missing hash and a new file all fall through to the normal walk"
        );
        // A file whose size disagrees with the hash entry is not trusted either.
        let mut size_mismatch = manifest(vec![f("Game/same.bin", 11, b"SAME")]);
        size_mismatch.files[0].filename = "Game/same.bin".into();
        assert!(unchanged_files(&previous, &size_mismatch).is_empty());
    }

    fn delta_chunk(offset: u64, sha: &[u8], cb: u32) -> ChunkData {
        ChunkData {
            sha: sha.to_vec(),
            offset,
            cb_original: cb,
            ..Default::default()
        }
    }

    fn delta_file(
        name: &str,
        chunks: Vec<ChunkData>,
    ) -> crate::store_dl::steam::content_manifest::FileMapping {
        crate::store_dl::steam::content_manifest::FileMapping {
            filename: name.into(),
            size: chunks.iter().map(|c| c.offset + c.cb_original as u64).max().unwrap_or(0),
            sha_content: b"FILE".to_vec(),
            chunks,
            ..Default::default()
        }
    }

    fn delta_manifest(
        files: Vec<crate::store_dl::steam::content_manifest::FileMapping>,
    ) -> ContentManifest {
        ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files,
            signature: Vec::new(),
        }
    }

    #[test]
    fn unchanged_chunks_trusts_only_same_offset_same_hash_chunks() {
        let mut dir = delta_file("Game/dir", vec![delta_chunk(0, b"A", 4)]);
        dir.flags = DEPOT_FILE_FLAG_DIRECTORY;
        let mut link = delta_file("Game/link", vec![delta_chunk(0, b"A", 4)]);
        link.linktarget = "target".into();
        let previous = delta_manifest(vec![
            delta_file(
                "Game/data.bin",
                vec![
                    delta_chunk(0, b"A", 4),
                    delta_chunk(4, b"B", 4),
                    delta_chunk(8, b"C", 4),
                    delta_chunk(12, b"D", 4),
                    delta_chunk(16, b"", 4),
                ],
            ),
            delta_file("Game/renamed.bin", vec![delta_chunk(0, b"A", 4)]),
            dir.clone(),
            link.clone(),
            delta_file("Game/was_dir", vec![delta_chunk(0, b"A", 4)]),
        ]);
        let mut now_dir = delta_file("Game/was_dir", vec![delta_chunk(0, b"A", 4)]);
        now_dir.flags = DEPOT_FILE_FLAG_DIRECTORY;
        let new = delta_manifest(vec![
            delta_file(
                "Game/data.bin",
                vec![
                    delta_chunk(0, b"A", 4),  // same offset, sha, size -> trusted
                    delta_chunk(4, b"X", 4),  // content changed
                    delta_chunk(12, b"C", 4), // moved from offset 8
                    delta_chunk(16, b"D", 4), // moved from offset 12
                    delta_chunk(20, b"", 4),  // no hash
                    delta_chunk(8, b"C", 3),  // same offset and sha, different size
                ],
            ),
            delta_file("Game/RENAMED.bin", vec![delta_chunk(0, b"A", 4)]),
            delta_file("Game/added.bin", vec![delta_chunk(0, b"A", 4)]),
            dir,
            link,
            now_dir,
        ]);
        assert_eq!(unchanged_chunks(&previous, &new), vec![(0u32, 0u32)]);
    }

    #[test]
    fn trusted_chunk_beyond_the_preexisting_length_is_not_trusted() {
        let dir = temp_dir("trusted_chunk_truncated");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("data.bin"), b"123456").unwrap();
        let manifest = delta_manifest(vec![delta_file(
            "data.bin",
            vec![delta_chunk(0, b"A", 4), delta_chunk(4, b"B", 4)],
        )]);
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let mut files = DepotFiles::prepare(&manifest, &plan, base);
        files.mark_trusted_chunks(&manifest, &[(0, 0), (0, 1)]);
        assert!(files.chunk_is_trusted(0, 0, &manifest.files[0].chunks[0]));
        assert!(!files.chunk_is_trusted(0, 1, &manifest.files[0].chunks[1]));
        assert!(!files.all_chunks_trusted(0));
        let _ = fs::remove_dir_all(&dir);
    }

    fn write_with_trusted_chunks(name: &str, max_workers: u32) {
        let server = CContentServerDirectoryServerInfo {
            host: "cdn.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };
        let dir = temp_dir(name);
        fs::create_dir_all(&dir).unwrap();
        let on_disk = b"WRONGBYTES";
        fs::write(dir.join("data.bin"), on_disk).unwrap();
        let mut chunks = vec![delta_chunk(0, b"A", 5), delta_chunk(5, b"B", 5)];
        chunks[0].crc = depot_adler_hash(b"right");
        chunks[1].crc = depot_adler_hash(b"bytes");
        let manifest = delta_manifest(vec![delta_file("data.bin", chunks)]);
        let statuses = Mutex::new(Vec::new());
        let status = |path: &str, seen: u32, total: u32| {
            statuses.lock().unwrap().push((path.to_string(), seen, total));
        };
        let result = write_depot_sequential(
            &manifest,
            &[3u8; 32],
            &CdnClient::new(""),
            &[server],
            dir.to_str().unwrap(),
            DepotWriteOptions {
                max_workers,
                max_process_workers: 2,
                status: Some(&status),
                trusted_chunks: Some(&[(0, 0), (0, 1)]),
                ..Default::default()
            },
        );
        assert!(result.ok(), "{}", result.error);
        assert_eq!(result.bytes_written, 10);
        assert_eq!(fs::read(dir.join("data.bin")).unwrap(), on_disk);
        assert!(
            statuses.lock().unwrap().is_empty(),
            "a file whose every chunk is trusted is not reported as re-hashed"
        );
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn single_writer_counts_trusted_chunks_without_rehashing_them() {
        write_with_trusted_chunks("trusted_chunks_single", 1);
    }

    #[test]
    fn parallel_writer_counts_trusted_chunks_without_rehashing_them() {
        write_with_trusted_chunks("trusted_chunks_parallel", 4);
    }

    #[test]
    fn trusted_files_get_no_jobs_and_are_left_alone_by_finalize() {
        // A trusted file must keep whatever is on disk: no chunk job, no cursor movement, and the
        // finalize pass must not create/truncate it (the 0-chunk branch would otherwise write a
        // zero-filled file at the manifest's size if the user deleted it).
        let dir = std::env::temp_dir().join(format!("gntrusted-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let payload = b"already the right bytes";
        fs::write(dir.join("kept.bin"), payload).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "kept.bin".into(),
                size: payload.len() as u64,
                chunks: vec![ChunkData {
                    offset: 0,
                    cb_original: payload.len() as u32,
                    ..Default::default()
                }],
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, base);
        files.mark_trusted(&[0]);
        // Finalize must be a no-op: the file is neither truncated nor re-created.
        files.finalize_remaining().unwrap();
        assert_eq!(fs::read(dir.join("kept.bin")).unwrap(), payload);
        // The drain assertion accepts it (cursor 0 / size 24 is legitimate for a trusted file).
        let writers = vec![Mutex::new(OrderedWriter::default())];
        assert_pipeline_drained(&files, &writers).unwrap();
        // The same file, NOT trusted, is what the assertion is there to catch.
        let files2 = DepotFiles::prepare(&manifest, &plan, base);
        assert!(assert_pipeline_drained(&files2, &writers).is_err());
        let _ = fs::remove_dir_all(&dir);
    }

    /// The winning side of a name clash has to be able to land: a directory of the file's name must
    /// not fail the write with EISDIR, whichever depot ran first or whatever an older layout left.
    #[test]
    fn a_directory_in_the_way_of_a_file_is_cleared() {
        let dir = std::env::temp_dir().join(format!("gnclashfile-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(dir.join("master.dat/sub")).unwrap();
        fs::write(dir.join("master.dat/sub/leftover.bin"), b"old").unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "master.dat".into(),
                size: 5,
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, base);
        assert!(
            dir.join("master.dat").is_dir(),
            "prepare must not remove it: a failed free-space preflight has to leave the tree intact"
        );
        files.clear_blocking_dirs(base).unwrap();
        files.finalize_remaining().unwrap();
        assert!(dir.join("master.dat").is_file(), "the file must replace the directory");
        assert_eq!(fs::metadata(dir.join("master.dat")).unwrap().len(), 5);
        let _ = fs::remove_dir_all(&dir);
    }

    /// "Unchanged according to the manifests" is not permission to skip a file that is no longer
    /// that file on disk: a deleted path, a directory in its place or a different length keeps its
    /// chunk jobs (the trusted set is applied after the shape check for exactly this reason).
    #[test]
    fn trust_requires_the_file_to_still_be_that_file() {
        let dir = std::env::temp_dir().join(format!("gntrustshape-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("a.bin"), b"12345").unwrap();          // right length
        fs::write(dir.join("b.bin"), b"123").unwrap();            // truncated
        fs::create_dir_all(dir.join("c.bin/sub")).unwrap();       // a directory in its place
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: ["a.bin", "b.bin", "c.bin", "d.bin"]
                .iter()
                .map(|name| crate::store_dl::steam::content_manifest::FileMapping {
                    filename: (*name).into(),
                    size: 5,
                    ..Default::default()
                })
                .collect(),
            signature: Vec::new(),
        };
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, base);
        files.mark_trusted(&[0, 1, 2, 3]);
        assert_eq!(files.trusted_indices(), vec![0], "only the intact file may be trusted");
        assert!(!files.is_trusted(1), "a truncated file must be revalidated");
        assert!(!files.is_trusted(2), "a directory is not that file");
        assert!(!files.is_trusted(3), "a missing file must be re-created");
        let _ = fs::remove_dir_all(&dir);
    }

    /// A link standing where the manifest declares a regular file is replaced, never written
    /// through: its target may be outside the install dir (or a file the app does not own, whose
    /// failed chmod no longer stops the write).
    #[test]
    fn a_link_in_place_of_a_file_is_replaced_not_written_through() {
        let root = std::env::temp_dir().join(format!("gnfilelink-{}", std::process::id()));
        let outside = std::env::temp_dir().join(format!("gnfilelink-out-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&outside).unwrap();
        fs::write(outside.join("precious.bin"), b"keep me").unwrap();
        std::os::unix::fs::symlink(outside.join("precious.bin"), root.join("a.bin")).unwrap();
        std::os::unix::fs::symlink(outside.join("precious.bin"), root.join("b.bin")).unwrap();
        std::os::unix::fs::symlink(outside.join("missing.bin"), root.join("c.bin")).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: ["a.bin", "b.bin", "c.bin"]
                .iter()
                .map(|name| crate::store_dl::steam::content_manifest::FileMapping {
                    filename: (*name).into(),
                    size: 5,
                    ..Default::default()
                })
                .collect(),
            signature: Vec::new(),
        };
        let base = root.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, base);
        assert!(!files.needs_verify(0), "the bytes behind a link are not this file's");
        files.mark_trusted(&[0, 1, 2]);
        assert!(files.trusted_indices().is_empty(), "a link is not the file it stands for");
        files.acquire(0).unwrap(); // a worker's first touch
        files.finalize_remaining().unwrap(); // the 0-chunk path for b.bin and c.bin
        for name in ["a.bin", "b.bin", "c.bin"] {
            let meta = fs::symlink_metadata(root.join(name)).unwrap();
            assert!(meta.is_file(), "{name} must be a regular file now");
            assert_eq!(meta.len(), 5);
        }
        assert_eq!(fs::read(outside.join("precious.bin")).unwrap(), b"keep me");
        assert!(!outside.join("missing.bin").exists(), "a dangling link must not create its target");
        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
    }

    /// A recursive removal must not be redirected outside the install directory by a symlinked
    /// ancestor: the manifest path is safe, the link on disk is not.
    #[test]
    fn a_symlinked_ancestor_cannot_redirect_a_removal_outside_the_install_dir() {
        let root = std::env::temp_dir().join(format!("gncontain-{}", std::process::id()));
        let outside = std::env::temp_dir().join(format!("gncontain-out-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(outside.join("master.dat")).unwrap();
        fs::write(outside.join("master.dat/precious.bin"), b"keep me").unwrap();
        std::os::unix::fs::symlink(&outside, root.join("linked")).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "linked/master.dat".into(),
                size: 5,
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let base = root.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, base);
        let error = files.clear_blocking_dirs(base).unwrap_err();
        assert!(error.contains("outside the install dir"), "{error}");
        assert!(
            outside.join("master.dat/precious.bin").is_file(),
            "the external tree must survive"
        );
        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
    }

    /// A deep, link-free path is inside the install dir by construction — the check has to say so
    /// without resolving anything, because on Android storage `realpath` of the root and of a path
    /// below it can come back as different mount aliases (this refused every Dave the Diver file).
    #[test]
    fn a_deep_path_with_no_links_is_inside_the_install_dir() {
        let dir = std::env::temp_dir().join(format!("gndeep-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "DaveTheDiver_Data/StreamingAssets/aa/StandaloneWindows64".into(),
                    flags: DEPOT_FILE_FLAG_DIRECTORY,
                    ..Default::default()
                },
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "DaveTheDiver_Data/StreamingAssets/aa/StandaloneWindows64/x.bundle"
                        .into(),
                    size: 4,
                    ..Default::default()
                },
            ],
            signature: Vec::new(),
        };
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let result = create_depot_layout(&plan, base);
        assert!(result.error.is_empty(), "{}", result.error);
        assert!(
            dir.join("DaveTheDiver_Data/StreamingAssets/aa/StandaloneWindows64").is_dir(),
            "the deep directory is created inside the install dir"
        );
        let _ = fs::remove_dir_all(&dir);
    }

    /// A directory entry that does not exist yet can still escape: the manifest need never declare
    /// `alias`, so the only thing between `alias/newdir` and the disk is the link itself.
    #[test]
    fn a_new_directory_under_an_escaping_ancestor_is_refused() {
        let root = std::env::temp_dir().join(format!("gnalias-{}", std::process::id()));
        let outside = std::env::temp_dir().join(format!("gnaliasout-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&outside).unwrap();
        std::os::unix::fs::symlink(&outside, root.join("alias")).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "alias/newdir".into(),
                flags: DEPOT_FILE_FLAG_DIRECTORY,
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let base = root.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        let result = create_depot_layout(&plan, base);
        assert!(result.error.contains("outside the install dir"), "{}", result.error);
        assert!(
            !outside.join("newdir").exists(),
            "nothing may be created through the link"
        );
        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
    }

    /// A symlink that resolves to a directory is another depot's entry (or the user's): an ordinary
    /// update must keep it — but only while it stays inside the install tree (see
    /// `a_directory_link_that_escapes_the_install_dir_is_replaced`). A file or a dangling link in a
    /// directory's place is replaced.
    #[test]
    fn a_symlink_to_a_directory_is_left_alone() {
        let dir = std::env::temp_dir().join(format!("gnsymlink-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(dir.join("real")).unwrap();
        std::os::unix::fs::symlink("real", dir.join("sound")).unwrap();
        // A link whose target does not exist: the only way to reach the dangling branch below.
        std::os::unix::fs::symlink("nowhere", dir.join("dangling")).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "sound".into(),
                    flags: DEPOT_FILE_FLAG_DIRECTORY,
                    ..Default::default()
                },
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "dangling".into(),
                    flags: DEPOT_FILE_FLAG_DIRECTORY,
                    ..Default::default()
                },
            ],
            signature: Vec::new(),
        };
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        assert!(create_depot_layout(&plan, base).ok());
        assert!(
            fs::symlink_metadata(dir.join("sound"))
                .map(|m| m.file_type().is_symlink())
                .unwrap_or(false),
            "the link must not be replaced by a real directory"
        );
        assert!(dir.join("dangling").is_dir(), "a dangling link is replaced by a directory");
        assert!(
            fs::symlink_metadata(dir.join("dangling"))
                .map(|m| !m.file_type().is_symlink())
                .unwrap_or(false),
            "the dangling link must be gone, not merely shadowed"
        );
        let _ = fs::remove_dir_all(&dir);
    }

    /// A link to a directory may be kept only while it stays inside the install tree: following one
    /// that points elsewhere would write the manifest's files outside the install directory.
    #[test]
    fn a_directory_link_that_escapes_the_install_dir_is_replaced() {
        let root = std::env::temp_dir().join(format!("gnescape-{}", std::process::id()));
        let outside = std::env::temp_dir().join(format!("gnoutside-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&outside).unwrap();
        std::os::unix::fs::symlink(&outside, root.join("data")).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "data".into(),
                flags: DEPOT_FILE_FLAG_DIRECTORY,
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let base = root.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        assert!(create_depot_layout(&plan, base).ok());
        assert!(
            fs::symlink_metadata(root.join("data"))
                .map(|m| !m.file_type().is_symlink())
                .unwrap_or(false),
            "the escaping link must be replaced by a real directory"
        );
        assert!(!outside.join("data").exists());
        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&outside);
    }

    /// A directory standing where a symlink entry goes is replaced by the link.
    #[test]
    fn a_directory_in_the_way_of_a_symlink_is_cleared() {
        let dir = std::env::temp_dir().join(format!("gnsymlinkdir-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(dir.join("link/inside")).unwrap();
        fs::create_dir_all(dir.join("target")).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "link".into(),
                linktarget: "target".into(),
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        assert!(create_depot_layout(&plan, base).ok());
        assert!(
            fs::symlink_metadata(dir.join("link"))
                .map(|m| m.file_type().is_symlink())
                .unwrap_or(false),
            "the manifest's symlink replaces the directory"
        );
        let _ = fs::remove_dir_all(&dir);
    }

    /// The other direction: the manifest now declares a directory where a stale file sits.
    #[test]
    fn a_file_in_the_way_of_a_directory_is_cleared() {
        let dir = std::env::temp_dir().join(format!("gnclashdir-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("sound"), b"stale file").unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "sound".into(),
                flags: DEPOT_FILE_FLAG_DIRECTORY,
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let base = dir.to_str().unwrap();
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, base, 4).unwrap();
        assert!(create_depot_layout(&plan, base).ok());
        assert!(dir.join("sound").is_dir(), "the directory must replace the file");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn prune_refuses_a_removed_path_that_resolves_outside_the_install_dir() {
        // A lexical prefix check cannot see a symlinked parent: `Game -> /elsewhere` would have the
        // sweep unlink outside the install dir. The resolved-parent check must refuse it.
        let outside = std::env::temp_dir().join(format!("gnprune-outside-{}", std::process::id()));
        let dir = std::env::temp_dir().join(format!("gnprune-symlink-{}", std::process::id()));
        let _ = fs::remove_dir_all(&outside);
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&outside).unwrap();
        fs::write(outside.join("victim.bin"), b"precious").unwrap();
        fs::create_dir_all(&dir).unwrap();
        let linked = dir.join("Game");
        std::os::unix::fs::symlink(&outside, &linked).unwrap();
        let base = dir.to_string_lossy().into_owned();
        let stats = prune_removed_files(
            &base,
            &["Game/victim.bin".to_string()],
            &std::collections::HashSet::new(),
            &std::collections::HashSet::new(),
            None,
        );
        assert_eq!(stats.unsafe_paths, 1, "a path resolving outside the root is refused");
        assert_eq!(stats.deleted, 0);
        assert!(
            outside.join("victim.bin").exists(),
            "the file outside the install dir must survive"
        );
        let _ = fs::remove_file(&linked);
        let _ = fs::remove_dir_all(&outside);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn prune_keeps_a_directory_the_new_manifest_still_declares() {
        // A game can require an empty directory to exist (`Mods/`, `config/`): the new manifest
        // declares it, so the sweep may empty it but must not remove it.
        let dir = std::env::temp_dir().join(format!("gnprune-retained-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(dir.join("Mods")).unwrap();
        fs::create_dir_all(dir.join("Scratch")).unwrap();
        fs::write(dir.join("Mods/old.bin"), b"x").unwrap();
        fs::write(dir.join("Scratch/old.bin"), b"x").unwrap();
        let base = dir.to_string_lossy().into_owned();
        let retained: std::collections::HashSet<String> =
            [folded_entry_key("Mods")].into_iter().collect();
        let stats = prune_removed_files(
            &base,
            &["Mods/old.bin".to_string(), "Scratch/old.bin".to_string()],
            &std::collections::HashSet::new(),
            &retained,
            None,
        );
        assert_eq!(stats.deleted, 2);
        assert!(dir.join("Mods").is_dir(), "a declared directory survives being emptied");
        assert!(!dir.join("Scratch").exists(), "an undeclared emptied directory is pruned");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn reject_paths_that_escape_target() {
        assert!(path_is_safe("a/b/file.txt"));
        assert!(path_is_safe("./a/file.txt"));
        assert!(!path_is_safe(""));
        assert!(!path_is_safe("../file.txt"));
        assert!(!path_is_safe("a/../file.txt"));
        assert!(!path_is_safe("/abs/file.txt"));
    }

    #[test]
    fn retry_backoff_matches_cpp_caps() {
        assert_eq!(retry_backoff_millis(1), 300);
        assert_eq!(retry_backoff_millis(2), 600);
        assert_eq!(retry_backoff_millis(5), 4000);
        assert_eq!(MAX_CHUNK_ATTEMPTS, 5);
        assert_eq!(SLOW_CHUNK_ROTATE_THRESHOLD_SECS, 8);
    }

    #[test]
    fn host_down_ladder_matches_the_winnative_steps() {
        assert_eq!(host_down_cooldown_millis(1), 3_000);
        assert_eq!(host_down_cooldown_millis(2), 15_000);
        assert_eq!(host_down_cooldown_millis(3), 60_000);
        assert_eq!(host_down_cooldown_millis(9), 60_000, "the ladder caps at one minute");
        assert_eq!(
            host_down_cooldown_millis(0),
            3_000,
            "a sub-one streak starts at the first rung"
        );
    }

    #[test]
    fn chunk_retry_rotates_across_servers_like_cpp_worker() {
        assert_eq!(chunk_attempt_server_indices(0, 3, 5), [0, 1, 2, 0, 1]);
        assert_eq!(chunk_attempt_server_indices(2, 3, 5), [2, 0, 1, 2, 0]);
        assert_eq!(chunk_attempt_server_indices(0, 1, 5), [0, 0, 0, 0, 0]);
        assert!(chunk_attempt_server_indices(0, 0, 5).is_empty());
        assert!(!should_rotate_after_slow_chunks(2, 3));
        assert!(should_rotate_after_slow_chunks(3, 3));
        assert!(!should_rotate_after_slow_chunks(3, 1));
    }

    #[test]
    fn byte_budget_always_admits_at_least_one_chunk() {
        // Deadlock guard: a chunk larger than the whole budget still admits when nothing is queued.
        assert!(budget_admits(0, 100 * 1024 * 1024, 24 * 1024 * 1024));
        // Normal admits while under budget.
        assert!(budget_admits(0, 1_000_000, 24 * 1024 * 1024));
        assert!(budget_admits(20 * 1024 * 1024, 1_000_000, 24 * 1024 * 1024));
        // Blocks when the addition would exceed budget and something is already queued.
        assert!(!budget_admits(1, 100 * 1024 * 1024, 24 * 1024 * 1024));
        assert!(!budget_admits(24 * 1024 * 1024, 1, 24 * 1024 * 1024));
    }

    #[test]
    fn depot_plan_validates_inputs_and_enumerates_actions() {
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "bin".into(),
                    flags: DEPOT_FILE_FLAG_DIRECTORY,
                    ..Default::default()
                },
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "bin/game".into(),
                    size: 10,
                    flags: DEPOT_FILE_FLAG_EXECUTABLE,
                    chunks: vec![crate::store_dl::steam::content_manifest::ChunkData::default()],
                    ..Default::default()
                },
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "link".into(),
                    linktarget: "bin/game".into(),
                    ..Default::default()
                },
            ],
            signature: Vec::new(),
        };

        let plan = plan_depot_write(&manifest, &[7u8; 32], 2, "/target", 99).unwrap();
        assert_eq!(plan.total_bytes, 10);
        assert_eq!(plan.files_written, 2);
        assert_eq!(plan.worker_count, 1);
        assert_eq!(
            plan.actions,
            [
                DepotFileAction::Directory {
                    path: "/target/bin".into()
                },
                DepotFileAction::Regular {
                    path: "/target/bin/game".into(),
                    size: 10,
                    mode: 0o755
                },
                DepotFileAction::Symlink {
                    path: "/target/link".into(),
                    target: "bin/game".into()
                }
            ]
        );
        assert_eq!(
            plan.chunk_jobs,
            [ChunkWriteJob {
                file_idx: 1,
                chunk_idx: 0
            }]
        );
    }

    #[test]
    fn depot_plan_rejects_cpp_error_cases() {
        let mut manifest = ContentManifest {
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "../escape".into(),
                ..Default::default()
            }],
            ..Default::default()
        };
        assert_eq!(
            plan_depot_write(&manifest, &[0u8; 32], 1, "/target", 8)
                .unwrap_err()
                .error,
            "write_depot: unsafe path '../escape'"
        );
        manifest.files[0].filename = "ok".into();
        manifest.metadata.filenames_encrypted = true;
        assert_eq!(
            plan_depot_write(&manifest, &[0u8; 32], 1, "/target", 8)
                .unwrap_err()
                .error,
            "write_depot: manifest filenames are still encrypted"
        );
        manifest.metadata.filenames_encrypted = false;
        assert_eq!(
            plan_depot_write(&manifest, &[0u8; 31], 1, "/target", 8)
                .unwrap_err()
                .error,
            "write_depot: bad depot key length"
        );
        assert_eq!(
            plan_depot_write(&manifest, &[0u8; 32], 0, "/target", 8)
                .unwrap_err()
                .error,
            "write_depot: no CDN servers"
        );
    }

    #[test]
    fn worker_clamping_matches_cpp_limits() {
        assert_eq!(clamp_worker_count(0, 10), 1);
        assert_eq!(clamp_worker_count(128, 100), 64);
        assert_eq!(clamp_worker_count(8, 3), 3);
        assert_eq!(clamp_worker_count(8, 0), 0);
    }

    #[test]
    fn creates_layout_and_writes_chunks_at_offsets() {
        let dir = temp_dir("depot_writer_layout");
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "bin".into(),
                    flags: DEPOT_FILE_FLAG_DIRECTORY,
                    ..Default::default()
                },
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "bin/game.dat".into(),
                    size: 6,
                    chunks: vec![ChunkData {
                        offset: 2,
                        cb_original: 3,
                        crc: depot_adler_hash(b"abc"),
                        ..Default::default()
                    }],
                    ..Default::default()
                },
            ],
            signature: Vec::new(),
        };
        let plan = plan_depot_write(&manifest, &[1u8; 32], 1, dir.to_str().unwrap(), 4).unwrap();
        let result = create_depot_layout(&plan, dir.to_str().unwrap());
        assert!(result.ok(), "{}", result.error);
        let path = dir.join("bin/game.dat");
        assert!(dir.join("bin").is_dir());
        // Regular files are created lazily on first write, not by the layout pass.
        assert!(!path.exists());

        let file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .open(&path)
            .unwrap();
        assert_eq!(write_chunk_at(&file, 2, b"abc").unwrap(), 3);
        assert!(existing_chunk_matches(&file, &manifest.files[1].chunks[0]));
        assert!(!existing_chunk_matches(
            &file,
            &ChunkData {
                offset: 2,
                cb_original: 3,
                crc: 1,
                ..Default::default()
            }
        ));
        drop(file);
        assert!(sync_file(&path));
        finalize_regular_file(&path, 6).unwrap();
        assert_eq!(fs::metadata(&path).unwrap().len(), 6);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn concurrent_pwrite_at_different_offsets_is_race_free() {
        // Multiple threads share ONE handle and write different chunks of the SAME file via
        // write_at (pwrite). No shared seek cursor ⇒ no corruption regardless of interleaving.
        let dir = temp_dir("depot_writer_pwrite_concurrency");
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("data.bin");
        let file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .truncate(false)
            .open(&path)
            .unwrap();
        file.set_len(26).unwrap();
        let file = Arc::new(file);
        thread::scope(|scope| {
            for i in 0..26u64 {
                let file = Arc::clone(&file);
                scope.spawn(move || {
                    let byte = [b'a' + i as u8];
                    write_chunk_at(&file, i, &byte).unwrap();
                });
            }
        });
        let mut buf = vec![0u8; 26];
        pread_exact_at(&file, 0, &mut buf).unwrap();
        assert_eq!(&buf, b"abcdefghijklmnopqrstuvwxyz");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn process_and_write_chunk_decrypts_and_materializes_bytes() {
        let dir = temp_dir("depot_writer_process_chunk");
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("content.bin");
        let key = [9u8; 32];
        let payload = b"materialized chunk";
        let raw = encrypted_stored_zip_chunk(&key, payload);
        let chunk = ChunkData {
            offset: 4,
            cb_original: payload.len() as u32,
            crc: depot_adler_hash(payload),
            ..Default::default()
        };

        let file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .truncate(false)
            .open(&path)
            .unwrap();
        assert_eq!(
            process_and_write_chunk(&file, &chunk, &raw, &key).unwrap(),
            payload.len() as u64
        );
        assert!(existing_chunk_matches(&file, &chunk));
        let mut bytes = vec![0u8; 4 + payload.len()];
        pread_exact_at(&file, 0, &mut bytes).unwrap();
        assert_eq!(&bytes[4..], payload);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn append_write_then_finalize_produces_exact_size() {
        let dir = temp_dir("depot_writer_append");
        fs::create_dir_all(&dir).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                depot_id: 7,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "data.bin".into(),
                size: 9,
                chunks: vec![ChunkData {
                    offset: 0,
                    cb_original: 3,
                    crc: depot_adler_hash(b"abc"),
                    ..Default::default()
                }],
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, dir.to_str().unwrap(), 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, dir.to_str().unwrap());
        assert_eq!(files.already_present_bytes, 0);
        let handle = files.acquire(0).unwrap();
        // NO file allocation: the file expands only as real bytes are appended (no zero-fill).
        assert_eq!(handle.metadata().unwrap().len(), 0);
        write_chunk_at(&handle, 0, b"abc").unwrap();
        files.complete_chunk(0, &handle).unwrap();
        // complete_chunk still pins the exact manifest size via set_len at finalize.
        assert_eq!(fs::metadata(dir.join("data.bin")).unwrap().len(), 9);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn depot_plan_orders_chunk_jobs_by_offset_not_manifest_order() {
        // Real manifests do NOT store a file's chunk list in offset order; the plan must dispatch
        // each file's chunks in offset order so the copy pipeline expands files front-to-back.
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                depot_id: 7,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "a.bin".into(),
                size: 30,
                chunks: vec![
                    ChunkData {
                        offset: 20,
                        cb_original: 10,
                        ..Default::default()
                    },
                    ChunkData {
                        offset: 0,
                        cb_original: 10,
                        ..Default::default()
                    },
                    ChunkData {
                        offset: 10,
                        cb_original: 10,
                        ..Default::default()
                    },
                ],
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let key = [7u8; 32];
        let plan = plan_depot_write(&manifest, &key, 1, "/tmp/x", 4)
            .ok()
            .expect("plan should succeed");
        let offsets: Vec<u64> = plan
            .chunk_jobs
            .iter()
            .map(|j| manifest.files[j.file_idx as usize].chunks[j.chunk_idx as usize].offset)
            .collect();
        assert_eq!(offsets, vec![0, 10, 20]);
    }

    #[test]
    fn stall_dump_line_reports_driver_and_per_file_state() {
        let snap = DriverSnapshot {
            next_job: 4123,
            ready_len: 0,
            retry_len: 0,
            inflight_len: 0,
            oldest_dispatch_ms: 0,
        };
        let files = vec![
            FileStall {
                file_idx: 3,
                cursor: 440_000_000,
                size: 31_000_000_000,
                pending: Some(12),
            },
            FileStall {
                file_idx: 7,
                cursor: 0,
                size: 100_000_000,
                pending: None, // writer lock HELD — the wedge signal
            },
        ];
        let line = stall_dump_line(
            49521,
            Duration::from_secs(35),
            440_000_000,
            6_953_000_000,
            181 * 1024 * 1024,
            256 * 1024 * 1024,
            5231,
            &snap,
            &files,
        );
        assert!(
            line.starts_with("write-stall depot=49521 idle=35s written=440/6953MB reserved=181/256MiB dispatched=4123/5231"),
            "{line}"
        );
        assert!(line.contains("ready=0 retry=0 inflight_req=0 oldest_req=0ms"), "{line}");
        assert!(line.contains("f3=440/31000MB pending=12"), "{line}");
        assert!(line.contains("f7=0/100MB lock=HELD"), "{line}");
    }

    #[test]
    fn stall_watchdog_thresholds_are_sane() {
        // Dump must fire before the abort, and the poll must divide both cleanly.
        assert!(STALL_LOG_AFTER < STALL_ABORT_AFTER);
        assert_eq!(STALL_ABORT_AFTER.as_secs() % STALL_POLL.as_secs(), 0);
        assert_eq!(STALL_LOG_AFTER.as_secs() % STALL_POLL.as_secs(), 0);
        // The abort message must classify as TRANSIENT for the store-level auto-retry
        // (Kotlin isTransientFailure matches on "timeout").
        let msg = format!(
            "write stall: no chunk completed within timeout ({}s idle, {} MiB reserved) — aborting depot so the store retry resumes from the snapshot",
            STALL_ABORT_AFTER.as_secs(),
            42,
        );
        assert!(msg.contains("timeout"), "{msg}");
    }

    #[test]
    fn ordered_writer_releases_only_the_contiguous_prefix() {
        let pending = |raw_len: u64, data: &[u8]| {
            PendingEntry::Data(PendingDecoded {
                raw_len,
                data: data.to_vec(),
            })
        };
        let mut writer = OrderedWriter::default();
        // A chunk beyond the cursor must NOT be released — copying it out would leave a hole.
        writer.pending.insert(2, pending(1, b"bb"));
        assert!(pop_contiguous(&mut writer).is_none());
        // The head-of-line chunk releases first...
        writer.pending.insert(0, pending(1, b"aa"));
        let Some(PendingEntry::Data(entry)) = pop_contiguous(&mut writer) else {
            panic!("chunk at cursor");
        };
        assert_eq!(entry.data, b"aa");
        writer.cursor += entry.data.len() as u64;
        // ...then its contiguous successor drains in the same pass.
        let Some(PendingEntry::Data(entry)) = pop_contiguous(&mut writer) else {
            panic!("contiguous successor");
        };
        assert_eq!(entry.data, b"bb");
        assert!(pop_contiguous(&mut writer).is_none());
        // A verified marker follows the same rule: released only exactly at the cursor.
        writer.pending.insert(4, PendingEntry::Verified(2));
        writer.cursor = 2;
        assert!(pop_contiguous(&mut writer).is_none());
        writer.cursor = 4;
        assert!(matches!(
            pop_contiguous(&mut writer),
            Some(PendingEntry::Verified(2))
        ));
    }

    /// The resume/verify gap scenario: a verified marker parked BEHIND a not-yet-rewritten gap
    /// must wait for the gap's data; when the gap lands, data drains first and the marker walks
    /// the cursor over the verified tail — no hole, no stranding, exact final bytes.
    #[test]
    fn drain_walks_verified_markers_over_a_gap_in_order() {
        let dir = temp_dir("depot_writer_drain_verified_gap");
        fs::create_dir_all(&dir).unwrap();
        // Old install on disk: the tail region ("cc") is still valid, the head is not.
        fs::write(dir.join("f.bin"), b"aacc").unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                depot_id: 7,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "f.bin".into(),
                size: 4,
                chunks: vec![
                    ChunkData {
                        offset: 0,
                        cb_original: 2,
                        crc: depot_adler_hash(b"BB"),
                        ..Default::default()
                    },
                    ChunkData {
                        offset: 2,
                        cb_original: 2,
                        crc: depot_adler_hash(b"cc"),
                        ..Default::default()
                    },
                ],
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, dir.to_str().unwrap(), 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, dir.to_str().unwrap());
        let handle = files.acquire(0).expect("acquire");
        let mut writer = OrderedWriter::default();
        let cursors = vec![AtomicU64::new(0)];
        let in_flight = AtomicU64::new(3);
        let bytes_written = AtomicU64::new(0);
        // Marker behind the gap: the drain must NOT advance the cursor over the hole.
        writer.pending.insert(2, PendingEntry::Verified(2));
        drain_contiguous(
            &mut writer,
            0,
            &handle,
            &files,
            &cursors,
            &in_flight,
            &Notify::new(),
            &bytes_written,
            4,
            None,
        )
        .unwrap();
        assert_eq!(writer.cursor, 0, "marker behind a gap must wait");
        assert_eq!(bytes_written.load(Ordering::Relaxed), 0);
        // The gap's re-downloaded data lands: it drains first, then the marker walks the tail.
        writer.pending.insert(
            0,
            PendingEntry::Data(PendingDecoded {
                raw_len: 3,
                data: b"BB".to_vec(),
            }),
        );
        drain_contiguous(
            &mut writer,
            0,
            &handle,
            &files,
            &cursors,
            &in_flight,
            &Notify::new(),
            &bytes_written,
            4,
            None,
        )
        .unwrap();
        assert_eq!(writer.cursor, 4);
        assert!(writer.pending.is_empty());
        assert_eq!(in_flight.load(Ordering::Relaxed), 0, "budget freed on copy");
        assert_eq!(bytes_written.load(Ordering::Relaxed), 4);
        drop(handle);
        assert_eq!(fs::read(dir.join("f.bin")).unwrap(), b"BBcc");
        assert_pipeline_drained(&files, &[Mutex::new(writer)]).unwrap();
    }

    /// The finalize assertion must catch the stranded-pending shape loudly: a cursor short of
    /// the file size with entries still buffered is a corrupt install, never a success.
    #[test]
    fn assert_pipeline_drained_catches_stranded_pending() {
        let dir = temp_dir("depot_writer_assert_stranded");
        fs::create_dir_all(&dir).unwrap();
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata::default(),
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "f.bin".into(),
                size: 4,
                chunks: vec![ChunkData {
                    offset: 0,
                    cb_original: 4,
                    ..Default::default()
                }],
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        let plan = plan_depot_write(&manifest, &[1u8; 32], 4, dir.to_str().unwrap(), 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, dir.to_str().unwrap());
        let mut writer = OrderedWriter::default();
        writer.cursor = 2;
        writer.pending.insert(
            2,
            PendingEntry::Data(PendingDecoded {
                raw_len: 1,
                data: b"BB".to_vec(),
            }),
        );
        let error = assert_pipeline_drained(&files, &[Mutex::new(writer)]).unwrap_err();
        assert!(error.contains("incomplete"), "{error}");
        assert!(error.contains("stranded"), "{error}");
    }

    #[test]
    fn sequential_write_handles_layout_only_manifest() {
        let dir = temp_dir("depot_writer_sequential_layout");
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                depot_id: 7,
                ..Default::default()
            },
            files: vec![
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "empty.bin".into(),
                    size: 5,
                    ..Default::default()
                },
                crate::store_dl::steam::content_manifest::FileMapping {
                    filename: "folder".into(),
                    flags: DEPOT_FILE_FLAG_DIRECTORY,
                    ..Default::default()
                },
            ],
            signature: Vec::new(),
        };
        let server = CContentServerDirectoryServerInfo {
            host: "cdn.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };
        let result = write_depot_sequential(
            &manifest,
            &[3u8; 32],
            &CdnClient::new(""),
            &[server],
            dir.to_str().unwrap(),
            DepotWriteOptions::default(),
        );
        assert!(result.ok(), "{}", result.error);
        assert_eq!(result.files_written, 1);
        assert_eq!(result.bytes_written, 0);
        assert_eq!(fs::metadata(dir.join("empty.bin")).unwrap().len(), 5);
        assert!(dir.join("folder").is_dir());
        let _ = fs::remove_dir_all(&dir);
    }

    fn test_fetch_result(server_idx: usize, ok: bool) -> FetchDone {
        FetchDone {
            job: ChunkWriteJob {
                file_idx: 0,
                chunk_idx: 0,
            },
            attempts: 1,
            reserve: 1,
            server_idx,
            started: Instant::now(),
            elapsed: Duration::from_millis(1),
            headers_elapsed: Some(Duration::from_millis(1)),
            request_elapsed: Duration::from_millis(1),
            res: if ok {
                Ok(vec![7])
            } else {
                Err(AsyncFetchError {
                    kind: FetchFailKind::Auth,
                    message: "fixture".into(),
                })
            },
        }
    }

    #[test]
    fn backup_failure_keeps_the_primary_and_success_cancels_the_loser() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            let completed = AtomicUsize::new(0);
            let primary = async {
                tokio::time::sleep(Duration::from_millis(30)).await;
                completed.fetch_add(1, Ordering::Relaxed);
                test_fetch_result(0, true)
            };
            let backup = async { test_fetch_result(1, false) };
            let backup_started = AtomicBool::new(true);
            let result = first_successful_fetch(primary, backup, &backup_started).await;
            assert_eq!(result.server_idx, 0);
            assert!(result.res.is_ok());
            assert_eq!(completed.load(Ordering::Relaxed), 1);
            let result = tokio::time::timeout(
                Duration::from_secs(1),
                first_successful_fetch(
                    futures_util::future::pending(),
                    async { test_fetch_result(1, true) },
                    &backup_started,
                ),
            )
            .await
            .unwrap();
            assert_eq!(result.server_idx, 1);
            assert!(result.res.is_ok());
            let result = first_successful_fetch(
                async { test_fetch_result(0, false) },
                async { test_fetch_result(1, false) },
                &backup_started,
            )
            .await;
            assert_eq!(result.server_idx, 0);
            assert!(result.res.is_err());
            let not_started = AtomicBool::new(false);
            let immediate = tokio::time::timeout(
                Duration::from_millis(200),
                first_successful_fetch(
                    async { test_fetch_result(0, false) },
                    futures_util::future::pending(),
                    &not_started,
                ),
            )
            .await
            .expect("an ordinary primary failure must not wait for the backup timer");
            assert!(immediate.res.is_err());
        });
    }

    #[test]
    fn backup_winner_drops_both_physical_leases_without_double_charging_the_chunk() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            let control = BackupControl::new(2, 2);
            let released = Notify::new();
            // One logical chunk plus the explicitly reserved duplicate.
            let reserved = AtomicU64::new(2);
            control.physical.store(2, Ordering::Relaxed);
            control.active.store(true, Ordering::Relaxed);
            let primary_sem = Arc::new(Semaphore::new(1));
            let backup_sem = Arc::new(Semaphore::new(1));
            let primary_lease = RequestLease {
                control: &control,
                budget_released: &released,
                reserved: &reserved,
                backup_bytes: 0,
                _permit: primary_sem.clone().try_acquire_owned().unwrap(),
            };
            let backup_lease = RequestLease {
                control: &control,
                budget_released: &released,
                reserved: &reserved,
                backup_bytes: 1,
                _permit: backup_sem.clone().try_acquire_owned().unwrap(),
            };
            let result = first_successful_fetch(
                async move {
                    let _lease = primary_lease;
                    futures_util::future::pending::<FetchDone>().await
                },
                async move {
                    let _lease = backup_lease;
                    test_fetch_result(1, true)
                },
                &AtomicBool::new(true),
            )
            .await;
            assert!(result.res.is_ok());
            assert_eq!(result.server_idx, 1);
            assert_eq!(control.physical.load(Ordering::Relaxed), 0);
            assert_eq!(primary_sem.available_permits(), 1);
            assert_eq!(backup_sem.available_permits(), 1);
            assert_eq!(
                reserved.load(Ordering::Relaxed),
                1,
                "only the logical winner remains reserved for writing"
            );
            assert!(!control.active.load(Ordering::Relaxed));
            reserved.fetch_sub(result.reserve, Ordering::Relaxed);
            assert_eq!(reserved.load(Ordering::Relaxed), 0);
        });
    }

    #[test]
    fn backup_requires_recent_success_and_releases_its_extra_budget_and_permit() {
        let servers = [
            CContentServerDirectoryServerInfo {
                host: "primary".into(),
                ..Default::default()
            },
            CContentServerDirectoryServerInfo {
                host: "backup".into(),
                ..Default::default()
            },
        ];
        let mut sched = FetchScheduler::new(&servers, 2);
        let control = BackupControl::new(2, 2);
        let reserved = AtomicU64::new(2);
        let released = Notify::new();
        assert!(control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released
            )
            .is_none());
        let now = Instant::now();
        sched.on_success(1, 1024, Duration::from_millis(10), now);
        sched.on_success(1, 1024, Duration::from_millis(10), now);
        control.update(&sched, 2, false);
        // An empty per-host token map is valid and must not disqualify a healthy host.
        let (idx, lease) = control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released,
            )
            .unwrap();
        assert_eq!(idx, 1);
        assert_eq!(reserved.load(Ordering::Relaxed), 3);
        assert_eq!(control.physical.load(Ordering::Relaxed), 1);
        assert_eq!(sched.host_sem(1).available_permits(), 1);
        assert!(control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released
            )
            .is_none());
        drop(lease);
        assert_eq!(reserved.load(Ordering::Relaxed), 2);
        assert_eq!(control.physical.load(Ordering::Relaxed), 0);
        assert_eq!(sched.host_sem(1).available_permits(), 2);
        assert!(!control.active.load(Ordering::Relaxed));
        sched.server_health_mut(1).cooldown_until = Some(now + Duration::from_secs(30));
        control.update(&sched, 2, false);
        assert!(control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released
            )
            .is_none());
    }

    #[test]
    fn backup_can_rescue_a_full_normal_window_without_exceeding_its_bounds() {
        let servers = [
            CContentServerDirectoryServerInfo {
                host: "primary".into(),
                ..Default::default()
            },
            CContentServerDirectoryServerInfo {
                host: "backup".into(),
                ..Default::default()
            },
        ];
        let mut sched = FetchScheduler::new(&servers, 2);
        let now = Instant::now();
        sched.on_success(1, 1024, Duration::from_millis(10), now);
        sched.on_success(1, 1024, Duration::from_millis(10), now);
        let control = BackupControl::new(2, 2);
        control.update(&sched, 2, true);
        control.physical.store(2, Ordering::Relaxed);
        let reserved = AtomicU64::new(2);
        let released = Notify::new();
        let (idx, lease) = control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released,
            )
            .expect("one bounded backup can start when primary requests fill the normal window");
        assert_eq!(idx, 1);
        assert_eq!(control.physical.load(Ordering::Relaxed), 3);
        assert_eq!(reserved.load(Ordering::Relaxed), 3);
        assert!(control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released
            )
            .is_none());
        drop(lease);
        assert_eq!(control.physical.load(Ordering::Relaxed), 2);
        assert_eq!(reserved.load(Ordering::Relaxed), 2);
        assert_eq!(sched.host_sem(1).available_permits(), 2);

        control.physical.store(3, Ordering::Relaxed);
        assert!(control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released
            )
            .is_none());
        control.physical.store(2, Ordering::Relaxed);
        let held = sched.host_sem(1).clone().try_acquire_many_owned(2).unwrap();
        assert!(control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released
            )
            .is_none());
        drop(held);
        reserved.store(2 + NOMINAL_CHUNK_RESERVE_BYTES, Ordering::Relaxed);
        assert!(control
            .acquire(
                0,
                &sched.server_host,
                &sched.host_sems,
                &reserved,
                2,
                1,
                &released
            )
            .is_none());
        assert_eq!(control.physical.load(Ordering::Relaxed), 2);
        assert_eq!(sched.host_sem(1).available_permits(), 2);
    }

    #[test]
    fn backup_urls_support_static_empty_and_host_scoped_refreshed_tokens() {
        let cdn = CdnClient::new("");
        let server = CContentServerDirectoryServerInfo {
            host: "backup.example".into(),
            ..Default::default()
        };
        let tokens = Mutex::new(HashMap::new());
        let expected_base = "http://backup.example:80/depot/7/chunk/01";
        assert_eq!(
            chunk_url_with_cached_token(&cdn, &server, 7, &[1], &tokens, "run-token=static").unwrap(),
            format!("{expected_base}?run-token=static")
        );
        assert_eq!(
            chunk_url_with_cached_token(&cdn, &server, 7, &[1], &tokens, "").unwrap(),
            expected_base
        );
        // A primary host's refreshed token must never be attached to a different backup host.
        tokens
            .lock()
            .unwrap()
            .insert("primary.example".into(), "primary-secret".into());
        assert_eq!(
            chunk_url_with_cached_token(&cdn, &server, 7, &[1], &tokens, "run-token=static").unwrap(),
            format!("{expected_base}?run-token=static")
        );
        tokens
            .lock()
            .unwrap()
            .insert(server.host.clone(), "backup-token=fresh".into());
        assert_eq!(
            chunk_url_with_cached_token(&cdn, &server, 7, &[1], &tokens, "run-token=static").unwrap(),
            format!("{expected_base}?backup-token=fresh")
        );
        tokens
            .lock()
            .unwrap()
            .insert(server.host.clone(), String::new());
        assert_eq!(
            chunk_url_with_cached_token(&cdn, &server, 7, &[1], &tokens, "run-token=static").unwrap(),
            expected_base
        );
    }

    #[test]
    fn writer_budget_release_reopens_dispatch_while_a_fetch_is_pending() {
        let dir = temp_dir("writer_budget_wakeup");
        fs::create_dir_all(&dir).unwrap();
        let manifest = three_chunk_manifest();
        let plan = plan_depot_write(&manifest, &[3u8; 32], 1, dir.to_str().unwrap(), 4).unwrap();
        let files = DepotFiles::prepare(&manifest, &plan, dir.to_str().unwrap());
        let handle = files.acquire(0).unwrap();
        let cursors = [AtomicU64::new(0)];
        // One slow fetch and one fetched chunk still awaiting its write consume the budget.
        let reserved = AtomicU64::new(2);
        let written = AtomicU64::new(0);
        let released = Notify::new();
        assert!(!budget_admits(reserved.load(Ordering::Relaxed), 1, 2));
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        thread::scope(|scope| {
            scope.spawn(|| {
                thread::sleep(Duration::from_millis(100));
                let mut writer = OrderedWriter::default();
                writer.pending.insert(
                    0,
                    PendingEntry::Data(PendingDecoded {
                        raw_len: 1,
                        data: b"abc".to_vec(),
                    }),
                );
                drain_contiguous(
                    &mut writer,
                    0,
                    &handle,
                    &files,
                    &cursors,
                    &reserved,
                    &released,
                    &written,
                    9,
                    None,
                )
                .unwrap();
            });
            rt.block_on(async {
                let mut inflight: FuturesUnordered<std::pin::Pin<Box<dyn Future<Output = u8>>>> =
                    FuturesUnordered::new();
                inflight.push(Box::pin(futures_util::future::pending()));
                let started = Instant::now();
                let done =
                    next_fetch_or_dispatch_wakeup(&mut inflight, &released, Duration::from_secs(3))
                        .await;
                assert_eq!(
                    done, None,
                    "the writer must wake dispatch without a fetch completion"
                );
                assert!(started.elapsed() < Duration::from_secs(2));
                assert_eq!(inflight.len(), 1, "waiting must not cancel the slow fetch");
                assert!(budget_admits(reserved.load(Ordering::Relaxed), 1, 2));
                // New dispatch can complete while the original slow request remains pending.
                inflight.push(Box::pin(async { 7 }));
                assert_eq!(
                    next_fetch_or_dispatch_wakeup(&mut inflight, &released, Duration::from_secs(3))
                        .await,
                    Some(7)
                );
            });
        });
        assert_eq!(fs::read(dir.join("data.bin")).unwrap(), b"abc");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn dispatch_wakeup_preserves_early_notifications_and_checks_deadlines() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            tokio::time::timeout(Duration::from_secs(3), async {
                let mut inflight = FuturesUnordered::new();
                inflight.push(futures_util::future::pending::<u8>());
                let released = Notify::new();
                released.notify_one(); // A fast writer can release before the waiter is registered.
                let started = Instant::now();
                assert_eq!(
                    next_fetch_or_dispatch_wakeup(&mut inflight, &released, Duration::from_secs(3))
                        .await,
                    None
                );
                assert!(started.elapsed() < Duration::from_secs(1));
                // A host's cooldown can expire while the only network request stays silent.
                let servers = [CContentServerDirectoryServerInfo {
                    host: "fixture".into(),
                    ..Default::default()
                }];
                let mut sched = FetchScheduler::new(&servers, 2);
                let now = Instant::now();
                sched.server_health_mut(0).cooldown_until = Some(now + Duration::from_millis(40));
                assert_eq!(sched.pick(now), None);
                while sched.pick(Instant::now()).is_none() {
                    assert_eq!(
                        next_fetch_or_dispatch_wakeup(
                            &mut inflight,
                            &released,
                            Duration::from_millis(20)
                        )
                        .await,
                        None
                    );
                }
                assert_eq!(inflight.len(), 1);
            })
            .await
            .expect("dispatch wakeups must remain bounded");
        });
    }

    #[test]
    fn dispatch_maintenance_observes_cancellation_without_a_fetch_completion() {
        let cancel = AtomicBool::new(false);
        let released = Notify::new();
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        thread::scope(|scope| {
            scope.spawn(|| {
                thread::sleep(Duration::from_millis(100));
                cancel.store(true, Ordering::Relaxed);
            });
            rt.block_on(async {
                tokio::time::timeout(Duration::from_secs(3), async {
                    let mut inflight = FuturesUnordered::new();
                    inflight.push(futures_util::future::pending::<u8>());
                    let started = Instant::now();
                    while !cancel.load(Ordering::Relaxed) {
                        assert_eq!(
                            next_fetch_or_dispatch_wakeup(
                                &mut inflight,
                                &released,
                                Duration::from_millis(20)
                            )
                            .await,
                            None
                        );
                    }
                    assert!(started.elapsed() < Duration::from_secs(2));
                    assert_eq!(inflight.len(), 1);
                    // No work left must not turn a maintenance wait into a busy loop.
                    inflight.clear();
                    let started = Instant::now();
                    assert_eq!(
                        next_fetch_or_dispatch_wakeup(
                            &mut inflight,
                            &released,
                            Duration::from_millis(20)
                        )
                        .await,
                        None
                    );
                    assert!(started.elapsed() >= Duration::from_millis(15));
                })
                .await
                .expect("cancellation must not depend on a fetch completion");
            });
        });
    }

    #[test]
    fn default_options_carry_a_process_pool() {
        // The process-pool cap defaults to the fetch-pool cap so pre-2-pool callers/tests behave.
        assert_eq!(DepotWriteOptions::default().max_process_workers, 8);
        assert_eq!(DepotWriteOptions::default().max_workers, 8);
    }

    fn three_chunk_manifest() -> ContentManifest {
        ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                depot_id: 7,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "data.bin".into(),
                size: 9,
                chunks: vec![
                    ChunkData {
                        offset: 0,
                        cb_original: 3,
                        crc: depot_adler_hash(b"abc"),
                        ..Default::default()
                    },
                    ChunkData {
                        offset: 3,
                        cb_original: 3,
                        crc: depot_adler_hash(b"def"),
                        ..Default::default()
                    },
                    ChunkData {
                        offset: 6,
                        cb_original: 3,
                        crc: depot_adler_hash(b"ghi"),
                        ..Default::default()
                    },
                ],
                ..Default::default()
            }],
            signature: Vec::new(),
        }
    }

    #[test]
    fn two_pool_writer_verifies_existing_chunks_and_finalizes() {
        // Multi-chunk + multi-worker forces the parallel two-pool path. Every chunk is already
        // correct on disk, so the FETCH pool counts each as verifying (never enqueues) and the
        // PROCESS pool drains an empty channel and exits cleanly — with no network at all.
        let dir = temp_dir("two_pool_existing");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("data.bin"), b"abcdefghi").unwrap();
        let manifest = three_chunk_manifest();
        let server = CContentServerDirectoryServerInfo {
            host: "cdn.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };

        let verified = std::sync::atomic::AtomicU64::new(0);
        let progress = |done: u64, total: u64, verifying: bool| {
            assert_eq!(total, 9);
            if verifying {
                verified.fetch_add(1, Ordering::Relaxed);
            }
            assert!(done <= 9);
        };
        let progress_cb: DepotChunkProgressCallback = &progress;
        let result = write_depot_sequential(
            &manifest,
            &[3u8; 32],
            &CdnClient::new(""),
            &[server],
            dir.to_str().unwrap(),
            DepotWriteOptions {
                max_workers: 4,
                max_process_workers: 2,
                on_progress: Some(progress_cb),
                ..Default::default()
            },
        );

        assert!(result.ok(), "{}", result.error);
        assert_eq!(result.bytes_written, 9);
        assert_eq!(result.files_written, 1);
        // All three chunks were verified on disk, none fetched.
        assert_eq!(verified.load(Ordering::Relaxed), 3);
        assert_eq!(fs::metadata(dir.join("data.bin")).unwrap().len(), 9);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn empty_file_in_a_folder_without_other_files_gets_its_folder() {
        let dir = temp_dir("empty_file_parent");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("data.bin"), b"abcdefghi").unwrap();
        let mut manifest = three_chunk_manifest();
        manifest.files.push(crate::store_dl::steam::content_manifest::FileMapping {
            filename: "cfg/deckard/dummy.json".into(),
            size: 0,
            ..Default::default()
        });
        let server = CContentServerDirectoryServerInfo {
            host: "cdn.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };

        let result = write_depot_sequential(
            &manifest,
            &[3u8; 32],
            &CdnClient::new(""),
            &[server],
            dir.to_str().unwrap(),
            DepotWriteOptions {
                max_workers: 4,
                max_process_workers: 2,
                ..Default::default()
            },
        );

        assert!(result.ok(), "{}", result.error);
        assert_eq!(fs::metadata(dir.join("cfg/deckard/dummy.json")).unwrap().len(), 0);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn repro_multi_file_all_verified_completes() {
        // REPRO: several files whose on-disk content already matches every chunk (the
        // "verify-only depot" case from depot 228989) must drain, finalize, and return.
        let dir = temp_dir("repro_multi_verify");
        fs::create_dir_all(dir.join("sub")).unwrap();
        let mk = |name: &str, parts: &[&[u8]]| {
            let mut offset = 0u64;
            let mut content = Vec::new();
            let chunks = parts
                .iter()
                .map(|p| {
                    let c = ChunkData {
                        offset,
                        cb_original: p.len() as u32,
                        crc: depot_adler_hash(p),
                        ..Default::default()
                    };
                    offset += p.len() as u64;
                    content.extend_from_slice(p);
                    c
                })
                .collect::<Vec<_>>();
            fs::write(dir.join(name), &content).unwrap();
            crate::store_dl::steam::content_manifest::FileMapping {
                filename: name.into(),
                size: content.len() as u64,
                chunks,
                ..Default::default()
            }
        };
        let manifest = ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                filenames_encrypted: false,
                depot_id: 228989,
                ..Default::default()
            },
            files: vec![
                mk("a.dll", &[b"aaa", b"bbb"]),
                mk("b.dll", &[b"ccc"]),
                mk("sub/c.dll", &[b"ddd", b"eee", b"fff"]),
            ],
            signature: Vec::new(),
        };
        let server = CContentServerDirectoryServerInfo {
            host: "cdn.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };
        let result = write_depot_sequential(
            &manifest,
            &[3u8; 32],
            &CdnClient::new(""),
            &[server],
            dir.to_str().unwrap(),
            DepotWriteOptions {
                max_workers: 4,
                max_process_workers: 2,
                ..Default::default()
            },
        );
        assert!(result.ok(), "{}", result.error);
        assert_eq!(result.bytes_written, 18);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn two_pool_writer_respects_cancel() {
        // Cancel set before the pools start: both drain their loops immediately and the writer
        // reports the cancel verdict rather than a chunk error.
        let dir = temp_dir("two_pool_cancel");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("data.bin"), b"abcdefghi").unwrap();
        let manifest = three_chunk_manifest();
        let server = CContentServerDirectoryServerInfo {
            host: "cdn.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };
        let cancel = AtomicBool::new(true);
        let result = write_depot_sequential(
            &manifest,
            &[3u8; 32],
            &CdnClient::new(""),
            &[server],
            dir.to_str().unwrap(),
            DepotWriteOptions {
                max_workers: 4,
                max_process_workers: 2,
                cancel: Some(&cancel),
                ..Default::default()
            },
        );
        assert!(!result.ok());
        assert_eq!(result.error, "cancelled");
        let _ = fs::remove_dir_all(&dir);
    }

    // ── B2b async-fetch adaptive window + scheduler ───────────────────────────────────────────

    fn srv(host: &str) -> CContentServerDirectoryServerInfo {
        CContentServerDirectoryServerInfo {
            host: host.into(),
            ..Default::default()
        }
    }

    #[test]
    fn window_bounds_clamps_tier_ceiling_to_hosts() {
        // Fast tier ceiling 32, 10 hosts × cap 6 = 60 → 32; bootstrap 8, floor 2.
        assert_eq!(window_bounds(32, 10, 6), (8, 2, 32));
        // Blazing 96 but only 4 hosts × 6 = 24 → clamped to 24.
        assert_eq!(window_bounds(96, 4, 6), (8, 2, 24));
        // Slow 6 with plenty of hosts stays 6 (deliberately gentle) and clamps the bootstrap down.
        assert_eq!(window_bounds(6, 10, 6), (6, 2, 6));
        // Tiny ceiling < bootstrap: bootstrap clamps down to max.
        assert_eq!(window_bounds(3, 1, 6), (3, 2, 3));
        // Degenerate single-host single-permit: everything collapses to 1.
        assert_eq!(window_bounds(10, 1, 1), (1, 1, 1));
    }

    const MIB: u64 = 1024 * 1024;

    #[test]
    fn inflight_budget_scales_with_the_window_ceiling() {
        // r4's whole point: the budget must not refuse a slot the window already granted. At the
        // ceilings a 7-host CDN pool (the observed real pool) produces per tier (cap 8/host):
        //   Slow    ceiling min(6, 56)  =  6 →   9 MiB → floor 24 MiB
        //   Medium  ceiling min(16, 56) = 16 →  24 MiB → exactly the floor
        //   Fast    ceiling min(32, 56) = 32 →  48 MiB
        //   Blazing ceiling min(96, 56) = 56 →  84 MiB
        let hosts_7 = window_bounds(6, 7, PER_HOST_CAP).2;
        assert_eq!(hosts_7, 6);
        assert_eq!(inflight_budget_bytes(hosts_7), 24 * MIB);
        assert_eq!(inflight_budget_bytes(window_bounds(16, 7, PER_HOST_CAP).2), 24 * MIB);
        assert_eq!(inflight_budget_bytes(window_bounds(32, 7, PER_HOST_CAP).2), 48 * MIB);
        assert_eq!(inflight_budget_bytes(window_bounds(96, 7, PER_HOST_CAP).2), 84 * MIB);

        // Monotonic in the ceiling, and always ≥ one chunk per slot (never a budget that would stall
        // a window it was sized for).
        let mut prev = 0u64;
        for ceiling in 1..=WINDOW_HARD_CAP {
            let budget = inflight_budget_bytes(ceiling);
            assert!(budget >= prev, "budget shrank at ceiling {ceiling}");
            assert!(
                budget >= (ceiling as u64) * TYPICAL_CHUNK_BYTES
                    || budget == FETCH_INFLIGHT_BUDGET_HARD_CAP_BYTES,
                "ceiling {ceiling} would stall on its own budget"
            );
            prev = budget;
        }
    }

    #[test]
    fn inflight_budget_respects_floor_and_hard_cap() {
        // Floor: nothing ever gets less than the pre-r4 fixed budget, however small the ceiling.
        assert_eq!(inflight_budget_bytes(0), FETCH_INFLIGHT_BUDGET_FLOOR_BYTES);
        assert_eq!(inflight_budget_bytes(1), FETCH_INFLIGHT_BUDGET_FLOOR_BYTES);
        assert_eq!(inflight_budget_bytes(15), FETCH_INFLIGHT_BUDGET_FLOOR_BYTES);
        // 16 slots × 1 MiB × 1.5 = 24 MiB — the first ceiling that meets the floor exactly.
        assert_eq!(inflight_budget_bytes(16), FETCH_INFLIGHT_BUDGET_FLOOR_BYTES);
        assert!(inflight_budget_bytes(17) > FETCH_INFLIGHT_BUDGET_FLOOR_BYTES);

        // Hard cap: the OOM guard. 170 slots × 1.5 MiB = 255 MiB is the last uncapped ceiling;
        // every ceiling above it — up to the window hard cap and beyond — pins at 256 MiB.
        assert_eq!(inflight_budget_bytes(170), 255 * MIB);
        assert_eq!(inflight_budget_bytes(171), FETCH_INFLIGHT_BUDGET_HARD_CAP_BYTES);
        assert_eq!(
            inflight_budget_bytes(WINDOW_HARD_CAP),
            FETCH_INFLIGHT_BUDGET_HARD_CAP_BYTES
        );
        assert_eq!(
            inflight_budget_bytes(usize::MAX),
            FETCH_INFLIGHT_BUDGET_HARD_CAP_BYTES
        );
        // And the cap really is a bound, not a suggestion.
        for ceiling in [0usize, 1, 42, 96, 1_000, usize::MAX] {
            assert!(inflight_budget_bytes(ceiling) <= FETCH_INFLIGHT_BUDGET_HARD_CAP_BYTES);
            assert!(inflight_budget_bytes(ceiling) >= FETCH_INFLIGHT_BUDGET_FLOOR_BYTES);
        }
    }

    #[test]
    fn scaled_budget_keeps_the_single_chunk_admit_guard() {
        // The deadlock guard is independent of how the budget is sized: at ANY budget the scaler can
        // produce, a chunk larger than the whole budget still admits when nothing is in flight.
        for ceiling in [0usize, 6, 16, 32, 42, 96, WINDOW_HARD_CAP] {
            let budget = inflight_budget_bytes(ceiling);
            assert!(
                budget_admits(0, 512 * MIB, budget),
                "oversized chunk deadlocked at ceiling {ceiling}"
            );
            // …and still refuses that chunk once anything at all is queued.
            assert!(!budget_admits(1, 512 * MIB, budget));
        }
    }

    #[test]
    fn scaled_budget_admits_a_full_blazing_window_of_nominal_chunks() {
        // The r3 device failure in one assertion: at the 56-slot ceiling a 7-host Blazing pool
        // reaches (cap 8/host), the OLD fixed budget admitted only 24 of the slots the window
        // granted (hence budget_stalls=102..176). The scaled budget admits all 56, with headroom
        // to spare.
        let ceiling = window_bounds(96, 7, PER_HOST_CAP).2;
        assert_eq!(ceiling, 56);

        let admitted = |budget: u64| {
            let mut in_flight = 0u64;
            let mut n = 0usize;
            while n < 10_000 && budget_admits(in_flight, NOMINAL_CHUNK_RESERVE_BYTES, budget) {
                in_flight += NOMINAL_CHUNK_RESERVE_BYTES;
                n += 1;
            }
            n
        };
        assert_eq!(admitted(FETCH_INFLIGHT_BUDGET_FLOOR_BYTES), 24);
        assert!(
            admitted(inflight_budget_bytes(ceiling)) >= ceiling,
            "scaled budget still binds before the window"
        );
    }

    #[test]
    fn reserve_bytes_uses_compressed_or_nominal() {
        let manifest = ContentManifest {
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "a".into(),
                size: 10,
                chunks: vec![
                    ChunkData {
                        cb_compressed: 4096,
                        ..Default::default()
                    },
                    ChunkData {
                        cb_compressed: 0,
                        ..Default::default()
                    },
                ],
                ..Default::default()
            }],
            ..Default::default()
        };
        assert_eq!(
            reserve_bytes(&manifest, ChunkWriteJob { file_idx: 0, chunk_idx: 0 }),
            4096
        );
        // Missing compressed size → nominal reservation keeps the budget honest.
        assert_eq!(
            reserve_bytes(&manifest, ChunkWriteJob { file_idx: 0, chunk_idx: 1 }),
            NOMINAL_CHUNK_RESERVE_BYTES
        );
        // Out-of-range → nominal (never zero).
        assert_eq!(
            reserve_bytes(&manifest, ChunkWriteJob { file_idx: 9, chunk_idx: 0 }),
            NOMINAL_CHUNK_RESERVE_BYTES
        );
    }

    #[test]
    fn dispatch_reservation_never_exceeds_budget_except_single_chunk_guard() {
        // Reserving compressed bytes at DISPATCH means total raw bytes in flight can never exceed
        // the budget — at the floor, 24 MiB / 1 MiB = 24 chunks, then the gate closes until a write
        // frees space.
        let budget = FETCH_INFLIGHT_BUDGET_FLOOR_BYTES;
        let reserve = 1024 * 1024u64;
        let mut in_flight = 0u64;
        let mut admitted = 0u64;
        while budget_admits(in_flight, reserve, budget) {
            in_flight += reserve;
            admitted += 1;
            if admitted > 10_000 {
                break;
            }
        }
        assert_eq!(admitted, 24);
        assert!(in_flight <= budget, "in_flight {in_flight} exceeded budget {budget}");
        // Deadlock guard: a chunk bigger than the whole budget still admits when nothing is queued.
        assert!(budget_admits(0, 100 * 1024 * 1024, budget));
    }

    /// Drive `probes` probe intervals starting at interval `first_probe`, each delivering `delta(i)`
    /// bytes, `oks` clean completions and `errs` timeouts. `start_total` continues a previous run's
    /// cumulative byte counter (the window reads a monotonic total); returns the new total.
    #[allow(clippy::too_many_arguments)]
    fn run_probes(
        w: &mut AdaptiveWindow,
        t: Instant,
        first_probe: u64,
        probes: u64,
        oks: u32,
        errs: u32,
        start_total: u64,
        mut delta: impl FnMut(u64) -> u64,
    ) -> u64 {
        let mut total = start_total;
        for i in first_probe..first_probe + probes {
            for _ in 0..oks {
                w.record_ok(20.0);
            }
            let now = t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * i + 10);
            for _ in 0..errs {
                w.record_err(now, FetchFailKind::Timeout);
            }
            total += delta(i);
            w.maybe_probe(now, total);
        }
        total
    }

    #[test]
    fn adaptive_window_shrinks_on_latency_congestion_without_any_error() {
        // The device pathology: err_rate=0 forever, window pinned >100, rtt 4-10s while the link
        // wants ~50. Latency-EWMA > 5x its run minimum must shrink (and end slow-start) with
        // ZERO errors recorded.
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(8, 2, 256, t);
        // Warm up at 20 ms: two clean probes establish the latency floor and grow the window.
        for i in 1..=2u64 {
            for _ in 0..40 {
                w.record_ok(20.0);
            }
            w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * i + 10), 20_000_000 * i);
        }
        let before = w.current;
        assert!(before > 8, "window should have grown in warm-up, got {before}");
        // Bufferbloat: every completion still succeeds but 10x the latency floor, and the
        // interval's byte delta collapses (5 MB vs the ~20 MB/interval warm-up rate) — the
        // throughput confirmation a latency-only signal now requires.
        for _ in 0..40 {
            w.record_ok(200.0);
        }
        w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * 3 + 10), 45_000_000);
        assert_eq!(w.last_reason, WindowReason::ShrinkCongestion);
        assert!(w.current < before, "congestion must shrink with no errors");
        assert!(!w.slow_start, "congestion shrink ends slow-start like an error shrink");
        // During the 3 s post-shrink cooldown: no double-shrink while the queue drains.
        let settled = w.current;
        for _ in 0..40 {
            w.record_ok(200.0);
        }
        w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * 4 + 10), 80_000_000);
        assert_eq!(w.current, settled);
        // Jitter must NOT fire it: 2x the floor is under the 5x trigger.
        let mut w2 = AdaptiveWindow::new(8, 2, 256, t);
        for i in 1..=3u64 {
            for _ in 0..40 {
                w2.record_ok(if i < 3 { 20.0 } else { 40.0 });
            }
            w2.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * i + 10), 20_000_000 * i);
        }
        assert_ne!(w2.last_reason, WindowReason::ShrinkCongestion, "2x jitter is not congestion");
        // 4x is ordinary BDP queuing on a per-conn-throttled pool, not congestion: it must NOT
        // fire (it did with the 3x trigger on-device — the 24→6 sawtooth).
        let mut w3 = AdaptiveWindow::new(8, 2, 256, t);
        for i in 1..=3u64 {
            for _ in 0..40 {
                w3.record_ok(if i < 3 { 20.0 } else { 80.0 });
            }
            w3.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * i + 10), 20_000_000 * i);
        }
        assert_ne!(w3.last_reason, WindowReason::ShrinkCongestion, "4x working RTT is not congestion");
        // 10x latency but throughput RISING (delta jumps to 40 MB this interval — the on-device
        // false-fire signature: last ≥ 95% of ewma at rtt 550-1150): must NOT shrink.
        let mut w4 = AdaptiveWindow::new(8, 2, 256, t);
        for i in 1..=2u64 {
            for _ in 0..40 {
                w4.record_ok(20.0);
            }
            w4.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * i + 10), 20_000_000 * i);
        }
        for _ in 0..40 {
            w4.record_ok(200.0);
        }
        w4.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * 3 + 10), 80_000_000);
        assert_ne!(
            w4.last_reason,
            WindowReason::ShrinkCongestion,
            "high RTT with rising throughput is BDP queuing, not congestion"
        );
    }

    #[test]
    fn congestion_shrink_floors_at_host_count_but_error_shrink_does_not() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(8, 2, 256, t).with_congestion_floor(16);
        // Establish the latency floor, grow, then bufferbloat at 10x with collapsing throughput
        // (5 MB delta vs the ~20 MB/interval warm-up rate — congestion costs throughput).
        for i in 1..=2u64 {
            for _ in 0..40 {
                w.record_ok(20.0);
            }
            w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * i + 10), 20_000_000 * i);
        }
        for _ in 0..40 {
            w.record_ok(200.0);
        }
        w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * 3 + 10), 45_000_000);
        assert_eq!(w.last_reason, WindowReason::ShrinkCongestion);
        assert_eq!(w.current, 16, "congestion shrink stops at the host-count floor");
        // An error burst still goes below it (a real storm needs the small window) — timed
        // past the 3 s post-shrink cooldown, during which record_err deliberately holds.
        let storm_at = t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * 4 + 10) + Duration::from_secs(4);
        for _ in 0..12 {
            w.record_err(storm_at, FetchFailKind::Timeout);
        }
        assert!(w.current < 16, "error shrink is not floored, got {}", w.current);
    }

    #[test]
    fn queue_delay_over_target_shrinks_proportionally_and_vetoes_growth() {
        let t = Instant::now();
        let q = Arc::new(QueueDelay::new());
        q.publish(2.0 * TARGET_QUEUE_MS, 30.0); // off = -1 → window × (1 − GAIN)
        let mut w = AdaptiveWindow::new(64, 2, 256, t).with_queue_delay(Arc::clone(&q));
        let before = w.current;
        w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS + 10), 1_000_000);
        assert_eq!(w.last_reason, WindowReason::ShrinkQueueDelay);
        let expect = ((before as f64) * (1.0 - QUEUE_GAIN)).floor() as usize;
        assert_eq!(w.current, expect, "proportional LEDBAT decrease");
        assert!(w.cooldown_until.is_some(), "the cooldown gives the queue time to drain");
        assert!(!w.slow_start);
        assert_eq!(w.last_queue, Some((2.0 * TARGET_QUEUE_MS, 30.0)));
        // While the queue stays over target and the cooldown runs: no growth, no double-shrink.
        w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * 2 + 10), 2_000_000);
        assert_eq!(w.current, expect);
        assert_eq!(w.last_reason, WindowReason::HoldCooldown);
    }

    #[test]
    fn queue_delay_under_target_keeps_the_classic_growth_path() {
        let t = Instant::now();
        let q = Arc::new(QueueDelay::new());
        q.publish(10.0, 30.0); // queue well under target
        let mut w = AdaptiveWindow::new(8, 2, 256, t).with_queue_delay(q);
        w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS + 10), 20_000_000);
        assert!(w.current > 8, "healthy queue: slow-start still doubles");
        assert_eq!(w.last_reason, WindowReason::GrowSlowStart);
    }

    #[test]
    fn queue_delay_shrink_floors_at_min_then_holds() {
        let t = Instant::now();
        let q = Arc::new(QueueDelay::new());
        q.publish(10.0 * TARGET_QUEUE_MS, 30.0); // a queue we did not build
        let mut w = AdaptiveWindow::new(2, 2, 256, t).with_queue_delay(q);
        w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS + 10), 1_000_000);
        assert_eq!(w.current, 2, "already at min: nothing left to yield");
        assert_eq!(w.last_reason, WindowReason::HoldQueueDelay);
    }

    #[test]
    fn no_queue_sample_falls_back_to_the_latency_congestion_path() {
        // Without a prober sample the classic 5x-latency + throughput-confirm shrink must still
        // fire (prober warm-up, or every CDN host unreachable).
        let t = Instant::now();
        let q = Arc::new(QueueDelay::new()); // never published → sample() is None
        let mut w = AdaptiveWindow::new(8, 2, 256, t)
            .with_congestion_floor(16)
            .with_queue_delay(q);
        for i in 1..=2u64 {
            for _ in 0..40 {
                w.record_ok(20.0);
            }
            w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * i + 10), 20_000_000 * i);
        }
        for _ in 0..40 {
            w.record_ok(200.0);
        }
        w.maybe_probe(t + Duration::from_millis(WINDOW_PROBE_INTERVAL_MS * 3 + 10), 45_000_000);
        assert_eq!(w.last_reason, WindowReason::ShrinkCongestion);
        // …and once the prober DOES deliver, an over-target queue supersedes the latency path.
    }

    #[test]
    fn adaptive_window_ramps_up_fast_under_healthy_conditions() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(8, 2, 64, t);
        assert_eq!(w.current, 8);
        // Clean successes with rising throughput → slow-start doubles every probe: 8→16→32→64 in
        // three probes (~6 s), not "never" like the pre-r3 >10%-per-700ms gate.
        run_probes(&mut w, t, 1, 3, 20, 0, 0, |i| 10_000_000 * (1u64 << i));
        assert_eq!(w.current, 64, "slow-start should reach the ceiling fast");
        assert_eq!(w.last_reason, WindowReason::GrowSlowStart);
    }

    #[test]
    fn adaptive_window_grows_on_flat_healthy_throughput() {
        // The r3 regression guard: B2b required a >10% RISE every probe, so ordinary flat-but-fine
        // CDN throughput never grew the window (and the noise shrank it). Flat + clean must GROW.
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(8, 2, 256, t);
        run_probes(&mut w, t, 1, 3, 20, 0, 0, |_| 20_000_000);
        assert!(
            w.current > 8,
            "flat healthy throughput must still ramp, got {}",
            w.current
        );
    }

    #[test]
    fn adaptive_window_does_not_double_into_a_saturated_link() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(8, 2, 256, t);
        // Probe 1 sees throughput appear from nothing — a genuine rise — so slow-start doubles.
        let total = run_probes(&mut w, t, 1, 1, 20, 0, 0, |_| 20_000_000);
        assert_eq!(w.current, 16);
        // From here throughput is FLAT, which is what an already-saturated link reports. Growth must
        // continue (no errors) but ONE additive step at a time — doubling into a saturated thin pipe
        // is the flood the window exists to prevent.
        run_probes(&mut w, t, 2, 1, 20, 0, total, |_| 20_000_000);
        assert_eq!(
            w.current, 20,
            "flat throughput must grow additively, never double"
        );
        assert_eq!(w.last_reason, WindowReason::GrowProbe);
    }

    #[test]
    fn adaptive_window_holds_at_plateau_and_never_shrinks() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(8, 2, 256, t);
        // Steady, identical throughput forever: grow through the patience budget, then HOLD — never
        // shrink, because there are no errors. (Correct slow-link behaviour.)
        let total = run_probes(&mut w, t, 1, 4, 20, 0, 0, |_| 20_000_000);
        let plateau_at = w.current;
        assert!(plateau_at > 8);
        run_probes(&mut w, t, 5, 6, 20, 0, total, |_| 20_000_000);
        assert_eq!(w.current, plateau_at, "plateau must hold, not grow or shrink");
        assert_eq!(w.last_reason, WindowReason::HoldPlateau);
    }

    #[test]
    fn adaptive_window_does_not_shrink_on_throughput_dips_or_jitter() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(16, 2, 256, t);
        // One good probe to establish a baseline, then throughput halves each probe with ZERO errors
        // (exactly the CDN noise that pinned B2b at the floor). The window must hold, never shrink.
        let total = run_probes(&mut w, t, 1, 1, 20, 0, 0, |_| 40_000_000);
        let after_ramp = w.current;
        run_probes(&mut w, t, 2, 5, 20, 0, total, |i| {
            40_000_000u64 >> (i - 1).min(20)
        });
        assert_eq!(
            w.current, after_ramp,
            "throughput dips alone must not shrink the window"
        );
        assert_eq!(w.last_reason, WindowReason::HoldThroughputDown);
    }

    #[test]
    fn adaptive_window_never_exceeds_tier_ceiling() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(4, 2, 8, t); // ceiling 8
        run_probes(&mut w, t, 1, 20, 10, 0, 0, |i| 10_000_000 * i * i);
        assert_eq!(w.current, 8);
        assert_eq!(w.last_reason, WindowReason::HoldCeiling);
    }

    #[test]
    fn adaptive_window_ignores_a_single_error_but_shrinks_on_a_burst() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(32, 2, 64, t);
        // A lone timeout is noise, not a signal: the window must not move (B2b shrank a flat −6).
        assert!(!w.record_err(t, FetchFailKind::Timeout));
        assert_eq!(w.current, 32);
        assert!(!w.record_err(t, FetchFailKind::Timeout));
        assert_eq!(w.current, 32);
        // A burst inside one probe interval is real: shrink PROPORTIONALLY (32 → 24), not to floor.
        assert!(w.record_err(t, FetchFailKind::Timeout));
        assert_eq!(w.current, 24);
        assert_eq!(w.last_reason, WindowReason::ShrinkTimeout);
        assert!(w.cooldown_left_ms(t) > 0);
    }

    #[test]
    fn adaptive_window_shrinks_immediately_on_rate_limit() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(32, 2, 64, t);
        // 429 is unambiguous back-pressure: shrink on the first one, no burst needed.
        assert!(w.record_err(t, FetchFailKind::RateLimited));
        assert_eq!(w.current, 24);
        assert_eq!(w.last_reason, WindowReason::ShrinkRateLimited);
        assert!(!w.slow_start, "a real back-off ends slow-start");
    }

    #[test]
    fn adaptive_window_error_storm_walks_down_to_the_floor() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(32, 2, 64, t);
        // 1 error per 5 successes = 16% > HIGH: the probe shrinks every time (below the immediate
        // burst threshold, so this exercises the probe path) until the floor stops it.
        run_probes(&mut w, t, 1, 30, 5, 1, 0, |_| 1_000_000);
        assert_eq!(w.current, 2, "a sustained error storm must reach the floor");
        assert_eq!(w.min, 2, "and stop there");
    }

    #[test]
    fn adaptive_window_recovers_after_the_error_storm_stops() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(32, 2, 64, t);
        let total = run_probes(&mut w, t, 1, 10, 5, 1, 0, |_| 1_000_000);
        let bottom = w.current;
        // Clean probes after the cooldown expires must climb again (additively — slow-start is over).
        run_probes(&mut w, t, 11, 6, 20, 0, total, |_| 20_000_000);
        assert!(
            w.current > bottom,
            "window must recover once errors stop, got {} from {bottom}",
            w.current
        );
    }

    #[test]
    fn adaptive_window_shrinks_once_per_cooldown_on_an_error_burst() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(64, 2, 128, t);
        for _ in 0..12 {
            w.record_err(t, FetchFailKind::Timeout);
        }
        assert_eq!(w.current, 48, "one proportional shrink, not one per error");
    }

    #[test]
    fn adaptive_window_recovers_after_a_shrink_at_lower_throughput() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(8, 2, 128, t);
        let total = run_probes(&mut w, t, 1, 6, 20, 0, 0, |_| 40_000_000);
        let total = run_probes(&mut w, t, 7, 1, 20, 3, total, |_| 40_000_000);
        let shrunk = w.current;
        assert!(shrunk < 128);
        run_probes(&mut w, t, 8, 20, 20, 0, total, |_| 8_000_000);
        assert!(
            w.current > shrunk,
            "window must grow again once the post-shrink rate becomes the baseline, stuck at {shrunk}"
        );
    }

    #[test]
    fn window_summary_line_carries_the_decision_reason() {
        let t = Instant::now();
        let mut w = AdaptiveWindow::new(8, 2, 30, t);
        // Two dispatch attempts were refused by the byte budget before this probe: the line must say
        // so, otherwise a window that looks healthy but is memory-bound reads as a mystery on device.
        w.note_budget_stall();
        w.note_budget_stall();
        w.note_host_stall();
        run_probes(&mut w, t, 1, 1, 10, 0, 0, |_| 20_000_000);
        let line = w.summary_line(49521, 12, t + Duration::from_millis(2_010));
        assert!(line.starts_with("fetch-window depot=49521 window=16 (min=2 max=30) in_flight=12"));
        assert!(line.contains("reason=grow:slow-start"), "{line}");
        assert!(line.contains("cooldown=0ms"), "{line}");
        assert!(line.contains("err_rate=0.0%"), "{line}");
        assert!(line.contains("phase=slow-start"), "{line}");
        assert!(line.contains("budget_stalls=2"), "{line}");
        assert!(line.contains("host_stalls=1"), "{line}");
    }

    #[test]
    fn fetch_scheduler_respects_per_host_cap_and_counts_distinct_hosts() {
        // Two directory entries share hostA; hostB is separate → 2 distinct hosts, per-host cap 2.
        let servers = vec![srv("hostA"), srv("hostA"), srv("hostB")];
        let mut sched = FetchScheduler::new(&servers, 2);
        assert_eq!(sched.host_sems.len(), 2);
        let now = Instant::now();
        // Exhaust hostA's shared 2 permits (servers 0 and 1 map to the same semaphore).
        let p1 = sched.host_sem(0).clone().try_acquire_owned().unwrap();
        let p2 = sched.host_sem(1).clone().try_acquire_owned().unwrap();
        assert!(!sched.eligible(0, now));
        assert!(!sched.eligible(1, now));
        assert!(sched.eligible(2, now));
        // Only the un-capped host is pickable.
        assert_eq!(sched.pick(now), Some(2));
        drop(p1);
        drop(p2);
        assert!(sched.eligible(0, now));
    }

    #[test]
    fn fetch_scheduler_ranks_fastest_and_recovers_after_cooldown() {
        let servers = vec![srv("h0"), srv("h1")];
        let mut sched = FetchScheduler::new(&servers, 4);
        let now = Instant::now();
        // Cold start probes unsampled hosts first (round-robin over the two).
        let a = sched.pick(now).unwrap();
        sched.on_success(a, 1_000_000, Duration::from_millis(100), now); // ~10 MB/s
        let b = sched.pick(now).unwrap();
        assert_ne!(a, b, "cold start should probe the other host");
        sched.on_success(b, 100_000, Duration::from_millis(100), now); // ~1 MB/s (slower)
        // Both sampled now → exploit picks the faster host.
        assert_eq!(sched.pick(now), Some(a));
        // An error cools + demotes the fast host; it recovers once the cooldown expires.
        sched.on_error(a, now, FetchFailKind::Timeout, now);
        assert!(!sched.eligible(a, now));
        let later = now + Duration::from_secs(10);
        assert!(sched.eligible(a, later));
    }

    #[test]
    fn fetch_scheduler_applies_the_host_down_ladder() {
        // Steam path parity with fetch_core's scheduler: a host that stops answering escalates
        // 3 s → 15 s → 60 s and caps there instead of retrying on the <=4 s item backoff.
        let servers = vec![srv("down")];
        let mut sched = FetchScheduler::new(&servers, 2);
        let t0 = Instant::now();
        sched.on_error(0, t0, FetchFailKind::Timeout, t0);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(t0 + Duration::from_millis(3_000))
        );
        let t1 = t0 + Duration::from_millis(3_001);
        sched.on_error(0, t1, FetchFailKind::Timeout, t1);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(t1 + Duration::from_millis(15_000))
        );
        let t2 = t1 + Duration::from_millis(15_001);
        sched.on_error(0, t2, FetchFailKind::Timeout, t2);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(t2 + Duration::from_millis(60_000))
        );
        let t3 = t2 + Duration::from_millis(60_001);
        sched.on_error(0, t3, FetchFailKind::Timeout, t3);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(t3 + Duration::from_millis(60_000)),
            "the ladder caps at one minute"
        );
        // A success restarts the ladder for the next FRESH blackhole failure; a timeout queued
        // before the success is stale and must not park the recovered host.
        sched.on_success(0, 1_000_000, Duration::from_millis(100), t3);
        assert_eq!(sched.server_health(0).host_down_streak, 0);
        sched.on_error(0, t3, FetchFailKind::Timeout, t3);
        assert!(
            sched.server_health(0).cooldown_until.is_none(),
            "a timeout queued before the success must not park the recovered host"
        );
        let fresh = t3 + Duration::from_millis(1);
        sched.on_error(0, fresh, FetchFailKind::Timeout, fresh);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(fresh + Duration::from_millis(3_000)),
            "a fresh failure after the success restarts the ladder at 3 s"
        );
    }

    #[test]
    fn fetch_scheduler_ignores_late_failures_from_a_pre_cooldown_batch() {
        // Two chunk requests are dispatched together. The first Timeout parks the host for 3 s; the
        // second (same batch, dispatched before the park) reports LATE after the cooldown expired.
        // That is the same failure episode, not a new probe, and must not advance the ladder.
        let servers = vec![srv("down")];
        let mut sched = FetchScheduler::new(&servers, 2);
        let t0 = Instant::now();
        sched.on_error(0, t0, FetchFailKind::Timeout, t0);
        assert_eq!(sched.server_health(0).host_down_streak, 1);
        let late = t0 + Duration::from_millis(5_000);
        sched.on_error(0, late, FetchFailKind::Timeout, t0);
        assert_eq!(
            sched.server_health(0).host_down_streak,
            1,
            "a late completion from the batch already in flight is not fresh evidence"
        );
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(t0 + Duration::from_millis(3_000)),
            "an old-cohort completion must not extend or re-arm the park"
        );
        // A request dispatched after the park began is fresh evidence: 15 s.
        let fresh = late + Duration::from_millis(3_100);
        sched.on_error(0, fresh, FetchFailKind::Timeout, fresh);
        assert_eq!(sched.server_health(0).host_down_streak, 2);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(fresh + Duration::from_millis(15_000))
        );
    }

    #[test]
    fn fetch_scheduler_answered_error_resets_streak_but_keeps_park_timestamp() {
        // Steam-path parity: a 5xx proves the host answers (streak resets), but a timeout queued
        // before that answer must not advance the ladder or re-arm an expired park.
        let servers = vec![srv("down")];
        let mut sched = FetchScheduler::new(&servers, 2);
        let t0 = Instant::now();
        sched.on_error(0, t0, FetchFailKind::Timeout, t0);
        assert_eq!(sched.server_health(0).host_down_streak, 1);
        sched.on_error(
            0,
            t0 + Duration::from_millis(1_000),
            FetchFailKind::ServerFault,
            t0,
        );
        assert_eq!(sched.server_health(0).host_down_streak, 0);
        let queued = t0 + Duration::from_millis(4_000);
        sched.on_error(0, queued, FetchFailKind::Timeout, t0);
        assert_eq!(
            sched.server_health(0).host_down_streak,
            0,
            "a queued timeout is not fresh evidence"
        );
        assert!(
            sched
                .server_health(0)
                .cooldown_until
                .map_or(true, |deadline| deadline <= queued),
            "a queued timeout must not re-arm an expired park"
        );
        let fresh = t0 + Duration::from_millis(4_100);
        sched.on_error(0, fresh, FetchFailKind::Timeout, fresh);
        assert_eq!(sched.server_health(0).host_down_streak, 1);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(fresh + Duration::from_millis(3_000))
        );
    }

    #[test]
    fn fetch_scheduler_ignores_old_cohort_failure_during_an_active_cooldown() {
        // Steam-path parity with fetch_core: a staggered old-cohort timeout that reports while the
        // park is still active must not advance the ladder or move the deadline.
        let servers = vec![srv("down")];
        let mut sched = FetchScheduler::new(&servers, 2);
        let t0 = Instant::now();
        sched.on_error(0, t0, FetchFailKind::Timeout, t0);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(t0 + Duration::from_millis(3_000))
        );
        let during = t0 + Duration::from_millis(1_000);
        sched.on_error(0, during, FetchFailKind::Timeout, t0);
        assert_eq!(sched.server_health(0).host_down_streak, 1);
        assert_eq!(
            sched.server_health(0).cooldown_until,
            Some(t0 + Duration::from_millis(3_000))
        );
    }

    #[test]
    fn fetch_scheduler_shares_health_across_duplicate_directory_entries() {
        // The CDN directory can list the same host twice (different vhosts / load buckets): both
        // entries must share one health row, so cooling entry 0 also parks entry 1 instead of the
        // failing hostname being retried through the duplicate.
        let servers = vec![srv("cdnA"), srv("cdnA"), srv("cdnB")];
        let mut sched = FetchScheduler::new(&servers, 2);
        assert_eq!(
            sched.health.len(),
            2,
            "health is per distinct host, not per entry"
        );
        let now = Instant::now();
        sched.on_error(0, now, FetchFailKind::Timeout, now);
        assert_eq!(
            sched.server_health(1).cooldown_until,
            sched.server_health(0).cooldown_until
        );
        assert!(!sched.eligible(0, now) && !sched.eligible(1, now));
        assert_eq!(sched.pick(now), Some(2), "the duplicated host is not retried through entry 1");
    }

    #[test]
    fn manifest_case_normalization_merges_dirs_and_dedupes_last_wins() {
        use crate::store_dl::steam::content_manifest::{ContentManifest, FileMapping};
        let file = |name: &str| FileMapping {
            filename: name.into(),
            ..Default::default()
        };
        let mut dir_entry = file("game");
        dir_entry.flags = DEPOT_FILE_FLAG_DIRECTORY;
        let mut link = file("GAME/link");
        link.linktarget = "Game/a.pk4".into();
        let mut m = ContentManifest::default();
        m.files = vec![
            file("Game/a.pk4"),  // idx 0: same key as idx 2 → dropped (last wins)
            file("game/b.pk4"),  // idx 1: dir merge → Game/b.pk4
            file("game/A.pk4"),  // idx 2: the winner, canonical spelling Game/a.pk4
            dir_entry,           // dir entries are never dropped
            link,                // symlinks are never dropped
        ];
        normalize_manifest_case_paths(&mut m);
        let names: Vec<&str> = m.files.iter().map(|f| f.filename.as_str()).collect();
        assert_eq!(
            names,
            ["Game/b.pk4", "Game/a.pk4", "Game", "Game/link"],
            "dirs merge into the first-seen spelling, case-dup keeps the LAST entry, \
             dir + symlink survive"
        );
        assert_eq!(m.files[3].linktarget, "Game/a.pk4");
    }

    #[test]
    fn fetch_scheduler_rotates_entries_that_share_a_host() {
        // Two directory entries for the same host share one health row; picks must alternate
        // between them instead of always dialling the same entry.
        let servers = vec![srv("same"), srv("same"), srv("other")];
        let mut sched = FetchScheduler::new(&servers, 4);
        let now = Instant::now();
        assert_eq!(sched.pick(now), Some(0), "first cold pick");
        assert_eq!(
            sched.pick(now),
            Some(1),
            "second cold pick rotates to the duplicate entry"
        );
        sched.on_success(0, 10_000_000, Duration::from_millis(100), now);
        assert_eq!(sched.pick(now), Some(2), "the unsampled host is still probed first");
        sched.on_success(2, 1_000_000, Duration::from_millis(100), now);
        let picks: Vec<usize> = (0..4).filter_map(|_| sched.pick(now)).collect();
        assert!(
            picks.contains(&0) && picks.contains(&1),
            "both entries get used: {picks:?}"
        );
    }

    #[test]
    fn fetch_scheduler_applies_probe_hints_but_live_samples_win() {
        use crate::store_dl::steam::cdn_probe::ProbeResult;
        let hint = |host: &str, bps: u64| ProbeResult {
            host: host.into(),
            ttfb_ms: 10,
            bytes_per_sec: bps,
        };
        let servers = vec![srv("a"), srv("b"), srv("dead")];
        let mut sched = FetchScheduler::new(&servers, 8);
        let now = Instant::now();
        // Probe: b fast, a slow, dead unreachable (no result).
        sched.apply_probe_hints(&[hint("b", 20_000_000), hint("a", 1_000_000)], &[]);
        // Every host counts as sampled: the cold-start pick must not detour to "dead".
        assert!(sched.health.iter().all(|h| h.samples > 0));
        assert_eq!(sched.pick(now), Some(1), "probe ranking seeds exploitation");
        // A big real measurement on "a" overpowers its probe hint (EWMA: 0.7·1M + 0.3·200M).
        sched.on_success(0, 200_000_000, Duration::from_secs(1), now);
        assert_eq!(sched.pick(now), Some(0), "live samples outrank hints");
        // A fresh probe update must not clobber live rankings...
        sched.apply_probe_hints(&[hint("b", 20_000_000), hint("a", 1_000_000)], &[]);
        assert_eq!(sched.pick(now), Some(0));
        // ...but a bad mark demotes even a measured host.
        sched.apply_probe_hints(&[], &["a".to_string()]);
        assert!(sched.health[0].ewma_bps < 20_000_000.0);
    }

    #[test]
    fn fetch_scheduler_flags_trickling_zombie_but_not_busy_or_healthy_hosts() {
        // New rule: held ≥1 + quiet >10s + <512 KiB in 20s. google2's SECOND escape was a single
        // parked permit, so one held permit must flag. A host whose last completion is <10s old
        // (small chunk just landed, connections warming) must NOT flag — startup false-positive.
        let servers = vec![srv("zombie"), srv("arriving"), srv("healthy"), srv("idle")];
        let mut sched = FetchScheduler::new(&servers, 8);
        let now = Instant::now();
        // zombie: sampled long ago, then silent; holds just ONE permit (the google2 escape).
        sched.on_success(0, 100_000, Duration::from_millis(100), now - ZOMBIE_WINDOW - Duration::from_secs(5));
        let _z1 = sched.host_sem(0).clone().try_acquire_owned().unwrap();
        // arriving: small completion 5 s ago (< ZOMBIE_QUIET), two permits warming → not a zombie.
        sched.on_success(1, 100_000, Duration::from_millis(100), now - Duration::from_secs(5));
        let _a1 = sched.host_sem(1).clone().try_acquire_owned().unwrap();
        let _a2 = sched.host_sem(1).clone().try_acquire_owned().unwrap();
        // healthy: 4 MiB completed just now, holding 2 permits.
        sched.on_success(2, 4 * 1024 * 1024, Duration::from_millis(500), now);
        let _h1 = sched.host_sem(2).clone().try_acquire_owned().unwrap();
        let _h2 = sched.host_sem(2).clone().try_acquire_owned().unwrap();
        // idle: holds 2 permits but never sampled → cold-start territory, not a zombie.
        let _i1 = sched.host_sem(3).clone().try_acquire_owned().unwrap();
        let _i2 = sched.host_sem(3).clone().try_acquire_owned().unwrap();

        let zombies = sched.check_zombies(now);
        assert_eq!(zombies.len(), 1);
        assert_eq!(zombies[0].0, 0, "only the silent single-permit host is a zombie");
        assert_eq!(zombies[0].1, 1, "held count reported for the log line");
        assert!(!sched.eligible(0, now), "zombie must be cooled down");
        assert!(sched.eligible(1, now) && sched.eligible(2, now) && sched.eligible(3, now));
        // After the zombie cooldown it gets a clean slate (recent cleared). Permits released →
        // nothing held → no re-flag; it must re-earn (or re-doom) itself.
        let after = now + ZOMBIE_COOLDOWN + Duration::from_secs(1);
        drop(_z1);
        drop(_a1); // everyone's samples have aged out by `after`; held=0 is what exempts them.
        drop(_a2);
        drop(_h1);
        drop(_h2);
        assert!(sched.eligible(0, after));
        assert!(sched.check_zombies(after).is_empty());
    }

    #[test]
    fn simultaneous_multi_host_quiet_is_a_blip_and_keeps_ewma() {
        // On-device signature: 3+ hosts (or half the active pool) quiet in the SAME sweep —
        // a link blip, not per-host death. Cooldown/recycle still applies, but the EWMA ranking
        // must NOT be quartered (recovery needs the known-good order immediately).
        let servers = vec![srv("q1"), srv("q2"), srv("q3"), srv("busy")];
        let mut sched = FetchScheduler::new(&servers, 8);
        let now = Instant::now();
        let old = now - ZOMBIE_WINDOW - Duration::from_secs(5);
        let mut permits = Vec::new();
        for i in 0..3 {
            sched.on_success(i, 100_000, Duration::from_millis(100), old);
            sched.health[i].ewma_bps = 10_000_000.0;
            permits.push(sched.host_sem(i).clone().try_acquire_owned().unwrap());
        }
        // busy: recently completed, holding a permit — healthy, not part of the blip.
        sched.on_success(3, 4 * 1024 * 1024, Duration::from_millis(500), now);
        permits.push(sched.host_sem(3).clone().try_acquire_owned().unwrap());

        let zombies = sched.check_zombies(now);
        assert_eq!(zombies.len(), 3, "all three quiet hosts flagged");
        for i in 0..3 {
            assert!(!sched.eligible(i, now), "blip connections are still recycled");
            assert_eq!(
                sched.health[i].ewma_bps, 10_000_000.0,
                "blip must NOT quarter the EWMA ranking"
            );
        }
        assert!(sched.eligible(3, now));
        drop(permits);

        // Contrast: a SINGLE quiet host among several active ones stays a real zombie.
        let mut sched2 = FetchScheduler::new(&servers, 8);
        sched2.on_success(0, 100_000, Duration::from_millis(100), old);
        sched2.health[0].ewma_bps = 10_000_000.0;
        let _z = sched2.host_sem(0).clone().try_acquire_owned().unwrap();
        let mut keep = Vec::new();
        for i in 1..4 {
            sched2.on_success(i, 4 * 1024 * 1024, Duration::from_millis(500), now);
            keep.push(sched2.host_sem(i).clone().try_acquire_owned().unwrap());
        }
        let zombies2 = sched2.check_zombies(now);
        assert_eq!(zombies2.len(), 1);
        assert!(
            sched2.health[0].ewma_bps < 10_000_000.0,
            "a lone zombie still eats the EWMA penalty"
        );
    }

    fn temp_dir(name: &str) -> PathBuf {
        std::env::temp_dir().join(format!(
            "blsteam_{name}_{}",
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ))
    }

    fn encrypted_stored_zip_chunk(key: &[u8; 32], payload: &[u8]) -> Vec<u8> {
        let mut zip = Vec::new();
        zip.extend_from_slice(&0x0403_4b50u32.to_le_bytes());
        zip.extend_from_slice(&20u16.to_le_bytes());
        zip.extend_from_slice(&0u16.to_le_bytes());
        zip.extend_from_slice(&0u16.to_le_bytes());
        zip.extend_from_slice(&0u16.to_le_bytes());
        zip.extend_from_slice(&0u16.to_le_bytes());
        zip.extend_from_slice(&0u32.to_le_bytes());
        zip.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        zip.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        zip.extend_from_slice(&1u16.to_le_bytes());
        zip.extend_from_slice(&0u16.to_le_bytes());
        zip.extend_from_slice(b"x");
        zip.extend_from_slice(payload);

        let iv = [6u8; AES_BLOCK_BYTES];
        let wrapped = aes256_ecb_encrypt_block(key, &iv).unwrap();
        let body = aes256_cbc_encrypt(key, &iv, &zip).unwrap();
        let mut out = wrapped.to_vec();
        out.extend_from_slice(&body);
        out
    }
}
