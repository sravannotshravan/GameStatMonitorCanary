//! Experimental: sends live stats to the Android app over the local network. Off by default.
//!
//! Text lines over TCP, one connection per phone:
//!
//! ```text
//! PC     GSM1 <nonce>        a new random number for every connection
//! phone  GSM1 <proof>        HMAC-SHA256 of the nonce, keyed with the pairing code, in hex
//! PC     OK                  or `NO code`, `NO version`, `NO busy`, then closes
//! PC     {"v":1,…}           one JSON object per line, about 4 a second
//! PC     {"v":1,"icon":…}    the game's icon, once per game and phone
//! ```
//!
//! The code itself is never sent. Nothing after the proof is read, so a phone can't ask for or
//! control anything. The stats are not encrypted. A change that old phone apps can't read needs
//! a new number in `GSM1` and `"v"`; adding a field does not.

use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::ptr::null_mut;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

use sysinfo::Networks;
use windows_sys::Win32::Security::Cryptography::*;

use crate::win;

pub const VERSION: u32 = 1;
pub const DEFAULT_PORT: u16 = 47810;
const MAX_PHONES: usize = 4;
/// Letters and digits that can't be mistaken for each other (no 0, 1, I, L, O).
const LETTERS: &[u8; 31] = b"23456789ABCDEFGHJKMNPQRSTUVWXYZ";
const CODE_LEN: usize = 8;

#[derive(Default)]
struct Shared {
    stop: AtomicBool,
    /// Open connections, paired or not.
    open: AtomicUsize,
    /// Paired phones being sent stats.
    phones: AtomicUsize,
    port_taken: AtomicBool,
    /// The newest message and its number, so each phone sends it once.
    latest: Mutex<(u64, Arc<str>)>,
    /// The same for the game's icon.
    icon: Mutex<(u64, Arc<str>)>,
    fresh: Condvar,
}

/// Serves until dropped.
pub struct Sender {
    pub port: u16,
    pub code: String,
    shared: Arc<Shared>,
}

impl Sender {
    pub fn start(port: u16, code: String) -> Sender {
        // Lets a test build listen on this PC only, which needs no firewall rule.
        let bind = std::env::var("GSM_PHONE_BIND").ok().and_then(|v| v.parse().ok()).unwrap_or(Ipv4Addr::UNSPECIFIED);
        let shared = Arc::new(Shared::default());
        let (sh, key) = (shared.clone(), code.clone());
        std::thread::spawn(move || {
            win::background_thread();
            while !sh.stop.load(Ordering::Relaxed) {
                match TcpListener::bind((bind, port)) {
                    Ok(l) => {
                        sh.port_taken.store(false, Ordering::Relaxed);
                        listen(&l, &sh, &key);
                    }
                    Err(_) => sh.port_taken.store(true, Ordering::Relaxed),
                }
                std::thread::sleep(Duration::from_millis(500));
            }
        });
        Sender { port, code, shared }
    }

    pub fn phones(&self) -> usize {
        self.shared.phones.load(Ordering::Relaxed)
    }

    pub fn port_taken(&self) -> bool {
        self.shared.port_taken.load(Ordering::Relaxed)
    }

    /// Sent once to every phone, also to ones that connect later.
    pub fn set_icon(&self, json: String) {
        let mut i = self.shared.icon.lock().unwrap();
        *i = (i.0 + 1, json.into());
    }

    /// Hands every paired phone one JSON object (no line breaks).
    pub fn publish(&self, json: String) {
        let mut l = self.shared.latest.lock().unwrap();
        *l = (l.0 + 1, json.into());
        self.shared.fresh.notify_all();
    }
}

impl Drop for Sender {
    fn drop(&mut self) {
        self.shared.stop.store(true, Ordering::Relaxed);
        self.shared.fresh.notify_all();
    }
}

