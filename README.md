# 澄音 (PureMusic) — 安卓全格式本地音乐播放器

一款界面简洁、支持绝大多数音频格式、支持本地文件夹导入并自动联网匹配歌词的 Android 音乐播放器（Kotlin + Jetpack Compose + Material 3 + Media3 ExoPlayer + FFmpeg）。

## 核心功能

- **全格式音频解码**：基于 `AndroidX Media3 (ExoPlayer)` 与 `Jellyfin FFmpeg Decoder`，支持 MP3、FLAC、ALAC、APE、WAV、OGG、Opus、AAC、M4A、WMA、AC3、DTS、AIFF、WavPack 等绝大多数常见与无损音频格式。
- **本地文件夹 & 单曲导入**：通过 Android 原生 Storage Access Framework (SAF) 选择任意本地文件夹（自动递归扫描子文件夹并持久化读取权限），或单独添加多首歌曲，无需繁琐的全局存储权限。
- **自动联网匹配歌词**：播放时自动通过 [LRCLIB](https://lrclib.net) 免费开放歌词库匹配并本地缓存，支持 `[mm:ss.xx]` 时间轴逐行高亮滚动与手动重新搜索歌词。
- **简洁优雅界面**：Material 3 深色沉浸式设计，支持封面/歌词视图一键切换、迷你播放条、随机/循环播放、通知栏与锁屏媒体控制。

---

## 如何打包成 APK 安装到手机

### 方法一：使用 GitHub Actions 云端自动打包（无需安装 Android Studio）

1. 在 GitHub 上新建一个仓库（公开或私有均可），将本项目所有文件上传（Push）到仓库。
2. 打开仓库页面的 **Actions** 标签页，选择 **Build Android APK**，点击 **Run workflow**（或每次 Push 代码时自动触发）。
3. 等待约 2~3 分钟构建完成后，在构建详情页底部的 **Artifacts** 中下载 `PureMusic-debug-apk`，解压后即可获得 `app-debug.apk`，传到安卓手机点击安装即可。

### 方法二：使用 Android Studio 本地编译

1. 下载并安装最新版 [Android Studio](https://developer.android.com/studio)。
2. 选择 **Open**，打开本 `PureMusicPlayer` 文件夹，等待 Gradle 自动同步依赖。
3. 点击顶部菜单 **Build > Build Bundle(s) / APK(s) > Build APK(s)**。
4. 编译完成后，点击右下角提示中的 **locate**，即可在 `app/build/outputs/apk/debug/app-debug.apk` 找到安装包。
