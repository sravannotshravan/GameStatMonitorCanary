//! What the phone gets, and the Phone tab in the settings. The sending itself is in `phone.rs`.

use std::time::{Duration, Instant};

use eframe::egui::{self, Color32, RichText};

use super::{App, DIM, GOOD, Surface, fg_mode_name, local_time, no_sensor, short_cpu, short_gpu};
use crate::phone::{self, Message, Reading, Sender};
use crate::win;

impl App {
    /// Runs after every sample: starts or stops the sender as set, and feeds it.
    pub(super) fn phone_tick(&mut self) {
        let s = &self.studio.s;
        // The settings window sends too, so a phone can be paired without a game, but makes way
        // for the dashboard or overlay, which know the game.
        let mine = self.surface != Surface::Settings || !win::mutex_exists("Local\\GameStatMonitorWindow");
        let want = (s.phone_on && mine && !s.phone_code.is_empty()).then(|| (s.phone_port, s.phone_code.clone()));
        if self.phone.as_ref().map(|p| (p.port, p.code.clone())) != want {
            self.phone = want.map(|(port, code)| Sender::start(port, code));
        }
        if self.phone.as_ref().is_some_and(|p| p.phones() > 0) {
            let m = self.phone_message().to_json();
            self.phone_frames_at = Instant::now();
            if let Some(p) = &self.phone {
                p.publish(m);
            }
        }
    }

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
            None if self.rtss_fps.is_some() => "Needs PresentMon".into(),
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
                ("gpu_load", Reading::new(known.then_some(g.util), gpu_note).of(100.0)),
                ("gpu_temp", sensor(g.temp, g.fan_pct.map(|f| format!("Fan {f:.0}%")).unwrap_or_default())),
                ("gpu_power", sensor(g.power_w, if g.power_limit_w > 0.0 { format!("of {:.0} W limit", g.power_limit_w) } else { String::new() }).of(g.power_limit_w)),
                ("vram", Reading::new(known.then_some(g.vram_used_gb), vram_note).of(g.vram_total_gb)),
                ("cpu_load", Reading::new(self.h.cpu.0.back().copied(), short_cpu(&self.cpu_name, self.cores.len())).of(100.0)),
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
        let dim = |s: &str| RichText::new(s).color(DIM);
        ui.label(dim("Experimental. Shows your stats on an Android phone or tablet on the same home network, using the Game Stat Monitor app for Android."));
        ui.add_space(6.0);
        let s = &mut self.studio.s;
        ui.checkbox(&mut s.phone_on, RichText::new("Send stats to paired phones").strong());
        if s.phone_on && s.phone_code.is_empty() {
            s.phone_code = phone::new_code().unwrap_or_default();
        }
        ui.label(dim("Only stats and the game's name are sent, straight to phones on your local network and never over the internet. They aren't encrypted, so use this only on a network you trust. A phone can't control your PC."));
        if !s.phone_on {
            return;
        }
        if self.phone_address.0.elapsed() > Duration::from_secs(5) {
            self.phone_address = (Instant::now(), phone::address().map(|a| a.to_string()));
        }
        ui.add_space(10.0);
        ui.label(RichText::new("Pair a phone").strong());
        ui.label("Open the app on your phone and type these in:");
        ui.add_space(4.0);
        let address = match &self.phone_address.1 {
            Some(a) if s.phone_port == phone::DEFAULT_PORT => a.clone(),
            Some(a) => format!("{a}:{}", s.phone_port),
            None => "Not connected to a network".into(),
        };
        egui::Grid::new("phone-pair").num_columns(2).spacing([18.0, 6.0]).show(ui, |ui| {
            for (name, v) in [("PC address", address), ("Code", phone::show_code(&s.phone_code))] {
                ui.label(dim(name));
                ui.label(RichText::new(v).monospace().size(22.0));
                ui.end_row();
            }
        });
        ui.add_space(4.0);
        if ui.button("New code").on_hover_text("Unpairs every phone").clicked() {
            s.phone_code = phone::new_code().unwrap_or_default();
        }
        ui.add_space(8.0);
        let amber = Color32::from_rgb(250, 176, 5);
        let (status, c) = match &self.phone {
            Some(p) => match (p.error(), p.phones()) {
                (Some(e), _) => (e, amber),
                (None, 0) => ("Waiting for a phone".into(), DIM),
                (None, 1) => ("1 phone connected".into(), GOOD),
                (None, n) => (format!("{n} phones connected"), GOOD),
            },
            None if self.surface == Surface::Settings => ("The dashboard or overlay is sending the stats".into(), DIM),
            None => ("Starting".into(), DIM),
        };
        ui.label(RichText::new(status).color(c));
        ui.add_space(8.0);
        ui.label(dim("If Windows asks about network access, allow private networks only. Stats are sent while the dashboard, the overlay or this window is open. The background watcher never sends anything."));
    }
}
