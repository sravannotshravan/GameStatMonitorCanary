//! Which build this is. A Canary build (`--features canary`) carries unfinished work and is
//! installed beside the normal one, so everything Windows knows the app by gets its own name:
//! windows, locks, the start-up entry and the PresentMon session.
//!
//! The exe keeps the name `GameStatMonitor.exe`, in a folder of its own: released versions know
//! by that name that this is not a game.

pub const CANARY: bool = cfg!(feature = "canary");

/// The app's name as a literal, for `concat!`.
#[cfg(not(feature = "canary"))]
macro_rules! app_name {
    () => {
        "Game Stat Monitor"
    };
}
#[cfg(feature = "canary")]
macro_rules! app_name {
    () => {
        "Game Stat Monitor Canary"
    };
}

/// A name shared with Windows, without spaces: `app_id!("Local\\", "Window")`.
#[cfg(not(feature = "canary"))]
macro_rules! app_id {
    ($before:literal, $after:literal) => {
        concat!($before, "GameStatMonitor", $after)
    };
}
#[cfg(feature = "canary")]
macro_rules! app_id {
    ($before:literal, $after:literal) => {
        concat!($before, "GameStatMonitorCanary", $after)
    };
}

pub const NAME: &str = app_name!();

#[cfg(not(feature = "canary"))]
pub const ICON: &[u8] = include_bytes!("../assets/icon.png");
#[cfg(feature = "canary")]
pub const ICON: &[u8] = include_bytes!("../assets/canary.png");
