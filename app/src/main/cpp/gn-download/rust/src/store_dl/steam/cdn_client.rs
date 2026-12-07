use crate::store_dl::steam::pb::ccontentserverdirectory::CContentServerDirectoryServerInfo;
use flate2::read::{DeflateDecoder, GzDecoder};
use std::fs;
use std::io::Read;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

pub const USER_AGENT: &str = "Valve/Steam HTTP Client 1.0";

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CdnManifestResult {
    pub raw_manifest: Vec<u8>,
    pub error: String,
    pub http_status: i32,
}

impl CdnManifestResult {
    pub fn ok(&self) -> bool {
        self.error.is_empty() && !self.raw_manifest.is_empty()
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CdnChunkResult {
    pub data: Vec<u8>,
    pub error: String,
    pub http_status: i32,
}

pub struct CdnConnection {
    client: Option<reqwest::blocking::Client>,
    valid: bool,
}

impl Default for CdnConnection {
    fn default() -> Self {
        Self::new()
    }
}

impl CdnConnection {
    pub fn new() -> Self {
        Self {
            client: None,
            valid: true,
        }
    }

    pub fn invalid() -> Self {
        Self {
            client: None,
            valid: false,
        }
    }

    pub fn valid(&self) -> bool {
        self.valid
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CdnClient {
    ca_bundle_path: String,
}

impl CdnClient {
    pub fn new(ca_bundle_path: impl Into<String>) -> Self {
        Self {
            ca_bundle_path: ca_bundle_path.into(),
        }
    }

    pub fn ca_bundle_path(&self) -> &str {
        &self.ca_bundle_path
    }

    pub fn open_connection(&self) -> CdnConnection {
        CdnConnection::new()
    }

    pub fn build_manifest_url(
        &self,
        server: &CContentServerDirectoryServerInfo,
        depot_id: u32,
        manifest_id: u64,
        request_code: u64,
        cdn_auth_token: &str,
    ) -> Result<String, String> {
        let host = preferred_host(server).ok_or_else(|| "cdn server has no host".to_string())?;
        let mut url = format!(
            "{}://{}:{}/depot/{}/manifest/{}/5",
            if server.use_https() { "https" } else { "http" },
            host,
            server.port(),
            depot_id,
            manifest_id
        );
        if request_code != 0 {
            url.push('/');
            url.push_str(&request_code.to_string());
        }
        append_auth_query(&mut url, cdn_auth_token);
        Ok(url)
    }

    pub fn build_chunk_url(
        &self,
        server: &CContentServerDirectoryServerInfo,
        depot_id: u32,
        chunk_sha: &[u8],
        cdn_auth_token: &str,
    ) -> Result<String, String> {
        if chunk_sha.is_empty() {
            return Err("empty chunk sha".to_string());
        }
        let host = preferred_host(server).ok_or_else(|| "cdn server has no host".to_string())?;
        let mut url = format!(
            "{}://{}:{}/depot/{}/chunk/{}",
            if server.use_https() { "https" } else { "http" },
            host,
            server.port(),
            depot_id,
            hex_encode(chunk_sha)
        );
        append_auth_query(&mut url, cdn_auth_token);
        Ok(url)
    }

    pub fn build_item_def_archive_url(app_id: u32, digest: &str) -> String {
        format!(
            "https://api.steampowered.com/IGameInventory/GetItemDefArchive/v1/?appid={app_id}&digest={}",
            percent_encode_query_value(digest)
        )
    }

    pub fn fetch_manifest(
        &self,
        server: &CContentServerDirectoryServerInfo,
        depot_id: u32,
        manifest_id: u64,
        request_code: u64,
        cdn_auth_token: &str,
        timeout: Duration,
    ) -> CdnManifestResult {
        let url = match self.build_manifest_url(
            server,
            depot_id,
            manifest_id,
            request_code,
            cdn_auth_token,
        ) {
            Ok(url) => url,
            Err(error) => {
                return CdnManifestResult {
                    error,
                    ..Default::default()
                }
            }
        };
        match self.http_get(&url, timeout) {
            Ok(response) => CdnClient::validate_manifest_response(
                response.http_status,
                response.body,
                response.content_length,
            ),
            Err(error) => CdnManifestResult {
                error,
                ..Default::default()
            },
        }
    }

    pub fn fetch_chunk(
        &self,
        server: &CContentServerDirectoryServerInfo,
        depot_id: u32,
        chunk_sha: &[u8],
        cdn_auth_token: &str,
        timeout: Duration,
    ) -> CdnChunkResult {
        let url = match self.build_chunk_url(server, depot_id, chunk_sha, cdn_auth_token) {
            Ok(url) => url,
            Err(error) => {
                return CdnChunkResult {
                    error,
                    ..Default::default()
                }
            }
        };
        match self.http_get(&url, timeout) {
            Ok(response) => CdnClient::validate_chunk_response(
                response.http_status,
                response.body,
                response.content_length,
            ),
            Err(error) => CdnChunkResult {
                error,
                ..Default::default()
            },
        }
    }

    pub fn fetch_chunk_with_connection(
        &self,
        conn: &mut CdnConnection,
        server: &CContentServerDirectoryServerInfo,
        depot_id: u32,
        chunk_sha: &[u8],
        cdn_auth_token: &str,
        timeout: Duration,
    ) -> CdnChunkResult {
        let url = match self.build_chunk_url(server, depot_id, chunk_sha, cdn_auth_token) {
            Ok(url) => url,
            Err(error) => {
                return CdnChunkResult {
                    error,
                    ..Default::default()
                }
            }
        };
        let client = match self.ensure_connection(conn) {
            Ok(client) => client,
            Err(error) => {
                return CdnChunkResult {
                    error,
                    ..Default::default()
                }
            }
        };
        match self.http_get_with_client(client, &url, timeout) {
            Ok(response) => CdnClient::validate_chunk_response(
                response.http_status,
                response.body,
                response.content_length,
            ),
            Err(error) => CdnChunkResult {
                error,
                ..Default::default()
            },
        }
    }

    pub fn fetch_item_def_archive(
        &self,
        app_id: u32,
        digest: &str,
        timeout: Duration,
    ) -> Option<Vec<u8>> {
        let url = CdnClient::build_item_def_archive_url(app_id, digest);
        let response = self.http_get(&url, timeout).ok()?;
        if response.http_status != 200 {
            return None;
        }
        Some(CdnClient::strip_item_def_trailing_nul(response.body))
    }

    /// HTTP-delivered PICS appinfo URL (large appinfo the CM didn't inline).
    pub fn build_appinfo_url(http_host: &str, app_id: u32, sha: &[u8]) -> String {
        format!(
            "http://{}/appinfo/{}/sha/{}.txt.gz",
            http_host,
            app_id,
            hex_encode(sha)
        )
    }

    /// Fetch + gunzip an HTTP-delivered appinfo blob (same VDF as inline `buffer`).
    pub fn fetch_appinfo_with_connection(
        &self,
        conn: &mut CdnConnection,
        http_host: &str,
        app_id: u32,
        sha: &[u8],
        timeout: Duration,
    ) -> Option<Vec<u8>> {
        if http_host.is_empty() || sha.is_empty() {
            return None;
        }
        let url = CdnClient::build_appinfo_url(http_host, app_id, sha);
        let client = self.ensure_connection(conn).ok()?;
        let response = self.http_get_with_client(client, &url, timeout).ok()?;
        if response.http_status != 200 || response.body.is_empty() {
            return None;
        }
        Some(maybe_gunzip(response.body))
    }

    pub fn validate_manifest_response(
        http_status: i32,
        body: Vec<u8>,
        content_length: Option<u64>,
    ) -> CdnManifestResult {
        if http_status != 200 {
            return CdnManifestResult {
                http_status,
                error: format!("non-200 HTTP status ({http_status})"),
                ..Default::default()
            };
        }
        if let Some(expected) = content_length {
            if body.len() as u64 != expected {
                return CdnManifestResult {
                    http_status,
                    error: "manifest body truncated (length mismatch)".to_string(),
                    ..Default::default()
                };
            }
        }
        let Some(raw_manifest) = unzip_first_entry(&body) else {
            return CdnManifestResult {
                http_status,
                error: "manifest unzip failed".to_string(),
                ..Default::default()
            };
        };
        CdnManifestResult {
            raw_manifest,
            error: String::new(),
            http_status,
        }
    }

    pub fn validate_chunk_response(
        http_status: i32,
        body: Vec<u8>,
        content_length: Option<u64>,
    ) -> CdnChunkResult {
        if http_status != 200 {
            return CdnChunkResult {
                http_status,
                error: format!("non-200 HTTP status ({http_status})"),
                ..Default::default()
            };
        }
        if let Some(expected) = content_length {
            if body.len() as u64 != expected {
                return CdnChunkResult {
                    http_status,
                    error: "chunk body truncated (length mismatch)".to_string(),
                    ..Default::default()
                };
            }
        }
        CdnChunkResult {
            data: body,
            error: String::new(),
            http_status,
        }
    }

    pub fn validate_connection(conn: &CdnConnection) -> Result<(), CdnChunkResult> {
        if conn.valid() {
            Ok(())
        } else {
            Err(CdnChunkResult {
                error: "cdn connection invalid".to_string(),
                ..Default::default()
            })
        }
    }

    pub fn strip_item_def_trailing_nul(mut body: Vec<u8>) -> Vec<u8> {
        if body.last() == Some(&0) {
            body.pop();
        }
        body
    }

    pub fn default_timeout() -> Duration {
        Duration::from_secs(30)
    }

    pub fn connect_timeout() -> Duration {
        Duration::from_secs(15)
    }

    fn http_get(&self, url: &str, timeout: Duration) -> Result<HttpResponse, String> {
        let client = self.http_client()?;
        self.http_get_with_client(&client, url, timeout)
    }

    fn http_get_with_client(
        &self,
        client: &reqwest::blocking::Client,
        url: &str,
        timeout: Duration,
    ) -> Result<HttpResponse, String> {
        let response = client
            .get(url)
            .timeout(timeout)
            .send()
            .map_err(|err| format!("http get: {}", err.without_url()))?;
        let http_status = response.status().as_u16() as i32;
        let content_length = response.content_length();
        let body = response
            .bytes()
            .map_err(|err| format!("http body: {}", err.without_url()))?
            .to_vec();
        Ok(HttpResponse {
            http_status,
            content_length,
            body,
        })
    }

    fn http_client(&self) -> Result<reqwest::blocking::Client, String> {
        let mut builder = reqwest::blocking::Client::builder()
            .user_agent(USER_AGENT)
            .connect_timeout(CdnClient::connect_timeout());
        if !self.ca_bundle_path.is_empty() {
            let pem =
                fs::read(&self.ca_bundle_path).map_err(|err| format!("read CA bundle: {err}"))?;
            let certs = reqwest::Certificate::from_pem_bundle(&pem)
                .map_err(|err| format!("parse CA bundle: {err}"))?;
            for cert in certs {
                builder = builder.add_root_certificate(cert);
            }
        }
        builder.build().map_err(|err| format!("http client: {err}"))
    }

    fn ensure_connection<'a>(
        &self,
        conn: &'a mut CdnConnection,
    ) -> Result<&'a reqwest::blocking::Client, String> {
        if let Err(result) = CdnClient::validate_connection(conn) {
            return Err(result.error);
        }
        if conn.client.is_none() {
            conn.client = Some(self.http_client()?);
        }
        conn.client
            .as_ref()
            .ok_or_else(|| "cdn connection not initialized".to_string())
    }
}

/// Build the bounded blocking client used by the pre-flight CDN reachability probe.
///
/// reqwest's blocking client resolves DNS, connects, negotiates TLS and reads the response headers
/// on its own runtime, and the per-request timeout bounds that whole exchange: a host that
/// swallows packets or whose DNS lookup hangs inside `getaddrinfo` can burn the timeout but cannot
/// stall the caller (the raw `TcpStream` + `ToSocketAddrs` probe this replaced could hang in the
/// resolver indefinitely). A single client is `Send + Sync + Clone`, so every probe thread shares
/// it; CA-bundle handling mirrors [`CdnClient::http_client`].
pub fn probe_http_client(
    ca_bundle_path: &str,
    timeout: Duration,
) -> Result<reqwest::blocking::Client, String> {
    let mut builder = reqwest::blocking::Client::builder()
        .user_agent(USER_AGENT)
        .connect_timeout(timeout)
        // Reachability is the first answer: never chase a redirect onto another host.
        .redirect(reqwest::redirect::Policy::none());
    if !ca_bundle_path.is_empty() {
        let pem = fs::read(ca_bundle_path).map_err(|err| format!("read CA bundle: {err}"))?;
        let certs = reqwest::Certificate::from_pem_bundle(&pem)
            .map_err(|err| format!("parse CA bundle: {err}"))?;
        for cert in certs {
            builder = builder.add_root_certificate(cert);
        }
    }
    builder.build().map_err(|err| format!("http client: {err}"))
}

struct HttpResponse {
    http_status: i32,
    content_length: Option<u64>,
    body: Vec<u8>,
}

// ─────────────────────────────────────────────────────────────────────────────────────────────
// Async fetch client (B2b) — the depot chunk-download fetch layer ONLY.
//
// The blocking `CdnClient` above is UNCHANGED and still owns manifest fetches and the
// single-connection depot path. This async client is used only by the parallel depot writer's fetch
// driver, which keeps many lightweight requests in flight on one tokio current-thread runtime. A
// SINGLE pooled `reqwest::Client` is shared by every in-flight request so "many concurrent" reuses
// keep-alive connections instead of opening thousands (`pool_max_idle_per_host` matches the per-host
// concurrency cap). URL formation and the 200/content-length validation are shared with the blocking
// client (`build_chunk_url`) so the two paths fetch byte-identically.
// ─────────────────────────────────────────────────────────────────────────────────────────────

/// Classified fetch failure so the fetch driver can back off proportionally (429/5xx/timeout/reset
/// shrink the window + cool the host harder than a one-off protocol error).
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FetchFailKind {
    Timeout,
    RateLimited,
    ServerFault,
    Connect,
    /// 401/403: the CDN rejected the request's credentials (expired/missing CDN auth
    /// token). The depot engine retries the host once with a freshly requested token;
    /// other stores treat it like `Other`.
    Auth,
    Other,
}

/// 401/403 — CDN auth-token rejection (see JavaSteam `DepotDownloader`'s 401/403 handling).
pub fn auth_status(status: i32) -> bool {
    status == 401 || status == 403
}

/// Classify a rejected HTTP status for retry/backoff decisions (shared by the async
/// fetch paths: 429, 5xx, 401/403, everything else).
pub fn classify_rejected_status(status: i32) -> FetchFailKind {
    if status == 429 {
        FetchFailKind::RateLimited
    } else if (500..600).contains(&status) {
        FetchFailKind::ServerFault
    } else if auth_status(status) {
        FetchFailKind::Auth
    } else {
        FetchFailKind::Other
    }
}

#[derive(Clone, Debug)]
pub struct AsyncFetchError {
    pub message: String,
    pub kind: FetchFailKind,
}

/// Hard cap for one whole-body response: a CDN that omits or lies about
/// Content-Length must not make us buffer an unbounded body (OOM). Real chunks
/// and whole-body items are far below this.
pub(crate) const MAX_WHOLE_BODY_BYTES: u64 = 128 * 1024 * 1024;

/// Max silence between body pieces on a chunk fetch before the connection is declared dead.
/// This complements reqwest's whole-request deadline: a stalled body can rotate sooner than the
/// full request timeout, while continuously arriving pieces keep resetting this idle timer.
/// Eight seconds leaves room for the multi-second RTT spikes seen on a busy link.
pub(crate) const CHUNK_BODY_IDLE_TIMEOUT: std::time::Duration =
    std::time::Duration::from_secs(8);

/// Read a response body incrementally, rejecting it as soon as it exceeds `cap`.
/// Prefer this over `response.bytes()` for any server-supplied body.
/// `idle` bounds the wait between pieces, NOT the whole body — a slow link moving
/// bytes steadily must never hit a total-transfer deadline.
pub(crate) async fn read_body_capped(
    mut response: reqwest::Response,
    cap: u64,
    idle: Option<Duration>,
) -> Result<Vec<u8>, AsyncFetchError> {
    if let Some(len) = response.content_length() {
        if len > cap {
            return Err(AsyncFetchError {
                message: format!("response too large ({len} bytes exceeds cap)"),
                kind: FetchFailKind::ServerFault,
            });
        }
    }
    let mut body = Vec::new();
    let mut offset: u64 = 0;
    loop {
        let piece = match idle {
            Some(limit) => match tokio::time::timeout(limit, response.chunk()).await {
                Ok(res) => res,
                Err(_) => {
                    return Err(AsyncFetchError {
                        message: format!("http body: idle timeout at offset {offset}"),
                        kind: FetchFailKind::Timeout,
                    });
                }
            },
            None => response.chunk().await,
        };
        match piece {
            Ok(Some(piece)) => {
                offset += piece.len() as u64;
                body.extend_from_slice(&piece);
                if body.len() as u64 > cap {
                    return Err(AsyncFetchError {
                        message: "response too large (body exceeds cap)".to_string(),
                        kind: FetchFailKind::ServerFault,
                    });
                }
            }
            Ok(None) => break,
            Err(err) => {
                let kind = if err.is_timeout() {
                    FetchFailKind::Timeout
                } else {
                    FetchFailKind::Other
                };
                return Err(AsyncFetchError {
                    message: format!("http body: {}", err.without_url()),
                    kind,
                });
            }
        }
    }
    Ok(body)
}

/// One pooled async client shared by all in-flight chunk fetches for a depot.
pub struct AsyncCdnClient {
    client: reqwest::Client,
}

impl AsyncCdnClient {
    /// Borrow the pooled reqwest client (the CDN probe makes its own ad-hoc requests through the
    /// same TLS/pool configuration).
    pub fn raw(&self) -> &reqwest::Client {
        &self.client
    }

    /// Build the shared pooled client. `pool_max_idle_per_host` is set to the per-host concurrency
    /// cap so concurrent requests to one CDN host reuse keep-alive connections. CA-bundle handling
    /// mirrors the blocking client exactly.
    pub fn new(ca_bundle_path: &str, pool_max_idle_per_host: usize) -> Result<Self, String> {
        let mut builder = reqwest::Client::builder()
            .user_agent(USER_AGENT)
            .connect_timeout(CdnClient::connect_timeout())
            .pool_max_idle_per_host(pool_max_idle_per_host.max(1))
            .pool_idle_timeout(Duration::from_secs(90));
        if !ca_bundle_path.is_empty() {
            let pem =
                fs::read(ca_bundle_path).map_err(|err| format!("read CA bundle: {err}"))?;
            let certs = reqwest::Certificate::from_pem_bundle(&pem)
                .map_err(|err| format!("parse CA bundle: {err}"))?;
            for cert in certs {
                builder = builder.add_root_certificate(cert);
            }
        }
        let client = builder
            .build()
            .map_err(|err| format!("http client: {err}"))?;
        Ok(Self { client })
    }

    /// Fetch ONE chunk from a pre-built URL (a single attempt; the caller owns retry/rotation).
    /// Returns the validated raw (still-encrypted, still-compressed) bytes, or a classified error.
    pub async fn fetch_url_async(
        &self,
        url: &str,
        timeout: Duration,
    ) -> Result<Vec<u8>, AsyncFetchError> {
        self.fetch_url_async_with_timing(url, timeout, None, MAX_WHOLE_BODY_BYTES)
            .await
    }

    /// Optional phase timing for diagnosing a slow Steam chunk without logging its signed URL.
    pub async fn fetch_url_async_with_timing(
        &self,
        url: &str,
        timeout: Duration,
        headers_elapsed: Option<&AtomicU64>,
        cap: u64,
    ) -> Result<Vec<u8>, AsyncFetchError> {
        let started = Instant::now();
        let response = match self.client.get(url).timeout(timeout).send().await {
            Ok(response) => response,
            Err(err) => {
                let kind = if err.is_timeout() {
                    FetchFailKind::Timeout
                } else if err.is_connect() {
                    FetchFailKind::Connect
                } else {
                    FetchFailKind::Other
                };
                return Err(AsyncFetchError {
                    // without_url(): reqwest embeds the request URL in Display; signed
                    // CDN query credentials must not reach logs or error_slot.
                    message: format!("http get: {}", err.without_url()),
                    kind,
                });
            }
        };
        if let Some(elapsed) = headers_elapsed {
            elapsed.store(
                started.elapsed().as_millis().max(1).min(u64::MAX as u128) as u64,
                Ordering::Relaxed,
            );
        }
        let status = response.status().as_u16() as i32;
        if status != 200 {
            return Err(AsyncFetchError {
                message: format!("non-200 HTTP status ({status})"),
                kind: classify_rejected_status(status),
            });
        }
        let content_length = response.content_length();
        let body = match read_body_capped(
            response,
            cap.min(MAX_WHOLE_BODY_BYTES),
            Some(CHUNK_BODY_IDLE_TIMEOUT),
        )
        .await
        {
            Ok(body) => body,
            Err(err) => return Err(err),
        };
        if let Some(expected) = content_length {
            if body.len() as u64 != expected {
                return Err(AsyncFetchError {
                    message: "chunk body truncated (length mismatch)".to_string(),
                    kind: FetchFailKind::ServerFault,
                });
            }
        }
        Ok(body)
    }
}

impl CdnChunkResult {
    pub fn ok(&self) -> bool {
        self.error.is_empty() && !self.data.is_empty()
    }
}

pub fn unzip_first_entry(zip: &[u8]) -> Option<Vec<u8>> {
    if zip.len() < 30 || read_u32(zip, 0)? != 0x0403_4b50 {
        return None;
    }
    let flags = read_u16(zip, 6)?;
    let method = read_u16(zip, 8)?;
    let comp_size = read_u32(zip, 18)? as usize;
    let uncomp_size = read_u32(zip, 22)? as usize;
    let name_len = read_u16(zip, 26)? as usize;
    let extra_len = read_u16(zip, 28)? as usize;

    if (flags & 0x08) != 0 {
        return None;
    }

    let data_off = 30usize.checked_add(name_len)?.checked_add(extra_len)?;
    if data_off.checked_add(comp_size)? > zip.len() {
        return None;
    }
    let data = &zip[data_off..data_off + comp_size];

    match method {
        0 => Some(data.to_vec()),
        8 => {
            let mut out = Vec::with_capacity(uncomp_size);
            DeflateDecoder::new(data).read_to_end(&mut out).ok()?;
            Some(out)
        }
        _ => None,
    }
}

/// Gunzip; pass through already-inflated bytes (edge caches may decompress).
pub fn maybe_gunzip(body: Vec<u8>) -> Vec<u8> {
    if body.len() >= 2 && body[0] == 0x1f && body[1] == 0x8b {
        let mut out = Vec::new();
        if GzDecoder::new(&body[..]).read_to_end(&mut out).is_ok() && !out.is_empty() {
            return out;
        }
    }
    body
}

pub fn hex_encode(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

/// The hostname a CDN request actually dials: `vhost` when non-empty, else `host`.
///
/// The URL builders and the pre-flight probe must agree on this rule; probing `host` while the
/// download requests `vhost` (or the other way round) would measure a different machine.
pub fn preferred_host(server: &CContentServerDirectoryServerInfo) -> Option<&str> {
    if !server.vhost.is_empty() {
        Some(&server.vhost)
    } else if !server.host.is_empty() {
        Some(&server.host)
    } else {
        None
    }
}

fn append_auth_query(url: &mut String, cdn_auth_token: &str) {
    if cdn_auth_token.is_empty() {
        return;
    }
    url.push('?');
    url.push_str(cdn_auth_token.strip_prefix('?').unwrap_or(cdn_auth_token));
}

fn percent_encode_query_value(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for byte in value.bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(byte as char);
            }
            _ => {
                const HEX: &[u8; 16] = b"0123456789ABCDEF";
                out.push('%');
                out.push(HEX[(byte >> 4) as usize] as char);
                out.push(HEX[(byte & 0x0f) as usize] as char);
            }
        }
    }
    out
}

