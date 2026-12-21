# Skyphone 纯安卓端悬浮窗模式（无运行时 ADB）可行性研究与真机验证报告

> 分支：`feat/android-overlay`（研究原型，Draft PR #6，暂不请求合并）
> 原型代码：`android/`（纯 Kotlin + `org.webrtc` + `MediaProjection` + `AccessibilityService`）
> 测试机型：OPPO PHY110（`<device-serial>`，ColorOS / Android 16，API 36，物理分辨率 1440×3168，density 640）

## 1. 结论摘要

**结论：可行（已在 Android 16 真机跑通完整 Skydive 闭环），适合作为无需电脑的便携控制入口；但在「免重复录屏授权、锁屏/熄屏控制、国产 ROM 隐私遮蔽、多指复杂手势与发热功耗」上相比电脑端（ADB + scrcpy）存在明确的系统级限制。**

本次原型只安装一个 APK（`com.skyphone.overlay.debug`），运行时不依赖电脑或 ADB，直接在手机本机完成：

```
悬浮球/面板 (SYSTEM_ALERT_WINDOW)
   │
   ├─► MediaProjection → VirtualDisplay (480×1056, 16 对齐) → SurfaceTexture (GPU OES 纹理)
   │       → libwebrtc HardwareVideoEncoder (c2.qti.avc.encoder H.264 baseline 42e01f) → WebRTC RTP
   │
   ├─► OkHttp POST /realtime/sd (SDP offer/answer 握手，支持 sd-fast / sd-ultrafast)
   │
   └─► DataChannel "skydive_v1"
           ├─ 上行：input.text.append / computer.command.results
           └─ 下行：computer.commands → CommandExecutor → AccessibilityService
                   (dispatchGesture / performGlobalAction / inputMethod.commitText / ACTION_SET_TEXT)
```

真机实测结果：
- **建联耗时**：SDP offer 生成与 ICE gathering 约 **191–208ms**；握手 `POST /realtime/sd` 返回 HTTP 201 约 **407–526ms**；从开始建联到 `PeerConnection CONNECTED` 约 **1.08–1.52s**，到 `skydive_v1` DataChannel `OPEN` 约 **1.29–1.97s**，收到 `session.created` 约 **1.40–2.28s**。
- **媒体质量与 RTT**：硬编 H.264 `480×1056`（profile-level-id `42e01f`），编码器为高通硬件 `c2.qti.avc.encoder`，动态画面稳定 **12–15fps**（静态画面自动降帧省电），码率约 **1.0–1.8Mbps**（配置 `min=1.2Mbps / max=2.5Mbps / maxFps=15`），WebRTC 媒体链路 RTT 约 **97–176ms**。
- **单步动作延迟**：
  - 画面采集到模型动作回传本机（`frameNtpAge`，已修正 NTP 1900 → Unix 1970 纪元差）：常规约 **482–806ms**。
  - 本机执行与回执：单次点按 `dispatchGesture` 完成约 **63–85ms**，滑动（180ms 行程）约 **185–191ms**，600ms 长按约 **616ms**，整批动作从收到到发出 `computer.command.results` 回执约 **80–216ms**。
  - **Default (`sd-fast`) vs Fastest (`sd-ultrafast`)**：相同网络与首屏任务下，`sd-fast` 首动作到达通常在指令发送后约 **0.8–2.0s**（复杂页面更长）；`sd-ultrafast` 实测握手 HTTP 201 耗时 **434ms**，从发出 `input.text.append` 到收到首个 `computer.move` 仅 **289ms**，到首个点按手势完成仅 **363ms**，决策首步延迟降低约 **2–3 倍**（注意额度消耗最高可达 10×）。
- **端到端任务**：从悬浮面板/首页发起 `Open Settings` 与 `OpenCamera`，模型均正确识别桌面图标并真实打开手机「设置」与「相机」，全程 `overlayIgnored=0`（隐藏模式下）且无 `FATAL` 崩溃。

## 2. 协议对齐（以仓库 `src/` 为实现真源）

