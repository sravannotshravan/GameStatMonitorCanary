# Game Stat Monitor for Android (experimental)

Use an Android phone or tablet as the second screen: live stats from your PC, over your own Wi-Fi.

**This is an early test version.** It isn't released, and it can change or break. It needs Game Stat Monitor Canary on the PC, which installs beside the normal app with its own settings.

![The phone dashboard with example numbers](../docs/phone.png)

The numbers in the picture are examples.

## Try it

You need Android 8 or newer, and the phone and PC on the same home network.

1. On the PC, build and run the Canary installer: `powershell -ExecutionPolicy Bypass -File .\installer\build.ps1 -Canary`. It lands in `target\installer`.
2. Open Game Stat Monitor Canary, then **Settings > Phone**, and tick **Send stats to paired phones**. If Windows asks about network access, allow **private networks** only.
3. Copy `android/app/build/outputs/apk/debug/app-debug.apk` to the phone and open it. Android asks you to allow installing from that app.
4. Open the app and type in the address and code shown on the PC.

Stats are sent while the PC's dashboard, overlay or settings window is open. With one screen, choose the dashboard view and leave the background watcher on: when a game starts, the stats go to the phone and nothing extra is drawn on the PC.

If your normal copy's watcher is also on, both open when a game starts. Turn one off while testing.

## What is sent

- Only the stats, the PC's clock and the game's name, about 4 times a second.
- Only to phones that know the code, and only on the same private network. Nothing goes through the internet or a cloud service.
- The code itself is never sent, but the stats are **not encrypted**. Someone on your network could read them, so use it only on a network you trust.
- The phone can't control the PC. **New code** on the PC unpairs every phone.

## Not connecting?

| What you see | What to do |
| --- | --- |
| Can't reach the PC, or no answer | Check that the PC's dashboard, overlay or settings window is open, and that the address is still the one shown there |
| Still no answer | Windows treats some home networks as public. In Windows Settings, set yours to **Private network**. Guest Wi-Fi often keeps devices apart |
| The PC didn't accept that code | Type the code again, or press **New code** on the PC |

## Build it

You need the Android SDK (platform 36) and JDK 17 or newer. Open the `android` folder in Android Studio, or run this in it:

```powershell
.\gradlew.bat :app:assembleDebug
```

To work on the app without a game, run `java android/tools/FakePc.java` and connect the emulator to `10.0.2.2` with the code `ABCD-2345`. Add `blocked` or `idle` to see those states.

## How it's made

- Plain Java and Android's own classes, with no libraries. The app is one connection, one page to pair and one drawn dashboard, so a UI toolkit would add megabytes and little else.
- On the PC, Rust's standard library does the networking, and Windows' own cryptography checks the code.
- The message format has a version number. It's described at the top of [`src/phone.rs`](../src/phone.rs).
