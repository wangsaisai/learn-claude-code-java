# learn-claude-code-java

[learn-claude-code](https://github.com/shareAI-lab/learn-claude-code) 的 Java 实现版本。通过 12 个渐进式课程，从零构建一个 Claude 驱动的 AI 编程智能体。每个课程（S01-S12）是一个独立的 CLI REPL，演示一种 Agent 架构模式，最终在 `SFull` 中组合所有功能。

## 快速开始

```bash
# 1. 配置环境变量
cp env.properties.example src/main/resources/env.properties
# 编辑 env.properties，填入 ANTHROPIC_API_KEY 和 MODEL_ID

# 2. 编译
mvn compile

# 3. 运行任意课程
mvn exec:java -Dexec.mainClass="com.bamboo.agents.S01AgentLoop"
```

需要 Java 21+。

## 课程总览

### S01 - Agent Loop（核心循环）

最基础的 Agent 循环：LLM 调用 -> 执行工具 -> 将结果反馈给 LLM -> 循环，直到模型决定停止。仅包含 `bash` 一个工具。

核心模式：
```
while stop_reason == "tool_use":
    response = LLM(messages, tools)
    execute tools
    append results
```

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S01AgentLoop"`

---

### S02 - Tool Dispatch（工具调度）

Agent 循环不变，新增 `readFile`、`writeFile`、`editFile` 工具。引入 `ToolWrapper` 分发映射和 `PathUtils` 路径安全校验，实现工具的路由与类型安全调用。

核心模式：`Map<String, ToolWrapper<?>> TOOL_HANDLERS`

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S02ToolUse"`

---

### S03 - Todo Tracking（任务跟踪）

引入 `TodoManager`，Agent 可通过 `todo` 工具维护内存中的任务列表（pending / in_progress / completed）。超过 3 轮未更新 todo 时，自动注入 `<reminder>` 提醒 Agent 更新进度。

核心模式：Agent 自跟踪进度 + nag reminder 机制

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S03ToDoWrite"`

---

### S04 - Subagent（子智能体）

父 Agent 可通过 `task` 工具派生子智能体。子智能体拥有全新的消息上下文（`messages=[]`），共享文件系统，完成后仅返回摘要给父 Agent，保持父上下文干净。

核心模式：进程隔离 = 上下文隔离

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S04Subagent"`

---

### S05 - Skill Loading（技能加载）

两层技能注入机制，避免系统提示词膨胀：
- **第一层**（廉价）：技能名称和描述注入 system prompt（~100 tokens/skill）
- **第二层**（按需）：模型调用 `loadSkill` 时，返回完整的技能内容

技能文件存放在 `src/main/resources/skills/` 目录，使用 YAML frontmatter 格式。

核心模式：不要把所有东西塞进 system prompt，按需加载

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S05SkillLoading"`

---

### S06 - Context Compression（上下文压缩）

三层压缩管线，让 Agent 可以持续工作而不被上下文窗口限制：
- **Layer 1 - micro_compact**（静默，每轮）：将超过最近 3 条的旧工具结果替换为占位符
- **Layer 2 - auto_compact**（自动，token 超过阈值）：保存完整对话记录到 `.transcripts/`，请求 LLM 总结，用摘要替换全部消息
- **Layer 3 - compact**（手动，模型触发）：模型主动调用 `compact` 工具，效果同 auto_compact

核心模式：Agent 可以战略性地遗忘，然后继续工作

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S06ContextCompact"`

---

### S07 - Task System（任务系统）

任务以 JSON 文件持久化到 `.tasks/` 目录，即使上下文被压缩也不会丢失。支持依赖图（`blockedBy` / `blocks`），完成一个任务会自动解除对下游任务的阻塞。

提供 `taskCreate`、`taskUpdate`、`taskList`、`taskGet` 四个工具。

核心模式：状态存在对话之外 = 压缩安全

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S07TaskSystem"`

---

### S08 - Background Tasks（后台任务）

后台线程执行长时间运行的命令。Agent 通过 `backgroundRun` 提交命令后立即获得 `task_id`，不阻塞等待。每次 LLM 调用前，排空通知队列，将后台任务结果注入消息流。

提供 `backgroundRun` 和 `checkBackground` 两个工具。

核心模式：Fire and forget - Agent 不阻塞

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S08BackgroundTasks"`

---

### S09 - Agent Teams（智能体团队）

持久化的命名智能体，通过 JSONL 文件收件箱通信。每个 Teammate 在独立线程中运行自己的 Agent 循环。与 S04 子智能体的区别：
- Subagent：派生 -> 执行 -> 返回摘要 -> 销毁
- Teammate：派生 -> 工作 -> 空闲 -> 工作 -> ... -> 关闭

支持 `spawnTeammate`、`sendMessage`、`broadcast`、`readInbox`、`listTeammates` 等工具。REPL 命令：`/team`、`/inbox`。

核心模式：能互相通信的 Teammate

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S09AgentTeams"`

---

### S10 - Team Protocols（团队协议）

在 S09 团队通信基础上，新增两种协议，都使用相同的 `request_id` 关联模式：
- **Shutdown Protocol**：Lead 发送 `shutdown_request`，Teammate 审批后回复 `shutdown_response`，实现优雅关闭
- **Plan Approval Protocol**：Teammate 提交计划，Lead 审批通过或拒绝后才能执行

新增 `shutdownRequest`、`shutdownResponse`、`planApproval` 工具。

核心模式：同一个 request_id 关联模式，两个领域

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S10TeamProtocols"`

---

### S11 - Autonomous Agents（自治智能体）

Teammate 进入空闲后自动寻找工作：
1. 检查收件箱 -> 有消息 -> 恢复工作
2. 扫描 `.tasks/` -> 发现未认领任务 -> 自动认领 -> 恢复工作
3. 超时 60 秒 -> 关闭

支持 `claimTask` 工具。上下文压缩后自动重新注入身份信息。

核心模式：Agent 自己找活干

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S11AutonomousAgents"`

---

### S12 - Worktree Task Isolation（工作树隔离）

基于 Git Worktree 的目录级隔离，支持并行任务执行。Task 是控制面，Worktree 是执行面。

提供完整的 worktree 生命周期管理：`worktreeCreate`、`worktreeList`、`worktreeStatus`、`worktreeRun`、`worktreeKeep`、`worktreeRemove`。支持 `taskBindWorktree` 将任务绑定到工作树。

核心模式：按目录隔离，按 Task ID 协调

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.S12WorktreeTaskIsolation"`

---

### SFull - Full Agent（完整智能体）

综合 S01-S11 所有机制的最终实现。包含：
- 完整的工具集（bash、文件操作、todo、skill、compact、background、task、team）
- 三层上下文压缩
- 后台任务通知排空
- 收件箱检查
- Teammate 自动工作等待
- Todo nag reminder
- 子智能体 + 持久化 Teammate
- Shutdown / Plan Approval 协议

REPL 命令：`/compact`、`/tasks`、`/team`、`/inbox`

运行：`mvn exec:java -Dexec.mainClass="com.bamboo.agents.SFull"`

## 项目结构

```
src/main/java/com/bamboo/
  agents/          # Agent 类，每个包含 main() 入口（交互式 REPL）
    Base.java      # 基类：初始化 Anthropic 客户端、加载配置、提供 addAssistants()
    S01-S12, SFull # 各课程实现
  constant/        # 配置项常量
  util/            # 工具类
    ToolWrapper         # 工具分发：JsonValue -> 类型化 record -> Function<T, String>
    TeammateToolWrapper # 团队场景扩展：注入 sender/member
    PathUtils           # 文件操作 + 路径安全校验
    EnhancedBashExecutor# Bash 命令执行
    SkillLoader         # 技能文件加载
    TodoManager         # 内存 todo 管理
    TaskManager         # 持久化任务管理（.tasks/）
    BackgroundManager   # 后台线程 + 通知队列
    MessageBus          # JSONL 收件箱通信
    TeammateManager*    # Teammate 生命周期管理（S09/S10/S11 变体）
    EventBus            # 事件日志
    WorktreeManager     # Git Worktree 管理
```

## 核心约定

- 工具输入使用 Java **record**（如 `BashCommand`、`ReadCommand`、`WriteCommand`、`EditCommand`）
- `PathUtils.safePath()` 对所有文件操作进行路径遍历保护
- 技能文件为 `src/main/resources/skills/` 下的 markdown 文件，带 YAML frontmatter
- `work/` 目录包含原始 Python 参考实现
