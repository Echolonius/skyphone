# Skyphone Android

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

## 使用

- 首次打开可直接跳过引导。设置里的「重看新手引导」可以重播。教学中的「打开设置」只在本地模拟，随时可退出。关闭系统动画后直接显示静态标志。
- 已有有效会话继续使用。「使用 ChatGPT 登录」需要已注册的公开客户端和已验证的 App Link，未配置时会提示暂未开放。登录后可确认身份，实时会话仍需单独授权。退出会结束当前会话并清除本机登录信息，当前无法通过身份登录恢复实时授权。详见[登录接入说明](app-links/README.md)。
- 轻点悬浮球，在底部输入指令，或调用系统语音识别后确认文字再发送。语音服务和离线识别能力由设备决定。拖动松手后悬浮球吸附到最近的边缘。
- 每次新会话都需要确认系统屏幕共享。系统可能阻止录制安全窗口或隐藏悬浮层。默认模式在执行动作时隐藏悬浮层，空闲约 1.8 秒后恢复。等待时点停止方块，或从首页、已允许的系统通知停止会话。未允许通知时仍可返回首页停止。
- Default 使用 `sd-fast`。Fastest 使用 `sd-ultrafast`，用量最高约 10×。切换保存在 `skyphone_prefs.speed_tier`，下次会话使用新档位。
- 「设置 → 网络」仅提供可选 HTTP 代理，留空或清除后使用系统网络。「设置 → 诊断与测试」包含悬浮模式、手势、中文输入、防截屏和日志。会话不会自动保存画面，手动保存前请确认没有敏感内容。

## 开发调试

运行时不需要 ADB；ADB 仅用于安装、一次性授权与查看 logcat。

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

## 网络调试

- 实时连接固定访问 `https://chatgpt.com/realtime/sd`，禁用重定向。升级后清除旧的自定义目标，保留已设置的代理。只使用可信的 HTTP 代理，地址可写为 `host:port`，省略端口时沿用 7890。
- 网络：若手机无法直连 `chatgpt.com`，调试期可在 Mac 上执行
  `adb reverse tcp:7890 tcp:7890`，并在 App 的「HTTP 代理」中填入 `http://127.0.0.1:7890`。
  注意 HTTP 代理仅承载应用内 HTTPS 请求（TCP CONNECT），WebRTC 媒体（ICE/UDP）仍由手机直接连接远端候选地址。

## 目录结构

- `MainActivity.kt`：首页状态、权限引导、浏览器登录和录屏授权
- `ui/Brand.kt`、`ui/Guide.kt`、`ui/SettingsPage.kt`：原生粒子标志、本地教学和设置
- `service/OverlayService.kt`：前台服务（`specialUse` + `mediaProjection`）、会话生命周期、旋转监听、命令队列
- `ui/OverlayController.kt`：可拖动悬浮球与深浅色指令条（支持自动隐藏 / 小悬浮球 / `FLAG_SECURE` / 穿透模式）
- `capture/ProjectionCapturer.kt`：`MediaProjection` → `VirtualDisplay` → `SurfaceTextureHelper` → WebRTC `VideoFrame`，支持导出采屏 PNG 验证悬浮窗是否入画
- `capture/Geometry.kt`：16 像素对齐、长边 ≤1056 的编码尺寸计算与物理/编码坐标映射
- `webrtc/SkydiveRtcClient.kt`：SDP offer/answer 握手、H.264 `42e01f` 优先协商、`skydive_v1` DataChannel 协议与 RTC 统计
- `net/SkydiveApi.kt`：握手报文与速度档位（Default `sd-fast` / Fastest `sd-ultrafast`），首页可切换并持久化到 `SharedPreferences`
- `input/InputBackend.kt`、`input/SkyAccessibilityService.kt` & `input/CommandExecutor.kt`：点按、右键长按（600ms）、滑动/拖拽、`continueStroke`、多指 pinch 实验、Back/Home/Recents、`inputMethod.commitText` / `ACTION_SET_TEXT` 文字输入，以及无 IME 连接时的 `ACTION_IME_ENTER` 回退；未处理的按键如实回执 `failed` + `code`，`computer.label` / `computer.clear` 等纯展示指令保持 `succeeded` 空操作且不触发悬浮层隐藏
- JVM 单测：`GeometryTest`、`SkydiveProtocolTest`、`HomeStateTest`、`CommandExecutorTest`、`EnterFallbackTest`、`FrameThrottleTest`（共 24 项，可用 `./gradlew --offline testDebugUnitTest` 离线运行）
