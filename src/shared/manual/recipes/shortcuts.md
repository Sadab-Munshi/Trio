# 快捷指令 / Apple Shortcuts
keywords: 快捷指令, Shortcuts, 捷径, 自动化, 个人自动化, automation, App Intents, App Shortcuts, Siri, 动作, actions, 能力, 支持什么, Send Prompt, 发送提示, Retry Run, Retry Session, 重试运行, Quick Task, 快捷任务, Follow Up Session, 跟进会话, Ask Trio, 询问 Trio, Get Session Status, 获取会话状态, List Sessions, 列出会话, Open Session, 打开会话, Save Environment Variable to Trio, 向 Trio 存入环境变量, TRIO_SHORTCUT_OPT_, 定时, 每天早上, 到点, 特定时间, Time of Day, App 被杀, app killed, 30 秒, 等待, 等待结果, Wait for Result, 通知, 重复通知, 对话未完成, 自动化可能尚未完成, 灵动岛, 实时活动, Live Activity, Dynamic Island, 增强后台运行, 模型, 模型分组, 思考强度, thinking, shortcuts-builder, 写快捷指令, 第三方 App
kind: recipe
platform: ios,macos
source: src/ios/Agent/Intents/TrioShortcutsProvider.swift, src/ios/Agent/Intents/SendPromptIntent.swift, src/ios/Agent/Intents/RetryRunIntent.swift, src/ios/Agent/Intents/QuickTaskIntent.swift, src/ios/Agent/Intents/FollowUpSessionIntent.swift, src/ios/Agent/Intents/AskTrioIntent.swift, src/ios/Agent/Intents/GetSessionStatusIntent.swift, src/ios/Agent/Intents/ListSessionsIntent.swift, src/ios/Agent/Intents/OpenSessionIntent.swift, src/ios/Agent/Intents/SaveEnvVarIntent.swift, src/ios/Agent/Intents/ModelSelectionEntity.swift, src/ios/Agent/Intents/SendPromptResult.swift, src/ios/Agent/Intents/ShortcutRunTracker.swift, src/ios/Agent/Chat/AIChatViewModel+Persistence.swift, src/ios/Agent/Chat/AIChatViewModel+Send.swift, src/ios/Agent/Chat/AIChatViewModel+Rerun.swift, src/ios/Agent/Background/BackgroundKeepAliveManager.swift, src/ios/Agent/Background/AgentLiveActivityManager.swift
see_also: config/envvars.md, cli/trio-scheduled.md, concepts/skills.md

Trio gives the Shortcuts app the actions below. Only these exist; Trio has no other Shortcuts action.
<!--@platform macos-->
On the Mac the same actions are built into the app; their behaviour on macOS is not verified, and there is no Live Activity.
<!--@end-->