- **握手请求**（`src/skydive/handshake.rs`）：
  - URL：`https://chatgpt.com/realtime/sd`。
  - Headers：`Authorization: Bearer <access_token>`、`ChatGPT-Account-ID: <account_id>`、`User-Agent: skyphone/0.1.0-android-overlay`、`X-Skydive-Preview: 1`、`Content-Type: application/json`。
  - Body：`session.type="skydive"`、`session.model="sd-fast"`（Default）或 `"sd-ultrafast"`（Fastest，对应 `src/cli.rs` 的 `SpeedTier::Ultrafast`）、`session.computer.platform="macos"`、`reasoning_effort="low"`、`drawing.supported=[]`、`previews=[]`、`timing.client_action_freshness=1`；`transport.type="webrtc"`，`transport.sdp=<完整 offer SDP>`。
  - Android 专属上下文：仓库握手 JSON 未发送额外未验证字段（避免触发严格 schema 校验 `invalid_value`），因此将安卓语义（左键=点按、右键=~600ms 长按、拖拽=滑动、Esc=Back、Home=回桌面、无菜单栏、每步等待画面刷新）附加在 `input.text.append` 文本尾部（与 `src/skydive/mod.rs` 中 `enrich_instruction` 思路一致）。
- **WebRTC 与 DataChannel**（`src/media/webrtc.rs`、`src/skydive/events.rs`）：
  - 视频轨 `video0` + 音频轨 `audio0` 共用 `stream0`；DataChannel `skydive_v1`（`ordered=true`）；`RtpTransceiver.setCodecPreferences` 将 H.264 `42e01f` 置顶，服务端 answer 确认协商为 `H264/90000` + `42e01f`。
  - 仅执行 `op == ""` 或 `"ready"` 的命令更新，忽略 `begin` / `delta` / `cancelled` / `cancel` 流式预览。
  - 回执格式：`{"type":"computer.command.results","event_id":"<uuid>","results":[{"command_id":"...","status":"succeeded","timestamp":<f64 unix ms>}]}`；失败时 `status="failed"` 且必须附带非空字符串 `code`（实测缺失 `code` 或传 `null` 会触发服务端 `invalid_event: Expected a valid computer-profile event`）。
  - 对 `computer.label` / `computer.clear` 等桌面标注扩展命令，与 Rust 端 `ComputerCommand::Unknown` 行为保持一致（不执行本地动作、回执 `succeeded` 并记录 `unsupported_noop` 日志）；进一步将此类纯展示/光标/等待指令归类为非实体动作，跳过无障碍重连等待，空闲时不隐藏悬浮球或切换 `EXECUTING` 状态，也不触发帧重读；同时补充支持了真机日志中出现的 `computer.hold`（按拖拽起点处理）与 `computer.launch_app`。
  - 回执真实性：实体按键（`ENTER` / `DEL` / `SPACE` / `TAB` / 方向键 / 单字符 / 全局键）与文本注入仅在底层实际处理时回执 `succeeded`；未找到输入目标或目标不支持该按键时如实回执 `status="failed"` 并附非空 `code`（如 `no_input_target`、`enter_not_handled`、`key_not_handled`、`global_back_failed`），不再把 `handled=false` 误报为成功。
- **坐标与旋转映射**（`src/geometry.rs`、`src/scrcpy/control.rs`）：
  - 与桌面端完全一致的 `computeStreamSize(1440, 3168, 1056) = (480, 1056)`（16 像素对齐，长边 ≤1056，横屏自动变为 `1056×480`）。
  - 模型返回编码帧像素坐标，映射到物理像素：`px = vx * physW / videoW`，`py = vy * physH / videoH`（1440×3168 ↔ 480×1056 为精确 3 倍关系）。
  - 监听 `DisplayManager.DisplayListener.onDisplayChanged`，旋转变化时通过 `VirtualDisplay.resize(w, h, densityDpi)` + `setSurface()` 更新采屏尺寸并重置虚拟光标，避免复用已释放的 `VirtualDisplay`。

## 3. 逐项关键技术问题实测记录

### 3.1 MediaProjection 采屏（Android 16 / API 36）

1. **授权弹窗与整屏/单应用**：
   - 调用 `createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())` 后，系统弹出「要开始使用 Skyphone Overlay 录制或投放吗？」，默认选中「整个屏幕」，点击「开始」后生效（截图 `android_overlay_08_mp_consent.png`）。
   - 若使用不带参数的 `createScreenCaptureIntent()`，系统默认提供「单个应用 / 整个屏幕」选择；单应用采集在切出目标应用后会停止产出有效画面，不适合跨应用手机助手场景。
