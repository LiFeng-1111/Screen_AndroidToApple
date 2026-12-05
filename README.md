# SVCast · 安卓串流苹果

把安卓手机的屏幕实时投到 iPad / iPhone 的浏览器上。任何 App（游戏、视频、演示）只要在手机后台运行，苹果设备打开一个网页就能看到。

**不需要 Mac、不需要 App Store、不需要越狱、不需要云服务器，数据只走局域网。**

> 起因：国区 App Store 下载不到某些游戏（比如星露谷），但安卓可以装 APK。于是做了这个「安卓画面 → 苹果屏幕」的局域网串流工具。手柄直接连安卓，iPad 只当显示器。

---

## 特性

- **两种传输模式**
  - `H.264`（推荐）：MediaCodec 硬件编码 + iPad 端 WebCodecs 硬解，延迟约 100–250ms，画面流畅
  - `MJPEG`：JPEG 逐帧，免证书，兼容性最好，延迟约 200–300ms
- **免安装接收端**：iPad 端就是一个网页，Safari 打开即用，可“添加到主屏幕”全屏
- **证书一键装**：H.264 需要 HTTPS，App 内置自签 CA，首次打开设置页会自动弹出「安装配置描述文件」确认框，装完自动检测并跳转
- **局域网直连**：手机内置 HTTP/HTTPS/WSS 服务，没有中转、没有云
- **自适应参数**：分辨率、帧率、码率可选
- **内建诊断**：日志文件、`/log`、`/diag`、WebSocket/HTTP 断开原因记录
- **后台保活辅助**：前台服务 + 屏幕常亮 + 静音音频 + Wi-Fi 低延迟锁（仍需系统白名单，见下）

---

## 快速开始

### 1. 安装

从 [Releases](../../releases) 下载 `SVCast-android.apk`（或直接使用仓库里的 `dist/SVCast-android.apk`），sideload 安装到安卓手机。

要求：Android 8.0+。

### 2. 手机端

1. 打开「安卓串流苹果」，选择模式（默认 H.264）
2. 点「开始串流」，允许录屏
3. 系统弹窗里**必须选「整个屏幕」**，不要选「分享单个应用」
4. 记下屏幕上的地址和二维码

### 3. iPad 端

- **H.264**：Safari 打开 `http://手机IP:8080` → 自动弹出安装证书 → 允许 → 设置里安装描述文件 → 打开「证书信任设置」里的完全信任 → 回到页面自动进入播放页
- **MJPEG**：Safari 直接打开 `http://手机IP:8080` 即可，无需证书

播放页建议「分享 → 添加到主屏幕」，以后全屏打开。

### 4. ⚠️ 必须设置后台白名单

**这是最容易踩的坑。** 国产 ROM 会在应用切到后台几秒后冻结进程，表现为：iPad 画面卡住 → 几秒后连接断开 → 切回 App 又自动恢复。

实测（华为 Mate 20 / EMUI 10）：仅开启「应用启动管理 → 手动管理 → 允许自启动 / 关联启动 / 后台活动」后恢复正常。

其他品牌类似：

| 品牌 | 设置路径 |
|---|---|
| 华为 / 荣耀 | 设置 → 电池 → 应用启动管理 → 关闭“自动管理” → 允许自启动/关联启动/后台活动 |
| 小米 / Redmi | 设置 → 应用设置 → 应用管理 → 本应用 → 省电策略 → 无限制；自启动打开 |
| OPPO / 一加 | 设置 → 电池 → 应用耗电管理 → 允许后台运行 |
| vivo | 设置 → 电池 → 后台耗电管理 → 允许后台高耗电 |
| 通用 | 最近任务里给应用卡片加锁；关闭系统“省电模式” |

App 内置「后台保活设置」「华为：应用启动管理」两个快捷入口。

---

## 两种模式怎么选

| | H.264 | MJPEG |
|---|---|---|
| 延迟 | 约 100–250ms | 约 200–300ms |
| 画质 | 好、流畅 | 一般，码率高 |
| 证书 | 需要（一次） | 不需要 |
| 系统要求 | iPadOS 16.4+（WebCodecs） | iPadOS 14+ |
| 适用 | 玩游戏、看视频 | 应急、老系统、不想装证书 |

