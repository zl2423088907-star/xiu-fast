# xiu fast

**English** | [简体中文](README.zh-CN.md)

A lightweight Android proxy client with a hand-written native UI and the official open-source [sing-box](https://github.com/SagerNet/sing-box) core (libbox) embedded. "xiu" is the sound of wind passing by.

Current version: **1.5.1** (versionCode 11), package `com.shenling.xiufast`, arm64-v8a, minSdk 26.

## Highlights

- **Wide protocol coverage** — VLESS, VMess, Trojan, Shadowsocks, Hysteria / Hysteria2, TUIC, AnyTLS, ShadowTLS, Snell, SSH, WireGuard, OpenConnect, OpenVPN, Tailscale, SOCKS, HTTP, plus cold-protocol helpers: Mieru, Juicity, TrustTunnel, MASQUE / WARP (usque), AmneziaWG, ShadowsocksR and Tor.
- **Official open-source core** — sing-box 1.14.11 libbox built from the official source and embedded as a library. No repackaged closed core, no code or assets copied from other clients.
- **Hand-written native UI, light and fast** — plain Java, no cross-platform framework. Four-tab layout (Home / Nodes / Stats / Settings), big round connect button, real-time speed and traffic stats, node flags, protocol tags and latency chips.
- **No telemetry, no shell, no paywall** — no analytics SDK, no crash reporting upload, no device fingerprinting, no container / app-cloning, no remote plugin download, no ads, no paid unlock. What you install is what runs.
- **Restrained permissions** — only what a VPN client needs: network state, foreground service, notifications, boot receiver, Wi-Fi state, and package query for per-app routing. No camera, no contacts, no storage grab.
- **Real connection checks** — connectivity is verified against actual traffic, not just "core started". Includes a built-in conflict / self-check pass (double-tap connect, widget stale commands, node switching, speed-test vs. connect mutual exclusion, network switching, helper auto-restart) and an in-app log export with credentials redacted (links, UUIDs, passwords and keys are stripped before export).
- **Full routing toolbox** — subscription import with traffic/expiry display and auto-update, groups, auto-select fastest, chained proxies, manual node editing, raw JSON config editing, custom rules and DNS, multi-country routing templates, WebDAV backup, home-screen widget, quick-settings tile, dashboard, per-app bypass (select all / invert / clear), local proxy, exit-IP display, boot auto-start.
- **Three modes, plainly named** — Auto (pick fastest) / Rule / Global, plus direct. gVisor TUN stack for reliable TCP write-back on Android.

## Why this exists

Some popular clients bundle monetization shells, device-code reporting, server-pushed plugins or closed cores; others are polished but closed-source with telemetry. xiu fast keeps the good parts — broad protocols, per-app routing, groups, logs — and drops the rest: self-written UI, official open-source core, nothing phoning home.

## Protocols

| Family | Protocols |
| --- | --- |
| sing-box core | VLESS, VMess, Trojan, Shadowsocks, Hysteria, Hysteria2, TUIC, AnyTLS, ShadowTLS, Snell, SSH, WireGuard, OpenConnect, OpenVPN, Tailscale, SOCKS, HTTP |
| Bundled helpers | Mieru, Juicity, TrustTunnel, MASQUE / WARP (usque), AmneziaWG, ShadowsocksR, Tor |

Helpers run as separate official open-source binaries from the app's native library directory and are bridged into the core config.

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
export KEYSTORE_PASSWORD='...'
export KEY_ALIAS='...'
export KEY_PASSWORD='...'
./build.sh
```

`build.sh` compiles resources with aapt2, compiles Java against `android.jar` + libbox `classes.jar`, dexes with d8, assembles the APK with native libraries, zipaligns and signs. Output: `build/xiu-fast.apk`.

## Core sources and licenses

- App code in this repository: **GPL-3.0** (see [LICENSE](LICENSE)).
- sing-box / libbox: GPL-3.0, © nekohasekai — https://github.com/SagerNet/sing-box (license text in `app/assets/LICENSE-sing-box.txt`).
- Helpers keep their own licenses; texts are bundled in `app/assets/LICENSE-*.txt`: Mieru, Juicity (AGPL-3.0), TrustTunnel, usque (MASQUE/WARP), AmneziaWG (MIT), ShadowsocksR, Tor. Each helper is a separate program invoked as a subprocess; see its upstream repository for source.

## Known limitations

- arm64-v8a only; no 32-bit or x86 build.
- Cold-protocol helpers are packaged from official binaries / source cross-builds; each helper's on-device startup has not been individually verified on real hardware yet, and TrustTunnel's Linux static binary is the biggest startup risk.
- Long-run stability (overnight, network switching, lock screen) is still being observed; a successful build is not proof of stability.
- No QR-code scanning (by design — no camera permission); import by link, subscription URL or paste.
- iOS / Windows versions do not exist.

## Disclaimer

For learning and lawful use only. You are responsible for complying with the laws and regulations of your region.
