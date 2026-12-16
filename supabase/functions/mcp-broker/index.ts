import { createClient, type User } from "https://esm.sh/@supabase/supabase-js@2.49.8";

const GOOGLE_SCOPES = [
  "openid", "email", "profile", "https://www.googleapis.com/auth/drive.file",
  "https://www.googleapis.com/auth/spreadsheets",
  "https://www.googleapis.com/auth/gmail.modify",
  "https://www.googleapis.com/auth/calendar.events",
];
const MS_SCOPES = [
  "openid", "email", "profile", "offline_access", "User.Read",
  "Files.ReadWrite", "Mail.ReadWrite", "Mail.Send", "Calendars.ReadWrite",
];
const MAX_REQUEST_BYTES = 1_000_000;
const MAX_UPSTREAM_BYTES = 2_000_000;
const UPSTREAM_TIMEOUT_MS = 25_000;
const REMOTE_MUTATION_HINT = /(^|[^a-z])(write|create|update|delete|remove|send|submit|post|put|patch|modify|edit|move|rename|upload|insert|execute|run|share|publish|forward|invite|archive|restore|cancel)([^a-z]|$)/i;
const encoder = new TextEncoder();
const decoder = new TextDecoder();

const corsHeaders: Readonly<Record<string, string>> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers":
    "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Max-Age": "86400",
};

interface JsonObject {
  [key: string]: unknown;
}

interface ConnectorRow extends JsonObject {
  id: string;
  slug: string;
  kind: string;
  mcp_url: string | null;
  auth_type: string;
  header_schema: unknown;
  enabled: boolean;
}

interface ToolDefinition extends JsonObject {
  name: string;
  description: string;
  inputSchema: JsonObject;
  requires_approval?: boolean;
}

interface AuthContext {
  user: User;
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

function objectArguments(value: unknown): JsonObject {
  if (value === undefined) return {};
  if (!isRecord(value)) {
    throw fail(400, "invalid_arguments", "arguments must be a JSON object.");
  }
  return value;
}

interface RemoteHeaderField {
  name: string;
  required: boolean;
}

const HEADER_NAME_PATTERN = /^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/;
const RESERVED_REMOTE_HEADERS = new Set([
  "accept", "accept-encoding", "connection", "content-length", "content-type",
  "cookie", "host", "origin", "proxy-authenticate", "proxy-authorization",
  "referer", "set-cookie", "te", "trailer", "transfer-encoding", "upgrade",
]);

/** Header values are transient request data, constrained to the admin-declared schema. */
function remoteHeaderFields(connector: ConnectorRow): RemoteHeaderField[] {
  if (!Array.isArray(connector.header_schema) || connector.header_schema.length > 32) {
    throw fail(503, "connector_auth_schema_invalid", "Connector authentication settings are unavailable.");
  }
  const fields: RemoteHeaderField[] = [];
  const seen = new Set<string>();
  for (const value of connector.header_schema) {
    const item = isRecord(value) ? value : null;
    const rawName = item
      ? text(item.name) || text(item.key) || text(item.header)
      : text(value);
    if (!rawName || rawName.length > 128 || !HEADER_NAME_PATTERN.test(rawName) ||
      RESERVED_REMOTE_HEADERS.has(rawName.toLowerCase()) || rawName.toLowerCase().startsWith("sec-") ||
      rawName.toLowerCase().startsWith("proxy-") || seen.has(rawName.toLowerCase())) {
      throw fail(503, "connector_auth_schema_invalid", "Connector authentication settings are unavailable.");
    }
    seen.add(rawName.toLowerCase());
    fields.push({
      name: rawName,
      required: item?.required !== false,
    });
  }
  return fields;
}

function validateRemoteHeaders(connector: ConnectorRow, value: unknown): Record<string, string> {
  if (connector.kind !== "mcp_remote") {
    if (value !== undefined) throw fail(400, "invalid_headers", "Custom headers are only supported for remote MCP connectors.");
    return {};
  }
  if (connector.auth_type === "none") {
    if (value !== undefined && (!isRecord(value) || Object.keys(value).length > 0)) {
      throw fail(400, "invalid_headers", "This connector does not accept custom headers.");
    }
    return {};
  }
  if (connector.auth_type !== "header" && connector.auth_type !== "bearer") {
    throw fail(400, "unsupported_auth_type", "This remote connector authentication type is not supported.");
  }

  const fields = remoteHeaderFields(connector);
  if (fields.length === 0) {
    throw fail(503, "connector_auth_schema_invalid", "Connector authentication settings are unavailable.");
  }
  const values = value === undefined ? {} : value;
  if (!isRecord(values) || Object.keys(values).length > 32) {
    throw fail(400, "invalid_headers", "headers must contain only declared connector header values.");
  }
  const declaredByName = new Map(fields.map((field) => [field.name.toLowerCase(), field]));
  const validated: Record<string, string> = {};
  const supplied = new Set<string>();
  let totalValueLength = 0;
  for (const [name, rawValue] of Object.entries(values)) {
    const field = declaredByName.get(name.toLowerCase());
    if (!field || typeof rawValue !== "string" || rawValue.trim().length === 0 ||
      rawValue.length > 8192 || /[\u0000-\u001f\u007f]/.test(rawValue)) {
      throw fail(400, "invalid_headers", "headers must contain only valid values for declared connector fields.");
    }
    const normalizedName = field.name.toLowerCase();
    if (supplied.has(normalizedName)) {
      throw fail(400, "invalid_headers", "A connector header was supplied more than once.");
    }
    supplied.add(normalizedName);
    totalValueLength += rawValue.length;
    if (totalValueLength > 16_384) {
      throw fail(413, "headers_too_large", "Connector header values are too large.");
    }
    validated[field.name] = rawValue;
  }
  if (fields.some((field) => field.required && !supplied.has(field.name.toLowerCase()))) {
    throw fail(400, "missing_connector_credentials", "Required connector credentials are not configured on this device.");
  }
  return validated;
}

function requiredString(args: JsonObject, name: string, maxLength = 2048): string {
  const value = text(args[name]);
  if (!value || value.length > maxLength || /[\u0000-\u001f\u007f]/.test(value)) {
    throw fail(400, "invalid_arguments", `${name} is required and must be valid text.`);
  }
  return value;
}

function optionalString(args: JsonObject, name: string, maxLength = 2048): string | undefined {
  if (args[name] === undefined || args[name] === null || args[name] === "") return undefined;
  return requiredString(args, name, maxLength);
}

function boundedInteger(value: unknown, fallback: number, min: number, max: number): number {
  if (value === undefined || value === null || value === "") return fallback;
  const parsed = typeof value === "number" ? value : Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < min || parsed > max) {
    throw fail(400, "invalid_arguments", "A numeric argument is outside the allowed range.");
  }
  return parsed;
}

