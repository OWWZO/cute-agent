---
name: bsk-browser
description: Use when driving the user's already-connected browser through the bsk command surface (the `browser` tool with argv arrays, or `browser.command({args})` inside code_mode). Covers reusing the existing agent window instead of spawning new ones, the command set that actually works, verified quirks/failures, and how to run a full command-surface test.
---

# bsk-browser

`bsk` drives a real browser the user already has open. The user is already connected — treat that connection as a shared, precious resource.

## Rule 0 — reuse, never re-spawn

- **There is no `session start` command.** The first command that carries `--session <name>` creates that session's tab group automatically.
- By default every session shares one **default Agent Window**. Different `--session` names become different tab groups in that same window; they do not create new windows.
- Only create a separate window when the task genuinely needs one: `window create --name <name>`, then put sessions in it with `--window <name> --session <name>`.
- Prefer acting on the tab you already have: `navigate` on the current tab instead of opening new tabs; `tab list` to see what exists before creating anything.
- If you must branch, use `tab create --url <url>`, then close it when done.
- Do not use `host_cli` (bsk/twitter/rdt) or `agent_browser` when the user asked for the `browser` tool.

## Global parameters (read this before writing argv)

`--session`, `--window`, and `--tab-id` are **root options**, not subcommand options. They must appear before the subcommand:

```text
bsk --session my-task tab list              # correct
bsk tab list --session my-task              # wrong: unknown option '--session'
bsk --window research --session paper-a navigate https://arxiv.org
bsk --session my-task tab select 580758928  # correct: positional tab id
bsk --session my-task tab select --tab-id 580758928  # wrong: --tab-id belongs to the root
```

`--tab-id` is only needed when you want the tab-scoped command to inherit a tab without passing one positionally; either way it goes before the subcommand.

`--window` selects the window for a **new** session. Once a session exists, its `--session` name alone resolves the window; adding a conflicting `--window` is an error.

## Command surface (verified working)

| Command | Notes |
| --- | --- |
| `window create --name <name>` | create or reuse a named Agent Window; returns `window_id`, `window_name`, `reused` |
| `window list` | list Agent Windows, their sessions, and tab groups |
| `window close <name\|id>` | stop every session in that window and close it |
| `session list` | list live sessions with `agent_window_id`, `window_name`, `tab_group_id` |
| `session stop [id]` | stop one session; its window stays open if other sessions still use it |
| `navigate <url>` | returns `final_url`, `reached: "load"`, `tab_id` |
| `navigate-back` / `navigate-forward` | return `final_url` + `previous_url` |
| `reload` | same envelope as navigate |
| `observe` | accessibility/VOM tree with `@eN` refs + `ref_count` |
| `snapshot` | byte-identical output to `observe` on the same page |
| `get-html` | full DOM string + `byte_size` |
| `screenshot` | `image_base64`, `width`, `height` (PNG, device-scale ~1.5x) |
| `evaluate <expr>` | returns `{ok, value}`; read-only DOM queries only |
| `click <ref\|--selector>` | returns click `x`/`y`; does **not** prove navigation |
| `hover <ref>` | returns hover coordinates |
| `focus <ref>` / `blur <ref>` | `focused` / `was_focused` booleans |
| `fill <ref> --value <text>` | returns `value_length` |
| `select <ref> --value <v>` | returns `selected_values` + `selected_labels` |
| `press <key>` | e.g. `Tab`; returns `key`, `code`, `modifiers` |
| `scroll-to <ref>` | scroll element into view |
| `tab list` | `tab_id`, `scope` (`user`/`agent`), `active`, `window_id`, `title`, `url` |
| `tab create --url <url>` | takes `--url`; positional URL is rejected |
| `tab close <id>` / `tab select <id>` / `tab borrow <id>` | positional tab id; `--tab-id` must be a root option |
| `wait-for-navigation` | blocks until navigation settles |

## Verified quirks and failures

