# Trio: agent guide
Read this file, then docs/agent/PROGRESS.md and docs/agent/DECISIONS.md,
before doing anything. Then run the sync check below.

## What this is
Trio: an Android-only AI agent app, forked from OpenMinis (GPL-3.0).
App ID and Kotlin package: com.sadabmunshi.trio. Jetpack Compose + Material 3,
single Gradle module :app under src/android/. Backend: Supabase.
Plan phases: 1 rebrand/CI (done), 2 Supabase backend, 3 onboarding and
workspace UI (Chat/Agent mode, Browse Connectors), 4 unified MCP, sync,
approval cards. Details in docs/agent/PROGRESS.md.

## Session start: sync check (always do this first)
1. git fetch origin
2. HEAD must equal origin/arena/ec84650f-trio and `git status` must be
   clean. If not: back up with `git diff HEAD > /tmp/stray.patch` and
   `git stash push -u`, then `git reset --hard origin/arena/ec84650f-trio`.
   Never restore the stash unless the owner asks.
3. Before each commit, run `git status` and `git diff --cached --stat` and
   stage only files that belong to the task.

## Working rules
- Work on the current branch; no new branches or PRs unless asked.
- One task at a time. Do only the task in the prompt.
- Commit with clear messages and push. After finishing a task, append a
  short entry to docs/agent/PROGRESS.md (what changed, commit hash, what
  is next) in the same push.
- You cannot run Gradle or the Android app here; CI builds on GitHub.
  Keep changes small, check imports and resource names by grep.
- Never put secrets in the repo: no API keys, tokens, keystores, service-role
  keys. AI provider keys and OAuth encryption keys live only in Supabase
  secrets or GitHub Secrets.
- If something is unclear, choose the simplest option and list it under
  "Assumptions" in your final report.

## Do not touch
- LICENSE and THIRD_PARTY_LICENSES.md (do not edit; the app shows them).
- src/shared/ and deps/rclone-mobile (Android build and tests use them).
- deps/proot submodule, ACRA crash capture, native crash logs, local
  usage tracking.
- The localhost OAuth callback filters in AndroidManifest.xml.
- File extension .minisbak (backup format; renaming loses compatibility).
- Compatibility names: guest paths /var/trio, trio-mcp-cli, the trio://
  deep-link scheme. Keep attribution "Based on OpenMinis (GPL-3.0)".

## Build and CI
- Workflow: .github/workflows/build-trio.yml; runs on workflow_dispatch,
  pushes to arena/ec84650f-trio, and v* tags. Debug APK unless all four signing
  secrets (TRIO_KEYSTORE_BASE64, TRIO_KEYSTORE_PASSWORD, TRIO_KEY_ALIAS,
  TRIO_KEY_PASSWORD) exist. Output artifact: trio-apk.
- docs-only and supabase-only pushes do not trigger APK builds.
- Unit tests are manual only (workflow_dispatch, run_unit_tests input);
  many inherited tests fail and are not yet fixed. They must never block
  the APK build.
- Pinned toolchain: JDK 17, Go 1.25.5 (GOTOOLCHAIN=local), NDK
  28.0.12433566, CMake 3.22.1, Gradle 8.11.1. gomobile and gobind are
  pinned to the version in deps/rclone-mobile/go.mod. Never use @latest.
  Do not run `gomobile init` (it fetches gobind@latest).
- Gradle memory flags are set in the workflow (Kotlin daemon 6g). Gradle
  calls retry only when logs match network or dependency-resolution markers;
  compile errors without those markers fail immediately.
- Native prep order: deps/build_proot.sh, scripts/prepare_android_sandbox.sh,
  deps/build_rclone_android.sh, copy rclone.aar to src/android/app/libs/.
- Regenerate the Android manual with
  `python3 scripts/manual/gen_manual.py --platform android --out src/android/manual`
  and run
  `python3 scripts/manual/gen_manual.py --check --platform android --out src/android/manual`
  whenever manual or route docs change.

## Supabase (folder: supabase/)
- supabase/migrations/*.sql are the source; supabase/apply_all.sql is the
  concatenation and must stay identical. The first SQL Editor run rolled
  back with 42501 on storage.objects; after that fix, the corrected
  apply_all.sql was run and completed successfully.
- The SQL Editor role does not own storage.objects: never ALTER storage
  tables; creating storage policies is fine. Never alter auth.* objects.
- RLS on every table. oauth_connections has no client policies (service
  role only). Admins are rows in public.admins, inserted manually.
- Android Auth pins `io.github.jan-tennert.supabase:auth-kt:3.0.3` and
  `io.ktor:ktor-client-okhttp:3.0.2`. Keep Kotlin 2.1.0, AGP 8.7.3,
  KSP 2.1.0-1.0.29, Room 2.6.1, and kotlinx-serialization 1.7.3 unchanged
  when updating Auth dependencies.
- The exact OAuth redirect is `trio://oauth/callback`. Email OTP uses a
  six-digit code and a 30-second resend UI cooldown; surface server throttling
  (including 429 responses) because it can require a longer wait.
- `SUPABASE_URL` and `SUPABASE_PUBLISHABLE_KEY` are optional public client
  config. If both are blank, Auth is disabled and the existing app launch flow
  remains available. If either is present, partial/invalid config or unavailable
  encrypted storage must fail closed at the Auth gate, not bypass sign-in. Never
  put a service-role key in the app.
- Persist sessions and PKCE verifiers only with fail-closed encrypted storage;
  never use the plaintext fallback for Auth credentials.
- Service-role actions go through Edge Functions that check is_admin()
  first. Planned: llm-proxy, admin-suspend-user, admin-delete-user-data,
  admin-list-users, oauth-google, oauth-microsoft, mcp-broker.