2. **前台服务与 Callback 时序**：
   - 未获得录屏授权前展示悬浮球使用 `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`；拿到 `RESULT_OK` 后、调用 `getMediaProjection()` 前切换为 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`，并在 `createVirtualDisplay()` 前注册 `MediaProjection.Callback`。
3. **单次令牌限制（实测崩溃证据与修复）**：
   - Android 16 严格禁止在同一 `MediaProjection` 实例上再次调用 `createVirtualDisplay()`（即使先 `release()` 旧 `VirtualDisplay`）。实测在画面切换触发尺寸重建时抛出：
     `java.lang.SecurityException: Don't re-use the resultData to retrieve the same projection instance... Don't take multiple captures by invoking MediaProjection#createVirtualDisplay multiple times on the same instance.`
   - 修复：横竖屏/尺寸变化改用 `VirtualDisplay.resize()` + `VirtualDisplay.setSurface()`，保留同一 `VirtualDisplay`；停止会话后再开始新会话必须重新走系统授权弹窗。
4. **锁屏 / 熄屏 / 状态栏指示**：
   - 状态栏持续显示绿色录屏胶囊指示；锁屏密码页（`FLAG_SECURE`）与熄屏状态下无法获取正常画面（实测锁屏时 `screencap` 同样全黑）。纯 App 无 `shell` 权限，不能像 scrcpy 那样通过 `SurfaceControl.setDisplayPower` 在熄屏时唤醒背光。
5. **`FLAG_SECURE` 与国产 ROM 隐私遮蔽**：
   - 打开原型内置 `SecureTestActivity`（设置 `WindowManager.LayoutParams.FLAG_SECURE`）时，物理屏幕正常显示文字，但 MediaProjection 输出纯黑帧：PNG 仅 **4,522 字节**，平均亮度 `meanLuma=16.3`（即 YUV 黑电平 Y=16；证据 `android_overlay_capture_securepage_black.png`）。
   - **ColorOS 特有隐私屏蔽**：实测进入系统「相册」时，ColorOS 弹出「应用内容已屏蔽——“相册”内容对方不可见」横幅（附「解除屏蔽」按钮），MediaProjection 画面同步变黑（采屏帧 `meanLuma=16.3`），需用户手动点击「解除屏蔽」；涉及个人相册的截图已脱敏删除，仅保留文字与采屏亮度日志。此类厂商隐私管控在纯安卓端无法通过代码绕过。

### 3.2 悬浮窗是否会入画（四种模式实测对比）

直接对 `ProjectionCapturer` 送入 WebRTC 前的 `VideoFrame` 导出 PNG（480×1056）进行验证：

| 模式 | MediaProjection 画面表现 | 结论与建议 |
| --- | --- | --- |
| 展开控制面板 | 完整入画，遮挡中部约 40% 屏幕（脱敏归档 `android_overlay_session_start_panel.png`） | 实测模型曾尝试点击面板区域，被 `overlayBoundsProvider` 区域过滤拦截（日志 `overlayIgnored=1`）。现已在会话启动时自动收起面板。 |
| 默认/小悬浮球（30dp） | 悬浮球入画（脱敏归档 `android_overlay_session_start_ball.png`） | 30dp 小球仅占屏幕边缘极小区域，配合 `FLAG_NOT_FOCUSABLE` 与落点过滤，空闲时可保留供用户随时唤出/停止。 |
| `FLAG_SECURE` 悬浮球 | 隐藏球体图案，但在 ColorOS Android 16 的采屏画面中留下一块**纯黑小方块**（`android_overlay_capture_secureball.png`）；且开启后系统会拦截 shell 注入点击并对 `uiautomator` 隐藏该窗口 | 不推荐作为常规防入画手段：黑块仍遮挡下层 UI，且影响自动化调试。 |
| **执行时自动隐藏（`AUTO_HIDE`，默认）** | 发送任务或收到 `computer.commands` 时立即 `collapse()` + `View.GONE` + `FLAG_NOT_TOUCHABLE`，MediaProjection 画面**完全无悬浮窗痕迹**（`android_overlay_capture_autohide_executing.png`） | **最佳方案**：动作执行期间画面干净，空闲 1.8s 后恢复 30dp 小悬浮球；紧急停止仍可通过通知栏「停止会话」按钮随时触发。 |

