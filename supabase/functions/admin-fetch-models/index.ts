import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.8";

const corsHeaders: Readonly<Record<string, string>> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers":
    "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Max-Age": "86400",
};

const MAX_REQUEST_BYTES = 16_384;
const MAX_RESPONSE_BYTES = 2_000_000;
const MAX_MODELS = 1_000;
const UPSTREAM_TIMEOUT_MS = 15_000;

interface JsonObject {
  [key: string]: unknown;
}

function isRecord(value: unknown): value is JsonObject {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function settingText(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

function jsonResponse(
  value: unknown,
  status = 200,
  extraHeaders?: HeadersInit,
): Response {
  const headers = new Headers(corsHeaders);
  headers.set("Content-Type", "application/json; charset=utf-8");
  if (extraHeaders) {
    new Headers(extraHeaders).forEach((headerValue, name) =>
      headers.set(name, headerValue)
    );
  }
  return new Response(JSON.stringify(value), { status, headers });
}

function errorResponse(status: number, code: string, message: string): Response {
  return jsonResponse({ error: { code, message } }, status);
}

function requiredEnv(name: string): string {
  const value = Deno.env.get(name)?.trim();
  if (!value) throw new Error(`Missing server configuration: ${name}`);
  return value;
}

function createAuthOptions() {
  return {
    auth: {
      autoRefreshToken: false,
      persistSession: false,
      detectSessionInUrl: false,
    },
  };
}

type AdminCheck =
  | { ok: true }
  | { ok: false; status: number; code: string; message: string };

async function verifyAdmin(req: Request): Promise<AdminCheck> {
  const authorization = req.headers.get("Authorization") ??
    req.headers.get("authorization");
  const match = authorization?.match(/^Bearer\s+(\S+)$/i);
  if (!match) {
    return {
      ok: false,
      status: 401,
      code: "unauthorized",
      message: "A valid bearer token is required.",
    };
  }

  const accessToken = match[1];
  const url = requiredEnv("SUPABASE_URL");
  const anonKey = requiredEnv("SUPABASE_ANON_KEY");
  const authClient = createClient(url, anonKey, createAuthOptions());
  const { data: userData, error: userError } = await authClient.auth.getUser(
    accessToken,
  );
  if (userError || !userData.user) {
    return {
      ok: false,
      status: 401,
      code: "unauthorized",
      message: "A valid bearer token is required.",
    };
  }

  const serviceRoleKey = requiredEnv("SUPABASE_SERVICE_ROLE_KEY");
  // Keep the caller's JWT on the RPC request so is_admin() evaluates auth.uid()
  // for this signed-in administrator, not for the service-role key.
  const serviceClient = createClient(url, serviceRoleKey, {
    ...createAuthOptions(),
    global: { headers: { Authorization: `Bearer ${accessToken}` } },
  });
  const { data: admin, error: adminError } = await serviceClient.rpc(
    "is_admin",
  );
  if (adminError) {
    return {
      ok: false,
      status: 503,
      code: "admin_check_unavailable",
      message: "Administrator access could not be verified.",
    };
  }
  if (admin !== true) {
    return {
      ok: false,
      status: 403,
      code: "forbidden",
      message: "Administrator access is required.",
    };
  }
  return { ok: true };
}

async function readJsonBody(req: Request): Promise<unknown> {
  const contentLength = Number(req.headers.get("content-length") ?? 0);
  if (Number.isFinite(contentLength) && contentLength > MAX_REQUEST_BYTES) {
    throw new Error("request_too_large");
  }
  const rawBody = await req.text();
  if (new TextEncoder().encode(rawBody).byteLength > MAX_REQUEST_BYTES) {
    throw new Error("request_too_large");
  }
  try {
    return JSON.parse(rawBody);
  } catch {
    throw new Error("invalid_json");
  }
}

function normalizeBaseUrl(value: unknown): string | null {
  const baseUrl = settingText(value);
  if (!/^https:\/\//i.test(baseUrl)) return null;
  let parsed: URL;
  try {
    parsed = new URL(baseUrl);
  } catch {
    return null;
  }
  if (
    parsed.protocol !== "https:" || !parsed.hostname || parsed.username ||
    parsed.password || parsed.search || parsed.hash || baseUrl.includes("?") ||
    baseUrl.includes("#")
  ) return null;
  const normalized = baseUrl.replace(/\/+$/, "");
  return normalized || null;
}

function normalizeModels(payload: unknown): Array<{ id: string; label: string }> | null {
  if (!isRecord(payload)) return null;
  const isGeminiShape = Array.isArray(payload.models);
  const entries = isGeminiShape
    ? payload.models as unknown[]
    : Array.isArray(payload.data)
    ? payload.data as unknown[]
    : null;
  if (!entries) return null;

  const models: Array<{ id: string; label: string }> = [];
  const seen = new Set<string>();
  for (const entry of entries) {
    if (!isRecord(entry)) continue;
    const id = settingText(isGeminiShape ? entry.name : entry.id);
    if (
      !id || id.length > 256 || /[\u0000-\u001f\u007f]/.test(id) ||
      seen.has(id)
    ) continue;
    const label = settingText(
      isGeminiShape
        ? entry.displayName
        : entry.display_name ?? entry.name,
    ) || id;
    models.push({ id, label: label.slice(0, 256) });
    seen.add(id);
    if (models.length >= MAX_MODELS) break;
  }
  return models;
}

Deno.serve(async (req: Request): Promise<Response> => {
  if (req.method.toUpperCase() === "OPTIONS") {
    return new Response("ok", { status: 200, headers: corsHeaders });
  }
  if (req.method.toUpperCase() !== "POST") {
    return errorResponse(
      405,
      "method_not_allowed",
      "Only POST requests are supported.",
    );
  }

  try {
    const adminCheck = await verifyAdmin(req);
    if (!adminCheck.ok) {
      return errorResponse(
        adminCheck.status,
        adminCheck.code,
        adminCheck.message,
      );
    }

    let body: unknown;
    try {
      body = await readJsonBody(req);
    } catch (error) {
      const code = error instanceof Error ? error.message : "invalid_json";
      return errorResponse(
        code === "request_too_large" ? 413 : 400,
        code === "request_too_large" ? code : "invalid_json",
        code === "request_too_large"
          ? "The request body is too large."
          : "Request body must be valid JSON.",
      );
    }
    if (!isRecord(body)) {
      return errorResponse(400, "invalid_request", "A JSON object is required.");
    }

    const baseUrl = normalizeBaseUrl(body.base_url);
    if (!baseUrl) {
      return errorResponse(
        400,
        "invalid_base_url",
        "base_url must be a valid HTTPS URL without credentials, query, or fragment.",
      );
    }
    if (
      body.api_key_secret !== undefined &&
      typeof body.api_key_secret !== "string"
    ) {
      return errorResponse(
        400,
        "invalid_api_key_secret",
        "api_key_secret must be a Supabase secret name.",
      );
    }
    const apiKeySecret = settingText(body.api_key_secret) || "OPENAI_API_KEY";
    if (!apiKeySecret.includes("_") || !/^[A-Z_][A-Z0-9_]*$/.test(apiKeySecret)) {
      return errorResponse(
        400,
        "invalid_api_key_secret",
        "api_key_secret must be a Supabase secret name.",
      );
    }
    const apiKey = Deno.env.get(apiKeySecret)?.trim();
    if (!apiKey) {
      return errorResponse(
        503,
        "provider_secret_missing",
        "The configured provider secret is not available.",
      );
    }

    const controller = new AbortController();
    const timeout = setTimeout(
      () => controller.abort(),
      UPSTREAM_TIMEOUT_MS,
    );
    let upstream: Response;
    try {
      upstream = await fetch(`${baseUrl}/models`, {
        method: "GET",
        headers: {
          Authorization: `Bearer ${apiKey}`,
          Accept: "application/json",
        },
        redirect: "error",
        signal: controller.signal,
      });
    } catch {
      return errorResponse(
        502,
        "provider_unavailable",
        "The provider model list could not be fetched.",
      );
    } finally {
      clearTimeout(timeout);
    }
    if (!upstream.ok) {
      try {
        await upstream.body?.cancel();
      } catch {
        // Do not expose upstream response bodies or provider credentials.
      }
      return errorResponse(
        502,
        "provider_error",
        "The provider model list could not be fetched.",
      );
    }

    let rawResponse: string;
    try {
      rawResponse = await upstream.text();
    } catch {
      return errorResponse(
        502,
        "provider_error",
        "The provider returned an unreadable model list.",
      );
    }
    if (new TextEncoder().encode(rawResponse).byteLength > MAX_RESPONSE_BYTES) {
      return errorResponse(
        502,
        "provider_response_too_large",
        "The provider model list is too large.",
      );
    }
    let payload: unknown;
    try {
      payload = JSON.parse(rawResponse);
    } catch {
      return errorResponse(
        502,
        "provider_invalid_response",
        "The provider returned an invalid model list.",
      );
    }
    const models = normalizeModels(payload);
    if (!models) {
      return errorResponse(
        502,
        "provider_invalid_response",
        "The provider returned an unsupported model list format.",
      );
    }
    return jsonResponse({ models });
  } catch {
    return errorResponse(
      500,
      "internal_error",
      "The model list could not be loaded.",
    );
  }
});