function requireApproval(args: JsonObject): void {
  if (args.confirmed !== true) {
    throw fail(409, "approval_required", "Confirm this write/send action in the app before calling the tool.");
  }
}

function requiredValues(value: unknown): unknown[][] {
  if (!Array.isArray(value) || value.length > 500) {
    throw fail(400, "invalid_arguments", "values must be an array of at most 500 rows.");
  }
  let cells = 0;
  const rows = value.map((row) => {
    if (!Array.isArray(row) || row.length > 500) {
      throw fail(400, "invalid_arguments", "Each values row must be an array of at most 500 cells.");
    }
    cells += row.length;
    return row;
  });
  if (cells > 20_000) throw fail(400, "invalid_arguments", "The values array is too large.");
  return rows;
}

async function checkActive(userId: string, service: ReturnType<typeof serviceClient>): Promise<void> {
  const { data, error } = await service.from("user_admin_state")
    .select("status")
    .eq("user_id", userId)
    .maybeSingle();
  if (error) throw fail(503, "account_state_unavailable", "Account status could not be verified.");
  if (data?.status === "suspended") {
    throw fail(403, "account_suspended", "This account is suspended.");
  }
}

async function loadConnector(
  userId: string,
  slug: string,
  service: ReturnType<typeof serviceClient>,
): Promise<ConnectorRow> {
  if (!/^[a-z0-9][a-z0-9-]{0,63}$/.test(slug)) {
    throw fail(400, "invalid_connector", "connector_slug is invalid.");
  }
  const { data, error } = await service.from("connector_catalog")
    .select("id,slug,kind,mcp_url,auth_type,header_schema,enabled")
    .eq("slug", slug)
    .eq("enabled", true)
    .maybeSingle();
  if (error) throw fail(503, "connector_catalog_unavailable", "Connector settings are unavailable.");
  if (!data) throw fail(404, "connector_unavailable", "The connector is not enabled.");
  const connector = data as ConnectorRow;
  const { data: userConnector, error: userConnectorError } = await service
    .from("user_connectors")
    .select("enabled")
    .eq("user_id", userId)
    .eq("connector_id", connector.id)
    .maybeSingle();
  if (userConnectorError) throw fail(503, "connector_state_unavailable", "Connector access could not be verified.");
  if (userConnector && userConnector.enabled !== true) {
    throw fail(403, "connector_disabled", "This connector is disabled for the user.");
  }
  return connector;
}

function schema(
  properties: Record<string, JsonObject>,
  required: string[] = [],
): JsonObject {
  return { type: "object", properties, required, additionalProperties: false };
}

const stringProperty = (description: string): JsonObject => ({ type: "string", description });
const integerProperty = (description: string, minimum: number, maximum: number): JsonObject => ({
  type: "integer",
  description,
  minimum,
  maximum,
});
const valuesProperty: JsonObject = {
  type: "array",
  description: "Rows of cell values to write.",
  items: { type: "array", items: {} },
};

