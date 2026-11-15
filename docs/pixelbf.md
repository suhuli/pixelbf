# pixelbf：iPhone 14 Pro (iOS 16.6) → Pixel 1 (Android 8.1) 个人改造版

上游：[qhhonx/backupduck](https://github.com/qhhonx/backupduck) v0.6.1（PolyForm Noncommercial 1.0.0，仅限非商业使用，许可证与声明原样保留）。
上游要求 iOS 18+ / Android 10+，本仓库把两端的系统下限降到 **iOS 16.4** 和 **Android 8.1 (API 27)**，其余逻辑不变。

## 工作方式（与上游一致）

1. iPhone 上的发送端读取相册原件（照片、视频、实况照片的 HEIC/JPG + MOV）。
2. 通过同一 Wi‑Fi 下的加密直连（扫码配对、证书固定、断点续传、校验和）传到 Pixel。
3. Pixel 上的接收端把实况照片封装成 Google 的 Motion Photo，写入 `DCIM/BackupDuck/`。
4. Google 相册对 `BackupDuck` 这个设备文件夹做备份（需要你在 Google 相册里手动打开）。

不需要 root 才能工作；root 只用于一处可选的增强（见下文“文件时间”）。

## 下载构建产物

Actions → **Build (Pixel 1 APK + iOS 16 IPA)** → 最新一次成功的运行 → Artifacts：

| 产物 | 用途 |
| --- | --- |
| `pixelbf-android-apk` | Pixel 1 直接安装（arm64，固定签名，可覆盖升级） |
| `pixelbf-ios-trollstore-tipa` | 用 TrollStore 安装（永久，不用续签） |
| `pixelbf-ios-unsigned-ipa` | 用 Sideloadly / AltStore 以自己的 Apple ID 签名安装（免费账号 7 天续签） |

## 安装

**Pixel 1**
1. 安装 APK，首次打开按引导走；出现“存储空间”权限时必须允许（Android 8.1 没有分区存储，写相册要这个权限）。
2. 电池优化选“不优化”，保持接收服务常驻。
3. 打开 Google 相册 → 媒体库 → 设备上的文件夹 → **BackupDuck** → 打开备份。
   **不要**给 `BackupDuckPending` 文件夹打开备份（那是正在写入的临时文件）。

**iPhone 14 Pro (iOS 16.6)**
- 推荐 TrollStore：iOS 16.6 的 A16 机型可用 TrollInstallerX 安装 TrollStore，然后直接打开 `.tipa`。
- 或者用 Sideloadly / AltStore 安装 `unsigned.ipa`。

装好后在 iPhone 上扫 Pixel 屏幕上的二维码配对，两台设备需在同一个 Wi‑Fi。

## 相对上游改了什么

**Android 接收端（minSdk 29 → 27）**
- 新增 `GalleryCompat.kt`：Android 8.1/9 的 MediaStore 没有 `IS_PENDING` / `RELATIVE_PATH` / `OWNER_PACKAGE_NAME`，
  改为“先写到 `DCIM/BackupDuckPending/`，校验通过后原子改名进 `DCIM/BackupDuck/` 并更新同一条索引记录”。Android 10+ 仍走上游原逻辑。
- 增加 `WRITE/READ_EXTERNAL_STORAGE`（仅 API ≤ 28）及运行时申请。
- `ImageDecoder`、`loadThumbnail`、`longVersionCode`、`signingInfo`、系统温控状态、无障碍标题等 API 28/29 调用加了回退。
- 文件时间：Android 8.1 的共享存储通常不允许应用改文件修改时间，失败时用 `su -c touch` 兜底（会弹一次 Magisk 授权）。
  带 EXIF 的照片不受影响；这只影响没有 EXIF 日期的图片/视频的排序时间。
- 关闭应用内更新检查（本仓库签名与上游不同，装不上上游的包）。
- CI 里用 lint 的 `NewApi` 规则把关：出现任何未加保护的新 API 调用，构建直接失败。

**iOS 发送端（部署目标 18.0 → 16.4）**
- 新增 `apps/apple/Shared/Compat16.swift`：为 iOS 17/18 才有的 API 提供回退
  （`onChange` 新签名、`ContentUnavailableView`、`navigationDestination(item:)`、新版 `Map`、符号动效、
  `UITab` 委托、`setTabBarHidden`、HDR headroom 等）。在新系统上仍调用系统原 API。
- 实时活动（灵动岛/锁屏进度）保留；其中的“暂停/继续”按钮需要 iOS 17，在 16 上不显示，改到 App 内操作。
- CI 先用 iOS 16.4 目标做全量类型检查，再用 Xcode 构建未签名包。

## 已知限制 / 尚未真机验证

本仓库的两端都只做到“编译通过 + 静态检查通过”，**还没有在 iPhone 14 Pro 16.6 和 Pixel 1 8.1 真机上跑过**。
首次使用建议先选几张照片 + 几张实况照片试传，重点确认：

1. Pixel 上 `DCIM/BackupDuck/` 出现文件，Google 相册里能看到并能播放实况（动态照片）。
2. iPhone 上各页面显示正常（iOS 16 上个别界面的间距、标签栏隐藏动画可能和 iOS 18 不同）。
3. TrollStore 版能完成配对（配对信息存钥匙串，依赖包里带的权限声明）。

遇到问题把 Pixel 端“设置 → 诊断/导出日志”或截图发出来即可继续修。
