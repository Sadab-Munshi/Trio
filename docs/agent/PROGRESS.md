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
- Phase 2 Auth, Part 1: optional Android Supabase Auth with Google OAuth,
  six-digit email OTP, PKCE, encrypted session/verifier storage, consent and
  name onboarding, and Settings sign-out. Exact redirect, SDK pins, blank-config
  fallback, and resend/throttling behavior are recorded in the agent guide.
- Phase 2, Part 2 profile sync: authenticated PostgREST profile fetch/upsert,
  consent/name gating, per-user encrypted offline completion cache, and quiet
  last-seen update.
- Phase 2, Part 2 launch checks: cached app_config with a numeric minimum-version
  gate, parallel quota RPC, and suspension screen with optional reason/sign-out.
- Phase 3 Android Connectors + Trio palette: browsable cached connector catalog,
  enablement and Google/Microsoft OAuth controls, local encrypted header
  credentials, state-checked OAuth callback handling, and Settings/home/chat
  entry points. The indigo/teal/amber palette is applied across Compose,
  platform, and widget resources.

## Next (in order)
1. Apply migrations 0006/0007 to the live Supabase project and redeploy the
   updated MCP/admin Edge Functions; host and exercise `admin-panel/` over HTTPS.
2. Complete Android debug-build and device verification in CI/a JDK-enabled
   environment; `AGENTS.md` prohibits Gradle in this workspace.
3. Revisit spreadsheet sync / `cloud_sync_status` separately; this Phase 4
   implementation covers chat transcripts, not that unsupported stub.

## Known open items
- Migrations 0006/0007 and the changed Edge Functions have not been applied or
  deployed in Supabase. No live provider, admin, or remote MCP request was tested.
- Android CI runs 49848266539 (`b6f8b78`) and 49854683563 (`f3081d0`) failed
  at `Assemble debug APK`. The user later supplied the `:app:compileGithubDebugKotlin`
  detail: unresolved Room `createFlow` plus cascading collector type inference
  errors. Replaced it in `94a9e26`. CI run 49864605575 on `373bf52` succeeded
  building the debug APK; its non-blocking unit-test job was skipped. Gradle
  cannot run locally.
- Device verification for Phase 4 and the latest Connectors UI remains
  outstanding.
- The standalone static admin panel passed syntax/boot checks but has not been
  exercised against a hosted Supabase project.
- `cloud_sync_status` remains unsupported; spreadsheet synchronization is
  outside this chat-transcript sync implementation.
- THIRD_PARTY_LICENSES.md still lists stale iOS/iSH entries (review later).
- Hundreds of inherited unit tests fail; fix later.

## Log
(append entries below: date, task, commit, notes)
- 2026-12-15 — Part 1 Auth complete (SDK 646dedc, storage 9074749, PKCE
  73ad4bd, onboarding 3d02e29; literal cleanup 1553560): pinned auth-kt 3.0.3 /
  Ktor OkHttp 3.0.2, retained the `trio://oauth/callback` redirect and 30-second
  resend cooldown with server-throttling feedback, and kept Auth optional only
  when both public config values are blank. Next: app_config fetch/cache and
  launch checks.
- 2026-12-15 — Supabase BuildConfig wiring diagnostic (88b05b2): verified
  debug/release Actions env mappings and the MainActivity → Auth gate → app
  navigation order; About now reports config presence state using booleans only.
  GitHub variable metadata was inaccessible (403); next: confirm the repo vars
  and install a rebuilt debug APK.
- 2026-12-15 — Phase 2 Part 2 profile sync (09db28a): added authenticated
  `user_profiles` fetch/upsert, encrypted per-user onboarding cache, and
  best-effort `last_seen_at`; the consent checkbox explicitly records both
  timestamps per owner approval. Next: app_config/quota launch checks.
