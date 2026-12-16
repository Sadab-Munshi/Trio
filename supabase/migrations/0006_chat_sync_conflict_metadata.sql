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
