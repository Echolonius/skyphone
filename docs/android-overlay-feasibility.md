# Skyphone 纯安卓端悬浮窗模式（无运行时 ADB）可行性研究与真机验证报告

> 分支：`feat/android-overlay`（研究原型，暂不请求合并）
> 原型代码：`android/`（纯 Kotlin + `org.webrtc` + `MediaProjection` + `AccessibilityService`）
> 测试机型：OPPO PHY110（ColorOS / Android 16，API 36，物理分辨率 1440×3168，density 640）

## 1. 结论摘要

（待真机闭环实测数据填入后最终确认；当前已完成纯 Kotlin 原型构建、单元测试与网络连通性验证。）

原型在仓库新增的 `android/` 目录中实现完整闭环：

```
悬浮球/面板 (SYSTEM_ALERT_WINDOW)
   │
   ├─► MediaProjection → VirtualDisplay (480×1056, 16 对齐) → SurfaceTexture (GPU 纹理)
   │       → libwebrtc HardwareVideoEncoder (MediaCodec H.264 baseline 42e01f) → WebRTC RTP
   │
   ├─► OkHttp POST /realtime/sd (SDP offer/answer 握手)
   │
   └─► DataChannel "skydive_v1"
           ├─ 上行：input.text.append / computer.command.results
           └─ 下行：computer.commands → CommandExecutor → AccessibilityService
                   (dispatchGesture / performGlobalAction / inputMethod.commitText)
```

## 2. 协议对齐（以仓库 `src/` 为实现真源）

阅读并核对了仓库现有实现：

- **握手请求**（`src/skydive/handshake.rs`）：
  - URL：`https://chatgpt.com/realtime/sd`
  - Headers：`Authorization: Bearer <access_token>`、`ChatGPT-Account-ID: <account_id>`、`User-Agent: skyphone/0.1.0-android-overlay`、`X-Skydive-Preview: 1`、`Content-Type: application/json`。
  - Body：`session.type="skydive"`、`session.model="sd-fast"`、`session.computer.platform="macos"`（服务端仅接受 `macos` / `windows`）、`reasoning_effort="low"`、`drawing.supported=[]`、`previews=[]`、`timing.client_action_freshness=1`；`transport.type="webrtc"`，`transport.sdp=<ICE gathering 完成后的完整 offer SDP>`。
  - 预期响应：HTTP `201`，返回 `session.id` 与 `transport.sdp`（answer）。
  - Android 专属上下文：仓库握手 JSON 中未使用额外未验证字段（避免触发严格 schema 校验 `invalid_value`），因此将安卓语义（左键=点按、右键=~600ms 长按、拖拽=滑动、Esc=Back、Home=回桌面、无菜单栏、每步等待画面刷新）附加在首条 `input.text.append` 文本尾部（与 `src/skydive/mod.rs` 中 `enrich_instruction` 思路一致）。
- **WebRTC 媒体与通道**（`src/media/webrtc.rs`）：
  - 视频轨 `video0` + 音频轨 `audio0` 共用 `stream0`；DataChannel label `skydive_v1`（`ordered=true`）。
  - 视频编码优先协商 H.264 baseline：`level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f`。
- **DataChannel 事件**（`src/skydive/events.rs`）：
  - 文字输入：`{"type":"input.text.append","event_id":"event_<uuid32>","submission_id":"<uuid>","text":"...","source":"typed"}`。
  - 命令过滤：仅执行 `op == ""` 或 `op == "ready"` 的更新，忽略 `begin` / `delta` / `cancelled` / `cancel` 流式预览帧。
  - 动作回执：`{"type":"computer.command.results","event_id":"<uuid>","results":[{"command_id":"...","status":"succeeded","timestamp":<f64 unix ms>}]}`（失败时 `status="failed"` 并附 `code`；不带 `timestamp_ms` 或 `batch_seq`）。
- **坐标映射**（`src/geometry.rs`、`src/scrcpy/control.rs`）：
  - 与桌面端完全一致的 `compute_stream_size(1440, 3168, 1056) = (480, 1056)`（16 像素对齐，长边 ≤1056，横屏自动变为 `1056×480`）。
  - 模型返回的绝对坐标基于 WebRTC 编码帧像素坐标；换算到物理像素：`px = vx * physW / videoW`，`py = vy * physH / videoH`（在 1440×3168 ↔ 480×1056 下恰好为 3 倍关系）。
  - 支持 `Coord` 三种形态：`{"absolute": v}`、`{"relative": delta}`、裸数值 `v`，并维护虚拟光标状态（不带 `x/y` 的 `click`/`scroll` 使用当前光标）。