### 3.3 AccessibilityService 触控与中文输入注入

实测日志见 `android_overlay_selftest_log.txt` 与 `android_overlay_task_*_log.txt`：

- **点按 / 滑动 / 拖拽**：`dispatchGesture` 单指 60ms 点按实测耗时 **63–85ms**；模型下发的 `move → drag → move* → release` 序列缓冲为平滑 `Path` 后一次性派发，180ms 滑动实测 **185–191ms**，回执全部 `succeeded`。
- **右键长按**：桌面端 Rust 目前忽略右键，本原型将 `computer.click(button="right")` 映射为 **600ms 长按**，自检实测 `tap(720,1584,600ms) -> completed=true in 616ms`。
- **连续手势 `continueStroke`**：两段 `StrokeDescription(willContinue=true)` → `first.continueStroke(...)` 实测分别耗时 **164ms / 166ms**，均回调 `onCompleted`。适合需要跨批次实时控制的连续轨迹；但需注意两次 `dispatchGesture` 间隔过长会被系统取消（`onCancelled`）。
- **双指缩放（多 Stroke）**：同一 `GestureDescription` 加入两条对称 `StrokeDescription` 做 pinch，Android 16 API 层返回 `completed=true in 270ms`；但目标 App 是否响应取决于其手势检测器与 ROM 触摸策略，可靠性仍不如 scrcpy 的底层多点 `InputManager` 注入。
- **Back / Home / Recents**：`performGlobalAction` 注入耗时 **1–2ms**，真机闭环中模型多次通过 `key=HOME` / `key=BACK` 成功回桌面与返回。
- **中文输入与 `ENTER` 无障碍回退**：
  - 优先调用 Android 13+ `AccessibilityService.inputMethod.currentInputConnection.commitText(text, 1, null)`（注意该 API 返回 `void`，不同于普通 `InputConnection` 的 `boolean`）。
  - 当输入法连接未建立（`currentInputConnection == null`）时，自动回退到聚焦 `EditText` 的 `AccessibilityNodeInfo.ACTION_SET_TEXT`，实测成功注入 `你好，Skyphone`（截图 `android_overlay_06_chinese_input.png`），无需修改系统剪贴板。
  - **文字输入后 ENTER 未提交根因与修复**：实测中 `computer.text` 经 `action_set_text -> ok` 注入成功后，紧随的 `computer.press key=ENTER` 却记录为 `handled=false -> ok`，并未真正提交。原因是软键盘 IME 未向无障碍服务暴露 `currentInputConnection`，旧 `pressEnter()` 直接返回 `false`，而 `CommandExecutor` 对该分支硬编码 `Outcome(true)` 导致误报成功。修复后按序单次尝试：① `InputConnection.performEditorAction`（尊重 `IME_FLAG_NO_ENTER_ACTION`）或 `sendKeyEvent(KEYCODE_ENTER)`；② 无 IME 连接时，对当前输入聚焦（或 3 秒内刚成功 `ACTION_SET_TEXT` 的同一窗口匹配节点）可编辑节点执行 API 30+ `AccessibilityAction.ACTION_IME_ENTER`，多行非密码框可回退换行。任一机制成功即返回，不盲点坐标、不重复提交；均不支持时如实回执 `failed`（`enter_not_handled` / `no_input_target`），让模型改为点按屏幕提交按钮。`DEL` 回退同样跳过密码框，避免用掩码字符覆写密码。
- **无障碍服务重连**：调试中发现 `adb shell uiautomator dump` 及 USB 重插、`am force-stop` 会使服务短暂解绑（`unbound` → `connected`）。现由 `OverlayService` 的 `SessionHealthGuard` 区分真实撤权与短时重绑，对设置仍开启的短时解绑提供最长 **3 秒** 宽限（期间暂停实体动作并如实回执失败，不积压重放），超时或真实撤权立即完整释放且不自动重启。
- **Android 13+ 侧载「受限制的设置」手动开启步骤**：
  1. 系统「设置 → 应用 → 应用管理 → Skyphone」；
  2. 点击右上角「⋮」菜单 →「允许受限制的设置」（按提示验证锁屏密码）；
  3. 进入「设置 → 无障碍 → Skyphone 操作助手」并开启；语音主路径无需悬浮窗权限，首次说话前按提示允许麦克风并确认每次系统屏幕共享。
  - **ColorOS 额外限制**：未开启开发者选项「禁止权限监控」时，`adb shell pm grant` 与 `adb shell appops set` 会抛 `SecurityException`；`settings put secure enabled_accessibility_services` 仍可用于调试授权。此外 ColorOS 的「安装增强防护」会在 `adb install` 时深度扫描 20–35 秒并需要解锁状态下确认。

