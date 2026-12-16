import { createClient, type User } from "https://esm.sh/@supabase/supabase-js@2.49.8";

const PROVIDER = "google" as const;
const GOOGLE_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
const GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token";
const GOOGLE_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo";
const DEFAULT_APP_REDIRECT = "trio://oauth/callback";
const OAUTH_FUNCTION_NAME = "oauth-google";
const STATE_TTL_SECONDS = 600;
const MAX_REQUEST_BYTES = 32_768;
const MAX_UPSTREAM_BYTES = 1_000_000;
const GOOGLE_SCOPES = [
  "openid",
  "email",
  "profile",
  "https://www.googleapis.com/auth/drive.file",
  "https://www.googleapis.com/auth/spreadsheets",
  "https://www.googleapis.com/auth/gmail.modify",
  "https://www.googleapis.com/auth/calendar.events",
];
const encoder = new TextEncoder();
const decoder = new TextDecoder();

const corsHeaders: Readonly<Record<string, string>> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers":
    "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Max-Age": "86400",
};

interface JsonObject {
  [key: string]: unknown;
}

interface AuthContext {
  user: User;
}

interface SignedState {
  user_id: string;
  provider: string;
  app_redirect: string;
  iat: number;
  exp: number;
  nonce: string;
}

class HttpFailure extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    readonly clientMessage: string,
  ) {
    super(clientMessage);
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
  return jsonResponse({ error: { code: error.code, message: error.clientMessage } }, error.status);
}

function requiredEnv(name: string): string {
  const value = Deno.env.get(name)?.trim();
  if (!value) throw new Error(`Missing server configuration: ${name}`);
  return value;
}

function serviceClient() {
  return createClient(
    requiredEnv("SUPABASE_URL"),
    requiredEnv("SUPABASE_SERVICE_ROLE_KEY"),
    {
      auth: {
        autoRefreshToken: false,
        persistSession: false,
        detectSessionInUrl: false,
      },
    },
  );
}

async function authenticate(req: Request): Promise<AuthContext | null> {
  const authorization = req.headers.get("Authorization") ??
    req.headers.get("authorization");
  const match = authorization?.match(/^Bearer\s+(\S+)$/i);
  if (!match) return null;
  const client = createClient(
    requiredEnv("SUPABASE_URL"),
    requiredEnv("SUPABASE_ANON_KEY"),
    {
      auth: {
        autoRefreshToken: false,
        persistSession: false,
        detectSessionInUrl: false,
      },
    },
  );
  const { data, error } = await client.auth.getUser(match[1]);
  return error || !data.user ? null : { user: data.user };
}

async function readJson(req: Request): Promise<unknown> {
  const length = Number(req.headers.get("content-length") ?? 0);
  if (Number.isFinite(length) && length > MAX_REQUEST_BYTES) {
    throw fail(413, "request_too_large", "The request body is too large.");
  }
  const raw = await req.text();
  if (encoder.encode(raw).byteLength > MAX_REQUEST_BYTES) {
    throw fail(413, "request_too_large", "The request body is too large.");
  }
  try {
    return JSON.parse(raw);
  } catch {
    throw fail(400, "invalid_json", "Request body must be valid JSON.");
  }
}

function base64UrlEncode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function base64UrlDecode(value: string): Uint8Array {
  const base64 = value.replace(/-/g, "+").replace(/_/g, "/");
  const padded = base64 + "=".repeat((4 - (base64.length % 4)) % 4);
  const binary = atob(padded);
  return Uint8Array.from(binary, (character) => character.charCodeAt(0));
}

function cryptoBuffer(bytes: Uint8Array): ArrayBuffer {
  return new Uint8Array(bytes).buffer as ArrayBuffer;
}

