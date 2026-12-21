# Skyphone Android

手机独立运行。麦克风与远端回复使用原生 WebRTC 音轨，服务端是否下发语音取决于会话能力。控制流程为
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

- 首次打开请阅读语音与屏幕共享说明，连接账号，再按首页提示开启麦克风和无障碍服务。无需悬浮窗权限。设备已就绪时，从图标打开会请求系统屏幕共享，确认后等到「可以说话了」再开口。Android 每次会话都需要重新同意共享。
- 已有有效会话继续使用。「使用 ChatGPT 登录」需要已注册的公开客户端和已验证的 App Link，未配置时会提示暂未开放。登录后可确认身份，实时会话仍需单独授权。退出会结束当前会话并清除本机登录信息，当前无法通过身份登录恢复实时授权。详见[登录接入说明](app-links/README.md)。
- 语音和屏幕会发往所选服务。连续多轮复用同一连接，不显示对话或转写。说话期间本地暂停播放回复，服务端决定是否取消已有回复和动作。静音仅关闭语音上行，屏幕和指令仍可用。
- 首页或系统通知可以静音、恢复和停止。通知被禁用时请回首页停止。失去音频焦点、共享终止、断网或无障碍断开后，需要主动重试。
- Android 16 允许提升通知时请求 [Live Updates](https://developer.android.com/develop/ui/views/notifications/live-update)，最终样式由系统决定。其余情况使用普通前台通知。[OPPO 流体云](https://open.oppomobile.com/documentation/page/info?id=12965) 另需泛在服务卡片项目、API 2.0、UPK/OML 模板及相应配置。本项目未接入该厂商服务。
- Default 使用 `sd-fast`。Fastest 使用 `sd-ultrafast`，仅支持 ChatGPT Pro Max，可能消耗最高约 10 倍额度。切换保存在 `skyphone_prefs.speed_tier`，下次会话使用新档位。
- 仅 Fastest 在启动前实时检查当前账号。旧版记忆档位和更换账号后需要先看提示。未确认资格时可重试或切回 Default，应用不会自行降档。升级后点「重新检查」。资格查询只访问 chatgpt.com，使用账号登录令牌和账号 ID，不发送麦克风或画面。
- 套餐判断依据为 OpenAI Codex 的 [usage 枚举](https://github.com/openai/codex/blob/main/codex-rs/codex-backend-openapi-models/src/models/rate_limit_status_payload.rs) 与 [账号清单结构](https://github.com/openai/codex/blob/main/codex-rs/backend-client/src/types.rs)。仅接受匹配账号的服务端 `plan_type=promax`。普通 `pro`、`prolite`、昵称和本地凭据中的套餐字段都不放行。接口缺少账号标识或套餐字段时再查账号清单，仍无法匹配则明确提示。资格交接仅在内存中保留 90 秒且只能用一次。最终模型可用性由服务端决定。
- 「设置 → 网络」仅提供可选 HTTP 代理，留空或清除后使用系统网络。「设置 → 诊断与测试」包含中文输入、防截屏和日志。会话不会自动保存画面，手动保存前请确认没有敏感内容。

## 开发调试

运行时不需要 ADB；ADB 仅用于安装、一次性授权与查看 logcat。

```sh
PKG=com.skyphone.overlay.debug
adb install app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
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
- 正式图标：`mipmap-anydpi-v26/ic_launcher.xml` 与 `ic_launcher_round.xml` 使用 `drawable/ic_launcher_background.xml`（全出血浅灰渐变，无白边）、`ic_launcher_foreground.xml`（蓝色双弧倾斜手机，位于 66dp 安全区内）与 `ic_launcher_monochrome.xml`（Android 13+ 主题单色）；`drawable/ic_splash_logo.xml` 用于深浅色启动画面，`drawable/mark.xml` 为 24dp 通知栏小图标
- `service/OverlayService.kt`：前台服务（`microphone` + `mediaProjection`）、会话生命周期、旋转监听、命令队列
- VoiceAudio.kt 负责音频焦点、耳机路由和释放，TurnMeter.kt 仅用 PCM 能量估计话末与插话，不缓存语音
- `capture/ProjectionCapturer.kt`：`MediaProjection` → `VirtualDisplay` → `SurfaceTextureHelper` → WebRTC `VideoFrame`，可手动导出采屏 PNG
- `capture/Geometry.kt`：16 像素对齐、长边 ≤1056 的编码尺寸计算与物理/编码坐标映射
- `webrtc/SkydiveRtcClient.kt`：SDP offer/answer 握手、H.264 `42e01f` 优先协商、`skydive_v1` DataChannel 协议与 RTC 统计
- `net/SkydiveApi.kt`：握手报文与速度档位（Default `sd-fast` / Fastest `sd-ultrafast`），首页可切换并持久化到 `SharedPreferences`
- `input/InputBackend.kt`、`input/SkyAccessibilityService.kt` & `input/CommandExecutor.kt`：点按、右键长按（600ms）、滑动/拖拽、`continueStroke`、多指 pinch 实验、Back/Home/Recents、`inputMethod.commitText` / `ACTION_SET_TEXT` 文字输入，以及无 IME 连接时的 `ACTION_IME_ENTER` 回退；未处理的按键如实回执 `failed` + `code`，`computer.label` / `computer.clear` 等纯展示指令保持 `succeeded` 空操作且不切换执行状态
- `service/SessionHealthGuard.kt`：区分无障碍短时重绑与真实撤权；短时解绑（设置仍开启）提供 3 秒宽限，宽限期内暂停实体动作、丢弃期间到达的批次并如实回执 `failed: accessibility_not_connected`（不积压重放），重连后复查会话、采屏与旋转有效性；真实撤权、超时、系统静音、用户停止或共享结束立即完整释放且不自动重启
- JVM 单测：`GeometryTest`、`SkydiveProtocolTest`、`HomeStateTest`、`CommandExecutorTest`、`EnterFallbackTest`、`FrameThrottleTest`、`LoginTest`、`TurnMeterTest`、`FastestAccessTest`、`SessionHealthGuardTest`、`AppLauncherTest`（共 61 项，可用 `./gradlew --offline testDebugUnitTest` 离线运行）

## 语音验证

在获准使用的测试设备与账号上分别测 Default 和 Fastest。每档从图标启动，确认系统共享后进行三轮无敏感内容的操作，第二轮在回复中插话。检查外放回声、耳机插拔、来电中断、系统关闭麦克风、静音和停止。旋转、切换任务及从通知返回不应重新请求权限。停止后核对系统麦克风和共享指示，确认返回首页不会自动重连。

adb logcat -s SkyOverlay 中的 voice 时间均为单调时钟毫秒。readyMs 从 Activity 创建、新启动意图或点击开始至首个采集缓冲区和 session.created 均到达。permissionsMs 是系统授权和跳转设置耗时，netStartMs 是两者之差，包含本地准备。remoteDecodedMs 从 RTC 建联开始至首个有能量的远端 PCM 帧。turn 从 1 开始，warm 表示后续轮。actionMs 和 decodedMs 从最近一次本地能量超过门限至首次开始执行命令批次和首次远端非静音解码估算，要求至少 160 ms 静音确认话末。环境噪音、串音、重叠发言、过早返回和无语音下行都可能导致误差或缺样。解码时刻不等于扬声器出声时刻。
