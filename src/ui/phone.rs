//! What the phone gets, the background process that sends it, and the Phone settings. The
//! connection itself is in `phone.rs`.

use std::time::{Duration, Instant};

use eframe::egui::{self, Color32, CornerRadius, Rect, RichText, vec2};

use super::{App, DIM, GOOD, Surface, fg_mode_name, local_time, no_sensor, short_cpu, short_gpu};
use crate::gpus::Brand;
use crate::phone::{self, Message, Reading, Sender};
use crate::settings::Settings;
use crate::{sources, win};

/// Up while this process runs, while a phone is connected, and while the port is taken.
const RUNNING: &str = app_id!("Local\\", "Phone");
const LINKED: &str = app_id!("Local\\", "PhoneLinked");
const PORT_TAKEN: &str = app_id!("Local\\", "PhonePortTaken");
const ICON: usize = 96;

/// The background process (`--phone`). Without a phone it only waits for one: no sensors, no
/// PresentMon. It leaves when sending is switched off.
pub fn serve() {
    // The one before it may still be leaving (see `start_over`).
    let mut tries = 0;
    while !win::try_lock(RUNNING) {
        tries += 1;
        if tries > 20 {
            return;
        }
        std::thread::sleep(Duration::from_millis(250));
    }
    let mut file = (Instant::now(), Settings::modified());
    let mut set = Settings::load();
    let mut sender: Option<Sender> = None;
    let mut app: Option<App> = None;
    let mut flags: (Option<win::Flag>, Option<win::Flag>) = (None, None);
    let mut last_phone = Instant::now();
    let mut icon_for = 0;
    loop {
        std::thread::sleep(Duration::from_millis(250));
        if file.0.elapsed() > Duration::from_secs(1) {
            let m = Settings::modified();
            if m != file.1 {
                set = Settings::load();
            }
            file = (Instant::now(), m);
        }
        if !set.phone_on {
            return;
        }
        if sender.as_ref().is_none_or(|s| s.port != set.phone_port || s.code != set.phone_code) {
            sender = None; // frees the port first
            if set.phone_code.is_empty() {
                continue;
            }
            icon_for = 0;
            sender = Some(Sender::start(set.phone_port, set.phone_code.clone()));
        }
        let Some(s) = &sender else { continue };
        let linked = s.phones() > 0;
        flag(&mut flags.0, LINKED, linked);
        flag(&mut flags.1, PORT_TAKEN, s.port_taken());
        if !linked {
            if app.is_some() && last_phone.elapsed() > Duration::from_secs(30) {
                start_over();
                return;
            }
            continue;
        }
        last_phone = Instant::now();
        let app = app.get_or_insert_with(|| App::new(None, Surface::Phone, &egui::Context::default()));
        let rtss = sources::read_rtss();
        app.update_game(&egui::Context::default(), rtss.as_deref());
        app.sample(rtss.as_deref());
        if let Some(g) = app.game.as_ref().filter(|g| g.info.pid != icon_for) {
            icon_for = g.info.pid;
            if let Some((w, h, px)) = win::exe_icon_rgba(&g.info.icon_exe, ICON as i32).filter(|i| i.0 == i.1) {
                s.set_icon(phone::icon_json(&g.info.title, w.min(h), &px));
            }
        }
        s.publish(app.phone_message().to_json());
        app.phone_frames_at = Instant::now();
    }
}

fn flag(f: &mut Option<win::Flag>, name: &str, up: bool) {
    if up != f.is_some() {
        *f = up.then(|| win::Flag::raise(name));
    }
}

/// Replaces this process with a fresh one. The sensor threads run until it ends, and reading a
/// laptop's graphics card keeps it awake.
fn start_over() {
    if let Ok(exe) = std::env::current_exe() {
        let _ = std::process::Command::new(exe).arg("--phone").spawn();
    }
}

fn brand(name: &str) -> Option<&'static str> {
    match Brand::of(name) {
        Brand::Nvidia => Some("nvidia"),
        Brand::Amd => Some("amd"),
        Brand::Intel => Some("intel"),
        Brand::Other => None,
    }
}