async function deriveHmacKey(): Promise<CryptoKey> {
  const master = encoder.encode(requiredEnv("OAUTH_ENCRYPTION_KEY"));
  if (master.byteLength < 32) throw new Error("OAUTH_ENCRYPTION_KEY is too short");
  const material = await crypto.subtle.importKey("raw", master, "HKDF", false, ["deriveKey"]);
  return await crypto.subtle.deriveKey(
    {
      name: "HKDF",
      hash: "SHA-256",
      salt: encoder.encode("trio-oauth-v1"),
      info: encoder.encode("oauth-state-hmac-sha256"),
    },
    material,
    { name: "HMAC", hash: "SHA-256", length: 256 },
    false,
    ["sign", "verify"],
  );
}

async function deriveAesKey(): Promise<CryptoKey> {
  const master = encoder.encode(requiredEnv("OAUTH_ENCRYPTION_KEY"));
  if (master.byteLength < 32) throw new Error("OAUTH_ENCRYPTION_KEY is too short");
  const material = await crypto.subtle.importKey("raw", master, "HKDF", false, ["deriveKey"]);
  return await crypto.subtle.deriveKey(
    {
      name: "HKDF",
      hash: "SHA-256",
      salt: encoder.encode("trio-oauth-v1"),
      info: encoder.encode("oauth-token-aes-256-gcm"),
    },
    material,
    { name: "AES-GCM", length: 256 },
    false,
    ["encrypt", "decrypt"],
  );
}

async function signState(payload: SignedState): Promise<string> {
  const bytes = encoder.encode(JSON.stringify(payload));
  const signature = new Uint8Array(
    await crypto.subtle.sign("HMAC", await deriveHmacKey(), bytes),
  );
  return `${base64UrlEncode(bytes)}.${base64UrlEncode(signature)}`;
}

async function verifyState(value: unknown, expectedUserId?: string): Promise<SignedState> {
  if (typeof value !== "string" || value.length > 4096) {
    throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  }
  const [encodedPayload, encodedSignature, ...extra] = value.split(".");
  if (!encodedPayload || !encodedSignature || extra.length) {
    throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  }
  let payloadBytes: Uint8Array;
  let signature: Uint8Array;
  try {
    payloadBytes = base64UrlDecode(encodedPayload);
    signature = base64UrlDecode(encodedSignature);
  } catch {
    throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  }
  const valid = await crypto.subtle.verify(
    "HMAC",
    await deriveHmacKey(),
    cryptoBuffer(signature),
    cryptoBuffer(payloadBytes),
  );
  if (!valid) throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  let payload: unknown;
  try {
    payload = JSON.parse(decoder.decode(payloadBytes));
  } catch {
    throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  }
  if (!isRecord(payload)) {
    throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  }
  const now = Math.floor(Date.now() / 1000);
  const issuedAt = typeof payload.iat === "number" ? payload.iat : NaN;
  const expiresAt = typeof payload.exp === "number" ? payload.exp : NaN;
  if (
    typeof payload.user_id !== "string" || !payload.user_id || payload.provider !== PROVIDER ||
    payload.app_redirect !== DEFAULT_APP_REDIRECT ||
    !Number.isSafeInteger(expiresAt) || !Number.isSafeInteger(issuedAt) ||
    expiresAt <= now || issuedAt > now + 60 || expiresAt <= issuedAt ||
    expiresAt - issuedAt > STATE_TTL_SECONDS ||
    typeof payload.nonce !== "string" || !/^[A-Za-z0-9_-]{24}$/.test(payload.nonce) ||
    (expectedUserId !== undefined && payload.user_id !== expectedUserId)
  ) {
    throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  }
  return {
    user_id: payload.user_id as string,
    provider: PROVIDER,
    app_redirect: DEFAULT_APP_REDIRECT,
    iat: issuedAt,
    exp: expiresAt,
    nonce: payload.nonce as string,
  };
}

function requestedAppRedirect(body: JsonObject): string {
  const explicit = text(body.app_redirect);
  const legacy = text(body.redirect_uri);
  if (explicit && legacy && explicit !== legacy) {
    throw fail(400, "invalid_redirect_uri", "app_redirect and redirect_uri must match.");
  }
  const requested = explicit || legacy || DEFAULT_APP_REDIRECT;
  if (requested !== DEFAULT_APP_REDIRECT) {
    throw fail(400, "invalid_redirect_uri", "app_redirect must be trio://oauth/callback.");
  }
  return requested;
}

