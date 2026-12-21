# PocketLink (随传)

[中文](README.md) | [English](README.en.md)

A personal tool for sending text, screenshots and files between a Windows PC and an Android phone. Direct peer-to-peer, no cloud relay. Both devices must be on the same LAN or mutually reachable compatible private addresses (RFC 1918, or RFC 6598 100.64.0.0/10, e.g. Tailscale IPv4).

Current versions: Windows 0.6.0, Android 0.6.1 (personal beta, not on any app store). The UI is currently Chinese only.

**Download (v0.6.1):** [Windows 0.6.0 zip](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/PocketLink-Windows-0.6.0.zip) · [Android 0.6.1 APK](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/PocketLink-Android-0.6.1.apk) · [SHA256SUMS.txt](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/SHA256SUMS.txt)

![Windows chat view (simulated data)](docs/windows-chat-demo.png)
![Windows main folder preview (simulated data)](docs/windows-files-demo.png)

> The Windows screenshots show the chat and file previews with [simulated data](docs/README.md).

## Download and install

From the [v0.6.1 Release](https://github.com/ZhaMiao-Dev/PocketLink/releases/tag/v0.6.1):

- [`PocketLink-Windows-0.6.0.zip`](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/PocketLink-Windows-0.6.0.zip): portable build. Unzip and run `随传.exe`; no installer.
- [`PocketLink-Android-0.6.1.apk`](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/PocketLink-Android-0.6.1.apk): Android 9 (API 28)+; allow installing from unknown sources.
- [`SHA256SUMS.txt`](https://github.com/ZhaMiao-Dev/PocketLink/releases/download/v0.6.1/SHA256SUMS.txt): verify with `Get-FileHash <file> -Algorithm SHA256`.

## Pairing and usage

1. Run `随传.exe` on the PC and click the pair-phone button to show a QR code or long pairing code.
2. Scan it (or paste the code) in the phone app. The pairing data holds the LAN address, port, certificate fingerprint and a random token; do not share it.
3. On the PC, type text and press Enter, drag in files, paste screenshots, or press Ctrl+Alt+V to send the clipboard.
4. Items sent from the phone appear in the PC chat stream and main folder, with preview.

## Privacy and limits

- TLS with certificate fingerprint pinning, Bearer token authentication. PocketLink has no cloud relay. A separate VPN may relay traffic according to its own configuration. See [PRIVACY.md](PRIVACY.md) and [SECURITY.md](SECURITY.md).
- Only private or 100.64.0.0/10 addresses are accepted; no direct public internet. The PC must allow inbound connections.
- Background running, file saving and receipts depend on the device and were tested only to a limited extent. Personal project: no security audit, no support commitment.

## Receipts and revoke

After the phone saves an item it sends a receipt, and the PC shows "saved on phone". No receipt does not mean the phone has not saved it. The PC can revoke items the phone has not yet acknowledged; this only stops the phone from fetching them later and does not delete copies already saved. See [PROTOCOL.md](PROTOCOL.md).

## What's new in 0.6.1

Android: with a VPN on, after WiFi becomes reachable again the app makes a best-effort attempt to reach the LAN PC directly over the non-VPN WiFi network (see `LanNetworkRouter`, `LanRoutePolicy`). This is not guaranteed and is limited by the system VPN policy. Windows is unchanged at 0.6.0. See [CHANGELOG.md](CHANGELOG.md).

## Build

The source repo contains no third-party dependencies (BouncyCastle, ZXing, etc.); supply them at these relative paths. The release packages bundle BouncyCastle (Windows) and ZXing (Android). Build requirements include .NET Framework 4.8 csc.exe, Windows 10/11 SDK (`Windows.winmd`), BouncyCastle.Cryptography 2.6.2 (`vendor\`), JDK 17 (`toolchain\jdk-17*\`), Android build-tools 35 (`toolchain\android-15\`), `android.jar` API 35 (`toolchain\android-35\`), ZXing core 3.5.3 (`toolchain\zxing.jar`), org.json 20250517 (`toolchain\qa-json.jar`, qa only). See the table in [README.md](README.md).

```powershell
pwsh -File desktop\build.ps1 -Test   # Windows app -> release\windows\ with self-test and UI test
pwsh -File build.ps1                 # Android APK -> release\PocketLink.apk
pwsh -File qa\check.ps1              # local loopback interop test
# Route policy regression test (plain Java): see qa\LanRoutePolicyTest.md
```

The first Android build generates a signing key in `keys\`; keep it and never commit it. APKs signed with different keys cannot update each other.

## Maintenance

See the [route tests](qa/LanRoutePolicyTest.md) for network selection, cooldowns and switching. This is a personal project with no guaranteed response time. Issues welcome; see [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md).

## License

GPL-3.0-only, see [LICENSE](LICENSE); third-party notices in [NOTICE](NOTICE). Copyright (C) 2026 ZhaMiao-Dev. No warranty. See the [branding policy](BRANDING.md) for use of the name and logo.