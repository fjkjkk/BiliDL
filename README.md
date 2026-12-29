<div align="center">

# BiliDL

**双模、极简、零 DexKit 的 B 站视频数据与下载助手（支持无 Root 分享直达 + LSPosed 页内注入）**

<p>
  <a href="https://github.com/fjkjkk/BiliDL/releases/latest">
    <img alt="Latest Release" src="https://img.shields.io/github/v/release/fjkjkk/BiliDL?style=flat-square&color=FB7299&label=Release" />
  </a>
  <a href="https://github.com/fjkjkk/BiliDL/actions/workflows/build.yml">
    <img alt="Build" src="https://img.shields.io/github/actions/workflow/status/fjkjkk/BiliDL/build.yml?style=flat-square&label=CI" />
  </a>
  <img alt="Dual Mode" src="https://img.shields.io/badge/Mode-无Root分享%20%2B%20LSPosed%20API%20102%2B-FB7299?style=flat-square&logo=android&logoColor=white" />
  <img alt="Encryption" src="https://img.shields.io/badge/Security-Keystore%20AES--256--GCM-2EA043?style=flat-square" />
  <img alt="Android" src="https://img.shields.io/badge/Android-9.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" />
  <img alt="APK Size" src="https://img.shields.io/badge/APK-~175%20KB-222226?style=flat-square" />
  <a href="LICENSE">
    <img alt="License" src="https://img.shields.io/badge/License-MulanPubL--2.0-blue?style=flat-square" />
  </a>
</p>

<p>
  <a href="https://github.com/fjkjkk/BiliDL/releases/latest"><b>⬇️ 下载最新版</b></a> •
  <a href="#-双模工作方式">双模工作方式</a> •
  <a href="#-核心特性">核心特性</a> •
  <a href="#-账号与强加密设计">强加密设计</a> •
  <a href="#-安装与使用">安装使用</a> •
  <a href="#-源码构建">源码构建</a> •
  <a href="#-免责声明与致谢">免责与致谢</a>
</p>

</div>

---

> [!NOTE]
> **无 Root 也能用，有 LSPosed 更顺手**：
> - **无注入模式**：任意安卓手机直接安装，在 B 站（或微信/浏览器）点 **分享 → 更多 → 用 BiliDL 解析下载**，原地弹出半透明底部卡片即可查看数据与下载原画 MP4。
> - **LSPosed 注入模式**：启用模块后，在 B 站视频详情页简介区直接注入 **`视频数据 | 下载视频`** 按钮，零跳转直达并自动复用宿主登录态。

## 🔀 双模工作方式

| 对比维度 | 无注入模式（系统分享 / 粘贴链接） | LSPosed 注入模式（API 102+） |
| :--- | :--- | :--- |
| **Root / 框架要求** | **无需 Root、无需任何框架** | 需要支持 Modern Xposed API 102+ 的 LSPosed |
| **触发方式** | B 站「分享 → 更多 → BiliDL」原地浮窗 / App 内粘贴链接 | B 站视频详情页展开简介区点击 `视频数据 \| 下载视频` |
| **账号登录态** | **一键跳转 B 站 App 确认授权**（零密码/零短信），**StrongBox / TEE 硬件级 AES-256-GCM 加密存储** | 自动反射读取 B 站宿主当前登录态，免二次登录 |
| **支持链接 / ID** | `b23.tv` / `bili2233.cn` 短链重定向、完整网址、纯 `BV` / `av` 号、自动识别 `?p=` 分 P | 结构化解析当前页 `Uri` / `Intent`，杜绝 `av2av` 误匹配与预加载串片 |

## ✨ 核心特性