## 3. 逐项关键技术问题实测记录

### 3.1 MediaProjection 采屏（Android 16 / API 36）

（实测数据与截图待补充）

已确认的实现约束：
1. **前台服务时序**：Android 14+（含 Android 16）要求先拿到用户在 `createScreenCaptureIntent` 弹窗中的 `RESULT_OK`，随后以 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` 调用 `startForeground()`，再调用 `MediaProjectionManager.getMediaProjection()`；仅展示悬浮球而尚未授权录屏时改用 `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`，避免触发 `SecurityException`。
2. **Callback 注册**：创建 `VirtualDisplay` 前必须先 `registerCallback(MediaProjection.Callback)`，系统停止录屏或用户从状态栏芯片停止时触发 `onStop()`。
3. **整屏 vs 单应用**：`createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())` 请求默认整屏采集；不传 `MediaProjectionConfig` 时系统弹出「单个应用 / 整个屏幕」选择器。
4. **单次授权生命周期**：Android 14+ 的录屏授权为单次令牌；主动 `VirtualDisplay.release()` 或 `MediaProjection.stop()` 后如需重新采屏，必须重新弹窗授权。断线重连时应尽量复用存活的 `VirtualDisplay`（仅重建 WebRTC PeerConnection）。

### 3.2 悬浮窗是否会入画

（实测截图与四种模式对比待补充：自动隐藏 / 小悬浮球 / `FLAG_SECURE` / 穿透不拦截 + 悬浮球区域点击过滤）

### 3.3 AccessibilityService 触控与中文输入注入

（实测延迟、右键长按、`continueStroke`、双指 pinch、中文 `commitText`、受限设置步骤待补充）

### 3.4 鉴权方案与网络条件

- **原型调试期鉴权**：
  - 桌面端 `skyphone` 凭证路径（`src/auth.rs`）：`$SKYPHONE_AUTH_FILE` 或 `~/.skyphone/auth.json`；Codex CLI 路径：`$CODEX_HOME/auth.json` 或 `~/.codex/auth.json`。本机初始检查时上述文件均不存在，由协调者提供了只读测试账号调试凭证（存放于仓库外 `/tmp/skydive-mumu/android_debug_auth.json`，权限 `0600`）。
  - 导入方式：`adb push` 到 `/sdcard/Android/data/<pkg>/files/auth_import.json` → App 读取并写入私有目录 `files/auth.json` → **立即删除外部中转文件**。解析兼容扁平格式与 Codex `{"tokens":{...}}` 嵌套格式，并从 JWT claims 提取 `chatgpt_account_id` / `chatgpt_plan_type` / `exp`。
  - 安全要求：token 绝不写入日志、报告、提交或 PR；`android/.gitignore` 已忽略 `*auth*.json`。
- **真实网络条件实测**：
  - 手机直连 `https://chatgpt.com/`：超时（8s 无响应，当前网络无法直连）。
  - 调试期通过 `adb reverse tcp:7890 tcp:7890` + App 内可选 HTTP 代理 `http://127.0.0.1:7890`：`GET /realtime/sd` 返回 HTTP 405（方法应为 POST），耗时约 **0.38s**；带凭证握手探针到达服务端 transport 校验层（HTTP 400 `Only the webrtc transport is supported`），证明鉴权头与代理链路正常。
  - **WebRTC 媒体是否走 HTTP 代理**：HTTP 代理（`CONNECT`）只承载 TCP/HTTPS 信令握手，**不转发 UDP**。Skydive 的 SDP answer 同时提供 UDP host/srflx 候选（如 `20.212.83.76:3478`）与 TCP 443 候选；实测手机直连 `ping 20.212.83.76` RTT 约 **141–219ms**（0% 丢包）。因此真实用户需要手机自身网络能够同时访问 `chatgpt.com`（HTTPS）与 OpenAI/Azure WebRTC 媒体地址（UDP 3478 或 TCP 443）；仅配置本机 HTTP 代理而不具备 WebRTC 媒体连通性时，会出现「握手 201 成功但 ICE 卡在 checking」的现象。

## 4. 与电脑端（ADB + scrcpy）方案的系统限制与体验对比

