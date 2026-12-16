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
