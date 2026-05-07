# SFull.java 详细代码分析

---

## 1. 静态常量与组件初始化（第 76-92 行）

```java
private static final Path TEAM_DIR = Path.of(WORKDIR, ".team");
private static final Path INBOX_DIR = TEAM_DIR.resolve("inbox");
private static final Path TASKS_DIR = Path.of(WORKDIR, ".tasks");
private static final String TRANSCRIPT_DIR = WORKDIR + File.separator + ".transcripts";
private static final int THRESHOLD = 50000;   // 自动压缩的 token 阈值
private static final int KEEP_RECENT = 3;     // 微压缩保留最近 3 个工具结果
```

**关键点**：`THRESHOLD = 50000` 约等于 20 万字符（50000×4），这是触发自动压缩的阈值。`KEEP_RECENT = 3` 保证最近 3 个工具结果不会被微压缩替换，确保 LLM 能看到最新的工具输出上下文。

---

## 2. 工具分发机制（第 99-127 行）

```java
TOOL_HANDLERS.put("bash", new TeammateToolWrapper<>(
    EnhancedBashExecutor::runBash,      // Function<T, String> 实际执行逻辑
    EnhancedBashExecutor.BashCommand.class,  // 输入类型（record）
    TEAM                                 // 队友管理器，用于注入 sender 信息
));
```

**TeammateToolWrapper 的作用**：包装普通工具函数，使得在队友（teammate）线程中调用工具时，能自动注入 `sender` 参数。这样工具内部可以区分是"lead"还是某个队友在调用。

**全部 22 个工具分 6 类**：

| 类别 | 工具 | 说明 |
|------|------|------|
| 文件 | bash, readFile, writeFile, editFile | 基础 I/O |
| 任务 | taskCreate, taskUpdate, taskList, taskGet, claimTask | 持久化任务看板 |
| 团队 | spawnTeammate, listTeammates, sendMessage, readInbox, broadcast | 队友协作 |
| 生命周期 | shutdownRequest, shutdownResponse, planApproval | 关停与计划审批 |
| 上下文 | compact, todo, loadSkill | 压缩/提醒/技能 |
| 后台 | backgroundRun, checkBackground | 异步执行 |

---

## 3. 工具 Schema 定义（第 131-447 行）

以 `taskUpdate` 为例，说明 Schema 怎么写：

```java
TOOLS.add(ToolUnion.ofTool(
    Tool.builder().name("taskUpdate").description("Update a task's status or dependencies.")
        .inputSchema(
            Tool.InputSchema.builder().type(JsonValue.from("object"))
                .properties(
                    Tool.InputSchema.Properties.builder()
                        .putAdditionalProperty("taskId", JsonValue.from(Map.of("type", "integer")))
                        .putAdditionalProperty("status", JsonValue.from(Map.of("type", "string",
                                "enum", List.of("pending", "in_progress", "completed"))))
                        .putAdditionalProperty("addBlockedBy", JsonValue.from(Map.of("type", "array", "items", Map.of("type", "integer"))))
                        .putAdditionalProperty("addBlocks", JsonValue.from(Map.of("type", "array", "items", Map.of("type", "integer"))))
                        .build()
                )
                .required(List.of("task_id"))  // 注意：这里写的 "task_id"，但属性名是 "taskId"，有 bug
                .build()
        ).build()
));
```

**问题**：`required` 里写的是 `"task_id"`，但 `properties` 里定义的是 `"taskId"`，命名不一致，LLM 可能会用下划线形式导致反序列化失败。

**sendMessage 重复注册**（第 350-365 行和第 384-399 行）：

```java
// 第一次注册（第 350 行）
TOOLS.add(ToolUnion.ofTool(
    Tool.builder().name("sendMessage")...
));
// 第二次注册（第 384 行）—— 完全相同的定义，重复了
TOOLS.add(ToolUnion.ofTool(
    Tool.builder().name("sendMessage")...
));
```

这会导致 TOOLS 列表中有两个同名工具，Anthropic API 可能会报错或行为不确定。

---

## 4. 系统提示（第 450-456 行）

```java
private static final String SYSTEM = String.format("""
    You are a coding agent at {WORKDIR}. Use tools to solve tasks.
    Prefer task_create/task_update/task_list for multi-step work. Use TodoWrite for short checklists.
    Use task for subagent delegation. Use load_skill for specialized knowledge.
    Skills: %s
    """, SKILLS.getDescriptions());
```

