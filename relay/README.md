# ETA 远程 Agent 控制（Agent 调试 Agent）

手机上的 ETA 通过 `eta://connect` deeplink 连接一个中继，外部 Agent/网页通过控制端发命令，实现"用一个 Agent 调试另一个 Agent"。

## 安全模型（企业级、全链路加密）

- **零知识中继**：命令和结果都是 AES-256-GCM 密文，中继只转发密文，看不到明文。
- **共享密钥**：App、中继、控制端共用一个 `RELAY_TOKEN`；token 派生 AES-256 密钥（SHA-256）。
- **token 鉴权**：所有接口（除 /health）需 `X-Auth-Token`，`timingSafeEqual` 比较。
- **无前端暴露**：中继不提供任何 HTML/JS/静态资源/其它 API，非白名单路径一律 404。网页端只负责生成 deeplink 和发命令，不托管在中继上。
- **App 不暴露端口**：手机只主动向中继发起 HTTPS 长轮询，不开任何入站端口。
- **HTTPS**：CNB 动态域名自带 TLS。

## 组件

| 文件 | 作用 |
| :--- | :--- |
| `agent-relay.js` | 中继服务（Node 零依赖）：token 鉴权 + 密文转发 + 命令队列 |
| `agent_ctl.js` | 控制端（Node 零依赖）：生成 deeplink、发命令、解密结果 |
| App 端 `WbCrypto.kt` / `WbRemoteClient.kt` | 加解密 + 长轮询 + 命令执行 |

## 部署（CNB 动态域名）

CNB 云开发环境里，本地端口会自动映射为 `https://<env>-<port>.cnb.run`。域名从 `CNB_VSCODE_PROXY_URI` 动态派生：

```bash
export RELAY_TOKEN='<一个随机强密钥>'          # 手机与控制端共用
export PORT=7893                              # 选一个空闲且未被占用的端口
export HOST=0.0.0.0                           # 必须 0.0.0.0，CNB 转发到容器 IP 而非 127.0.0.1
node agent-relay.js
```

派生域名：
```bash
RELAY_HOST=$(echo "$CNB_VSCODE_PROXY_URI" | sed -E "s#\{\{port\}\}#$PORT#")
# 例：https://rc5hgzpc8u-7893.cnb.run
curl "$RELAY_HOST/health"   # {"ok":true}
```

把中继做成常驻（环境重启后自愈）：可加入 `start-services.sh` 或 `keep_alive.sh`。

## 一键配对（网页面板，前端零密钥）

中继自带一个网页面板：浏览器打开 → 点"连接手机" → 自动拉起 App 完成配对，**不用手输配对码**。

```bash
# 面板地址（在浏览器打开）
RELAY_HOST="$RELAY_HOST" node agent_ctl.js panel
# https://<env>-7893.cnb.run/panel

# 可选：给面板加访问口令，避免任何人打开公开域名就能生成配对码
PANEL_KEY='<你的面板口令>' RELAY_TOKEN='<同上>' PORT=7893 HOST=0.0.0.0 node agent-relay.js
# 面板地址带 key：https://<env>-7893.cnb.run/panel?key=<你的面板口令>
```

面板点击时：服务端用内部 token 签发一次性配对码 + deeplink，**前端全程不接触密钥**。前端只拿到 `eta://connect?host=...&pair=<一次性码>` 并拉起 App。

App 端信任模型（首次信任 TOFU）：
- 首次连接陌生域名：弹确认框，显示完整域名 + TLS 证书指纹 + "对话记录会发送给此域名"警告；点"信任并连接"后记住 host+指纹。
- 之后同域名且证书指纹一致：静默直连，零操作。
- 域名不变但证书指纹变了（域名被接管/中间人）：重新弹确认，不静默放行。

面板文件：`relay/panel.html`（纯静态，图标用内联 SVG 自绘，无 emoji）。

## 手机端连接（命令行备用）

控制端生成 deeplink（**不含密钥**，只有 host + 一次性配对码）：
```bash
RELAY_TOKEN='<同上>' RELAY_HOST="$RELAY_HOST" node agent_ctl.js deeplink
# eta://connect?host=https%3A%2F%2F...cnb.run&pair=<一次性码>
```

把链接在手机浏览器打开（或 `adb shell am start -a android.intent.action.VIEW -d '<链接>'`）。App 用配对码去服务端 exchange 出会话 token 存 Android Keystore；首次会先弹信任确认，之后静默连接。

**为什么 deeplink 不带 token（安全关键）**：
- token 放在 URL 里会进浏览器历史/剪贴板/截图，前端 JS 用 `location.href` 就能读到——那就谈不上"前端什么都访问不了"。
- 现在前端只接触：① 一次性配对码（短时 5min、用后即焚，且不是加密密钥）；② 服务端 API（发消息等，前端调后端，后端持钥加密）。
- 真正的 AES 密钥（TOKEN）只在服务端环境变量和手机 Keystore 两处，前端 URL 永远拿不到。
- 配对码理论上前端也能拿去 exchange（前端被完全控制的极端场景），这对调试工具足够；生产环境应改用 PAKE/设备证书做配对。

> deeplink 的 `host` 参数由网页端从当前 CNB 动态域名动态填入——域名随环境变化，不要写死。

## 控制命令

```bash
RELAY_TOKEN='<同上>' RELAY_HOST="$RELAY_HOST" node agent_ctl.js ping          # 存活
RELAY_TOKEN='<同上>' RELAY_HOST="$RELAY_HOST" node agent_ctl.js send "你好"   # 发消息给当前对话
RELAY_TOKEN='<同上>' RELAY_HOST="$RELAY_HOST" node agent_ctl.js read          # 读最近输出（含思考/工具）
RELAY_TOKEN='<同上>' RELAY_HOST="$RELAY_HOST" node agent_ctl.js new           # 新建对话
RELAY_TOKEN='<同上>' RELAY_HOST="$RELAY_HOST" node agent_ctl.js pages         # 列出 9222 浏览器页面
```

## 验证状态（2026-12-18，本环境实测）

- 中继在 CNB 动态域名 `/health` 返回 `{"ok":true}`；无 token 访问返回 401；非白名单路径 404。
- 完整加密往返：控制端发 `{"action":"ping"}` → 中继转发密文 → 手机端解密得明文 → 手机加密回传 → 控制端解密得结果。全部通过。
- 手机 App 端 deeplink 解析、长轮询、命令执行已编译通过，但**无真机验证**（容器无设备）。

## 待真机验证

- deeplink 能否被浏览器拉起并传 host/token。
- 长轮询在后台存活（依赖后台运行权限，见 A2）。
- chat.send / chat.read 与真实 Agent 循环的衔接。
