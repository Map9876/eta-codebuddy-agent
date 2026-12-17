# 保底签到魔改：构建与验证清单

## 已新增/修改文件

新增包 `app/src/main/kotlin/io/github/mangi/eta/wbcheckin/`：
- `WbAccount.kt` — 账号模型（对齐 accounts.json）
- `WbTokenStore.kt` — 私有存储 + token rotation 写回 + forward_server
- `WbCheckinClient.kt` — HTTP 客户端（refresh + daily-checkin，对齐 Python 口径）
- `WbLoginClient.kt` — **扫码登录**（OAuth 设备流：申请 state → 展示二维码 → 轮询 token → 账号信息，移植自 oauth.py）
- `WbAdbConnector.kt` — **ADB 无线调试配对**（反射 android.debug.AdbManager，开发者模式配对码）
- `WbCheckinScheduler.kt` — AlarmManager 定时（每天固定小时）
- `WbBootReceiver.kt` — 开机/时间变更重排 + 闹钟触发执行
- `WbCheckinExecutor.kt` — 遍历账号 → 刷新 → 真签到 → 通知
- `CdpCapture.kt` — CDP 抓包引擎（连 9222，列页面，抓请求/DOM）
- `ui/screens/workbuddy/WorkBuddyScreen.kt` — **基于 ETA 原生 UI（ScaffoldPage + Miuix）的 WorkBuddy 页面**

修改（这次按用户纠正，全部基于原 App UI，不另起 Activity）：
- `ui/navigation/AppRoute.kt` — 新增 `AppRoute.WorkBuddy`
- `AgentAppRoot.kt` — `secondaryEntry<AppRoute.WorkBuddy>` 注册 + 侧边栏传 `onOpenWorkBuddy`/`wbCheckinOk`
- `AgentAppShell.kt` / `ConversationSidePaneScaffold.kt` / `ConversationPanePanel.kt` — 侧边栏功能入口卡片增加"WorkBuddy 签到"行 + **绿色成功圆点徽章**（StatusSuccess）
- 补 3 处 exhaustive when（titleForRoute / isSettingsDetailRoute / SettingsScreen 父路由）
- `AndroidManifest.xml` — 只保留 WbBootReceiver；**已撤销上一版独立 WbActivity + launcher alias + scheme**（恢复原 App 入口与 UI）
- `EtaApp.kt` — onCreate 注册签到闹钟

（历史错误已修正：上一版用独立 Activity 破坏了原 UI、让用户导入 JSON、没做扫码/ADB——全部推翻重做。）

文档：
- `docs/WB_SWITCH_INTEGRATION_CONTRACT.md` — 给上游 wb-switch 的对接规范

## 构建环境（本机已具备）
- JDK 21：`/workspace/env/usr/lib/jvm/java-21-openjdk-amd64`
- Android SDK 34/35/36、build-tools 34/36
- 用法：`source /workspace/env_activate.sh && cd Eta && ./gradlew :app:assembleArm64Release`

## 编译状态（已实测 2026-12-17，重做后）
- `./gradlew :app:compileDebugKotlin` → **BUILD SUCCESSFUL**（EXIT=0）
- `./gradlew :app:assembleDebug` → **BUILD SUCCESSFUL**（EXIT=0）
- APK：`/workspace/Eta-WB-checkin-debug.apk`（31MB）
- aapt badging 确认 launchable-activity 仍是原 `io.github.mangi.eta.ui.MainActivity`（label='Eta'）——原 App 入口/UI 未被破坏。
- DEX 确认新增类全部打进：wbcheckin 9 类（含 WbLoginClient/WbAdbConnector）+ `ui/screens/workbuddy/WorkBuddyScreenKt`。
- 构建环境修复（fork）：`settings.gradle.kts` + `build.gradle.kts` 前置阿里云镜像绕开 mavenCentral 429；原文件备份 `settings.gradle.kts.bak`。ETA 用 JDK25 toolchain + SDK 37.2。
- 编译仅有 warnings（多数为 ETA 上游原有的 `unused runCatching`），无 error。

## 真机验证清单（容器无 KVM，必须由用户在真机完成）
### 块一 保底签到
- [ ] 侧边栏出现"WorkBuddy 签到"入口，签到成功后显示**绿色圆点徽章**
- [ ] 点扫码登录（CN/Global），WebView 显示二维码，手机扫码后自动登录 + 立即签到（无需导入 JSON）
- [ ] 点"立即签到"，通知栏出现真实结果（OK/ALREADY/FAIL），与云端 `auto_checkin_logs.json` 一致
- [ ] 设签到小时为当前分钟临近值，验证到点自动触发（不是假显示）
- [ ] 重启手机，验证 WbBootReceiver 重新注册闹钟（开机自启）
- [ ] token 临近过期（expiresAt 阈值 2h）时自动刷新，且新 refresh_token 写回私有存储
- [ ] CN / global 两种 domain 都能签到（路径分流）

### 块三 CDP 抓包
- [ ] 手机 Kimi/Chrome 浏览器以 `--remote-debugging-port=9222` 启动，root 下本机可达 127.0.0.1:9222
- [ ] 点"列出页面并抓包"，能列出浏览器打开的页面
- [ ] 选中页能抓到 Network 请求与 DOM；结果可复制
- [ ] 流量可控：只抓目标页，不全量镜像

### 块四 UI/scheme/图标
- [ ] 桌面出现独立"WorkBuddy"图标
- [ ] `eta://wb?forward_server=example.com` 能打开面板并保存转发域名
- [ ] 原生面板在中文/深色下可读（用了固定白底，待按 ETA 主题优化）

## 关键风险（如实标注）
- ETA 闭外部 PR、GPL-3.0，本仓库为 fork 魔改，不能向上游直接合入。
- 容器无法真机验证 CDP 与 UI，需用户装机实测。
- WbTokenStore 用的是轻量混淆（MD5 派生 XOR + Base64），非强加密；root 前提下定位是"防明文入库/备份"，若需强安全应换 EncryptedSharedPreferences（会增加依赖与体积）。
- CDP 页面选择目前抓第一个页做演示，UI 逐个选择待后续迭代。
