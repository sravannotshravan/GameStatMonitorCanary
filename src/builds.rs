//! Canary's updater. Every push is built on GitHub and published as `canary-<number>`. When the
//! button is pressed, this looks for a newer one; pressed again, it downloads that installer,
//! checks it against the hash GitHub lists, and runs it over this copy. Nothing happens by itself.

use std::ptr::{null, null_mut};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use windows_sys::Win32::Networking::WinHttp::*;
use windows_sys::Win32::Security::Cryptography::{BCRYPT_SHA256_ALG_HANDLE, BCryptHash};

use crate::sources::json_text_fields;
use crate::win::{self, wide};

const REPO: &str = "sravannotshravan/GameStatMonitorCanary";
const SETUP: &str = "GameStatMonitor-Canary-Setup.exe";
/// Set by the GitHub build. A copy built elsewhere has none, and any published build may replace it.
const MINE: Option<&str> = option_env!("GSM_BUILD");
/// How long a result stays on the button.
const SHOWN: Duration = Duration::from_secs(8);
const MAX_SIZE: usize = 100 << 20;

#[derive(Clone, PartialEq, Debug)]
struct Build {
    number: u32,
    sha256: String,
}

#[derive(Clone, PartialEq, Debug, Default)]
enum State {
    #[default]
    Idle,
    Checking,
    /// A result to show for a while.
    Said(String, Instant),
    Newer(Build),
    Downloading(usize),
    /// The installer closes this app; if it is still here much later, something went wrong.
    Installing(Instant),
}

#[derive(Default)]
pub struct Builds(Arc<Mutex<State>>);

impl Builds {
    /// The button's text, and whether a newer build is waiting.
    pub fn label(&self) -> (String, bool) {
        match &*self.0.lock().unwrap() {
            State::Checking => ("Checking…".into(), false),
            State::Said(s, t) if t.elapsed() < SHOWN => (s.clone(), false),
            State::Newer(b) => (format!("Install build {}", b.number), true),
            State::Downloading(pct) => (format!("Downloading {pct}%"), true),
            State::Installing(t) if t.elapsed() < Duration::from_secs(90) => ("Installing…".into(), true),
            _ => ("Check for updates".into(), false),
        }
    }

    /// Checks, or installs the newer build that was found. `busy` is a reason not to close the app.
    pub fn press(&self, busy: Option<&str>) {
        let mut s = self.0.lock().unwrap();
        let state = self.0.clone();
        match s.clone() {
            State::Checking | State::Downloading(_) => {}
            State::Installing(t) if t.elapsed() < Duration::from_secs(90) => {}
            State::Newer(b) => {
                if let Some(why) = busy {
                    *s = said(why);
                    return;
                }
                *s = State::Downloading(0);
                std::thread::spawn(move || {
                    win::background_thread();
                    let next = match install(&b, |pct| *state.lock().unwrap() = State::Downloading(pct)) {
                        Ok(()) => State::Installing(Instant::now()),
                        Err(why) => said(why),
                    };
                    *state.lock().unwrap() = next;
                });
            }
            _ => {
                *s = State::Checking;
                std::thread::spawn(move || {
                    win::background_thread();
                    let list = get("api.github.com", &format!("/repos/{REPO}/releases?per_page=10"), |_| {});
                    let next = match list {
                        Some(json) => offer(newest(&String::from_utf8_lossy(&json)), MINE.and_then(|n| n.parse().ok())),
                        None => said("Couldn't check"),
                    };
                    *state.lock().unwrap() = next;
                });
            }
        }
    }
}

fn said(s: &str) -> State {
    State::Said(s.into(), Instant::now())
}

fn offer(newest: Option<Build>, mine: Option<u32>) -> State {
    match (newest, mine) {
        (Some(b), Some(m)) if b.number <= m => said(&format!("Build {m} is newest")),
        (Some(b), _) => State::Newer(b),
        (None, _) => said("No builds found"),
    }
}

/// The highest numbered build that has an installer with a hash.
fn newest(json: &str) -> Option<Build> {
    let (mut number, mut setup) = (None, false);
    let mut best: Option<Build> = None;
    for (key, value) in json_text_fields(json) {
        match key.as_str() {
            "tag_name" => (number, setup) = (value.strip_prefix("canary-").and_then(|n| n.parse().ok()), false),
            "name" => setup = value == SETUP,
            "digest" if setup => {
                if let (Some(n), Some(h)) = (number, value.strip_prefix("sha256:")) {
                    if best.as_ref().is_none_or(|b| n > b.number) {
                        best = Some(Build { number: n, sha256: h.to_lowercase() });
                    }
                }
            }
            _ => {}
        }
    }
    best
}

fn install(b: &Build, progress: impl FnMut(usize)) -> Result<(), &'static str> {
    let data = get("github.com", &format!("/{REPO}/releases/download/canary-{}/{SETUP}", b.number), progress).ok_or("Download failed")?;
    if sha256(&data).as_deref() != Some(&b.sha256) {
        return Err("Download damaged");
    }
    let file = std::env::temp_dir().join(format!("GameStatMonitor-Canary-Setup-{}.exe", b.number));
    std::fs::write(&file, &data).map_err(|_| "Couldn't save it")?;
    let here = std::env::current_exe().ok().and_then(|e| e.parent().map(|d| d.to_path_buf())).ok_or("Couldn't install")?;
    // Shows its progress, replaces this copy, and opens it again (`Reopen` in setup.iss).
    std::process::Command::new(&file)
        .args(["/SILENT", "/NORESTART", "/REOPEN=1"])
        .arg(format!("/DIR={}", here.display()))
        .spawn()
        .map(|_| ())
        .map_err(|_| "Windows blocked it")
}