function edgeRedirectUri(): string {
  const projectUrl = new URL(requiredEnv("SUPABASE_URL"));
  if (
    projectUrl.protocol !== "https:" || projectUrl.pathname !== "/" ||
    projectUrl.search || projectUrl.hash
  ) {
    throw new Error("SUPABASE_URL must be an HTTPS origin");
  }
  return `${projectUrl.origin}/functions/v1/${OAUTH_FUNCTION_NAME}`;
}

async function encryptToken(value: string, key: CryptoKey): Promise<string> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ciphertext = new Uint8Array(
    await crypto.subtle.encrypt({ name: "AES-GCM", iv: cryptoBuffer(iv) }, key, cryptoBuffer(encoder.encode(value))),
  );
  return `v1.${base64UrlEncode(iv)}.${base64UrlEncode(ciphertext)}`;
}

async function decryptToken(value: string, key: CryptoKey): Promise<string> {
  const [version, encodedIv, encodedCiphertext, ...extra] = value.split(".");
  if (version !== "v1" || !encodedIv || !encodedCiphertext || extra.length) {
    throw new Error("Stored OAuth token has an unsupported format");
  }
  const plaintext = await crypto.subtle.decrypt(
    { name: "AES-GCM", iv: cryptoBuffer(base64UrlDecode(encodedIv)) },
    key,
    cryptoBuffer(base64UrlDecode(encodedCiphertext)),
  );
  return decoder.decode(plaintext);
}

async function fetchJson(
  url: string,
  init: RequestInit,
): Promise<{ response: Response; body: unknown }> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 20_000);
  try {
    const response = await fetch(url, {
      ...init,
      redirect: "error",
      signal: controller.signal,
    });
    const raw = await response.text();
    if (encoder.encode(raw).byteLength > MAX_UPSTREAM_BYTES) {
      throw new Error("OAuth provider response is too large");
    }
    let body: unknown = null;
    if (raw) {
      try {
        body = JSON.parse(raw);
      } catch {
        if (response.ok) throw new Error("OAuth provider returned invalid JSON");
      }
    }
    return { response, body };
  } finally {
    clearTimeout(timer);
  }
}

async function providerEmail(accessToken: string): Promise<string | null> {
  try {
    const { response, body } = await fetchJson(GOOGLE_USERINFO_URL, {
      method: "GET",
      headers: { Authorization: `Bearer ${accessToken}`, Accept: "application/json" },
    });
    if (!response.ok || !isRecord(body)) return null;
    const email = text(body.email);
    return email || null;
  } catch {
    return null;
  }
}

async function startResponse(userId: string, appRedirect: string): Promise<Response> {
  const now = Math.floor(Date.now() / 1000);
  const state = await signState({
    user_id: userId,
    provider: PROVIDER,
    app_redirect: appRedirect,
    iat: now,
    exp: now + STATE_TTL_SECONDS,
    nonce: base64UrlEncode(crypto.getRandomValues(new Uint8Array(18))),
  });
  const authorizationUrl = new URL(GOOGLE_AUTH_URL);
  authorizationUrl.search = new URLSearchParams({
    client_id: requiredEnv("GOOGLE_OAUTH_CLIENT_ID"),
    redirect_uri: edgeRedirectUri(),
    response_type: "code",
    scope: GOOGLE_SCOPES.join(" "),
    access_type: "offline",
    prompt: "consent",
    include_granted_scopes: "true",
    state,
  }).toString();
  return jsonResponse({ authorization_url: authorizationUrl.toString(), state, expires_in: STATE_TTL_SECONDS });
}

interface OAuthConnectionSummary {
  provider_email: string | null;
  expires_at: string | null;
}

