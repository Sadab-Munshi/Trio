-- Trio Supabase schema: all numbered migrations concatenated in order.
-- Paste this complete file once into the Supabase SQL Editor.
-- Generated from supabase/migrations/*.sql; do not edit out of sync.

-- ============================================================================
-- BEGIN supabase/migrations/0001_core_schema.sql
-- ============================================================================

-- Trio Supabase schema: tables, indexes, timestamps, and seed catalog rows.
-- Safe to re-run; existing table data and edited seed rows are preserved.

CREATE TABLE IF NOT EXISTS public.user_profiles (
    user_id uuid PRIMARY KEY REFERENCES auth.users (id) ON DELETE CASCADE,
    email text,
    display_name text,
    terms_accepted_at timestamptz,
    privacy_accepted_at timestamptz,
    marketing_opt_in boolean NOT NULL DEFAULT false,
    cloud_sync_enabled boolean NOT NULL DEFAULT false,
    last_seen_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now()
);

CREATE TABLE IF NOT EXISTS public.oauth_connections (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
    provider text NOT NULL CHECK (provider IN ('google', 'microsoft')),
    provider_email text,
    encrypted_refresh_token text,
    encrypted_access_token text,
    expires_at timestamptz,
    scopes text,
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT oauth_connections_user_provider_key UNIQUE (user_id, provider)
);

CREATE TABLE IF NOT EXISTS public.sync_mappings (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
    ms_file_id text NOT NULL,
    ms_sheet_name text,
    google_file_id text NOT NULL,
    google_sheet_name text,
    last_synced_hash text,
    last_synced_at timestamptz
);

CREATE TABLE IF NOT EXISTS public.app_config (
    id integer PRIMARY KEY CHECK (id = 1),
    chat_model text NOT NULL DEFAULT '',
    agent_model text NOT NULL DEFAULT '',
    fallback_models jsonb NOT NULL DEFAULT '[]'::jsonb,
    min_app_version text NOT NULL DEFAULT '0.1.0',
    proxy_enabled boolean NOT NULL DEFAULT true,
    default_daily_request_limit integer NOT NULL DEFAULT 100
        CHECK (default_daily_request_limit >= 0),
    default_daily_token_limit bigint NOT NULL DEFAULT 500000
        CHECK (default_daily_token_limit >= 0),
    enabled_connectors jsonb NOT NULL DEFAULT '[]'::jsonb,
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now()
);

CREATE TABLE IF NOT EXISTS public.chats (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
    title text,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    local_id text,
    CONSTRAINT chats_id_user_id_key UNIQUE (id, user_id)
);

CREATE TABLE IF NOT EXISTS public.messages (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    chat_id uuid NOT NULL,
    user_id uuid NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
    role text NOT NULL,
    content jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    local_id text,
    CONSTRAINT messages_chat_owner_fkey
        FOREIGN KEY (chat_id, user_id)
        REFERENCES public.chats (id, user_id)
        ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS public.app_logs (
    id bigserial PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
    app_version text,
    mode text,
    model_used text,
    connector_used text,
    status text,
    error_summary text CHECK (pg_catalog.char_length(error_summary) <= 500),
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now()
);

CREATE TABLE IF NOT EXISTS public.admins (
    user_id uuid PRIMARY KEY REFERENCES auth.users (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS public.user_admin_state (
    user_id uuid PRIMARY KEY REFERENCES auth.users (id) ON DELETE CASCADE,
    status text NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'suspended')),
    reason text,
    daily_request_limit integer CHECK (daily_request_limit IS NULL OR daily_request_limit >= 0),
    daily_token_limit bigint CHECK (daily_token_limit IS NULL OR daily_token_limit >= 0),
    updated_by uuid REFERENCES auth.users (id) ON DELETE SET NULL,
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now()
);

CREATE TABLE IF NOT EXISTS public.model_catalog (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    provider text NOT NULL,
    model_id text NOT NULL,
    display_name text NOT NULL,
    role text NOT NULL DEFAULT 'both' CHECK (role IN ('chat', 'agent', 'both')),
    enabled boolean NOT NULL DEFAULT true,
    sort_order integer NOT NULL DEFAULT 0,
    notes text,
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT model_catalog_provider_model_key UNIQUE (provider, model_id)
);

CREATE TABLE IF NOT EXISTS public.connector_catalog (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    slug text NOT NULL UNIQUE,
    name text NOT NULL,
    description text,
    category text NOT NULL,
    icon_url text,
    kind text NOT NULL CHECK (
        kind IN ('builtin_google', 'builtin_microsoft', 'builtin_local', 'mcp_remote')
    ),
    mcp_url text,
    auth_type text NOT NULL DEFAULT 'none' CHECK (
        auth_type IN ('none', 'bearer', 'header', 'oauth_google', 'oauth_microsoft')
    ),
    header_schema jsonb NOT NULL DEFAULT '[]'::jsonb
        CHECK (pg_catalog.jsonb_typeof(header_schema) = 'array'),
    enabled boolean NOT NULL DEFAULT true,
    featured boolean NOT NULL DEFAULT false,
    sort_order integer NOT NULL DEFAULT 0,
    min_app_version text,
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT connector_catalog_mcp_url_check CHECK (
        kind <> 'mcp_remote'
        OR (mcp_url IS NOT NULL AND mcp_url LIKE 'https://%')
    )
);

CREATE TABLE IF NOT EXISTS public.user_connectors (
    id uuid PRIMARY KEY DEFAULT pg_catalog.gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
    connector_id uuid NOT NULL REFERENCES public.connector_catalog (id) ON DELETE CASCADE,
    enabled boolean NOT NULL DEFAULT true,
    config jsonb NOT NULL DEFAULT '{}'::jsonb
        CHECK (pg_catalog.jsonb_typeof(config) = 'object'),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT user_connectors_user_connector_key UNIQUE (user_id, connector_id)
);

CREATE TABLE IF NOT EXISTS public.model_usage_daily (
    user_id uuid NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
    day date NOT NULL,
    requests integer NOT NULL DEFAULT 0 CHECK (requests >= 0),
    input_tokens bigint NOT NULL DEFAULT 0 CHECK (input_tokens >= 0),
    output_tokens bigint NOT NULL DEFAULT 0 CHECK (output_tokens >= 0),
    est_cost_micro_usd bigint NOT NULL DEFAULT 0 CHECK (est_cost_micro_usd >= 0),
    PRIMARY KEY (user_id, day)
);

CREATE TABLE IF NOT EXISTS public.admin_audit_log (
    id bigserial PRIMARY KEY,
    admin_id uuid REFERENCES auth.users (id) ON DELETE SET NULL,
    action text NOT NULL,
    target_type text NOT NULL,
    target_id text,
    details jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now()
);

-- Query indexes. Primary/unique keys above already index their user_id leading
-- columns (user_profiles, oauth_connections, admins, user_admin_state,
-- user_connectors, and model_usage_daily).
CREATE INDEX IF NOT EXISTS sync_mappings_user_id_idx
    ON public.sync_mappings (user_id);
CREATE INDEX IF NOT EXISTS chats_user_id_idx
    ON public.chats (user_id);
CREATE INDEX IF NOT EXISTS messages_user_id_idx
    ON public.messages (user_id);
CREATE INDEX IF NOT EXISTS messages_chat_created_at_idx
    ON public.messages (chat_id, created_at);
CREATE INDEX IF NOT EXISTS app_logs_user_id_idx
    ON public.app_logs (user_id);
CREATE INDEX IF NOT EXISTS app_logs_created_at_idx
    ON public.app_logs (created_at);
CREATE INDEX IF NOT EXISTS admin_audit_log_admin_created_at_idx
    ON public.admin_audit_log (admin_id, created_at);
CREATE INDEX IF NOT EXISTS model_usage_daily_day_idx
    ON public.model_usage_daily (day);

COMMENT ON TABLE public.oauth_connections IS
    'OAuth tokens are stored only as AES-256-GCM ciphertext. Encryption/decryption keys belong in Supabase secrets, never in this table.';
COMMENT ON COLUMN public.oauth_connections.encrypted_refresh_token IS
    'Ciphertext only; encrypt/decrypt in a trusted Edge Function using a secret key stored in Supabase secrets.';
COMMENT ON COLUMN public.oauth_connections.encrypted_access_token IS
    'Ciphertext only; encrypt/decrypt in a trusted Edge Function using a secret key stored in Supabase secrets.';
COMMENT ON COLUMN public.app_config.chat_model IS
    'Provider and model identifier in provider:model_id form; empty string means use the app local setting.';
COMMENT ON COLUMN public.app_config.agent_model IS
    'Provider and model identifier in provider:model_id form; empty string means use the app local setting.';
COMMENT ON COLUMN public.app_config.fallback_models IS
    'JSON array of provider:model_id fallbacks; contains identifiers only, never provider API keys.';
COMMENT ON COLUMN public.app_config.enabled_connectors IS
    'Deprecated compatibility field. connector_catalog is the source of truth for connector metadata and availability.';
COMMENT ON COLUMN public.connector_catalog.header_schema IS
    'Header names/schema only. Never store header values, credentials, or tokens here.';
COMMENT ON TABLE public.user_connectors IS
    'Per-user connector preferences. Custom MCP secrets stay on-device or are stored encrypted by an Edge Function, never here in plain text.';
COMMENT ON COLUMN public.user_connectors.config IS
    'Non-secret connector settings only. Do not put API keys, passwords, bearer tokens, or other secrets here.';
COMMENT ON TABLE public.model_usage_daily IS
    'Daily per-user request and token counters; written by record_usage() for the service role.';
COMMENT ON TABLE public.admin_audit_log IS
    'Append-only audit trail. Application roles may select/insert under RLS; update and delete are not granted.';

-- Seed only the singleton row and example catalog rows. Re-running preserves
-- any values changed later by an administrator.
INSERT INTO public.app_config (id)
VALUES (1)
ON CONFLICT (id) DO NOTHING;

INSERT INTO public.model_catalog
    (provider, model_id, display_name, role, enabled, sort_order, notes)
VALUES
    ('openai', 'gpt-4o', 'OpenAI GPT-4o', 'both', false, 10, 'Disabled example; configure a valid provider/model before enabling.'),
    ('anthropic', 'claude-3-5-sonnet', 'Anthropic Claude 3.5 Sonnet', 'both', false, 20, 'Disabled example; configure a valid provider/model before enabling.'),
    ('google', 'gemini-2.5-flash', 'Google Gemini 2.5 Flash', 'both', false, 30, 'Disabled example; configure a valid provider/model before enabling.')
ON CONFLICT (provider, model_id) DO NOTHING;

INSERT INTO public.connector_catalog
    (slug, name, description, category, kind, auth_type, enabled, featured, sort_order)
VALUES
    ('google-workspace', 'Google Workspace', 'Built-in Google Workspace connector.', 'productivity', 'builtin_google', 'oauth_google', true, true, 10),
    ('microsoft-365', 'Microsoft 365', 'Built-in Microsoft 365 connector.', 'productivity', 'builtin_microsoft', 'oauth_microsoft', true, true, 20),
    ('local-office', 'Local Office', 'Built-in local office-file connector.', 'files', 'builtin_local', 'none', true, false, 30)
ON CONFLICT (slug) DO NOTHING;

-- Generic updated_at trigger for tables that have that column.
CREATE OR REPLACE FUNCTION public.set_updated_at()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog
AS $function$
BEGIN
    NEW.updated_at := pg_catalog.now();
    RETURN NEW;
END;
$function$;

DROP TRIGGER IF EXISTS user_profiles_set_updated_at ON public.user_profiles;
CREATE TRIGGER user_profiles_set_updated_at
    BEFORE UPDATE ON public.user_profiles
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

DROP TRIGGER IF EXISTS oauth_connections_set_updated_at ON public.oauth_connections;
CREATE TRIGGER oauth_connections_set_updated_at
    BEFORE UPDATE ON public.oauth_connections
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

DROP TRIGGER IF EXISTS app_config_set_updated_at ON public.app_config;
CREATE TRIGGER app_config_set_updated_at
    BEFORE UPDATE ON public.app_config
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

DROP TRIGGER IF EXISTS chats_set_updated_at ON public.chats;
CREATE TRIGGER chats_set_updated_at
    BEFORE UPDATE ON public.chats
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

DROP TRIGGER IF EXISTS user_admin_state_set_updated_at ON public.user_admin_state;
CREATE TRIGGER user_admin_state_set_updated_at
    BEFORE UPDATE ON public.user_admin_state
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

DROP TRIGGER IF EXISTS model_catalog_set_updated_at ON public.model_catalog;
CREATE TRIGGER model_catalog_set_updated_at
    BEFORE UPDATE ON public.model_catalog
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

DROP TRIGGER IF EXISTS connector_catalog_set_updated_at ON public.connector_catalog;
CREATE TRIGGER connector_catalog_set_updated_at
    BEFORE UPDATE ON public.connector_catalog
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

DROP TRIGGER IF EXISTS user_connectors_set_updated_at ON public.user_connectors;
CREATE TRIGGER user_connectors_set_updated_at
    BEFORE UPDATE ON public.user_connectors
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- Enable RLS immediately. Policies are installed in the next migration.
ALTER TABLE public.user_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.oauth_connections ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.sync_mappings ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.app_config ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.chats ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.app_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.admins ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_admin_state ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.model_catalog ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.connector_catalog ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_connectors ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.model_usage_daily ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.admin_audit_log ENABLE ROW LEVEL SECURITY;

-- ============================================================================
-- END supabase/migrations/0001_core_schema.sql
-- ============================================================================

-- ============================================================================
-- BEGIN supabase/migrations/0002_security_functions.sql
-- ============================================================================

-- Security helpers and quota/usage routines.
-- Every SECURITY DEFINER function uses a fixed search_path and qualifies
-- application/auth objects explicitly.

CREATE OR REPLACE FUNCTION public.is_admin()
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog
AS $function$
    SELECT EXISTS (
        SELECT 1
        FROM public.admins AS admin_row
        WHERE admin_row.user_id = auth.uid()
    );
$function$;

REVOKE ALL ON FUNCTION public.is_admin() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.is_admin() TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.get_my_quota()
RETURNS TABLE (
    effective_daily_request_limit integer,
    effective_daily_token_limit bigint,
    requests_used integer,
    input_tokens_used bigint,
    output_tokens_used bigint,
    total_tokens_used bigint,
    est_cost_micro_usd bigint,
    status text,
    proxy_enabled boolean
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog
AS $function$
    SELECT
        COALESCE(user_state.daily_request_limit, config.default_daily_request_limit),
        COALESCE(user_state.daily_token_limit, config.default_daily_token_limit),
        COALESCE(usage_row.requests, 0),
        COALESCE(usage_row.input_tokens, 0),
        COALESCE(usage_row.output_tokens, 0),
        COALESCE(usage_row.input_tokens, 0) + COALESCE(usage_row.output_tokens, 0),
        COALESCE(usage_row.est_cost_micro_usd, 0),
        COALESCE(user_state.status, 'active'),
        config.proxy_enabled
    FROM public.app_config AS config
    LEFT JOIN public.user_admin_state AS user_state
        ON user_state.user_id = auth.uid()
    LEFT JOIN public.model_usage_daily AS usage_row
        ON usage_row.user_id = auth.uid()
       AND usage_row.day = ((pg_catalog.now() AT TIME ZONE 'UTC')::date)
    WHERE config.id = 1
      AND auth.uid() IS NOT NULL;
$function$;

COMMENT ON FUNCTION public.get_my_quota() IS
    'Returns only auth.uid() caller quota, status, global proxy switch, and UTC-day usage.';

REVOKE ALL ON FUNCTION public.get_my_quota() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_my_quota() TO authenticated;

CREATE OR REPLACE FUNCTION public.record_usage(
    p_user uuid,
    p_requests integer,
    p_in bigint,
    p_out bigint,
    p_cost bigint
)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $function$
BEGIN
    IF p_user IS NULL
       OR p_requests IS NULL OR p_requests < 0
       OR p_in IS NULL OR p_in < 0
       OR p_out IS NULL OR p_out < 0
       OR p_cost IS NULL OR p_cost < 0 THEN
        RAISE EXCEPTION USING
            ERRCODE = '22023',
            MESSAGE = 'User and usage counters must be present and non-negative';
    END IF;

    INSERT INTO public.model_usage_daily AS existing_usage
        (user_id, day, requests, input_tokens, output_tokens, est_cost_micro_usd)
    VALUES
        (p_user, ((pg_catalog.now() AT TIME ZONE 'UTC')::date), p_requests, p_in, p_out, p_cost)
    ON CONFLICT (user_id, day) DO UPDATE
    SET requests = existing_usage.requests + EXCLUDED.requests,
        input_tokens = existing_usage.input_tokens + EXCLUDED.input_tokens,
        output_tokens = existing_usage.output_tokens + EXCLUDED.output_tokens,
        est_cost_micro_usd = existing_usage.est_cost_micro_usd + EXCLUDED.est_cost_micro_usd;
END;
$function$;

COMMENT ON FUNCTION public.record_usage(uuid, integer, bigint, bigint, bigint) IS
    'Atomically increments the caller-supplied user UTC-day counters. EXECUTE is restricted to service_role.';

REVOKE ALL ON FUNCTION public.record_usage(uuid, integer, bigint, bigint, bigint)
    FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.record_usage(uuid, integer, bigint, bigint, bigint)
    TO service_role;

-- Trigger functions are callable only by installed triggers, not client RPC.
REVOKE ALL ON FUNCTION public.set_updated_at() FROM PUBLIC, anon, authenticated, service_role;

-- ============================================================================
-- END supabase/migrations/0002_security_functions.sql
-- ============================================================================

-- ============================================================================
-- BEGIN supabase/migrations/0003_rls_policies_and_grants.sql
-- ============================================================================

-- Row-level security policies and explicit API-role grants.
-- All client-facing policies target authenticated users; anon has no access.

-- Ensure these remain enabled even if this migration is re-run independently.
ALTER TABLE public.user_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.oauth_connections ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.sync_mappings ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.app_config ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.chats ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.app_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.admins ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_admin_state ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.model_catalog ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.connector_catalog ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_connectors ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.model_usage_daily ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.admin_audit_log ENABLE ROW LEVEL SECURITY;

-- Remove any old versions before recreating policies (safe to re-run).
DROP POLICY IF EXISTS user_profiles_select_own ON public.user_profiles;
DROP POLICY IF EXISTS user_profiles_admin_select_all ON public.user_profiles;
DROP POLICY IF EXISTS user_profiles_insert_own ON public.user_profiles;
DROP POLICY IF EXISTS user_profiles_update_own ON public.user_profiles;
CREATE POLICY user_profiles_select_own
    ON public.user_profiles FOR SELECT TO authenticated
    USING (user_id = auth.uid());
CREATE POLICY user_profiles_admin_select_all
    ON public.user_profiles FOR SELECT TO authenticated
    USING (public.is_admin());
CREATE POLICY user_profiles_insert_own
    ON public.user_profiles FOR INSERT TO authenticated
    WITH CHECK (user_id = auth.uid());
-- USING protects the existing row; WITH CHECK prevents changing user_id.
CREATE POLICY user_profiles_update_own
    ON public.user_profiles FOR UPDATE TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (user_id = auth.uid());

-- oauth_connections intentionally has RLS enabled and NO client policies.
-- Access is granted only to service_role for trusted Edge Functions.

DROP POLICY IF EXISTS sync_mappings_owner_all ON public.sync_mappings;
CREATE POLICY sync_mappings_owner_all
    ON public.sync_mappings FOR ALL TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (user_id = auth.uid());

DROP POLICY IF EXISTS app_config_read_authenticated ON public.app_config;
DROP POLICY IF EXISTS app_config_admin_all ON public.app_config;
CREATE POLICY app_config_read_authenticated
    ON public.app_config FOR SELECT TO authenticated
    USING (true);
CREATE POLICY app_config_admin_all
    ON public.app_config FOR ALL TO authenticated
    USING (public.is_admin())
    WITH CHECK (public.is_admin());

DROP POLICY IF EXISTS chats_select_own ON public.chats;
DROP POLICY IF EXISTS chats_insert_synced ON public.chats;
DROP POLICY IF EXISTS chats_update_synced ON public.chats;
DROP POLICY IF EXISTS chats_delete_own ON public.chats;
CREATE POLICY chats_select_own
    ON public.chats FOR SELECT TO authenticated
    USING (user_id = auth.uid());
CREATE POLICY chats_insert_synced
    ON public.chats FOR INSERT TO authenticated
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1
            FROM public.user_profiles AS profile
            WHERE profile.user_id = auth.uid()
              AND profile.cloud_sync_enabled IS TRUE
        )
    );
CREATE POLICY chats_update_synced
    ON public.chats FOR UPDATE TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1
            FROM public.user_profiles AS profile
            WHERE profile.user_id = auth.uid()
              AND profile.cloud_sync_enabled IS TRUE
        )
    );
-- Owner cleanup remains available even after cloud sync is switched off.
CREATE POLICY chats_delete_own
    ON public.chats FOR DELETE TO authenticated
    USING (user_id = auth.uid());

DROP POLICY IF EXISTS messages_select_own ON public.messages;
DROP POLICY IF EXISTS messages_insert_synced ON public.messages;
DROP POLICY IF EXISTS messages_update_synced ON public.messages;
DROP POLICY IF EXISTS messages_delete_own ON public.messages;
CREATE POLICY messages_select_own
    ON public.messages FOR SELECT TO authenticated
    USING (user_id = auth.uid());
CREATE POLICY messages_insert_synced
    ON public.messages FOR INSERT TO authenticated
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1
            FROM public.user_profiles AS profile
            WHERE profile.user_id = auth.uid()
              AND profile.cloud_sync_enabled IS TRUE
        )
    );
CREATE POLICY messages_update_synced
    ON public.messages FOR UPDATE TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1
            FROM public.user_profiles AS profile
            WHERE profile.user_id = auth.uid()
              AND profile.cloud_sync_enabled IS TRUE
        )
    );
-- Owner cleanup remains available even after cloud sync is switched off.
CREATE POLICY messages_delete_own
    ON public.messages FOR DELETE TO authenticated
    USING (user_id = auth.uid());

DROP POLICY IF EXISTS app_logs_insert_own ON public.app_logs;
DROP POLICY IF EXISTS app_logs_admin_select_all ON public.app_logs;
CREATE POLICY app_logs_insert_own
    ON public.app_logs FOR INSERT TO authenticated
    WITH CHECK (user_id = auth.uid());
CREATE POLICY app_logs_admin_select_all
    ON public.app_logs FOR SELECT TO authenticated
    USING (public.is_admin());

-- admins intentionally has RLS enabled and NO client policies.

DROP POLICY IF EXISTS user_admin_state_select_own ON public.user_admin_state;
DROP POLICY IF EXISTS user_admin_state_admin_all ON public.user_admin_state;
CREATE POLICY user_admin_state_select_own
    ON public.user_admin_state FOR SELECT TO authenticated
    USING (user_id = auth.uid());
CREATE POLICY user_admin_state_admin_all
    ON public.user_admin_state FOR ALL TO authenticated
    USING (public.is_admin())
    WITH CHECK (public.is_admin());

DROP POLICY IF EXISTS model_catalog_select_enabled ON public.model_catalog;
DROP POLICY IF EXISTS model_catalog_admin_all ON public.model_catalog;
CREATE POLICY model_catalog_select_enabled
    ON public.model_catalog FOR SELECT TO authenticated
    USING (enabled IS TRUE);
CREATE POLICY model_catalog_admin_all
    ON public.model_catalog FOR ALL TO authenticated
    USING (public.is_admin())
    WITH CHECK (public.is_admin());

DROP POLICY IF EXISTS connector_catalog_select_enabled ON public.connector_catalog;
DROP POLICY IF EXISTS connector_catalog_admin_all ON public.connector_catalog;
CREATE POLICY connector_catalog_select_enabled
    ON public.connector_catalog FOR SELECT TO authenticated
    USING (enabled IS TRUE);
CREATE POLICY connector_catalog_admin_all
    ON public.connector_catalog FOR ALL TO authenticated
    USING (public.is_admin())
    WITH CHECK (public.is_admin());

DROP POLICY IF EXISTS user_connectors_owner_all ON public.user_connectors;
CREATE POLICY user_connectors_owner_all
    ON public.user_connectors FOR ALL TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (user_id = auth.uid());

DROP POLICY IF EXISTS model_usage_daily_select_own ON public.model_usage_daily;
DROP POLICY IF EXISTS model_usage_daily_admin_select_all ON public.model_usage_daily;
CREATE POLICY model_usage_daily_select_own
    ON public.model_usage_daily FOR SELECT TO authenticated
    USING (user_id = auth.uid());
CREATE POLICY model_usage_daily_admin_select_all
    ON public.model_usage_daily FOR SELECT TO authenticated
    USING (public.is_admin());
-- No authenticated INSERT, UPDATE, or DELETE policy is defined here.

DROP POLICY IF EXISTS admin_audit_log_admin_select ON public.admin_audit_log;
DROP POLICY IF EXISTS admin_audit_log_admin_insert ON public.admin_audit_log;
CREATE POLICY admin_audit_log_admin_select
    ON public.admin_audit_log FOR SELECT TO authenticated
    USING (public.is_admin());
CREATE POLICY admin_audit_log_admin_insert
    ON public.admin_audit_log FOR INSERT TO authenticated
    WITH CHECK (admin_id = auth.uid() AND public.is_admin());
-- No UPDATE or DELETE policy is defined for the append-only audit log.

-- Start from an explicit deny-by-default grant set, then grant the privileges
-- needed for the RLS policies above. RLS still decides which rows are visible
-- or mutable. service_role is reserved for trusted server-side code.
REVOKE ALL PRIVILEGES ON TABLE public.user_profiles FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE ON TABLE public.user_profiles TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.user_profiles TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.oauth_connections FROM PUBLIC, anon, authenticated, service_role;
GRANT ALL PRIVILEGES ON TABLE public.oauth_connections TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.sync_mappings FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.sync_mappings TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.sync_mappings TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.app_config FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.app_config TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.app_config TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.chats FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.chats TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.chats TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.messages FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.messages TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.messages TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.app_logs FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT ON TABLE public.app_logs TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.app_logs TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.admins FROM PUBLIC, anon, authenticated, service_role;
-- No table privileges or client policies are granted for admins.

REVOKE ALL PRIVILEGES ON TABLE public.user_admin_state FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.user_admin_state TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.user_admin_state TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.model_catalog FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.model_catalog TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.model_catalog TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.connector_catalog FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.connector_catalog TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.connector_catalog TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.user_connectors FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.user_connectors TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.user_connectors TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.model_usage_daily FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT ON TABLE public.model_usage_daily TO authenticated;
GRANT ALL PRIVILEGES ON TABLE public.model_usage_daily TO service_role;

REVOKE ALL PRIVILEGES ON TABLE public.admin_audit_log FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT ON TABLE public.admin_audit_log TO authenticated;
-- Intentionally do not grant UPDATE/DELETE to authenticated or service_role.

REVOKE ALL PRIVILEGES ON SEQUENCE public.app_logs_id_seq FROM PUBLIC, anon, authenticated, service_role;
GRANT USAGE, SELECT ON SEQUENCE public.app_logs_id_seq TO authenticated;
GRANT ALL PRIVILEGES ON SEQUENCE public.app_logs_id_seq TO service_role;

REVOKE ALL PRIVILEGES ON SEQUENCE public.admin_audit_log_id_seq FROM PUBLIC, anon, authenticated, service_role;
GRANT USAGE, SELECT ON SEQUENCE public.admin_audit_log_id_seq TO authenticated;

-- ============================================================================
-- END supabase/migrations/0003_rls_policies_and_grants.sql
-- ============================================================================

-- ============================================================================
-- BEGIN supabase/migrations/0004_storage_and_retention.sql
-- ============================================================================

-- Private Storage bucket, per-user object paths, and optional daily retention jobs.

INSERT INTO storage.buckets (id, name, public)
VALUES ('trio-workspace-files', 'trio-workspace-files', false)
ON CONFLICT (id) DO NOTHING;

-- Supabase enables RLS on storage.objects by default; do not ALTER this Storage-owned table here.

DROP POLICY IF EXISTS trio_workspace_files_select_own ON storage.objects;
DROP POLICY IF EXISTS trio_workspace_files_insert_own ON storage.objects;
DROP POLICY IF EXISTS trio_workspace_files_update_own ON storage.objects;
DROP POLICY IF EXISTS trio_workspace_files_delete_own ON storage.objects;
CREATE POLICY trio_workspace_files_select_own
    ON storage.objects FOR SELECT TO authenticated
    USING (
        bucket_id = 'trio-workspace-files'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );
CREATE POLICY trio_workspace_files_insert_own
    ON storage.objects FOR INSERT TO authenticated
    WITH CHECK (
        bucket_id = 'trio-workspace-files'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );
CREATE POLICY trio_workspace_files_update_own
    ON storage.objects FOR UPDATE TO authenticated
    USING (
        bucket_id = 'trio-workspace-files'
        AND (storage.foldername(name))[1] = auth.uid()::text
    )
    WITH CHECK (
        bucket_id = 'trio-workspace-files'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );
CREATE POLICY trio_workspace_files_delete_own
    ON storage.objects FOR DELETE TO authenticated
    USING (
        bucket_id = 'trio-workspace-files'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

-- Try to enable pg_cron. Some Supabase plans/projects do not make it available
-- from SQL, so the exception is intentionally converted to a NOTICE.
DO $enable_pg_cron$
BEGIN
    BEGIN
        EXECUTE 'CREATE EXTENSION IF NOT EXISTS pg_cron';
    EXCEPTION WHEN OTHERS THEN
        RAISE NOTICE 'pg_cron could not be enabled from SQL (%). Enable it in Dashboard > Database > Extensions, then re-run this migration to schedule retention.', SQLERRM;
    END;
END;
$enable_pg_cron$;

-- Named schedules are updated (not duplicated) when this migration is re-run.
-- The block also catches extension/function availability and permission errors.
DO $schedule_retention$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM pg_catalog.pg_extension
        WHERE extname = 'pg_cron'
    ) THEN
        EXECUTE $schedule_sql$
            SELECT cron.schedule(
                'trio-app-logs-retention',
                '15 3 * * *',
                $command$
                    DELETE FROM public.app_logs
                    WHERE created_at < pg_catalog.now() - interval '30 days'
                $command$
            )
        $schedule_sql$;

        EXECUTE $schedule_sql$
            SELECT cron.schedule(
                'trio-model-usage-retention',
                '30 3 * * *',
                $command$
                    DELETE FROM public.model_usage_daily
                    WHERE day < ((pg_catalog.now() AT TIME ZONE 'UTC')::date - 90)
                $command$
            )
        $schedule_sql$;
    ELSE
        RAISE NOTICE 'pg_cron is not installed; app_logs and model_usage_daily retention jobs were not scheduled.';
    END IF;
EXCEPTION WHEN OTHERS THEN
    RAISE NOTICE 'pg_cron retention jobs were not scheduled (%). Enable pg_cron in Dashboard > Database > Extensions and re-run this migration.', SQLERRM;
END;
$schedule_retention$;

-- ============================================================================
-- END supabase/migrations/0004_storage_and_retention.sql
-- ============================================================================

-- ============================================================================
-- BEGIN supabase/migrations/0005_custom_admin_models.sql
-- ============================================================================

-- Custom OpenAI-compatible model endpoints and server-side secret selectors.
-- API keys remain in Supabase Edge Function secrets; only secret names are stored.
-- Safe to re-run against projects that already have some or all of these columns.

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

-- ============================================================================
-- END supabase/migrations/0005_custom_admin_models.sql
-- ============================================================================

-- ============================================================================
-- BEGIN supabase/migrations/0006_chat_sync_conflict_metadata.sql
-- ============================================================================

-- Stable per-device ids make chat/message upserts idempotent across installs.
-- Message edits need a server timestamp for deterministic conflict resolution.

CREATE UNIQUE INDEX IF NOT EXISTS chats_user_local_id_unique_idx
    ON public.chats (user_id, local_id);

CREATE UNIQUE INDEX IF NOT EXISTS messages_user_local_id_unique_idx
    ON public.messages (user_id, local_id);

ALTER TABLE public.messages
    ADD COLUMN IF NOT EXISTS updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    ADD COLUMN IF NOT EXISTS sort_order integer NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS messages_chat_sort_order_sync_idx
    ON public.messages (chat_id, sort_order, created_at);

DROP TRIGGER IF EXISTS messages_set_updated_at ON public.messages;
CREATE TRIGGER messages_set_updated_at
    BEFORE UPDATE ON public.messages
    FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ============================================================================
-- END supabase/migrations/0006_chat_sync_conflict_metadata.sql
-- ============================================================================

-- ============================================================================
-- BEGIN supabase/migrations/0007_separate_chat_sync_consent.sql
-- ============================================================================

-- Chat transcript sync has its own explicit consent, separate from the
-- existing profile-level cloud_sync_enabled preference.
ALTER TABLE public.user_profiles
    ADD COLUMN IF NOT EXISTS chat_sync_enabled boolean NOT NULL DEFAULT false;

COMMENT ON COLUMN public.user_profiles.chat_sync_enabled IS
    'Explicit opt-in for syncing chat titles and message transcripts to the owner account; independent of cloud_sync_enabled.';

-- Keep owner reads and deletes available when consent is off so existing cloud
-- data can be viewed or removed. Writes require this dedicated opt-in.
DROP POLICY IF EXISTS chats_insert_synced ON public.chats;
CREATE POLICY chats_insert_synced
    ON public.chats FOR INSERT TO authenticated
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1
            FROM public.user_profiles AS profile
            WHERE profile.user_id = auth.uid()
              AND profile.chat_sync_enabled IS TRUE
        )
    );

DROP POLICY IF EXISTS chats_update_synced ON public.chats;
CREATE POLICY chats_update_synced
    ON public.chats FOR UPDATE TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1
            FROM public.user_profiles AS profile
            WHERE profile.user_id = auth.uid()
              AND profile.chat_sync_enabled IS TRUE
        )
    );

DROP POLICY IF EXISTS messages_insert_synced ON public.messages;
CREATE POLICY messages_insert_synced
    ON public.messages FOR INSERT TO authenticated
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1
            FROM public.user_profiles AS profile
            WHERE profile.user_id = auth.uid()
              AND profile.chat_sync_enabled IS TRUE
        )
    );

DROP POLICY IF EXISTS messages_update_synced ON public.messages;
CREATE POLICY messages_update_synced
    ON public.messages FOR UPDATE TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (
        user_id = auth.uid()
        AND EXISTS (
            SELECT 1
            FROM public.user_profiles AS profile
            WHERE profile.user_id = auth.uid()
              AND profile.chat_sync_enabled IS TRUE
        )
    );

-- ============================================================================
-- END supabase/migrations/0007_separate_chat_sync_consent.sql
-- ============================================================================