- 2026-12-15 — Phase 2 Part 2 launch checks (9dfa563): added cached/default
  app_config, numeric SemVer update gate, parallel quota RPC, and suspended
  account reason/sign-out UI. Next: Edge Functions llm-proxy, oauth-google,
  oauth-microsoft, and mcp-broker.
- 2026-12-15 — Phase 2 Part 3A llm-proxy (helpers 3610453, function 3eb5d2c):
  added authenticated multi-provider chat/agent routing, quotas, streaming, and
  usage/error logging; documented Supabase secrets and deployment. Next:
  oauth-google, oauth-microsoft, and mcp-broker.
- 2026-12-15 — llm-proxy Dashboard deployment follow-up to 3eb5d2c: inlined helpers and made index.ts URL-import-only; kept `_shared/` for CLI reuse. Next: oauth-google, oauth-microsoft, mcp-broker.
- 2026-12-15 — Cache-first startup: added per-user encrypted profile snapshots
  and cached quota-status validation; returning users render from a verified
  local profile while profile/app-config/quota/last-seen refreshes run silently.
  Cached policy cannot independently force Update Required or Suspended; those
  screens require an explicit valid remote response.
- 2026-12-15 — Trio Cloud Android routing (9cb181c): added an authenticated
  virtual provider for `llm-proxy`, Cloud session binding/defaults, a picker row,
  and policy-error handling that blocks local fallback. Added proxy request,
  policy, and routing regression tests; static checks passed. Gradle and device
  verification remain for a JDK-enabled environment.
- 2026-12-15 — Custom admin models (37fe966, 25dd76f, 8b54e8f): added the
  idempotent custom-model migration, global/per-user OpenAI-compatible routing,
  and an admin-only model-list fetcher; documented phone-browser SQL/deployment
  steps. Static checks passed. Next: run migration 0005 and redeploy both Edge
  Functions in Supabase.
- 2026-12-15 — Phase 2 Part 3B complete (functions: 287deac, 098ed87,
  a4f926c, 0684aa3, 89651c7): added encrypted Google/Microsoft OAuth, the
  suspended-user and connector-gated MCP broker, and all three admin user
  functions. Updated secrets, contracts, and phone-browser deployment docs for
  all six named functions.
  The prompt's “all 5” wording conflicts with its six named functions; all six
  were implemented. Node syntax, strict TypeScript with Deno/Supabase ambient
  shims, no-relative-import, and generated SQL checks passed; no live provider or
  Dashboard deployment was exercised. Next: Phase 3 Android UI — Browse
  Connectors + Trio palette.
- 2026-12-15 — Phase 3 Android Connectors UI and palette complete (palette
  commit 100ab62; repository/OAuth groundwork ef58422; UI/navigation commit
  efccf1e): added Settings, home, and chat/workspace entry points, catalog and
  enablement controls, OAuth status/connect/disconnect with state-matched
  callback exchange, local encrypted header credential editing, and SemVer
  gating. XML/source checks passed; Gradle and device verification remain
  unavailable here per AGENTS.md. Next: Phase 4 unified MCP tools and sync.
- 2026-12-15 — HTTPS Google/Microsoft OAuth callback fix (code commit
  a0f80b7): each `start` action now uses its HTTPS Edge Function URI; signed
  state carries the app redirect, user ID, nonce, and expiry. GET callbacks
  verify state, exchange and encrypt provider tokens, upsert the connection,
  handle provider errors, and return `already_exchanged` to the app. Node syntax,
  strict TypeScript with Deno/Supabase ambient shims, no-relative-import, and
  whitespace checks passed; no live provider/Dashboard flow was exercised.
  Next: disable gateway JWT verification for these two callbacks (POST still
  checks the user JWT), register the HTTPS provider redirects, and deploy/test.
