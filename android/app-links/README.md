# Android 账号接入与发布检查

## 当前边界

[原生应用指南](https://developers.openai.com/siwc/native-mobile)要求公开客户端、系统浏览器和精确注册的 HTTPS App Link。仓库没有 Skyphone 获批的客户端或重定向记录。未配置构建禁用 App Link，界面提示暂未开放。候选地址为 `https://skyphone.dev/oauth/android/callback`，域名来自 `website/index.html`。准备时访问候选地址和站点的 `/.well-known/assetlinks.json` 均返回 404。本目录是待审核材料，不在 `website/` 发布目录中。

桌面 `src/auth.rs` 在本机监听 `http://localhost:1455/auth/callback`。手机浏览器也能访问手机自己的回环监听器，但这不代表服务批准复用桌面客户端。[开源注册](https://developers.openai.com/siwc/token-sharing-open-source/sign-in)指定 127.0.0.1 回调与 API 资源，[适用范围](https://developers.openai.com/siwc/token-sharing-open-source)为符合条件的 Responses API 请求。未找到用于 `https://chatgpt.com/realtime/sd` 的 Android 客户端授权、资源、刷新与撤销契约。上线实时功能前必须由服务方确认并独立实现与联调。

当前登录仅验证身份。按[身份令牌契约](https://developers.openai.com/siwc/website)，不依赖 access token 或 refresh token。应用检查[发现文档](https://auth.openai.com/.well-known/openid-configuration)、固定域名端点和 JWKS，用 Nimbus 校验 RS256、签发者、受众、时间和 nonce。每次生成新 state、nonce 和 S256 PKCE，五分钟内一次有效，兑换前同步删除待处理记录。Android Keystore 的 AES-GCM 密钥保护待处理记录与本地身份（仅 sub 和到期时间）。不保存回调、授权码或身份令牌，过期重新授权。仅在原有私有会话仍有效时允许实时请求。退出会停止会话并移除本机登录信息，不会退出浏览器账号。

## 发布前准备

1. 确认站点控制权和 OAuth 审批，在服务端为公开客户端逐字注册候选 HTTPS 地址。构建机通过 Gradle 属性 `skyphoneChatGptClientId` 和 `skyphoneChatGptRedirect` 同时提供公开 ID 与已注册地址。禁止客户端密钥。仅接受精确路径 `/oauth/android/callback`。
2. 用 `apksigner verify --print-certs` 核对实际分发 APK 的签名。正式包名为 `com.skyphone.overlay`。`assetlinks.json` 使用项目提供的正式 SHA-256，如商店重签应核对分发证书。调试包另用测试域名、测试注册及独立签名，禁止将调试指纹写入正式站点。
3. 确认 Worker、Pages 与自定义域名路由的先后顺序。将本目录 `assetlinks.json` 的声明合并进实际站点根的 `.well-known/assetlinks.json` 数组，保留已有声明。将 `callback.html` 放到站点的 `oauth/android/callback.html`，将 `headers.txt` 规则合并进站点 `_headers`。使用 [Pages 无扩展名路由](https://developers.cloudflare.com/pages/configuration/serving-pages/)或 [Workers 静态资源 auto-trailing-slash](https://developers.cloudflare.com/workers/static-assets/routing/advanced/html-handling/)。若 Worker 拦截，须优先对这两条精确路径直接返回静态响应并设置相同响应头，不允许 SPA、404、跨域跳转或尾斜杠重定向。
4. 未装应用时回退页面只显示关闭页面并重试的说明。无脚本、外链、外部资源或参数回显。静态页面无法阻止边缘收到原始 URL。必须在 CDN、Worker、WAF、Logpush、源站与错误追踪禁用此路径的查询串记录或排除此路由，禁用 Web Analytics、自动脚本注入和缓存。不能保证时不要启用。禁止打印 URL、授权码、state、PKCE 或令牌。
5. 经批准部署后用不含真实参数的请求检查两个地址均直接返回 200，关联文件为 JSON，回退响应具有 no-store、no-referrer、禁止脚本和嵌入的 CSP。用非敏感标记核对日志无查询串。检查 Android 域名验证结果为 verified 且允许打开链接。未验证时应用拒绝启动登录或兑换。核验浏览器授权、同意和拒绝、自动回跳、过期、进程重启、登出，再独立核验服务方批准的实时授权。

## 隔离回归

运行 `./gradlew testDebugUnitTest assembleDebug assembleRelease`。单元测试使用本地临时 RSA 密钥、测试域名和 OkHttp 拦截器，不访问账号或实时服务。在专用模拟器使用独立注册和测试域名执行以下检查，测试签名只配测试域名。

- 首次登录从首页进入系统浏览器，拒绝后有提示。重试产生新请求，返回后可取消，旧链接和重复回调均不能创建身份。
- 打开浏览器后结束应用进程，五分钟内回跳应恢复待处理请求；超时应提示重试。身份验证通过后回首页，未获实时权限不得启用会话。
- 重启检查身份保留，退出后再次重启显示未登录。已有有效私有会话升级不丢失，过期有提示。
- 旧目标配置在首次启动移除，代理保留。保存与清空代理各重启一次验证。自定义地址和重定向都不得接收账号信息。
