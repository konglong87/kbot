# :remote 电脑端遥控

手机在局域网里开一个小服务，电脑浏览器打开手机上显示的地址、输入配对码，就能在电脑上看对话、发消息、管任务、看后台虚拟屏的画面。

- 默认关闭，只有用户在「设置 → 电脑端遥控」里手动打开才会监听。
- 服务只绑定 Wi‑Fi 的局域网地址；离开 Wi‑Fi 或关掉开关就停止。
- 没有任何第三方服务器依赖：HTTP 和 WebSocket 都是自己实现的（`net/`），网页是随应用打包的静态文件（`src/main/assets/web/`，不用外部 CDN）。**没有引入第三方库，因此没有额外的许可证要求。**

## 目录

| 路径 | 内容 |
|---|---|
| `RemoteModule.kt` | 对外入口（`:app` 构造它） |
| `RemoteController.kt` | 开关、状态、配对、服务生命周期；`RemotePlatform` 抽出了和 Android 系统相关的部分，方便在 JVM 上测 |
| `net/` | HTTP 请求解析与响应、WebSocket 握手与帧编解码、来源地址策略 |
| `auth/` | 配对码、令牌（只存哈希）、配对记录存盘、输错限流 |
| `api/` | 全部接口（`RemoteApi`）、协议数据类、事件编码、虚拟屏截图节流 |
| `server/` | socket 监听、连接处理、WebSocket 在线连接管理 |
| `platform/` | Android 实现：Wi‑Fi 地址与变化监听、前台服务、缩略图缩放 |
| `src/main/assets/web/` | 网页：`index.html` `app.js` `markdown.js` `app.css` |

## 安全设计

1. **默认关闭**，不随应用启动自动打开；进程被杀后也不会自动恢复。
2. **只收局域网连接**：监听地址是 Wi‑Fi 的私有网段 IP（10/8、172.16/12、192.168/16）；每个连接再核对来源地址（私有网段、链路本地、IPv6 唯一本地），公网和运营商网络（如 100.64/10）直接断开。调试包额外监听 127.0.0.1，只为 `adb forward` 验收用，正式包没有。
3. **配对**：手机上显示 6 位配对码，网页输入后换到一个长期令牌（32 字节随机，Base64Url）。配对码**只能用一次**，用掉就自动换新；手动「换一个」也会让旧码立即失效；每次打开服务都会换新码。
4. **令牌只在手机上存 SHA‑256 哈希**（`filesDir/remote_clients.json`），拿不回明文。网页把令牌存在浏览器 localStorage。
5. **限流**：同一来源连续输错 5 次锁 60 秒，再犯翻倍，最多 15 分钟；所有来源累计连续输错 10 次，配对码自动作废换新（防多台设备轮流猜）。
6. **所有接口鉴权**：除了 `POST /api/pair` 和静态网页文件，都要 `Authorization: Bearer <令牌>`；WebSocket 连上后第一条消息必须是带令牌的 `auth`，5 秒内没有就断开（令牌不放在地址里，避免被浏览器历史、代理记下）。
7. **吊销**：手机上可以逐个移除已配对的电脑，令牌立即失效、在线连接立即断开。
8. **不打日志**：配对码和令牌不写任何日志；错误响应不带内部异常信息。
9. **WebSocket 同源检查**：握手带 `Origin` 时必须和 `Host` 一致，别的网页偷偷连不上。
10. **网页 CSP**：只允许加载自己的脚本和样式，不连外网，不能被嵌进别的页面。
11. **主屏画面不对外**：虚拟屏截图只给后台虚拟屏；主屏是用户正在用的屏幕（可能有密码和私人聊天），接口直接拒绝。
12. **资源上限**：请求头 8KB/行、64 个、请求体 256KB；WebSocket 消息 64KB；同时 48 条连接；已配对电脑最多 20 台；WebSocket 发送缓冲满（对方太慢）就断开让网页重连。

> 限制要说清楚：局域网内是**明文 HTTP**，同一网络里能抓包的人可以看到流量和令牌。所以界面上有「只在可信的网络里打开」的提醒，用完应该关掉。

## 接口

JSON over HTTP，字符集 UTF‑8。错误统一返回 `{"error":"<代码>","message":"<给人看的中文>","retryAfterSeconds":null}`。