fn listen(l: &TcpListener, sh: &Arc<Shared>, code: &str) {
    let _ = l.set_nonblocking(true);
    while !sh.stop.load(Ordering::Relaxed) {
        let Ok((stream, peer)) = l.accept() else {
            std::thread::sleep(Duration::from_millis(250));
            continue;
        };
        if stream.set_nonblocking(false).is_err() || !stream.local_addr().is_ok_and(|me| is_local(me, peer, &subnets())) {
            continue; // closes it
        }
        let _ = stream.set_write_timeout(Some(Duration::from_secs(3)));
        let _ = stream.set_nodelay(true);
        if sh.open.fetch_add(1, Ordering::Relaxed) >= MAX_PHONES {
            let _ = (&stream).write_all(b"NO busy\n");
            sh.open.fetch_sub(1, Ordering::Relaxed);
            continue;
        }
        let (sh, code) = (sh.clone(), code.to_string());
        std::thread::spawn(move || {
            win::background_thread();
            if pair(&stream, &code) {
                sh.phones.fetch_add(1, Ordering::Relaxed);
                let _ = send(&stream, &sh);
                sh.phones.fetch_sub(1, Ordering::Relaxed);
            }
            sh.open.fetch_sub(1, Ordering::Relaxed);
        });
    }
}

/// Checks that the phone knows the code. Nothing but the nonce is sent before that.
fn pair(mut s: &TcpStream, code: &str) -> bool {
    let Some(nonce) = random::<16>().map(|r| hex(&r)) else { return false };
    if s.write_all(format!("GSM{VERSION} {nonce}\n").as_bytes()).is_err() {
        return false;
    }
    let Some(line) = read_line(s, Duration::from_secs(5)) else { return false };
    let answer = check(&line, code, &nonce);
    if answer != "OK" {
        std::thread::sleep(Duration::from_secs(1)); // makes guessing pointless
    }
    s.write_all(format!("{answer}\n").as_bytes()).is_ok() && answer == "OK"
}

fn check(line: &str, code: &str, nonce: &str) -> &'static str {
    let Some((version, given)) = line.split_once(' ') else { return "NO version" };
    if version != format!("GSM{VERSION}") {
        return "NO version";
    }
    match proof(code, nonce) {
        // Compared in full, so the time taken says nothing about how much was right.
        Some(want) if want.len() == given.len() && want.bytes().zip(given.bytes()).fold(0, |d, (a, b)| d | (a ^ b)) == 0 => "OK",
        _ => "NO code",
    }
}

fn send(mut s: &TcpStream, sh: &Shared) -> std::io::Result<()> {
    let mut icon_seen = 0;
    let mut seen = sh.latest.lock().unwrap().0; // start with the next one, never an old one
    loop {
        let l = sh.latest.lock().unwrap();
        let (l, _) = sh.fresh.wait_timeout_while(l, Duration::from_secs(1), |l| l.0 == seen && !sh.stop.load(Ordering::Relaxed)).unwrap();
        if sh.stop.load(Ordering::Relaxed) {
            return Ok(());
        }
        if l.0 == seen {
            continue;
        }
        seen = l.0;
        let line = format!("{}\n", l.1);
        drop(l); // a slow phone must not hold up the others
        let icon = sh.icon.lock().unwrap().clone();
        if icon.0 != icon_seen {
            icon_seen = icon.0;
            s.write_all(format!("{}\n", icon.1).as_bytes())?;
        }
        s.write_all(line.as_bytes())?;
    }
}

/// One short line, or nothing if it is too long or takes longer than `limit` in total.
fn read_line(mut s: &TcpStream, limit: Duration) -> Option<String> {
    let end = Instant::now() + limit;
    let mut line = Vec::new();
    let mut b = [0u8; 1];
    while line.len() < 100 {
        let left = end.checked_duration_since(Instant::now()).filter(|d| !d.is_zero())?;
        s.set_read_timeout(Some(left)).ok()?;
        if s.read(&mut b).ok()? == 0 {
            return None;
        }
        if b[0] == b'\n' {
            return String::from_utf8(line).ok().map(|l| l.trim_end().to_string());
        }
        line.push(b[0]);
    }
    None
}

// ---------------------------------------------------------------- local network only

type Subnet = (Ipv4Addr, u8);

fn subnets() -> Vec<Subnet> {
    let nets = Networks::new_with_refreshed_list();
    nets.iter().flat_map(|n| n.iter()).flat_map(|(_, d)| d.ip_networks()).filter_map(|n| match n.addr {
        IpAddr::V4(a) => Some((a, n.prefix)),
        _ => None,
    }).collect()
}

/// Whether the phone is on the same private network as the address it reached.
fn is_local(me: SocketAddr, peer: SocketAddr, nets: &[Subnet]) -> bool {
    let (IpAddr::V4(me), IpAddr::V4(peer)) = (me.ip(), peer.ip()) else { return false };
    if peer.is_loopback() || me == peer {
        return true;
    }
    let private = |a: Ipv4Addr| a.is_private() || a.is_link_local();
    private(me) && private(peer) && nets.iter().any(|(a, prefix)| {
        let mask = u32::MAX.checked_shl(32 - (*prefix).min(32) as u32).unwrap_or(0);
        *a == me && u32::from(me) & mask == u32::from(peer) & mask
    })
}

