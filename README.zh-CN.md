# xiu fast

[English](README.md) | **简体中文**

轻量安卓代理客户端：自写原生界面 + 官方开源 [sing-box](https://github.com/SagerNet/sing-box) 核心（libbox）嵌入。xiu 是风吹过的声音。

当前版本：**1.5.1**（versionCode 11），包名 `com.shenling.xiufast`，arm64-v8a，最低安卓 8.0（minSdk 26）。

## 优点

- **协议全** —— VLESS、VMess、Trojan、Shadowsocks、Hysteria / Hysteria2、TUIC、AnyTLS、ShadowTLS、Snell、SSH、WireGuard、OpenConnect、OpenVPN、Tailscale、SOCKS、HTTP，外加冷门协议 helper：Mieru、Juicity、TrustTunnel、MASQUE / WARP（usque）、AmneziaWG、ShadowsocksR、Tor。
- **官方开源核心** —— sing-box 1.14.11 libbox 从官方源码构建、库嵌入。不是二次打包的闭源核心，没抄其他客户端的代码和素材。
- **自写原生界面，轻快** —— 纯 Java，没有跨平台框架。底部四栏（首页 / 节点 / 统计 / 设置）、大圆形连接按钮、真实速度与流量统计、节点国旗、协议标签、延迟胶囊。
- **无上报、无壳、无付费墙** —— 没有统计 SDK、没有崩溃上报、没有设备指纹、没有分身容器、没有服务器远程下发插件、没有广告、没有付费解锁。装的是什么，跑的就是什么。
- **权限克制** —— 只有 VPN 客户端必需的：网络状态、前台服务、通知、开机启动、Wi-Fi 状态，以及分应用绕过要的查应用列表。不加相机、不读通讯录、不乱要存储。
- **真实连接检测** —— 连通性按真实流量验证，不是“核心启动了就算连上”。内置冲突自检（按钮慢二次点击、小部件旧指令重放、切节点、测速与连接互斥、网络切换、helper 死亡自动重启），日志导出自动脱敏（链接、UUID、密码、Key 导出前全部抹掉）。
- **路由工具齐全** —— 订阅导入带流量/到期显示与自动更新、分组、自动选最快、链式代理、手动编辑节点、JSON 配置编辑、自定义规则与 DNS、多国路由模板、WebDAV 备份、桌面小部件、快捷磁贴、仪表盘、分应用绕过（全选 / 反选 / 清空）、本地代理、出口 IP、开机自启。
- **三模式说人话** —— 自动（选最快）/ 规则 / 全局，外加直连。TUN 用 gVisor 栈，安卓上 TCP 回写可靠。

## 为什么做这个

有些热门客户端带变现壳、设备码上报、服务器下发插件或闭源核心；有些体验好但闭源带遥测。xiu fast 把好用的留下——协议全、分应用、分组、日志——其余砍掉：自写界面、官方开源核心、不往外报任何东西。

## 协议支持

| 类别 | 协议 |
| --- | --- |
| sing-box 核心 | VLESS、VMess、Trojan、Shadowsocks、Hysteria、Hysteria2、TUIC、AnyTLS、ShadowTLS、Snell、SSH、WireGuard、OpenConnect、OpenVPN、Tailscale、SOCKS、HTTP |
| 内置 helper | Mieru、Juicity、TrustTunnel、MASQUE / WARP（usque）、AmneziaWG、ShadowsocksR、Tor |

helper 是各自官方开源的独立程序，从应用原生库目录运行，再桥接到核心配置里。

## 构建

本仓库只放应用源码（Java）、文本资源、构建脚本和第三方许可证文本。二进制不进仓库：sing-box libbox AAR、helper 二进制、规则集 `.srs`、启动图标需另行获取/构建（见下），签名密钥永不进仓库。

环境：JDK 17、Android SDK build-tools 34.0.0、platform android-34。

1. 从官方 sing-box 源码（v1.14.11）构建 libbox：克隆 https://github.com/SagerNet/sing-box，按其安卓 libbox 构建方式（`make lib_android` / gomobile）产出 `libbox.aar`，放到 `vendor/`。
2. helper 二进制（arm64-v8a）放到 `app/jniLibs/arm64-v8a/`，命名 `lib<kind>.so`（`mieru`、`juicity`、`usque`、`trusttunnel`、`amneziawg`、`ssr`、`tor`），各自取官方开源发布包或源码交叉编译。
3. 规则集（`geosite-cn.srs`、`geoip-cn.srs`、`geosite-category-ads-all.srs`、`geosite-category-ru.srs`、`geoip-ru.srs`、`geosite-category-ir.srs`、`geoip-ir.srs`）放到 `app/assets/`，可从 sing-box 规则集仓库获取。
4. 启动图标放到 `app/res/mipmap-*/ic_launcher.png`。
5. 用环境变量给签名信息，运行构建：

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_SDK=/path/to/Android/sdk
export KEYSTORE=/path/to/your-release.jks
export KEYSTORE_PASSWORD='...'
export KEY_ALIAS='...'
export KEY_PASSWORD='...'
./build.sh
```

`build.sh` 用 aapt2 编译资源、javac 对 `android.jar` + libbox `classes.jar` 编译、d8 转 dex、组装带原生库的 APK、zipalign 后签名。产物：`build/xiu-fast.apk`。

## 核心来源与许可证

- 本仓库应用代码：**GPL-3.0**（见 [LICENSE](LICENSE)）。
- sing-box / libbox：GPL-3.0，© nekohasekai —— https://github.com/SagerNet/sing-box（许可证文本在 `app/assets/LICENSE-sing-box.txt`）。
- 各 helper 保留各自许可证，文本在 `app/assets/LICENSE-*.txt`：Mieru、Juicity（AGPL-3.0）、TrustTunnel、usque（MASQUE/WARP）、AmneziaWG（MIT）、ShadowsocksR、Tor。helper 都是独立程序、子进程调用，源码见各自上游仓库。

## 已知限制

- 只支持 arm64-v8a，没有 32 位和 x86 版。
- 冷门 helper 打包自官方二进制 / 源码交叉编译，逐个真机启动尚未全部实测，TrustTunnel 的 Linux 静态包是最大启动风险。
- 长时间稳定性（挂夜、切网、锁屏）还在观察，构建成功不等于稳定。
- 不做扫码（有意为之，不加相机权限）；导入走链接、订阅地址或粘贴。
- 没有 iOS / Windows 版。

## 免责声明

仅供学习与合法使用，使用者自行遵守所在地区法律法规。
