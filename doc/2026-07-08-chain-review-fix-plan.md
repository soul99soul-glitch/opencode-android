# 修复计划:逻辑闭环与调用链路断裂(2026-07-08 全面 Review)

> 本文档是一次多 agent 代码审查(10 个探索 agent + 逐条对抗验证)的产出。30 条疑似问题中 15 条被代码级证据推翻,以下 13 个任务对应 15 条**已确认**的问题(其中 3 条合并为任务 9)。每条都经过独立验证员重走完整调用链确认。
>
> **执行者注意**:文中行号是 2026-07-08 时的快照,可能漂移。**始终以"代码锚点"中引用的代码片段为准**,用 grep 定位后再改。

## 全局约定

- 代码根目录:`android-app/app/src/main/java/com/opencode/android/`(下文路径均相对于此)
- 单元测试:`android-app/app/src/test/java/com/opencode/android/`
- 编译检查:`cd android-app && ./gradlew :app:compileDebugKotlin`
- 跑单测:`cd android-app && ./gradlew :app:testDebugUnitTest`
- 提交规范:沿用仓库现有风格,`fix(scope): message` / `refactor(scope): message` / `test(scope): message`,**每个任务一个独立 commit**,按下文顺序执行
- 在新分支 `fix/chain-review-2026-07-08` 上工作
- 只改任务范围内的代码,不顺手重构无关代码;新增用户可见文案时,同时更新 `res/values/strings.xml` 及仓库中已存在的其他语言 values 目录
- 每完成一个任务:编译 + 相关单测通过后再 commit,然后进行下一个

---

## P1 — 核心链路断裂(必须修)

### 任务 1:健康 runtime 被"收养"时,新 provider 配置被静默丢弃

**文件**:`runtime/RuntimeProcessManager.kt`、`runtime/RuntimeConfigWriter.kt`(只读参考)、新增 `runtime/RuntimeConfigFingerprint.kt`

**代码锚点**(`RuntimeProcessManager.kt`,约 68-87 行):

```kotlin
if (process?.isAlive == true && runningPort == port && runningWorkspace == workspace.absolutePath) {
    if (tryAdoptHealthyRuntime(port, serverPassword, workspace, resolved)) {
        return@runCatching
    }
    ...
if (tryAdoptHealthyRuntime(port, serverPassword, workspace, resolved)) {
    return@runCatching
}
...
RuntimeConfigWriter.write(context.filesDir, providerConfig).getOrThrow()
```

以及(约 388-400 行):

```kotlin
private fun tryAdoptHealthyRuntime(
    port: Int,
    serverPassword: String,
    workspace: File,
    resolved: ResolvedWorkspace,
): Boolean {
    if (!isHealthy(port, serverPassword) || !isRuntimeOwnedByUs(port)) return false
    if (RuntimeWorkspaceState.read(context) != workspace.absolutePath) return false
    ...
```

**问题**:`tryAdoptHealthyRuntime()` 只校验端口健康、进程归属、workspace 路径,从不比对 provider 配置。已验证的确定性触发链:Settings 切 provider 时先写 prefs 再发 ACTION_RESTART,但 `RuntimeCompanionClient.send()` 在 Android 13+ 通知权限未授予时 `require` 抛出,restart 从未送达 → 旧 runtime 存活 → 之后任何 ACTION_START 路径(SessionsScreen `restart=false`、SetupScreen)成功收养旧进程,跳过 `RuntimeConfigWriter.write()`。结果:UI/prefs 显示新 provider 已生效,runtime 实际仍用旧配置。