| 方法 路径 | 说明 |
|---|---|
| `POST /api/pair` | `{"code":"123456","name":"我的 Mac"}` → `{"clientId","token"}`。错码 401 `wrong_code`；被限流 429 `locked`（带 `Retry-After`）；电脑太多 409 `too_many_clients` |
| `GET /api/me` | 令牌是否有效 |
| `GET /api/bots` | bot 列表：`id name avatarEmoji avatarColor tone greeting` |
| `GET /api/sessions?botId=&archived=exclude\|include\|only&state=&q=` | session 列表，置顶在前，其余按更新时间倒序。`state` 取 `IDLE/RUNNING/AWAITING_CONFIRMATION/COMPLETED/FAILED` |
| `POST /api/sessions` | `{"botId","title?","displayMode?":"MAIN\|VIRTUAL"}` 新建，返回 session |
| `GET /api/sessions/{id}` | 单个 session |
| `GET /api/sessions/{id}/messages?from=N` | 消息，`from` 是起始序号（增量拉取）。每条 `{index, role:user\|assistant, blocks:[...]}`；块类型 `text`、`image`（只有占位，不带图片数据）、`tool_use`（`text` 是「点击 #36」这样的说明）、`tool_result`（`ok`、`text` 截到 2000 字） |
| `POST /api/sessions/{id}/send` | `{"text"}`；session 正在跑返回 409 `busy` |
| `POST /api/sessions/{id}/stop` | 停止当前这一轮 |
| `GET /api/confirmations` | 现在等着确认的请求 |
| `POST /api/confirmations/{requestId}` | `{"approve":true\|false}`；找不到（已处理）404 |
| `GET /api/dashboard` | 看板：`running`（每项含 `session step maxSteps note confirmation display queuePosition hasScreen`）、`recent`、`displays`（主屏和虚拟屏的占用与排队） |
| `GET /api/sessions/{id}/screen?w=360` | 虚拟屏截图（PNG/JPEG 字节）。`w` 归到 240/360/480/720/1080 档；同一块屏同一档 1.5 秒内只截一次（响应头 `X-Cached`）；主屏 403，没占屏 404，截不到 503 |
| 其他路径 | 静态网页文件（无需令牌）；`/` 是 `index.html` |

确认请求只在服务**开着期间**发生的才能看到（事件不落库）；这是有意的简化。

## WebSocket 推送

地址 `/ws`。连上后先发 `{"type":"auth","token":"..."}`，成功收到 `{"type":"ready"}`，失败收到 close 1008。之后服务端推送（都是 JSON 文本）：

| `type` | 字段 | 含义 |
|---|---|---|
| `text_delta` | `sessionId text` | 助手正在生成的文字片段（一轮里可能有多段，以 `message` 收尾） |
| `message` | `sessionId role` | 一条消息已落库；网页用 `messages?from=<已有条数>` 拉取 |
| `state` | `sessionId from to reason` | session 状态变化 |
| `tool_started` / `tool_finished` | `sessionId toolUseId name summary [ok]` | 工具进度 |
| `progress` | `sessionId step maxSteps note` | 第几步 / 上限 |
| `confirmation` | `sessionId requestId kind summary` | 有确认请求，网页弹窗 |
| `confirmation_resolved` | `sessionId requestId approved` | 确认已被处理（手机上或别的网页） |
| `display` | — | 屏幕占用变了，看板重新拉 |
| `sessions_changed` | — | session 列表有变化（新建、改名、置顶、归档），合并到 300ms 一次 |
| `pong` | — | 回应网页的 `{"type":"ping"}` |

网页每 25 秒发一次 `{"type":"ping"}` 保活；服务端每 30 秒发 ping 帧，75 秒没有任何数据就断开。仓库是事实来源，事件只用来实时刷新——事件丢了（重连期间）网页重连后重新拉列表和消息即可。

## 在电脑上预览网页（不需要手机、不需要模拟器）

`src/test/.../DevHarness.kt` 会在 JVM 上起一个带假数据的真服务（假 bot、假 session、假虚拟屏画面，发消息会模拟流式回复）：

```bash
mkdir -p remote/build && touch remote/build/dev-harness.on
./gradlew :remote:testDebugUnitTest --tests '*DevHarness*'
# 地址和配对码写在 remote/build/dev-harness.info；删掉 dev-harness.on 即退出
```

网页文件每次请求都从 `src/main/assets/web` 现读，改完刷新就能看。
