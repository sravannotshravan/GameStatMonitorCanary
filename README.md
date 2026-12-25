<p align="center"><img src="assets/canary.png" width="112" alt="Canary logo: a white bird on a yellow gauge"></p>

<h1 align="center">Game Stat Monitor Canary</h1>

<p align="center">
  The test version of <a href="https://github.com/sravannotshravan/GameStatMonitor">Game Stat Monitor</a>, where new features land first.<br>
  Right now that's an <b>Android app</b> that turns your phone into the second screen.
</p>

<p align="center">
  <a href="https://github.com/sravannotshravan/GameStatMonitorCanary/actions/workflows/canary.yml"><img src="https://github.com/sravannotshravan/GameStatMonitorCanary/actions/workflows/canary.yml/badge.svg?branch=game-stat-monitor-canary" alt="Canary build status"></a>
  <a href="https://www.rust-lang.org/"><img src="https://img.shields.io/badge/Rust-2024_edition-b7410e?logo=rust" alt="Rust, 2024 edition"></a>
  <img src="https://img.shields.io/badge/Android-8_or_newer-3ddc84?logo=android&logoColor=white" alt="Android 8 or newer">
</p>

<p align="center">
  <a href="#try-it">Try it</a> ·
  <a href="#stats-on-your-phone">Phone</a> ·
  <a href="#good-to-know">Good to know</a> ·
  <a href="#build-it-yourself">Build it</a> ·
  <a href="https://github.com/sravannotshravan/GameStatMonitor/releases/latest">Get the stable version</a>
</p>

![The phone dashboard: FPS, frame times, load, temperatures, power and memory](docs/phone.png)

<p align="center"><sub>The phone app. The numbers are examples.</sub></p>

> [!WARNING]
> Canary is unfinished and can break or change at any time. For everyday use, get the [stable version](https://github.com/sravannotshravan/GameStatMonitor/releases/latest).

## What's different from stable

| | Stable | Canary |
| --- | :---: | :---: |
| Dashboard, overlay, recording and benchmarks | ✓ | ✓ |
| Live stats on an Android phone or tablet | | ✓ |
| Pairing by QR code | | ✓ |
| Setup that asks whether you use a phone | | ✓ |
| Laptop battery level, charging and watts on the dashboard | | ✓ |
| Updates | The button opens the download page | The button installs the new build |

Canary also has the fixes from stable 0.1.3. The [stable README](https://github.com/sravannotshravan/GameStatMonitor#readme) covers everything they share, including [requirements](https://github.com/sravannotshravan/GameStatMonitor#requirements) and [games with anti-cheat](https://github.com/sravannotshravan/GameStatMonitor#games-with-anti-cheat).

Canary installs **beside** your stable copy, with its own yellow logo, folder and settings:

![The Canary dashboard on a PC, measuring a test animation](docs/canary-dashboard.png)

<p align="center"><sub>The PC dashboard, measuring a test animation.</sub></p>

## Try it

**You need** Windows 10 or 11 and, for the phone part, Android 8 or newer on the same home Wi-Fi.

1. Open the [builds](https://github.com/sravannotshravan/GameStatMonitorCanary/releases) and choose the top one.
2. Under **Assets**, download `GameStatMonitor-Canary-Setup.exe` for the PC and `GameStatMonitor-Canary.apk` for the phone.
3. Run the installer on the PC. It isn't code-signed, so Windows SmartScreen may warn about it, and Smart App Control may block it.

   <img src="docs/canary-installer.png" width="480" alt="The Canary installer's first page">

4. The setup opens by itself. Choose **Phone + PC** to pair a phone, or **This PC only**.

   ![The first setup page: this PC only, or phone and PC](docs/canary-setup.png)

5. Copy the APK to your phone and open it. Android asks you to allow installing from that app.
6. In the phone app, press **Scan QR code** and point it at the code on the PC.

To remove it, uninstall **Game Stat Monitor Canary** in Windows Settings. Your stable copy stays.

## Updating

Press **Check for updates** at the top right of the dashboard. If there's a newer build, press **Install build** and its number. Canary downloads it from this repo, checks that it arrived intact, installs it and opens again. Your settings and paired phones are kept.

It never checks or installs by itself. The phone app is updated by hand.

## Stats on your phone

- **FPS** with 1% and 0.1% lows, and a graph of every frame time.
- **Graphics card and processor:** load, temperature, power and memory.
- **Connects by itself** after the first pairing, and keeps the screen on.
- **No window needed on the PC.** A small background process sends the stats, and rests until a phone connects.

Sending is off until you turn it on. Only the stats and the game's name and icon are sent, straight to paired phones on your home network and never over the internet. **They aren't encrypted**, so use this only on a network you trust. The phone can't control your PC.

Not connecting? See the [phone guide](android/README.md#not-connecting).

## Good to know

- **Two watchers:** if the watcher is on in both stable and Canary, both open when a game starts. Turn one off.
- **Updating the phone app:** each GitHub build is signed with a new temporary key. Uninstall the old app first, then pair again.
- **Little tested so far:** Android tablets, older Android versions, and AMD and Intel graphics cards.

Found a problem? [Open an issue](https://github.com/sravannotshravan/GameStatMonitorCanary/issues) with your phone model, Windows version, graphics card and game.

## Build it yourself

You need [Rust](https://rustup.rs/) with the Visual Studio C++ build tools, and [Inno Setup 6](https://jrsoftware.org/isinfo.php). The phone app needs the Android SDK (platform 36) and JDK 17 or newer.

```powershell
cargo test --release --features canary
powershell -ExecutionPolicy Bypass -File .\installer\build.ps1 -Canary
cd android; .\gradlew.bat :app:assembleRelease
```

The installer lands in `target\installer`, and the APK in `android\app\build\outputs\apk\release`.

Want to help? Start with [CONTRIBUTING.md](CONTRIBUTING.md). The phone app's design is described in [`android/README.md`](android/README.md).

This project was written with help from Claude (Anthropic).

## Licence and credits

The code is under the [MIT licence](LICENSE). These pictures are not covered by it:

- `assets/overlay.png`, and the game shown in `assets/dashboard.png`, `assets/phone.png` and the setup pictures in `docs/`: a screenshot of Black Mesa, © Crowbar Collective.
- `assets/dashboard.png`: the author's desk photo, restyled with an AI image generator (Google Gemini), with the screens added afterwards. The numbers are examples.
- `assets/phone.png`: the author's photo, darkened, with both screens replaced. The numbers are examples.
- `docs/dashboard.png` shows Minecraft's name only. Minecraft is a trademark of Microsoft.
- `assets/logos/`: the NVIDIA, AMD and Intel logos are trademarks of their owners, redrawn here only to show whose hardware is in your PC.

Not affiliated with any of the companies or games named here.