**修复方案**:
1. 新建 `runtime/RuntimeConfigFingerprint.kt`(object,参考 `RuntimeWorkspaceState` 的原子写模式:tmp + rename,synchronized):
   - `fun compute(config: RuntimeProviderConfig, providerApiKey: String): String` — 把以下字段拼成规范化字符串后取 SHA-256 hex:`enabled`、生效 baseUrl(`activeBaseUrl.ifBlank { baseUrl }`)、`codingBaseUrl`、`modelIds`、`hasApiKey`、每个 mcpServer 的 `name`/`url`/`token` 的 SHA-256(**不落盘明文 token**)、`plugins`、`defaultPlugins`,以及 `providerApiKey` 的 SHA-256(不落盘明文)
   - `write(filesDir, fingerprint)` / `read(filesDir): String?` / `clear(filesDir)`,存 `runtime-config-fingerprint.txt`
2. `start()` 中成功 spawn 新进程的路径(现有 `RuntimeWorkspaceState.write(context, workspace.absolutePath)` 那一行旁边)写入指纹
3. `tryAdoptHealthyRuntime()` 增加一个校验:计算当前请求的指纹,与 `RuntimeConfigFingerprint.read()` 比对,**不一致或文件缺失 → return false**(缺失视为不匹配:代价只是升级后多一次干净重启,换来强一致)。需要把 `providerConfig` 与 `providerApiKey` 传进该函数(改签名,两处调用点同步改)
4. `stopProcessBlocking()`/清理路径**不要**清指纹文件(它描述的是"最后一次以什么配置启动",收养判断只做比对)
5. 不用改 adoption 失败后的 fallback:紧随其后的 `evictMismatchedRuntimeOnPort` → `evictForeignRuntimeOnPort` → `stopBlocking` → `killStaleRuntimeProcesses(SIGKILL)` → `RuntimeConfigWriter.write` → spawn 已验证是安全闭环

**验证**:新增 `runtime/RuntimeConfigFingerprintTest.kt`(JVM 测试,参考 `RuntimeWorkspaceStateIOTest` 用临时目录):相同配置指纹稳定;任一字段(modelIds、baseUrl、mcp token、apiKey、enabled)变化 → 指纹变化;read/write 往返一致;缺失文件 read 返回 null。

**Commit**:`fix(runtime): compare config fingerprint before adopting a healthy runtime`

---

### 任务 2:sendPrompt 失败在已有 SSE 输出时被完全吞掉(两处)

**文件**:`ui/screen/ChatScreen.kt`

**代码锚点**(两处完全相同的模式,约 613-619 行和约 1694-1701 行):

```kotlin
.onFailure {
    if (sse.isTextEmpty() && chatState.onSendFailure()) {
        errorMsg = (it.message ?: "Unknown error").take(120)
        isSending = false
        resetStreamBuffers()
    }
}
```

**问题**:SSE 是独立于 POST 的常驻流,delta 常在 POST 失败前到达,此时 `sse.isTextEmpty()` 为 false,`&&` 短路 → 错误不显示、`isSending` 不复位。20 秒 watchdog 兜底时因 `sse.isEmpty()` 为 false 走 `onCompleted()` 分支——**失败被当作正常完成呈现,零错误提示**。注意:local bundled 模式下模糊的流关闭已被转成 `AcceptedAsync`(不会进 onFailure),所以进入 `.onFailure` 的都是真失败(非 2xx、blank-200、解析错误、远端网络错误),无条件报错是安全的。

**修复方案**:两处都改为——失败时**无条件**报错并复位;`onSendFailure()` 的返回值只用来决定占位消息的处置:

```kotlin
.onFailure {
    errorMsg = (it.message ?: "Unknown error").take(120)
    isSending = false
    if (!chatState.onSendFailure()) {
        // 占位消息已有可见内容:标记为 Failed 而不是静默保留
        chatState.onAbort()
    }
    resetStreamBuffers()
}
```

`ChatStateHolder` 语义(已核实,无需改动):`onSendFailure()` 在占位消息无可见内容时移除它并返回 true;有内容时返回 false。`onAbort()` 对有内容的消息标记 `MessagePhase.Failed` 并 `clearActive()`。若失败后 SSE 仍陆续送达该会话的内容,现有的 `onServerMessages` 合并逻辑会在下次同步时纠正状态——可接受。

