# CDP vs Agent-Browser、Token 消耗、全站探索 —— 架构判断

> 回答你提出的几个问题；结论先行，附理由。本 fork 已实现 CDP 链路（adb forward → 9222 → MCP tool）。

## 1. 抓包起始点：「从哪次开始有数据」

你的疑问已自己解答且正确：CDP 抓的是**从 `Network.enable` 那一刻起**、这条 WebSocket 连接上产生的网络事件。
- 之前的实现 `capture()`：`Network.enable` + `Page.reload` 主动重载 → 抓到的是"主动触发的这次重载"的完整请求。
- 你要的是"用户先操作浏览器，再抓刚才这段" → 已实现**订阅模式**：`subscribe_start` 只发 `Network.enable`（不 reload）持续累积，用户在 Kimi 里点击/滑动/打开页面，`subscribe_stop` 取这段真实操作产生的请求。
- 结论：这不是问题，是需求；订阅模式就是为它做的。

## 2. 要不要内置 vercel agent-browser？

**不建议内置。** 理由：
- ETA 本身已有 Agent Runtime、工具系统、MCP、以及你正在用的 CDP 抓包链路；再内置一套 agent-browser 是重复能力。
- agent-browser 的价值在于"LLM 友好的 DOM 文本 + 可点击元素索引"，这部分**可以用 CDP 自己实现**（见第 4 节），不必引入整个 Playwright/agent-browser 运行时（体积、依赖、维护成本都高）。
- 真要"让 AI 操作浏览器"，优先让现有 ETA Agent 通过 MCP tool 调 CDP（已具备），而不是塞第二个浏览器自动化框架。

## 3. CDP 抓包量大、怕费 token

成立，但可控：
- 当前 MCP `capture`/`subscribe_stop` **只返回** URL / method / status / mime / 事件数（已截断 200 条），不返回响应 body（body 要额外 `Network.getResponseBody`，默认不取）。DOM 也截断（8000/2000 字符）。
- 优化建议（已部分实现）：
  1. 默认只抓选中页，不全量镜像；
  2. 事件数、URL 长度都设上限（已做）；
  3. 给 AI 的提示词里明确"先 list 页面，再只 capture 目标页 + 短窗口"；
  4. 需要精确定位时再按需取 body，不要默认全取。
- 结论：token 消耗取决于"返回多少"，当前设计已经把大头（body、完整 DOM、全量流量）挡在外面。

## 4. 让 Agent 探索全站 / 写全站 API

可行，而且**正是 CDP 相对 agent-browser 的优势**——你能拿到真实网络请求（包括 XHR/API），不只是 DOM 文本。实现路径（建议，未实现）：
1. 用 CDP `DOM.getDocument` + `DOM.querySelectorAll` 枚举所有可点击元素（a/button/[onclick]），生成"可点击清单"；
2. 用 `Network` 事件记录页面调用的所有 API（URL + method + 入参）；
3. 让 Agent 逐个点击/导航，累积成"站点地图 + API 清单"；
4. 输出成一份第三方站点文档（路由/元素/接口），即你要的"全站 API"。
- 这部分是**新功能**，可作为下一步；底层 CDP tool 已具备所需原语（DOM/Network/Runtime.evaluate）。

## 5. 程序化抓包按钮（已实现）

对话页底部两个圆按钮（开始/结束抓包），由 MCP `cdp_capture` 的 `action=begin`/`end` 控制显隐：
- AI 判断"该抓包了" → 调 `begin` → 按钮出现；
- 用户去浏览器操作 → 点结束/或 AI 调 `end`；
- 配合订阅模式 `subscribe_start`/`stop` 取真实操作数据。
- 这就是你说的"由程序弹出两个圆按钮、程序化控制抓包窗口"。

## 6. 右侧页面栏（已实现）

主界面右侧滑出栏列出 `/json/list` 的所有页面（标题+URL），点选后把"/网页抓包【标题】 <url>"填入输入框，等价 chrome://inspect 的页面选择。

## 7. 一句话总结

- CDP 已经覆盖 agent-browser 的核心价值（可读 DOM、可点击、可抓 API），且更接近真实网络层；
- token 消耗靠"截断 + 按需取"控制，当前已做；
- 订阅模式解决了"操作后再抓"的时序问题；
- 全站探索是往上叠的新能力，底层原语已就绪。