async function exchangeProviderCode(code: string, userId: string): Promise<OAuthConnectionSummary> {
  const form = new URLSearchParams({
    client_id: requiredEnv("GOOGLE_OAUTH_CLIENT_ID"),
    client_secret: requiredEnv("GOOGLE_OAUTH_CLIENT_SECRET"),
    code,
    redirect_uri: edgeRedirectUri(),
    grant_type: "authorization_code",
  });
  const { response, body: tokenValue } = await fetchJson(GOOGLE_TOKEN_URL, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded", Accept: "application/json" },
    body: form.toString(),
  });
  if (!response.ok || !isRecord(tokenValue) || !text(tokenValue.access_token)) {
    throw fail(502, "oauth_exchange_failed", "The Google authorization code could not be exchanged.");
  }

  const service = serviceClient();
  const { data: previous, error: previousError } = await service
    .from("oauth_connections")
    .select("encrypted_refresh_token,provider_email")
    .eq("user_id", userId)
    .eq("provider", PROVIDER)
    .maybeSingle();
  if (previousError) throw fail(503, "oauth_storage_unavailable", "The connection could not be saved.");

  const key = await deriveAesKey();
  let refreshToken = text(tokenValue.refresh_token);
  if (!refreshToken && typeof previous?.encrypted_refresh_token === "string") {
    refreshToken = await decryptToken(previous.encrypted_refresh_token, key);
  }
  if (!refreshToken) {
    throw fail(502, "refresh_token_missing", "Google did not return offline access. Please reconnect and grant consent.");
  }
  const accessToken = text(tokenValue.access_token);
  const expiresIn = Number(tokenValue.expires_in);
  const expiresAt = Number.isFinite(expiresIn) && expiresIn > 0
    ? new Date(Date.now() + expiresIn * 1000).toISOString()
    : null;
  const email = (await providerEmail(accessToken)) ?? (text(previous?.provider_email) || null);
  const scopes = text(tokenValue.scope) || GOOGLE_SCOPES.join(" ");
  const { error: saveError } = await service.from("oauth_connections").upsert({
    user_id: userId,
    provider: PROVIDER,
    provider_email: email,
    encrypted_refresh_token: await encryptToken(refreshToken, key),
    encrypted_access_token: await encryptToken(accessToken, key),
    expires_at: expiresAt,
    scopes,
    updated_at: new Date().toISOString(),
  }, { onConflict: "user_id,provider" });
  if (saveError) throw fail(503, "oauth_storage_unavailable", "The connection could not be saved.");
  return { provider_email: email, expires_at: expiresAt };
}

async function storedProviderEmail(userId: string): Promise<string | null> {
  const { data, error } = await serviceClient().from("oauth_connections")
    .select("provider_email")
    .eq("user_id", userId)
    .eq("provider", PROVIDER)
    .maybeSingle();
  if (error) throw fail(503, "oauth_storage_unavailable", "The saved connection is unavailable.");
  if (!data) throw fail(409, "oauth_connection_missing", "The OAuth callback has not saved a connection.");
  return typeof data.provider_email === "string" ? data.provider_email : null;
}

async function exchangeCode(
  user: User,
  body: JsonObject,
  appRedirect: string,
): Promise<Response> {
  const code = text(body.code);
  const signedState = await verifyState(body.state, user.id);
  if (signedState.app_redirect !== appRedirect) {
    throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  }
  if (code === "already_exchanged") {
    const providerEmail = await storedProviderEmail(user.id);
    return jsonResponse({ connected: true, provider_email: providerEmail });
  }
  if (!code || code.length > 4096) {
    throw fail(400, "invalid_code", "An authorization code is required.");
  }
  const connection = await exchangeProviderCode(code, user.id);
  return jsonResponse({ connected: true, ...connection });
}

async function status(user: User): Promise<Response> {
  const { data, error } = await serviceClient().from("oauth_connections")
    .select("provider_email,expires_at")
    .eq("user_id", user.id)
    .eq("provider", PROVIDER)
    .maybeSingle();
  if (error) throw fail(503, "oauth_storage_unavailable", "Connection status is unavailable.");
  return jsonResponse({
    connected: Boolean(data),
    provider_email: data?.provider_email ?? null,
    expires_at: data?.expires_at ?? null,
  });
}