**验证**:`ui/screen/chat/ChatStateHolderTest.kt` 已有,补一条:构造"占位消息已有部分内容 + onSendFailure 返回 false + 随后 onAbort"的序列,断言消息最终为 Failed 且 active 状态清空。跑 `./gradlew :app:testDebugUnitTest --tests '*ChatStateHolder*'`。

**Commit**:`fix(chat): surface sendPrompt failures even when partial SSE output exists`

---

### 任务 3:SAF 下行同步 copyFile 对 null 输入流静默跳过

**文件**:`workspace/SafTreeSync.kt`

**代码锚点**(`copyFile()` 内,约 129 行):

```kotlin
context.contentResolver.openInputStream(source.uri)?.use { input ->
```

对照同文件上行路径(约 200-204 行)对 null 流显式抛 `IOException` —— 上下行契约不对称。

**问题**:`openInputStream` 返回 null(provider 崩溃、瞬时故障)时整个 use 块被跳过,不抛不记,函数正常返回。`syncDown` 只在 runtime 启动时执行一次,之后只有上行方向的 FileObserver,**漏掉的文件在整个 runtime 会话内保持缺失/陈旧**,只能靠重启恢复。

**修复方案**:
1. `copyFile()` 中对 null 流显式抛异常,对齐上行契约:
   ```kotlin
   val input = context.contentResolver.openInputStream(source.uri)
       ?: throw java.io.IOException("cannot open input stream for ${source.uri}")
   input.use { ... }
   ```
2. 在 `copyChildren()` 的**逐子项循环**里加 per-item try/catch(镜像 `uploadChildren` 约 148-161 行的模式):`Log.w(TAG, "Failed to sync down $name; continuing with siblings", e)` 后继续兄弟节点——单个坏文件不能中止整棵树的同步。注意同文件约 86 行还有一处 `openInputStream(doc.uri)?.use` 相同模式,一并处理。

**验证**:`SafTreeSyncTest.kt` 已有,看其现有 mock 手法;若能模拟 null 流则补一条"单文件失败不中止兄弟节点"的测试,否则至少保证现有测试全绿。

**Commit**:`fix(workspace): fail loudly and continue on per-file SAF sync-down errors`

---

### 任务 4:isSending 单布尔无发送标识,SSE idle 事件可提前终止另一次进行中的发送

**文件**:`ui/screen/ChatScreen.kt`

**代码锚点**:
- `sendQuestionAnswer()` 约 562 行 `isSending = true`,577 行起 `scope.launch { ... }` 发起第二次并发 send
- SSE `session.status` 处理约 862 行 `isSending = false`(仅按 sessionId 匹配,不区分属于哪次发送)
- 轮询兜底 `LaunchedEffect(sessionId, isSending)` 约 876 行,916 行 `isSending = false`
- 问题卡片 `onQuestionClick`(ChatScreen 约 1183 行 → `ChatComponents.kt` 的 `QuestionRequestCard`)没有 `!isSending` 门禁——**这是设计使然,不要加门禁**:agent 提问时用户必须在原 turn 活跃期间作答

**问题**:答题触发第二次 send 后,第一次 send(或重连后重放)的 `session.status: idle` 事件把 `isSending` 清掉,轮询 LaunchedEffect 被撤,而第二次 send 仍在进行。表现为输入框提前变可用、500ms 结构化消息轮询中断(SSE 流本身不受影响,部分自愈)。

**修复方案**(最小改动,不引入复杂的 turn id 协议):
1. 加一个 `var inFlightSends by remember { mutableIntStateOf(0) }`(或普通 Int state)
2. 每个发起 `api.sendPrompt` 的协程:发起前 `inFlightSends++`,其 onSuccess/onFailure 的**最终分支**里 `inFlightSends--`(用 try/finally 保证配平;注意 `AcceptedAsync` 分支——POST 已返回但逻辑上仍在进行,此时也应递减,因为后续由 SSE/轮询驱动)
3. SSE `session.status` idle 处理(约 862 行)和轮询超时处理(约 916 行)中,**仅当 `inFlightSends == 0` 时**才执行 `isSending = false` 及其伴随的 onCompleted/sync 调用;否则忽略该事件(可 log)
4. 任务 2 改过的 onFailure 分支里 `isSending = false` 保持无条件(那是该次 send 自己的失败)