- `wait-ms <duration>` is handled by the BSK daemon and does not need a session or extension hop. Use it between `evaluate` polls, for example `wait-ms 500ms`; it only pauses and does not prove the page has settled.
- `tab create <url>` → `too many arguments for 'create'. Expected 0 arguments`. Use `tab create --url <url>`.
- `tab select <id>` positional **works**. The old failure came from putting `--tab-id` after the subcommand; root options must come first.
- `navigate data:text/html,...` → `cdp_failed: Page.navigate rejected: net::ERR_ABORTED`. Use a real http(s) page for local HTML fixtures (or a file:// URL).
- `select` without `--value` → `select requires at least one --value` (expected, not a bug).
- `observe` and `snapshot` are indistinguishable — don't burn a call on both.
- `click` success only means the coordinate was clicked. Verify postcondition with `evaluate` / fresh `observe` / `final_url`.

## X / twitter.com 发回复与关注（已验证）

- 回复框：点 `article` 内 `[data-testid=reply]` 后会同时存在**两个** `div[data-testid=tweetTextarea_0]`（第二个在 `aria-hidden=true` 的容器里）。取 `querySelectorAll(...)[0]`。
- `fill --selector` 对该框返回 `fill_value_mismatch`，**不可用**。可靠做法：`focus()` → Range `selectNodeContents` → `execCommand('delete')` → `execCommand('insertText', false, 文本)`。同一个框连写两次会得到双倍文本，发送前必须断言 `innerText === 期望文本`。
- evaluate 源码里不要用 `\uXXXX` 转义中文，会触发 `too many arguments for 'evaluate'`；直接写原文字符串。
- 发送：`[...document.querySelectorAll('[role=dialog] [data-testid=tweetButton]')].pop()`；`aria-disabled=true` 说明还没内容。点击后轮询 `[role=dialog]` 归 0 视为发出。
- **核验**：重开原帖 URL，遍历 `article` 找「作者为本人且 tweetText 等于刚发文本」。弹窗关闭不等于发出成功。
- 关注：个人页 `[data-testid$="-follow"]` → 点后出现 `[data-testid$="-unfollow"]` 即成功；原本就是 `-unfollow` 说明已关注。
- 回复框有残留草稿时，后续 `navigate` 抛 `dialog_pending`（beforeunload，url=/compose/post）：`dialog status` 取 id → `dialog accept <id>` → 重新 navigate。批量脚本每轮开头先清残留弹窗（`[data-testid=app-bar-close]`，出现确认再点 `confirmationSheetConfirm`）。
- 删错回复：该条 `[data-testid=caret]` → 菜单 `Delete` → `[data-testid=confirmationSheetConfirm]`。

## Orchestration

Use `code_mode` with `browser.command({ args: [...] })` — note the object wrapper; a bare array argument throws `browser.command 需要对象参数`.

Every argv starts with `--session <name>`:

```js
async function main({ browser }) {
  const SESSION = "my-task";
  const out = {};

  // 必须成功的命令：自己检查 !ok 后 throw，整段中止
  const nav = await browser.command({
    args: ["--session", SESSION, "navigate", "https://example.com"],
  });
  if (!nav.ok) throw new Error(`navigate failed: ${nav.error || nav.stderr}`);

  // 可选探测：失败也继续跑。外层会把它记进 failed_calls，但不会因为这一条把整张卡判红
  const shot = await browser.command({
    args: ["--session", SESSION, "screenshot"],
  });
  out.screenshot = shot.ok
    ? { width: shot.width, height: shot.height }
    : { error: shot.error || shot.stderr || "screenshot failed" };

  return out;
}
```

`browser.command` 失败不会抛异常、不会中断脚本，也不会让 `code_mode` 卡片变红。失败的 argv 和错误会出现在外层结果的 `failed_calls` / `failures` 里；需要中止就自己 `throw`。

Always truncate `html` / `text` / `image_base64` before returning — otherwise a single call floods the conversation.

### Script-file workflow

For multi-step, batch, or reusable browser work, write the complete JavaScript
file first and then execute that file; do not keep rebuilding a large script in
`source`.

1. Use `workspace_write` to create a `.js` file in the session workspace, for
   example `scripts/bsk-task.js`.
2. Pass task parameters through `inputs`; the file must define
   `async function main({ browser, host, workspace, input })`.
3. Execute it with `code_mode` using `workspaceFile`. `source` and
   `workspaceFile` are mutually exclusive.

```json
{
  "path": "scripts/bsk-task.js",
  "content": "async function main({ browser, input }) { ... }"
}
```

```json
{
  "intent": "批量读取目标页面并整理结果",
  "workspaceFile": "scripts/bsk-task.js",
  "inputs": {
    "url": "https://example.com"
  }
}
```

`workspaceFile` must be a relative `.js` path inside the session workspace.
Any workspace subdirectory is allowed; `scripts/` is only a recommended
convention. Use inline `source` for a short one-off sequence that does not need
to be revised or reused.

## Command-surface test recipe

1. `--session <name> tab list` once to record baseline (the session is created automatically).
2. Read-only: `navigate`, `observe`, `snapshot`, `get-html`, `screenshot`, `evaluate`, `tab list`.
3. Navigation: `navigate-back`, `navigate-forward`, `reload`, `wait-for-navigation`.
4. Interaction on a form fixture (`https://www.selenium.dev/selenium/web/web-form.html` or `https://httpbin.org/forms/post`): `fill`, `click` (radio/checkbox), `select --value`, `focus`, `blur`, `hover`, `press`, `scroll-to`.
5. After each mutation verify with a read-only `evaluate` (`input.value`, `:checked`).
6. Report per command: works / fails / needs different args / unknown, with exact error text. Never report a click as "successful navigation".

## Reporting

Lead with the verdict, then a compact table of command → result → exact error. Separate "genuinely broken", "argument contract differs from docs", and "expected validation error".
