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