**验证**:逻辑集中在 Composable 内不易单测;保证编译 + 现有 `ChatScreenModelSelectionTest`、`SseRetryPolicyTest`、`ChatStateHolderTest` 全绿。人工场景(写进 commit message 供后续手测):发送中答题 → 输入框不应在第二次回答完成前变可用。

**Commit**:`fix(chat): don't let a stale session-idle event end an in-flight send`

---

## P2 — 确认属实,影响有界

### 任务 5:SAF 目录选择后权限持久化失败无任何反馈

**文件**:`ui/component/SafFolderPicker.kt`、调用点 `ui/screen/SetupScreen.kt`(约 76-79 行)、`ui/screen/SettingsScreen.kt`(约 129 行)

**代码锚点**(`SafFolderPicker.kt` 约 27 行):

```kotlin
if (permission.isFailure) return@rememberLauncherForActivityResult
```

**问题**:`takePersistableUriPermission` 真实可失败(SecurityException;持久化 URI 配额上限 128、OEM provider 怪癖),失败时静默 return,用户视角"点了没反应"。

**修复方案**:给 `rememberSafFolderPicker` 加参数 `onError: (Throwable) -> Unit = {}`,failure 分支调用 `onError(permission.exceptionOrNull()!!)` 并 `Log.w`。两个调用点接上各自已有的错误展示机制(snackbar/错误文案 state),文案新增 string resource(如 `error_folder_permission_failed`),同步所有语言 values 目录。

**Commit**:`fix(ui): surface SAF folder permission failures to the user`

### 任务 6:onDestroy 清理线程 fire-and-forget,OEM 强杀场景下清理可能被截断

**文件**:`service/OpenCodeService.kt`

**代码锚点**(约 125-129 行):

```kotlin
private fun runLifecycleCleanup(name: String, cleanup: () -> Unit) {
    thread(start = true, isDaemon = true, name = "opencode-service-cleanup-$name") {
```

**问题与背景**:git 历史(commit bedbf0d)表明 fire-and-forget 是为规避主线程 ANR 的有意取舍;in-app ACTION_STOP 路径同步且安全;下次启动 RuntimePortGuard 会自愈孤儿进程。剩余风险:OEM(ColorOS/MIUI,类注释自己点名)直接触发 onDestroy 时,清理线程(SAF flush 5s + 进程组终止,最长约 8s)可能被进程回收截断。

**修复方案**:保留后台线程,但让 `runLifecycleCleanup` 返回创建的 `Thread`,在 `onDestroy()`/`onTaskRemoved()` 中对其 `join(4_000)`(留在 ANR 预算内)。两头兼顾:主线程最多阻塞 4s,清理有真实完成机会。

**Commit**:`fix(service): give lifecycle cleanup a bounded join before teardown`

### 任务 7:MCP token 无法原位清除

**文件**:`ui/screen/SettingsScreen.kt`(约 424-428、436 行)、`ui/screen/settings/SettingsComponents.kt`(`McpServerEditor`,约 475-529 行)

**代码锚点**(`SettingsScreen.kt`):

```kotlin
val hasToken = if (row.token.isNotBlank()) {
    prefs.setMcpToken(name, row.token)
    ...
} else {
    row.hasSavedToken
}
```

**问题**:留空即保留是 placeholder 明说的语义(`mcp_token_saved`),但要清除一个已保存的 token 只能删整行再重建。属 UX 缺口。

