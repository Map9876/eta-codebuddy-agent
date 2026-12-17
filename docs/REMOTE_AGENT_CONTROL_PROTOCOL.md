# 远程 Agent 控制协议（Agent 调试 Agent）—— 设计文档（待定参数）

> 目标：让一台手机上的 ETA（被控端）通过 `eta://` deeplink / UDP / TCP 连接一个服务器（控制端），
> 外部 Agent（云端）能发消息、读 Agent 输出/工具/思考，实现「用一个 Agent 调试另一个 Agent」。
> 本文件是**协议设计**，待用户确认「传参区」的取值后再实现。未确认前不写代码，避免协议返工。

## 0. 待用户确认的参数（阻塞项）

| 参数 | 说明 | 当前状态 |
| :--- | :--- | :--- |
| 服务器域名/地址 | 控制端 listening 地址，如 `agent.example.com:7890` | **待定** |
| 传输协议 | UDP / TCP / WebSocket / HTTPS 长轮询，四选一 | **待定**（建议 WebSocket over TLS） |
| 鉴权方式 | token / mTLS / 设备绑定 | **待定**（建议 token + 设备 id） |
| deeplink 形态 | `eta://connect?host=...&token=...` 具体 query key | **待定** |
| 暴露数据范围 | 只发消息/收结果，还是连思考链、工具调用、截图都发 | **待定**（隐私边界） |
| 局域网 or 公网 | 仅同 Wi-Fi 可控，还是任意公网可控 | **待定**（公网需 TLS + 强鉴权） |

## 1. 设计原则

- **默认关闭**：远程控制默认 off，用户显式通过 deeplink 或开关开启；App 顶部常驻「已连接到服务器 X」指示。
- **最小暴露**：默认只暴露「输入消息 / 输出最终回复」，思考链、工具详情、截图需单独开关，逐项授权。
- **可撤销**：连接可一键断开；token 存应用私有区，不进仓库、不明文落盘到备份。
- **可观测**：每次控制请求带 trace id，App 侧日志与服务端对齐。

## 2. 连接建立（deeplink）

控制端在网页/UI 生成一个 deeplink，用户在手机点开：

```
eta://connect?host=wss://agent.example.com/ws&token=<short-lived-token>&scope=chat,output
```

- host：控制端 WebSocket 地址（建议 wss，TLS）。
- token：短时效 token（如 15 分钟），避免长期使用。
- scope：授权范围，逗号分隔；`chat`（发消息）、`output`（读输出）、`thinking`（读思考）、`tools`（读工具调用）、`screen`（截图）。

App 收到 deeplink → 解析参数 → 弹确认框「连接到 <host>？授权范围：…」→ 用户确认 → 建立连接 → 顶栏显示「已连接」。

## 3. 传输协议（建议 WebSocket over TLS）

选 WebSocket 的理由：双向、保序、轻量、Android/OkHttp 原生支持；比裸 UDP/TCP 少写重传/粘包处理。若用户坚持 UDP/TCP，第 6 节给裸协议备选。

### 3.1 信封格式（JSON）

所有消息统一信封：

```json
{
  "v": 1,
  "trace": "20261218-abc123",
  "type": "<见下>",
  "ts": 1734451200000,
  "payload": { }
}
```

### 3.2 控制端 → 被控端（命令）

| type | payload | 说明 |
| :--- | :--- | :--- |
| `hello` | `{token, deviceId}` | 握手鉴权 |
| `chat.send` | `{text, images?, conversationId?}` | 发一条消息给当前/指定对话 |
| `chat.stop` | `{}` | 停止当前生成 |
| `chat.new` | `{projectId?}` | 新建对话 |
| `capture.start` | `{port, ms, pageUrl?}` | 开始 CDP 抓包窗口 |
| `capture.stop` | `{}` | 结束抓包并返回结果 |
| `pages.list` | `{}` | 列出 9222 打开的页面 |
| `state.query` | `{}` | 查询 App/Agent 当前状态 |
| `ping` | `{}` | 心跳 |

### 3.3 被控端 → 控制端（事件）

| type | payload | 说明（受 scope 约束） |
| :--- | :--- | :--- |
| `hello.ack` | `{deviceId, scopes[], model}` | 握手成功 |
| `chat.delta` | `{text}` | 输出流式增量（需 `output`） |
| `chat.done` | `{text, usage}` | 输出完成 |
| `chat.thinking` | `{text}` | 思考链增量（需 `thinking`） |
| `chat.tool` | `{name, args, status, result}` | 工具调用（需 `tools`） |
| `chat.error` | `{code, message}` | 错误（502/401/中断等，对应 A3 分类） |
| `capture.result` | `{events, dom}` | 抓包结果（需 `output`） |
| `pages.result` | `{pages[]}` | 页面列表 |
| `state.result` | `{...}` | 状态 |
| `pong` | `{}` | 心跳响应 |

## 4. App 侧接入点（实现映射）

| 能力 | ETA 现有入口 | 备注 |
| :--- | :--- | :--- |
| 发消息 | `AgentAppState` 的发送方法 / `fillDraftForCapture` + 触发发送 | 已具备 |
| 读输出/思考/工具 | `homeState.messages`（AgentMessageUi/ThinkingMessageUi/ToolActivityMessageUi） | 已具备，需流式订阅 |
| 停止 | 现有 stop 生成方法 | 需确认 |
| CDP 抓包 | `CdpCapture.listPages/capture`、`WbAdbBridge` | 已具备 |
| 页面列表 | `CdpCapture.listPages()` | 已具备 |
| deeplink | AndroidManifest intent-filter + MainActivity 解析 | 需新增 |
| 连接指示 | 顶栏/通知常驻「已连接」 | 需新增 |

## 5. 安全设计

- token 短时效、一次性绑定设备；服务端可吊销。
- 公网场景强制 wss（TLS）；局域网可 ws。
- scope 逐项授权，思考链/截图默认关闭。
- 心跳超时自动断开，App 回到未连接态。
- 所有写操作（发消息/抓包）需控制端 token 具备对应 scope，否则 `error.scope_denied`。

## 6. 裸 UDP/TCP 备选（若不用 WebSocket）

- **TCP**： framing = 4 字节大端长度 + JSON body；心跳 15s；断线重连退避。
- **UDP**：不可靠，需自己加 seq + ACK + 重传；仅适合 `chat.delta` 这类可丢增量，不适合命令；不建议作为主通道。
- 两种都要处理粘包/半包、NAT 保活、后台被冻结（配合前台服务 + 第 A2 节的后台保活）。

## 7. 真机待验证

- deeplink 能否被 Chrome/外部 UI 拉起（需在 Manifest 加 intent-filter 并测 `adb shell am start`）。
- 长连接在前台服务里存活、切后台是否被冻结（依赖 A2 后台权限）。
- 流式输出订阅是否实时。
- 公网场景 TLS 证书与鉴权。

## 8. 结论

协议本身清晰；**阻塞在用户的 6 个待定参数**。确认后立即按第 4 节接入点实现（优先 deeplink + WebSocket + chat.send/output/thinking/tools + capture）。
