# Decisions (why things are the way they are)
- Android only; iOS code removed. Keep PRoot + Alpine sandbox, tool runner
  and MCP engine; layer Trio features on top, do not rewrite the agent loop.
- Owner pays for AI usage: provider keys stay server-side, the app calls
  an llm-proxy Edge Function, with per-user daily quotas, usage tracking
  and a global kill switch (app_config.proxy_enabled).
- Supabase is the single source of truth. A separate static admin website
  (hosted elsewhere) manages users, models and the connector marketplace
  using an admin login; security comes from RLS and is_admin(), not from
  hiding the site.
- Connector marketplace (connector_catalog) is curated by admins only.
  User secrets for custom MCP servers are never stored in plain text.
- Google Workspace and Microsoft 365 are two one-tap OAuth ecosystems.
  Store refresh AND access tokens encrypted (AES-256-GCM, key in a Supabase
  secret); clients can never read oauth_connections.
- Microsoft scopes must include mail and calendar scopes (Mail.ReadWrite,
  Mail.Send, Calendars.ReadWrite) in addition to Files.ReadWrite, User.Read,
  offline_access, because Outlook features are promised.
- Google Testing mode: refresh tokens expire after 7 days and Gmail/Drive
  scopes are restricted (verification needed for public release).
- External write/send actions require an inline Approve/Cancel card.
- Backup file format .minisbak and guest path names are kept for
  compatibility with OpenMinis.