fn sha256(data: &[u8]) -> Option<String> {
    let mut out = [0u8; 32];
    let ok = unsafe { BCryptHash(BCRYPT_SHA256_ALG_HANDLE, null(), 0, data.as_ptr(), u32::try_from(data.len()).ok()?, out.as_mut_ptr(), 32) } == 0;
    ok.then(|| out.iter().map(|b| format!("{b:02x}")).collect())
}

struct Handle(*mut std::ffi::c_void);
impl Handle {
    fn new(h: *mut std::ffi::c_void) -> Option<Handle> {
        (!h.is_null()).then_some(Handle(h))
    }
}
impl Drop for Handle {
    fn drop(&mut self) {
        unsafe {
            WinHttpCloseHandle(self.0);
        }
    }
}

/// Downloads over HTTPS, following redirects (Windows never follows one to plain HTTP).
/// `progress` gets percentages.
fn get(host: &str, path: &str, mut progress: impl FnMut(usize)) -> Option<Vec<u8>> {
    unsafe {
        let session = Handle::new(WinHttpOpen(wide("GameStatMonitor").as_ptr(), WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY, null(), null(), 0))?;
        WinHttpSetTimeouts(session.0, 8000, 8000, 15000, 15000);
        let conn = Handle::new(WinHttpConnect(session.0, wide(host).as_ptr(), INTERNET_DEFAULT_HTTPS_PORT, 0))?;
        let req = Handle::new(WinHttpOpenRequest(conn.0, wide("GET").as_ptr(), wide(path).as_ptr(), null(), null(), null(), WINHTTP_FLAG_SECURE))?;
        if WinHttpSendRequest(req.0, null(), 0, null(), 0, 0, 0) == 0 || WinHttpReceiveResponse(req.0, null_mut()) == 0 {
            return None;
        }
        let number = |what: u32| {
            let (mut n, mut size) = (0u32, 4u32);
            (WinHttpQueryHeaders(req.0, what | WINHTTP_QUERY_FLAG_NUMBER, null(), (&raw mut n).cast(), &mut size, null_mut()) != 0).then_some(n as usize)
        };
        if number(WINHTTP_QUERY_STATUS_CODE) != Some(200) {
            return None;
        }
        let total = number(WINHTTP_QUERY_CONTENT_LENGTH);
        let mut data = Vec::new();
        let mut buf = vec![0u8; 64 << 10];
        loop {
            let mut n = 0u32;
            if WinHttpReadData(req.0, buf.as_mut_ptr().cast(), buf.len() as u32, &mut n) == 0 || data.len() > MAX_SIZE {
                return None;
            }
            if n == 0 {
                break;
            }
            data.extend_from_slice(&buf[..n as usize]);
            if let Some(t) = total.filter(|t| *t > 0) {
                progress((data.len() * 100 / t).min(100));
            }
        }
        total.is_none_or(|t| t == data.len()).then_some(data)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const LIST: &str = r#"[
        {"url":"u","author":{"login":"someone"},"tag_name":"canary-9","name":"Build 9","assets":[
            {"name":"GameStatMonitor-Canary.apk","label":"","size":5,"digest":"sha256:aa"},
            {"name":"GameStatMonitor-Canary-Setup.exe","label":null,"uploader":{"login":"bot"},"size":7,"digest":"sha256:BB9"}],"body":"x"},
        {"tag_name":"canary-12","name":"Build 12","assets":[
            {"name":"GameStatMonitor-Canary-Setup.exe","digest":"sha256:cc12"}]},
        {"tag_name":"canary-13","name":"Still uploading","assets":[{"name":"GameStatMonitor-Canary-Setup.exe","digest":null}]},
        {"tag_name":"v99.0.0","name":"Something else","assets":[{"name":"GameStatMonitor-Canary-Setup.exe","digest":"sha256:dd"}]}]"#;

    #[test]
    fn finds_the_newest_complete_build() {
        assert_eq!(newest(LIST), Some(Build { number: 12, sha256: "cc12".into() }));
        assert_eq!(newest("[]"), None);
        assert_eq!(newest("<html>rate limited"), None);
    }

    #[test]
    fn offers_only_newer_builds() {
        let b = || Some(Build { number: 12, sha256: String::new() });
        assert!(matches!(offer(b(), Some(11)), State::Newer(_)));
        assert!(matches!(offer(b(), None), State::Newer(_))); // built by hand
        assert!(matches!(offer(b(), Some(12)), State::Said(..)));
        assert!(matches!(offer(b(), Some(13)), State::Said(..)));
        assert!(matches!(offer(None, None), State::Said(..)));
    }

    #[test]
    fn hashes_like_everyone_else() {
        assert_eq!(sha256(b"abc").as_deref(), Some("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
    }
}
