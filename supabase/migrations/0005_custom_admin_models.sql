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
