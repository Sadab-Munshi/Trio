# Trio 手册入口 / manual router
keywords: 手册, manual, readme, 入口, index, 目录, how to search, rg, CLI, 命令, command, Trio CLI commands
kind: concept
platform: ios,macos,android,windows
source: src/shared/manual/README.md
Read-only built-in manual about Trio itself on this device. Search, don't browse:
`rg -il '<keyword>' /var/trio/docs` · errors: `rg -F '<exact text>' /var/trio/docs/errors` · keywords: `rg -i '<word>' /var/trio/docs/INDEX.md`
(no rg? `apk add ripgrep` once). Options of a command: run `<cmd> --help` - it beats any page here.

| 关键词 / keywords | file |
|---|---|
| /var/trio, workspace, shared, attachments, offloads, memory, 目录, 会话删除; shared 还是 workspace | concepts/directories.md, faq/shared-vs-workspace.md |
| skill, 技能, TrioSkills, 官方 skill, 安装/不触发 | concepts/skills.md |
| trio:// 资源链接, 预览, offload 截断 | concepts/trio-url-scheme.md |
| 挂载, mount, 外部文件夹, 只读<!--@platform ios,macos-->, 网络盘, iCloud 超时<!--@end--> | concepts/mounts.md |
<!--@platform android-->
| 删除确认, rm 被拒绝, Operation not permitted, delete confirmation, 回收站 | concepts/file-protection.md |
<!--@end-->
| Trio CLI 命令, CLI, command, 命令列表, <!--@platform ios,macos-->apple-*, <!--@end--><!--@platform android-->android-*, <!--@end--><!--@platform windows-->windows-*, <!--@end-->trio-* | cli/_map.md |
| 某个命令的完整用法; unknown option, --help, CLI 通用坑 | cli/<command>.md, cli/_gotchas.md |
| trio-config 字段 / topic | <!--@platform ios,macos-->config/topics/<topic>.md, <!--@end-->config/topics/_collections.md |
| 服务商, provider, API key, $$ENV, 模型能力<!--@platform ios,macos-->, 中转站, 401, 空响应, 重试耗尽, 自定义请求头<!--@end--> | config/providers.md<!--@platform ios,macos-->, faq/provider-troubleshooting.md, errors/provider-errors.md<!--@end--> |
<!--@platform ios,macos-->| 备份, 恢复, 换机, .minisbak, WebDAV, iCloud 同步, 备份报错; 模型列表, 刷新, 手动加模型 ID | faq/backup-restore.md, faq/icloud-sync.md, errors/backup-errors.md, faq/model-list.md |
<!--@end--><!--@platform android-->| 备份, 恢复, 换机, .minisbak, WebDAV; 模型列表, 刷新, 手动加模型 ID | faq/backup-restore.md, faq/model-list.md |
<!--@end--><!--@platform ios,macos-->| 上下文满了, 压缩, Context full, contextWindow; 思考强度, thinking | faq/context-compaction.md, errors/context-errors.md, faq/thinking-level.md |
| 闪退, 崩溃, 日志, 报 bug; 后台保活, 灵动岛, 定位图标 | faq/crash-logs-bug-report.md, faq/background-keepalive.md, errors/app-errors.md |
| 子代理, subagent, 委派; 记忆, memory, Soul, GLOBAL.md | concepts/subagents.md, faq/memory-soul.md |
<!--@end-->
| 生图, 语音, TTS, ASR, 视频, imageEndpointMode, trio-model-use | config/image-voice-video.md |
| 环境变量, envvars, 隐私模式<!--@platform ios,macos-->, TRIO_SHORTCUT_OPT_<!--@end--> | config/envvars.md |
| <!--@platform ios,macos,android-->Tailscale, 代理, proxy, 网络路由, <!--@end-->DNS<!--@platform ios,macos-->, Surge<!--@end--><!--@platform windows-->, network.dnsMode, Bonjour<!--@end--> | config/network-tailscale.md |
| trio:// 设置链接, deeplink 路由; 怎么写 deeplink | deeplinks/routes.md, deeplinks/writing-rules.md |
<!--@platform ios,macos-->| 快捷指令, Shortcuts, 捷径, 自动化, 定时到点跑 prompt; iCTRL, 手机控制, 控制 iPhone; 签名/编译 iOS, ipatool | recipes/shortcuts.md, recipes/ictrl-phone-control.md, recipes/ios-dev-in-trio.md |
<!--@end-->| 报错: file_write/file_edit; 挂载/只读/EROFS; trio-config, exit 124/125/126 | errors/tool-errors.md, errors/mounts.md, errors/config-errors.md |
| <!--@platform ios,macos,windows-->iSH<!--@end--><!--@platform android-->PRoot<!--@end--> 限制, apk, pip, 后台服务, rg | faq/ish-limits.md |
| 本平台有什么, 能力, 不可用, platform; 关键词总表 | platforms.md, INDEX.md |

Every page starts with title / keywords / kind / platform / source. The built-in cut is read-only.
<!--@platform android-->
Maintainers regenerate and check the Android cut with `python3 scripts/manual/gen_manual.py --platform android --out src/android/manual` and `python3 scripts/manual/gen_manual.py --check --platform android --out src/android/manual`.
<!--@end-->

## 常见问法
- Trio 有说明书吗 / is there a Trio manual
- 这个功能怎么配置, 有哪些命令 / how is this configured, which commands are there
