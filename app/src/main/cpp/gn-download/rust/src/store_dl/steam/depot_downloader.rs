use crate::store_dl::steam::cdn_client::{
    auth_status, preferred_host, probe_http_client, CdnClient, CdnManifestResult,
};
use crate::store_dl::steam::content_manifest::ContentManifest;
use crate::store_dl::steam::depot_config::DepotConfigStore;
use crate::store_dl::steam::depot_writer::{
    write_depot_sequential, CdnAuthTokenRefresher, DepotWriteOptions, DEPOT_FILE_FLAG_DIRECTORY,
};
use crate::store_dl::steam::pb::ccontentserverdirectory::CContentServerDirectoryServerInfo;
use std::fs;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

pub const MAX_MANIFEST_FETCH_ATTEMPTS: usize = 5;

/// Name of the per-install download journal directory, created next to the game files.
///
/// GameNative keeps this engine's journal in the same `.DepotDownloader/` directory the
/// JavaSteam DepotDownloader used: both record "installed manifest per depot" in the same
/// `installedManifestIDs` JSON format, and the app reads cached `<depot>_<manifest>.manifest`
/// files from this directory, so downloads resume seamlessly across the engine swap.
pub const CONFIG_DIR_NAME: &str = ".DepotDownloader";

/// `<install_dir>/.DepotDownloader`.
pub fn config_dir_path(install_dir: impl AsRef<Path>) -> PathBuf {
    install_dir.as_ref().join(CONFIG_DIR_NAME)
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct DepotSpec {
    pub depot_id: u32,
    pub manifest_id: u64,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct ResolvedDepotSpec {
    pub depot_id: u32,
    pub manifest_id: u64,
    pub depot_key: Vec<u8>,
    pub manifest_request_code: u64,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct DepotDownloadProgress {
    pub depot_id: u32,
    pub depot_done: u64,
    pub depot_total: u64,
    pub depots_done: u32,
    pub depots_total: u32,
    pub verifying: bool,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct DepotDownloadResult {
    pub success: bool,
    pub error: String,
    pub bytes_written: u64,
    pub depots_completed: u32,
    pub depots_skipped: u32,
}

impl DepotDownloadResult {
    pub fn fail(error: impl Into<String>) -> Self {
        Self {
            success: false,
            error: error.into(),
            ..Default::default()
        }
    }

    pub fn ok(bytes_written: u64, depots_completed: u32, depots_skipped: u32) -> Self {
        Self {
            success: true,
            bytes_written,
            depots_completed,
            depots_skipped,
            error: String::new(),
        }
    }
}

pub fn validate_download_inputs(
    install_dir: &str,
    depots: &[DepotSpec],
) -> Result<(), DepotDownloadResult> {
    if install_dir.is_empty() {
        return Err(DepotDownloadResult::fail("download: empty install dir"));
    }
    if depots.is_empty() {
        return Err(DepotDownloadResult::fail("download: no depots"));
    }
    Ok(())
}

/// Validates the resolved plan's inputs. An empty server list is accepted on purpose: the content
/// server directory can legitimately return no servers (poisoned DNS, no assigned cell), and
/// [`filter_usable_cdn_servers`] substitutes the built-in Asia-Pacific fallback in that case.
/// Only an empty install dir or an empty depot list makes the plan unusable.
pub fn validate_resolved_download_inputs(
    install_dir: &str,
    depots: &[ResolvedDepotSpec],
    _servers: &[CContentServerDirectoryServerInfo],
) -> Result<(), DepotDownloadResult> {
    if install_dir.is_empty() {
        return Err(DepotDownloadResult::fail("download: empty install dir"));
    }
    if depots.is_empty() {
        return Err(DepotDownloadResult::fail("download: no depots"));
    }
    Ok(())
}

pub fn filter_usable_cdn_servers(
    servers: impl IntoIterator<Item = CContentServerDirectoryServerInfo>,
) -> Vec<CContentServerDirectoryServerInfo> {
    // Steam-China-only hosts reject accounts from the global realm, so they go last.
    // They are kept rather than dropped: on a mainland network they are often the only
    // servers the directory returns, and they out-deliver the global caches (measured
    // there at 13 MB/s against 1-2 MB/s). The download marks a host bad when it 403s,
    // so trying them after the global set costs nothing when they do not apply.
    let (mut usable, china_only): (Vec<_>, Vec<_>) = servers
        .into_iter()
        .filter(|server| !server.host.is_empty())
        .partition(|server| !server.steam_china_only);
    usable.extend(china_only);
    if usable.is_empty() {
        // The directory can come back empty or entirely unusable (poisoned DNS for
        // cache*.steamcontent.com, no route to the assigned cell). A built-in set of
        // Asia-Pacific edges keeps a mainland client from dead-ending with
        // "no usable CDN server".
        return builtin_fallback_cdn_servers();
    }
    usable
}

/// Valves's Asia-Pacific SteamPipe edges plus the Perfect World partner CDNs, used when
/// the directory yields no usable server at all.
///
/// `https_support` decides the scheme: only "mandatory" selects TLS with port 443, so the
/// partner CDNs (which speak plain HTTP on port 80) are marked "unavailable".
pub fn builtin_fallback_cdn_servers() -> Vec<CContentServerDirectoryServerInfo> {
    const FALLBACK: &[(&str, &str)] = &[
        ("dist1-hkg1.steamcontent.com", "mandatory"),
        ("dist2-hkg1.steamcontent.com", "mandatory"),
        ("dist3-hkg1.steamcontent.com", "mandatory"),
        ("dist1-sgp1.steamcontent.com", "mandatory"),
        ("dist2-sgp1.steamcontent.com", "mandatory"),
        ("dist3-sgp1.steamcontent.com", "mandatory"),
        ("dl.steam.clngaa.com", "unavailable"),
        ("st.dl.eccdnx.com", "unavailable"),
        ("xz.pphimalayanrt.com", "unavailable"),
    ];
    FALLBACK
        .iter()
        .enumerate()
        .map(
            |(index, (host, https_support))| CContentServerDirectoryServerInfo {
                server_type: "CDN".to_string(),
                source_id: index as i32,
                host: (*host).to_string(),
                vhost: (*host).to_string(),
                https_support: (*https_support).to_string(),
                ..Default::default()
            },
        )
        .collect()
}

/// Deadline for the whole pre-flight pass. The shared client also bounds each HTTP exchange
/// (DNS, TCP, TLS and response headers) by this timeout.
pub const CDN_PROBE_TIMEOUT: Duration = Duration::from_secs(3);

/// One probe target: the scheme, effective host and port the downloader will actually dial.
#[derive(Clone, Debug, Eq, PartialEq, Hash)]
pub struct ProbeEndpoint {
    pub https: bool,
    pub host: String,
    pub port: u16,
}

impl ProbeEndpoint {
    /// The server's effective endpoint: `vhost` over `host`, and `https_support` deciding the
    /// scheme/port — the same rules the URL builders use for real chunk and manifest requests.
    fn from_server(server: &CContentServerDirectoryServerInfo) -> Option<Self> {
        let host = preferred_host(server)?;
        Some(Self {
            https: server.use_https(),
            host: host.to_string(),
            port: server.port(),
        })
    }

    fn url(&self) -> String {
        format!(
            "{}://{}:{}/",
            if self.https { "https" } else { "http" },
            self.host,
            self.port
        )
    }

    /// `host:port` for log lines: the effective hostname that was actually probed.
    fn label(&self) -> String {
        unreachable_host_label(&self.host, self.port)
    }
}

/// Adds the probe sample to a candidate error line: the depot writer's stall detector reports
/// zero progress, and a host that accepts the connection but starves the body looks identical
/// from there.
pub fn unreachable_host_label(host: &str, port: u16) -> String {
    format!("{host}:{port}")
}

/// Sends one bounded GET through the shared client. ANY HTTP response — 2xx, 3xx, 4xx or 5xx —
/// proves the host resolved, accepted the connection and spoke HTTP; only a transport/TLS/URL
/// error counts as unreachable. The body is never read: the response headers are the whole answer.
fn probe_endpoint(
    client: &reqwest::blocking::Client,
    endpoint: &ProbeEndpoint,
    timeout: Duration,
) -> bool {
    client
        .get(endpoint.url())
        .timeout(timeout)
        .send()
        .is_ok()
}

/// Probes every endpoint concurrently through one shared bounded client.
///
/// One detached thread per endpoint (the directory pool is ~13-20 hosts) and a result channel keep
/// each input index's answer separate, so the returned vector has exactly one boolean per endpoint
/// in input order. The coordinator waits at most `timeout` and treats anything still missing at
/// the deadline as unreachable: a request that ignores the client timeout cannot stretch the
/// pre-flight. Cancellation stops the coordinator's wait. Detached requests keep their own
/// timeout. An empty result for a nonempty pool means the shared client could not be built.
pub fn probe_reachable_endpoints(
    endpoints: &[ProbeEndpoint],
    ca_bundle_path: &str,
    timeout: Duration,
    cancel: Option<&AtomicBool>,
) -> Vec<bool> {
    if endpoints.is_empty() {
        return Vec::new();
    }
    let started = Instant::now();
    let client = match probe_http_client(ca_bundle_path, timeout) {
        Ok(client) => client,
        Err(_) => return Vec::new(),
    };
    let mut reachable = vec![false; endpoints.len()];
    let (sender, receiver) = mpsc::channel();
    let mut pending = 0usize;
    for (index, endpoint) in endpoints.iter().enumerate() {
        let client = client.clone();
        let endpoint = endpoint.clone();
        let sender = sender.clone();
        // Detached on purpose: the coordinator must not join a request that overruns the timeout.
        let spawned = thread::Builder::new()
            .name(format!("cdn-probe-{index}"))
            .spawn(move || {
                let _ = sender.send((index, probe_endpoint(&client, &endpoint, timeout)));
            });
        if spawned.is_ok() {
            pending += 1;
        }
    }
    drop(sender);
    collect_probe_results(&receiver, pending, started + timeout, &mut reachable, cancel);
    reachable
}

/// Drain probe answers until all workers reply, the deadline passes, or the download is cancelled.
/// Missing answers stay false. The caller discards the results on cancellation.
fn collect_probe_results(
    receiver: &mpsc::Receiver<(usize, bool)>,
    mut pending: usize,
    deadline: Instant,
    reachable: &mut [bool],
    cancel: Option<&AtomicBool>,
) {
    while pending > 0 {
        if cancel.is_some_and(|flag| flag.load(Ordering::Relaxed)) {
            break;
        }
        let Some(remaining) = deadline.checked_duration_since(Instant::now()) else {
            break;
        };
        // A silent worker cannot wake the channel when the caller sets the cancel flag.
        let wait = if cancel.is_some() {
            remaining.min(Duration::from_millis(50))
        } else {
            remaining
        };
        match receiver.recv_timeout(wait) {
            Ok((index, answered)) => {
                if let Some(slot) = reachable.get_mut(index) {
                    *slot = answered;
                }
                pending -= 1;
            }
            Err(mpsc::RecvTimeoutError::Timeout) => continue,
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        }
    }
}

/// Keeps servers marked reachable or exempt by the caller, preserving directory order.
///
/// A one-server pool and a pool with no reachable entries are returned unchanged. `reachable`
/// is index-aligned with `servers`, and a missing entry counts as unreachable.
pub fn filter_by_reachability(
    servers: Vec<CContentServerDirectoryServerInfo>,
    reachable: &[bool],
) -> Vec<CContentServerDirectoryServerInfo> {
    if servers.len() < 2 {
        return servers;
    }
    let kept_count = (0..servers.len())
        .filter(|index| reachable.get(*index).copied().unwrap_or(false))
        .count();
    if kept_count == 0 {
        return servers;
    }
    servers
        .into_iter()
        .enumerate()
        .filter(|(index, _)| reachable.get(*index).copied().unwrap_or(false))
        .map(|(_, server)| server)
        .collect()
}

/// Endpoints explicitly marked global by the original directory answer. Only these may bypass
/// pre-flight probing: built-in fallbacks and cache-seeded winners also default to
/// `steam_china_only = false`, but the directory has not vouched for them. Match the effective
/// endpoint so duplicate entries cannot probe or quarantine a known global endpoint either.
fn global_directory_endpoints(
    servers: &[CContentServerDirectoryServerInfo],
) -> HashSet<ProbeEndpoint> {
    servers
        .iter()
        .filter(|server| !server.host.is_empty() && !server.steam_china_only)
        .filter_map(ProbeEndpoint::from_server)
        .collect()
}

/// A cache can skip preflight when it covers the whole pool and no host is marked bad. The
/// background probe measures HTTPS on port 443, so a plain HTTP endpoint still needs checking
/// unless the directory identifies it as global and it is already exempt.
fn cdn_probe_cache_covers_pool(
    hints: &crate::store_dl::steam::cdn_probe::ProbeHints,
    pool: &[CContentServerDirectoryServerInfo],
    global_endpoints: &HashSet<ProbeEndpoint>,
) -> bool {
    let Some((_, results, bad)) = hints.take_update(0) else {
        return false;
    };
    let mut endpoints = pool.iter().filter_map(ProbeEndpoint::from_server).peekable();
    endpoints.peek().is_some()
        && endpoints.all(|endpoint| {
            (endpoint.https && endpoint.port == 443 || global_endpoints.contains(&endpoint))
                && !bad.contains(&endpoint.host)
                && results.iter().any(|result| result.host == endpoint.host)
        })
}

/// Whether the run has a depot that can actually fetch CDN bytes, i.e. whether the pre-flight probe
/// is worth its cost.
///
/// A depot already installed at the target manifest is a verify pass: its manifest is on disk and
/// the write phase only re-hashes chunks, fetching none unless a hash fails. A depot that is NOT at
/// the target manifest (install/update) or whose previous run was interrupted (the tree may hold a
/// half-written build, so it is walked in full) can fetch bytes and benefits from the probe. A run
/// that only verifies installed depots uses the normal chunk hash and repair path.
fn needs_preflight_probe<'a>(
    cfg: &DepotConfigStore,
    depots: impl IntoIterator<Item = &'a ResolvedDepotSpec>,
) -> bool {
    depots.into_iter().any(|depot| {
        !cfg.has_completed(depot.depot_id, depot.manifest_id) || cfg.interrupted(depot.depot_id)
    })
}

/// What the pre-flight probe decided for this download: the pool to use, plus the effective
/// ENDPOINTS (scheme + vhost|host + port) it removed. Callers must keep those endpoints out of
/// later pool extensions - `ProbeHints::extended_servers` re-adds cached winners from its own state.
/// Keying on the whole endpoint means an unreachable plain-HTTP entry cannot also exclude a
/// reachable HTTPS entry that happens to share the hostname.
pub struct PreflightProbe {
    pub servers: Vec<CContentServerDirectoryServerInfo>,
    pub unreachable_endpoints: Vec<ProbeEndpoint>,
}

impl PreflightProbe {
    /// The input pool unchanged, with nothing quarantined.
    fn unchanged(servers: Vec<CContentServerDirectoryServerInfo>) -> Self {
        Self {
            servers,
            unreachable_endpoints: Vec::new(),
        }
    }
}

/// Drops CDN hosts that do not answer one bounded HTTP request before the first chunk is
/// requested (Phase 2).
///
/// Without this the download starts its window on the assigned set, and on a mainland connection
/// several of those hosts accept DNS (or even the TCP handshake) and then never answer: each
/// request burns the client timeout, the adaptive window shrinks, and after `STALL_ABORT_AFTER`
/// the depot aborts. WinNative measured the same failure and fixed it with an up-front probe;
/// every reachable host gets a real request either way, so the probe only costs ~3 s per round.
///
/// Runs right before Phase 2 on purpose: manifest resolution (and a run whose depots are all
/// installed/skipped, which never reaches Phase 2) must not pay for a probe it does not need.
/// The caller additionally skips it for a pure verify pass - see [`needs_preflight_probe`] - and
/// reuses the existing `cdn_probe` cache when it covers the pool. Endpoints explicitly marked
/// global by the original directory answer are never probed or removed, even in a mixed pool;
/// China-only entries, built-in fallbacks and cache-seeded winners remain eligible for probing.
///
/// This is a LIVENESS check, not congestion control: the adaptive window and its LEDBAT
/// queueing-delay signal keep deciding how much is in flight, and the background `cdn_probe`
/// throughput probe keeps ranking hosts. A host that never answers HTTP before the first byte
/// produces no window samples, no throughput ranking and no log line, which is the gap this covers.
///
/// Keep the full pool when none of the probed endpoints responds. Exempt global endpoints have
/// no preflight result, so a mixed pool still needs a real response before dropping candidates.
/// A one-server pool or a cancelled run keeps the original list.
pub fn quarantine_unreachable_cdn_hosts(
    servers: Vec<CContentServerDirectoryServerInfo>,
    global_endpoints: &HashSet<ProbeEndpoint>,
    ca_bundle_path: &str,
    cancel: Option<&AtomicBool>,
    log: Option<crate::store_dl::steam::depot_writer::DepotLogCallback<'_>>,
) -> PreflightProbe {
    quarantine_unreachable_cdn_hosts_with_probe(
        servers,
        global_endpoints,
        cancel,
        log,
        |endpoints| probe_reachable_endpoints(endpoints, ca_bundle_path, CDN_PROBE_TIMEOUT, cancel),
    )
}

fn quarantine_unreachable_cdn_hosts_with_probe(
    servers: Vec<CContentServerDirectoryServerInfo>,
    global_endpoints: &HashSet<ProbeEndpoint>,
    cancel: Option<&AtomicBool>,
    log: Option<crate::store_dl::steam::depot_writer::DepotLogCallback<'_>>,
    probe: impl FnOnce(&[ProbeEndpoint]) -> Vec<bool>,
) -> PreflightProbe {
    if servers.len() < 2 {
        return PreflightProbe::unchanged(servers);
    }
    if cancel.is_some_and(|cancel| cancel.load(Ordering::Relaxed)) {
        return PreflightProbe::unchanged(servers);
    }
    let endpoints: Vec<Option<ProbeEndpoint>> =
        servers.iter().map(ProbeEndpoint::from_server).collect();
    // The same effective endpoint can appear under several directory entries (duplicate host
    // entries with different metadata). Probe each endpoint ONCE and fan the answer back out to
    // every entry: probing duplicates separately could split them on a flaky probe and exclude a
    // host that did answer, and it also costs a thread per duplicate.
    let mut probe_targets: Vec<ProbeEndpoint> = Vec::new();
    let mut target_index: HashMap<ProbeEndpoint, usize> = HashMap::new();
    let mut server_target: Vec<Option<usize>> = vec![None; servers.len()];
    for (index, endpoint) in endpoints.iter().enumerate() {
        let Some(endpoint) = endpoint else {
            continue;
        };
        if global_endpoints.contains(endpoint) {
            continue;
        }
        let target = *target_index.entry(endpoint.clone()).or_insert_with(|| {
            probe_targets.push(endpoint.clone());
            probe_targets.len() - 1
        });
        server_target[index] = Some(target);
    }
    if probe_targets.is_empty() {
        return PreflightProbe::unchanged(servers);
    }
    let reachable = probe(&probe_targets);
    if reachable.len() != probe_targets.len() {
        if let Some(log) = log {
            log("cdn-probe: probe client unavailable, keeping the full pool");
        }
        return PreflightProbe::unchanged(servers);
    }
    if cancel.is_some_and(|cancel| cancel.load(Ordering::Relaxed)) {
        return PreflightProbe::unchanged(servers);
    }
    if !reachable.contains(&true) {
        if let Some(log) = log {
            log(&format!(
                "cdn-probe: none of {} probed endpoints answered in {}s, keeping the full pool",
                probe_targets.len(),
                CDN_PROBE_TIMEOUT.as_secs()
            ));
        }
        return PreflightProbe::unchanged(servers);
    }
    // Fan the per-endpoint answers back out onto the original server indices. Known global
    // endpoints always stay in the pool and out of the quarantine set, regardless of other probes.
    // Entries without a hostname still have no reachable endpoint.
    let reachable_by_server: Vec<bool> = server_target
        .iter()
        .zip(&endpoints)
        .map(|(target, endpoint)| {
            endpoint
                .as_ref()
                .is_some_and(|endpoint| global_endpoints.contains(endpoint))
                || target
                    .and_then(|index| reachable.get(index).copied())
                    .unwrap_or(false)
        })
        .collect();
    let total = servers.len();
    let kept = filter_by_reachability(servers, &reachable_by_server);
    let unreachable_endpoints = unreachable_endpoint_set(
        &endpoints,
        &reachable_by_server,
        kept.len(),
        total,
    );
    if let Some(log) = log {
        if !unreachable_endpoints.is_empty() {
            let labels: Vec<_> = unreachable_endpoints.iter().map(ProbeEndpoint::label).collect();
            log(&format!(
                "cdn-probe: {} of {} probed endpoints unreachable ({}), quarantined for this download",
                labels.len(),
                probe_targets.len(),
                labels.join(", ")
            ));
        }
    }
    PreflightProbe {
        servers: kept,
        unreachable_endpoints,
    }
}

/// The effective endpoints to keep out of later pool extensions.
///
/// Empty when the probe did not actually filter (nothing answered, so the full pool was kept):
/// later extensions must not be narrowed in that case either. Duplicate directory entries for one
/// endpoint collapse to a single entry, and an unreachable HTTP endpoint does not exclude a
/// reachable HTTPS entry on the same hostname.
fn unreachable_endpoint_set(
    endpoints: &[Option<ProbeEndpoint>],
    reachable_by_server: &[bool],
    kept_len: usize,
    total: usize,
) -> Vec<ProbeEndpoint> {
    if kept_len == total {
        return Vec::new();
    }
    let mut seen: HashSet<ProbeEndpoint> = HashSet::new();
    let mut out = Vec::new();
    for (endpoint, reachable) in endpoints.iter().zip(reachable_by_server.iter()) {
        if let Some(endpoint) = endpoint {
            if !*reachable && seen.insert(endpoint.clone()) {
                out.push(endpoint.clone());
            }
        }
    }
    out
}

/// Drop servers whose effective ENDPOINT did not answer the pre-flight probe.
///
/// `ProbeHints` keeps cached winners in its own state and `extended_servers` re-adds them at every
/// depot boundary; without this filter a quarantined cached winner would come back for later
/// depots and could receive chunks again. Matching on the whole endpoint (not just the hostname)
/// keeps an unreachable plain-HTTP entry from excluding a reachable HTTPS entry on the same host.
fn without_unreachable_endpoints(
    servers: Vec<CContentServerDirectoryServerInfo>,
    unreachable_endpoints: &HashSet<ProbeEndpoint>,
) -> Vec<CContentServerDirectoryServerInfo> {
    if unreachable_endpoints.is_empty() {
        return servers;
    }
    servers
        .into_iter()
        .filter(|server| {
            ProbeEndpoint::from_server(server)
                .is_none_or(|endpoint| !unreachable_endpoints.contains(&endpoint))
        })
        .collect()
}

/// Region preference for the CDN pool: Valve's own SteamPipe caches are named
/// `cache<N>-<dc>.steamcontent.com`, so servers whose host (or vhost) carries `-<dc>.` are moved to
/// the front, keeping the directory's order inside each group. Manifest fetches start at index 0
/// and chunk workers bias their rotation by index, so this steers most traffic to the chosen
/// datacenter while every other server stays available for rotation and retries. An empty `dc`
/// (Auto without a remembered winner) or no matching host leaves the order unchanged.
pub fn prefer_cdn_servers_for_dc(
    servers: Vec<CContentServerDirectoryServerInfo>,
    dc: &str,
) -> Vec<CContentServerDirectoryServerInfo> {
    let dc = dc.trim().to_ascii_lowercase();
    if dc.is_empty() {
        return servers;
    }
    let needle = format!("-{dc}.");
    let matches = |server: &CContentServerDirectoryServerInfo| {
        server.host.to_ascii_lowercase().contains(&needle)
            || server.vhost.to_ascii_lowercase().contains(&needle)
    };
    let (preferred, rest): (Vec<_>, Vec<_>) = servers.into_iter().partition(matches);
    if preferred.is_empty() {
        return rest;
    }
    preferred.into_iter().chain(rest).collect()
}

pub fn manifest_retry_server_indices(server_count: usize, attempts: usize) -> Vec<usize> {
    if server_count == 0 {
        return Vec::new();
    }
    (0..attempts)
        .map(|attempt| attempt % server_count)
        .collect()
}

pub fn retry_backoff_millis(attempt: u32) -> u64 {
    if attempt == 0 {
        0
    } else {
        (300u64 << (attempt - 1)).min(4000)
    }
}

/// What a manifest 401/403 should try next.
///
/// Order is the point: a manifest request carries the request code, so a bad code — missing,
/// expired, or issued for the wrong app — reads as "this host rejected auth". So the code is
/// refreshed ONCE per fetch before any host is written off, then a host token is requested once per
/// host, and only after both does the host count as rejecting auth. Keeping this rule out of the
/// fetch loop is what makes it testable: the loop cannot run without HTTP and a real CDN.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ManifestAuthStep {
    RefreshCode,
    RefreshToken,
    RejectHost,
}

pub fn manifest_auth_step(code_refreshed: bool, host_token_requested: bool) -> ManifestAuthStep {
    if !code_refreshed {
        ManifestAuthStep::RefreshCode
    } else if !host_token_requested {
        ManifestAuthStep::RefreshToken
    } else {
        ManifestAuthStep::RejectHost
    }
}

/// A refreshed request code is only worth a retry when it is present and actually different.
pub fn refreshed_request_code(current: u64, fresh: Option<u64>) -> Option<u64> {
    fresh.filter(|code| *code != 0 && *code != current)
}

#[allow(clippy::too_many_arguments)]
pub fn fetch_manifest_with_retry(
    cdn: &CdnClient,
    servers: &[CContentServerDirectoryServerInfo],
    depot_id: u32,
    manifest_id: u64,
    request_code: u64,
    cdn_auth_token: &str,
    timeout: Duration,
    cancel: Option<&AtomicBool>,
    auth_refresher: Option<&CdnAuthTokenRefresher>,
    code_refresher: Option<ManifestCodeRefresher>,
) -> CdnManifestResult {
    if servers.is_empty() {
        return CdnManifestResult {
            error: "download: no CDN servers available".to_string(),
            ..Default::default()
        };
    }
    // JavaSteam `DepotDownloader` parity: a 404 is permanent; a 401/403 gets ONE same-host
    // retry with a freshly requested CDN auth token (fatal only when EVERY host rejects
    // auth); 5xx/network faults keep rotating hosts so a CDN-side outage does not fail
    // the depot — bounded by MAX_MANIFEST_FETCH_ATTEMPTS tries per server (not infinite),
    // refreshing the manifest request code after each full fault pass (it may have expired).
    let mut request_code = request_code;
    let mut last = CdnManifestResult::default();
    let mut tokens: HashMap<usize, String> = HashMap::new();
    let mut auth_failed: HashSet<usize> = HashSet::new();
    let mut per_server = vec![0usize; servers.len()];
    let mut retry_server: Option<usize> = None;
    let mut rotation = 0usize;
    let mut faults = 0u32;
    // One request-code refresh per call, before any host is written off for "auth".
    let mut code_refreshed = false;
    loop {
        if cancel.is_some_and(|c| c.load(Ordering::Relaxed)) {
            last.error = "cancelled".to_string();
            return last;
        }
        let server_idx = match retry_server.take() {
            Some(idx) => idx,
            None => {
                let Some(idx) = (0..servers.len())
                    .map(|k| (rotation + k) % servers.len())
                    .find(|&i| per_server[i] < MAX_MANIFEST_FETCH_ATTEMPTS)
                else {
                    return last; // every server exhausted its attempts
                };
                per_server[idx] += 1;
                rotation += 1;
                idx
            }
        };
        if faults > 0 && retry_server.is_none() {
            thread::sleep(Duration::from_millis(retry_backoff_millis(faults.min(5))));
        }
        let token = tokens
            .get(&server_idx)
            .map(String::as_str)
            .unwrap_or(cdn_auth_token);
        last = cdn.fetch_manifest(
            &servers[server_idx],
            depot_id,
            manifest_id,
            request_code,
            token,
            timeout,
        );
        if last.ok() {
            return last;
        }
        let status = last.http_status;
        if status == 404 {
            return last; // permanent: the manifest is not on this CDN, rotating won't help
        }
        if auth_status(status) {
            let mut recovered = false;
            // Code first, then a host token, then give up on this host — see `manifest_auth_step`.
            // `code_refreshed` is set BEFORE the refresher runs, so one fetch spends at most one
            // code attempt whatever the refresher returns; the token is still tried in the same
            // pass when the code could not be improved.
            loop {
                match manifest_auth_step(code_refreshed, tokens.contains_key(&server_idx)) {
                    ManifestAuthStep::RefreshCode => {
                        code_refreshed = true;
                        match code_refresher
                            .and_then(|refresh| refresh(depot_id, manifest_id))
                            .and_then(|fresh| refreshed_request_code(request_code, Some(fresh)))
                        {
                            Some(fresh) => {
                                request_code = fresh;
                                recovered = true;
                                break;
                            }
                            None => continue,
                        }
                    }
                    ManifestAuthStep::RefreshToken => {
                        if let Some(fresh) = auth_refresher
                            .and_then(|refresh| refresh(depot_id, &servers[server_idx].host))
                        {
                            tokens.insert(server_idx, fresh);
                            recovered = true;
                        }
                        break;
                    }
                    ManifestAuthStep::RejectHost => break,
                }
            }
            if recovered {
                continue; // immediate same-host retry with whatever was refreshed
            }
            auth_failed.insert(server_idx);
            if auth_failed.len() == servers.len() {
                return last; // every host rejects auth: fatal (JavaSteam aborts here too)
            }
        } else {
            faults += 1;
            if faults as usize % servers.len() == 0 {
                // Full fault pass done: the request code may have expired mid-outage.
                if let Some(fresh) = code_refresher
                    .and_then(|refresh| refresh(depot_id, manifest_id))
                    .filter(|fresh| *fresh != request_code)
                {
                    request_code = fresh;
                }
            }
        }
    }
}

/// Whether a depot still needs work, or is already at the requested build.
///
/// INSTALL asks for the build the app records as installed, so `completed/` already holding that gid
/// means there is nothing to do; UPDATE and VERIFY pass `fresh` and always walk, because the engine
/// cannot tell "unchanged" from "same gid, different content" without the manifest diff and the
/// per-chunk re-hash that follow.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DepotResumeDecision {
    SkipInstalled,
    Download,
}

pub fn decide_depot_resume(
    fresh: bool,
    cfg: &DepotConfigStore,
    spec: DepotSpec,
) -> DepotResumeDecision {
    if !fresh && cfg.is_installed(spec.depot_id, spec.manifest_id) {
        DepotResumeDecision::SkipInstalled
    } else {
        DepotResumeDecision::Download
    }
}

pub fn map_write_progress(
    depot_id: u32,
    depots_done: u32,
    depots_total: u32,
    done: u64,
    total: u64,
    verifying: bool,
) -> DepotDownloadProgress {
    DepotDownloadProgress {
        depot_id,
        depot_done: done,
        depot_total: total,
        depots_done,
        depots_total,
        verifying,
    }
}

pub type DepotProgressCallback<'a> = &'a (dyn Fn(&DepotDownloadProgress) + Sync);

/// Returns a fresh manifest request code for (depot_id, manifest_id); Steam rotates codes ~every 5 min.
pub type ManifestCodeRefresher<'a> = &'a (dyn Fn(u32, u64) -> Option<u64> + Sync);

pub fn download_resolved_depots(
    install_dir: &str,
    depots: &[ResolvedDepotSpec],
    servers: &[CContentServerDirectoryServerInfo],
    ca_bundle_path: &str,
    fresh: bool,
    max_workers: u32,
    max_process_workers: u32,
) -> DepotDownloadResult {
    download_resolved_depots_with_cancel_progress(
        install_dir,
        depots,
        servers,
        ca_bundle_path,
        fresh,
        &[],
        max_workers,
        max_process_workers,
        None,
        None,
        None,
        None,
        None,
        None,
    )
}

#[allow(clippy::too_many_arguments)]
pub fn download_resolved_depots_with_cancel(
    install_dir: &str,
    depots: &[ResolvedDepotSpec],
    servers: &[CContentServerDirectoryServerInfo],
    ca_bundle_path: &str,
    fresh: bool,
    max_workers: u32,
    max_process_workers: u32,
    cancel: Option<&AtomicBool>,
) -> DepotDownloadResult {
    download_resolved_depots_with_cancel_progress(
        install_dir,
        depots,
        servers,
        ca_bundle_path,
        fresh,
        &[],
        max_workers,
        max_process_workers,
        cancel,
        None,
        None,
        None,
        None,
        None,
    )
}

#[allow(clippy::too_many_arguments)]
pub fn download_resolved_depots_with_cancel_progress(
    install_dir: &str,
    depots: &[ResolvedDepotSpec],
    servers: &[CContentServerDirectoryServerInfo],
    ca_bundle_path: &str,
    fresh: bool,
    untrusted_paths: &[String],
    max_workers: u32,
    max_process_workers: u32,
    cancel: Option<&AtomicBool>,
    on_progress: Option<DepotProgressCallback<'_>>,
    code_refresher: Option<ManifestCodeRefresher<'_>>,
    auth_token_refresher: Option<&CdnAuthTokenRefresher>,
    log: Option<crate::store_dl::steam::depot_writer::DepotLogCallback<'_>>,
    verify_status: Option<crate::store_dl::steam::depot_writer::DepotStatusCallback<'_>>,
) -> DepotDownloadResult {
    if let Err(error) = validate_resolved_download_inputs(install_dir, depots, servers) {
        return error;
    }
    let global_endpoints = global_directory_endpoints(servers);
    let usable_servers = filter_usable_cdn_servers(servers.iter().cloned());
    if usable_servers.is_empty() {
        return DepotDownloadResult::fail("download: no usable CDN server");
    }

    if let Err(error) = fs::create_dir_all(install_dir) {
        return DepotDownloadResult::fail(format!("download: mkdir install dir: {error}"));
    }
    let config_dir = config_dir_path(install_dir);
    if let Err(error) = fs::create_dir_all(&config_dir) {
        return DepotDownloadResult::fail(format!("download: mkdir config dir: {error}"));
    }

    // The installed record (`completed/` filenames) is read here and only ever changed by
    // `finish_depot` after a depot's writes succeeded — nothing else in the run touches it, so the
    // delta and the sweep below diff against the build the tree really is. `fresh` used to forget
    // these depots up front, which silently disabled both of them.
    let mut cfg = DepotConfigStore::load(&config_dir);

    let cdn = CdnClient::new(ca_bundle_path);
    let mut result = DepotDownloadResult {
        success: true,
        ..Default::default()
    };

    let depots_total = depots.len() as u32;
    let mut depots_done = 0u32;

    // ── Phase 1: resolve ALL depot manifests before a single chunk is downloaded (the "20/20"
    // point). Only after every depot's metadata is in hand does any file content get scheduled.
    let mut resolved: Vec<(&ResolvedDepotSpec, ContentManifest)> = Vec::new();
    for depot in depots {
        if cancel.is_some_and(|cancel| cancel.load(Ordering::Relaxed)) {
            return DepotDownloadResult::fail("cancelled");
        }
        let spec = DepotSpec {
            depot_id: depot.depot_id,
            manifest_id: depot.manifest_id,
        };
        if decide_depot_resume(fresh, &cfg, spec) == DepotResumeDecision::SkipInstalled
        {
            result.depots_skipped += 1;
            depots_done += 1;
            continue;
        }
        if depot.depot_key.len() != 32 {
            return DepotDownloadResult::fail(format!(
                "download: depot key unavailable for depot {}",
                depot.depot_id
            ));
        }

        let target_path = cfg.target_manifest_path(depot.depot_id, depot.manifest_id);
        // A manifest is usable only when it parses AND its metadata matches the depot/gid it is filed
        // under; anything else is a fetch, never a diff base (a wrong manifest would produce a wrong
        // delta, a wrong sweep and a wrong verify).
        let usable = |path: &Path| -> Option<(Vec<u8>, ContentManifest)> {
            read_cached_manifest(path).and_then(|raw| {
                let parsed = ContentManifest::parse(&raw)?;
                (parsed.metadata.depot_id == depot.depot_id
                    && parsed.metadata.gid_manifest == depot.manifest_id)
                    .then_some((raw, parsed))
            })
        };
        // `target/` holds THIS press's manifests and nothing else: whatever an earlier press left for
        // this depot is dropped, so a resume re-reads what the CDN serves now instead of finishing a
        // build that may have been superseded while the download sat paused.
        let _ = cfg.drop_stale_targets(depot.depot_id);
        // A depot asking for the build `completed/` already records (VERIFY pins to the installed gid)
        // needs no fetch and no manifest request code — the manifest is on disk, so a verify works
        // with no network at all.
        let installed_now = cfg.has_completed(depot.depot_id, depot.manifest_id);
        let local = installed_now
            .then(|| cfg.completed_manifest_path(depot.depot_id, depot.manifest_id))
            .and_then(|path| usable(&path));
        let (_, mut manifest) = match local {
            Some(pair) => pair,
            None => {
                if cancel.is_some_and(|cancel| cancel.load(Ordering::Relaxed)) {
                    return DepotDownloadResult::fail("cancelled");
                }
                // Prefer a code obtained now; the pre-resolved one may have expired.
                let refreshed_code = code_refresher
                    .and_then(|refresh| refresh(depot.depot_id, depot.manifest_id));
                let request_code = refreshed_code.unwrap_or(depot.manifest_request_code);
                // Status-aware retry (JavaSteam parity): 404 permanent, 401/403 retried
                // once per host with a fresh CDN auth token, 5xx/network rotated across
                // hosts with the request code refreshed after each full fault pass.
                let fetched = fetch_manifest_with_retry(
                    &cdn,
                    &usable_servers,
                    depot.depot_id,
                    depot.manifest_id,
                    request_code,
                    "",
                    CdnClient::default_timeout(),
                    cancel,
                    auth_token_refresher,
                    code_refresher,
                );
                if !fetched.ok() {
                    return DepotDownloadResult::fail(format!(
                        "download: manifest fetch failed for depot {}: {}",
                        depot.depot_id, fetched.error
                    ));
                }
                let Some(parsed) = ContentManifest::parse(&fetched.raw_manifest) else {
                    return DepotDownloadResult::fail(format!(
                        "download: manifest parse failed for depot {}",
                        depot.depot_id
                    ));
                };
                if parsed.metadata.depot_id != depot.depot_id
                    || parsed.metadata.gid_manifest != depot.manifest_id
                {
                    return DepotDownloadResult::fail(format!(
                        "download: manifest metadata mismatch for depot {}: served depot {} gid {}",
                        depot.depot_id, parsed.metadata.depot_id, parsed.metadata.gid_manifest
                    ));
                }
                let _ = write_manifest_cache(&target_path, &fetched.raw_manifest);
                (fetched.raw_manifest, parsed)
            }
        };

        if !manifest.decrypt_filenames(&depot.depot_key) {
            return DepotDownloadResult::fail(format!(
                "download: filename decryption failed for depot {}",
                depot.depot_id
            ));
        }
        crate::store_dl::steam::depot_writer::normalize_manifest_case_paths(&mut manifest);
        resolved.push((depot, manifest));
    }

    // Depots of one install can disagree about a path's TYPE (see the function). Decide that here,
    // before anything else consumes the manifests: the probe sample, the sweep's ownership set and
    // every write plan below must all see the same file set. Depots the resume check skipped are
    // part of the decision too — their files are already on disk, and a run must never unlink a
    // file an installed depot owns (its manifest is the record of what that depot put there).
    let installed: Vec<(u32, ContentManifest)> = installed_manifest_paths(&cfg, &log);
    drop_paths_shadowed_by_files(&mut resolved, &installed, log);

    // ── CDN probe: rank the ASSIGNED servers and promote predicted foreign caches that
    // measurably beat the assigned-set median. The on-disk cache seeds the ranking (and any
    // cached winners) synchronously so even the first chunks follow the last known order, and
    // the download starts IMMEDIATELY on the assigned servers. The fresh probe runs in the
    // background but is only spawned on the FIRST downloaded byte (below) — never during
    // preparation or the verify sweep, so it can't race or delay the start (its results are
    // congestion-guarded — a probe that raced saturated download traffic is discarded, not
    // cached/published). The pool grows at depot boundaries only (extended_servers below):
    // an in-flight depot's futures borrow a fixed server slice.
    let probe_hints = crate::store_dl::steam::cdn_probe::seed_from_cache(install_dir, &usable_servers);
    let probe_manifests: Vec<&ContentManifest> = resolved.iter().map(|(_, m)| m).collect();
    // Sampled BEFORE the depot loop so `resolved` can move into the loop (owned String).
    let probe_url_path = crate::store_dl::steam::cdn_probe::sample_url_for_probe(&probe_manifests);
    drop(probe_manifests);
    let probe_spawned = AtomicBool::new(false);

    // Depots share one install dir, so a path this depot's update drops may still belong to
    // another depot: every path ANY depot of this run installs is off-limits to the sweep below.
    let mut protected: HashSet<String> = HashSet::new();
    let mut resolved_ids: HashSet<u32> = HashSet::new();
    for (depot, manifest) in &resolved {
        resolved_ids.insert(depot.depot_id);
        for file in &manifest.files {
            protected.insert(crate::store_dl::steam::depot_writer::folded_entry_key(&file.filename));
        }
    }
    // A depot `completed/` records but this run does not resolve cannot be enumerated — its
    // manifest's filenames need a depot key this layer does not hold — so a removed path cannot be
    // proven unowned. Skip the sweep for the whole run rather than risk deleting another depot's
    // file; it runs again on the next update that resolves everything.
    let unenumerable_installed: Vec<u32> = cfg
        .installed_depots()
        .into_iter()
        .map(|(id, _)| id)
        .filter(|id| !resolved_ids.contains(id))
        .collect();
    if !unenumerable_installed.is_empty() {
        if let Some(log) = log {
            log(&format!(
                "depot-prune disabled: {} installed depot(s) not part of this run ({:?}) \
cannot be enumerated for ownership",
                unenumerable_installed.len(),
                unenumerable_installed
            ));
        }
    }

    // ── Pre-flight CDN probe, deferred until metadata is resolved and gated on install/update or
    // interrupted work. A verify at the installed manifest uses the writer's normal chunk-hash
    // and repair path, without a separate filesystem scan to predict repair work. Only original
    // directory entries explicitly marked global bypass probing; China-only entries, built-in
    // fallbacks and cache-seeded winners are checked unless the existing `cdn_probe` cache covers
    // the pool. This is the last point before Phase 2 can ask the CDN for bytes.
    // The existing cdn_probe cache is seeded from REAL chunk-download probes (TTFB + throughput)
    // within its 6 h TTL, so a cache that covers the whole pool already proves HTTP reachability for
    // it: reuse that signal instead of paying for a second network pre-flight. Coverage must be
    // complete though - the cache holds only the probes that succeeded, so an untested or dead host
    // must not slip through - and a cache invalidated by `mark_bad` fails the check, which is exactly
    // when the reachability pass below is worth running again.
    let probe_cache_covers_pool =
        cdn_probe_cache_covers_pool(&probe_hints, &usable_servers, &global_endpoints);
    let needs_probe = !probe_cache_covers_pool
        && needs_preflight_probe(&cfg, resolved.iter().map(|(depot, _)| *depot));
    // Effective endpoints the probe removed: the per-depot pool extension below re-adds cached
    // winners from `ProbeHints`, so it must be filtered by this set.
    let mut unreachable_endpoints: HashSet<ProbeEndpoint> = HashSet::new();
    let usable_servers = if needs_probe {
        // Include the cache-seeded promoted hosts in the reachability check too: the depot loop
        // appends them via `probe_hints.extended_servers`, and a cached winner that is unreachable
        // would otherwise skip the pre-flight and receive chunks.
        let seeded = probe_hints.extended_servers(&usable_servers);
        let probe = quarantine_unreachable_cdn_hosts(
            seeded,
            &global_endpoints,
            ca_bundle_path,
            cancel,
            log,
        );
        unreachable_endpoints.extend(probe.unreachable_endpoints);
        probe.servers
    } else {
        usable_servers
    };

    // ── Phase 2: all metadata resolved — download the depots in order.
    for (depot, manifest) in resolved {
        if cancel.is_some_and(|cancel| cancel.load(Ordering::Relaxed)) {
            return DepotDownloadResult::fail("cancelled");
        }
        let depot_id = depot.depot_id;
        // The build this depot is at: the gid in `completed/`'s filename is the record, and only a
        // promotion ever rewrites it — so unlike the old pointer file it cannot be blanked by the run
        // that is about to read it. This is what the delta and the sweep diff against.
        let previous_manifest_id = cfg.installed_manifest(depot_id);
        // Read the interrupted flag BEFORE marking this run, or we would read our own marker.
        let interrupted = cfg.interrupted(depot_id);
        if !cfg.begin_depot(depot.depot_id, depot.manifest_id) {
            return DepotDownloadResult::fail(format!(
                "download: depot store begin failed for depot {}",
                depot.depot_id
            ));
        }

        // No usable previous build: nothing is installed here yet, the requested build IS the
        // installed one (a verify), or a previous run for this depot was interrupted — in which case
        // the tree may hold part of a build that is neither the completed nor the requested one, and
        // a file that run half-rewrote could look unchanged to the delta. Walk those in full.
        let previous = if previous_manifest_id == 0
            || previous_manifest_id == depot.manifest_id
            || interrupted
        {
            if interrupted {
                if let Some(log) = log {
                    log(&format!(
                        "depot-delta depot={depot_id} skipped: a previous run for this depot was \
interrupted — full walk"
                    ));
                }
            }
            None
        } else {
            load_cached_manifest(&cfg, depot_id, previous_manifest_id, &depot.depot_key)
        };
        // Files this run must NOT touch: the previous build's manifest proves their bytes already
        // match — minus the ones the app patched (see `trusted_files`).
        let trusted = trusted_files(previous.as_ref(), &manifest, untrusted_paths);
        let trusted_chunks = trusted_chunks(previous.as_ref(), &manifest, untrusted_paths, &trusted);
        // Only a run with patched files can lose a trusted file, and only then is it worth diffing
        // again just to report how many (the diff itself is the expensive part of this block).
        if !untrusted_paths.is_empty() {
            if let (Some(log), Some(previous)) = (log, previous.as_ref()) {
                let unchanged = crate::store_dl::steam::depot_writer::unchanged_files(
                    previous, &manifest,
                );
                if unchanged.len() > trusted.len() {
                    log(&format!(
                        "depot-delta depot={depot_id} patched={} of {} unchanged files \
revalidated (DRM backup present)",
                        unchanged.len() - trusted.len(),
                        unchanged.len()
                    ));
                }
            }
        }
        // Depots share one install dir, so a path this depot dropped may still belong to another
        // depot: `protected` (built before the loop from the manifests of this run) holds every path
        // any of them installs, and the sweep skips those. A depot recorded as installed that this
        // run does NOT resolve cannot be added to that set — its cached manifest's filenames need a
        // depot key this layer does not hold — so `unenumerable_installed` disables the sweep
        // entirely for the run instead (see the guard below and its log line).

        match previous.as_ref() {
            Some(p) => {
                if let Some(log) = log {
                    log(&format!(
                        "depot-delta depot={depot_id} unchanged={}/{} changed={} removed={} \
chunks_trusted={}",
                        trusted.len(),
                        manifest.files.len(),
                        manifest.files.len() - trusted.len(),
                        crate::store_dl::steam::depot_writer::removed_files(p, &manifest).len(),
                        trusted_chunks.len(),
                    ));
                }
            }
            None => {
                // No usable previous manifest: either the requested manifest IS the installed one
                // (a verify, or an update the Kotlin side could not prove is up to date) or the
                // cache/config is missing. Either way this depot is walked in full — say so, the
                // log is otherwise indistinguishable from a silent full re-hash.
                if let Some(log) = log {
                    if previous_manifest_id == depot.manifest_id {
                        log(&format!(
                            "depot-delta depot={depot_id} no delta: manifest {} is already the installed one — full walk",
                            depot.manifest_id
                        ));
                    }
                }
            }
        }
        let chunk_progress = |done: u64, total: u64, verifying: bool| {
            // First real (non-verify) byte = the download has genuinely started: NOW spawn
            // the background CDN probe. An all-verified run never spawns it (nothing to
            // optimize); a cancelled start never probes either.
            if !verifying && !probe_spawned.swap(true, Ordering::Relaxed) {
                crate::store_dl::steam::cdn_probe::spawn_background_probe(
                    &probe_hints,
                    install_dir,
                    ca_bundle_path,
                    &usable_servers,
                    &probe_url_path,
                );
            }
            if let Some(on_progress) = on_progress {
                let progress = map_write_progress(
                    depot_id,
                    depots_done,
                    depots_total,
                    done,
                    total,
                    verifying,
                );
                on_progress(&progress);
            }
        };
        let chunk_progress: crate::store_dl::steam::depot_writer::DepotChunkProgressCallback =
            &chunk_progress;
        // Promote median-beating foreign caches the probe has found so far (cache-seeded on
        // depot 1, live-probe winners from depot 2 onward). Assigned servers always come first;
        // promoted hosts are seeded/ranked/demoted by the same scheduler paths as assigned ones.
        let depot_servers = without_unreachable_endpoints(
            probe_hints.extended_servers(&usable_servers),
            &unreachable_endpoints,
        );
        if depot_servers.len() != usable_servers.len() {
            if let Some(log) = log {
                log(&format!(
                    "cdn-probe: depot {depot_id} pool extended to {} servers",
                    depot_servers.len()
                ));
            }
        }
        let write_result = write_depot_sequential(
            &manifest,
            &depot.depot_key,
            &cdn,
            &depot_servers,
            install_dir,
            DepotWriteOptions {
                max_workers,
                max_process_workers,
                cancel,
                on_progress: Some(chunk_progress),
                log,
                status: verify_status,
                auth_token_refresher,
                probe_hints: Some(probe_hints.clone()),
                // Update delta: these files already match the manifest, so no jobs, no re-hash,
                // no finalize. Empty for a fresh install / verify / when the previous manifest is
                // unknown, which leaves the classic full-walk behaviour.
                trusted_files: Some(&trusted),
                trusted_chunks: Some(&trusted_chunks),
                ..Default::default()
            },
        );
        if !write_result.ok() {
            // The in-flight marker stays: that is what tells the next run this depot's tree may not
            // be any single build, and it is cleared only by a successful promotion.
            return DepotDownloadResult::fail(format!(
                "download: depot {} write failed: {}",
                depot.depot_id, write_result.error
            ));
        }

        // ── Removed content: files the PREVIOUS manifest listed that this one does not. Steam's
        // client prunes this set as part of an update; we do it only AFTER the depot's writes
        // succeeded, so a failed or cancelled run never destroys data. The previous manifest is
        // taken from the local cache (written when it was downloaded) — no extra network round
        // trip, and when it is not cached the sweep is skipped with a log line rather than failing.
        match previous.as_ref().filter(|_| unenumerable_installed.is_empty()) {
            Some(previous) => {
                let removed = crate::store_dl::steam::depot_writer::removed_files(previous, &manifest);
                // Directories this build still declares: the sweep may empty them but must not
                // remove them (see `prune_removed_files`).
                let retained_dirs: HashSet<String> = manifest
                    .files
                    .iter()
                    .filter(|file| (file.flags & DEPOT_FILE_FLAG_DIRECTORY) != 0)
                    .map(|file| crate::store_dl::steam::depot_writer::folded_entry_key(&file.filename))
                    .collect();
                let stats = crate::store_dl::steam::depot_writer::prune_removed_files(
                    install_dir, &removed, &protected, &retained_dirs, log,
                );
                if let Some(log) = log {
                    log(&stats.line(depot_id));
                }
            }
            None => {
                if let Some(log) = log {
                    if previous_manifest_id != 0 && previous_manifest_id != depot.manifest_id {
                        log(&format!(
                            "depot-prune depot={depot_id} skipped: previous manifest \
{previous_manifest_id} not usable from the local cache"
                        ));
                    }
                }
            }
        }

        // This depot's writes succeeded, so the target manifest becomes the installed record —
        // `completed/<depot>_<gid>.manifest`, which is also what the next run diffs against and what
        // VERIFY reads. Anything the manifest promised is on disk now; before this point it is not.
        if !cfg.finish_depot(depot.depot_id, depot.manifest_id) {
            return DepotDownloadResult::fail(format!(
                "download: depot store finish failed for depot {}",
                depot.depot_id
            ));
        }
        if let Some(log) = log {
            log(&format!(
                "depot-store depot={depot_id} completed gid={}",
                depot.manifest_id
            ));
        }
        result.bytes_written += write_result.bytes_written;
        result.depots_completed += 1;
        depots_done += 1;
    }

    result
}

/// The file sets of the depots the resume check skipped because they are already installed, loaded
/// from the store's `completed/` record. Their manifests need no network and no identity guesswork:
/// the gid is the requested one by definition (`decide_depot_resume` only skips an exact match), and
/// a depot whose manifest cannot be read is simply left out (the clash decision then cannot protect
/// its files, which the log says).
fn installed_manifest_paths(
    cfg: &DepotConfigStore,
    log: &Option<crate::store_dl::steam::depot_writer::DepotLogCallback<'_>>,
) -> Vec<(u32, ContentManifest)> {
    let mut installed = Vec::new();
    // EVERY depot the store records as installed, including ones this press never selected (an
    // INSTALL filters already-downloaded depots out in Kotlin, so they are not in the plan at all).
    // The completed manifests are already filename-decrypted on disk, so no depot key is needed;
    // one that cannot be read is reported rather than silently ignored.
    for (depot_id, manifest_id) in cfg.installed_depots() {
        match load_cached_manifest(cfg, depot_id, manifest_id, &[]) {
            Some(manifest) => installed.push((depot_id, manifest)),
            None => {
                if let Some(log) = log {
                    log(&format!(
                        "depot-clash depot={depot_id} installed but its manifest is unreadable — its \
paths cannot protect against a name clash"
                    ));
                }
            }
        }
    }
    installed
}

/// Folds away a depot set that cannot exist on one filesystem: the same case-folded path declared
/// as a FILE by one depot and as a DIRECTORY by another.
///
/// Fallout 2 is the real case. "Fallout 2 Depot New Base" (38414) declares `master.dat` as a
/// directory, while "Fallout 2 Depot New English" (38415) ships `master.dat` as a 317.74 MiB file —
/// both depots are in every package, so both are installed. On a case-insensitive volume the two
/// cannot coexist, and whichever is laid down second fails: `mkdir` returns EEXIST over the file,
/// or the file's open returns EISDIR over the directory, and the whole depot fails with it.
///
/// The FILE wins. A directory is only a container, and the file is the form a game can read (the
/// Fallout engine opens `master.dat` as an archive; Valve's own Windows client ends up with the
/// file because the directory cannot be created over it). The losing directory is dropped together
/// with everything under it — in every depot of the run, since a child of that path could not be
/// written anyway — and the count is logged. A run with no clash is never modified.
fn drop_paths_shadowed_by_files(
    resolved: &mut Vec<(&ResolvedDepotSpec, ContentManifest)>,
    installed: &[(u32, ContentManifest)],
    log: Option<crate::store_dl::steam::depot_writer::DepotLogCallback<'_>>,
) {
    let fold = crate::store_dl::steam::depot_writer::folded_entry_key;
    // Every path the run provides as a regular file, and the first depot that provides it.
    let mut files: HashMap<String, u32> = HashMap::new();
    for (depot, manifest) in resolved.iter() {
        for file in &manifest.files {
            if (file.flags & DEPOT_FILE_FLAG_DIRECTORY) == 0 {
                files.entry(fold(&file.filename)).or_insert(depot.depot_id);
            }
        }
    }
    // Files an already-installed depot owns count as "provided by a file" too: the run would
    // otherwise happily replace one with a directory (deleting content the store still records).
    for (depot_id, manifest) in installed {
        for file in &manifest.files {
            if (file.flags & DEPOT_FILE_FLAG_DIRECTORY) == 0 {
                files.entry(fold(&file.filename)).or_insert(*depot_id);
            }
        }
    }
    if files.is_empty() {
        return;
    }
    // Directory entries those files shadow, and which depots declare them.
    let mut shadowed: BTreeMap<String, Vec<u32>> = BTreeMap::new();
    for (depot, manifest) in resolved.iter() {
        for file in &manifest.files {
            if (file.flags & DEPOT_FILE_FLAG_DIRECTORY) != 0 {
                let key = fold(&file.filename);
                if files.contains_key(&key) {
                    shadowed.entry(key).or_default().push(depot.depot_id);
                }
            }
        }
    }
    // No early return when `shadowed` is empty: a manifest need not declare the directory
    // explicitly, so `master.dat/x.pak` can be the only entry below a file (`has_file_ancestor`).
    for (depot, manifest) in resolved.iter_mut() {
        let before = manifest.files.len();
        manifest.files.retain(|file| {
            let key = fold(&file.filename);
            if (file.flags & DEPOT_FILE_FLAG_DIRECTORY) != 0 && files.contains_key(&key) {
                return false;
            }
            // Anything BELOW a file cannot be written either — and the manifest need not declare
            // the directory explicitly (`master.dat/x.pak` can appear on its own). Walk the entry's
            // ancestors instead of comparing against a prefix list: O(depth), not O(files).
            !has_file_ancestor(&key, &files)
        });
        let dropped = before - manifest.files.len();
        if dropped > 0 {
            if let Some(log) = log {
                log(&format!(
                    "depot-clash depot={} dropped {dropped} entr{} under a directory a file shadows",
                    depot.depot_id,
                    if dropped == 1 { "y" } else { "ies" }
                ));
            }
        }
    }
    for (path, dir_depots) in &shadowed {
        if let Some(log) = log {
            let file_depot = files.get(path).copied().unwrap_or(0);
            log(&format!(
                "depot-clash path={path} kept=file depot={file_depot} dropped=directory depot={dir_depots:?}"
            ));
        }
    }
}

/// Fallout 2's shape: one depot declares `master.dat` as a DIRECTORY (with a child), another
/// ships it as a file. They cannot coexist, so the file wins and the losing directory goes —
/// together with its subtree, in every depot — and nothing else is touched.
#[test]
fn a_file_shadows_a_directory_of_the_same_folded_path() {
    let spec = |depot_id: u32| ResolvedDepotSpec {
        depot_id,
        manifest_id: 1,
        depot_key: vec![1u8; 32],
        manifest_request_code: 0,
    };
    let manifest = |files: &[(&str, u32)]| ContentManifest {
        metadata: crate::store_dl::steam::content_manifest::Metadata {
            filenames_encrypted: false,
            ..Default::default()
        },
        files: files
            .iter()
            .map(|(name, flags)| crate::store_dl::steam::content_manifest::FileMapping {
                filename: (*name).into(),
                flags: *flags,
                ..Default::default()
            })
            .collect(),
        signature: Vec::new(),
    };
    let names = |manifest: &ContentManifest| -> Vec<String> {
        manifest.files.iter().map(|f| f.filename.clone()).collect()
    };
    let dir_flag = DEPOT_FILE_FLAG_DIRECTORY;

    // 38415 (the file) runs first: 38414's directory, its child, and the legacy depot's
    // upper-case copy of the same folder all go; unrelated entries stay.
    let file_depot = spec(38415);
    let dir_depot = spec(38414);
    let legacy_depot = spec(38411);
    let only_child = spec(38416);
    let mut resolved = vec![
        (&file_depot, manifest(&[("master.dat", 0), ("critter.dat", 0)])),
        (
            &dir_depot,
            manifest(&[
                ("master.dat", dir_flag),
                ("master.dat/x.pak", 0),
                ("data/worldmap.dat", 0),
            ]),
        ),
        (
            &legacy_depot,
            manifest(&[("MASTER.DAT", dir_flag), ("DATA/proto/critters", 0)]),
        ),
    ];
    drop_paths_shadowed_by_files(&mut resolved, &[], None);
    assert_eq!(names(&resolved[0].1), ["master.dat", "critter.dat"]);
    assert_eq!(names(&resolved[1].1), ["data/worldmap.dat"]);
    assert_eq!(names(&resolved[2].1), ["DATA/proto/critters"]);

    // A child under the file needs no explicit directory entry to be recognised: `master.dat`
    // is a file here, so `master.dat/x.pak` cannot be written and goes with it.
    let mut resolved = vec![
        (&file_depot, manifest(&[("master.dat", 0)])),
        (&only_child, manifest(&[("master.dat/x.pak", 0), ("other.bin", 0)])),
    ];
    drop_paths_shadowed_by_files(&mut resolved, &[], None);
    assert_eq!(names(&resolved[1].1), ["other.bin"]);

    // A file an INSTALLED depot owns is a file for this decision too: the run must not replace
    // it with a directory (that would delete content the store still records as installed).
    let installed_manifest = manifest(&[("master.dat", 0)]);
    let mut resolved = vec![(
        &dir_depot,
        manifest(&[("master.dat", dir_flag), ("master.dat/x.pak", 0), ("data/a.bin", 0)]),
    )];
    drop_paths_shadowed_by_files(
        &mut resolved,
        &[(38415, installed_manifest)],
        None,
    );
    assert_eq!(names(&resolved[0].1), ["data/a.bin"]);

    // No clash: the same folder in one depot and an unrelated file elsewhere is untouched.
    let only_dir = spec(38414);
    let mut resolved = vec![
        (&file_depot, manifest(&[("master.dat", 0)])),
        (&only_dir, manifest(&[("sound/music", dir_flag), ("master.dat.bak", 0)])),
    ];
    drop_paths_shadowed_by_files(&mut resolved, &[], None);
    assert_eq!(
        names(&resolved[1].1),
        ["sound/music", "master.dat.bak"],
        "only an exact folded-path clash drops anything"
    );
}

/// True when any ancestor directory of `key` is itself a file in `files`
/// (`master.dat/x.pak` under a file `master.dat`).
fn has_file_ancestor(key: &str, files: &HashMap<String, u32>) -> bool {
    let mut from = 0;
    while let Some(offset) = key[from..].find('/') {
        let cut = from + offset;
        if files.contains_key(&key[..cut]) {
            return true;
        }
        from = cut + 1;
    }
    false
}

/// The files this run must NOT touch: the previous build's manifest proves their bytes already match,
/// so they get no chunk jobs, no re-hash and no finalize.
///
/// `untrusted` are the paths the app patched (DRM): a file the app rewrote no longer holds the
/// previous manifest's bytes, even when path, size and content hash all agree, so it is revalidated
/// and rewritten like any other change instead of being trusted forever.
fn trusted_files(
    previous: Option<&ContentManifest>,
    manifest: &ContentManifest,
    untrusted_paths: &[String],
) -> Vec<u32> {
    let Some(previous) = previous else {
        return Vec::new();
    };
    let mut trusted = crate::store_dl::steam::depot_writer::unchanged_files(previous, manifest);
    if !untrusted_paths.is_empty() {
        // The app sends Windows-style relative paths; both sides are folded the same way so a
        // separator or case difference cannot smuggle a patched file back into the trusted set.
        let untrusted: HashSet<String> = untrusted_paths
            .iter()
            .map(|path| crate::store_dl::steam::depot_writer::folded_entry_key(path))
            .collect();
        trusted.retain(|index| {
            let file = &manifest.files[*index as usize];
            !untrusted.contains(&crate::store_dl::steam::depot_writer::folded_entry_key(
                &file.filename,
            ))
        });
    }
    trusted
}

/// Chunks of a CHANGED file that the previous build's manifest proves are already on disk, minus
/// DRM-patched paths and files already trusted as a whole.
fn trusted_chunks(
    previous: Option<&ContentManifest>,
    manifest: &ContentManifest,
    untrusted_paths: &[String],
    trusted_files: &[u32],
) -> Vec<(u32, u32)> {
    let Some(previous) = previous else {
        return Vec::new();
    };
    let whole: HashSet<u32> = trusted_files.iter().copied().collect();
    let untrusted: HashSet<String> = untrusted_paths
        .iter()
        .map(|path| crate::store_dl::steam::depot_writer::folded_entry_key(path))
        .collect();
    let mut chunks = crate::store_dl::steam::depot_writer::unchanged_chunks(previous, manifest);
    chunks.retain(|(file_idx, _)| {
        let file = &manifest.files[*file_idx as usize];
        !whole.contains(file_idx)
            && !untrusted.contains(&crate::store_dl::steam::depot_writer::folded_entry_key(
                &file.filename,
            ))
    });
    chunks
}

/// Parse + decrypt the INSTALLED build's manifest from `completed/`, exactly as the resolve phase
/// does for the manifest it is downloading. `None` = not on disk (or unusable), which makes the
/// caller walk the depot in full instead of diffing and sweeping against it.
fn load_cached_manifest(
    cfg: &DepotConfigStore,
    depot_id: u32,
    manifest_id: u64,
    depot_key: &[u8],
) -> Option<ContentManifest> {
    let completed = cfg.completed_manifest_path(depot_id, manifest_id);
    let raw = read_cached_manifest(&completed)?;
    let mut manifest = ContentManifest::parse(&raw)?;
    // Same identity check the Phase-1 resolve path applies to a local manifest: a truncated write,
    // or a file sitting under the wrong `<depot>_<gid>.manifest` name, must not be diffed against.
    // A wrong previous manifest would produce a wrong removed-file set (the sweep only ever deletes
    // paths absent from the new manifest, so the damage is bounded to files this depot no longer
    // lists — but that includes another depot's paths, which is why the check matters).
    if manifest.metadata.gid_manifest != manifest_id
        || (manifest.metadata.depot_id != 0 && manifest.metadata.depot_id != depot_id)
    {
        return None;
    }
    if !manifest.decrypt_filenames(depot_key) {
        return None;
    }
    crate::store_dl::steam::depot_writer::normalize_manifest_case_paths(&mut manifest);
    Some(manifest)
}

fn read_cached_manifest(path: &Path) -> Option<Vec<u8>> {
    let bytes = fs::read(path).ok()?;
    (!bytes.is_empty()).then_some(bytes)
}

fn write_manifest_cache(path: &Path, raw_manifest: &[u8]) -> bool {
    let Some(parent) = path.parent() else {
        return false;
    };
    if fs::create_dir_all(parent).is_err() {
        return false;
    }
    if fs::write(path, raw_manifest).is_err() {
        // Never leave a partial write behind: the read side already treats an
        // unparseable/mismatched file as a cache miss, but drop it now anyway.
        let _ = fs::remove_file(path);
        return false;
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store_dl::steam::content_manifest::{END_OF_MANIFEST_MAGIC, METADATA_MAGIC, PAYLOAD_MAGIC};
    use crate::store_dl::steam::proto_wire::Writer;
    use std::time::{SystemTime, UNIX_EPOCH};

    #[test]
    fn a_401_refreshes_the_request_code_before_asking_for_a_host_token() {
        // The first auth failure of a fetch always goes after the code, never after a token: a
        // manifest request carries the code, so a stale one looks exactly like a host rejecting auth.
        assert_eq!(
            manifest_auth_step(false, false),
            ManifestAuthStep::RefreshCode,
            "no token requested yet — the code is the suspected cause"
        );
        // The refresher returned nothing usable, so the SAME pass still asks for a host token.
        assert_eq!(manifest_auth_step(true, false), ManifestAuthStep::RefreshToken);
        // Token requested and code already tried: this host really rejected the credentials.
        assert_eq!(manifest_auth_step(true, true), ManifestAuthStep::RejectHost);
    }

    #[test]
    fn the_request_code_is_refreshed_at_most_once_per_fetch() {
        // `code_refreshed` is set before the refresher runs, so whatever it returns the next 401
        // can only fall through to the token: the one-shot limit costs the code nothing.
        assert_eq!(manifest_auth_step(true, false), ManifestAuthStep::RefreshToken);
        assert_eq!(manifest_auth_step(true, true), ManifestAuthStep::RejectHost);
    }

    #[test]
    fn a_refreshed_code_is_only_retried_when_it_is_new() {
        assert_eq!(refreshed_request_code(42, None), None, "no refresher wired up");
        assert_eq!(refreshed_request_code(42, Some(0)), None, "no code issued");
        assert_eq!(refreshed_request_code(42, Some(42)), None, "unchanged, retrying changes nothing");
        assert_eq!(refreshed_request_code(42, Some(43)), Some(43));
        assert_eq!(refreshed_request_code(0, Some(7)), Some(7), "none → one is an improvement");
    }

    #[test]
    fn quarantined_cached_winner_is_filtered_from_the_depot_pool() {
        use crate::store_dl::steam::cdn_probe::{seed_from_cache, ProbeResult};
        use crate::store_dl::steam::pb::ccontentserverdirectory::CContentServerDirectoryServerInfo;
        let server = |host: &str| CContentServerDirectoryServerInfo {
            host: host.into(),
            ..Default::default()
        };
        let assigned = vec![server("cache1-iad1.steamcontent.com")];
        // Seed the hints with one cached winner the preflight will reject and one it accepts.
        let hints = seed_from_cache("", &assigned);
        let winner = |host: &str| ProbeResult {
            host: host.into(),
            ttfb_ms: 10,
            bytes_per_sec: 1,
        };
        hints.publish_for_test(
            vec![winner("dead-winner.example"), winner("live-winner.example")],
            vec![],
            vec![winner("dead-winner.example"), winner("live-winner.example")],
        );
        let extended = hints.extended_servers(&assigned);
        assert_eq!(extended.len(), 3, "the per-depot extension re-adds cached winners");

        assert!(extended[1..].iter().all(|server| !server.steam_china_only));
        let global_endpoints = global_directory_endpoints(&assigned);
        assert!(!cdn_probe_cache_covers_pool(&hints, &assigned, &global_endpoints));
        let probe = quarantine_unreachable_cdn_hosts_with_probe(
            extended,
            &global_endpoints,
            None,
            None,
            |targets| {
                assert_eq!(
                    targets.iter().map(|endpoint| endpoint.host.as_str()).collect::<Vec<_>>(),
                    ["dead-winner.example", "live-winner.example"],
                    "synthetic winners must be probed even though they default to global"
                );
                vec![false, true]
            },
        );
        assert_eq!(probe.unreachable_endpoints.len(), 1);
        assert_eq!(probe.unreachable_endpoints[0].host, "dead-winner.example");
        let unreachable: HashSet<ProbeEndpoint> = probe.unreachable_endpoints.into_iter().collect();
        let mut pool = probe.servers;
        for _ in 0..2 {
            let extended = hints.extended_servers(&pool);
            assert_eq!(extended.len(), 3, "each depot extension re-adds the dead winner");
            pool = without_unreachable_endpoints(extended, &unreachable);
            let hosts: Vec<&str> = pool
                .iter()
                .map(|server| preferred_host(server).unwrap_or_default())
                .collect();
            assert_eq!(
                hosts,
                ["cache1-iad1.steamcontent.com", "live-winner.example"],
                "a quarantined cached winner must not reach any later depot"
            );
        }
        // No exclusions: the pool passes through untouched (full-pool fallback behaviour).
        assert_eq!(without_unreachable_endpoints(assigned.clone(), &HashSet::new()), assigned);
    }

    #[test]
    fn exclusion_set_is_endpoint_keyed_and_deduped() {
        let plain = |host: &str, https: bool| ProbeEndpoint {
            https,
            host: host.to_string(),
            port: if https { 443 } else { 80 },
        };
        let endpoints = vec![
            Some(plain("same.host", false)), // unreachable HTTP entry
            Some(plain("same.host", true)),  // reachable HTTPS entry on the same hostname
            Some(plain("same.host", false)), // duplicate of the first entry
            None,
        ];
        let reachable = vec![false, true, false];
        let _ = reachable; // per-server answers are expanded before this point
        let reachable_by_server = vec![false, true, false, false];
        let set = unreachable_endpoint_set(&endpoints, &reachable_by_server, 1, 4);
        assert_eq!(
            set,
            vec![plain("same.host", false)],
            "duplicates collapse and only the failed ENDPOINT is excluded"
        );
        // The probe did not filter: no exclusions, even for unreachable entries.
        assert!(unreachable_endpoint_set(&endpoints, &reachable_by_server, 4, 4).is_empty());
    }

    #[test]
    fn cdn_probe_cache_must_cover_the_whole_pool_to_skip_the_preflight() {
        use crate::store_dl::steam::cdn_probe::{ProbeHints, ProbeResult};
        let server = |host: &str| CContentServerDirectoryServerInfo {
            host: host.into(),
            https_support: "mandatory".into(),
            steam_china_only: true,
            ..Default::default()
        };
        let host_a = "cache1-hkg1.steamcontent.com";
        let host_b = "cache2-hkg1.steamcontent.com";
        let pool = [server(host_a), server(host_b)];
        let hints = ProbeHints::default();
        let global_endpoints = global_directory_endpoints(&pool);
        let result = |host: &str| ProbeResult {
            host: host.into(),
            ttfb_ms: 10,
            bytes_per_sec: 1,
        };
        // No cache at all: the preflight must run.
        assert!(!cdn_probe_cache_covers_pool(&hints, &pool, &global_endpoints));
        // Partial cache holds the results of the successful probes.
        hints.publish_for_test(vec![result(host_a)], vec![], vec![]);
        assert!(!cdn_probe_cache_covers_pool(&hints, &pool, &global_endpoints));
        // Full coverage: the cached real chunk probes are enough, skip the preflight.
        hints.publish_for_test(vec![result(host_a), result(host_b)], vec![], vec![]);
        assert!(cdn_probe_cache_covers_pool(&hints, &pool, &global_endpoints));
        // A host marked bad invalidates that coverage even if a stale result exists for it.
        hints.publish_for_test(
            vec![result(host_a), result(host_b)],
            vec![host_b.to_string()],
            vec![],
        );
        assert!(!cdn_probe_cache_covers_pool(&hints, &pool, &global_endpoints));
    }

    #[test]
    fn https_probe_cache_does_not_cover_a_plain_http_fallback() {
        use crate::store_dl::steam::cdn_probe::{ProbeHints, ProbeResult};
        let mut fallback = builtin_fallback_cdn_servers();
        let hints = ProbeHints::default();
        let results = fallback
            .iter()
            .map(|server| ProbeResult {
                host: server.host.clone(),
                ttfb_ms: 10,
                bytes_per_sec: 1,
            })
            .collect();
        hints.publish_for_test(results, vec![], vec![]);
        let global_endpoints = global_directory_endpoints(&[]);
        assert!(!cdn_probe_cache_covers_pool(&hints, &fallback, &global_endpoints));

        fallback.retain(CContentServerDirectoryServerInfo::use_https);
        assert!(cdn_probe_cache_covers_pool(&hints, &fallback, &global_endpoints));
    }

    #[test]
    fn global_directory_endpoints_skip_the_preflight_entirely() {
        let directory: Vec<_> = ["slow-global.example", "other-global.example"]
            .into_iter()
            .map(|host| CContentServerDirectoryServerInfo {
                host: host.into(),
                https_support: "mandatory".into(),
                ..Default::default()
            })
            .collect();
        let global_endpoints = global_directory_endpoints(&directory);
        let pool = filter_usable_cdn_servers(directory);
        let probe = quarantine_unreachable_cdn_hosts_with_probe(
            pool.clone(),
            &global_endpoints,
            None,
            None,
            |_| panic!("global directory endpoints must never be dialed by the preflight"),
        );
        assert_eq!(probe.servers, pool);
        assert!(probe.unreachable_endpoints.is_empty());
    }

    #[test]
    fn mixed_pool_quarantines_failed_probes_after_a_real_response() {
        let global = CContentServerDirectoryServerInfo {
            host: "203.0.113.1".into(),
            vhost: "shared.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };
        let duplicate = CContentServerDirectoryServerInfo {
            host: "203.0.113.2".into(),
            steam_china_only: true,
            ..global.clone()
        };
        let plain = CContentServerDirectoryServerInfo {
            https_support: "unavailable".into(),
            ..duplicate.clone()
        };
        let live = CContentServerDirectoryServerInfo {
            host: "live-china.example".into(),
            https_support: "mandatory".into(),
            steam_china_only: true,
            ..Default::default()
        };
        let plain_endpoint = ProbeEndpoint::from_server(&plain).unwrap();
        let live_endpoint = ProbeEndpoint::from_server(&live).unwrap();
        // Shared vhost metadata follows the global HTTPS exemption. The HTTP entry is separate.
        for directory in [
            vec![global.clone(), duplicate.clone(), plain.clone(), live.clone()],
            vec![plain.clone(), duplicate.clone(), global.clone(), live.clone()],
        ] {
            let global_endpoints = global_directory_endpoints(&directory);
            let pool = filter_usable_cdn_servers(directory);
            let probe = quarantine_unreachable_cdn_hosts_with_probe(
                pool.clone(),
                &global_endpoints,
                None,
                None,
                |targets| {
                    assert_eq!(targets, &[plain_endpoint.clone(), live_endpoint.clone()]);
                    vec![false, true]
                },
            );
            assert_eq!(probe.servers, [global.clone(), duplicate.clone(), live.clone()]);
            assert_eq!(probe.unreachable_endpoints, [plain_endpoint.clone()]);

            let silent = quarantine_unreachable_cdn_hosts_with_probe(
                pool.clone(),
                &global_endpoints,
                None,
                None,
                |targets| vec![false; targets.len()],
            );
            assert_eq!(silent.servers, pool, "zero probe replies keep the whole pool");
            assert!(silent.unreachable_endpoints.is_empty());
        }
    }

    #[test]
    fn builtin_fallbacks_are_probed_even_though_they_default_to_global() {
        let fallback = builtin_fallback_cdn_servers();
        // Unusable directory entries do not exempt the built-in endpoint they name via vhost.
        for directory in [
            vec![],
            vec![CContentServerDirectoryServerInfo {
                vhost: fallback[0].vhost.clone(),
                https_support: fallback[0].https_support.clone(),
                ..Default::default()
            }],
        ] {
            let global_endpoints = global_directory_endpoints(&directory);
            assert!(global_endpoints.is_empty());
            let pool = filter_usable_cdn_servers(directory);
            assert_eq!(pool, fallback);
            assert!(pool.iter().all(|server| !server.steam_china_only));
            for answered in [false, true] {
                let probe = quarantine_unreachable_cdn_hosts_with_probe(
                    pool.clone(),
                    &global_endpoints,
                    None,
                    None,
                    |targets| {
                        assert_eq!(
                            targets,
                            pool.iter().filter_map(ProbeEndpoint::from_server).collect::<Vec<_>>()
                        );
                        let mut reachable = vec![false; targets.len()];
                        reachable[0] = answered;
                        reachable
                    },
                );
                if answered {
                    assert_eq!(probe.servers, pool[..1]);
                    assert_eq!(probe.unreachable_endpoints.len(), pool.len() - 1);
                } else {
                    assert_eq!(probe.servers, pool, "all-fail must keep the original pool");
                    assert!(probe.unreachable_endpoints.is_empty());
                }
            }
        }
    }

    #[test]
    fn preflight_probe_is_gated_on_a_depot_that_can_fetch_bytes() {
        let dir = temp_dir("preflight_gate");
        let config_dir = config_dir_path(&dir);
        fs::create_dir_all(&config_dir).unwrap();
        let spec = ResolvedDepotSpec {
            depot_id: 100,
            manifest_id: 555,
            ..Default::default()
        };
        // Nothing installed yet: an install will fetch bytes, so the probe runs.
        let store = DepotConfigStore::load(&config_dir);
        assert!(needs_preflight_probe(&store, [&spec]));

        // The target build is now the installed one: a verify pass only re-hashes, no probe.
        fs::create_dir_all(store.completed_dir()).unwrap();
        fs::write(store.completed_manifest_path(100, 555), b"m").unwrap();
        let store = DepotConfigStore::load(&config_dir);
        assert!(!needs_preflight_probe(&store, [&spec]));

        // An interrupted previous run walks the depot in full and can re-fetch: probe again.
        assert!(store.begin_depot(100, 555));
        assert!(needs_preflight_probe(&store, [&spec]));
    }

    #[test]
    fn filters_hosts_and_keeps_china_servers_as_a_tail_fallback() {
        let servers = filter_usable_cdn_servers([
            CContentServerDirectoryServerInfo {
                host: "ok".into(),
                ..Default::default()
            },
            CContentServerDirectoryServerInfo {
                host: "china".into(),
                steam_china_only: true,
                ..Default::default()
            },
            CContentServerDirectoryServerInfo {
                host: String::new(),
                ..Default::default()
            },
        ]);
        assert_eq!(servers.len(), 2, "the China-only host is a last resort, not dropped");
        assert_eq!(servers[0].host, "ok", "global hosts keep their priority");
        assert_eq!(servers[1].host, "china");
    }

    #[test]
    fn an_empty_directory_falls_back_to_the_builtin_apac_edges() {
        let servers = filter_usable_cdn_servers(std::iter::empty());
        assert!(!servers.is_empty());
        assert!(servers.iter().any(|server| server.host.contains("hkg1")));
        assert!(servers.iter().any(|server| server.host == "dl.steam.clngaa.com"));

        let fallback = builtin_fallback_cdn_servers();
        let clngaa = fallback
            .iter()
            .find(|server| server.host == "dl.steam.clngaa.com")
            .expect("partner CDN present");
        assert!(!clngaa.use_https(), "the partner CDNs are plain HTTP on port 80");
        assert_eq!(clngaa.port(), 80);
        let hkg = fallback
            .iter()
            .find(|server| server.host.contains("hkg1"))
            .expect("Valve edge present");
        assert!(hkg.use_https());
        assert_eq!(hkg.port(), 443);
    }

    #[test]
    fn resume_decision_matches_cpp_fresh_and_installed_rules() {
        let dir = temp_dir("resume_decision");
        let mut cfg = DepotConfigStore::load(&dir);
        fs::create_dir_all(cfg.target_dir()).unwrap();
        fs::write(cfg.target_manifest_path(100, 555), b"manifest").unwrap();
        assert!(cfg.finish_depot(100, 555));
        let spec = |manifest_id: u64| DepotSpec {
            depot_id: 100,
            manifest_id,
        };
        // INSTALL asks for the build `completed/` records: there is nothing left to do.
        assert_eq!(
            decide_depot_resume(false, &cfg, spec(555)),
            DepotResumeDecision::SkipInstalled
        );
        // UPDATE and VERIFY send `fresh`, so the same gid is still walked — the manifest diff and the
        // per-chunk re-hash decide what is really left.
        assert_eq!(
            decide_depot_resume(true, &cfg, spec(555)),
            DepotResumeDecision::Download
        );
        // A different build always has work to do.
        assert_eq!(
            decide_depot_resume(false, &cfg, spec(777)),
            DepotResumeDecision::Download
        );
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn region_preference_moves_matching_hosts_first_and_keeps_order() {
        let server = |host: &str| CContentServerDirectoryServerInfo {
            host: host.into(),
            ..Default::default()
        };
        let input = vec![
            server("cache1-iad1.steamcontent.com"),
            server("edge.steam-dns.top.comcast.net"),
            server("cache2-fra2.steamcontent.com"),
            server("cache9-fra2.steamcontent.com"),
        ];
        let out = prefer_cdn_servers_for_dc(input.clone(), "FRA2");
        let hosts: Vec<&str> = out.iter().map(|s| s.host.as_str()).collect();
        assert_eq!(
            hosts,
            [
                "cache2-fra2.steamcontent.com",
                "cache9-fra2.steamcontent.com",
                "cache1-iad1.steamcontent.com",
                "edge.steam-dns.top.comcast.net",
            ]
        );
        let unchanged = prefer_cdn_servers_for_dc(input.clone(), "");
        assert_eq!(unchanged, input);
        let no_match = prefer_cdn_servers_for_dc(input.clone(), "syd1");
        assert_eq!(no_match, input);
    }

    #[test]
    fn retry_rotation_and_progress_mapping_match_cpp() {
        assert_eq!(manifest_retry_server_indices(3, 5), [0, 1, 2, 0, 1]);
        assert_eq!(manifest_retry_server_indices(0, 5), Vec::<usize>::new());
        assert_eq!(retry_backoff_millis(1), 300);
        assert_eq!(retry_backoff_millis(5), 4000);
        assert_eq!(
            map_write_progress(100, 2, 4, 10, 20, true),
            DepotDownloadProgress {
                depot_id: 100,
                depot_done: 10,
                depot_total: 20,
                depots_done: 2,
                depots_total: 4,
                verifying: true
            }
        );
    }

    #[test]
    fn validates_download_inputs() {
        assert_eq!(
            validate_download_inputs("", &[DepotSpec::default()])
                .unwrap_err()
                .error,
            "download: empty install dir"
        );
        assert_eq!(
            validate_download_inputs("/tmp/app", &[]).unwrap_err().error,
            "download: no depots"
        );
        assert!(validate_download_inputs("/tmp/app", &[DepotSpec::default()]).is_ok());
    }

    #[test]
    fn validates_resolved_inputs_and_accepts_an_empty_server_list() {
        assert_eq!(
            validate_resolved_download_inputs("", &[ResolvedDepotSpec::default()], &[])
                .unwrap_err()
                .error,
            "download: empty install dir"
        );
        assert_eq!(
            validate_resolved_download_inputs("/tmp/app", &[], &[])
                .unwrap_err()
                .error,
            "download: no depots"
        );
        // An empty directory result is not a failure: the native engine falls back to its
        // built-in Asia-Pacific edges (see filter_usable_cdn_servers), so rejecting it here
        // would make that fallback unreachable.
        assert!(
            validate_resolved_download_inputs("/tmp/app", &[ResolvedDepotSpec::default()], &[])
                .is_ok()
        );
    }

    #[test]
    fn resolved_download_uses_the_installed_manifest_without_a_fetch() {
        let dir = temp_dir("resolved_download_installed_manifest");
        let config_dir = config_dir_path(&dir);
        assert_eq!(config_dir, dir.join(".DepotDownloader"));
        let store = DepotConfigStore::load(&config_dir);
        fs::create_dir_all(store.completed_dir()).unwrap();
        // The build `completed/` records IS the one being asked for: VERIFY pins to it, so the
        // manifest is read from disk and the run needs no CDN at all.
        fs::write(
            store.completed_manifest_path(100, 555),
            raw_layout_manifest(100, 555, "empty.bin", 5),
        )
        .unwrap();

        let result = download_resolved_depots_with_cancel_progress(
            dir.to_str().unwrap(),
            &[ResolvedDepotSpec {
                depot_id: 100,
                manifest_id: 555,
                depot_key: vec![1u8; 32],
                manifest_request_code: 0,
            }],
            &[CContentServerDirectoryServerInfo {
                host: "cdn.example".into(),
                https_support: "mandatory".into(),
                ..Default::default()
            }],
            "",
            true, // walked: the manifest diff and the per-chunk re-hash decide the work
            &[],
            4,
            4,
            None,
            None,
            None,
            None,
            None,
            None,
        );

        assert!(result.success, "{}", result.error);
        assert_eq!(result.depots_completed, 1);
        assert_eq!(result.depots_skipped, 0);
        assert_eq!(fs::metadata(dir.join("empty.bin")).unwrap().len(), 5);
        let cfg = DepotConfigStore::load(&config_dir);
        assert!(cfg.is_installed(100, 555));
        assert!(
            !store.target_manifest_path(100, 555).exists(),
            "nothing was fetched, so nothing was staged in target/"
        );

        let skipped = download_resolved_depots(
            dir.to_str().unwrap(),
            &[ResolvedDepotSpec {
                depot_id: 100,
                manifest_id: 555,
                depot_key: vec![1u8; 32],
                manifest_request_code: 0,
            }],
            &[CContentServerDirectoryServerInfo {
                host: "cdn.example".into(),
                https_support: "mandatory".into(),
                ..Default::default()
            }],
            "",
            false,
            4,
            4,
        );
        assert!(skipped.success);
        assert_eq!(skipped.depots_completed, 0);
        assert_eq!(skipped.depots_skipped, 1);
        let _ = fs::remove_dir_all(&dir);
    }

    /// The update delta is a manifest diff: a file whose path, size and content hash are the same in
    /// both builds is not touched at all (no job, no re-hash, no finalize).
    #[test]
    fn delta_trusts_only_files_the_previous_manifest_proves_unchanged() {
        let (previous, manifest) = same_file_pair();
        assert_eq!(trusted_files(Some(&previous), &manifest, &[]), vec![0]);

        // A different content hash is the whole point of the diff: not trusted.
        let mut changed = manifest.clone();
        changed.files[0].sha_content = vec![9u8; 20];
        assert!(trusted_files(Some(&previous), &changed, &[]).is_empty());

        // A different size is not trusted either.
        let mut resized = manifest.clone();
        resized.files[0].size = 6;
        assert!(trusted_files(Some(&previous), &resized, &[]).is_empty());

        // Nothing to compare against (a fresh install, a verify, or a previous build that could not
        // be read): everything is walked.
        assert!(trusted_files(None, &manifest, &[]).is_empty());
    }

    #[test]
    fn delta_trusts_the_unchanged_chunks_of_a_changed_file() {
        let (mut previous, mut manifest) = same_file_pair();
        let chunk = |offset: u64, sha: u8| crate::store_dl::steam::content_manifest::ChunkData {
            sha: vec![sha; 20],
            offset,
            cb_original: 5,
            ..Default::default()
        };
        previous.files[0].size = 10;
        previous.files[0].chunks = vec![chunk(0, 7), chunk(5, 8)];
        manifest.files[0].size = 10;
        manifest.files[0].sha_content = vec![2u8; 20];
        manifest.files[0].chunks = vec![chunk(0, 7), chunk(5, 9)];

        let whole = trusted_files(Some(&previous), &manifest, &[]);
        assert!(whole.is_empty(), "the file changed, so it is not trusted as a whole");
        assert_eq!(
            trusted_chunks(Some(&previous), &manifest, &[], &whole),
            vec![(0u32, 0u32)],
            "only the chunk with the same offset and sha is trusted"
        );

        let patched = ["GAME\\game.exe".to_string()];
        assert!(trusted_chunks(Some(&previous), &manifest, &patched, &whole).is_empty());

        assert!(trusted_chunks(Some(&previous), &manifest, &[], &[0]).is_empty(),
            "a file trusted as a whole contributes no chunks");
        assert!(trusted_chunks(None, &manifest, &[], &[]).is_empty());
    }

    /// A DRM-patched file (a Steamless-unpacked exe, a replaced steam_api*.dll) has a backup sibling
    /// on disk, so its bytes are NOT the previous manifest's even though path, size and hash all
    /// match. Trusting it would keep the patch forever, and the app's post-download backup cleanup
    /// would then delete the only copy of the original. Paths arrive from the app as Windows-style
    /// relative paths, so the match folds case and separators.
    #[test]
    fn delta_never_trusts_a_drm_patched_path() {
        let (previous, manifest) = same_file_pair();
        let patched = ["GAME\\game.exe".to_string()];
        assert!(
            trusted_files(Some(&previous), &manifest, &patched).is_empty(),
            "a patched file must be revalidated and rewritten like any other change"
        );

        // An unrelated patched path does not disturb the delta.
        let other = ["other/dll.orig".to_string()];
        assert_eq!(trusted_files(Some(&previous), &manifest, &other), vec![0]);
    }

    /// One file (`Game/game.exe`, 5 bytes, one content hash) present in both manifests.
    fn same_file_pair() -> (ContentManifest, ContentManifest) {
        let build = |manifest_id: u64| ContentManifest {
            metadata: crate::store_dl::steam::content_manifest::Metadata {
                depot_id: 100,
                gid_manifest: manifest_id,
                filenames_encrypted: false,
                ..Default::default()
            },
            files: vec![crate::store_dl::steam::content_manifest::FileMapping {
                filename: "Game/game.exe".into(),
                size: 5,
                sha_content: vec![7u8; 20],
                ..Default::default()
            }],
            signature: Vec::new(),
        };
        (build(111), build(222))
    }

    #[test]
    fn probe_targets_the_effective_host_endpoint() {
        let bare = CContentServerDirectoryServerInfo {
            host: "cache9-hkg1.steamcontent.com".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };
        assert_eq!(
            ProbeEndpoint::from_server(&bare),
            Some(ProbeEndpoint {
                https: true,
                host: "cache9-hkg1.steamcontent.com".into(),
                port: 443,
            })
        );
        // Requests dial the vhost when the directory sets one, so the probe and its log label must
        // target that same name instead of the raw host (they can be different machines).
        let vhosted = CContentServerDirectoryServerInfo {
            host: "203.0.113.7".into(),
            vhost: "cache9-hkg1.steamcontent.com".into(),
            https_support: "unavailable".into(),
            ..Default::default()
        };
        let endpoint = ProbeEndpoint::from_server(&vhosted).expect("vhost endpoint");
        assert_eq!(endpoint.url(), "http://cache9-hkg1.steamcontent.com:80/");
        assert_eq!(endpoint.label(), "cache9-hkg1.steamcontent.com:80");
        // No hostname at all: nothing to probe.
        assert_eq!(
            ProbeEndpoint::from_server(&CContentServerDirectoryServerInfo::default()),
            None
        );
    }

    #[test]
    fn probe_reports_a_listening_endpoint_and_a_closed_one() {
        // A loopback listener answers any request with a real HTTP response (a 204, so not just an
        // open socket); a port nothing bound refuses immediately. The scheme/port come from the
        // endpoint itself, so this never touches the 80/443 ports Steam hosts use.
        let listener = std::net::TcpListener::bind("127.0.0.1:0").expect("bind loopback");
        let open_port = listener.local_addr().expect("addr").port();
        let server = thread::spawn(move || {
            use std::io::{Read, Write};
            if let Ok((mut stream, _)) = listener.accept() {
                let mut request = [0u8; 1024];
                let _ = stream.read(&mut request);
                let _ = stream.write_all(
                    b"HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                );
            }
        });
        let endpoints = vec![
            ProbeEndpoint {
                https: false,
                host: "127.0.0.1".into(),
                port: open_port,
            },
            ProbeEndpoint {
                https: false,
                host: "127.0.0.1".into(),
                port: 1,
            },
        ];
        let reachable = probe_reachable_endpoints(&endpoints, "", Duration::from_secs(1), None);
        server.join().expect("probe listener");
        assert_eq!(reachable, vec![true, false]);
    }

    #[test]
    fn probe_rejects_a_host_that_accepts_but_never_answers() {
        // The mainland failure mode the HTTP probe exists for: the TCP handshake succeeds and then
        // the host never sends a byte. A raw `TcpStream::connect` probe called this reachable; the
        // bounded GET must call it unreachable and return at the timeout, not wait for the host.
        let listener = std::net::TcpListener::bind("127.0.0.1:0").expect("bind loopback");
        let silent_port = listener.local_addr().expect("addr").port();
        let silence = thread::spawn(move || {
            use std::io::Read;
            if let Ok((mut stream, _)) = listener.accept() {
                let mut request = [0u8; 1024];
                let _ = stream.read(&mut request);
                thread::sleep(Duration::from_millis(800));
            }
        });
        let endpoints = vec![ProbeEndpoint {
            https: false,
            host: "127.0.0.1".into(),
            port: silent_port,
        }];
        let started = Instant::now();
        let reachable = probe_reachable_endpoints(&endpoints, "", Duration::from_millis(200), None);
        let elapsed = started.elapsed();
        silence.join().expect("silent listener");
        assert_eq!(reachable, vec![false], "a TCP accept without an HTTP answer is not reachable");
        assert!(
            elapsed < Duration::from_millis(800),
            "probe must be bounded by its timeout, took {elapsed:?}"
        );
    }

    #[test]
    fn probe_coordinator_deadline_bounds_a_silent_worker() {
        // The request timeout cannot cover this: the worker never answers at all. The coordinator
        // must give up at its own deadline and report the endpoint unreachable.
        let (tx, rx) = mpsc::channel();
        let (release_tx, release_rx) = mpsc::channel::<()>();
        let worker = thread::spawn(move || {
            let _ = release_rx.recv_timeout(Duration::from_secs(5));
            let _ = tx.send((0usize, true));
        });
        let started = Instant::now();
        // The caller starts every endpoint as unreachable; only an actual answer flips it.
        let mut reachable = vec![false];
        collect_probe_results(&rx, 1, started + Duration::from_millis(120), &mut reachable, None);
        let elapsed = started.elapsed();
        // Release the worker before asserting, so a failure cannot leave it blocked forever.
        let _ = release_tx.send(());
        worker.join().expect("probe worker");
        assert_eq!(reachable, vec![false], "a silent worker is unreachable at the deadline");
        assert!(
            elapsed >= Duration::from_millis(110),
            "the coordinator waited for its deadline: {elapsed:?}"
        );
        assert!(elapsed < Duration::from_secs(2), "bounded by the deadline: {elapsed:?}");
    }

    #[test]
    fn probe_coordinator_stops_waiting_when_cancelled() {
        // A live sender that never replies simulates a worker stuck in connection setup.
        let (sender, receiver) = mpsc::channel();
        let cancel = AtomicBool::new(false);
        let mut reachable = [false];
        let started = Instant::now();
        thread::scope(|scope| {
            scope.spawn(|| {
                thread::sleep(Duration::from_millis(100));
                cancel.store(true, Ordering::Relaxed);
            });
            collect_probe_results(
                &receiver,
                1,
                started + Duration::from_secs(3),
                &mut reachable,
                Some(&cancel),
            );
        });
        drop(sender);
        assert_eq!(reachable, [false]);
        assert!(started.elapsed() < Duration::from_secs(2));
    }

    #[test]
    fn filter_by_reachability_keeps_only_the_answered_hosts() {
        let server = |host: &str| CContentServerDirectoryServerInfo {
            host: host.into(),
            ..Default::default()
        };
        let pool = vec![
            server("cache1-iad1.steamcontent.com"),
            server("cache2-iad1.steamcontent.com"),
            server("cache3-iad1.steamcontent.com"),
        ];
        let kept = filter_by_reachability(pool.clone(), &[true, false, true]);
        assert_eq!(
            kept.iter()
                .map(|server| server.host.as_str())
                .collect::<Vec<_>>(),
            ["cache1-iad1.steamcontent.com", "cache3-iad1.steamcontent.com"]
        );
        // A pool it could not verify at all stays intact: the probe can be wrong (an
        // ICMP-filtered host can still serve HTTP), and a dead pool must not dead-end the run.
        assert_eq!(filter_by_reachability(pool.clone(), &[false, false, false]), pool);
        // A single host is never cut: there is nothing to choose between.
        let single = vec![server("cache1-iad1.steamcontent.com")];
        assert_eq!(filter_by_reachability(single.clone(), &[false]), single);
    }

    #[test]
    fn a_cancelled_probe_returns_the_pool_untouched() {
        let server = |host: &str| CContentServerDirectoryServerInfo {
            host: host.into(),
            ..Default::default()
        };
        let pool = vec![
            server("cache1-iad1.steamcontent.com"),
            server("cache2-iad1.steamcontent.com"),
        ];
        let cancel = AtomicBool::new(true);
        // Pre-cancelled: no probe thread is spawned, and the caller's own cancel check decides
        // what happens next.
        let probed = quarantine_unreachable_cdn_hosts(
            pool.clone(),
            &HashSet::new(),
            "",
            Some(&cancel),
            None,
        );
        assert_eq!(probed.servers, pool);
        assert!(probed.unreachable_endpoints.is_empty());
    }

    #[test]
    fn a_manifest_that_does_not_match_its_name_is_never_trusted() {
        let dir = temp_dir("resolved_download_bad_manifest");
        let config_dir = config_dir_path(&dir);
        let store = DepotConfigStore::load(&config_dir);
        fs::create_dir_all(store.completed_dir()).unwrap();
        let raw = raw_layout_manifest(100, 555, "empty.bin", 5);
        // Wrong-gid manifest: named for gid 999, content is gid 555 (metadata mismatch).
        fs::write(store.completed_manifest_path(100, 999), &raw).unwrap();
        // Truncated manifest: unparseable.
        fs::write(
            store.completed_manifest_path(200, 555),
            &raw[..raw.len() / 2],
        )
        .unwrap();

        let server = CContentServerDirectoryServerInfo {
            host: "cdn.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };
        let spec = |depot_id: u32, manifest_id: u64| ResolvedDepotSpec {
            depot_id,
            manifest_id,
            depot_key: vec![1u8; 32],
            manifest_request_code: 0,
        };

        // Neither is usable, so neither is diffed against: the run fetches instead (and fails here,
        // because there is no real CDN) rather than trusting a file that is not the build it claims.
        let wrong_gid = download_resolved_depots(
            dir.to_str().unwrap(),
            &[spec(100, 999)],
            std::slice::from_ref(&server),
            "",
            true,
            4,
            4,
        );
        assert!(!wrong_gid.success);
        assert!(
            wrong_gid.error.contains("manifest fetch failed"),
            "{}",
            wrong_gid.error
        );

        let truncated = download_resolved_depots(
            dir.to_str().unwrap(),
            &[spec(200, 555)],
            std::slice::from_ref(&server),
            "",
            true,
            4,
            4,
        );
        assert!(!truncated.success);
        assert!(
            truncated.error.contains("manifest fetch failed"),
            "{}",
            truncated.error
        );
        // The unusable files stay where they are: the next successful run promotes a good manifest
        // over them, and until then the record must not be silently dropped.
        assert_eq!(DepotConfigStore::load(&config_dir).installed_manifest(100), 999);
        assert_eq!(DepotConfigStore::load(&config_dir).installed_manifest(200), 555);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn manifest_cache_write_roundtrips_and_replaces() {
        let dir = temp_dir("manifest_cache_write");
        let path = dir.join("100_555.manifest");
        let raw = raw_layout_manifest(100, 555, "empty.bin", 5);
        assert!(write_manifest_cache(&path, &raw));
        assert_eq!(fs::read(&path).unwrap(), raw);
        // Second write replaces cleanly.
        assert!(write_manifest_cache(&path, &raw[..raw.len() / 2]));
        assert_eq!(fs::read(&path).unwrap().len(), raw.len() / 2);
        let _ = fs::remove_dir_all(&dir);
    }

    fn temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "blsteam_downloader_{name}_{}",
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let _ = fs::remove_dir_all(&dir);
        dir
    }

    fn raw_layout_manifest(depot_id: u32, manifest_id: u64, filename: &str, size: u64) -> Vec<u8> {
        let mut file_body = Vec::new();
        {
            let mut writer = Writer::new(&mut file_body);
            writer.string_field(1, filename);
            writer.uint64_field(2, size);
        }

        let mut payload = Vec::new();
        Writer::new(&mut payload).submessage_field(1, &file_body);

        let mut metadata = Vec::new();
        {
            let mut writer = Writer::new(&mut metadata);
            writer.uint32_field(1, depot_id);
            writer.uint64_field(2, manifest_id);
            writer.bool_field_force(4, false);
        }

        let mut raw = Vec::new();
        push_section(&mut raw, PAYLOAD_MAGIC, &payload);
        push_section(&mut raw, METADATA_MAGIC, &metadata);
        raw.extend_from_slice(&END_OF_MANIFEST_MAGIC.to_le_bytes());
        raw
    }

    fn push_section(out: &mut Vec<u8>, magic: u32, body: &[u8]) {
        out.extend_from_slice(&magic.to_le_bytes());
        out.extend_from_slice(&(body.len() as u32).to_le_bytes());
        out.extend_from_slice(body);
    }
}
