# Progress log (newest at the bottom; keep entries short)

## Done
- Phase 1: audit; removed src/ios and remote stats telemetry; rebrand to
  Trio (package, strings, deep links, paths); Trio palette, vector icon,
  About screen with open-source licenses viewer, update checker points to
  Sadab-Munshi/Trio, version 0.1.0 (code 49); GitHub Actions builds a
  working debug APK (installed and tested on a phone).
- Phase 2, part 1: Supabase schema, RLS, admin/model/connector catalogs,
  usage quotas, storage bucket, retention. The first SQL Editor run rolled
  back with 42501 on storage.objects; after that fix, the corrected
  apply_all.sql was run in the SQL Editor and completed successfully.

## Next (in order)
1. Supabase Auth setup and Android sign-in: Google OAuth + Email OTP (6 digits,
   custom SMTP such as Resend/Brevo), consent screen, name screen, session cache.
2. app_config fetch and local cache in the app; minimum-version and
   suspended-user checks at launch.
3. Edge Functions: llm-proxy (quota, kill switch, usage recording),
   oauth-google, oauth-microsoft (encrypt tokens), mcp-broker.
4. Phase 3 UI: Chat/Agent toggle, Browse Connectors from connector_catalog.
5. Phase 4: unified MCP tools, spreadsheet sync with SHA-256 hash,
   approval cards for write actions, opt-in chat sync, remote error logs.
6. Separate static admin website (users, models, connector marketplace).

## Known open items
- Palette: accent colors are still close to the original app; the intended
  Trio palette (indigo #4F46E5 / teal #0D9488 / amber #D97706) is not yet
  applied.
- THIRD_PARTY_LICENSES.md still lists stale iOS/iSH entries (review later).
- Hundreds of inherited unit tests fail; fix later.

## Log
(append entries below: date, task, commit, notes)
