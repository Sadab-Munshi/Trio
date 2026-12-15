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
