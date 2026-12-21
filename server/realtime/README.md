# KBot 实时网关（个人自托管）

Go 1.22+，仅标准库。独立于 Android LAN 模块。`go test ./...` 用本机假上游，不访问云服务。正式环境用密钥管理器注入以下环境变量，再在本目录执行 `go run .`：

- `KBOT_WORKSPACE`：北京空间 ID。
- `DASHSCOPE_API_KEY`：仅为实时模型开通最小权限及预算的独立服务端 Key。**临时 Key 继承全部权限**，不要使用管理员或共享业务 Key。
- `KBOT_GATEWAY_ACCESS`：单用户网关访问码，`kb-` 加 32 至 128 位随机 URL 安全字符，例如用 `openssl rand -hex 32` 生成随机部分。只经安全渠道交给设备持有人；不要写进 APK、仓库、URL 或日志。撤销时更换并重启，已签发的临时 Key 仍会存活到期。

只监听 127.0.0.1:8787。部署在可信单机，前置 HTTPS 反向代理，限制来源、并发及请求速率，关闭请求头、请求体、响应体日志和缓存。不要暴露裸 HTTP。仅供自己使用，**不适合作为公开多租户服务**。网关总限额 12 次/分钟，重启重置。客户端构建指定 `-PkbotRealtimeGateway=https://gateway.example.org`（替换为自己的 HTTPS 域名，无末尾斜线），重建 APK。客户端填相同空间与访问码。未配置时保留手填 `st-` 的 WSS 模式。

接口均为 POST，要求 `Authorization: Bearer <访问码>` 与 `X-KBot-Workspace: <空间>`。`/api/realtime/token` 空请求体换取 120 秒 WSS 临时 Key；`/api/realtime/sdp` 转发 `application/sdp`，仅用于 WebRTC 协商，不中转音视频或工具数据。SDP 可能包含网络地址。失败不回显上游内容，不跟随重定向。网关不采集录音、不保存会话。参见 [百炼临时 Key](https://help.aliyun.com/zh/model-studio/generate-temporary-api-key) 和 [WebRTC](https://help.aliyun.com/zh/model-studio/omni-realtime-webrtc-access)。