- 2026-12-15 — Phase 4 chat sync, unified MCP, and standalone admin panel
  (task commits `cbce8cd`, `597c6ec`, `338879d`, `bb3f48f`, plus the final
  admin-panel commit containing this entry): separated transcript consent from
  profile sync; added encrypted local sync baselines, reconciliation, sanitized
  remote error logs, MCP discovery/header forwarding/approval cards, and the
  static admin console. Static checks passed: Node syntax/boot smoke, XML parse
  and duplicate-name checks, generated SQL consistency, and `git diff --check`.
  No Gradle, live Supabase/provider/MCP, or hosted-panel test ran. Next: apply
  migrations 0006/0007 and deploy/test the updated Edge Functions and panel.
- 2026-12-15 — Chat-consent profile-upsert compatibility review (`38c784b`):
  confirmed the `resolution=merge-duplicates` request omits `chat_sync_enabled`,
  so PostgREST leaves existing consent untouched on conflict and new profiles
  take the database default of `false`. Added request-payload and older-schema
  decoding regression tests. `git diff --check` and the migration generator
  check passed; Android tests and live PostgREST behavior remain unverified.
- 2026-12-15 — Android CI failure diagnosis/fix (`b6f8b78`): the attached
  build log for run 49844742700 showed unresolved `createFlow` and two
  unqualified `JSON_MEDIA_TYPE` references in chat sync. Added the Room flow
  import and qualified both constants through `ProfileAndConfigRepository`.
  Follow-up runs 49848266539 and 49854683563 (on this audit commit) both failed
  at `Assemble debug APK`; `gh run view --log-failed` and
  `gh run download --name build-logs` returned EOF. The unit-test job was
  skipped, so no new Android source/test verification resulted.
- 2026-12-15 — Phase 4 Android Kotlin/Compose static audit: reviewed all 24
  changed Android main/test/resource files in `ef58422..HEAD`; `c00b5cd` itself
  changes only this progress document. Rechecked imports, package names, real
  declarations/signatures/visibility, Room and Compose/Material 3 calls, icon
  dependency availability, string references, and changed tests against source.
  Added Robolectric to the new connector deep-link test so `Uri.parse` runs in
  the local Android test environment. XML parsing (942 resource XML files),
  duplicate resource-name checks, all 400 changed-file `R.string` references,
  and `git diff --check` passed. No additional Kotlin/Compose compiler error
  was established. Gradle and Android tests were not run because no JDK is
  available; CI run 49854683563 still failed at APK assembly and its detailed
  error could not be retrieved.
- 2026-12-15 — Replace unresolved Room `createFlow` (`94a9e26`): changed
  chat-sync invalidation watching to a `callbackFlow<Set<String>>` backed by
  `InvalidationTracker.Observer` and `awaitClose`, with explicit invalidation
  and collector parameter types. Confirmed callbackFlow/awaitClose usage in
  `ScheduledTaskStore.kt`; no tests reference `ChatCloudSyncRepository` or
  `createFlow`. `git diff --check` passed. CI run 49864605575 on `373bf52`
  successfully assembled the debug APK; the unit-test job was skipped.
- 2026-12-15 — Unified manual MCP and Browse Connectors discovery (`754c3b8`):
  registered native `mcp_*` tools from local CLI and enabled cloud connectors,
  added sanitized per-source status plus `mcp_status`, mapped Local Office to
  Trio's native file tools, and retained approval cards with live schema checks
  (including broker `approval_required` retry). OAuth success now enables the
  matching catalog connector when possible and distinguishes a still-disabled
  result. Added CLI quoting/parsing, approval-policy, and OAuth enablement-plan
  tests. Static audit passed: 942 resource XML files parsed, no duplicate
  values resources, all `R.string` references resolve in 12 changed/new
  Kotlin/Java files, and `git diff --check` clean. The required push triggered
  CI run 50227691930, which assembled the debug APK successfully; its
  non-blocking unit-test job was skipped. No Gradle/tests ran locally, and no
  device, live OAuth, or MCP broker run was performed. Next: execute Android
  tests/device and live connector verification in an enabled environment.
