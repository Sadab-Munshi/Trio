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
