# 怎么写 trio:// 链接 / writing deep links
keywords: deeplink, 深链接, trio://, 链接写法, markdown link, open_terminal, init_command, settings 链接, 设置链接, action 链接, new_chat, 未知路径, percent-encode
kind: deeplink
platform: ios,macos,android,windows
source: src/ios/Shared/DeepLinkRouter.swift, src/ios/Agent/Chat/AIChatViewModel+SystemPrompt.swift, src/android/app/src/main/java/com/sadabmunshi/trio/deeplink/DeepLinkHandler.kt, src/windows/crates/trio-app/src/main.rs
see_also: deeplinks/routes.md, concepts/trio-url-scheme.md

- Write deep links as Markdown links in chat: `[Open Providers](trio://settings/providers)`. The user taps them; you cannot "open" them yourself.
- Never pass action links (settings, open_terminal, action, views, share) to browser_use — only resource URLs (`trio://workspace/...`) go there.
- Use an exact path from deeplinks/routes.md. Unknown settings paths silently open Settings home.
- Query values must be percent-encoded: `trio://open_terminal?init_command=ls%20-la`, `create_note=Used%20by%20XYZ`.
<!--@platform ios,macos,android-->
- Useful ones: `trio://settings/environments?create_key=K` (user enters the value), `trio://settings/logs?tab=config-audit` (config changes), `trio://settings/providers/<instanceId>`, `trio://settings/model-groups`, `trio://settings/permissions`, `trio://action/new_chat`.
<!--@end-->
<!--@platform windows-->
- Useful ones: `trio://settings/environments?create_key=K` (user enters the value), `trio://settings/logs?tab=config-audit` (config changes), `trio://settings/providers`, `trio://settings/model-groups`, `trio://settings/permissions`, `trio://action/new_chat`.
<!--@end-->

## 常见问法
- 怎么给用户一个打开设置的链接 / give the user a link to a setting
- 链接点了打开的是设置首页 / link opens Settings home instead