### 3.4 鉴权方案与真实网络条件

- **Android 登录与实时权限**
  - 已有私有目录会话仍然有效时继续使用，退出时一并清除主会话与旧调试会话。应用不再接受外部账号文件。
  - [Android 登录接入说明](../android/app-links/README.md)列出了公开客户端、精确 HTTPS 回调以及身份验证与实时授权的边界。桌面端的回环回调无需暴露给手机用户，不能据此推断客户端注册允许第三方安卓应用使用。
- **网络实测与真实用户要求**：
  - 测试机使用国内 5G 蜂窝网络，直连 `https://chatgpt.com/` **超时失败**；通过调试手段 `adb reverse tcp:7890 tcp:7890` + App 可选 HTTP 代理 `http://127.0.0.1:7890` 时，HTTPS 握手约 **0.38–0.53s** 返回 201。
  - **关键限制：HTTP 代理只转发 TCP/HTTPS（`CONNECT`），不承载 WebRTC UDP 媒体**。Skydive answer 同时给出 UDP 3478 与 TCP 443 媒体候选，实测手机 5G 直连这些媒体地址成功（RTT ~100–176ms）。
  - 因此真实用户需要手机网络同时具备：① 访问 `chatgpt.com` 的 HTTPS 能力；② 到 OpenAI/Azure WebRTC 媒体节点的 UDP（3478）或 TCP（443）直连/代理能力（如手机端支持 UDP 转发的代理工具或 TURN/TCP 443 回退）。

## 4. 稳定性问题修复与热功耗记录

针对真机 logcat trace 定位的问题，本原型已全部修复并复测通过（详见提交历史）：
1. **`SurfaceTextureHelper` 帧引用计数崩溃**：`SurfaceTextureHelper.startListening` 的 `VideoSink.onFrame` 借用帧并在返回后自动 `release()`；传入 `CapturerObserver.onFrameCaptured` 前必须先 `frame.retain()`，并在调用后配对 `frame.release()`，同时在 `stopCapture` 后丢弃迟到帧。修复后全程无 `FATAL`。
2. **NTP 时间戳纪元差**：`input_video_capture_ntp_ms` 为 1900 纪元毫秒，需减去 `2_208_988_800_000L` 转换为 Unix 毫秒（首帧前服务端可能下发 `0`，已做非正数过滤）。
3. **起编码率与帧率**：通过 `RtpSender.parameters.encodings[0]` 设置 `minBitrateBps=1_200_000`、`maxBitrateBps=2_500_000`、`maxFramerate=15`，编码初始化从默认 `300 / 60fps` 提升至 `1.2Mbps / 15fps`，消除低码率模糊与无效高帧率丢帧。
4. **重复授权防抖**：`MainActivity` 增加 `captureRequestInFlight` 互斥锁，并在会话活跃时跳过重复录屏弹窗请求。
5. **悬浮窗频繁 layout**：合并窗口状态更新并通过 `safeUpdateLayout()` 统一约束边界，避免无意义的重复 `updateViewLayout` 导致 `VRI handleResized abandoned`。
6. **静屏低帧率与 `frameNtpAge` 排查（可证结论，未加全局拦截）**：
   - 体验日志中曾出现静屏统计 `fps=2 rtt=162ms`，随后点按 `frameNtpAge=2047ms`（注入 75ms），之后恢复 13fps。对照多份独立会话日志（静屏样本 `fps=0.0 kbps=50 rtt=115ms`、`fps=0.0 kbps=271 rtt=164ms`、`fps=1.0 kbps=353 rtt=170ms`），低 `fps` 均出现在画面静止等待阶段，码率同步下降而 RTT 保持在正常区间（111–170ms），画面变化后即回升至 12–15fps，符合 SurfaceFlinger 静屏不产新帧 + WebRTC 无新帧可编的行为，而非网络阻塞。
   - 反编译核对 `stream-webrtc-android:1.3.10` 的 `SurfaceTextureHelper.forceFrame()`：其实现仅置 `hasPendingTexture=true` 并调用 `updateTexImage()` 重读已有纹理，沿用 `surfaceTexture.getTimestamp()`，既不请求 SurfaceFlinger 重新合成，也不请求编码器 IDR。旧代码每批命令（含 `label`/`clear`）后无条件调用它，既会把重复纹理计入本地 `Capture FPS`，还可能刷新本地节流时间戳而丢掉紧随其后的真实新帧。
   - 修复：`ProjectionCapturer` 按单调 `frame.timestampNs` 过滤重复纹理重读（不计入采集帧数、不占用投递节流窗口，旋转/重启时重置），统计中新增 `dup` 与 `frameAge`；仅在有实体动作成功的批次后才触发帧提示；RTC 统计同时输出 5 秒窗口 `avgFps` 与瞬时值 `fps`。未根据单例增加全局 `frameNtpAge` 点击拦截或限流。