/// This PC's address on the home network, to type into the phone.
pub fn address() -> Option<Ipv4Addr> {
    // "Connecting" UDP only asks Windows which network it would use; nothing is sent. The
    // address is one reserved for documentation.
    let used = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).ok().and_then(|s| {
        s.connect((Ipv4Addr::new(192, 0, 2, 1), 9)).ok()?;
        match s.local_addr().ok()?.ip() {
            IpAddr::V4(a) => Some(a),
            _ => None,
        }
    });
    // A VPN can own the usual route; then fall back to any private address.
    used.filter(|a| a.is_private()).or_else(|| subnets().into_iter().map(|n| n.0).find(|a| a.is_private()))
}

// ---------------------------------------------------------------- pairing code

/// A new pairing code, or `None` if Windows has no random numbers to give.
pub fn new_code() -> Option<String> {
    let mut code = String::new();
    while code.len() < CODE_LEN {
        // Bytes past the last whole multiple would make some letters likelier.
        code.extend(random::<16>()?.iter().filter(|b| **b < 248).map(|b| LETTERS[*b as usize % 31] as char).take(CODE_LEN - code.len()));
    }
    Some(code)
}

/// The code as typed or stored, without spaces, dashes or case. `None` if it isn't one.
pub fn clean_code(s: &str) -> Option<String> {
    let c: String = s.chars().filter(|c| !c.is_whitespace() && *c != '-').map(|c| c.to_ascii_uppercase()).collect();
    (c.len() == CODE_LEN && c.bytes().all(|b| LETTERS.contains(&b))).then_some(c)
}

/// `ABCD-EFGH`, easier to read and type.
pub fn show_code(c: &str) -> String {
    c.split_at_checked(CODE_LEN / 2).map(|(a, b)| format!("{a}-{b}")).unwrap_or_default()
}

/// What the QR code says; the phone app reads the same two things people can type.
pub fn qr_text(address: &str, port: u16, code: &str) -> String {
    format!("GSM{VERSION}:{address}:{port}:{code}")
}

fn random<const N: usize>() -> Option<[u8; N]> {
    let mut b = [0u8; N];
    (unsafe { BCryptGenRandom(null_mut(), b.as_mut_ptr(), N as u32, BCRYPT_USE_SYSTEM_PREFERRED_RNG) } == 0).then_some(b)
}

fn proof(code: &str, nonce: &str) -> Option<String> {
    let mut out = [0u8; 32];
    let ok = unsafe { BCryptHash(BCRYPT_HMAC_SHA256_ALG_HANDLE, code.as_ptr(), code.len() as u32, nonce.as_ptr(), nonce.len() as u32, out.as_mut_ptr(), 32) } == 0;
    ok.then(|| hex(&out))
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|b| format!("{b:02x}")).collect()
}

// ---------------------------------------------------------------- messages

/// One number on the phone's dashboard. `note` is the detail line, or why there is no value.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Reading {
    pub value: Option<f32>,
    /// Top of the graph, when the value has one (total memory, power limit).
    pub max: Option<f32>,
    /// Whose logo goes with it: `nvidia`, `amd` or `intel`.
    pub brand: Option<&'static str>,
    pub note: String,
}

impl Reading {
    pub fn new(value: Option<f32>, note: impl Into<String>) -> Reading {
        Reading { value, note: note.into(), ..Default::default() }
    }
    pub fn of(self, max: f32) -> Reading {
        Reading { max: Some(max).filter(|m| *m > 0.0), ..self }
    }
    pub fn by(self, brand: Option<&'static str>) -> Reading {
        Reading { brand, ..self }
    }
}