impl App {
    fn phone_message(&self) -> Message {
        let g = self.gpu.lock().unwrap().clone();
        let stats = self.fps_stats();
        let (mut denied, mut anticheat, mut frames) = (false, None, Vec::new());
        if let Some(game) = &self.game {
            anticheat = game.features.lock().unwrap().anticheat;
            let st = game.pm.state.lock().unwrap();
            denied = st.denied;
            // After a gap (the first phone just connected) only the graph's own 6 seconds matter.
            let now = Instant::now();
            frames = st.frames.iter().filter(|f| f.at > self.phone_frames_at && now - f.at < Duration::from_secs(6)).map(|f| f.frametime).collect();
        }
        let no_frames = match (&self.game, denied, anticheat) {
            (None, ..) => "No game running".to_string(),
            (_, true, Some(a)) => format!("FPS capture blocked. Anti-cheat: {a}"),
            (_, true, None) => "FPS capture blocked: Windows refused access".into(),
            _ => "No frames yet".into(),
        };
        // RTSS gives FPS and frame time, but not every frame.
        let frame_note = |v: Option<f32>| match v {
            Some(_) => String::new(),
            None if self.rtss_fps.is_some() && !denied => "Needs PresentMon".into(),
            None if denied && self.rtss_fps.is_some() => if anticheat.is_some() { "Blocked by anti-cheat" } else { "Blocked by Windows" }.into(),
            None => no_frames.clone(),
        };
        let from_frames = |v: Option<f32>| Reading::new(v, frame_note(v));

        let fps = stats.map(|s| s.0).or(self.rtss_fps);
        let source = if stats.is_some() { "PresentMon" } else { "RTSS" };
        let mode = self.game.as_ref().zip(self.fg()).map(|(g, s)| format!("{} · ", fg_mode_name(&g.features.lock().unwrap(), &s))).unwrap_or_default();

        // NVML readings that fail are stored as 0, which these never really are.
        let sensor = |v: f32, note: String| match g.ok {
            true if v > 0.0 => Reading::new(Some(v), note),
            true => Reading::new(None, "Not reported by this card"),
            false => Reading::new(None, no_sensor(&g)),
        };
        let known = g.ok || g.in_use;
        let gpu_note = match (g.name.is_empty(), g.ok, g.in_use) {
            (true, ..) => "No graphics card found".into(),
            (_, true, true) => format!("In use: {}", short_gpu(&g.name)),
            (_, false, true) => format!("In use: {} · this game's load", short_gpu(&g.name)),
            (_, true, false) => short_gpu(&g.name),
            (_, false, false) => format!("{}: no load reading without a game", short_gpu(&g.name)),
        };
        let vram_note = match (known, g.ok) {
            (true, true) => format!("of {:.0} GB", g.vram_total_gb),
            (true, false) => format!("Used by this game · {:.0} GB available", g.vram_total_gb),
            _ => gpu_note.clone(),
        };
        let cpu_t = self.cpu_temp();
        let latency = self.latency();
        Message {
            time: local_time(),
            game: self.game.as_ref().map(|g| (g.info.title.clone(), self.session_start.elapsed().as_secs())),
            readings: vec![
                ("fps", Reading::new(fps, if fps.is_some() { format!("{mode}{source}") } else { no_frames.clone() })),
                ("low1", from_frames(stats.map(|s| s.1))),
                ("low01", from_frames(stats.map(|s| s.2))),
                ("frame_time", from_frames(stats.map(|s| s.3).or(self.rtss_ft))),
                ("latency", Reading::new(latency, match (latency, stats) {
                    (None, Some(_)) => "Not reported by PresentMon".into(),
                    (l, _) => frame_note(l),
                })),
                ("gpu_load", Reading::new(known.then_some(g.util), gpu_note).of(100.0).by(brand(&g.name))),
                ("gpu_temp", sensor(g.temp, g.fan_pct.map(|f| format!("Fan {f:.0}%")).unwrap_or_default())),
                ("gpu_power", sensor(g.power_w, if g.power_limit_w > 0.0 { format!("of {:.0} W limit", g.power_limit_w) } else { String::new() }).of(g.power_limit_w)),
                ("vram", Reading::new(known.then_some(g.vram_used_gb), vram_note).of(g.vram_total_gb)),
                ("cpu_load", Reading::new(self.h.cpu.0.back().copied(), short_cpu(&self.cpu_name, self.cores.len())).of(100.0).by(brand(&self.cpu_name))),
                ("cpu_temp", Reading::new(cpu_t.map(|t| t.0), match cpu_t {
                    Some((_, "ACPI zone")) => "Chassis zone, not the CPU sensor".into(),
                    Some((_, from)) => format!("CPU sensor via {from}"),
                    None => "Start LibreHardwareMonitor on the PC".into(),
                })),
                ("ram", Reading::new((self.ram_total > 0.0).then_some(self.ram_used), format!("of {:.0} GB", self.ram_total)).of(self.ram_total)),
            ],
            frames,
        }
    }