7. **发热与功耗（重要产品权衡）**：真机连续采屏 + 硬编 + WebRTC 上行 + 120Hz 亮屏数分钟后，ColorOS 触发 `tempLevel=5` 温控并自动限制屏幕亮度（`OplusDisplayManagerServiceEnhance`）。生产化建议：
   - 默认编码预算控制在 **480×1056 @ 10–15fps、1.2–2.0Mbps**，静止画面依靠 `VideoSource` 自动停帧；
   - 非语音场景静音上行音轨；
   - 长时间挂机任务建议降低屏幕亮度，并接入 `PowerManager.OnThermalStatusChangedListener` 在高温时动态降帧/降码率。
8. **正式图标与语音主路径整合验收（独立 Android 16 模拟器，未占用真机）**：
   - 图标改为标准自适应图标 `@mipmap/ic_launcher` + `@mipmap/ic_launcher_round`（含 `<monochrome>` Android 13+ 主题单色层）：前景使用仓库 A 版蓝色双弧倾斜手机矢量（与 `Brand.kt` 同路径、同径向渐变），完整位于 66dp 安全区内；背景为全出血 `#FFFFFF → #DEDFE2` 渐变，圆形与方圆遮罩均无白边、无裁切、无默认机器人。启动画面在深浅主题下使用 `@drawable/ic_splash_logo` 且底板透明，通知栏使用带安全边距的 `@drawable/mark`（24dp）。`aapt2` 在 debug 与 release APK 中均核实图标、圆图标、单色层与启动画面属性生效。
   - 语音为唯一主路径，移除悬浮窗权限与悬浮球 UI；登录接入已验证 App Link 的 OIDC 身份校验（未配置时明确提示暂未开放，不冒充可用真实登录），保留已有有效 `auth.json` 并自动迁移旧 `proxy` 至 `http_proxy`、移除自定义 `sd_url`，握手固定 `https://chatgpt.com/realtime/sd` 且禁用重定向；网络页仅保留可选 HTTP 代理；Fastest 启动前实时校验当前账号服务端 `promax` 资格，一次性 90 秒凭证在开启麦克风与采屏前消费，资格不明时拒绝开启且不自动降档。
   - 在隔离的全新 Android 16（API 36）模拟器实测：Pixel Launcher 圆形图标正常显示；账号/网络/日志页启用 `FLAG_SECURE`，系统截屏为纯黑（防泄漏生效），无障碍节点确认网络页无握手地址项；注入本地伪造测试凭据后旧代理迁移成功且首页直接进入麦克风授权步骤；同意系统「Share screen」后自动启动 `mediaProjection|microphone` 前台服务，握手失败即完整释放 `VirtualDisplay`、`PeerConnection`、`MediaProjection` 并将音频模式恢复为 `MODE_NORMAL`；Fastest 在无法确认资格时阻断弹窗且 `MediaProjection` 为空；退出登录仅清除本机会话文件并回到未开放登录提示。