function googleTools(): ToolDefinition[] {
  return [
    {
      name: "drive_search",
      description: "Search the signed-in user's Google Drive files.",
      inputSchema: schema({
        query: stringProperty("Text to find in file names or contents."),
        page_size: integerProperty("Maximum number of files (1-100).", 1, 100),
      }, ["query"]),
    },
    {
      name: "sheets_read_range",
      description: "Read values from a Google Sheets A1 range.",
      inputSchema: schema({
        spreadsheet_id: stringProperty("Google spreadsheet ID."),
        range: stringProperty("A1 notation range, such as Sheet1!A1:C20."),
      }, ["spreadsheet_id", "range"]),
    },
    {
      name: "sheets_write_range",
      description: "Write values to a Google Sheets A1 range; requires user approval.",
      inputSchema: schema({
        spreadsheet_id: stringProperty("Google spreadsheet ID."),
        range: stringProperty("A1 notation range."),
        values: valuesProperty,
        confirmed: { type: "boolean", description: "Must be true after the user approves the write." },
      }, ["spreadsheet_id", "range", "values", "confirmed"]),
      requires_approval: true,
    },
    {
      name: "gmail_search",
      description: "Search Gmail messages and return message summaries.",
      inputSchema: schema({
        query: stringProperty("Gmail search query."),
        max_results: integerProperty("Maximum messages to return (1-20).", 1, 20),
      }, ["query"]),
    },
    {
      name: "gmail_send_draft",
      description: "Send an existing Gmail draft; requires user approval.",
      inputSchema: schema({
        draft_id: stringProperty("The Gmail draft ID to send."),
        confirmed: { type: "boolean", description: "Must be true after the user approves sending." },
      }, ["draft_id", "confirmed"]),
      requires_approval: true,
    },
    {
      name: "calendar_list_events",
      description: "List Google Calendar events in an optional time window.",
      inputSchema: schema({
        time_min: stringProperty("Optional ISO-8601 lower bound."),
        time_max: stringProperty("Optional ISO-8601 upper bound."),
        max_results: integerProperty("Maximum events (1-100).", 1, 100),
      }),
    },
    {
      name: "calendar_create_event",
      description: "Create a Google Calendar event; requires user approval.",
      inputSchema: schema({
        summary: stringProperty("Event title."),
        start: stringProperty("ISO-8601 start date/time."),
        end: stringProperty("ISO-8601 end date/time."),
        description: stringProperty("Optional event description."),
        time_zone: stringProperty("Optional IANA time zone."),
        confirmed: { type: "boolean", description: "Must be true after the user approves creation." },
      }, ["summary", "start", "end", "confirmed"]),
      requires_approval: true,
    },
  ];
}

function microsoftTools(): ToolDefinition[] {
  return [
    {
      name: "onedrive_search",
      description: "Search the signed-in user's OneDrive files.",
      inputSchema: schema({
        query: stringProperty("Text to find in file names or contents."),
        page_size: integerProperty("Maximum files to return (1-100).", 1, 100),
      }, ["query"]),
    },
    {
      name: "excel_read_range",
      description: "Read an Excel workbook range stored in OneDrive.",
      inputSchema: schema({
        item_id: stringProperty("OneDrive drive item ID for the workbook."),
        worksheet: stringProperty("Worksheet name."),
        range: stringProperty("Excel address, such as A1:C20."),
      }, ["item_id", "worksheet", "range"]),
    },
    {
      name: "excel_write_range",
      description: "Write values to an Excel workbook range; requires user approval.",
      inputSchema: schema({
        item_id: stringProperty("OneDrive drive item ID for the workbook."),
        worksheet: stringProperty("Worksheet name."),
        range: stringProperty("Excel address."),
        values: valuesProperty,
        confirmed: { type: "boolean", description: "Must be true after the user approves the write." },
      }, ["item_id", "worksheet", "range", "values", "confirmed"]),
      requires_approval: true,
    },
    {
      name: "outlook_search",
      description: "Search Outlook messages and return message summaries.",
      inputSchema: schema({
        query: stringProperty("Outlook search text."),
        max_results: integerProperty("Maximum messages to return (1-20).", 1, 20),
      }, ["query"]),
    },
    {
      name: "outlook_send_draft",
      description: "Send an existing Outlook draft; requires user approval.",
      inputSchema: schema({
        message_id: stringProperty("The draft message ID to send."),
        confirmed: { type: "boolean", description: "Must be true after the user approves sending." },
      }, ["message_id", "confirmed"]),
      requires_approval: true,
    },
    {
      name: "calendar_list_events",
      description: "List Microsoft Calendar events.",
      inputSchema: schema({ max_results: integerProperty("Maximum events (1-100).", 1, 100) }),
    },
    {
      name: "calendar_create_event",
      description: "Create a Microsoft Calendar event; requires user approval.",
      inputSchema: schema({
        summary: stringProperty("Event title."),
        start: stringProperty("ISO-8601 start date/time."),
        end: stringProperty("ISO-8601 end date/time."),
        description: stringProperty("Optional event description."),
        time_zone: stringProperty("Optional IANA time zone; defaults to UTC."),
        confirmed: { type: "boolean", description: "Must be true after the user approves creation." },
      }, ["summary", "start", "end", "confirmed"]),
      requires_approval: true,
    },
  ];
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

async function deriveAesKey(): Promise<CryptoKey> {
  const secret = encoder.encode(requiredEnv("OAUTH_ENCRYPTION_KEY"));
  if (secret.byteLength < 32) throw new Error("OAUTH_ENCRYPTION_KEY is too short");
  const material = await crypto.subtle.importKey("raw", secret, "HKDF", false, ["deriveKey"]);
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

function base64UrlEncode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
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

async function parseResponse(response: Response): Promise<unknown> {
  const length = Number(response.headers.get("content-length") ?? 0);
  if (Number.isFinite(length) && length > MAX_UPSTREAM_BYTES) {
    try { await response.body?.cancel(); } catch { /* ignore */ }
    throw fail(502, "upstream_response_too_large", "The provider returned an oversized response.");
  }
  let raw: string;
  try {
    raw = await response.text();
  } catch {
    throw fail(502, "upstream_unavailable", "The provider request failed.");
  }
  if (encoder.encode(raw).byteLength > MAX_UPSTREAM_BYTES) {
    throw fail(502, "upstream_response_too_large", "The provider returned an oversized response.");
  }
  if (!raw) return {};
  try {
    return JSON.parse(raw);
  } catch {
    throw fail(502, "upstream_invalid_response", "The provider returned invalid JSON.");
  }
}

async function requestJson(
  url: string,
  accessToken: string,
  method = "GET",
  body?: JsonObject,
  extraHeaders: Record<string, string> = {},
): Promise<unknown> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), UPSTREAM_TIMEOUT_MS);
  try {
    const response = await fetch(url, {
      method,
      headers: {
        Authorization: `Bearer ${accessToken}`,
        Accept: "application/json",
        ...extraHeaders,
        ...(body ? { "Content-Type": "application/json" } : {}),
      },
      ...(body ? { body: JSON.stringify(body) } : {}),
      redirect: "error",
      signal: controller.signal,
    });
    const value = await parseResponse(response);
    if (!response.ok) throw fail(502, "provider_error", "The connected provider rejected the request.");
    return value;
  } catch (error) {
    if (error instanceof HttpFailure) throw error;
    throw fail(502, "provider_unavailable", "The connected provider could not complete the request.");
  } finally {
    clearTimeout(timer);
  }
}

