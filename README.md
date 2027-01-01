# xiu fast

**English** | [简体中文](README.zh-CN.md)

A lightweight Android proxy client with a hand-written native UI and the official open-source [sing-box](https://github.com/SagerNet/sing-box) core (libbox) embedded. "xiu" is the sound of wind passing by.

Current version: **1.6.22** (versionCode 42), package `com.shenling.xiufast`, arm64-v8a, minSdk 26 (Android 8.0+).

## Download

Get the latest APK from [Releases](https://github.com/zl2423088907-star/xiu-fast/releases).

Install note: v1.6.1 and later share one signing key, so updates install over the previous version with data kept. The signature differs from v1.5.1 / v1.6.0 — uninstall those first.

## What's new in v1.6.22

- **Purity location to city level (Android + Windows)** — node cards now show exit country · city (e.g. 荷兰·阿姆斯特丹 NL); purity detail breaks out country/region, state/province and city in Chinese + English. Old results that already stored a city show it immediately; re-test to fill in missing cities. Windows country names expanded to the full 249-country set plus a Chinese city table.

## Highlights

- **Wide protocol coverage** — VLESS, VMess, Trojan, Shadowsocks, Hysteria / Hysteria2, TUIC, AnyTLS, ShadowTLS, Snell, SSH, WireGuard, OpenConnect, OpenVPN, Tailscale, SOCKS, HTTP, plus cold-protocol helpers: Mieru, Juicity, TrustTunnel, MASQUE / WARP (usque), AmneziaWG, ShadowsocksR and Tor.
- **Dual test cores** — latency testing and IP-purity checking run in two independent core processes in parallel; the connection core is never disturbed. Three speed tiers (concurrency 10 / 20 / 30 + failure re-check), real probes through each node, no caching. Purity is measured from the real exit IP (residential vs datacenter, proxy/hosting flags, two sources cross-checked, transparent formula, failures reported as failures — never fabricated scores). Since v1.6.22 the node card shows the exit location down to city level (e.g. "Netherlands · Amsterdam NL"), and the purity detail lists country/region, state/province and city on separate lines (Chinese + English); a missing city falls back to region/country — never invented.
- **Smart import everywhere** — paste import, add-subscription, import-to-group and subscription update all auto-detect content: subscription URLs, node links, ulink, Base64, Clash YAML and sing-box JSON land in the right flow even if pasted into the wrong box. Blocked subscriptions are fetched through a built-in WARP bootstrap channel.
- **QR scanning** — scan node/subscription QR codes or pick an image to recognize. Camera permission is requested only when you open the scanner; the gallery needs zero permission (system photo picker, only the image you pick is visible to the app).
- **Long-press share** — share/copy a single node as v2rayNG link (default), Clash YAML, sing-box JSON, ulink, Base64, or a QR-code image (share image / save to gallery). Nodes without an original link get a standard link reconstructed.
- **Subscriptions** — traffic used/remaining/expiry display, scheduled subscription updates, scheduled tests, auto-remove dead nodes (favorites and the current node are never deleted).
- **Node management** — groups, favorites drawer, latency sort, auto-select fastest, chained proxies, manual node editing, JSON editor.
- **Drawer UI everywhere** — all 55 former plain dialogs (chained-proxy node pickers, manual/JSON editing, custom rules and DNS, WebDAV, logs, confirmations and more) now use unified bottom drawers with scrolling lists, gold-highlighted selection and a close button; behavior and wording unchanged.
- **Routing toolbox** — custom rules and DNS, routing templates, China-direct, ad blocking, per-app proxy, local proxy, exit-IP display, WebDAV backup, web dashboard, home-screen widget, quick-settings tile, boot auto-start, redacted log export.
- **No telemetry, no ads, no paywall** — no analytics SDK, no crash-report upload, no device fingerprinting, no remote plugin download. What you install is what runs.
- **Restrained permissions** — only what a VPN client needs (network state, foreground service, notifications, boot receiver, Wi-Fi state, package query for per-app routing), plus camera requested only for QR scanning. No storage/gallery permission, no contacts, no location.

## Protocols

| Family | Protocols |
| --- | --- |
| sing-box core | VLESS, VMess, Trojan, Shadowsocks, Hysteria, Hysteria2, TUIC, AnyTLS, ShadowTLS, Snell, SSH, WireGuard, OpenConnect, OpenVPN, Tailscale, SOCKS, HTTP |
| Bundled helpers | Mieru, Juicity, TrustTunnel, MASQUE / WARP (usque), AmneziaWG, ShadowsocksR, Tor |

Helpers run as separate official open-source binaries from the app's native library directory and are bridged into the core config. QR scanning/generation uses the open-source ZXing core (Apache-2.0), fully offline.

## Building

This repository contains the app source (Java), resources (text), build script and third-party license texts. Binary artifacts are **not** committed: the sing-box libbox AAR, helper binaries, rule-set `.srs` files and launcher icons are obtained/built separately (see below), and signing keys are never committed.

Requirements: JDK 17, Android SDK build-tools 34.0.0, platform android-34.

1. Build libbox from the official sing-box source (v1.14.11): clone https://github.com/SagerNet/sing-box, follow its Android libbox build (`make lib_android` / gomobile), place the resulting `libbox.aar` in `vendor/`.
2. Place helper binaries (arm64-v8a) in `app/jniLibs/arm64-v8a/` as `lib<kind>.so` (`mieru`, `juicity`, `usque`, `trusttunnel`, `amneziawg`, `ssr`, `tor`), each from its official open-source release or a source cross-build.
3. Place rule-sets (`geosite-cn.srs`, `geoip-cn.srs`, `geosite-category-ads-all.srs`, `geosite-category-ru.srs`, `geoip-ru.srs`, `geosite-category-ir.srs`, `geoip-ir.srs`) in `app/assets/`, e.g. from the sing-box rule-set repositories.
4. Add launcher icons under `app/res/mipmap-*/ic_launcher.png`.
5. Set signing via environment variables and run the build:

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_SDK=/path/to/Android/sdk
export KEYSTORE=/path/to/your-release.jks
export KEYSTORE_PASSWORD=...
export KEY_ALIAS='...'
export KEY_PASSWORD=...
./build.sh
```

`build.sh` compiles resources with aapt2, compiles Java against `android.jar` + libbox `classes.jar`, dexes with d8, assembles the APK with native libraries, zipaligns and signs. Output: `build/xiu-fast.apk`.

## Core sources and licenses

- App code in this repository: **GPL-3.0** (see [LICENSE](LICENSE)).
- sing-box / libbox: GPL-3.0, © nekohasekai — https://github.com/SagerNet/sing-box (license text in `app/assets/LICENSE-sing-box.txt`).
- ZXing core: Apache-2.0 — https://github.com/zxing/zxing
- Helpers keep their own licenses; texts are bundled in `app/assets/LICENSE-*.txt`: Mieru, Juicity (AGPL-3.0), TrustTunnel, usque (MASQUE/WARP), AmneziaWG (MIT), ShadowsocksR, Tor. Each helper is a separate program invoked as a subprocess; see its upstream repository for source.

## Known limitations

- arm64-v8a only; no 32-bit or x86 build.
- No iOS version.

## Windows version (since v1.6.20)

Download the single `xiu-fast-windows-1.6.22.exe` from [Releases](https://github.com/zl2423088907-star/xiu-fast/releases/tag/v1.6.22) and double-click to run — no unzip, no runtime install. On first run it extracts the bundled core files (sing-box / wintun / usque / rule sets) to `%AppData%\xiu-fast\runtime\1.6.22\` with SHA-256 verification and reuses them afterwards; it opens as a real desktop window (not a browser page) — a 1:1 replica of the Android interface (home earth ring, node page, stats, settings, bottom drawers and all animations) that scales proportionally when you resize/maximize the window, with window size/position remembered; closing the window minimizes to the tray keeping the connection, and the tray menu can connect/disconnect/quit. Same X icon as Android on the exe, taskbar and tray (if Windows shows a stale icon, refresh the desktop or rename the file to clear the icon cache). The window uses the built-in Microsoft Edge WebView2 runtime (ships with Win10/11); if it is missing the app explains and temporarily falls back to opening the local UI in your browser, with all features intact. System-proxy mode by default (no admin needed, original proxy settings restored on disconnect); TUN mode needs admin elevation via UAC (wintun bundled). Core: official sing-box 1.14.12 Windows build; WARP via usque helper. Feature parity with Android v1.6.22 (interoperable import, subscriptions with traffic, groups/favorites, dual-core parallel speed+purity testing, multi-format share incl. QR, QR scan via camera/image, scheduled update/test). Exotic protocols mieru/juicity/trusttunnel/amneziawg/ssr/tor are not supported on Windows yet and are labeled in the UI.

**Security prompts (please read):** the exe is self-signed (publisher CN=xiu fast, timestamped), not a Microsoft-trusted commercial signature, so SmartScreen may still show "Windows protected your PC" — click "More info -> Run anyway". Antivirus software may also prompt because the app changes the system proxy, uses TUN, and extracts core files on first run — choose Allow/Trust. TUN mode requires admin UAC approval; system-proxy mode does not. Verify the download: `xiu-fast-windows-1.6.22.exe` SHA-256 is `0a7f3f1e29523ea3fd834a16f731223a9855f11064505081aa2451ceb4c3a4c4`. Includes the fix for the black console window flashing during speed/purity tests and connecting (all core child processes run hidden), first-run desktop shortcut creation (once only, rebuild anytime in Settings), 100% default display size, and tighter section spacing. Download speed test: ~50MB, 4 parallel connections, multi-endpoint failover, live progress with cancel; blocked when not connected or in direct mode. Android v1.6.22 APK SHA-256 is `fcbfc43e98da91446b657e38090d1ca1e4409bbaac1dbb8b2cfd11d49938ba1d` (same signing key, installs over v1.6.21 with data kept).

## Disclaimer

For learning and lawful use only. You are responsible for complying with the laws and regulations of your region.