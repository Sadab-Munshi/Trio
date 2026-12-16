import { createClient, type User } from "https://esm.sh/@supabase/supabase-js@2.49.8";

const MAX_REQUEST_BYTES = 8192;
const MAX_PAGE_SIZE = 100;
const encoder = new TextEncoder();
const corsHeaders: Readonly<Record<string, string>> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Max-Age": "86400",
};

interface JsonObject {
  [key: string]: unknown;
}

interface AdminContext {
  user: User;
  userClient: ReturnType<typeof createClient>;
  serviceClient: ReturnType<typeof createClient>;
}

class HttpFailure extends Error {
  constructor(readonly status: number, readonly code: string, readonly message: string) {
    super(message);
  }
}

function fail(status: number, code: string, message: string): HttpFailure {
  return new HttpFailure(status, code, message);
}

function isRecord(value: unknown): value is JsonObject {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function jsonResponse(value: unknown, status = 200): Response {
  const headers = new Headers(corsHeaders);
  headers.set("Content-Type", "application/json; charset=utf-8");
  return new Response(JSON.stringify(value), { status, headers });
}

function errorResponse(error: HttpFailure): Response {
  return jsonResponse({ error: { code: error.code, message: error.message } }, error.status);
}

function requiredEnv(name: string): string {
  const value = Deno.env.get(name)?.trim();
  if (!value) throw new Error(`Missing server configuration: ${name}`);
  return value;
}

function clientOptions() {
  return {
    auth: {
      autoRefreshToken: false,
      persistSession: false,
      detectSessionInUrl: false,
    },
  };
}

async function verifyAdmin(req: Request): Promise<AdminContext | HttpFailure> {
  const authorization = req.headers.get("Authorization") ?? req.headers.get("authorization");
  const match = authorization?.match(/^Bearer\s+(\S+)$/i);
  if (!match) return fail(401, "unauthorized", "A valid bearer token is required.");
  const url = requiredEnv("SUPABASE_URL");
  const anonKey = requiredEnv("SUPABASE_ANON_KEY");
  const userClient = createClient(url, anonKey, {
    ...clientOptions(),
    global: { headers: { Authorization: `Bearer ${match[1]}` } },
  });
  const { data: userData, error: userError } = await userClient.auth.getUser(match[1]);
  if (userError || !userData.user) return fail(401, "unauthorized", "A valid bearer token is required.");
  const { data: isAdmin, error: adminError } = await userClient.rpc("is_admin");
  if (adminError) return fail(503, "admin_check_unavailable", "Administrator access could not be verified.");
  if (isAdmin !== true) return fail(403, "forbidden", "Administrator access is required.");
  const serviceClient = createClient(
    url,
    requiredEnv("SUPABASE_SERVICE_ROLE_KEY"),
    clientOptions(),
  );
  return { user: userData.user, userClient, serviceClient };
}

async function readBody(req: Request): Promise<JsonObject> {
  const length = Number(req.headers.get("content-length") ?? 0);
  if (Number.isFinite(length) && length > MAX_REQUEST_BYTES) {
    throw fail(413, "request_too_large", "The request body is too large.");
  }
  const raw = await req.text();
  if (encoder.encode(raw).byteLength > MAX_REQUEST_BYTES) {
    throw fail(413, "request_too_large", "The request body is too large.");
  }
  let value: unknown;
  try {
    value = JSON.parse(raw);
  } catch {
    throw fail(400, "invalid_json", "Request body must be valid JSON.");
  }
  if (!isRecord(value)) throw fail(400, "invalid_request", "A JSON object is required.");
  return value;
}

function integerField(value: unknown, fallback: number, min: number, max: number, name: string): number {
  if (value === undefined || value === null || value === "") return fallback;
  const number = typeof value === "number" ? value : Number(value);
  if (!Number.isSafeInteger(number) || number < min || number > max) {
    throw fail(400, "invalid_pagination", `${name} must be an integer between ${min} and ${max}.`);
  }
  return number;
}

function asMap(rows: unknown): Map<string, JsonObject> {
  const result = new Map<string, JsonObject>();
  if (!Array.isArray(rows)) return result;
  for (const item of rows) {
    if (isRecord(item) && typeof item.user_id === "string") result.set(item.user_id, item);
  }
  return result;
}

async function listUsers(ctx: AdminContext, body: JsonObject): Promise<Response> {
  const page = integerField(body.page, 1, 1, 1_000_000, "page");
  const perPage = integerField(body.per_page, 50, 1, MAX_PAGE_SIZE, "per_page");
  const { data: authData, error: authError } = await ctx.serviceClient.auth.admin.listUsers({
    page,
    perPage,
  });
  if (authError || !Array.isArray(authData.users)) {
    throw fail(503, "user_list_unavailable", "Users could not be loaded.");
  }
  const authUsers = authData.users;
  const userIds = authUsers.map((user: User) => user.id);
  const day = new Date().toISOString().slice(0, 10);
  let profileRows: unknown[] = [];
  let stateRows: unknown[] = [];
  let usageRows: unknown[] = [];
  if (userIds.length) {
    const [profiles, states, usage] = await Promise.all([
      ctx.serviceClient.from("user_profiles")
        .select("user_id,email,display_name,terms_accepted_at,privacy_accepted_at,marketing_opt_in,cloud_sync_enabled,chat_sync_enabled,last_seen_at,created_at,updated_at")
        .in("user_id", userIds),
      ctx.serviceClient.from("user_admin_state")
        .select("user_id,status,reason,daily_request_limit,daily_token_limit,override_chat_model,override_chat_base_url,override_chat_api_key_secret,override_agent_model,override_agent_base_url,override_agent_api_key_secret,updated_by,updated_at")
        .in("user_id", userIds),
      ctx.serviceClient.from("model_usage_daily")
        .select("user_id,requests,input_tokens,output_tokens,est_cost_micro_usd")
        .in("user_id", userIds)
        .eq("day", day),
    ]);
    if (profiles.error || states.error || usage.error) {
      throw fail(503, "user_data_unavailable", "User profile or usage data could not be loaded.");
    }
    profileRows = profiles.data ?? [];
    stateRows = states.data ?? [];
    usageRows = usage.data ?? [];
  }
  const profilesById = asMap(profileRows);
  const stateById = asMap(stateRows);
  const usageById = asMap(usageRows);
  const users = authUsers.map((authUser: User) => {
    const usage = usageById.get(authUser.id);
    return {
      id: authUser.id,
      email: authUser.email ?? null,
      created_at: authUser.created_at ?? null,
      last_sign_in_at: authUser.last_sign_in_at ?? null,
      email_confirmed_at: authUser.email_confirmed_at ?? null,
      profile: profilesById.get(authUser.id) ?? null,
      admin_state: stateById.get(authUser.id) ?? null,
      usage_today: {
        requests: usage?.requests ?? 0,
        input_tokens: usage?.input_tokens ?? 0,
        output_tokens: usage?.output_tokens ?? 0,
        est_cost_micro_usd: usage?.est_cost_micro_usd ?? 0,
      },
    };
  });
  const pageInfo = authData as unknown as JsonObject;
  const totalValue = pageInfo.total === undefined || pageInfo.total === null
    ? NaN
    : Number(pageInfo.total);
  const total = Number.isSafeInteger(totalValue) && totalValue >= 0 ? totalValue : null;
  const explicitNextPage = pageInfo.nextPage === undefined || pageInfo.nextPage === null
    ? NaN
    : Number(pageInfo.nextPage);
  const nextPage = Number.isSafeInteger(explicitNextPage) && explicitNextPage > page
    ? explicitNextPage
    : (authUsers.length === perPage ? page + 1 : null);
  const explicitLastPage = Number(pageInfo.lastPage);
  const lastPage = Number.isSafeInteger(explicitLastPage) && explicitLastPage >= page
    ? explicitLastPage
    : (total === null ? null : Math.max(1, Math.ceil(total / perPage)));
  return jsonResponse({
    users,
    pagination: {
      page,
      per_page: perPage,
      total,
      has_more: nextPage !== null,
      next_page: nextPage,
      last_page: lastPage,
    },
    usage_day_utc: day,
  });
}

Deno.serve(async (req: Request): Promise<Response> => {
  if (req.method.toUpperCase() === "OPTIONS") return new Response("ok", { status: 200, headers: corsHeaders });
  if (req.method.toUpperCase() !== "POST") {
    return errorResponse(fail(405, "method_not_allowed", "Only POST requests are supported."));
  }
  try {
    const result = await verifyAdmin(req);
    if (result instanceof HttpFailure) return errorResponse(result);
    const body = await readBody(req);
    return await listUsers(result, body);
  } catch (error) {
    if (error instanceof HttpFailure) return errorResponse(error);
    return errorResponse(fail(500, "internal_error", "The user list could not be loaded."));
  }
});
