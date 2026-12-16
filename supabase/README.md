# Trio Supabase backend (schema and Edge Functions)

This folder contains the Supabase schema and server-side Edge Functions. The Android app lives under `src/android/`, and the standalone static administrator site lives in `admin-panel/`. The database is the single source of truth for the app and admin panel. Row-level security (RLS), the `SECURITY DEFINER` helpers below, and authenticated Edge Functions form the backend boundary. A browser or mobile client must never receive the Supabase service-role key or a provider API key.

## Files and applying the schema

- `migrations/0001_core_schema.sql` — tables, indexes, timestamps, and seed rows.
- `migrations/0002_security_functions.sql` — `is_admin()`, `get_my_quota()`, `record_usage()`, and their grants.
- `migrations/0003_rls_policies_and_grants.sql` — RLS policies and explicit API-role privileges.
- `migrations/0004_storage_and_retention.sql` — private Storage bucket and optional `pg_cron` retention jobs.
- `migrations/0005_custom_admin_models.sql` — global and per-user custom model endpoint settings, plus model-catalog endpoint metadata.
- `migrations/0006_chat_sync_conflict_metadata.sql` — stable chat/message upsert keys and message conflict metadata.
- `migrations/0007_separate_chat_sync_consent.sql` — dedicated transcript-sync consent and matching write policies, independent of profile sync.
- `functions/llm-proxy/index.ts` — authenticated, quota-limited proxy for built-in providers and admin-configured OpenAI-compatible endpoints.
- `functions/admin-fetch-models/index.ts` — admin-only model-list fetcher for custom HTTPS endpoints; provider keys remain server-side and redirects are rejected.
- `functions/oauth-google/index.ts` and `functions/oauth-microsoft/index.ts` — JWT-authenticated OAuth start/exchange/status/disconnect with signed state and encrypted tokens.
- `functions/mcp-broker/index.ts` — suspended-user/connector-gated built-in Google and Microsoft tools plus HTTPS-only remote MCP JSON-RPC, approval enforcement, and declared-header forwarding.
- `functions/admin-list-users/index.ts`, `functions/admin-suspend-user/index.ts`, and `functions/admin-delete-user-data/index.ts` — admin-only user listing, status/quota/model updates, and account/data deletion.
- `functions/_shared/cors.ts` and `functions/_shared/supabase.ts` — reusable helper sources for CLI deployments; Dashboard-ready functions inline the helpers they need.
- `build_apply_all.py` — generates `apply_all.sql`; run `python3 supabase/build_apply_all.py --check` from the repository root to confirm it matches the migrations.
- `apply_all.sql` — the seven migrations concatenated in order, with no local-file include commands. Paste this file **once** into the Supabase SQL Editor. Do not paste both `apply_all.sql` and the individual migrations in the same run.

To regenerate the paste-once file after editing a migration, run `python3 supabase/build_apply_all.py`; to check it without changing files, run `python3 supabase/build_apply_all.py --check`. The DDL is designed to be re-runnable: tables and indexes use `IF NOT EXISTS`, policies and triggers are dropped before recreation, functions are replaced, and seed rows use `ON CONFLICT DO NOTHING`. Existing admin-edited settings and catalog rows are therefore not overwritten by a repeat run.

### Upgrade an existing project with migration 0005

If migrations 0001–0004 have already been applied, open **SQL Editor** → **New query** in Supabase Dashboard and run this migration once. It is safe to run again; it only adds missing columns. New projects can use the updated `apply_all.sql` instead.

```sql
ALTER TABLE public.app_config
    ADD COLUMN IF NOT EXISTS chat_base_url text NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS chat_api_key_secret text NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS agent_base_url text NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS agent_api_key_secret text NOT NULL DEFAULT '';

ALTER TABLE public.user_admin_state
    ADD COLUMN IF NOT EXISTS override_chat_model text,
    ADD COLUMN IF NOT EXISTS override_chat_base_url text,
    ADD COLUMN IF NOT EXISTS override_chat_api_key_secret text,
    ADD COLUMN IF NOT EXISTS override_agent_model text,
    ADD COLUMN IF NOT EXISTS override_agent_base_url text,
    ADD COLUMN IF NOT EXISTS override_agent_api_key_secret text;

ALTER TABLE public.model_catalog
    ADD COLUMN IF NOT EXISTS base_url text NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS api_key_secret text NOT NULL DEFAULT '';
```

These columns store endpoint URLs, model IDs, and **secret names only**; never put provider key values in SQL or tables. Add key values under **Edge Functions** → **Secrets** as described below.

### Upgrade an existing project with migrations 0006 and 0007

If migrations 0001–0005 have already been applied, run `0006_chat_sync_conflict_metadata.sql` and then `0007_separate_chat_sync_consent.sql` from **SQL Editor**, in that order. Both files are idempotent; do not run the same migration twice in parallel. New projects can apply the updated `apply_all.sql` once.

Migration 0006 adds the unique `(user_id, local_id)` upsert indexes and message `updated_at`/`sort_order` metadata used by chat reconciliation. Migration 0007 adds `user_profiles.chat_sync_enabled` with a default of `false` and changes chat/message insert/update RLS policies to require that dedicated consent. It does not copy `cloud_sync_enabled`: each user must separately opt in to syncing chat titles and message transcripts from Trio Settings. Owner reads and deletes remain available when chat sync is off.