| 能力模块 | 功能细节 |
| :--- | :--- |
| **📊 视频数据面板** | • 高清原图封面预览、一键保存至相册（`Pictures/BiliDL/`）与复制封面直链<br>• 标题、UP 主、BVID/AID（点击复制）、分区、时长、发布时间及完整互动数据<br>• 枚举当前视频所有可用视频轨（画质 / 编码 / 分辨率 / 帧率 / 码率 / 预估体积）与音频轨 |
| **⬇️ 下载队列、记录与通知** | • 支持 **视频编码选择与独立音轨下载**（`AVC / HEVC / AV1 / 音轨`），可单独下载 Hi-Res FLAC、杜比全景声、AAC 192K/132K/64K 等各规格音轨，持久化偏好并实时重算预估体积<br>• **防重复下载**：串行下载队列实时拦截重复入队；已下载画质/音轨标记 `已下载`，再次点击先弹窗确认并支持覆盖导出避免 `(1).mp4` 残留<br>• **下载列表与通知栏进度**：主页及弹窗顶部「记录」实时查看进行中任务与历史记录，系统通知栏显示进度/速度，完成后点通知或记录直接播放<br>• 支持多 P 切换、`backup_url` 节点回退、非 DASH `durl` 兜底，内置 `MediaMuxer` 封装（动态缓冲、保留 B 帧 PTS）导出为 `Download/BiliDL/<标题>_<BV号>.mp4` / `.m4a` |
| **🪶 极简零负担** | • 整包仅 **~175 KB**，零第三方运行时依赖，自带暗粉自适应矢量图标（支持 Material You 单色主题图标）<br>• 支持**一键隐藏桌面图标**（隐藏后仍可经 LSPosed 或点击分享浮窗顶部 `BiliDL` 进入主页）<br>• 无全屏水印、不修改播放器内核、不屏蔽广告、零 DexKit 依赖，可与任意其他模块和平共存 |

## 🔐 账号与强加密设计

无注入模式下，若用户选择登录自己的 B 站账号以解锁 1080P+ / 4K / 大会员画质，BiliDL 对本地账号凭据实施端到端强保护：

- **硬件级密钥托管**：优先通过 Android **StrongBox 安全芯片**（不支持时自动降级为 **TEE 硬件可信执行环境**）在 `AndroidKeyStore` 中生成不可导出的 **256 位 AES 密钥**，密钥材料永不离开硬件安全区。
- **认证加密防篡改**：采用 **`AES-256-GCM`（128-bit 认证标签 + 每次加密强制硬件随机 96-bit IV + AAD 绑定）**，密文一旦被篡改或跨上下文移植即刻校验失败。
- **零明文残留与防截屏**：登录页强制启用 `FLAG_SECURE` 防截屏/防最近任务缩略图；首选「跳转 B 站 App 一键授权」全程不启动 WebView、不产生任何浏览器缓存；若使用备用移动端网页登录，提取 `SESSDATA` 校验并加密落盘后**立即彻底销毁 `CookieManager`、`WebStorage`、缓存与历史记录**；Manifest 全局关闭 `allowBackup`。
- **一键销毁**：在主页点击「退出并销毁密钥」，同时清空本地密文并从 `AndroidKeyStore` 删除硬件密钥。

## 📦 安装与使用

### 环境要求

- **系统**：Android 9.0 及以上（`minSdk 28`）
- **无注入模式**：任意 Android 9.0+ 设备直接安装即用
- **LSPosed 注入模式（可选）**：支持 **Modern Xposed API 102+** 的框架，作用域支持 `tv.danmaku.bili`、`com.bilibili.app.blue`、`com.bilibili.app.in`

### 快速开始