function errorResponseObject(value: unknown): JsonObject {
  return isRecord(value) ? value : {};
}

async function refreshedAccessToken(
  userId: string,
  provider: "google" | "microsoft",
  service: ReturnType<typeof serviceClient>,
): Promise<string> {
  const { data, error } = await service.from("oauth_connections")
    .select("encrypted_access_token,encrypted_refresh_token,expires_at,provider_email,scopes")
    .eq("user_id", userId)
    .eq("provider", provider)
    .maybeSingle();
  if (error) throw fail(503, "oauth_storage_unavailable", "The connector token could not be loaded.");
  if (!data || typeof data.encrypted_refresh_token !== "string") {
    throw fail(401, "oauth_not_connected", "Connect this provider before using its tools.");
  }

  const key = await deriveAesKey();
  let accessToken = "";
  try {
    if (typeof data.encrypted_access_token === "string") {
      accessToken = await decryptToken(data.encrypted_access_token, key);
    }
  } catch {
    accessToken = "";
  }
  let refreshToken: string;
  try {
    refreshToken = await decryptToken(data.encrypted_refresh_token, key);
  } catch {
    throw fail(503, "oauth_token_invalid", "The stored connector credentials could not be decrypted.");
  }

  const expiry = typeof data.expires_at === "string" ? Date.parse(data.expires_at) : NaN;
  if (accessToken && Number.isFinite(expiry) && expiry > Date.now() + 60_000) {
    return accessToken;
  }

  const isGoogle = provider === "google";
  const tokenUrl = isGoogle
    ? "https://oauth2.googleapis.com/token"
    : "https://login.microsoftonline.com/common/oauth2/v2.0/token";
  const form = new URLSearchParams({
    client_id: requiredEnv(isGoogle ? "GOOGLE_OAUTH_CLIENT_ID" : "MS_OAUTH_CLIENT_ID"),
    client_secret: requiredEnv(isGoogle ? "GOOGLE_OAUTH_CLIENT_SECRET" : "MS_OAUTH_CLIENT_SECRET"),
    grant_type: "refresh_token",
    refresh_token: refreshToken,
    ...(isGoogle ? {} : { scope: MS_SCOPES.join(" ") }),
  });
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), UPSTREAM_TIMEOUT_MS);
  let tokenResponse: Response;
  let tokenValue: unknown;
  try {
    tokenResponse = await fetch(tokenUrl, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded", Accept: "application/json" },
      body: form.toString(),
      redirect: "error",
      signal: controller.signal,
    });
    tokenValue = await parseResponse(tokenResponse);
  } catch (error) {
    if (error instanceof HttpFailure) throw error;
    throw fail(401, "oauth_refresh_failed", "Reconnect the provider to continue.");
  } finally {
    clearTimeout(timer);
  }
  if (!tokenResponse.ok || !isRecord(tokenValue) || !text(tokenValue.access_token)) {
    throw fail(401, "oauth_refresh_failed", "Reconnect the provider to continue.");
  }

  accessToken = text(tokenValue.access_token);
  refreshToken = text(tokenValue.refresh_token) || refreshToken;
  const expiresIn = Number(tokenValue.expires_in);
  const expiresAt = new Date(Date.now() + (Number.isFinite(expiresIn) && expiresIn > 0 ? expiresIn : 3600) * 1000).toISOString();
  const update: JsonObject = {
    encrypted_access_token: await encryptToken(accessToken, key),
    encrypted_refresh_token: await encryptToken(refreshToken, key),
    expires_at: expiresAt,
    updated_at: new Date().toISOString(),
  };
  if (text(tokenValue.scope)) update.scopes = text(tokenValue.scope);
  const { error: updateError } = await service.from("oauth_connections")
    .update(update)
    .eq("user_id", userId)
    .eq("provider", provider);
  if (updateError) throw fail(503, "oauth_storage_unavailable", "Refreshed credentials could not be saved.");
  return accessToken;
}