fn read_u16(buf: &[u8], off: usize) -> Option<u16> {
    Some(u16::from_le_bytes(buf.get(off..off + 2)?.try_into().ok()?))
}

fn read_u32(buf: &[u8], off: usize) -> Option<u32> {
    Some(u32::from_le_bytes(buf.get(off..off + 4)?.try_into().ok()?))
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::{write::DeflateEncoder, Compression};
    use std::io::Write;

    #[test]
    fn timed_chunk_fetch_cannot_raise_the_hard_response_cap() {
        // Declare an oversized body without sending it. The client must reject the headers
        // immediately, even when its caller supplies a larger cap.
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            stream
                .set_read_timeout(Some(Duration::from_secs(2)))
                .unwrap();
            let mut request = [0u8; 2048];
            let _ = stream.read(&mut request);
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                MAX_WHOLE_BODY_BYTES + 1
            )
            .unwrap();
        });
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let error = rt.block_on(async {
            let client = AsyncCdnClient {
                client: reqwest::Client::builder().no_proxy().build().unwrap(),
            };
            client
                .fetch_url_async_with_timing(
                    &format!("http://{addr}/chunk"),
                    Duration::from_secs(2),
                    None,
                    u64::MAX,
                )
                .await
                .unwrap_err()
        });
        server.join().unwrap();
        assert_eq!(error.kind, FetchFailKind::ServerFault);
        assert!(
            error.message.starts_with("response too large"),
            "{}",
            error.message
        );
    }

    #[test]
    fn timed_chunk_fetch_preserves_a_smaller_caller_cap() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            stream
                .set_read_timeout(Some(Duration::from_secs(2)))
                .unwrap();
            let mut request = [0u8; 2048];
            let _ = stream.read(&mut request);
            stream
                .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\ndata")
                .unwrap();
        });
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let error = rt.block_on(async {
            let client = AsyncCdnClient {
                client: reqwest::Client::builder().no_proxy().build().unwrap(),
            };
            client
                .fetch_url_async_with_timing(
                    &format!("http://{addr}/chunk"),
                    Duration::from_secs(2),
                    None,
                    3,
                )
                .await
                .unwrap_err()
        });
        server.join().unwrap();
        assert_eq!(error.kind, FetchFailKind::ServerFault);
        assert!(
            error.message.starts_with("response too large"),
            "{}",
            error.message
        );
    }

    #[test]
    fn preferred_host_dials_the_vhost_when_the_directory_sets_one() {
        let mut server = CContentServerDirectoryServerInfo::default();
        assert_eq!(preferred_host(&server), None, "no hostname to dial");
        server.host = "cache9-hkg1.steamcontent.com".to_string();
        assert_eq!(
            preferred_host(&server),
            Some("cache9-hkg1.steamcontent.com")
        );
        // A directory entry can name a vhost (the TLS/HTTP name) over a different host (the
        // address). Requests go to the vhost, so the probe must dial and report the same name.
        server.vhost = "steam.china-partner.example".to_string();
        assert_eq!(
            preferred_host(&server),
            Some("steam.china-partner.example"),
            "vhost wins over host"
        );
    }

    #[test]
    fn classifies_rejected_status_for_retry_policy() {
        assert_eq!(classify_rejected_status(401), FetchFailKind::Auth);
        assert_eq!(classify_rejected_status(403), FetchFailKind::Auth);
        assert_eq!(classify_rejected_status(429), FetchFailKind::RateLimited);
        assert_eq!(classify_rejected_status(500), FetchFailKind::ServerFault);
        assert_eq!(classify_rejected_status(503), FetchFailKind::ServerFault);
        assert_eq!(classify_rejected_status(599), FetchFailKind::ServerFault);
        assert_eq!(classify_rejected_status(404), FetchFailKind::Other);
        assert!(auth_status(401) && auth_status(403));
        assert!(!auth_status(404) && !auth_status(503));
    }

    #[test]
    fn extracts_stored_zip_entry() {
        let zip = zip_with_entry(0, b"manifest bytes");
        assert_eq!(unzip_first_entry(&zip), Some(b"manifest bytes".to_vec()));
    }

    #[test]
    fn extracts_deflated_zip_entry() {
        let mut encoder = DeflateEncoder::new(Vec::new(), Compression::default());
        encoder.write_all(b"manifest bytes").unwrap();
        let deflated = encoder.finish().unwrap();
        let zip = zip_with_compressed_entry(8, &deflated, b"manifest bytes".len() as u32);
        assert_eq!(unzip_first_entry(&zip), Some(b"manifest bytes".to_vec()));
    }

    #[test]
    fn rejects_data_descriptor_zip_entry() {
        let mut zip = zip_with_entry(0, b"x");
        zip[6] = 0x08;
        assert_eq!(unzip_first_entry(&zip), None);
    }

    #[test]
    fn hex_encodes_lowercase() {
        assert_eq!(hex_encode(&[0, 1, 0xab, 0xff]), "0001abff");
    }

    #[test]
    fn builds_http_appinfo_url() {
        assert_eq!(
            CdnClient::build_appinfo_url("cache1.steamcontent.com", 601150, &[0xab, 0xcd, 0x01]),
            "http://cache1.steamcontent.com/appinfo/601150/sha/abcd01.txt.gz"
        );
    }

    #[test]
    fn gunzips_gzip_and_passes_through_plain_vdf() {
        use flate2::{write::GzEncoder, Compression};
        use std::io::Write;
        let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
        encoder.write_all(b"\"appinfo\"{}").unwrap();
        let gz = encoder.finish().unwrap();
        assert_eq!(maybe_gunzip(gz), b"\"appinfo\"{}");
        // Already-inflated payload (gzip magic absent) is returned verbatim.
        assert_eq!(maybe_gunzip(b"\"appinfo\"{}".to_vec()), b"\"appinfo\"{}");
    }

    #[test]
    fn builds_manifest_and_chunk_urls_like_cpp() {
        let client = CdnClient::new("/cacert.pem");
        let server = CContentServerDirectoryServerInfo {
            host: "edge.steamcontent.com".into(),
            vhost: "cdn.example".into(),
            https_support: "mandatory".into(),
            ..Default::default()
        };
        assert_eq!(
            client
                .build_manifest_url(&server, 100, 200, 300, "?token=abc")
                .unwrap(),
            "https://cdn.example:443/depot/100/manifest/200/5/300?token=abc"
        );
        assert_eq!(
            client
                .build_chunk_url(&server, 100, &[0xab, 0xcd], "token=abc")
                .unwrap(),
            "https://cdn.example:443/depot/100/chunk/abcd?token=abc"
        );
        assert_eq!(client.ca_bundle_path(), "/cacert.pem");
        assert_eq!(CdnClient::default_timeout(), Duration::from_secs(30));
        assert_eq!(CdnClient::connect_timeout(), Duration::from_secs(15));
    }

    #[test]
    fn validates_http_status_lengths_and_manifest_zip() {
        let zip = zip_with_entry(0, b"manifest bytes");
        let ok = CdnClient::validate_manifest_response(200, zip.clone(), Some(zip.len() as u64));
        assert!(ok.ok());
        assert_eq!(ok.raw_manifest, b"manifest bytes");

        let short = CdnClient::validate_manifest_response(200, zip, Some(999));
        assert_eq!(short.error, "manifest body truncated (length mismatch)");

        let chunk = CdnClient::validate_chunk_response(200, vec![1, 2, 3], Some(3));
        assert!(chunk.ok());
        assert_eq!(
            CdnClient::validate_chunk_response(404, vec![], None).error,
            "non-200 HTTP status (404)"
        );
        assert_eq!(
            CdnClient::validate_manifest_response(401, vec![], None).error,
            "non-200 HTTP status (401)"
        );
    }

    #[test]
    fn itemdef_url_escapes_digest_and_strips_nul() {
        assert_eq!(
            CdnClient::build_item_def_archive_url(480, "abc+/="),
            "https://api.steampowered.com/IGameInventory/GetItemDefArchive/v1/?appid=480&digest=abc%2B%2F%3D"
        );
        assert_eq!(
            CdnClient::strip_item_def_trailing_nul(b"[{\"x\":1}]\0".to_vec()),
            b"[{\"x\":1}]"
        );
    }

    #[test]
    fn persistent_connection_state_matches_cpp_validity_contract() {
        assert!(CdnClient::validate_connection(&CdnConnection::new()).is_ok());
        assert_eq!(
            CdnClient::validate_connection(&CdnConnection::invalid())
                .unwrap_err()
                .error,
            "cdn connection invalid"
        );
    }

    #[test]
    fn persistent_connection_lazily_initializes_and_reuses_client() {
        let client = CdnClient::new("");
        let server = CContentServerDirectoryServerInfo {
            host: "127.0.0.1".into(),
            ..Default::default()
        };
        let mut conn = client.open_connection();
        assert!(conn.client.is_none());

        let _ = client.fetch_chunk_with_connection(
            &mut conn,
            &server,
            100,
            &[0xab, 0xcd],
            "",
            Duration::from_millis(50),
        );
        assert!(conn.client.is_some());

        let first_client = conn
            .client
            .as_ref()
            .map(|inner| inner as *const reqwest::blocking::Client)
            .unwrap();
        let _ = client.fetch_chunk_with_connection(
            &mut conn,
            &server,
            100,
            &[0xab, 0xcd],
            "",
            Duration::from_millis(50),
        );
        let second_client = conn
            .client
            .as_ref()
            .map(|inner| inner as *const reqwest::blocking::Client)
            .unwrap();
        assert_eq!(first_client, second_client);
    }

    fn zip_with_entry(method: u16, data: &[u8]) -> Vec<u8> {
        zip_with_compressed_entry(method, data, data.len() as u32)
    }

    fn zip_with_compressed_entry(method: u16, data: &[u8], uncomp_size: u32) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&0x0403_4b50u32.to_le_bytes());
        out.extend_from_slice(&20u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&method.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u32.to_le_bytes());
        out.extend_from_slice(&(data.len() as u32).to_le_bytes());
        out.extend_from_slice(&uncomp_size.to_le_bytes());
        out.extend_from_slice(&1u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(b"x");
        out.extend_from_slice(data);
        out
    }
}
