# Skyphone Android Overlay (研究原型)

纯安卓端（无运行时 ADB / 电脑依赖）悬浮窗控制原型：
`MediaProjection` 本机采屏 → `org.webrtc` H.264 推流至 ChatGPT Skydive (`/realtime/sd`) → `skydive_v1` DataChannel 接收 `computer.*` 动作 → 本机 `AccessibilityService` 注入触控与文字 → 回传 `computer.command.results`。

## 构建要求

- JDK 21（例如 `export JAVA_HOME=/opt/homebrew/opt/openjdk@21`）
- Android SDK：`platform-tools`、`platforms;android-36`、`build-tools;36.0.0`
  （`export ANDROID_HOME=~/Library/Android/sdk`）
- Gradle Wrapper 8.11.1 + AGP 8.9.1 + Kotlin 2.0.21

```sh
cd android
./gradlew testDebugUnitTest assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

## 安装与权限

运行时不需要 ADB；ADB 仅用于安装、一次性授权、导入调试凭证与查看 logcat。

```sh
PKG=com.skyphone.overlay.debug
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
# Android 13+ 侧载应用默认开启“受限制的设置”，需允许后才能打开无障碍：
adb shell appops set $PKG ACCESS_RESTRICTED_SETTINGS allow
adb shell settings put secure enabled_accessibility_services \
  $PKG/com.skyphone.overlay.input.SkyAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

普通用户手动开启步骤见 `../docs/android-overlay-feasibility.md`。

## 调试期凭证与网络（仅调试用）

- 凭证：App 启动后可将调试 `auth.json` 推送到
  `/sdcard/Android/data/com.skyphone.overlay.debug/files/auth_import.json`，
  在首页点击「从外部中转目录导入调试凭证」，App 会复制到私有目录 `files/auth.json` 并立即删除外部中转文件。
  **切勿将真实 token / cookie 写入仓库、日志或 PR。**
- 网络：若手机无法直连 `chatgpt.com`，调试期可在 Mac 上执行
  `adb reverse tcp:7890 tcp:7890`，并在 App 的「HTTP 代理」中填入 `http://127.0.0.1:7890`。
  注意 HTTP 代理仅承载 HTTPS 握手（TCP CONNECT），WebRTC 媒体（ICE/UDP）仍由手机直接连接远端候选地址。

## 目录结构

- `MainActivity.kt`：权限引导、代理/端点配置、任务输入、中文注入与 `FLAG_SECURE` 测试入口
- `service/OverlayService.kt`：前台服务（`specialUse` + `mediaProjection`）、会话生命周期、旋转监听、命令队列
- `ui/OverlayController.kt`：可拖动悬浮球与白底黑字控制面板（支持自动隐藏 / 小悬浮球 / `FLAG_SECURE` / 穿透模式）
- `capture/ProjectionCapturer.kt`：`MediaProjection` → `VirtualDisplay` → `SurfaceTextureHelper` → WebRTC `VideoFrame`，支持导出采屏 PNG 验证悬浮窗是否入画
- `capture/Geometry.kt`：16 像素对齐、长边 ≤1056 的编码尺寸计算与物理/编码坐标映射
- `webrtc/SkydiveRtcClient.kt`：SDP offer/answer 握手、H.264 `42e01f` 优先协商、`skydive_v1` DataChannel 协议与 RTC 统计
- `net/SkydiveApi.kt`：握手报文与速度档位（Default `sd-fast` / Fastest `sd-ultrafast`），首页开发者区可切换并持久化到 `SharedPreferences`
- `input/SkyAccessibilityService.kt` & `input/CommandExecutor.kt`：点按、右键长按（600ms）、滑动/拖拽、`continueStroke`、多指 pinch 实验、Back/Home/Recents、Android 13+ `AccessibilityService.inputMethod.commitText` 中文输入
