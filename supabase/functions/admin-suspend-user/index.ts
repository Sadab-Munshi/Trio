import { createClient, type User } from "https://esm.sh/@supabase/supabase-js@2.49.8";

const MAX_REQUEST_BYTES = 16_384;
const MODEL_FIELDS = [
  "override_chat_model",
  "override_chat_base_url",
  "override_chat_api_key_secret",
  "override_agent_model",
  "override_agent_base_url",
  "override_agent_api_key_secret",
] as const;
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

function text(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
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
    auth: { autoRefreshToken: false, persistSession: false, detectSessionInUrl: false },
  };
}

async function verifyAdmin(req: Request): Promise<AdminContext | HttpFailure> {
  const authorization = req.headers.get("Authorization") ?? req.headers.get("authorization");
  const match = authorization?.match(/^Bearer\s+(\S+)$/i);
  if (!match) return fail(401, "unauthorized", "A valid bearer token is required.");
  const userClient = createClient(requiredEnv("SUPABASE_URL"), requiredEnv("SUPABASE_ANON_KEY"), {
    ...clientOptions(),
    global: { headers: { Authorization: `Bearer ${match[1]}` } },
  });
  const { data: userData, error: userError } = await userClient.auth.getUser(match[1]);
  if (userError || !userData.user) return fail(401, "unauthorized", "A valid bearer token is required.");
  const { data: admin, error: adminError } = await userClient.rpc("is_admin");
  if (adminError) return fail(503, "admin_check_unavailable", "Administrator access could not be verified.");
  if (admin !== true) return fail(403, "forbidden", "Administrator access is required.");
  return { user: userData.user, userClient };
}

async function readBody(req: Request): Promise<JsonObject> {
  const length = Number(req.headers.get("content-length") ?? 0);
  if (Number.isFinite(length) && length > MAX_REQUEST_BYTES) throw fail(413, "request_too_large", "The request body is too large.");
  const raw = await req.text();
  if (encoder.encode(raw).byteLength > MAX_REQUEST_BYTES) throw fail(413, "request_too_large", "The request body is too large.");
  let value: unknown;
  try { value = JSON.parse(raw); } catch { throw fail(400, "invalid_json", "Request body must be valid JSON."); }
  if (!isRecord(value)) throw fail(400, "invalid_request", "A JSON object is required.");
  return value;
}

function validUserId(value: unknown): string {
  const id = text(value);
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id)) {
    throw fail(400, "invalid_user_id", "target_user_id must be a UUID.");
  }
  return id;
}

function nullableText(value: unknown, field: string, maxLength: number): string | null {
  if (value === null) return null;
  if (typeof value !== "string") throw fail(400, "invalid_field", `${field} must be a string or null.`);
  const normalized = value.trim();
  if (normalized.length > maxLength || /[\u0000-\u001f\u007f]/.test(normalized)) {
    throw fail(400, "invalid_field", `${field} is too long or contains invalid characters.`);
  }
  return normalized;
}

function safeBaseUrl(value: unknown, field: string): string | null {
  const normalized = nullableText(value, field, 2048);
  if (normalized === null || normalized === "") return normalized;
  let url: URL;
  try { url = new URL(normalized); } catch { throw fail(400, "invalid_base_url", `${field} must be an HTTPS base URL.`); }
  if (
    !/^https:\/\//i.test(normalized) || url.protocol !== "https:" || !url.hostname ||
    url.username || url.password || url.search || url.hash || normalized.includes("?") || normalized.includes("#")
  ) throw fail(400, "invalid_base_url", `${field} must be a credential-free HTTPS base URL without query or fragment.`);
  return normalized.replace(/\/+$/, "");
}

function safeSecretName(value: unknown, field: string): string | null {
  const normalized = nullableText(value, field, 128);
  if (normalized === null || normalized === "") return normalized;
  if (!normalized.includes("_") || !/^[A-Z_][A-Z0-9_]*$/.test(normalized)) {
    throw fail(400, "invalid_secret_name", `${field} must be an uppercase Supabase secret variable name, not a key value.`);
  }
  return normalized;
}