---

## 工作原理

```
┌─────────────── 安卓手机 ───────────────┐
│  MediaProjection → VirtualDisplay      │
│         │                              │
│         ├─ H.264: MediaCodec 硬编       │
│         │        → HTTPS chunked :8443  │
│         │        → 网页 WebCodecs 解码   │
│         │                              │
│         └─ MJPEG: ImageReader → JPEG    │
│                  → HTTP chunked :8080   │
└───────────────────────────────────────┘
                 │ 同一 Wi-Fi / 手机热点
                 ▼
┌─────────────── iPad / iPhone ──────────┐
│  Safari → 全屏网页 → Canvas / <video>   │
└───────────────────────────────────────┘
```

**H.264 帧格式**（`/h264` 流，14 字节头）：

```
[0]      type: 1=avcC 配置, 2=视频帧
[1]      flags: bit0=关键帧
[2..9]   pts（微秒，大端）
[10..13] 负载长度
[14..]   AVCC 数据（4 字节长度前缀的 NAL）
```

**证书链**：App 首次启动生成本地 CA（RSA 2048，10 年）→ 按当前 IP 签发服务器证书（1 年，SAN=IP，EKU=serverAuth）→ iPad 安装一次 CA 描述文件即可，换 Wi-Fi 只需重签叶子证书。

**为什么不用 AirPlay / Miracast**：iPad 只能做 AirPlay 发送端，Apple 不允许第三方做接收端；iOS 也不支持 Miracast。所以只能走“两端跑同一个自定义协议”的路线，H.264 用 HTTPS+WebCodecs，MJPEG 用纯 HTTP。

---

## 构建

环境：JDK 17、Android SDK Platform 34、Build-Tools 34.0.0。

```bash
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

Windows 下用 `gradlew.bat`。详细说明见 [docs/构建说明.md](docs/构建说明.md)。

GitHub Actions 会自动构建 APK（见 `.github/workflows/build.yml`）。

---

## 目录结构

```
.
├── app/
│   └── src/main/
│       ├── assets/index.html          接收端网页（H.264 + MJPEG 双模式）
│       ├── java/com/local/svcast/
│       │   ├── MainActivity.java      参数界面、录屏授权、二维码、日志
│       │   ├── CaptureService.java    前台服务，编排两种管道
│       │   ├── H264Encoder.java       MediaCodec 硬编
│       │   ├── H264Hub.java           H.264 分块推流
│       │   ├── AvcUtils.java          Annex-B ↔ AVCC
│       │   ├── MjpegPipeline.java     MJPEG 采集
│       │   ├── WebServer.java         页面/证书/推流/日志接口
│       │   ├── CertManager.java       本地 CA 与证书签发
│       │   ├── Log2.java              文件日志
│       │   └── Net.java               局域网 IP
│       └── AndroidManifest.xml
├── docs/                              使用说明、构建说明、开发记录
├── dist/SVCast-android.apk            预编译包
└── gradlew, gradlew.bat, gradle/      Gradle Wrapper
```

---

## 已知限制

- **不传音频**（声音留在手机上）
- 苹果端只能看，不能反向操作
- 同一时间只支持 1 台接收设备
- H.264 模式依赖 iPadOS 16.4+ 的 WebCodecs
- APK 使用 debug 签名，仅供自用/内测，上架需自行配置正式签名
- 国产 ROM 必须手动加后台白名单，否则会被冻结

---

## 隐私与安全

- 所有数据只在局域网内传输，App 不向任何服务器上传内容
- 证书私钥只保存在 App 私有目录
- 安装的 CA 只用于本工具，不再使用时可在「设置 → 通用 → VPN 与设备管理」移除
- MJPEG 模式是明文 HTTP，公共 Wi-Fi 下注意

---

## 开发记录

从需求到 v5.2 的完整踩坑记录（含每个版本的 bug 与定位过程）见 [docs/开发记录.md](docs/开发记录.md)。

## License

[MIT](LICENSE)