## Beginner setup from a phone browser

1. Open [Supabase Dashboard](https://supabase.com/dashboard) in your phone browser, sign in, and create or open the Trio project. Wait until the project is ready.
2. Open [`supabase/apply_all.sql` on this branch](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/apply_all.sql). In GitHub's file view, choose **Raw**, then use the browser's select/copy controls to copy the entire SQL file.
3. Return to the Supabase project. Open **SQL Editor** → **New query**, paste the whole file, and tap **Run once**. A `pg_cron` notice is not a schema failure; see step 6. The SQL Editor runs the file in one transaction and rolls everything back if a statement errors, so after correcting the issue it is safe to rerun the complete file. If it errors, note the full error and the SQL Editor line/statement, then send both before retrying.
4. In **Table Editor**, confirm the tables exist: `user_profiles`, `oauth_connections`, `sync_mappings`, `app_config`, `chats`, `messages`, `app_logs`, `admins`, `user_admin_state`, `model_catalog`, `connector_catalog`, `user_connectors`, `model_usage_daily`, and `admin_audit_log`. `app_config` should have its one seeded row (`id = 1`).
5. Ensure your owner account has signed in once through an auth client configured for this Supabase project, so it has a row in `auth.users`. This schema does not create a sign-in screen or configure an auth provider. If you do not yet have an auth client, create a user in **Authentication** → **Users** (or wait until the future client is available). Find that user's UUID in the Users list, then run this in **SQL Editor** after replacing the UUID:

   ```sql
   INSERT INTO public.admins (user_id)
   VALUES ('PASTE-YOUR-AUTH-USER-UUID-HERE'::uuid)
   ON CONFLICT (user_id) DO NOTHING;
   ```

   An email-based alternative is:

   ```sql
   INSERT INTO public.admins (user_id)
   SELECT id
   FROM auth.users
   WHERE email = 'REPLACE-WITH-THE-EMAIL-YOU-SIGNED-IN-WITH'
   ON CONFLICT (user_id) DO NOTHING;
   ```

   Confirm that exactly your intended account was added:

   ```sql
   SELECT a.user_id, u.email
   FROM public.admins AS a
   JOIN auth.users AS u ON u.id = a.user_id;
   ```

   Do not expose the `admins` table to normal clients. Its RLS is on and it intentionally has no client policies or API-role table grants.
6. For automatic cleanup, open **Database** → **Extensions**, search for **pg_cron**, and enable it if available on your project. If it was unavailable when the SQL ran, paste/run `apply_all.sql` again after enabling it; the named jobs are re-scheduled idempotently. The jobs delete `app_logs` older than 30 days and `model_usage_daily` rows older than 90 days. If your Dashboard menu labels differ, use the Dashboard's Extensions page and search for `pg_cron`.
7. Optionally verify the jobs in **SQL Editor**:

   ```sql
   SELECT jobname, schedule, command
   FROM cron.job
   WHERE jobname IN ('trio-app-logs-retention', 'trio-model-usage-retention')
   ORDER BY jobname;
   ```

   If the `cron` schema or `cron.job` is missing, pg_cron is not enabled; the schema still applies, but retention will not run until the extension is enabled and the migration is re-run.
8. Set hard monthly spend limits and budget alerts in **each AI provider's own dashboard** before enabling paid model traffic. Database quotas and the proxy kill switch are not a substitute for provider-side billing limits.

### If you see error 42501

If the error says `must be owner of table objects`, make sure you copied the latest `apply_all.sql` from this branch. The Storage migration does not alter, grant/revoke, comment on, index, or create triggers on Supabase-owned Storage tables; Supabase already enables RLS on `storage.objects`. It only inserts the private bucket with `ON CONFLICT DO NOTHING` and creates the bucket-scoped user-folder policies. The SQL Editor transaction rolls back on failure, so after fixing the reported issue rerun the full `apply_all.sql` once. If the error remains, send the complete error text and the SQL Editor line/statement that failed; do not send project secrets.

## `llm-proxy` Edge Function: secrets and deployment

`functions/llm-proxy/index.ts` accepts authenticated OpenAI-style `POST` chat-completion requests and returns JSON or server-sent events. The request includes `messages`, optional `mode` (`chat` or `agent`, default `chat`), and optional `model`, `stream`, `temperature`, `max_tokens`, `tools`, and `tool_choice`. The function verifies the caller's bearer token, checks `app_config.id = 1` (`proxy_enabled`), suspension and UTC-day quotas, and records completed usage with `record_usage()`. It routes `google:`/`gemini:`, `openai:`, `anthropic:`, and `openrouter:` models; Gemini and Anthropic replies are converted to OpenAI Chat Completions JSON/SSE. In each mode, nonblank per-user `user_admin_state` overrides are resolved before `app_config`; when a mode has an admin-configured custom `base_url`, the proxy sends OpenAI-compatible JSON/SSE to that endpoint.

### Add provider secrets from a phone browser

1. Open the project in [Supabase Dashboard](https://supabase.com/dashboard), then open **Edge Functions** → **Secrets** (in some Dashboard layouts this is under **Project Settings** → **Edge Functions**).
2. Add each provider secret that your configured models or fallbacks will use. The secret name must match exactly:
   - `GEMINI_API_KEY` — Google Gemini (also used by the default `google:gemini-2.5-flash` model).
   - `OPENAI_API_KEY` — OpenAI.
   - `ANTHROPIC_API_KEY` — Anthropic.
   - `OPENROUTER_API_KEY` — OpenRouter.
3. Paste the provider key into the Dashboard's **secret value** field and save. Keep it only in Edge Function Secrets—never put it in SQL Editor, `app_config`, `model_catalog`, app settings, source code, GitHub variables, or a message. Add only keys for providers you intend to use. Do not send anyone a screenshot showing secret values.
4. The function also reads `SUPABASE_URL`, `SUPABASE_ANON_KEY`, and `SUPABASE_SERVICE_ROLE_KEY` from the Edge Function environment. Supabase supplies these project values to deployed functions; verify they are available under the project's Edge Function secrets if authentication or database access reports a missing server setting. Never expose the service-role key to the phone/browser app.

### Configure models and deploy

**Dashboard single-file rule:** Every Edge Function's `index.ts` must be self-contained and import external dependencies only from `https://...` or `jsr:...` URLs. Inline any local shared helpers; do not use `./` or `../` file imports. This keeps each function deployable by pasting its single `index.ts` into the Supabase Dashboard editor from a phone browser. Keep `functions/_shared/` in the repository for future CLI use, but do not import it from a Dashboard-ready `index.ts`.

1. In **Table Editor** → `app_config`, keep `proxy_enabled` false until secrets and provider-side spending limits are ready. Set `chat_model` and/or `agent_model` to a `provider:model_id` value, for example `google:gemini-2.5-flash` or `openai:gpt-4o-mini`. The selected mode setting takes precedence over a request's `model`. If the mode setting is blank, a supplied request model must have an enabled `model_catalog` row for that mode or the request is rejected; when no request model is supplied, the default is `google:gemini-2.5-flash`.
2. If using retries, set `fallback_models` to a JSON array of at most two identifiers, e.g. `["openrouter:google/gemini-2.5-flash","openai:gpt-4o-mini"]`. These are identifiers only, not secrets. Fallbacks are attempted only after an upstream HTTP 429 or 5xx response. Seed catalog entries are disabled examples; enable a catalog row before allowing clients to select it as their request model. Mode-configured and fallback models are admin-controlled values.
3. For a phone-browser deploy, open this branch's [`llm-proxy/index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/llm-proxy/index.ts) in GitHub, choose **Raw**, and copy the complete file. In Supabase Dashboard, open **Edge Functions** → **Deploy a new function**, name it `llm-proxy`, paste the code into its `index.ts`, and deploy. This `index.ts` includes its CORS and Supabase helpers and has only a URL import, so no `_shared` files need to be copied.
4. Alternatively, deploy from a local terminal or a browser-based development workspace opened on this branch:

   ```sh
   supabase functions deploy llm-proxy --project-ref YOUR_PROJECT_REF
   ```

   The project ref is shown in **Project Settings** → **General**. Authenticate the CLI to your Supabase account in that environment; never paste a CLI access token or a provider key into this chat or the repository. The CLI deploys the same self-contained function file; `_shared/` remains available for future CLI-first functions.
5. After deployment, use **Edge Functions** → `llm-proxy` to confirm it is deployed. Its URL is `https://YOUR_PROJECT_REF.supabase.co/functions/v1/llm-proxy`. Send requests from a signed-in app/session with `Authorization: Bearer <user access token>`, `apikey: <Supabase anon key>`, and `Content-Type: application/json`, plus a body such as:

   ```json
   {
     "mode": "chat",
     "messages": [{"role": "user", "content": "Hello"}],
     "stream": false,
     "max_tokens": 512
   }
   ```

   For streaming, set `"stream": true`; the response is OpenAI-style `text/event-stream` data ending in `data: [DONE]`. The function returns sanitized OpenAI-shaped errors and logs only short error summaries—never prompts, provider tokens, or API keys. Turn `app_config.proxy_enabled` on only after a successful authenticated test. For a phone-only setup, keep secrets in the Dashboard and deploy by pasting the self-contained `index.ts` into the Dashboard editor; the CLI command is optional.

### Custom OpenAI-compatible endpoints

When a mode's `chat_base_url` or `agent_base_url` is blank, `llm-proxy` keeps the built-in `provider:model_id` routing. For a custom endpoint, set the matching `base_url` to an HTTPS API base such as `https://api.example.com/v1`; the proxy appends `/chat/completions`. Set `chat_model` or `agent_model` to the provider's raw model ID (for example, `some-model-v2`); no `provider:` prefix is needed for this route.

Global settings live in `app_config`: `chat_model`, `chat_base_url`, and `chat_api_key_secret`, or the corresponding `agent_*` fields. Per-user values live in `user_admin_state` as `override_chat_model`, `override_chat_base_url`, and `override_chat_api_key_secret`, or the corresponding `override_agent_*` fields. Each nonblank per-user field overrides only that global field; NULL/empty values inherit the global setting. Admins manage these fields; ordinary request JSON cannot supply a `base_url` or secret name. The proxy validates custom URLs as HTTPS and sends custom model requests using the OpenAI-compatible JSON/SSE format.

`api_key_secret` is an **environment variable name**, not an API key. Put the key value in **Supabase Dashboard** → **Edge Functions** → **Secrets**. A custom endpoint uses `OPENAI_API_KEY` when its configured secret name is blank. Built-in routes continue using `GEMINI_API_KEY`, `OPENAI_API_KEY`, `ANTHROPIC_API_KEY`, or `OPENROUTER_API_KEY` by default; mode-level `*_api_key_secret` values may select a different server-side secret name. `model_catalog.base_url` and `model_catalog.api_key_secret` are available for admin-managed custom catalog entries; these columns also store only the endpoint and secret name, never a key value.

### Admin model-fetcher request

`admin-fetch-models` verifies the Supabase user JWT and `public.is_admin()` before contacting a provider. The Admin Panel sends the base URL and optional **secret name**—never the key value:

```http
POST https://YOUR_PROJECT_REF.supabase.co/functions/v1/admin-fetch-models
Authorization: Bearer <signed-in-admin-access-token>
apikey: <Supabase anon/publishable key>
Content-Type: application/json
```

```json
{
  "base_url": "https://api.example.com/v1",
  "api_key_secret": "CUSTOM_PROVIDER_API_KEY"
}
```

Omit `api_key_secret` to use `OPENAI_API_KEY`. The function reads the secret from `Deno.env`, calls `GET <base_url>/models` with `Authorization: Bearer <secret>`, and returns a normalized list:

```json
{
  "models": [
    { "id": "some-model-v2", "label": "Some Model v2" }
  ]
}
```

It accepts OpenAI `{ "data": [{ "id": "..." }] }` and Gemini `{ "models": [{ "name": "...", "displayName": "..." }] }` responses. Invalid/expired JWTs receive 401; authenticated non-admins receive 403. The API key value is never returned to the browser.

### Phone-browser migration and Edge Function deployment

For an existing project, apply migration 0005 using the SQL snippet in **Upgrade an existing project with migration 0005** above (or copy [`0005_custom_admin_models.sql`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/migrations/0005_custom_admin_models.sql) from its **Raw** view into **SQL Editor** and tap **Run**). Do this before redeploying the proxy because the new function reads the added columns. New projects can apply the updated `apply_all.sql` once.

Then, in Supabase Dashboard:

1. Open **Edge Functions** → **Secrets** and add the chosen custom provider key under the exact secret name used in the settings/catalog. Keep the key value here only.
2. Open **Edge Functions** → create or open `admin-fetch-models`. In GitHub, open [`admin-fetch-models/index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/admin-fetch-models/index.ts), choose **Raw**, copy the complete file, paste it into the Dashboard editor, and deploy/update. It is self-contained and has no relative imports.
3. Open `llm-proxy` and replace its `index.ts` with the current complete [`llm-proxy/index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/llm-proxy/index.ts) from the **Raw** view, then deploy/update it as well. This keeps the deployed function aligned with the migration and admin-configured routing.
4. Set the desired global `app_config` fields or per-user `user_admin_state` overrides using the admin panel. For custom endpoints, enter an HTTPS base URL and raw model ID. Never put an API key value in the browser request, SQL, or either table.

Daily quotas use `user_admin_state` overrides or `app_config` defaults and `model_usage_daily`'s UTC date. Input tokens are estimated before a call to cap `max_tokens`; actual provider usage is recorded on completion. Since there is no token-reservation RPC in the schema, simultaneous requests can race past a daily limit by a small amount. `record_usage()` records `p_cost = 0` until a pricing table is added; set hard spending limits and alerts at each provider as well.

## Admin panel architecture

The standalone administrator site is in `admin-panel/` (`index.html`, `styles.css`, and `app.js`); it has no build step or remote script/font dependency and can be hosted as static files over HTTPS. Enter the Supabase project URL and public/anon key at sign-in. It uses Supabase Auth and verifies the signed-in user with `public.is_admin()`; the initial owner is added manually as in step 5. The temporary project config and auth session are held in tab-scoped `sessionStorage`. Provider API key values are never entered, stored, or displayed by the panel—only server-side secret variable names are used. `service_role` bypasses RLS, so its key must never be put in the static site's JavaScript, HTML, build variables, or browser requests.

Model and connector catalog changes use the signed-in user's JWT and RLS-protected tables. Privileged Auth/storage operations—especially suspending or deleting a user—go through server-side Edge Functions. The site calls the function with the user's session; each admin function verifies the caller's JWT and `is_admin()` before using any server-held privileges. Never perform a service-role operation directly from the website.

Implemented in this repository:

- `llm-proxy` — authenticated chat/agent routing to built-in providers or admin-configured OpenAI-compatible endpoints, with quota/kill-switch enforcement, usage recording, and sanitized failure logging.
- `admin-fetch-models` — JWT- and `is_admin()`-guarded model discovery using a server-side provider secret; secret values never reach the browser.
- `admin-list-users`, `admin-suspend-user`, and `admin-delete-user-data` — paginated user/profile/admin-state/usage listing, audited status/quota/model changes, and account/data removal.
- `admin-panel/` — standalone static sign-in, overview, paginated user management, model catalog, and connector marketplace UI; privileged operations remain behind checked Edge Functions.
- `oauth-google` and `oauth-microsoft` — signed-state OAuth flows with AES-256-GCM token storage in `oauth_connections`.
- `mcp-broker` — gated Google/Microsoft Workspace tools and HTTPS-only remote MCP JSON-RPC, with write approvals and schema-checked transient header forwarding.

Provider API keys, OAuth client secrets, and the OAuth encryption key belong only in Supabase Edge Function secrets. OAuth tokens are stored as ciphertext in `oauth_connections`; OAuth functions never return access or refresh tokens. Do not put keys, tokens, passwords, or header values in `app_config`, catalog tables, `user_connectors.config`, or Git. Deployment and request contracts for the six Part 3B functions follow below.

## Phase 2 Part 3B Edge Functions

All six Part 3B functions are self-contained `index.ts` files: they use only HTTPS/`jsr:` imports and no relative imports. They accept `POST` JSON and CORS `OPTIONS`; send the signed-in user's Supabase access token in `Authorization`, the public anon/publishable key in `apikey`, and never send a service-role key from a browser or phone.

### Phone-browser secrets and deployment for all six functions

1. Open the Trio project in [Supabase Dashboard](https://supabase.com/dashboard) on your phone, then open **Edge Functions** → **Secrets**. Add these exact names; paste values only in the secret-value form:
   - `OAUTH_ENCRYPTION_KEY` — a cryptographically random value with at least 32 UTF-8 bytes. The OAuth functions derive separate HMAC/AES keys from it. Keep a secure copy and do not rotate it without first migrating every stored OAuth token; an uncoordinated change makes existing ciphertext unreadable.
   - `GOOGLE_OAUTH_CLIENT_ID` and `GOOGLE_OAUTH_CLIENT_SECRET` — the Google OAuth client.
   - `MS_OAUTH_CLIENT_ID` and `MS_OAUTH_CLIENT_SECRET` — the Microsoft Entra application/client.
   Supabase supplies `SUPABASE_URL`, `SUPABASE_ANON_KEY`, and `SUPABASE_SERVICE_ROLE_KEY` to deployed Edge Functions. Confirm the server-side values exist if the Dashboard reports a missing environment setting; never copy the service-role value into app/browser code.
2. In the Google and Microsoft provider consoles, create/configure OAuth clients, enable the requested APIs/permissions, and make the app/provider callback agree on the exact `trio://oauth/callback` redirect. The functions reject a different redirect URI. Select the provider's supported installed/mobile redirect configuration; provider consoles can have client-type-specific URI requirements. Google needs Drive, Sheets, Gmail, and Calendar APIs enabled. Microsoft needs delegated `User.Read`, `Files.ReadWrite`, `Mail.ReadWrite`, `Mail.Send`, and `Calendars.ReadWrite` permissions; grant consent if the tenant requires it. Google OAuth Testing-mode refresh tokens may expire after seven days.
3. For each function in the list below, open its linked file in GitHub on this branch, choose **Raw**, copy the entire file, then return to Supabase Dashboard → **Edge Functions**. Create or open the function using the exact slug shown, paste the complete source into `index.ts`, and tap **Deploy/Update**. Repeat for all six; do not paste `_shared` files.
   - `oauth-google` — [`index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/oauth-google/index.ts)
   - `oauth-microsoft` — [`index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/oauth-microsoft/index.ts)
   - `mcp-broker` — [`index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/mcp-broker/index.ts)
   - `admin-list-users` — [`index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/admin-list-users/index.ts)
   - `admin-suspend-user` — [`index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/admin-suspend-user/index.ts)
   - `admin-delete-user-data` — [`index.ts`](https://github.com/Sadab-Munshi/Trio/blob/arena/ec84650f-trio/supabase/functions/admin-delete-user-data/index.ts)
4. From the signed-in app/admin session, call the deployed function URL `https://YOUR_PROJECT_REF.supabase.co/functions/v1/FUNCTION_SLUG` with `Authorization: Bearer <user-access-token>`, `apikey: <anon-or-publishable-key>`, and `Content-Type: application/json`. Keep user tokens private too. Test status/list operations first; do not test deletion against a real account. A missing/expired JWT returns 401; the three admin functions return 403 for non-admin users.

### OAuth function contracts

Both endpoints require a valid signed-in user JWT. They bind signed state to that user, provider, redirect, and a short expiry. The callback returns an authorization `code` and `state` to the app, and the app sends both back for exchange. Access and refresh tokens are encrypted with AES-256-GCM under `OAUTH_ENCRYPTION_KEY` and saved through `service_role` to the RLS-protected `oauth_connections` table. Raw tokens are never returned by any action.

`oauth-google` endpoint: `POST https://YOUR_PROJECT_REF.supabase.co/functions/v1/oauth-google`.

`oauth-microsoft` endpoint: `POST https://YOUR_PROJECT_REF.supabase.co/functions/v1/oauth-microsoft`.

The action contract is the same for both functions:

```json
{"action":"start","redirect_uri":"trio://oauth/callback"}
```

Returns `authorization_url`, signed `state`, and `expires_in`. Open that URL in the browser. Google requests `openid email profile`, Drive file, Sheets, Gmail modify, and Calendar events scopes with offline access and consent. Microsoft requests `openid email profile offline_access User.Read Files.ReadWrite Mail.ReadWrite Mail.Send Calendars.ReadWrite`.

```json
{"action":"exchange","code":"<provider-code>","state":"<signed-state>","redirect_uri":"trio://oauth/callback"}
```

Returns only `{ "connected": true, "provider_email": "...", "expires_at": "..." }`; the provider tokens stay server-side. Signed state is bound to the user/provider/redirect and expires after ten minutes; the state is not stored server-side for one-time-use tracking, while provider authorization codes are single-use. State from another user/provider/redirect or an expired state is rejected. `redirect_uri` may be omitted to use the fixed callback, but if supplied it must exactly match.

```json
{"action":"status"}
```

Returns `connected`, `provider_email`, and `expires_at` only. To revoke the local stored connection, send `{ "action": "disconnect" }`; it removes the user's provider row and returns `{ "connected": false }`. Disconnect does not call the provider's remote revocation endpoint; revoke consent separately in Google/Microsoft account settings if required.

### `mcp-broker` contract

Endpoint: `POST https://YOUR_PROJECT_REF.supabase.co/functions/v1/mcp-broker`. The broker rejects suspended users, requires an enabled `connector_catalog` row, and rejects a user-specific `user_connectors` row when it is disabled. If no user-specific row exists, the enabled catalog entry is sufficient. Built-in Google/Microsoft calls decrypt and refresh the stored provider tokens server-side; the AES key derivation and `v1.<base64url-iv>.<base64url-ciphertext>` format match the OAuth functions. No access/refresh token is included in a broker response. Remote MCP URLs must be public HTTPS endpoints without URL credentials, query/fragment data, IP literals, or local/internal hostnames; redirects are rejected. For remote connectors using `header` or `bearer` auth, the app may send transient header values in `headers`; the broker validates them against the admin-declared `header_schema`, forwards them only to that connector, and does not persist or log them. Never include header values in the catalog or `user_connectors.config`.

List a connector's tools:

```json
{"action":"list_tools","connector_slug":"google-workspace"}
```

The response includes the connector slug, connection state for built-in OAuth connectors, and tool definitions/input schemas. Built-in slugs are `google-workspace` and `microsoft-365`. Google tools: `drive_search`, `sheets_read_range`, `sheets_write_range`, `gmail_search`, `gmail_send_draft`, `calendar_list_events`, `calendar_create_event`. Microsoft tools: `onedrive_search`, `excel_read_range`, `excel_write_range`, `outlook_search`, `outlook_send_draft`, `calendar_list_events`, `calendar_create_event`.

Call a listed tool:

```json
{"action":"call_tool","connector_slug":"google-workspace","tool_name":"drive_search","arguments":{"query":"quarterly plan","page_size":20}}
```

Write/send tools (`sheets_write_range`, `gmail_send_draft`, `calendar_create_event`, `excel_write_range`, `outlook_send_draft`) require explicit user approval in Trio before the app sets `arguments.confirmed: true`. Remote connectors use their catalog slug and MCP JSON-RPC `tools/list` / `tools/call`; before each remote call the broker re-fetches `tools/list` and requires top-level `confirmed: true` for mutating, destructive, explicitly approval-required, or unannotated tools. Only tools explicitly marked read-only and not otherwise classified as mutations can run without a card. The app shows the remote tool arguments in an Approve/Cancel card before sending a call.

### Admin function contracts

Each endpoint below requires both a valid Supabase user JWT and `public.is_admin() = true`. The initial administrator still has to be inserted into `public.admins` by the project owner as described in the phone-browser setup above.

`admin-list-users` — `POST https://YOUR_PROJECT_REF.supabase.co/functions/v1/admin-list-users` with `{"page":1,"per_page":50}`. `page` defaults to 1; `per_page` defaults to 50 and is capped at 100. The response contains a paginated `users` array with Auth identity, `profile` (or null), `admin_state` (or null), and `usage_today` (`requests`, input/output tokens, and estimated micro-USD cost for the current UTC day). `pagination` has `page`, `per_page`, `total` (null if the Auth API does not provide it), `has_more`, `next_page`, and `last_page`.

`admin-suspend-user` — `POST https://YOUR_PROJECT_REF.supabase.co/functions/v1/admin-suspend-user` with a required UUID `target_user_id` and required `status` (`active` or `suspended`), plus optional `reason`, `daily_request_limit`, `daily_token_limit`, and per-user model overrides: `override_chat_model`, `override_chat_base_url`, `override_chat_api_key_secret`, `override_agent_model`, `override_agent_base_url`, `override_agent_api_key_secret`. Omitted quota/model fields stay unchanged; a quota value of `null` restores the global default. Base URLs must be credential-free HTTPS URLs without query/fragment. `*_api_key_secret` fields hold environment variable names only—put the actual key value in Edge Function Secrets. The function writes `updated_by`/`updated_at` and inserts a `user.suspend` or `user.activate` audit row using the caller's JWT, as required by the schema's grants and RLS. The audit details include the applied status/reason/quota/model fields and secret-name selectors, never provider key values. When activating a user, an omitted `reason` clears the old reason.

`admin-delete-user-data` — `POST https://YOUR_PROJECT_REF.supabase.co/functions/v1/admin-delete-user-data` with `{"target_user_id":"<other-user-uuid>"}`. It blocks deleting the caller's own account. It removes objects below `trio-workspace-files/<target-user-uuid>/`, then hard-deletes the Auth user; the schema's `ON DELETE CASCADE` foreign keys remove that user's profiles, OAuth connections, chats/messages, logs, mappings, connector preferences, quota/admin state, and usage rows. It inserts the `user.delete` audit event with the caller's JWT because the schema intentionally grants no audit-log insert privilege to `service_role`. Success returns `deleted`, `target_user_id`, and `storage_objects_deleted`. If Storage listing/removal fails, the account deletion is not attempted; the function reports an error so an admin can retry. Audit history is retained rather than erased with the user.

## Schema and access summary

- `user_profiles`: a user can select, insert, and update only their own row; the update policy checks both the old and new `user_id`, so it cannot be changed. `cloud_sync_enabled` remains the profile-sync preference; `chat_sync_enabled` is a separate, default-off opt-in for chat titles and transcripts. Admins can additionally select all profiles.
- `oauth_connections`: RLS is enabled, there are no client policies, and API table grants are removed from `anon` and `authenticated`. Only `service_role` has table privileges.
- `sync_mappings`: owner-only CRUD.
- `app_config`: every authenticated user can read the singleton row; only admins can write it. Its global model IDs, custom base URLs, and API-key secret names configure chat/agent routing; API-key values remain in Edge Function Secrets. `enabled_connectors` remains as a compatibility field; `connector_catalog` is the source of truth.
- `chats` and `messages`: a user can read their own rows. Inserts and updates require their `user_profiles.chat_sync_enabled = true`; owners may still delete their own rows after switching chat sync off. The profile-level `cloud_sync_enabled` flag does not grant transcript-sync consent. A composite chat/user foreign key prevents messages being attached to another user's chat.
- `app_logs`: an authenticated user can insert only their own log and cannot read, update, or delete logs. Admins can read all logs.
- `admins`: RLS is enabled with no client policies or API-role grants. The project owner adds the first admin manually in SQL Editor.
- `user_admin_state`: users can read their own row; only admins can write. Missing rows mean active status and the global defaults; blank/null model override fields inherit each corresponding `app_config` field.
- `model_catalog` and `connector_catalog`: authenticated users can read enabled rows; admins have full table access. Model rows may include an admin-managed custom HTTPS `base_url` and a secret-name `api_key_secret` (never a key value). Model seeds are disabled examples. The three built-in connector rows are seeded enabled.
- `user_connectors`: owner-only CRUD; config is for non-secret settings only. Custom MCP secrets stay on-device or are stored encrypted by an Edge Function, never in plaintext here.
- `model_usage_daily`: users can read their own daily rows and admins can read all rows. There are no authenticated write policies or write grants; `record_usage()` is executable only by `service_role`.
- `admin_audit_log`: admins can read and insert rows only when `admin_id = auth.uid()`; API roles have no update or delete grant/policy.
- Storage bucket `trio-workspace-files` is private. Its object policies require the first path segment to equal the caller's UUID, e.g. `<auth.uid()>/document.bin`.

`get_my_quota()` returns one row for the caller only: effective daily request/token limits, UTC-day request and token usage, the `est_cost_micro_usd` counter, active/suspended status, and the global `proxy_enabled` switch. Per-user non-null limits override `app_config` defaults. `record_usage()` atomically increments UTC-day counters and rejects negative values. The `llm-proxy` Edge Function enforces the configured status, limits, and kill switch before calling a provider; `proxy_enabled = false` blocks new proxy requests. The current proxy writes zero estimated cost because no per-model pricing table exists yet.

## Cost safety

The project owner pays for provider usage. Before enabling the proxy, set a **hard monthly spending limit** and **budget alerts** in every AI provider dashboard that may be used. Keep provider keys only in Supabase secrets. The proxy's daily quotas, usage counters, and global kill switch are safeguards, not provider billing caps and not a substitute for a hard provider-side limit. Review Supabase's own billing/usage limits separately as well.

## Verification checklist

Run structural checks in SQL Editor as the project owner:

```sql
SELECT tablename, rowsecurity
FROM pg_catalog.pg_tables
WHERE schemaname = 'public'
  AND tablename IN (
    'user_profiles', 'oauth_connections', 'sync_mappings', 'app_config',
    'chats', 'messages', 'app_logs', 'admins', 'user_admin_state',
    'model_catalog', 'connector_catalog', 'user_connectors',
    'model_usage_daily', 'admin_audit_log'
  )
ORDER BY tablename;
```

Every listed `rowsecurity` value should be `true`. To exercise the policies as a **normal non-admin** user from SQL Editor, first create/sign in that user and copy its UUID. Create a second test user, then—while still using the SQL Editor as the project owner—ensure the second user has a profile row for the cross-user check:

```sql
INSERT INTO public.user_profiles (user_id, email, display_name)
SELECT id, email, 'RLS test fixture'
FROM auth.users
WHERE id = 'OTHER_USER_UUID'::uuid
ON CONFLICT (user_id) DO NOTHING;
```

Replace the UUID in that statement with the second user's real Auth UUID. Then replace both UUID placeholders in the test script below. Run the whole block, then `ROLLBACK`; do not run it as an administrator, because administrators are intentionally allowed to write/read more.

```sql
BEGIN;
SET LOCAL ROLE authenticated;
SELECT set_config('request.jwt.claim.sub', 'NORMAL_USER_UUID', true);
SELECT set_config('request.jwt.claim.role', 'authenticated', true);
SELECT set_config(
  'request.jwt.claims',
  '{"sub":"NORMAL_USER_UUID","role":"authenticated"}',
  true
);

-- A real other user's profile must exist first; this must return 0.
SELECT count(*) AS other_user_profiles_visible
FROM public.user_profiles
WHERE user_id = 'OTHER_USER_UUID'::uuid;

DO $rls_checks$
DECLARE
    denied boolean;
    changed_rows bigint;
BEGIN
    -- app_config: a normal user has SELECT but cannot update the singleton.
    denied := false;
    BEGIN
        UPDATE public.app_config
        SET proxy_enabled = NOT proxy_enabled
        WHERE id = 1;
        GET DIAGNOSTICS changed_rows = ROW_COUNT;
        denied := changed_rows = 0;
    EXCEPTION WHEN insufficient_privilege THEN
        denied := true;
    END;
    IF NOT denied THEN RAISE EXCEPTION 'FAIL: normal user wrote app_config'; END IF;
    RAISE NOTICE 'PASS: app_config write denied';

    -- model_catalog: RLS rejects inserts for non-admins.
    denied := false;
    BEGIN
        INSERT INTO public.model_catalog (provider, model_id, display_name, enabled)
        VALUES ('rls-probe', 'rls-probe', 'RLS probe', false);
    EXCEPTION WHEN insufficient_privilege THEN
        denied := true;
    END;
    IF NOT denied THEN RAISE EXCEPTION 'FAIL: normal user wrote model_catalog'; END IF;
    RAISE NOTICE 'PASS: model_catalog write denied';

    -- connector_catalog: RLS rejects inserts for non-admins.
    denied := false;
    BEGIN
        INSERT INTO public.connector_catalog
            (slug, name, category, kind, auth_type, enabled)
        VALUES
            ('rls-probe-' || pg_catalog.gen_random_uuid()::text,
             'RLS probe', 'test', 'builtin_local', 'none', false);
    EXCEPTION WHEN insufficient_privilege THEN
        denied := true;
    END;
    IF NOT denied THEN RAISE EXCEPTION 'FAIL: normal user wrote connector_catalog'; END IF;
    RAISE NOTICE 'PASS: connector_catalog write denied';

    -- user_admin_state: only admins can insert/update/delete.
    denied := false;
    BEGIN
        INSERT INTO public.user_admin_state (user_id, status)
        VALUES (auth.uid(), 'active');
    EXCEPTION WHEN insufficient_privilege THEN
        denied := true;
    END;
    IF NOT denied THEN RAISE EXCEPTION 'FAIL: normal user wrote user_admin_state'; END IF;
    RAISE NOTICE 'PASS: user_admin_state write denied';

    -- model_usage_daily: authenticated has SELECT only; no write grant/policy.
    denied := false;
    BEGIN
        INSERT INTO public.model_usage_daily (user_id, day)
        VALUES (auth.uid(), (pg_catalog.now() AT TIME ZONE 'UTC')::date);
    EXCEPTION WHEN insufficient_privilege THEN
        denied := true;
    END;
    IF NOT denied THEN RAISE EXCEPTION 'FAIL: normal user wrote model_usage_daily'; END IF;
    RAISE NOTICE 'PASS: model_usage_daily write denied';

    -- record_usage(): EXECUTE is granted only to service_role.
    denied := false;
    BEGIN
        PERFORM public.record_usage(auth.uid(), 1, 1, 1, 1);
    EXCEPTION WHEN insufficient_privilege THEN
        denied := true;
    END;
    IF NOT denied THEN RAISE EXCEPTION 'FAIL: normal user called record_usage'; END IF;
    RAISE NOTICE 'PASS: record_usage call denied';

    -- oauth_connections: no client table grants and no client RLS policies.
    denied := false;
    BEGIN
        PERFORM 1 FROM public.oauth_connections LIMIT 1;
    EXCEPTION WHEN insufficient_privilege THEN
        denied := true;
    END;
    IF NOT denied THEN RAISE EXCEPTION 'FAIL: normal user read oauth_connections'; END IF;
    RAISE NOTICE 'PASS: oauth_connections read denied';
END;
$rls_checks$;

-- These counts should all be zero for a known OTHER_USER_UUID that has rows.
SELECT 'sync_mappings' AS table_name, count(*) AS visible_rows
FROM public.sync_mappings WHERE user_id = 'OTHER_USER_UUID'::uuid
UNION ALL
SELECT 'chats', count(*)
FROM public.chats WHERE user_id = 'OTHER_USER_UUID'::uuid
UNION ALL
SELECT 'messages', count(*)
FROM public.messages WHERE user_id = 'OTHER_USER_UUID'::uuid
UNION ALL
SELECT 'user_connectors', count(*)
FROM public.user_connectors WHERE user_id = 'OTHER_USER_UUID'::uuid
UNION ALL
SELECT 'model_usage_daily', count(*)
FROM public.model_usage_daily WHERE user_id = 'OTHER_USER_UUID'::uuid
UNION ALL
SELECT 'user_admin_state', count(*)
FROM public.user_admin_state WHERE user_id = 'OTHER_USER_UUID'::uuid;

ROLLBACK;
```

Expected results: the other-profile count and all cross-user counts are zero; the `DO` block completes and prints `PASS` notices. If a write unexpectedly succeeds, the `DO` block raises `FAIL`; immediately run `ROLLBACK` in SQL Editor. The transaction ensures a successful probe is not kept. The test requires a real non-admin account and an existing other-user profile; a zero count against an empty table alone does not prove row isolation. `oauth_connections` is tested separately because its API table grant is revoked, so the expected result is a caught permission error even when that table has no rows.

A normal user should also be able to call `public.get_my_quota()` and see only their own quota row. Do not test with the service-role key in a browser. For a production check, exercise the same operations through a signed-in user's Supabase session as well as this SQL Editor simulation.
