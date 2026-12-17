# WorkBuddy 签到对接规范（给上游 wb-switch）

> 目的：ETA 保底签到模块（`io.github.mangi.eta.wbcheckin`）依赖 WorkBuddy 上游的签到/刷新接口与账号库结构。
> 上游（wb-switch / 2api / 官方客户端）若调整接口、加密参数、账号字段或目录结构，请按本规范在变更时通知我们，我们据此同步更新，避免"上游改了、我们静默失效"。

## 1. 我们依赖的契约（当前版本，2026-12-17 实测）

### 1.1 账号库 `accounts.json`
- 路径（上游 Switch）：`~/.wb-switch/accounts.json`，符号链接到 `/workspace/.wb-switch-state/accounts.json`。
- 结构：`JSON Array`，每个账号对象至少包含：
  ```
  id, uid, domain, access_token, refresh_token, token_type,
  expiresAt(毫秒), refreshExpiresAt(毫秒), refreshedAt(毫秒),
  email, nickname, enterpriseId, variant
  ```
- **字段语义 / 单位变更必须通知**（尤其 `expiresAt` 是毫秒还是秒、`id` vs `uid` 的用途）。

### 1.2 域名分流（realm）
- `domain` 含 `workbuddy.ai` → global：`https://www.workbuddy.ai`，签到路径无 `/v2`。
- 否则 → cn：`https://www.codebuddy.cn`，签到路径带 `/v2`。
- 域名或分流规则变更必须通知。

### 1.3 刷新 token
```
POST {base}/v2/plugin/auth/token/refresh
X-Refresh-Token: <refresh_token>
X-Auth-Refresh-Source: plugin
X-Enterprise-Id: <enterpriseId>   （可选）
+ 公共头（见 1.5）
```
- 响应：`data.accessToken` / `data.refreshToken` / `expiresAt` 或 `expiresIn`。
- **rotation 关键**：响应会返回全新的 access+refresh，旧 refresh 一次即作废 → 两个都必须写回。
- 字段路径（`data` vs `token` vs 顶层）、`expiresIn` 单位（秒）变更必须通知。

### 1.4 每日签到
```
global: POST https://www.workbuddy.ai/billing/meter/daily-checkin
cn:     POST https://www.codebuddy.cn/v2/billing/meter/daily-checkin
Authorization: Bearer <access_token>
+ 公共头（见 1.5）
body: {}
```
- 幂等码：`10001` / `14001` = 今天已签到（非失败）。
- 业务码位置：顶层 `code`，或 `error.data.code`。
- 路径、幂等码、业务码位置变更必须通知。

### 1.5 公共头（风控闸门）
```
X-Requested-With: XMLHttpRequest
Origin: <base>
Referer: <base>/
User-Agent: CLI/2.63.2 CodeBuddy/2.63.2
X-CodeBuddy-Request: 1         ← 官方客户端风控闸门头，必带
Accept-Language: en-US(global) / zh-CN(cn)
X-User-Id: <id>
```
- **任何新增/变更的必带头（尤其风控相关）必须通知**，否则我们会 403/11140。

## 2. 变更通知约定

请在以下任一情况发生时，更新本文档对应小节并通知 ETA 侧：

1. 签到 / 刷新接口的 **URL 路径** 或 **HTTP 方法** 变化。
2. 新增/移除 **必带 Header**（尤其风控头、签名头、`X-*`）。
3. 请求/响应 **加密参数、签名字段** 的生成规则变化（如引入 nonce/sign/时间戳签名）。
4. 幂等码、错误码、业务码位置变化。
5. `accounts.json` **字段增删/改名/单位变化**（token 字段、时间戳单位、id 语义）。
6. 账号库 **目录结构 / 符号链接路径** 变化。
7. 官方客户端 **User-Agent 版本** 升级导致风控校验变化。
8. 签到窗口时间（当前 `[9,21]`）或调度策略变化。

## 3. 通知方式
- 在 wb-switch 仓库更新本契约文件并提交（我们定期同步）。
- 或直接给出 diff：变更点 + 生效版本 + 兼容窗口。

## 4. 兼容性
- 我们采用"版本化契约"：本文件即契约版本（日期标注）。
- 破坏性变更请给 ≥1 个版本的兼容期；我们可在 ETA 侧同时兼容新旧两套路径/字段。

## 5. 当前 ETA 侧实现位置
- `app/src/main/kotlin/io/github/mangi/eta/wbcheckin/`
  - `WbAccount.kt` — 账号模型（对齐 1.1）
  - `WbTokenStore.kt` — 私有存储 + token 写回
  - `WbCheckinClient.kt` — HTTP 客户端（对齐 1.2–1.5）
  - `WbCheckinScheduler.kt` / `WbBootReceiver.kt` — 定时 + 开机自启
  - `WbCheckinExecutor.kt` — 执行 + 结果可观测