    pub(super) fn tab_phone(&mut self, ui: &mut egui::Ui) {
        ui.label(RichText::new("Experimental. Shows your stats on an Android phone or tablet on the same home network, using the Game Stat Monitor app for Android.").color(DIM));
        ui.add_space(6.0);
        let s = &mut self.studio.s;
        let changed = switch(ui, s);
        if changed {
            s.save(); // first, so the process reads the new choice
            crate::autostart::set_phone(s.phone_on);
        }
        if !s.phone_on {
            return;
        }
        ui.add_space(10.0);
        ui.label(RichText::new("Pair a phone").strong());
        pairing(ui, s, &mut self.phone_address);
        ui.add_space(4.0);
        if ui.button("New code").on_hover_text("Unpairs every phone").clicked() {
            s.phone_code = phone::new_code().unwrap_or_default();
        }
        ui.add_space(8.0);
        status(ui, s);
        ui.add_space(8.0);
        ui.label(RichText::new("If Windows asks about network access, allow private networks only.").color(DIM));
    }
}

/// How the background process is doing, which other windows see through its flags.
pub(super) fn status(ui: &mut egui::Ui, s: &Settings) {
    let amber = Color32::from_rgb(250, 176, 5);
    let up = win::mutex_exists;
    let (status, c) = if up(PORT_TAKEN) {
        (format!("Port {} is in use. Close other copies of this app", s.phone_port), amber)
    } else if up(LINKED) {
        ("Phone connected".into(), GOOD)
    } else if up(RUNNING) {
        ("Waiting for a phone".into(), DIM)
    } else {
        ("Not running. Turn sending off and on again".into(), amber)
    };
    ui.label(RichText::new(status).color(c));
}

pub(super) const PHONE_NOTE: &str = "A small background process sends the stats. It starts with Windows and rests until your phone connects, so it works without the dashboard. Only stats and the game's name and icon are sent, straight to paired phones on your network and never over the internet. They aren't encrypted, so use this only on a network you trust. A phone can't control your PC.";

/// The on/off switch with what it means. True when it was changed.
fn switch(ui: &mut egui::Ui, s: &mut Settings) -> bool {
    let changed = ui.checkbox(&mut s.phone_on, RichText::new("Send stats to my phone").strong()).changed();
    if s.phone_on && s.phone_code.is_empty() {
        s.phone_code = phone::new_code().unwrap_or_default();
    }
    ui.label(RichText::new(PHONE_NOTE).color(DIM));
    changed
}

/// This PC's address, looked up again now and then.
pub(super) type Address = (Instant, Option<String>);

/// The QR code, and the same two things to type.
pub(super) fn pairing(ui: &mut egui::Ui, s: &Settings, address: &mut Address) {
    if address.0.elapsed() > Duration::from_secs(5) {
        *address = (Instant::now(), phone::address().map(|a| a.to_string()));
    }
    let Some(a) = &address.1 else {
        ui.colored_label(Color32::from_rgb(250, 176, 5), "This PC isn't connected to a home network.");
        return;
    };
    ui.horizontal(|ui| {
        qr(ui, &phone::qr_text(a, s.phone_port, &s.phone_code), 168.0);
        ui.add_space(10.0);
        ui.vertical(|ui| {
            ui.label("In the phone app, press Scan QR code.");
            ui.label(RichText::new("Or type these in:").color(DIM));
            let full = if s.phone_port == phone::DEFAULT_PORT { a.clone() } else { format!("{a}:{}", s.phone_port) };
            for (name, v) in [("PC address", full), ("Code", phone::show_code(&s.phone_code))] {
                ui.label(RichText::new(name).size(13.0).color(DIM));
                ui.label(RichText::new(v).monospace().size(20.0));
            }
        });
    });
}

fn qr(ui: &mut egui::Ui, text: &str, side: f32) {
    let (r, resp) = ui.allocate_exact_size(vec2(side, side), egui::Sense::hover());
    resp.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Image, true, "QR code for pairing a phone"));
    let Ok(code) = qrcodegen::QrCode::encode_text(text, qrcodegen::QrCodeEcc::Medium) else { return };
    let p = ui.painter();
    p.rect_filled(r, CornerRadius::same(6), Color32::WHITE);
    // Whole pixels per square, or thin lines show between them. Four squares of margin all round.
    let ppp = ui.ctx().pixels_per_point();
    let n = code.size();
    let q = (side * ppp / (n + 8) as f32).floor().max(1.0) / ppp;
    let at = ((r.center() - vec2(q, q) * n as f32 / 2.0) * ppp).round() / ppp;
    for y in 0..n {
        for x in (0..n).filter(|x| code.get_module(*x, y)) {
            p.rect_filled(Rect::from_min_size(at + vec2(x as f32, y as f32) * q, vec2(q, q)), CornerRadius::ZERO, Color32::BLACK);
        }
    }
}
