# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

A Java port of [learn-claude-code](https://github.com/shareAI-lab/learn-claude-code) — an educational project that progressively teaches AI agent architecture by building a Claude-powered coding agent. Each session (S01–S12) is a standalone CLI REPL demonstrating one agent pattern, culminating in `SFull` which combines all features.

## Build & Test Commands

```bash
mvn compile                  # Build
mvn test                     # Run all tests
mvn test -Dtest=PathUtilsTest                    # Single test class
mvn test -Dtest=PathUtilsTest#testSafePathDirectoryTraversalBlocked  # Single method
mvn package                  # Package JAR
mvn exec:java -Dexec.mainClass="com.bamboo.agents.S01AgentLoop"  # Run an agent
```

Requires Java 25. Before running any agent, create `src/main/resources/env.properties` from `env.properties.example` with at minimum `ANTHROPIC_API_KEY` and `MODEL_ID`.

## Architecture

**No Spring/web framework** — pure CLI apps using the Anthropic Java SDK directly.

### Core Agent Loop Pattern

Every agent class follows the same loop:
```
while stop_reason == "tool_use":
    response = LLM(messages, tools)
    execute tools via dispatch map
    append results to messages
```

### Class Hierarchy

All agents extend `Base` (in `com.bamboo.agents`), which initializes the Anthropic client, loads env properties, and provides `addAssistants()` for message history.

### Tool Dispatch

`Map<String, ToolWrapper<?>>` maps tool names to handlers. `ToolWrapper<T>` uses Jackson to deserialize `JsonValue` into typed command records, then applies `Function<T, String>`. For team scenarios, `TeammateToolWrapper` extends this with sender/member injection.

### Progressive Sessions

| Session | Key Concept |
|---------|------------|
| S01 | Agent loop with bash tool only |
| S02 | Tool dispatch — readFile, writeFile, editFile |
| S03 | In-memory todo tracking with nag reminders |
| S04 | Subagent with fresh context, summary return |
| S05 | Two-layer skill injection (metadata in prompt, body on-demand) |
| S06 | Three-layer context compression (micro, auto, manual) |
| S07 | Persistent JSON-file task board with dependency graph |
| S08 | Background thread execution with notification queue |
| S09 | Named teammates with JSONL inbox messaging |
| S10 | Shutdown and plan approval protocols |
| S11 | Idle polling, auto-claiming unclaimed tasks |
| S12 | Git worktree-based directory isolation for parallel tasks |

### Persistence

- Tasks: individual JSON files in `.tasks/`
- Team config: `.team/config.json`
- Inbox messages: JSONL files in `.team/inbox/`
- Worktree index: `.worktrees/index.json`
- Events: `.worktrees/events.jsonl`

### Packages

- `com.bamboo.agents` — Agent classes with `main()` entry points (interactive REPLs)
- `com.bamboo.constant` — Property key constants
- `com.bamboo.util` — Utilities: `ToolWrapper`, `PathUtils`, `EnhancedBashExecutor`, `SkillLoader`, `TaskManager`, `MessageBus`, `BackgroundManager`, `WorktreeManager`, `EventBus`, `TodoManager`, `EnvLoader`, and teammate managers (S09/S10/S11 variants)

### Key Conventions

- Tool inputs are Java **records** (e.g., `BashCommand`, `ReadCommand`, `WriteCommand`, `EditCommand`)
- `PathUtils.safePath()` enforces path traversal protection on all file operations
- Skills are markdown files in `src/main/resources/skills/` with YAML frontmatter
- The `work/` directory contains the original Python reference implementations for comparison