**修复方案**:`McpRowDraft` 加 `clearToken: Boolean = false` 字段;`McpServerEditor` 在 `hasSavedToken && token.isBlank()` 时于 token 输入框尾部显示一个清除图标按钮,点击置 `clearToken = true` 并把 placeholder 换成"将清除"文案(新 string resource);`applyMcpAndPlugins` 中 `clearToken == true` 时调用 `prefs.setMcpToken(name, null)` 且 `hasToken = false`。

**Commit**:`feat(settings): allow clearing a saved MCP token in place`

### 任务 8:provider 禁用时 `delete()` 返回值被忽略,陈旧配置可能继续喂给 runtime

**文件**:`runtime/RuntimeConfigWriter.kt`

**代码锚点**(约 45-48 行):

```kotlin
if (!config.enabled) {
    if (output.exists()) output.delete()
    return@runCatching output
}
```

**修复方案**(最小、不破坏"delete 成功则文件不存在"的现有语义):

```kotlin
if (!config.enabled) {
    if (output.exists() && !output.delete()) {
        // 兜底:unlink 失败时清空内容,确保旧 provider 块不可能存活
        output.writeText("{}")
    }
    return@runCatching output
}
```

**验证**:`RuntimeConfigWriterB2Test` 等现有测试全绿;补一条"disabled + 文件存在"路径的测试(正常环境 delete 会成功,重点是回归保护)。

**Commit**:`fix(runtime): guarantee stale config cannot survive a failed delete on disable`

### 任务 9:系统性丢弃 Result 失败(5 处,合并处理)

**文件**:`ui/screen/SettingsScreen.kt`、`ui/screen/ChatScreen.kt`

**代码锚点**:
- `SettingsScreen.kt` 约 568-573 行:`api.fetchConfiguredProviders().onSuccess { ... }`、`api.fetchAgents().onSuccess { ... }`、`api.health().onSuccess { ... }` 三连,均无 `.onFailure`
- `ChatScreen.kt` 约 745 行:`api.fetchConfiguredProviders().onSuccess { providers = it }`,无 `.onFailure`
- `ChatScreen.kt` 约 777 行:`api.fetchSkills().onSuccess { skills = it }`,无 `.onFailure`

**问题**:瞬时网络失败时,Settings 显示"No configured providers"(与真实空态无法区分)、Chat 的模型选择器整个不渲染,且整个会话不重试、零提示。同文件的 `loadWorkspaces()`/`checkActiveHealth()`/`getMessages` 都有失败处理,属漏写。

**修复方案**(按影响分级,不过度设计):
- `ChatScreen.kt:745`(providers):加 `.onFailure { errorMsg = (it.message ?: "").take(120) }`,与同一 LaunchedEffect 里 `getMessages` 的模式一致
- `ChatScreen.kt:777`(skills):自动补全属软功能,加 `.onFailure { Log.w("ChatScreen", "fetchSkills failed", it) }` 即可,不打扰用户
- `SettingsScreen.kt:568-573`:加一个 `var settingsLoadError by remember { mutableStateOf<String?>(null) }`,LaunchedEffect 开头置 null,三个调用各自 `.onFailure { settingsLoadError = it.message ?: "load failed" }`;在 providers/agents 区块附近用现有错误文案样式渲染该错误(参考同文件 `workspaceError` 的展示方式)

**Commit**:`fix(ui): stop dropping fetch failures in ChatScreen and SettingsScreen`

---

## P3 — 可观测性与清理

### 任务 10:日志线程启动晚于可抛异常的状态写入,失败时进程 stdout 无人读

**文件**:`runtime/RuntimeProcessManager.kt`

**代码锚点**(约 125-133 行):

```kotlin
val proc = pb.start()
process = proc
processGroupId = command.pidFile?.let { readPidFile(it) }
runningPort = port
runningWorkspace = workspace.absolutePath
RuntimeWorkspaceState.write(context, workspace.absolutePath)
bindSafBridgeObserver(resolved)
readOutput(proc)
waitUntilHealthy(proc, port, serverPassword)
```

