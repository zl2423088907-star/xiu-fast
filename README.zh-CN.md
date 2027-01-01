# xiu fast

[English](README.md) | **简体中文**

轻量 Android 代理客户端：自写原生界面 + 官方开源 [sing-box](https://github.com/SagerNet/sing-box) 核心（libbox 嵌入）。「xiu」是风吹过的声音。

当前版本：**1.6.23**（versionCode 43），包名 `com.shenling.xiufast`，arm64-v8a，minSdk 26（Android 8.0+）。

## 下载

到 [Releases](https://github.com/zl2423088907-star/xiu-fast/releases) 下载最新 APK。

安装说明：v1.6.1 起使用同一签名，后续版本可直接覆盖安装、数据保留；与 v1.5.1 / v1.6.0 原签名不同，覆盖那两个版本需先卸载再装。

## v1.6.23 更新

- **城市音译+意译双名注明（安卓 + Windows 双端）**：确有通行双名的 14 个城市，节点卡与纯净度详情同时标注音译和意译/别名，如「菲尼克斯（凤凰城）Phoenix」「旧金山（三藩市）」「悉尼（雪梨）」；没有双名的只显示一个中文名，不硬凑。
- **节点卡纯净度行防截断**：城市名完整显示，不再被省略号吃掉。
- **双端全面审查修复**：安卓修复 helper 白名单、测速超时误删防护、抽屉返回键、扫码防叠加等；Windows 修复连接竞态、系统代理恢复、分组按钮、仪表盘鉴权、WebDAV 安全、分享旧凭据等。

## 功能

- **协议齐全**：VLESS、VMess、Trojan、Shadowsocks、Hysteria / Hysteria2、TUIC、AnyTLS、ShadowTLS、Snell、SSH、WireGuard、OpenConnect、OpenVPN、Tailscale、SOCKS、HTTP，外加冷门协议 helper：Mieru、Juicity、TrustTunnel、MASQUE / WARP（usque）、AmneziaWG、ShadowsocksR、Tor。
- **双测试核心**：测速与纯净度各跑独立核心进程并行检测，连接核心不受影响、互不等待。三档测速（默认并发 10 / 快速 20 / 极速 30 + 失败复测确认），真实经节点探针、无缓存；纯净度真实经节点出口查 IP 属性（住宅/机房、代理/托管标志，两源交叉，公式透明，查不到标检测失败绝不编分），详情含出口 IP、国家/地区中英文；v1.6.22 起节点卡纯净度行显示出口国家·城市（如「出口 荷兰·阿姆斯特丹 NL」），详情分行显示国家/地区、省/州、城市（中英文），城市缺失退地区/国家不编造。
- **入口互通导入**：粘贴导入 / 加订阅 / 导入本组 / 更新订阅任一入口自动识别内容——订阅链接、节点链接、ulink、Base64、Clash YAML、sing-box JSON 粘错框也能走对流程；订阅被拦截时自动用内置 WARP 通道引导拉取。
- **扫一扫**：扫节点/订阅二维码或相册选图识别，自动识别类型导入。相机权限仅在点「扫一扫」时申请；相册零权限（系统选图器，只拿到你选中的那一张，不申请任何存储/相册权限）。
- **长按分享**：单个节点分享/复制，可选导出格式 v2rayNG 链接（默认）/ Clash YAML / sing-box JSON / ulink / Base64 / 二维码图（可分享图片、保存相册）；无原始链接的节点自动重构标准链接。
- **订阅管理**：流量用量/剩余/到期显示，定时更新订阅、定时测试、自动去掉不通节点（收藏/当前节点永不误删）。
- **节点管理**：分组（长按测速/导入本组/重命名/删除）、收藏抽屉、延迟排序、自动选择最快、链式代理、手动新建/编辑、JSON 编辑器。
- **路由与分流**：自定义路由规则、自定义 DNS、分流模板、国内直连、广告拦截、分应用代理、本地代理、出口 IP 显示。
- **界面**：四栏（首页/节点/统计/设置），地球连接按钮（圈色表状态、散射光芒），显示大小滑杆 + 自适应缩放，实时速度与流量统计；全部灰色原生弹窗已优化为统一底部抽屉翻滚式（共 55 处，含链式代理选节点、手动/JSON 编辑、自定义规则/DNS、WebDAV、日志、删除确认等），长列表抽屉内滚动、选中金色高亮、右上角 ❌。
- **其他**：WebDAV 备份、网页仪表盘、桌面小部件、快捷设置磁贴、开机自启、日志导出（凭据脱敏）。
- **无遥测、无广告、无付费墙**：无分析 SDK、无崩溃上传、无设备指纹、无远程插件下载。装的是什么，跑的就是什么。

## 权限说明

仅 VPN 客户端必需：网络状态、前台服务、通知、开机广播、Wi-Fi 状态、分应用所需的包查询，外加**相机权限（仅扫一扫时申请，不扫不弹）**。相册零权限：选图走系统选图器，保存二维码走 MediaStore 插入自有图片，均不申请存储/相册权限。无通讯录、无定位。

## 协议列表

| 来源 | 协议 |
| --- | --- |
| sing-box 核心 | VLESS, VMess, Trojan, Shadowsocks, Hysteria, Hysteria2, TUIC, AnyTLS, ShadowTLS, Snell, SSH, WireGuard, OpenConnect, OpenVPN, Tailscale, SOCKS, HTTP |
| 内置 helper | Mieru, Juicity, TrustTunnel, MASQUE / WARP (usque), AmneziaWG, ShadowsocksR, Tor |

Helper 为各官方开源二进制，从应用 native 库目录以子进程运行并桥接进核心配置。扫码/二维码生成使用开源 ZXing core（Apache-2.0），离线运行。

## 构建

仓库包含应用源码（Java）、文本资源、构建脚本与第三方许可文本。二进制产物不入库：sing-box libbox AAR、helper 二进制、规则集 `.srs` 与启动图标需另行获取/构建（见英文 README Building 一节），签名密钥永不入库。需要 JDK 17、Android SDK build-tools 34.0.0、platform android-34。

## 许可

- 本仓库应用代码：**GPL-3.0**（见 [LICENSE](LICENSE)）。
- sing-box / libbox：GPL-3.0，© nekohasekai — https://github.com/SagerNet/sing-box
- ZXing core：Apache-2.0 — https://github.com/zxing/zxing
- 各 helper 保留自身许可，文本随包附在 `app/assets/LICENSE-*.txt`。

## 已知限制

- 仅 arm64-v8a，无 32 位 / x86 版。
- 无 iOS 版。

## Windows 版（v1.6.20 起）

到 [Releases](https://github.com/zl2423088907-star/xiu-fast/releases/tag/v1.6.23) 下载单个 `xiu-fast-windows-1.6.23.exe`，双击运行即可，不用解压、不用装运行库。首次运行自动把核心文件（sing-box / wintun / usque / 规则集）释放到 `%AppData%\xiu-fast\runtime\1.6.23\` 并做 SHA-256 校验，之后复用不重复释放；双击打开独立桌面窗口（不是浏览器网页）——界面 1:1 复刻安卓版（主页地球光圈、节点页、统计、设置、底部抽屉与全部动态效果），窗口拉大/拉小/最大化时界面等比缩放跟随，窗口大小位置会被记住；关闭窗口最小化到托盘保持连接，托盘右键可连接/断开/退出；exe、任务栏、托盘图标与安卓版同款 X 图标（如 Windows 显示旧图标，刷新桌面或改文件名清图标缓存）。桌面窗口用系统自带 WebView2（Win10/11 一般自带），缺失时会提示并暂时改用浏览器打开，功能不受影响。默认系统代理模式（无需管理员，断开自动恢复原代理设置）；TUN 模式需管理员 UAC 提权（wintun 随包）。核心为官方 sing-box 1.14.12 Windows 版，WARP 经 usque 助手。功能对齐 Android v1.6.23（入口互通导入、订阅流量、分组收藏、双核心并行测速+纯净度、多格式分享含二维码、扫一扫摄像头/图片、定时更新/测试）。冷门协议 mieru/juicity/trusttunnel/amneziawg/ssr/tor Windows 版暂不支持，界面会标注。

**安全拦截处理（请先看）**：exe 为自签名（发布者 CN=xiu fast，带时间戳），不是微软信任的商业签名，SmartScreen 仍可能弹「Windows 已保护你的电脑」，点「更多信息 → 仍要运行」。杀毒软件也可能因为改系统代理、TUN、首次释放核心文件而提示，选允许/信任。TUN 模式需要管理员 UAC，系统代理模式不需要。下载核对：`xiu-fast-windows-1.6.23.exe` 的 SHA-256 为 `5b4fbab12296c0f79aa0814821273cfdd0099e0179e3de3ed305ec9043453280`；安卓 `xiu-fast-1.6.23.apk` 的 SHA-256 为 `02a4e327773cf65919143a5def8db48cbaec81b73a54d0666b9e1a2ddd0ba2ce`（同签名覆盖 v1.6.22、数据保留）。含测速/测纯净度/连接黑窗闪现修复（子进程全部隐藏窗口）、首次运行自动创建桌面快捷方式（只建一次，设置里可手动重建）、显示大小默认 100%、板块间距收紧。下载测速约 50MB、4 路并行、多端点自动切换、实时进度可取消，未连接/直连模式会拦截提示。

## 免责声明

仅供学习与合法用途，使用者须自行遵守所在地区的法律法规。