async function connectorConnected(
  userId: string,
  provider: "google" | "microsoft",
  service: ReturnType<typeof serviceClient>,
): Promise<boolean> {
  const { data, error } = await service.from("oauth_connections")
    .select("id")
    .eq("user_id", userId)
    .eq("provider", provider)
    .maybeSingle();
  if (error) throw fail(503, "oauth_storage_unavailable", "Connection status is unavailable.");
  return Boolean(data);
}

function encodePath(value: string): string {
  return encodeURIComponent(value);
}

function cleanGoogleFile(value: unknown): JsonObject {
  const row = isRecord(value) ? value : {};
  return {
    id: row.id ?? null,
    name: row.name ?? null,
    mime_type: row.mimeType ?? null,
    modified_at: row.modifiedTime ?? null,
    web_url: row.webViewLink ?? null,
  };
}

async function googleTool(
  accessToken: string,
  toolName: string,
  args: JsonObject,
): Promise<unknown> {
  if (toolName === "drive_search") {
    const query = requiredString(args, "query", 500);
    const pageSize = boundedInteger(args.page_size, 20, 1, 100);
    const escaped = query.replace(/\\/g, "\\\\").replace(/'/g, "\\'");
    const url = new URL("https://www.googleapis.com/drive/v3/files");
    url.searchParams.set("q", `fullText contains '${escaped}' and trashed = false`);
    url.searchParams.set("pageSize", String(pageSize));
    url.searchParams.set("fields", "files(id,name,mimeType,modifiedTime,webViewLink),nextPageToken");
    const value = errorResponseObject(await requestJson(url.toString(), accessToken));
    const files = Array.isArray(value.files) ? value.files.map(cleanGoogleFile) : [];
    return { files, next_page_token: value.nextPageToken ?? null };
  }
  if (toolName === "sheets_read_range") {
    const spreadsheetId = requiredString(args, "spreadsheet_id", 256);
    const range = requiredString(args, "range", 512);
    const url = `https://sheets.googleapis.com/v4/spreadsheets/${encodePath(spreadsheetId)}/values/${encodePath(range)}`;
    const value = errorResponseObject(await requestJson(url, accessToken));
    return { range: value.range ?? range, major_dimension: value.majorDimension ?? "ROWS", values: value.values ?? [] };
  }
  if (toolName === "sheets_write_range") {
    requireApproval(args);
    const spreadsheetId = requiredString(args, "spreadsheet_id", 256);
    const range = requiredString(args, "range", 512);
    const values = requiredValues(args.values);
    const url = `https://sheets.googleapis.com/v4/spreadsheets/${encodePath(spreadsheetId)}/values/${encodePath(range)}?valueInputOption=USER_ENTERED`;
    const value = errorResponseObject(await requestJson(url, accessToken, "PUT", { values }));
    return {
      updated_range: value.updatedRange ?? null,
      updated_rows: value.updatedRows ?? 0,
      updated_columns: value.updatedColumns ?? 0,
      updated_cells: value.updatedCells ?? 0,
    };
  }
  if (toolName === "gmail_search") {
    const query = requiredString(args, "query", 500);
    const maxResults = boundedInteger(args.max_results, 10, 1, 20);
    const url = new URL("https://gmail.googleapis.com/gmail/v1/users/me/messages");
    url.searchParams.set("q", query);
    url.searchParams.set("maxResults", String(maxResults));
    const listed = errorResponseObject(await requestJson(url.toString(), accessToken));
    const messages = Array.isArray(listed.messages) ? listed.messages.slice(0, maxResults) : [];
    const summaries = await Promise.all(messages.map(async (entry) => {
      if (!isRecord(entry) || !text(entry.id)) return null;
      const detailUrl = new URL(`https://gmail.googleapis.com/gmail/v1/users/me/messages/${encodePath(text(entry.id))}`);
      detailUrl.searchParams.set("format", "metadata");
      detailUrl.searchParams.append("metadataHeaders", "Subject");
      detailUrl.searchParams.append("metadataHeaders", "From");
      detailUrl.searchParams.append("metadataHeaders", "Date");
      const detail = errorResponseObject(await requestJson(detailUrl.toString(), accessToken));
      const payload = isRecord(detail.payload) ? detail.payload : {};
      const headers = Array.isArray(payload.headers) ? payload.headers : [];
      const header = (name: string): string | null => {
        const match = headers.find((item) => isRecord(item) && text(item.name).toLowerCase() === name.toLowerCase());
        return isRecord(match) ? text(match.value) || null : null;
      };
      return {
        id: detail.id ?? entry.id,
        thread_id: detail.threadId ?? entry.threadId ?? null,
        snippet: detail.snippet ?? null,
        subject: header("Subject"),
        from: header("From"),
        date: header("Date"),
      };
    }));
    return { messages: summaries.filter((item) => item !== null) };
  }
  if (toolName === "gmail_send_draft") {
    requireApproval(args);
    const draftId = requiredString(args, "draft_id", 256);
    const value = errorResponseObject(await requestJson(
      "https://gmail.googleapis.com/gmail/v1/users/me/drafts/send",
      accessToken,
      "POST",
      { id: draftId },
    ));
    return { message_id: value.id ?? null, thread_id: value.threadId ?? null, sent: true };
  }
  if (toolName === "calendar_list_events") {
    const maxResults = boundedInteger(args.max_results, 25, 1, 100);
    const url = new URL("https://www.googleapis.com/calendar/v3/calendars/primary/events");
    url.searchParams.set("singleEvents", "true");
    url.searchParams.set("orderBy", "startTime");
    url.searchParams.set("maxResults", String(maxResults));
    const timeMin = optionalString(args, "time_min", 64);
    const timeMax = optionalString(args, "time_max", 64);
    if (timeMin) url.searchParams.set("timeMin", new Date(timeMin).toISOString());
    if (timeMax) url.searchParams.set("timeMax", new Date(timeMax).toISOString());
    const value = errorResponseObject(await requestJson(url.toString(), accessToken));
    const items = Array.isArray(value.items) ? value.items : [];
    return {
      events: items.map((item) => {
        const row = isRecord(item) ? item : {};
        return {
          id: row.id ?? null,
          summary: row.summary ?? null,
          description: row.description ?? null,
          start: row.start ?? null,
          end: row.end ?? null,
          html_link: row.htmlLink ?? null,
        };
      }),
    };
  }
  if (toolName === "calendar_create_event") {
    requireApproval(args);
    const summary = requiredString(args, "summary", 512);
    const start = requiredString(args, "start", 64);
    const end = requiredString(args, "end", 64);
    if (!Number.isFinite(Date.parse(start)) || !Number.isFinite(Date.parse(end))) {
      throw fail(400, "invalid_arguments", "start and end must be valid ISO-8601 dates.");
    }
    const timeZone = optionalString(args, "time_zone", 128);
    const event: JsonObject = {
      summary,
      start: { dateTime: start, ...(timeZone ? { timeZone } : {}) },
      end: { dateTime: end, ...(timeZone ? { timeZone } : {}) },
    };
    const description = optionalString(args, "description", 4000);
    if (description) event.description = description;
    const value = errorResponseObject(await requestJson(
      "https://www.googleapis.com/calendar/v3/calendars/primary/events",
      accessToken,
      "POST",
      event,
    ));
    return { event_id: value.id ?? null, html_link: value.htmlLink ?? null, summary: value.summary ?? summary, start: value.start ?? event.start, end: value.end ?? event.end };
  }
  throw fail(404, "tool_not_found", "The requested Google Workspace tool is not available.");
}

function cleanGraphEvent(value: unknown): JsonObject {
  const row = isRecord(value) ? value : {};
  return {
    id: row.id ?? null,
    subject: row.subject ?? null,
    start: row.start ?? null,
    end: row.end ?? null,
    location: isRecord(row.location) ? row.location.displayName ?? null : null,
    web_url: row.webLink ?? null,
  };
}

async function microsoftTool(
  accessToken: string,
  toolName: string,
  args: JsonObject,
): Promise<unknown> {
  if (toolName === "onedrive_search") {
    const query = requiredString(args, "query", 500);
    const pageSize = boundedInteger(args.page_size, 20, 1, 100);
    const escaped = encodeURIComponent(query);
    const url = new URL(`https://graph.microsoft.com/v1.0/me/drive/root/search(q='${escaped}')`);
    url.searchParams.set("$select", "id,name,webUrl,size,lastModifiedDateTime,file,folder");
    url.searchParams.set("$top", String(pageSize));
    const value = errorResponseObject(await requestJson(url.toString(), accessToken));
    const items = Array.isArray(value.value) ? value.value : [];
    return {
      files: items.map((item) => {
        const row = isRecord(item) ? item : {};
        return {
          id: row.id ?? null,
          name: row.name ?? null,
          web_url: row.webUrl ?? null,
          size: row.size ?? null,
          modified_at: row.lastModifiedDateTime ?? null,
          is_folder: Boolean(row.folder),
        };
      }),
    };
  }
  if (toolName === "excel_read_range" || toolName === "excel_write_range") {
    if (toolName === "excel_write_range") requireApproval(args);
    const itemId = requiredString(args, "item_id", 512);
    const worksheet = requiredString(args, "worksheet", 256);
    const range = requiredString(args, "range", 256);
    const url = `https://graph.microsoft.com/v1.0/me/drive/items/${encodePath(itemId)}/workbook/worksheets/${encodePath(worksheet)}/range(address='${encodeURIComponent(range)}')`;
    if (toolName === "excel_read_range") {
      const value = errorResponseObject(await requestJson(url, accessToken));
      return { address: value.address ?? range, values: value.values ?? [], row_count: value.rowCount ?? null, column_count: value.columnCount ?? null };
    }
    const values = requiredValues(args.values);
    const value = errorResponseObject(await requestJson(url, accessToken, "PATCH", { values }));
    return { address: value.address ?? range, values: value.values ?? values, row_count: value.rowCount ?? null, column_count: value.columnCount ?? null };
  }
  if (toolName === "outlook_search") {
    const query = requiredString(args, "query", 500);
    const maxResults = boundedInteger(args.max_results, 10, 1, 20);
    const url = new URL("https://graph.microsoft.com/v1.0/me/messages");
    url.searchParams.set("$search", `"${query.replace(/"/g, "\\\"")}"`);
    url.searchParams.set("$select", "id,subject,from,receivedDateTime,bodyPreview");
    url.searchParams.set("$top", String(maxResults));
    const value = errorResponseObject(await requestJson(url.toString(), accessToken, "GET", undefined, { ConsistencyLevel: "eventual" }));
    const messages = Array.isArray(value.value) ? value.value : [];
    return {
      messages: messages.map((item) => {
        const row = isRecord(item) ? item : {};
        const from = isRecord(row.from) && isRecord(row.from.emailAddress) ? row.from.emailAddress : {};
        return {
          id: row.id ?? null,
          subject: row.subject ?? null,
          from: from.address ?? null,
          received_at: row.receivedDateTime ?? null,
          preview: row.bodyPreview ?? null,
        };
      }),
    };
  }
  if (toolName === "outlook_send_draft") {
    requireApproval(args);
    const messageId = requiredString(args, "message_id", 512);
    await requestJson(`https://graph.microsoft.com/v1.0/me/messages/${encodePath(messageId)}/send`, accessToken, "POST", {});
    return { message_id: messageId, sent: true };
  }
  if (toolName === "calendar_list_events") {
    const maxResults = boundedInteger(args.max_results, 25, 1, 100);
    const url = new URL("https://graph.microsoft.com/v1.0/me/events");
    url.searchParams.set("$select", "id,subject,start,end,location,webLink");
    url.searchParams.set("$top", String(maxResults));
    url.searchParams.set("$orderby", "start/dateTime");
    const value = errorResponseObject(await requestJson(url.toString(), accessToken));
    const events = Array.isArray(value.value) ? value.value : [];
    return { events: events.map(cleanGraphEvent) };
  }
  if (toolName === "calendar_create_event") {
    requireApproval(args);
    const summary = requiredString(args, "summary", 512);
    const start = requiredString(args, "start", 64);
    const end = requiredString(args, "end", 64);
    if (!Number.isFinite(Date.parse(start)) || !Number.isFinite(Date.parse(end))) {
      throw fail(400, "invalid_arguments", "start and end must be valid ISO-8601 dates.");
    }
    const timeZone = optionalString(args, "time_zone", 128) || "UTC";
    const event: JsonObject = {
      subject: summary,
      start: { dateTime: start, timeZone },
      end: { dateTime: end, timeZone },
      body: { contentType: "Text", content: optionalString(args, "description", 4000) ?? "" },
    };
    const value = errorResponseObject(await requestJson("https://graph.microsoft.com/v1.0/me/events", accessToken, "POST", event));
    return { event_id: value.id ?? null, web_link: value.webLink ?? null, summary: value.subject ?? summary, start: value.start ?? event.start, end: value.end ?? event.end };
  }
  throw fail(404, "tool_not_found", "The requested Microsoft 365 tool is not available.");
}

function safeMcpUrl(value: unknown): string {
  const raw = text(value);
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    throw fail(503, "mcp_endpoint_invalid", "The remote connector endpoint is unavailable.");
  }
  const hostname = url.hostname.toLowerCase().replace(/\.$/, "");
  const isIpLiteral = hostname.startsWith("[") || /^\d{1,3}(?:\.\d{1,3}){3}$/.test(hostname);
  const isLocalHost = hostname === "localhost" || hostname.endsWith(".localhost") ||
    hostname.endsWith(".local") || hostname.endsWith(".internal");
  if (
    url.protocol !== "https:" || !hostname || url.username || url.password ||
    url.search || url.hash || isIpLiteral || isLocalHost
  ) {
    throw fail(503, "mcp_endpoint_invalid", "Remote MCP endpoints must use a public HTTPS hostname without URL credentials or query data.");
  }
  return url.toString();
}