#[derive(Default)]
pub struct Message {
    /// The PC's clock, `20:45`.
    pub time: String,
    /// Title and seconds since it was found.
    pub game: Option<(String, u64)>,
    pub readings: Vec<(&'static str, Reading)>,
    /// Frame times in ms since the last message, oldest first.
    pub frames: Vec<f32>,
}

impl Message {
    pub fn to_json(&self) -> String {
        let game = match &self.game {
            Some((title, secs)) => format!("{{\"title\":{},\"seconds\":{secs}}}", quoted(title)),
            None => "null".into(),
        };
        let readings: Vec<String> = self
            .readings
            .iter()
            .map(|(id, r)| {
                let max = r.max.map(|m| format!(",\"max\":{}", number(Some(m)))).unwrap_or_default();
                let max = max + &r.brand.map(|b| format!(",\"brand\":{}", quoted(b))).unwrap_or_default();
                format!("{}:{{\"value\":{}{max},\"note\":{}}}", quoted(id), number(r.value), quoted(&r.note))
            })
            .collect();
        let frames: Vec<String> = self.frames.iter().map(|f| number(Some(*f))).collect();
        format!(
            "{{\"v\":{VERSION},\"time\":{},\"game\":{game},\"readings\":{{{}}},\"frames\":[{}]}}",
            quoted(&self.time),
            readings.join(","),
            frames.join(",")
        )
    }
}

/// The game's icon as plain pixels, which spares both sides an image format.
pub fn icon_json(game: &str, size: usize, rgba: &[u8]) -> String {
    format!("{{\"v\":{VERSION},\"icon\":{{\"game\":{},\"size\":{size},\"rgba\":\"{}\"}}}}", quoted(game), base64(rgba))
}

fn base64(b: &[u8]) -> String {
    const L: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut o = String::with_capacity(b.len().div_ceil(3) * 4);
    for c in b.chunks(3) {
        let n = u32::from_be_bytes([0, c[0], *c.get(1).unwrap_or(&0), *c.get(2).unwrap_or(&0)]);
        for i in 0..4 {
            o.push(if i <= c.len() { L[(n >> (18 - 6 * i)) as usize & 63] as char } else { '=' });
        }
    }
    o
}

fn number(v: Option<f32>) -> String {
    // JSON has no NaN or infinity.
    v.filter(|v| v.is_finite()).map(|v| format!("{v:.2}")).unwrap_or_else(|| "null".into())
}

fn quoted(s: &str) -> String {
    let mut o = String::from("\"");
    for c in s.chars() {
        match c {
            '"' => o += "\\\"",
            '\\' => o += "\\\\",
            c if (c as u32) < 0x20 => o += &format!("\\u{:04x}", c as u32),
            c => o.push(c),
        }
    }
    o + "\""
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{BufRead, BufReader};

    const CODE: &str = "ABCD2345";

    #[test]
    fn codes_are_random_and_forgiving_to_type() {
        let (a, b) = (new_code().unwrap(), new_code().unwrap());
        assert_ne!(a, b);
        assert_eq!(clean_code(&a), Some(a.clone()));
        assert_eq!(clean_code(&format!(" {} ", show_code(&a).to_lowercase())), Some(a));
        for bad in ["", "ABCD234", "ABCD23456", "ABCD234O", "ABCD-234é"] {
            assert_eq!(clean_code(bad), None, "{bad}");
        }
        assert_eq!(show_code(""), "");
    }

    #[test]
    fn proof_matches_the_standard_and_the_android_app() {
        // RFC 4231, test case 2; the Android app uses Java's HmacSHA256.
        assert_eq!(proof("Jefe", "what do ya want for nothing?").unwrap(), "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
        let p = proof(CODE, "00ff").unwrap();
        assert_eq!(check(&format!("GSM1 {p}"), CODE, "00ff"), "OK");
        assert_eq!(check(&format!("GSM1 {p}"), CODE, "00fe"), "NO code"); // replayed
        assert_eq!(check(&format!("GSM1 {p}"), "ABCD2346", "00ff"), "NO code");
        assert_eq!(check("GSM1 ", CODE, "00ff"), "NO code");
        assert_eq!(check(&format!("GSM2 {p}"), CODE, "00ff"), "NO version");
        assert_eq!(check("GET / HTTP/1.1", CODE, "00ff"), "NO version");
    }

    #[test]
    fn only_the_same_private_network_may_connect() {
        let at = |a: &str| SocketAddr::new(a.parse().unwrap(), 1);
        let nets = [(Ipv4Addr::new(192, 168, 1, 20), 24), (Ipv4Addr::new(203, 0, 113, 5), 24)];
        let ok = |me, peer| is_local(at(me), at(peer), &nets);
        assert!(ok("192.168.1.20", "192.168.1.77"));
        assert!(ok("127.0.0.1", "127.0.0.1"));
        assert!(!ok("192.168.1.20", "192.168.2.77"));
        assert!(!ok("192.168.1.20", "8.8.8.8"));
        assert!(!ok("203.0.113.5", "203.0.113.6")); // a public address, even next door
        assert!(!ok("10.0.0.2", "10.0.0.3")); // not one of ours
        assert!(!ok("192.168.1.20", "::1"));
    }

    #[test]
    fn message_is_valid_json() {
        let m = Message {
            time: "20:45".into(),
            game: Some(("Say \"hi\"\\\n".into(), 65)),
            readings: vec![
                ("fps", Reading::new(Some(143.6), "PresentMon")),
                ("vram", Reading::new(Some(5.25), "").of(8.0).by(Some("amd"))),
                ("gpu_temp", Reading::new(None, "No sensor")),
                ("ram", Reading::new(Some(f32::NAN), "").of(0.0)),
            ],
            frames: vec![6.94, 7.1],
        };
        assert_eq!(
            m.to_json(),
            r#"{"v":1,"time":"20:45","game":{"title":"Say \"hi\"\\\u000a","seconds":65},"readings":{"fps":{"value":143.60,"note":"PresentMon"},"vram":{"value":5.25,"max":8.00,"brand":"amd","note":""},"gpu_temp":{"value":null,"note":"No sensor"},"ram":{"value":null,"note":""}},"frames":[6.94,7.10]}"#
        );
        assert_eq!(Message::default().to_json(), r#"{"v":1,"time":"","game":null,"readings":{},"frames":[]}"#);
    }

    #[test]
    fn icon_and_qr_are_readable() {
        assert_eq!([&b""[..], b"f", b"fo", b"foo", b"foob"].map(base64), ["", "Zg==", "Zm8=", "Zm9v", "Zm9vYg=="]);
        assert_eq!(icon_json("A \"B\"", 1, &[255, 0, 0, 255]), r#"{"v":1,"icon":{"game":"A \"B\"","size":1,"rgba":"/wAA/w=="}}"#);
        assert_eq!(qr_text("192.168.1.20", 47810, CODE), "GSM1:192.168.1.20:47810:ABCD2345");
    }

    /// Connects, answers with `code`, and returns the reply and the connection.
    fn dial(port: u16, code: &str) -> (String, BufReader<TcpStream>) {
        let s = (0..50)
            .find_map(|_| TcpStream::connect((Ipv4Addr::LOCALHOST, port)).ok().or_else(|| {
                std::thread::sleep(Duration::from_millis(50));
                None
            }))
            .expect("connects");
        s.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        let mut r = BufReader::new(s);
        let mut line = String::new();
        r.read_line(&mut line).unwrap();
        let nonce = line.trim().strip_prefix("GSM1 ").expect("greeting").to_string();
        r.get_mut().write_all(format!("GSM1 {}\n", proof(code, &nonce).unwrap()).as_bytes()).unwrap();
        line.clear();
        r.read_line(&mut line).unwrap();
        (line.trim().to_string(), r)
    }

    #[test]
    fn sends_stats_only_to_a_paired_phone() {
        // Bound here rather than through `start`, so tests never open a port to the network.
        let l = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        let port = l.local_addr().unwrap().port();
        let shared = Arc::new(Shared::default());
        let sender = Sender { port, code: CODE.into(), shared: shared.clone() };
        let t = std::thread::spawn(move || listen(&l, &shared, CODE));

        let (reply, mut r) = dial(port, "ABCD2346");
        assert_eq!(reply, "NO code");
        let mut line = String::new();
        assert_eq!(r.read_line(&mut line).unwrap(), 0, "closed after a wrong code");
        assert_eq!(sender.phones(), 0);

        let (reply, mut r) = dial(port, CODE);
        assert_eq!(reply, "OK");
        while sender.phones() == 0 {
            std::thread::sleep(Duration::from_millis(5));
        }
        std::thread::sleep(Duration::from_millis(50)); // it waits for the next message
        sender.set_icon("{\"icon\":1}".into());
        for n in 1..=2 {
            sender.publish(format!("{{\"n\":{n}}}"));
            for want in ["{\"icon\":1}\n".to_string(), format!("{{\"n\":{n}}}\n")].into_iter().skip(n - 1) {
                line.clear();
                r.read_line(&mut line).unwrap();
                assert_eq!(line, want); // the icon comes once
            }
        }

        drop(sender);
        line.clear();
        assert_eq!(r.read_line(&mut line).unwrap_or(0), 0, "closed when sending is turned off");
        t.join().unwrap();
    }
}