**两层技能注入**：系统提示只包含技能的**元数据**（名称 + 简短描述），完整内容在 LLM 调用 `loadSkill` 时才加载。这节省了大量 token。

**注意**：`{WORKDIR}` 没有被 `String.format` 替换，因为用了单花括号而不是 `%s`。实际运行时系统提示里会包含字面量 `{WORKDIR}`。

---

## 5. agentLoop 主循环（第 458-596 行）—— 最核心的部分

### 5.1 队友等待逻辑（第 469-478 行）

```java
if (isWaitingMemberWorkingStop) {
    IO.println(">>>>>>>>>>>>>>>>等待子agent结束");
    TimeUnit.SECONDS.sleep(1);
    isWaitingMemberWorkingStop = TEAM.listAllMembers().stream()
        .anyMatch(m -> !m.getStatus().equals("idle") && !m.getStatus().equals("shutdown"));
    continue;  // 跳过 LLM 调用，直接回到循环顶部
}
```

**工作原理**：当 LLM 说完话（`stop_reason != tool_use`）但队友还在忙时，不返回结果，而是进入等待模式——每秒轮询一次队友状态，直到所有队友都进入 `idle` 或 `shutdown`。

### 5.2 Todo Nag 提醒（第 479-488 行）

```java
if (roundsSinceTodo > 3 && !messages.isEmpty()) {
    var last = messages.getLast();
    if (last.role().equals(MessageParam.Role.USER) && last.content().isBlockParams()) {
        var list = new ArrayList<>(last.content().asBlockParams());
        list.add(ContentBlockParam.ofText(
            TextBlockParam.builder().text("<reminder>Update your todos.</reminder>").build()));
        // 替换最后一条用户消息，追加提醒
        var newLast = MessageParam.builder()
            .role(last.role())
            .content(MessageParam.Content.ofBlockParams(list)).build();
        messages.set(messages.size() - 1, newLast);
    }
}
```

**设计意图**：如果 LLM 连续 3 轮以上没有使用 todo 工具，就在用户消息末尾追加提醒，促使 LLM 更新进度。这是"nag"模式——不是强制的，只是提示。

### 5.3 后台通知收集（第 489-503 行）

```java
List<BackgroundManager.Notification> notifications = BG.drainNotifications();
StringBuilder sb = new StringBuilder();
for (BackgroundManager.Notification notification : notifications) {
    sb.append("\n").append("[bg:").append(notification.taskId()).append("] ")
        .append(notification.status()).append(": ")
        .append(notification.result());
}
if (!sb.isEmpty()) {
    messages.add(MessageParam.builder().role(MessageParam.Role.USER)
        .content(String.format("<background-results>\n%s\n</background-results>", sb)).build());
    messages.add(MessageParam.builder().role(MessageParam.Role.ASSISTANT)
        .content("Noted background results.").build());
}
```

**关键设计**：用 XML 标签 `<background-results>` 包裹通知，让 LLM 明确知道这是后台任务的结果，而不是用户输入。同时追加一条 assistant 消息 "Noted"，避免 LLM 重复确认。

### 5.4 收件箱轮询与等待（第 504-525 行）

```java
var inbox = BUS.readInbox(new MessageBus.ReadInboxCommand("lead"));

if (null != inbox && !inbox.isEmpty()) {
    // 有消息：注入到对话中
    messages.addLast(MessageParam.builder().role(MessageParam.Role.USER)
        .content("<inbox>" + OBJECT_MAPPER.writeValueAsString(inbox) + "</inbox>").build());
    messages.addLast(MessageParam.builder().role(MessageParam.Role.ASSISTANT)
        .content("Noted inbox messages.").build());
    waitResponse = false;
    waitResponseCnt = 0;
} else if (waitResponse) {
    // 无消息但正在等待：每秒轮询，最多 60 秒
    TimeUnit.SECONDS.sleep(1);
    if ((waitResponseCnt++) > 60) break;
    continue;
}
```

**状态机**：`waitResponse` 标记是"刚发了消息给队友，需要等回信"。有新消息时重置计数器；无消息且超过 60 秒则退出循环（认为超时）。