async function callRemoteMcp(
  connector: ConnectorRow,
  action: "list_tools" | "call_tool",
  toolName?: string,
  args: JsonObject = {},
  customHeaders: Record<string, string> = {},
): Promise<JsonObject> {
  if (!connector.mcp_url) throw fail(503, "mcp_endpoint_invalid", "The remote connector endpoint is unavailable.");
  const endpoint = safeMcpUrl(connector.mcp_url);
  const requestId = crypto.randomUUID();
  const rpcRequest: JsonObject = action === "list_tools"
    ? { jsonrpc: "2.0", id: requestId, method: "tools/list", params: {} }
    : { jsonrpc: "2.0", id: requestId, method: "tools/call", params: { name: toolName, arguments: args } };
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), UPSTREAM_TIMEOUT_MS);
  let response: Response;
  let payload: unknown;
  try {
    const headers = new Headers({ "Content-Type": "application/json", Accept: "application/json" });
    for (const [name, value] of Object.entries(customHeaders)) headers.set(name, value);
    response = await fetch(endpoint, {
      method: "POST",
      headers,
      body: JSON.stringify(rpcRequest),
      redirect: "error",
      signal: controller.signal,
    });
    payload = await parseResponse(response);
  } catch (error) {
    if (error instanceof HttpFailure) throw error;
    throw fail(502, "mcp_unavailable", "The remote connector could not complete the request.");
  } finally {
    clearTimeout(timer);
  }
  if (!response.ok || !isRecord(payload) || isRecord(payload.error)) {
    throw fail(502, "mcp_error", "The remote connector returned an error.");
  }
  const result = isRecord(payload.result) ? payload.result : null;
  if (!result) throw fail(502, "mcp_invalid_response", "The remote connector returned an invalid response.");
  if (action === "list_tools") {
    if (!Array.isArray(result.tools)) throw fail(502, "mcp_invalid_response", "The remote connector returned an invalid tools list.");
    return { tools: result.tools };
  }
  return { result };
}