1. 前往 [Latest Release](https://github.com/fjkjkk/BiliDL/releases/latest) 下载最新 `BiliDL-*.apk` 并安装。
2. **无注入用法**：打开 BiliDL（可选登录 B 站账号以解锁高画质）→ 在 B 站视频页点 **分享 → 更多 → 用 BiliDL 解析下载**，或在 BiliDL 主页粘贴链接/BV 号直接解析。
3. **LSPosed 用法**：在 LSPosed 管理器中启用 **BiliDL** 并勾选 `tv.danmaku.bili`，强行停止后重启 B 站，视频详情页简介区即出现 **`视频数据 | 下载视频`**。

> [!TIP]
> 若你同时启用了其他会在简介栏注入下载按钮的模块（如 BBZQ），建议关闭其「视频下载」开关，避免简介区出现重复入口。

### 导出路径

- **视频文件**：`Download/BiliDL/<视频标题>_<BV号>.mp4`（多 P 视频自动追加 `_P<分P序号>`）
- **独立音轨**：`Download/BiliDL/<视频标题>_<BV号>.m4a`（原始裸 FLAC 流自动导出为 `.flac`）
- **高清封面**：`Pictures/BiliDL/<视频标题>_<BV号>.<jpg|png|webp>`

## 🛠️ 源码构建

基础要求：**JDK 21** + Android SDK（`compileSdk 37.2` / `build-tools 37.0.0`）：

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

构建产物输出至 `app/build/outputs/apk/release/app-release.apk`。

<details>
<summary><b>展开查看：自定义 Release 签名与 GitHub Actions Secrets 配置</b></summary>

<br>

未提供签名配置时，Release 构建默认回退使用本地 `debug` 签名，方便直接拉库验证。如需使用正式密钥签名，可在项目根目录创建 `signing.properties`（已被 `.gitignore` 忽略），或通过环境变量注入：

```properties
KEYSTORE_FILE=release.jks
KEYSTORE_PASSWORD=your_store_password
KEYSTORE_ALIAS=your_key_alias
KEYSTORE_ALIAS_PASSWORD=your_key_password
```

仓库内置了 [`.github/workflows/build.yml`](.github/workflows/build.yml)，推送 `v*` 标签（如 `v1.2.0`）时会自动运行单测、编译并发布 GitHub Release。如需 CI 自动正式签名，在仓库 `Settings → Secrets and variables → Actions` 中配置以下 4 项即可：

- `KEYSTORE_BASE64`（keystore 文件的 Base64 编码）
- `KEYSTORE_PASSWORD`
- `KEYSTORE_ALIAS`
- `KEYSTORE_ALIAS_PASSWORD`

</details>

<details>
<summary><b>展开查看：核心目录结构</b></summary>

```text
app/src/main/java/io/github/bilidl/
├── BiliDlModule.kt               # Modern Xposed API 102 模块入口
├── MainActivity.kt               # 双模主页：加密账号状态、快捷解析与引导
├── core/
│   ├── BvidCodec.kt              # aid ↔ bvid 编解码与输出文件名净化
│   ├── HostAccountCookies.kt     # 宿主登录态 Cookie 反射读取（LSPosed 模式）
│   └── VideoIdentityResolver.kt  # 结构化 Uri/Intent BVID 与 CID 解析
├── security/
│   └── SecureSessionStore.kt     # StrongBox/TEE AndroidKeyStore AES-256-GCM 强加密存储
├── hook/
│   └── DescButtonInjector.kt     # 简介栏 TextView.setText 注入与 Intent 追踪
├── net/
│   └── BiliApiClient.kt          # 纯 HttpURLConnection Web API、b23 短链解析与编码筛选
├── download/
│   ├── DownloadHistoryStore.kt   # 实时下载队列状态、持久化历史与防重复校验
│   ├── DownloadNotifier.kt       # 系统通知栏实时进度、完成点击播放与失败提示
│   ├── MediaMuxerUtil.kt         # 动态缓冲 MP4 封装（完整保留 B 帧 PTS）
│   └── VideoDownloadManager.kt   # 串行队列调度、并行拉流与 MediaStore 覆盖导出
└── ui/
    ├── BiliDialogs.kt            # 视频数据面板、下载弹窗与分享双 Tab 浮窗
    ├── ShareDialogActivity.kt    # 透明浮层 Activity（ACTION_SEND 分享入口）
    └── LoginActivity.kt          # FLAG_SECURE 一键跳转 B 站授权 / 备用移动端网页登录与痕迹销毁
```

</details>

## ⚖️ 免责声明与致谢

> [!WARNING]
> - 本项目仅通过标准公开 Web API 与用户自有合法登录态获取媒体元数据与播放流，**不绕过任何大会员、付费课程、充电专属或 DRM 权限限制**。
> - 本项目仅供 Android / Xposed 技术学习交流与个人合法离线备份使用，请尊重创作者版权，严禁将下载内容用于二次搬运或任何商业用途。

### 致谢

- 简介栏注入位置思路与宿主 Cookie 读取方式参考自开源项目 [HSSkyBoy/BBZQ](https://github.com/HSSkyBoy/BBZQ)
- Modern Xposed 接口基于 [libxposed/api](https://github.com/libxposed/api)

### 开源协议

本项目基于 **木兰公共许可证，第 2 版（MulanPubL-2.0）** 开源，完整条款见 [LICENSE](LICENSE)。