### 5.5 LLM 调用与响应处理（第 527-595 行）

```java
var response = CLIENT.messages().create(paramsBuilder.build());
addAssistants(messages, response);

// 判断是否还有工具要调用
if (!response.stopReason().orElse(StopReason.END_TURN).equals(StopReason.TOOL_USE)) {
    // LLM 说完话了——但先检查队友是否还在忙
    isWaitingMemberWorkingStop = TEAM.listAllMembers().stream()
        .anyMatch(m -> !m.getStatus().equals("idle") && !m.getStatus().equals("shutdown"));
    if (isWaitingMemberWorkingStop) {
        messages.add(MessageParam.builder().role(MessageParam.Role.USER)
            .content("Please wait for all teammate finished, then give the final result").build());
        continue;  // 回到循环顶部，进入队友等待模式
    }
    return;  // 真正结束
}
```

**工具执行循环**（第 547-583 行）：

```java
for (ContentBlock contentBlock : response.content()) {
    if (contentBlock.isToolUse()) {
        var toolUseBlock = contentBlock.toolUse().orElseThrow();
        var handler = TOOL_HANDLERS.get(toolUseBlock.name());
        var output = "";
        if (null == handler) {
            output = "Unknown tool: " + toolUseBlock.name();
        } else {
            output = handler.executeCommand("lead", toolUseBlock._input());
            // "lead" 表示是主管在调用，不是队友
        }
        results.add(ContentBlockParam.ofToolResult(
            ToolResultBlockParam.builder()
                .toolUseId(toolUseBlock.id())
                .content(output)
                .build()
        ));
        // 特定工具触发等待模式
        if (toolUseBlock.name().equals("broadcast") ||
            toolUseBlock.name().equals("sendMessage") || ...) {
            waitResponse = true;
        }
    }
}
```

**重要**：一次 LLM 响应可能包含多个工具调用（并行 tool use），这里逐个执行并收集结果。调用 `sendMessage`、`broadcast` 等通信工具后，设置 `waitResponse = true`，下一轮循环会等待队友回信。

---

## 6. 微压缩 microCompact（第 610-664 行）

```java
private static List<MessageParam> microCompact(List<MessageParam> messages) {
    // 第一步：收集所有 tool_result 的位置
    var toolResults = new ArrayList<ToolResult>();
    for (int i = 0; i < messages.size(); i++) {
        var msg = messages.get(i);
        if (msg.role().equals(MessageParam.Role.USER) && msg.content().isBlockParams()) {
            var contentBlockParams = msg.content().asBlockParams();
            for (int j = 0; j < contentBlockParams.size(); j++) {
                var part = contentBlockParams.get(j);
                if (part.isToolResult()) {
                    toolResults.add(new ToolResult(i, j, part));
                }
            }
        }
    }
    if (toolResults.size() <= KEEP_RECENT) return messages;

    // 第二步：建立 tool_use_id → 工具名 的映射
    var toolNameMap = new HashMap<String, String>();
    for (MessageParam msg : messages) {
        if (msg.role().equals(MessageParam.Role.ASSISTANT) && msg.content().isBlockParams()) {
            for (ContentBlockParam block : msg.content().asBlockParams()) {
                if (block.isToolUse()) {
                    toolNameMap.put(block.asToolUse().id(), block.asToolUse().name());
                }
            }
        }
    }

    // 第三步：替换旧的 tool_result（保留最后 KEEP_RECENT 个）
    var toClear = toolResults.subList(0, toolResults.size() - KEEP_RECENT);
    for (ToolResult toolResult : toClear) {
        var result = toolResult.part();
        if (result.isText() && result.asText().text().length() > 100) {
            // 只压缩超过 100 字符的结果，小结果不值得压缩
            var toolId = result.asToolResult().toolUseId();
            var toolName = toolNameMap.getOrDefault(toolId, "unknown");
            var newBlockParam = blockParams.get(i).asToolResult().toBuilder()
                .content("[Previous: used " + toolName + "]").build();
            // 用占位符替换，保留了工具名信息，LLM 能回忆起之前做过什么
        }
    }
}
```

**三层保护**：
- 只替换 `tool_result`（不影响用户消息和 LLM 回复）
- 只替换超过 100 字符的结果（小结果保留原样）
- 保留最近 3 个结果（确保最新上下文完整）