async function listTools(
  userId: string,
  connector: ConnectorRow,
  service: ReturnType<typeof serviceClient>,
  customHeaders: Record<string, string>,
): Promise<JsonObject> {
  if (connector.kind === "builtin_google" && connector.slug === "google-workspace") {
    return {
      connector_slug: connector.slug,
      connected: await connectorConnected(userId, "google", service),
      tools: googleTools(),
    };
  }
  if (connector.kind === "builtin_microsoft" && connector.slug === "microsoft-365") {
    return {
      connector_slug: connector.slug,
      connected: await connectorConnected(userId, "microsoft", service),
      tools: microsoftTools(),
    };
  }
  if (connector.kind === "mcp_remote") {
    const result = await callRemoteMcp(connector, "list_tools", undefined, {}, customHeaders);
    return { connector_slug: connector.slug, ...result };
  }
  throw fail(400, "unsupported_connector", "This connector kind is not supported by the MCP broker.");
}

function remoteToolRequiresApproval(tool: unknown): boolean {
  if (!isRecord(tool)) return true;
  const annotations = isRecord(tool.annotations) ? tool.annotations : {};
  const name = text(tool.name);
  const description = text(tool.description);
  return tool.requires_approval === true || annotations.destructiveHint === true ||
    REMOTE_MUTATION_HINT.test(`${name} ${description}`) || annotations.readOnlyHint !== true;
}