**修复方案**:把 `readOutput(proc)` 上移到 `process = proc` 之后立即执行(`RuntimeWorkspaceState.write` 是真实可抛的:tmp+rename 失败即 IOException;它一抛,日志线程就永远不会启动,进程被杀前 stdout 丢失)。注意任务 1 会在同一区域加指纹写入,先做任务 1,本任务在其结果之上调整顺序。

**Commit**:`fix(runtime): start draining process output before fallible state writes`

### 任务 11:上行同步目录创建失败静默跳过整棵子树

**文件**:`workspace/SafTreeSync.kt`

**代码锚点**(约 150 行):

```kotlin
val remoteChild = remoteDir.findFile(name) ?: remoteDir.createDirectory(name) ?: return@forEach
```

**问题**:`?: return@forEach` 是正常控制流,不经过下方 catch 的 `Log.w`,子树被零日志跳过。下次同步自愈,纯可观测性缺口。

**修复方案**:拆开写,失败分支 `Log.w(TAG, "Failed to create remote dir $name; skipping subtree")` 后再 `return@forEach`。

**Commit**:`fix(workspace): log remote directory creation failures during sync-up`

### 任务 12:syncDown 的权限异常与超时被混为同一句警告

**文件**:`runtime/RuntimeProcessManager.kt`

**代码锚点**(约 52-60 行,`start()` 内):

```kotlin
try {
    SafBridgeSync.syncDown(context, resolved.treeUri!!, workspace, timeoutMillis = 10_000L)
} catch (e: Exception) {
    Log.w(..., "Initial SAF sync-down did not finish within 10s, starting runtime with partial bridge", e)
}
```

**修复方案**:catch 内区分异常类型:cause 链中含 `SecurityException` 时用独立日志文案(如 "SAF permission lost during initial sync-down")记 warning;其余保持现有超时文案。不改变 catch-and-continue 的整体行为(那是有意的启动韧性设计)。

**Commit**:`fix(runtime): distinguish permission loss from timeout in initial SAF sync`

### 任务 13:删除不可达的死代码 ProcessManager / LocalOpenCodeConfigWriter

**文件**:`service/ProcessManager.kt`、`service/LocalOpenCodeConfigWriter.kt` 及其直接测试

**已验证的事实**:`OpenCodeService` 实例化的是 `RuntimeProcessManager`;全仓库对 `ProcessManager` 类无任何构造调用;`LocalOpenCodeConfigWriter.write()` 唯一引用来自已 `@Deprecated` 的 `ProcessManager`。整套是被 `RuntimeProcessManager`/`RuntimeConfigWriter` 取代的平行旧层,留着是未来断链陷阱。

**修复方案**:
1. **执行前必须自行重新验证**:`grep -rn "ProcessManager\|LocalOpenCodeConfigWriter" android-app/app/src/main android-app/app/src/test`,确认 main 源码中除自身与 `RuntimeProcessManager` 外无其他引用
2. 删除 `service/ProcessManager.kt`、`service/LocalOpenCodeConfigWriter.kt`,以及只测它们的 `service/ProcessManagerRuntimeEnvTest.kt`、`service/LocalOpenCodeConfigWriterTest.kt`
3. **不要动** `service/OpenCodeNativeConfigSync.kt` 和 `service/OpenCodeService.kt`——前者不在本 finding 范围内,未验证其死活
4. 编译 + 全量单测确认无破坏

**Commit**:`refactor(service): remove dead ProcessManager and LocalOpenCodeConfigWriter`

---

## 完工验收

1. `cd android-app && ./gradlew :app:compileDebugKotlin && ./gradlew :app:testDebugUnitTest` 全绿
2. 13 个任务 = 13 个 commit,按序、可独立 revert
3. 输出一份简报:每个任务改了哪些文件、新增/修改了哪些测试、有无偏离本计划之处(偏离必须写明原因)