---

## 7. 自动压缩 autoCompact（第 670-713 行）

```java
private static List<MessageParam> autoCompact(List<MessageParam> messages) {
    // 第一步：保存完整 transcript 到磁盘（可追溯）
    var transcriptPath = TRANSCRIPT_DIR + File.separator +
        "transcript_" + (System.currentTimeMillis() / 1000) + ".jsonl";
    try (var writer = new FileWriter(transcriptPath)) {
        for (var msg : messages) {
            writer.write(mapper.writeValueAsString(msg) + "\n");
        }
    }

    // 第二步：让 LLM 生成摘要（截断到 80000 字符避免超限）
    var conversationText = mapper.writeValueAsString(messages);
    conversationText = conversationText.substring(0, Math.min(conversationText.length(), 80000));
    var response = CLIENT.messages().create(MessageCreateParams.builder()
        .model(MODEL)
        .messages(List.of(MessageParam.builder().role(MessageParam.Role.USER)
            .content("Summarize this conversation for continuity. Include: " +
                "1) What was accomplished, 2) Current state, 3) Key decisions made. " +
                "Be concise but preserve critical details.\n\n" + conversationText)
            .build()))
        .maxTokens(2000).build());

    // 第三步：用摘要替换全部消息
    var summary = response.content().getFirst().asText().text();
    List<MessageParam> result = new ArrayList<>(2);
    result.add(MessageParam.builder().role(MessageParam.Role.USER)
        .content("[Conversation compressed. Transcript:" + transcriptPath + "]\n\n" + summary).build());
    result.add(MessageParam.builder().role(MessageParam.Role.ASSISTANT)
        .content("Understood. I have the context from the summary. Continuing.").build());
    return result;  // 只剩 2 条消息！
}
```

**设计精髓**：
- **先存后压**：transcript 保存了完整对话历史，即使摘要丢失信息也可以回溯
- **80000 字符截断**：防止摘要请求本身超出模型上下文窗口
- **替换为 2 条消息**：压缩后对话只占极少 token，相当于"重启"对话但保留了关键上下文

---

## 8. REPL 主循环（第 716-757 行）

```java
public static void main(String[] ignoredArgs) {
    List<MessageParam> history = new ArrayList<>();
    while (true) {
        var query = IO.readln("\033[36mfull >> \033[0m").strip();

        // 斜杠命令：直接执行，不走 LLM
        if (query.equalsIgnoreCase("/team"))  { IO.println(TEAM.listAll()); continue; }
        if (query.equalsIgnoreCase("/inbox")) { IO.println(BUS.readInbox(...)); continue; }
        if (query.equalsIgnoreCase("/tasks")) { IO.println(TASKS.listAll()); continue; }
        if (query.equalsIgnoreCase("/compact")) { history = autoCompact(history); }

        // 普通输入：进入 agentLoop
        history.add(MessageParam.builder().role(MessageParam.Role.USER).content(query).build());
        agentLoop(history);

        // 打印最后一轮 assistant 的文本输出
        var responseContent = history.getLast().content();
        responseContent.blockParams().stream()
            .flatMap(Collection::stream)
            .filter(ContentBlockParam::isText)
            .forEach(block -> IO.println(block.text().orElseThrow().text().trim()));
    }
}
```

**输出提取**（第 752-755 行）：agentLoop 结束后，从最后一条 assistant 消息中提取所有文本块打印。这里用 `flatMap(Collection::stream)` 是因为 `blockParams()` 返回的是 `Optional<List<ContentBlockParam>>`，需要展开。

---

## 总结：SFull 的核心设计模式

| 模式 | 实现 | 效果 |
|------|------|------|
| **分层压缩** | micro + auto + manual | token 使用量可控，对话不会因过长而失败 |
| **异步通信** | inbox + waitResponse 轮询 | lead 和队友之间解耦，无需同步阻塞 |
| **工具即函数** | ToolWrapper + record 类型 | 类型安全的工具分发，一行代码注册一个工具 |
| **状态机循环** | isWaitingMemberWorkingStop + waitResponse | 一个 while 循环处理了 LLM 调用、工具执行、队友等待、消息轮询四种状态 |
| **transcript 保存** | 压缩前先存盘 | 可审计、可回溯、可调试 |