| 维度 | 电脑端（ADB + scrcpy-server） | 纯安卓端悬浮窗（MediaProjection + Accessibility） |
| --- | --- | --- |
| 运行依赖 | 需要电脑保持连接（USB / 无线 ADB） | 单手机独立运行 |
| 采屏权限 | `shell` 权限创建虚拟屏，无每次弹窗 | 每次新采屏会话需用户手动确认系统录屏弹窗 |
| 锁屏 / 熄屏 | scrcpy 可 `setDisplayPower` 控制背光并在锁屏注入 | 受系统电源与锁屏限制，熄屏/锁屏密码页画面被遮蔽或停止出帧 |
| `FLAG_SECURE` 页面 | 同样黑屏（Android 安全策略） | 同样黑屏（实测锁屏 PIN 页 `screencap` 全黑） |
| 触控注入 | `InputManager.injectInputEvent`（`shell` 级，支持多指、精确按键码、剪贴板同步） | `AccessibilityService.dispatchGesture`（异步回调、存在手势被打断/取消场景，多指依赖 ROM 兼容性） |
| 文字输入 | 剪贴板 + `KEYCODE_PASTE` 或逐段注入 | Android 13+ `AccessibilityService.inputMethod.commitText` 原生支持中文，无需改剪贴板；无焦点输入框时退化为 `ACTION_SET_TEXT` |
| 系统按键 | 任意 Android KeyCode | Back / Home / Recents / Notifications 走 `performGlobalAction`；Enter/删除走 `InputConnection` |
| 国产 ROM 限制 | ColorOS 需手动开「USB 模拟点击 / 禁止权限监控」且 `adb install` 拦截需人工确认 | 无需 USB 安全开关，但侧载 APK 首次开启无障碍需手动解除「受限制的设置」，且厂商后台保活策略可能杀进程 |
| 悬浮窗干扰 | 无本机悬浮层入画问题 | 默认整屏采集会拍到自身悬浮窗，需自动隐藏 / 排除 / 区域过滤 |

## 5. 生产化架构选型：纯 Kotlin vs Kotlin 壳 + Rust 核心

### 5.1 原型阶段：纯 Kotlin（本原型采用）

- **优势**：
  - 无需 rustup / Android NDK 交叉编译工具链，单机 JDK 21 + Android SDK 即可 `./gradlew assembleDebug` 出包。
  - `MediaProjection`、`WindowManager`、`AccessibilityService`、`MediaCodec` 本来就是 Android Framework API，Kotlin 直接调用没有 JNI 边界开销。
  - `org.webrtc`（如 `io.getstream:stream-webrtc-android:1.3.10`，已适配 16KB page size）内置硬件 `MediaCodec` 编码器与 `JavaAudioDeviceModule`（Opus 上行 + 语音下行播放），视频帧通过 `SurfaceTexture` 以 GPU `TextureBuffer` 零拷贝送入编码器。
- **代价**：
  - 与桌面端 Rust 的 Skydive 协议、命令解析、几何映射、重连状态机存在两份实现，需要测试保证协议一致性。

### 5.2 生产化建议：Kotlin UI/系统层 + Rust 共享协议与会话核心（渐进演进）

推荐分两步走：
1. **近期（验证与快速迭代）**：保持纯 Kotlin 端完整可用，把协议 schema / 坐标映射单测与 `src/skydive/` 对齐（本原型已补充 `GeometryTest`）。
2. **中期（产品化统一）**：采用「Kotlin 壳 + Rust 核心」混合架构：
   - **Kotlin 层**只负责 Android 平台专有能力：悬浮窗 UI、权限引导、`MediaProjection` 生命周期、`VirtualDisplay` → `SurfaceTexture` 帧回调、`AccessibilityService` 手势与 `InputMethod` 注入、前台服务通知。
   - **Rust 核心层**（复用 `src/skydive/events.rs`、`src/skydive/handshake.rs`、`src/geometry.rs`、`src/reconnect.rs`）通过 UniFFI / JNI 暴露：握手报文构造、DataChannel 事件流解析、命令状态机、坐标映射与自适应码率/断线重连策略。
   - **不建议强行在 Android 上复用桌面端纯 Rust `webrtc-rs` 协议栈做编解码与音频采集**：Android 硬编 `MediaCodec`、硬件 AEC/NS 麦克风采集（`AudioRecord` / AAudio）和系统音频路由在 `org.webrtc` 原生 Android 模块中成熟度远高于在移动端自行桥接 `webrtc-rs`；混合方案应让 `org.webrtc` 管媒体传输，让 Rust 管协议与状态机。

## 6. 真机实测数据与证据索引

（构建、安装、Skydive 闭环延迟、悬浮窗入画、长按、中文输入、返回/Home 手势的实测结果与 `/tmp/skydive-mumu/android_overlay_*` 证据路径待实测完成后更新。）