async function callTool(
  user: User,
  connector: ConnectorRow,
  toolName: string,
  args: JsonObject,
  service: ReturnType<typeof serviceClient>,
  customHeaders: Record<string, string>,
  confirmed: boolean,
): Promise<JsonObject> {
  if (!/^[A-Za-z0-9_.-]{1,128}$/.test(toolName)) {
    throw fail(400, "invalid_tool_name", "tool_name is invalid.");
  }
  if (connector.kind === "mcp_remote") {
    // Re-read the schema immediately before execution so a stale client cache
    // cannot classify a newly-mutating tool as read-only. Missing annotations
    // fail closed and require the same explicit confirmation as write actions.
    const catalog = await callRemoteMcp(connector, "list_tools", undefined, {}, customHeaders);
    const tools = Array.isArray(catalog.tools) ? catalog.tools : [];
    const selectedTool = tools.find((tool) => isRecord(tool) && tool.name === toolName);
    if (!selectedTool) throw fail(404, "tool_not_found", "The requested remote MCP tool is not available.");
    if (remoteToolRequiresApproval(selectedTool) && !confirmed) {
      throw fail(409, "approval_required", "Confirm this external action in the app before calling the tool.");
    }
    return {
      connector_slug: connector.slug,
      tool_name: toolName,
      ...(await callRemoteMcp(connector, "call_tool", toolName, args, customHeaders)),
    };
  }
  if (connector.kind === "builtin_google" && connector.slug === "google-workspace") {
    const accessToken = await refreshedAccessToken(user.id, "google", service);
    return {
      connector_slug: connector.slug,
      tool_name: toolName,
      result: await googleTool(accessToken, toolName, args),
    };
  }
  if (connector.kind === "builtin_microsoft" && connector.slug === "microsoft-365") {
    const accessToken = await refreshedAccessToken(user.id, "microsoft", service);
    return {
      connector_slug: connector.slug,
      tool_name: toolName,
      result: await microsoftTool(accessToken, toolName, args),
    };
  }
  throw fail(400, "unsupported_connector", "This connector kind is not supported by the MCP broker.");
}

Deno.serve(async (req: Request): Promise<Response> => {
  if (req.method.toUpperCase() === "OPTIONS") return new Response("ok", { status: 200, headers: corsHeaders });
  if (req.method.toUpperCase() !== "POST") {
    return errorResponse(fail(405, "method_not_allowed", "Only POST requests are supported."));
  }
  try {
    const auth = await authenticate(req);
    if (!auth) return errorResponse(fail(401, "unauthorized", "A valid bearer token is required."));
    const service = serviceClient();
    await checkActive(auth.user.id, service);
    const value = await readJson(req);
    if (!isRecord(value)) throw fail(400, "invalid_request", "A JSON object is required.");
    const action = text(value.action);
    if (action !== "list_tools" && action !== "call_tool") {
      throw fail(400, "invalid_action", "action must be list_tools or call_tool.");
    }
    const slug = text(value.connector_slug);
    const connector = await loadConnector(auth.user.id, slug, service);
    const customHeaders = validateRemoteHeaders(connector, value.headers);
    if (action === "list_tools") {
      return jsonResponse(await listTools(auth.user.id, connector, service, customHeaders));
    }
    const toolName = text(value.tool_name);
    if (!toolName) throw fail(400, "invalid_tool_name", "tool_name is required for call_tool.");
    const args = objectArguments(value.arguments);
    return jsonResponse(await callTool(
      auth.user,
      connector,
      toolName,
      args,
      service,
      customHeaders,
      value.confirmed === true,
    ));
  } catch (error) {
    if (error instanceof HttpFailure) return errorResponse(error);
    return errorResponse(fail(500, "internal_error", "The connector request could not be completed."));
  }
});
