# Game Stat Monitor for Android (experimental)

Use an Android phone or tablet as the second screen: live stats from your PC, over your own Wi-Fi.

**This is an early test version.** It isn't released, and it can change or break. It needs Game Stat Monitor Canary on the PC, which installs beside the normal app with its own settings.

![The phone dashboard with example numbers](../docs/phone.png)

The numbers in the picture are examples.

## Try it

You need Android 8 or newer, and the phone and PC on the same home network.

1. On the PC, build and run the Canary installer: `powershell -ExecutionPolicy Bypass -File .\installer\build.ps1 -Canary`. It lands in `target\installer`.
2. Copy `android/app/build/outputs/apk/release/app-release.apk` to the phone and open it. Android asks you to allow installing from that app.
3. In the setup on the PC, choose **Phone + PC**. If you've done the setup before, use **Settings > Phone** instead. If Windows asks about network access, allow **private networks** only.
4. In the phone app, press **Scan QR code** and point it at the code on the PC. You can also type in the address and code.

A small background process on the PC sends the stats, so no window needs to be open there. It starts with Windows while sending is on.

If the watcher is on in both your normal copy and Canary, both open their stats when a game starts. Turn one off while testing.

## What is sent

- Only the stats and the PC's clock, about 4 times a second, and the game's name and icon.
- Only to phones that know the code, and only on the same private network. Nothing goes through the internet or a cloud service.
- The code itself is never sent, but the stats are **not encrypted**. Someone on your network could read them, so use it only on a network you trust.
- The camera is used only while scanning, and no picture is kept.
- The phone can't control the PC. **New code** on the PC unpairs every phone.

## Not connecting?

| What you see | What to do |
| --- | --- |
| Can't reach the PC, or no answer | Check that sending is on in **Settings > Phone** on the PC. If the PC's address changed, scan the code again |
| Still no answer | Windows treats some home networks as public. In Windows Settings, set yours to **Private network**. Guest Wi-Fi often keeps devices apart |
| The PC didn't accept that code | Type the code again, or press **New code** on the PC |

## Build it

You need the Android SDK (platform 36) and JDK 17 or newer. Open the `android` folder in Android Studio, or run this in it:

```powershell
.\gradlew.bat :app:assembleRelease
```

To work on the app without a game, run `java android/tools/FakePc.java` and connect the emulator to `10.0.2.2` with the code `ABCD-2345`. Add `blocked` or `idle` to see those states.

## How it's made

- Plain Java and Android's own classes. The only library is [ZXing](https://github.com/zxing/zxing) (Apache 2.0), which reads the QR code. The app is about 90 KB; a UI toolkit would add megabytes and little else.
- On the PC, Rust's standard library does the networking, and Windows' own cryptography checks the code. The background process waits for a phone without reading any sensors. In a test it then used no measurable processor time and 20 MB of memory; with a phone connected, about 2.5% of one processor core and 53 MB, plus PresentMon during a game.
- The message format has a version number. It's described at the top of [`src/phone.rs`](../src/phone.rs).