async function disconnect(user: User): Promise<Response> {
  const { error } = await serviceClient().from("oauth_connections").delete()
    .eq("user_id", user.id)
    .eq("provider", PROVIDER);
  if (error) throw fail(503, "oauth_storage_unavailable", "The connection could not be removed.");
  return jsonResponse({ connected: false });
}

function escapeHtml(value: string): string {
  return value
    .replace(/&/g, "&amp;")
    .replace(/"/g, "&quot;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;");
}

function callbackRedirect(
  stateToken: string,
  state: SignedState,
  error: string | null,
): Response {
  const destination = new URL(state.app_redirect);
  if (error) destination.searchParams.set("error", error);
  else destination.searchParams.set("code", "already_exchanged");
  destination.searchParams.set("state", stateToken);
  const location = destination.toString();
  const headers = new Headers(corsHeaders);
  headers.set("Location", location);
  headers.set("Content-Type", "text/html; charset=utf-8");
  headers.set("Cache-Control", "no-store, max-age=0");
  headers.set("Pragma", "no-cache");
  headers.set("Referrer-Policy", "no-referrer");
  headers.set("X-Content-Type-Options", "nosniff");
  const safeLocation = escapeHtml(location);
  const html = `<!doctype html><html lang="en"><meta charset="utf-8"><title>Continue to Trio</title><p><a href="${safeLocation}">Continue to Trio</a></p></html>`;
  return new Response(html, { status: 302, headers });
}

async function providerCallback(req: Request): Promise<Response> {
  const callbackUrl = new URL(req.url);
  const stateToken = callbackUrl.searchParams.get("state");
  if (!stateToken) throw fail(400, "invalid_state", "The OAuth state is invalid or expired.");
  const signedState = await verifyState(stateToken);
  const providerError = callbackUrl.searchParams.get("error");
  if (providerError !== null) {
    const normalizedError = text(providerError);
    const safeError = /^[A-Za-z0-9._-]{1,100}$/.test(normalizedError)
      ? normalizedError
      : "oauth_error";
    return callbackRedirect(stateToken, signedState, safeError);
  }
  const code = text(callbackUrl.searchParams.get("code"));
  if (!code || code.length > 4096) {
    return callbackRedirect(stateToken, signedState, "invalid_callback");
  }
  try {
    await exchangeProviderCode(code, signedState.user_id);
    return callbackRedirect(stateToken, signedState, null);
  } catch {
    return callbackRedirect(stateToken, signedState, "oauth_callback_failed");
  }
}

Deno.serve(async (req: Request): Promise<Response> => {
  const method = req.method.toUpperCase();
  if (method === "OPTIONS") return new Response("ok", { status: 200, headers: corsHeaders });
  if (method === "GET") {
    try {
      return await providerCallback(req);
    } catch (error) {
      if (error instanceof HttpFailure) return errorResponse(error);
      return errorResponse(fail(500, "internal_error", "The Google callback could not be completed."));
    }
  }
  if (method !== "POST") {
    return errorResponse(fail(405, "method_not_allowed", "Only GET and POST requests are supported."));
  }
  try {
    const auth = await authenticate(req);
    if (!auth) return errorResponse(fail(401, "unauthorized", "A valid bearer token is required."));
    const body = await readJson(req);
    if (!isRecord(body)) throw fail(400, "invalid_request", "A JSON object is required.");
    const action = text(body.action);
    if (action === "start") {
      return await startResponse(auth.user.id, requestedAppRedirect(body));
    }
    if (action === "exchange") {
      return await exchangeCode(auth.user, body, requestedAppRedirect(body));
    }
    if (action === "status") return await status(auth.user);
    if (action === "disconnect") return await disconnect(auth.user);
    throw fail(400, "invalid_action", "action must be start, exchange, status, or disconnect.");
  } catch (error) {
    if (error instanceof HttpFailure) return errorResponse(error);
    return errorResponse(fail(500, "internal_error", "The Google connection request could not be completed."));
  }
});