## 动作 / actions
| action (EN / 中文) | parameters (default) | returns | chat | waits |
|---|---|---|---|---|
| Send Prompt / 发送提示 | Prompt (required, takes the previous action's output); Attachments; Session (empty = new chat); Model (empty = app default); Wait for Result 等待结果 (off); Send Notifications 发送通知 (on); Read Replies 朗读回复 (Automatic / Off / On) | Prompt Result: Session ID, Model, Status, Is New Session, Prompt, Response | new chat, or the given one; a busy chat queues it as the next turn | only with Wait for Result |
| Retry Run / 重试运行 (iOS 17+) | Session (required); Message (which user message; asked if there are several); Attachments (replace; empty keeps); Wait for Result (off); Send Notifications (on) | Prompt Result (Status Retrying / Completed) | same chat: everything after that message is deleted and it runs again | only with Wait for Result |
| Quick Task / 快捷任务 | Task (Analyze Sleep, Health Report, Check Weather, Morning Briefing, Check Calendar, Take Photo, Set Alarm, Control Home - each a fixed prompt); Attachments; Model; Wait for Result; Send Notifications; Read Replies | Prompt Result | always a new chat | only with Wait for Result |
| Follow Up Session / 跟进会话 | Session (required); Prompt; Attachments; Wait for Result; Send Notifications; Read Replies | Prompt Result | the given chat; waits for a running turn to end first | only with Wait for Result |
| Ask Trio / 询问 Trio | Prompt; Session (empty = new); Read Replies | a spoken / shown line only | opens Trio on the chat | no |
| Get Session Status / 获取会话状态 | Session ID (text) | Session Status: Session ID, Title, Model, Is Running, Last Message, Last Tool, Updated At | - | no |
| List Sessions / 列出会话 | - | text, one line per chat: `title (age) — id` (sub-agent chats left out) | - | no |
| Open Session / 打开会话 | Session | opens Trio on it | - | no |
| Save Environment Variable to Trio / 向 Trio 存入环境变量 | Text (up to 32 KB); Name Suffix | the variable name | - | no |

- Status of Send Prompt: `Running` / `Queued` (returned at once), `Completed` (waited), `Rejected` (Response says why), and `Running` again when Shortcuts stopped waiting.
- Response = the text of the last reply (no tool output); only filled when Wait for Result is on.
- Siri phrases (App Shortcuts, no setup): Ask Trio, Quick Task, Send Prompt, Session Status, List Sessions, Follow Up, Open Session. Retry Run and Save Environment Variable are only in Trio's action list (on iOS 16 Retry Run does not exist).
- Model picker lists model groups and the models of enabled providers.

## 会话、模型、思考强度 / chat, model, thinking
- No Model chosen: a new chat gets the same model as a new chat in the app - the default model group, else the last used chat's model, else the newest provider's newest text model. The group picked by long-pressing "new chat" does not apply.
- Model = a group: the chat is bound to the group (its first member), and switching to another member on failure still works. Model = a single model: only that model, no failover.
- Thinking is not forced lower for Shortcuts. A new chat starts with the default group's default thinking level (off if it has none), capped by the model's maximum. Choosing another group in Model does not bring that group's default level: the chat keeps the default group's level (current behaviour). Follow Up / Retry Run / Send Prompt to an existing chat keep that chat's level.
- Chats created by Send Prompt or Quick Task compact on their own near the context limit (no question), and stop with "Context full. Start a new session to continue." when full.
- Send Prompt runs silently: a `user_ask` question stays open as a card; the user's answer arrives as the next message.

## 定时自动跑 / run a prompt at a fixed time, even if the app was killed
1. Shortcuts app → new shortcut → add "发送提示 / Send Prompt" (or "重试运行 / Retry Run"); type the prompt; leave 等待结果 off.
2. Automation (自动化) → new → 特定时间 / Time of Day → 立即运行 / Run Immediately → pick that shortcut. (Putting the action straight into the automation also shows its fields on current builds - not verified on a device.)
3. In Trio: Settings → Permissions → Background (设置 → 权限 → 后台) → turn on 增强后台运行 (Enhanced Background Execution, `trio://settings/background`). Without it iOS suspends Trio about 30 s after it leaves the screen and a long task stops until Trio is opened.
- Send Prompt without Session: a new chat every time. With Session: one chat that keeps growing.
- Retry Run: create the chat once by hand with the prompt, then Retry Run from that message: one chat, the old answer is replaced, no pile of chats. Needs iOS 17.

## 等待结果与 30 秒 / Wait for Result
- Off (default): the action returns at once; the task runs on in Trio. Use this for automations.
- On: Shortcuts waits for the reply. Shortcuts limits how long an action runs (about 30 s, per the Trio team; the figure is Apple's, not in Trio code). When it stops waiting, the action returns Status `Running` with the text so far and says "Trio is still working on it"; the task keeps running. Turn it on only for a short question whose answer the next action needs.

## 通知 / notifications
- Each run: "Trio 任务已开始" when sent and "Trio 任务已完成" when done (Retry Run: "Trio：正在重试" / "Trio：重试已完成"). Two per run is by design; tapping one opens the chat.
- Off for one action: 发送通知 = off. Off for all tasks: Settings → Permissions → Background → 任务通知 (Task Notifications).
- The app's own "✅ <chat title>" completion notice is not posted for these runs (builds before 2026-07-31 posted both: duplicates).
- With "运行时显示 / Show When Run" on, Shortcuts itself also shows the line the action returns ("Task started with …"): an extra banner from Shortcuts, not from Trio.
- "自动化可能尚未完成 / Automation may not have completed": only for runs with 等待结果 on (since 2026-08-28; before that async runs raised it by mistake), shown when Trio next comes to the front within 24 h and the chat has no finished reply after the run started. If 增强后台运行 was off it says to turn it on; otherwise "Open the session to check."

<!--@platform ios-->
## 灵动岛 / Live Activity
- Shown only with 增强后台运行 on and Settings → Permissions → Background → 实时活动 (Live Activity, default on), on a device that supports it (iPad: iPadOS 17+). It starts when a chat becomes busy.
- Apple lets an app start a Live Activity only while it is on screen, and Trio does not use push-to-start. So a Shortcut that runs while Trio is in the background may show none (from the code and Apple's rule; not verified on a device).

<!--@end-->
## 传参与回传 / data in and out
- In: Prompt and Attachments accept the previous action's output (Shortcuts variables).
- Text for later: "向 Trio 存入环境变量" stores it as `TRIO_SHORTCUT_OPT_<SUFFIX>` (config/envvars.md). Every chat's shell sees it from its next command: `printf '%s\n' "$TRIO_SHORTCUT_OPT_SMS_CODE"`; test with `[ -n "$TRIO_SHORTCUT_OPT_SMS_CODE" ]`. Edit or delete it in Settings → Environment Variables.
- Out: Send Prompt / Follow Up / Retry Run with 等待结果 on → Prompt Result → Response, usable by the next actions. Or leave it off and later run Get Session Status with the Session ID (Is Running, Last Message).
- Another app's result into one fixed chat: run that app's action, then Follow Up Session with that chat and the result as Prompt.

## 让 Trio 写快捷指令 / have Trio build a shortcut
Community skill `shortcuts-builder` from the external OpenMinis/MinisSkills catalog (https://github.com/OpenMinis/MinisSkills/tree/main/shortcuts-builder; not preinstalled - Settings → Skills → Trio Skills, see concepts/skills.md). What it does:
- decides first whether the job fits a shortcut (pure shortcut, shortcut + Trio, or not a shortcut);
- asks what is missing, plans the action chain, writes unsigned XML to `/var/trio/attachments/shortcut/drafts/` and validates it;
- signs only if the user wants a finished `.shortcut`, with a backend the user picks: their own Mac over SSH, or the third-party HubSign (the draft is uploaded; needs explicit consent). The product lands in `/var/trio/attachments/shortcut/`; the first import needs one tap on Allow.
- Third-party app actions: from a catalog of about 198 apps / 1,700 actions read from the apps' own App Intents data. Text and on/off parameters are verified; lists, numbers and links experimental; dates, locations and app objects are left for the user to set in the editor. The app must be installed.
- Not for: editing an already signed `.shortcut`, long background jobs, heavy web scraping.

## 排障 / troubleshooting
- Third-party app actions fail after moving to a new phone: reported as an Apple-side problem; Trio has no code for it (no verified fix).
- Duplicate notifications: see 通知; update Trio if it is older than 2026-07-31.
<!--@platform ios-->
- No Live Activity: 增强后台运行 off, 实时活动 off, or Trio was in the background when the run began.
<!--@end-->
- No "重试运行 / Retry Run": it needs iOS 17.
- Automation shows a bare "Send Prompt" with no text field: build older than 2026-07-31; update.
- Task did not finish with Trio closed: turn on 增强后台运行; check "自动化可能尚未完成".

## 与 trio-scheduled 取舍 / vs trio-scheduled
- Trio running (in front or kept alive in the background): `trio-scheduled` - the model sets it up from chat, nothing to build (cli/trio-scheduled.md).
- Trio killed: `trio-scheduled` runs nothing; a missed run runs once at next launch (a calendar time missed by more than 30 min is skipped). For an exact time with the app closed, use a Shortcuts automation (above).

## 常见问法
- 快捷指令支持什么能力 / Trio 的快捷指令都支持什么动作 / which Shortcuts actions does Trio have
- 怎么让定时任务到点自动跑一段 prompt / run a prompt every day at 9, even if the app is killed
- 快捷指令等待结果报错 / Wait for Result times out
- 快捷指令发的对话用什么模型、思考强度是不是被强制了 / which model and thinking level does a Shortcut chat use
- 快捷指令通知重复 / 对话未完成的通知 / 没有灵动岛 / duplicate notifications, no Dynamic Island
- 快捷指令怎么把结果传回来 / 怎么传参数给 Trio / pass data into and out of Trio
- 能让 Trio 帮我写快捷指令吗 / 第三方 App 的动作能写吗 / can Trio build a shortcut for me
- Send Prompt 和 Retry Run 有什么区别 / Send Prompt vs Retry Run