function nullableLimit(
  value: unknown,
  field: string,
  maximum = Number.MAX_SAFE_INTEGER,
): number | null {
  if (value === null) return null;
  if (typeof value !== "number") {
    throw fail(400, "invalid_quota", `${field} must be a non-negative integer or null.`);
  }
  const number = value;
  if (!Number.isSafeInteger(number) || number < 0 || number > maximum) {
    throw fail(400, "invalid_quota", `${field} must be a non-negative integer or null.`);
  }
  return number;
}

async function updateUserState(ctx: AdminContext, body: JsonObject): Promise<Response> {
  const userId = validUserId(body.target_user_id);
  const status = text(body.status);
  if (status !== "active" && status !== "suspended") {
    throw fail(400, "invalid_status", "status must be active or suspended.");
  }
  const patch: JsonObject = {
    user_id: userId,
    status,
    updated_by: ctx.user.id,
    updated_at: new Date().toISOString(),
  };
  if (Object.hasOwn(body, "reason")) {
    patch.reason = nullableText(body.reason, "reason", 1000);
  } else if (status === "active") {
    patch.reason = null;
  }
  if (Object.hasOwn(body, "daily_request_limit")) {
    patch.daily_request_limit = nullableLimit(
      body.daily_request_limit,
      "daily_request_limit",
      2_147_483_647,
    );
  }
  if (Object.hasOwn(body, "daily_token_limit")) {
    patch.daily_token_limit = nullableLimit(body.daily_token_limit, "daily_token_limit");
  }
  for (const field of MODEL_FIELDS) {
    if (!Object.hasOwn(body, field)) continue;
    if (field.endsWith("_base_url")) {
      patch[field] = safeBaseUrl(body[field], field);
    } else if (field.endsWith("_api_key_secret")) {
      patch[field] = safeSecretName(body[field], field);
    } else {
      patch[field] = nullableText(body[field], field, 256);
    }
  }

  const { data: state, error: stateError } = await ctx.userClient
    .from("user_admin_state")
    .upsert(patch, { onConflict: "user_id" })
    .select("user_id,status,reason,daily_request_limit,daily_token_limit,override_chat_model,override_chat_base_url,override_chat_api_key_secret,override_agent_model,override_agent_base_url,override_agent_api_key_secret,updated_by,updated_at")
    .single();
  if (stateError) throw fail(503, "user_state_update_failed", "The user's administrative settings could not be updated.");

  const changes: JsonObject = {};
  for (const [field, value] of Object.entries(patch)) {
    if (field !== "user_id" && field !== "updated_by" && field !== "updated_at") {
      changes[field] = value;
    }
  }
  const { error: auditError } = await ctx.userClient.from("admin_audit_log").insert({
    admin_id: ctx.user.id,
    action: status === "suspended" ? "user.suspend" : "user.activate",
    target_type: "user",
    target_id: userId,
    details: { status, changed_fields: Object.keys(changes), changes },
  });
  if (auditError) throw fail(503, "audit_log_failed", "The settings changed, but the audit event could not be recorded.");
  return jsonResponse({ user_admin_state: state });
}

Deno.serve(async (req: Request): Promise<Response> => {
  if (req.method.toUpperCase() === "OPTIONS") return new Response("ok", { status: 200, headers: corsHeaders });
  if (req.method.toUpperCase() !== "POST") return errorResponse(fail(405, "method_not_allowed", "Only POST requests are supported."));
  try {
    const result = await verifyAdmin(req);
    if (result instanceof HttpFailure) return errorResponse(result);
    const body = await readBody(req);
    return await updateUserState(result, body);
  } catch (error) {
    if (error instanceof HttpFailure) return errorResponse(error);
    return errorResponse(fail(500, "internal_error", "The user settings could not be updated."));
  }
});
