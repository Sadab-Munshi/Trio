-- Private Storage bucket, per-user object paths, and optional daily retention jobs.

INSERT INTO storage.buckets (id, name, public)
VALUES ('trio-workspace-files', 'trio-workspace-files', false)
ON CONFLICT (id) DO UPDATE
SET name = EXCLUDED.name,
    public = false;

-- Supabase Storage normally enables RLS on storage.objects already; keep it on.
ALTER TABLE storage.objects ENABLE ROW LEVEL SECURITY;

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