9. **无障碍短时重绑宽限与动作门禁**：
   - 既有脱敏时间记录表明，`adb shell uiautomator dump` 启动系统 UiAutomation 时会使本应用无障碍服务短暂解绑约 1.0–1.2s（`unbound` → `connected`），旧看门狗每 500ms 零宽限检查 `instance == null` 会误将短时重绑判为断开并立即终止会话。
   - 修复：`SessionHealthGuard` 结合系统无障碍开关与组件启用列表区分「真实撤权」与「短时重绑」。真实撤权（`accessibility_revoked`）、超过 3 秒宽限（`accessibility_timeout`）、用户停止（`user_stop`）、屏幕共享结束（`projection_stopped`）或系统静音（`mic_muted`）均立即完整释放资源且不自动重启；短时重绑期间立即暂停实体动作投递，将排队中和宽限期内到达的命令批次以 `status="failed", code="accessibility_not_connected"` 如实回执（不执行、不积压重放、不误报成功）；服务重连时复查当前 RTC 会话、`MediaProjection`、`ProjectionCapturer.isCapturing` 与屏幕旋转，必要时调整采屏尺寸并触发新帧。停止操作在宽限期内同样立即生效。
   - 隔离 Android 16 模拟器回归（本地黑洞代理保持握手在途）：`uiautomator dump` 触发约 1.02s 解绑时日志依次记录 `AccessibilityService rebinding; pausing physical actions` → `AccessibilityService reconnected; session and capture verified`，`MediaProjection` 持续保持；连续两轮会话均正常恢复并由 `user_stop` 立即释放；在系统设置点击「Turn off」撤权时立即以 `accessibility_revoked` 释放 `MediaProjection` 并将音频恢复为 `MODE_NORMAL`。
10. **Android 13+ 包可见性与按名称启动应用**：
   - 在隔离 Android 16 模拟器用独立探针与测试应用实测：未声明启动器 `<queries>` 时，`getInstalledApplications` 与 `getLaunchIntentForPackage` 受包可见性过滤，普通已安装启动器应用及系统时钟无论按包名还是按自然语言名称均无法解析。
   - 修复：仅在 Manifest 的 `<queries>` 中声明 `MAIN` + `CATEGORY_LAUNCHER`（不申请 `QUERY_ALL_PACKAGES`），并改用 `queryIntentActivities(LAUNCHER)` 在内存中匹配启动器条目（移除 `getInstalledApplications`，不收集、存储或输出应用列表）。优先精确包名，其次唯一精确应用名，再次唯一子串匹配；同名或子串多义时回执 `failed: app_ambiguous` 不误开应用，未安装或不可见（如无启动器入口的测试应用）如实回执 `failed: app_not_found`。

## 5. 与电脑端（ADB + scrcpy）方案的系统限制与体验对比

| 维度 | 电脑端（ADB + scrcpy-server） | 纯安卓端悬浮窗（MediaProjection + Accessibility） |
| --- | --- | --- |
| 运行依赖 | 需要电脑保持连接（USB / 无线 ADB） | 单手机独立运行，随时随地可用 |
| 采屏授权 | `shell` 权限，无每次弹窗 | 每次新采屏会话需用户手动确认系统录屏弹窗 |
| 锁屏 / 熄屏 | 可控制背光、锁屏下仍可注入 | 熄屏停止出帧，锁屏密码页黑屏，无法自动唤醒 |
| 隐私页面 | `FLAG_SECURE` 黑屏 | `FLAG_SECURE` 黑屏 + ColorOS 相册等敏感应用额外屏蔽 |
| 触控注入 | `InputManager.injectInputEvent`（原生多点触控、任意 KeyCode、剪贴板读写） | `dispatchGesture` 异步派发（单指可靠，多指受 ROM/App 限制；全局按键仅限 Back/Home/Recents 等） |
| 文字输入 | 剪贴板 + `KEYCODE_PASTE` | `inputMethod.commitText` / `ACTION_SET_TEXT` 原生支持中英文，不污染剪贴板 |
| 悬浮窗干扰 | 无本机 UI 入画问题 | 语音主路径已移除悬浮窗，无本机悬浮层入画 |
| 首次配置门槛 | 需开启 USB 调试及国产 ROM「USB 模拟点击 / 禁止权限监控」 | 无需电脑与悬浮窗权限，侧载解除「受限制的设置」后开启无障碍、麦克风与每次录屏授权 |

## 6. 生产化架构选型：纯 Kotlin vs Kotlin 壳 + Rust 核心

### 6.1 原型阶段：纯 Kotlin（本原型采用，验证最快）

- 单机 JDK 21 + Android SDK 36 + Gradle 8.11.1 + AGP 8.9.1 即可 `./gradlew assembleDebug` 出包，无需 rustup / NDK 交叉编译。
- `MediaProjection`、`WindowManager`、`AccessibilityService`、`VirtualDisplay` 均为 Android Framework API，Kotlin 调用最直接。
- `io.getstream:stream-webrtc-android:1.3.10`（`org.webrtc` 包）内置高通/联发科硬编 H.264、`JavaAudioDeviceModule`（Opus 上下行与硬件回声消除）且已适配 Android 15/16 的 16KB page size，GPU `TextureBuffer` 零拷贝送编。

### 6.2 生产化建议：Kotlin 平台壳 + Rust 共享协议/状态机（渐进演进）

1. **短期**：保持纯 Kotlin 可独立发布，用 JVM 单测（`GeometryTest`、`SkydiveProtocolTest`、`HomeStateTest`、`CommandExecutorTest`、`EnterFallbackTest`、`FrameThrottleTest`、`LoginTest`、`TurnMeterTest`、`FastestAccessTest`、`SessionHealthGuardTest`、`AppLauncherTest`，共 61 项）锁定与 Rust 端一致的握手报文、模型档位（`sd-fast` / `sd-ultrafast`）、坐标映射、动作回执真实性、`ENTER` 回退去重、采屏帧节流、登录与代理迁移、话末检测、Fastest 资格校验及无障碍重绑宽限门禁。
2. **中长期**：采用「Kotlin UI/系统层 + Rust 核心」混合架构：
   - **Kotlin 层**专注平台能力：悬浮窗产品级 UI、权限引导、`MediaProjection`/`VirtualDisplay` 帧生产、`AccessibilityService` 动作执行、前台服务与热管理。
   - **Rust 层**（复用 `src/skydive/handshake.rs`、`src/skydive/events.rs`、`src/geometry.rs`、`src/reconnect.rs`）通过 UniFFI / JNI 统一负责：握手构造、OAuth 刷新、DataChannel 事件解析与命令状态机、NTP/几何换算、断线重连与自适应码率策略，避免双端协议漂移。
   - **媒体传输层继续交给 `org.webrtc`**，不建议在 Android 上强行用 `webrtc-rs` 替换原生硬编与音频采集模块。

## 7. 真机实测证据索引（脱敏归档文件名，未入库）

所有截图与日志均已脱敏，不含任何 token 或 cookie：

- 权限引导与配置：`android_overlay_02_onboarding.png`、`android_overlay_03_perm_overlay.png`、`android_overlay_04_perm_detail.png`、`android_overlay_05_configured.png`
- 悬浮球与展开面板：`android_overlay_07_panel_expanded.png`、`android_overlay_14_home_active.png`
- Android 16 录屏授权弹窗：`android_overlay_08_mp_consent.png`
- 中文输入注入：`android_overlay_06_chinese_input.png`
- 悬浮窗入画对比（MediaProjection 原始 480×1056 帧）：
  - 面板入画：`android_overlay_session_start_panel.png`
  - 悬浮球入画：`android_overlay_session_start_ball.png`
  - `FLAG_SECURE` 黑块：`android_overlay_capture_secureball.png`
  - 执行时自动隐藏（无入画）：`android_overlay_capture_autohide_executing.png`
- `FLAG_SECURE` 测试页全黑帧：`android_overlay_capture_securepage_black.png`（4.5KB，meanLuma=16.3）
- Skydive 任务完成截图：
  - `sd-fast` 打开设置：`android_overlay_21_after_task_sdfast.png`
  - `sd-ultrafast` 打开相机：`android_overlay_22_after_task_ultrafast.png`
- 脱敏 logcat 摘要：
  - 首轮完整建联与 18 步动作：`android_overlay_session1_log.txt`
  - `sd-fast` 任务：`android_overlay_task_sdfast_log.txt`
  - `sd-ultrafast` 任务：`android_overlay_task_ultrafast_log.txt`
  - 手势自检（长按 / continueStroke / pinch / Back / Home）：`android_overlay_selftest_log.txt`
