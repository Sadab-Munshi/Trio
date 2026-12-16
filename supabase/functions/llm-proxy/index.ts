import {
  createClient,
  type SupabaseClient,
  type User,
} from "https://esm.sh/@supabase/supabase-js@2.49.8";

const corsHeaders: Readonly<Record<string, string>> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers":
    "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Max-Age": "86400",
};

function handleOptions(req: Request): Response | null {
  if (req.method.toUpperCase() !== "OPTIONS") return null;
  return new Response("ok", { status: 200, headers: corsHeaders });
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

function eventStreamHeaders(): Headers {
  const headers = new Headers(corsHeaders);
  headers.set("Content-Type", "text/event-stream; charset=utf-8");
  headers.set("Cache-Control", "no-cache, no-transform");
  headers.set("Connection", "keep-alive");
  return headers;
}

interface AuthenticatedUser {
  user: User;
  accessToken: string;
  client: SupabaseClient;
}

function requiredEnv(name: string): string {
  const value = Deno.env.get(name)?.trim();
  if (!value) {
    throw new Error(`Missing required server environment variable: ${name}`);
  }
  return value;
}

async function getAuthenticatedUser(
  req: Request,
): Promise<AuthenticatedUser | null> {
  const authorization = req.headers.get("Authorization") ??
    req.headers.get("authorization");
  const match = authorization?.match(/^Bearer\s+(\S+)$/i);
  if (!match) return null;

  const accessToken = match[1];
  const url = requiredEnv("SUPABASE_URL");
  const anonKey = requiredEnv("SUPABASE_ANON_KEY");
  const client = createClient(url, anonKey, {
    auth: {
      autoRefreshToken: false,
      persistSession: false,
      detectSessionInUrl: false,
    },
    global: { headers: { Authorization: `Bearer ${accessToken}` } },
  });
  const { data, error } = await client.auth.getUser(accessToken);
  if (error || !data.user) return null;
  return { user: data.user, accessToken, client };
}

function getServiceClient(): SupabaseClient {
  const url = requiredEnv("SUPABASE_URL");
  const serviceRoleKey = requiredEnv("SUPABASE_SERVICE_ROLE_KEY");
  return createClient(url, serviceRoleKey, {
    auth: {
      autoRefreshToken: false,
      persistSession: false,
      detectSessionInUrl: false,
    },
  });
}

type Mode = "chat" | "agent";
type ProviderRoute = "gemini" | "openai" | "anthropic" | "openrouter";
type ProviderName = ProviderRoute | "google";

type JsonObject = Record<string, unknown>;

interface ModelReference {
  provider: ProviderName;
  route: ProviderRoute;
  modelId: string;
  /** Admin-controlled endpoint and secret name; never accepted from request JSON. */
  baseUrl?: string;
  apiKeySecret?: string;
}

interface ChatMessage extends JsonObject {
  role: string;
  content?: unknown;
  tool_calls?: JsonObject[];
}

interface FunctionTool extends JsonObject {
  type: "function";
  function: JsonObject;
}

interface ChatRequest {
  mode: Mode;
  messages: ChatMessage[];
  model?: string;
  stream: boolean;
  temperature?: number;
  max_tokens?: number;
  tools?: FunctionTool[];
  tool_choice?: unknown;
}

interface AppConfigRow extends JsonObject {
  chat_model: string;
  chat_base_url: string;
  chat_api_key_secret: string;
  agent_model: string;
  agent_base_url: string;
  agent_api_key_secret: string;
  fallback_models: unknown;
  proxy_enabled: boolean;
  default_daily_request_limit: number;
  default_daily_token_limit: number | string;
}

interface TokenUsage {
  input?: number;
  output?: number;
}

const DEFAULT_MODEL_TEXT = "google:gemini-2.5-flash";
const DEFAULT_OUTPUT_TOKENS = 2048;
const MAX_REQUEST_BYTES = 1_000_000;
const MAX_TOOLS = 128;
const APP_LOG_ERROR_MAX = 500;
const SUPPORTED_ROLES = new Set([
  "system",
  "developer",
  "user",
  "assistant",
  "tool",
]);

class ProxyFailure extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    readonly clientMessage: string,
    readonly logSummary: string,
  ) {
    super(logSummary);
    this.name = "ProxyFailure";
  }
}

function failure(
  status: number,
  code: string,
  clientMessage: string,
  logSummary: string,
): ProxyFailure {
  return new ProxyFailure(status, code, clientMessage, logSummary);
}

function isRecord(value: unknown): value is JsonObject {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function finiteInteger(value: unknown): number | null {
  if (value === null || value === undefined || value === "") return null;
  const number = typeof value === "number" ? value : Number(value);
  if (!Number.isFinite(number) || number < 0) return null;
  return Math.min(Math.floor(number), Number.MAX_SAFE_INTEGER);
}

function requiredNumber(value: unknown, field: string): number {
  if (value === null || value === undefined || value === "") {
    throw failure(
      503,
      "quota_unavailable",
      "Quota information is unavailable.",
      `${field} is invalid.`,
    );
  }
  const number = typeof value === "number" ? value : Number(value);
  if (!Number.isFinite(number) || number < 0) {
    throw failure(
      503,
      "quota_unavailable",
      "Quota information is unavailable.",
      `${field} is invalid.`,
    );
  }
  return Math.floor(number);
}

function byteLength(value: string): number {
  return new TextEncoder().encode(value).length;
}

function estimateTextTokens(value: string): number {
  if (!value) return 0;
  return Math.ceil(byteLength(value) / 4);
}

function contentText(value: unknown): string {
  if (typeof value === "string") return value;
  if (value === null || value === undefined) return "";
  if (Array.isArray(value)) {
    return value.map((part) => {
      if (typeof part === "string") return part;
      if (!isRecord(part)) return "";
      if (typeof part.text === "string") return part.text;
      if (part.type === "image_url" || part.type === "input_image") {
        return " [image] ";
      }
      return "";
    }).join(" ");
  }
  try {
    return JSON.stringify(value) ?? "";
  } catch {
    return "";
  }
}

function estimatePromptTokens(request: ChatRequest): number {
  let text = "";
  let images = 0;
  for (const message of request.messages) {
    text += `${message.role} ${contentText(message.content)}\n`;
    if (Array.isArray(message.content)) {
      images += message.content.filter((part) =>
        isRecord(part) &&
        (part.type === "image_url" || part.type === "input_image")
      ).length;
    }
    if (Array.isArray(message.tool_calls)) {
      for (const call of message.tool_calls) {
        const fn = isRecord(call.function) ? call.function : {};
        text += `${String(fn.name ?? "")} ${String(fn.arguments ?? "")}\n`;
      }
    }
  }
  const toolSchema = request.tools?.length ? JSON.stringify(request.tools) : "";
  return Math.max(
    1,
    estimateTextTokens(text) + request.messages.length * 4 + images * 768 +
      estimateTextTokens(toolSchema),
  );
}

function parseToolArguments(value: unknown): unknown {
  if (isRecord(value) || Array.isArray(value)) return value;
  if (typeof value !== "string" || value.length === 0) return {};
  try {
    return JSON.parse(value);
  } catch {
    return { raw: value };
  }
}

function parseToolResult(value: unknown): unknown {
  if (isRecord(value) || Array.isArray(value)) return value;
  if (typeof value === "string") {
    try {
      return JSON.parse(value);
    } catch {
      return { result: value };
    }
  }
  return { result: contentText(value) };
}

function parseRequest(value: unknown): ChatRequest {
  if (!isRecord(value)) {
    throw failure(
      400,
      "invalid_request",
      "Invalid chat completion request.",
      "Invalid request body.",
    );
  }
  const mode: Mode = value.mode === undefined ? "chat" : value.mode as Mode;
  if (mode !== "chat" && mode !== "agent") {
    throw failure(
      400,
      "invalid_request",
      "Mode must be chat or agent.",
      "Invalid request mode.",
    );
  }
  if (
    !Array.isArray(value.messages) || value.messages.length === 0 ||
    value.messages.length > 256
  ) {
    throw failure(
      400,
      "invalid_request",
      "A non-empty messages array is required.",
      "Invalid messages array.",
    );
  }
  const messages: ChatMessage[] = [];
  for (const item of value.messages) {
    if (
      !isRecord(item) || typeof item.role !== "string" ||
      !SUPPORTED_ROLES.has(item.role)
    ) {
      throw failure(
        400,
        "invalid_request",
        "A message has an unsupported role.",
        "Invalid message role.",
      );
    }
    if (
      item.role === "tool" &&
      (typeof item.tool_call_id !== "string" || !item.tool_call_id)
    ) {
      throw failure(
        400,
        "invalid_request",
        "Tool messages require tool_call_id.",
        "Invalid tool message.",
      );
    }
    if (item.tool_calls !== undefined) {
      if (!Array.isArray(item.tool_calls)) {
        throw failure(
          400,
          "invalid_request",
          "Assistant tool_calls must be an array.",
          "Invalid tool calls.",
        );
      }
      for (const call of item.tool_calls) {
        const fn = isRecord(call) && isRecord(call.function)
          ? call.function
          : null;
        if (
          !isRecord(call) || call.type !== "function" || !fn ||
          typeof fn.name !== "string" || !/^[A-Za-z0-9_-]{1,64}$/.test(fn.name)
        ) {
          throw failure(
            400,
            "invalid_request",
            "A tool call is invalid.",
            "Invalid tool call.",
          );
        }
      }
    }
    messages.push(item as ChatMessage);
  }

  let model: string | undefined;
  if (value.model !== undefined) {
    if (typeof value.model !== "string" || value.model.trim().length > 256) {
      throw failure(
        400,
        "invalid_request",
        "The model field is invalid.",
        "Invalid request model field.",
      );
    }
    model = value.model.trim() || undefined;
  }

  const stream = value.stream === undefined ? false : value.stream;
  if (typeof stream !== "boolean") {
    throw failure(
      400,
      "invalid_request",
      "The stream field must be boolean.",
      "Invalid stream field.",
    );
  }

  let temperature: number | undefined;
  if (value.temperature !== undefined) {
    if (
      typeof value.temperature !== "number" ||
      !Number.isFinite(value.temperature) ||
      value.temperature < 0 || value.temperature > 2
    ) {
      throw failure(
        400,
        "invalid_request",
        "Temperature must be between zero and two.",
        "Invalid temperature.",
      );
    }
    temperature = value.temperature;
  }

  let max_tokens: number | undefined;
  if (value.max_tokens !== undefined) {
    if (
      typeof value.max_tokens !== "number" ||
      !Number.isSafeInteger(value.max_tokens) ||
      value.max_tokens < 1 || value.max_tokens > 65_536
    ) {
      throw failure(
        400,
        "invalid_request",
        "max_tokens must be a positive integer.",
        "Invalid max_tokens.",
      );
    }
    max_tokens = value.max_tokens;
  }

  let tools: FunctionTool[] | undefined;
  if (value.tools !== undefined) {
    if (!Array.isArray(value.tools) || value.tools.length > MAX_TOOLS) {
      throw failure(
        400,
        "invalid_request",
        "The tools field is invalid.",
        "Invalid tools field.",
      );
    }
    tools = value.tools.map((tool) => {
      const fn = isRecord(tool) && isRecord(tool.function)
        ? tool.function
        : null;
      if (
        !isRecord(tool) || tool.type !== "function" || !fn ||
        typeof fn.name !== "string" || !/^[A-Za-z0-9_-]{1,64}$/.test(fn.name) ||
        (fn.parameters !== undefined && !isRecord(fn.parameters))
      ) {
        throw failure(
          400,
          "invalid_request",
          "Only valid function tools are supported.",
          "Invalid function tool.",
        );
      }
      return tool as FunctionTool;
    });
  }

  const tool_choice = value.tool_choice;
  if (tool_choice !== undefined) {
    const validString = typeof tool_choice === "string" &&
      ["auto", "none", "required"].includes(tool_choice);
    const fn = isRecord(tool_choice) && isRecord(tool_choice.function)
      ? tool_choice.function
      : null;
    const validFunction = isRecord(tool_choice) &&
      tool_choice.type === "function" && fn &&
      typeof fn.name === "string" && /^[A-Za-z0-9_-]{1,64}$/.test(fn.name);
    if (!validString && !validFunction) {
      throw failure(
        400,
        "invalid_request",
        "tool_choice is invalid.",
        "Invalid tool_choice.",
      );
    }
    if (tool_choice !== "none" && (!tools || tools.length === 0)) {
      throw failure(
        400,
        "invalid_request",
        "tool_choice requires function tools.",
        "tool_choice without tools.",
      );
    }
  }

  return {
    mode,
    messages,
    model,
    stream,
    temperature,
    max_tokens,
    tools,
    tool_choice,
  };
}

function providerRoute(value: string): ProviderRoute | null {
  switch (value.trim().toLowerCase()) {
    case "google":
    case "gemini":
      return "gemini";
    case "openai":
      return "openai";
    case "anthropic":
      return "anthropic";
    case "openrouter":
      return "openrouter";
    default:
      return null;
  }
}

function settingText(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

function normalizeCustomBaseUrl(value: unknown): string {
  const baseUrl = settingText(value);
  let parsed: URL;
  try {
    parsed = new URL(baseUrl);
  } catch {
    throw failure(
      503,
      "custom_endpoint_invalid",
      "The configured custom model endpoint is unavailable.",
      "Custom endpoint URL is invalid.",
    );
  }
  if (
    !/^https:\/\//i.test(baseUrl) || parsed.protocol !== "https:" ||
    !parsed.hostname || parsed.username || parsed.password || parsed.search ||
    parsed.hash || baseUrl.includes("?") || baseUrl.includes("#")
  ) {
    throw failure(
      503,
      "custom_endpoint_invalid",
      "The configured custom model endpoint is unavailable.",
      "Custom endpoint URL must be a credential-free HTTPS base URL without query or fragment.",
    );
  }
  return baseUrl.replace(/\/+$/, "");
}

function customModelReference(
  modelIdValue: unknown,
  baseUrlValue: unknown,
  apiKeySecretValue: unknown,
): ModelReference {
  const modelId = settingText(modelIdValue);
  if (!modelId || modelId.length > 256 || /[\u0000-\u001f\u007f]/.test(modelId)) {
    throw failure(
      503,
      "model_configuration_invalid",
      "The configured model is unavailable.",
      "Custom model ID is invalid.",
    );
  }
  const baseUrl = normalizeCustomBaseUrl(baseUrlValue);
  if (!baseUrl) {
    throw failure(
      503,
      "custom_endpoint_invalid",
      "The configured custom model endpoint is unavailable.",
      "Custom endpoint URL is empty.",
    );
  }
  return {
    provider: "openai",
    route: "openai",
    modelId,
    baseUrl,
    apiKeySecret: settingText(apiKeySecretValue) || undefined,
  };
}

function parseModelReference(value: unknown): ModelReference | null {
  if (typeof value !== "string") return null;
  const separator = value.indexOf(":");
  if (separator <= 0 || separator === value.length - 1) return null;
  const provider = value.slice(0, separator).trim().toLowerCase();
  const modelId = value.slice(separator + 1).trim();
  const route = providerRoute(provider);
  if (!route || !/^[A-Za-z0-9][A-Za-z0-9._/-]{0,254}$/.test(modelId)) {
    return null;
  }
  return { provider: provider as ProviderName, route, modelId };
}

function modelLabel(model: ModelReference): string {
  return model.baseUrl ? model.modelId : `${model.provider}:${model.modelId}`;
}

function sameModel(left: ModelReference, right: ModelReference): boolean {
  return left.route === right.route && left.modelId === right.modelId &&
    (left.baseUrl ?? "") === (right.baseUrl ?? "");
}

async function permittedRequestModel(
  service: ReturnType<typeof getServiceClient>,
  requested: string,
  mode: Mode,
): Promise<ModelReference> {
  const { data, error } = await service
    .from("model_catalog")
    .select("provider,model_id,base_url,api_key_secret")
    .eq("enabled", true)
    .in("role", [mode, "both"]);
  if (error || !Array.isArray(data)) {
    throw failure(
      503,
      "model_catalog_unavailable",
      "Model settings are unavailable.",
      "Model catalog lookup failed.",
    );
  }

  const fullReference = parseModelReference(requested);
  const matches: ModelReference[] = [];
  for (const row of data) {
    if (!isRecord(row) || typeof row.model_id !== "string") continue;
    const modelId = row.model_id.trim();
    const customBaseUrl = settingText(row.base_url);
    if (customBaseUrl) {
      // Custom catalog endpoints are admin-managed database values. A client
      // can select an enabled model ID but cannot supply or alter its URL.
      if (modelId === requested) {
        matches.push(
          customModelReference(modelId, customBaseUrl, row.api_key_secret),
        );
      }
      continue;
    }
    if (typeof row.provider !== "string") continue;
    const provider = row.provider.trim().toLowerCase();
    const route = providerRoute(provider);
    if (!route || !/^[A-Za-z0-9][A-Za-z0-9._/-]{0,254}$/.test(modelId)) {
      continue;
    }
    const candidate: ModelReference = {
      provider: provider as ProviderName,
      route,
      modelId,
      ...(settingText(row.api_key_secret)
        ? { apiKeySecret: settingText(row.api_key_secret) }
        : {}),
    };
    if (fullReference) {
      if (sameModel(candidate, fullReference)) matches.push(candidate);
    } else if (candidate.modelId === requested) {
      matches.push(candidate);
    }
  }

  if (matches.length !== 1) {
    throw failure(
      400,
      "model_not_permitted",
      "The requested model is not enabled for this mode.",
      "Requested model is not permitted.",
    );
  }
  return matches[0];
}

async function resolveModel(
  service: ReturnType<typeof getServiceClient>,
  config: AppConfigRow,
  userState: JsonObject,
  request: ChatRequest,
): Promise<ModelReference> {
  // Endpoint URLs and secret names come only from admin-managed database
  // settings/catalog rows; request JSON never supplies a base_url.
  const isChat = request.mode === "chat";
  const configured = settingText(
    userState[isChat ? "override_chat_model" : "override_agent_model"],
  ) || settingText(isChat ? config.chat_model : config.agent_model);
  const baseUrl = settingText(
    userState[isChat ? "override_chat_base_url" : "override_agent_base_url"],
  ) || settingText(isChat ? config.chat_base_url : config.agent_base_url);
  const apiKeySecret = settingText(
    userState[
      isChat ? "override_chat_api_key_secret" : "override_agent_api_key_secret"
    ],
  ) || settingText(
    isChat ? config.chat_api_key_secret : config.agent_api_key_secret,
  );

  if (baseUrl) {
    let modelId = configured;
    if (!modelId && request.model) {
      const selected = await permittedRequestModel(
        service,
        request.model,
        request.mode,
      );
      modelId = selected.modelId;
    }
    if (!modelId) {
      throw failure(
        503,
        "model_configuration_invalid",
        "The configured custom model is unavailable.",
        "Custom endpoint has no configured model ID.",
      );
    }
    return customModelReference(modelId, baseUrl, apiKeySecret);
  }

  if (configured) {
    const model = parseModelReference(configured);
    if (!model) {
      throw failure(
        503,
        "model_configuration_invalid",
        "The configured model is unavailable.",
        "Mode model configuration is invalid.",
      );
    }
    return apiKeySecret ? { ...model, apiKeySecret } : model;
  }
  if (request.model) {
    const selected = await permittedRequestModel(
      service,
      request.model,
      request.mode,
    );
    return apiKeySecret
      ? { ...selected, apiKeySecret }
      : selected;
  }
  const fallback = parseModelReference(DEFAULT_MODEL_TEXT);
  if (!fallback) {
    throw failure(
      500,
      "internal_error",
      "The proxy could not select a model.",
      "Default model configuration is invalid.",
    );
  }
  return apiKeySecret ? { ...fallback, apiKeySecret } : fallback;
}

function configuredFallbacks(
  value: unknown,
  primary: ModelReference,
): ModelReference[] {
  if (!Array.isArray(value)) return [];
  const candidates: ModelReference[] = [];
  for (const item of value.slice(0, 2)) {
    const parsed = parseModelReference(item);
    if (
      !parsed || sameModel(parsed, primary) ||
      candidates.some((other) => sameModel(other, parsed))
    ) continue;
    candidates.push(parsed);
  }
  return candidates;
}

function providerSecret(
  route: ProviderRoute,
  secretNameOverride?: string,
): string | null {
  const defaultSecretName = {
    gemini: "GEMINI_API_KEY",
    openai: "OPENAI_API_KEY",
    anthropic: "ANTHROPIC_API_KEY",
    openrouter: "OPENROUTER_API_KEY",
  }[route];
  const secretName = settingText(secretNameOverride) || defaultSecretName;
  if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(secretName)) return null;
  const value = Deno.env.get(secretName)?.trim();
  return value || null;
}

function imageUrl(value: unknown): string | null {
  if (typeof value === "string") return value;
  if (isRecord(value) && typeof value.url === "string") return value.url;
  return null;
}

function imageDataUrl(url: string): { mimeType: string; data: string } | null {
  const match = url.match(
    /^data:([A-Za-z0-9.+-]+\/[A-Za-z0-9.+-]+);base64,([A-Za-z0-9+/=]+)$/,
  );
  if (!match) return null;
  return { mimeType: match[1], data: match[2] };
}

function geminiContentParts(value: unknown): JsonObject[] {
  if (typeof value === "string") return value ? [{ text: value }] : [];
  if (!Array.isArray(value)) {
    const text = contentText(value);
    return text ? [{ text }] : [];
  }
  const parts: JsonObject[] = [];
  for (const item of value) {
    if (!isRecord(item)) continue;
    if (item.type === "text" && typeof item.text === "string") {
      parts.push({ text: item.text });
    } else if (item.type === "image_url") {
      const url = imageUrl(item.image_url);
      if (!url) {
        throw failure(
          400,
          "invalid_request",
          "The image input is invalid.",
          "Invalid Gemini image input.",
        );
      }
      const embedded = imageDataUrl(url);
      if (embedded) {
        parts.push({
          inlineData: { mimeType: embedded.mimeType, data: embedded.data },
        });
      } else if (
        url.startsWith(
          "https://generativelanguage.googleapis.com/v1beta/files/",
        )
      ) {
        parts.push({ fileData: { mimeType: "image/jpeg", fileUri: url } });
      } else {
        throw failure(
          400,
          "invalid_request",
          "Gemini image inputs must be base64 data or an uploaded Google file URI.",
          "Unsupported Gemini image URI.",
        );
      }
    }
  }
  return parts;
}

function geminiMessages(
  messages: ChatMessage[],
): { contents: JsonObject[]; systemParts: JsonObject[] } {
  const contents: JsonObject[] = [];
  const systemParts: JsonObject[] = [];
  const toolNames = new Map<string, string>();
  for (const message of messages) {
    if (message.role === "system" || message.role === "developer") {
      const text = contentText(message.content);
      if (text) systemParts.push({ text });
      continue;
    }
    if (message.role === "tool") {
      const callId = String(message.tool_call_id ?? "");
      const name = typeof message.name === "string"
        ? message.name
        : toolNames.get(callId);
      if (!name) {
        throw failure(
          400,
          "invalid_request",
          "A tool result could not be matched to its call.",
          "Unmatched tool result.",
        );
      }
      contents.push({
        role: "user",
        parts: [{
          functionResponse: {
            name,
            response: parseToolResult(message.content),
          },
        }],
      });
      continue;
    }

    const parts = geminiContentParts(message.content);
    if (message.role === "assistant" && Array.isArray(message.tool_calls)) {
      for (const call of message.tool_calls) {
        const fn = isRecord(call.function) ? call.function : {};
        const name = String(fn.name ?? "");
        const callId = String(call.id ?? `call_${crypto.randomUUID()}`);
        if (callId) toolNames.set(callId, name);
        parts.push({
          functionCall: { name, args: parseToolArguments(fn.arguments) },
        });
      }
    }
    if (parts.length === 0) parts.push({ text: "" });
    contents.push({
      role: message.role === "assistant" ? "model" : "user",
      parts,
    });
  }
  return { contents, systemParts };
}

function geminiTools(request: ChatRequest): JsonObject[] | undefined {
  if (!request.tools?.length) return undefined;
  const functionDeclarations = request.tools.map((tool) => {
    const fn = tool.function;
    return {
      name: fn.name,
      ...(typeof fn.description === "string"
        ? { description: fn.description }
        : {}),
      parameters: isRecord(fn.parameters)
        ? fn.parameters
        : { type: "object", properties: {} },
    };
  });
  return [{ functionDeclarations }];
}

function geminiToolChoice(choice: unknown): JsonObject | undefined {
  if (choice === undefined) return undefined;
  if (choice === "auto") return { functionCallingConfig: { mode: "AUTO" } };
  if (choice === "none") return { functionCallingConfig: { mode: "NONE" } };
  if (choice === "required") return { functionCallingConfig: { mode: "ANY" } };
  if (
    isRecord(choice) && isRecord(choice.function) &&
    typeof choice.function.name === "string"
  ) {
    return {
      functionCallingConfig: {
        mode: "ANY",
        allowedFunctionNames: [choice.function.name],
      },
    };
  }
  return undefined;
}

function anthropicImageBlock(url: string): JsonObject {
  const embedded = imageDataUrl(url);
  if (embedded) {
    return {
      type: "image",
      source: {
        type: "base64",
        media_type: embedded.mimeType,
        data: embedded.data,
      },
    };
  }
  if (url.startsWith("https://")) {
    return { type: "image", source: { type: "url", url } };
  }
  throw failure(
    400,
    "invalid_request",
    "The image URL is invalid.",
    "Unsupported Anthropic image URI.",
  );
}

function anthropicContent(value: unknown): unknown[] {
  if (typeof value === "string") {
    return value ? [{ type: "text", text: value }] : [];
  }
  if (!Array.isArray(value)) {
    const text = contentText(value);
    return text ? [{ type: "text", text }] : [];
  }
  const blocks: unknown[] = [];
  for (const item of value) {
    if (!isRecord(item)) continue;
    if (item.type === "text" && typeof item.text === "string") {
      blocks.push({ type: "text", text: item.text });
    } else if (item.type === "image_url") {
      const url = imageUrl(item.image_url);
      if (!url) {
        throw failure(
          400,
          "invalid_request",
          "The image input is invalid.",
          "Invalid Anthropic image input.",
        );
      }
      blocks.push(anthropicImageBlock(url));
    }
  }
  return blocks;
}

function anthropicMessages(
  messages: ChatMessage[],
): { system: string[]; messages: JsonObject[] } {
  const system: string[] = [];
  const converted: JsonObject[] = [];
  const toolNames = new Map<string, string>();
  for (const message of messages) {
    if (message.role === "system" || message.role === "developer") {
      const text = contentText(message.content);
      if (text) system.push(text);
      continue;
    }
    if (message.role === "tool") {
      const callId = String(message.tool_call_id ?? "");
      const toolName = typeof message.name === "string"
        ? message.name
        : toolNames.get(callId);
      if (!toolName) {
        throw failure(
          400,
          "invalid_request",
          "A tool result could not be matched to its call.",
          "Unmatched tool result.",
        );
      }
      converted.push({
        role: "user",
        content: [{
          type: "tool_result",
          tool_use_id: callId,
          content: contentText(message.content),
        }],
      });
      continue;
    }

    const content = anthropicContent(message.content);
    if (message.role === "assistant" && Array.isArray(message.tool_calls)) {
      for (const call of message.tool_calls) {
        const fn = isRecord(call.function) ? call.function : {};
        const id = String(call.id ?? `call_${crypto.randomUUID()}`);
        const name = String(fn.name ?? "");
        if (id) toolNames.set(id, name);
        content.push({
          type: "tool_use",
          id,
          name,
          input: parseToolArguments(fn.arguments),
        });
      }
    }
    converted.push({
      role: message.role === "assistant" ? "assistant" : "user",
      content,
    });
  }
  return { system, messages: converted };
}

function anthropicTools(request: ChatRequest): JsonObject[] | undefined {
  if (!request.tools?.length) return undefined;
  return request.tools.map((tool) => ({
    name: tool.function.name,
    ...(typeof tool.function.description === "string"
      ? { description: tool.function.description }
      : {}),
    input_schema: isRecord(tool.function.parameters)
      ? tool.function.parameters
      : { type: "object", properties: {} },
  }));
}

function anthropicToolChoice(choice: unknown): JsonObject | undefined {
  if (choice === undefined) return undefined;
  if (choice === "auto") return { type: "auto" };
  if (choice === "none") return { type: "none" };
  if (choice === "required") return { type: "any" };
  if (
    isRecord(choice) && isRecord(choice.function) &&
    typeof choice.function.name === "string"
  ) {
    return { type: "tool", name: choice.function.name };
  }
  return undefined;
}

interface ProviderRequest {
  url: string;
  headers: Record<string, string>;
  body: JsonObject;
}

function buildProviderRequest(
  model: ModelReference,
  request: ChatRequest,
  outputLimit: number,
): ProviderRequest {
  const apiKey = providerSecret(model.route, model.apiKeySecret);
  if (!apiKey) {
    throw failure(
      503,
      "provider_secret_missing",
      "The configured model provider is not ready.",
      "Provider API secret is not configured.",
    );
  }

  if (
    model.baseUrl || model.route === "openai" || model.route === "openrouter"
  ) {
    const url = model.baseUrl
      ? `${normalizeCustomBaseUrl(model.baseUrl)}/chat/completions`
      : model.route === "openai"
      ? "https://api.openai.com/v1/chat/completions"
      : "https://openrouter.ai/api/v1/chat/completions";
    const body: JsonObject = {
      model: model.modelId,
      messages: request.messages,
      stream: request.stream,
      max_tokens: outputLimit,
    };
    if (request.temperature !== undefined) {
      body.temperature = request.temperature;
    }
    if (request.tools?.length) body.tools = request.tools;
    if (request.tool_choice !== undefined) {
      body.tool_choice = request.tool_choice;
    }
    if (request.stream) body.stream_options = { include_usage: true };
    return {
      url,
      headers: {
        Authorization: `Bearer ${apiKey}`,
        "Content-Type": "application/json",
      },
      body,
    };
  }

  if (model.route === "gemini") {
    const { contents, systemParts } = geminiMessages(request.messages);
    const generationConfig: JsonObject = { maxOutputTokens: outputLimit };
    if (request.temperature !== undefined) {
      generationConfig.temperature = request.temperature;
    }
    const body: JsonObject = { contents, generationConfig };
    if (systemParts.length) body.systemInstruction = { parts: systemParts };
    const tools = geminiTools(request);
    if (tools) body.tools = tools;
    const toolConfig = geminiToolChoice(request.tool_choice);
    if (toolConfig) body.toolConfig = toolConfig;
    const action = request.stream
      ? "streamGenerateContent?alt=sse"
      : "generateContent";
    return {
      url: `https://generativelanguage.googleapis.com/v1beta/models/${
        encodeURIComponent(model.modelId)
      }:${action}`,
      headers: { "x-goog-api-key": apiKey, "Content-Type": "application/json" },
      body,
    };
  }

  const { system, messages } = anthropicMessages(request.messages);
  const body: JsonObject = {
    model: model.modelId,
    max_tokens: outputLimit,
    messages,
    stream: request.stream,
  };
  if (system.length) body.system = system.join("\n\n");
  if (request.temperature !== undefined) {
    body.temperature = Math.min(request.temperature, 1);
  }
  const tools = anthropicTools(request);
  if (tools) body.tools = tools;
  const toolChoice = anthropicToolChoice(request.tool_choice);
  if (toolChoice) body.tool_choice = toolChoice;
  return {
    url: "https://api.anthropic.com/v1/messages",
    headers: {
      "x-api-key": apiKey,
      "anthropic-version": "2023-06-01",
      "Content-Type": "application/json",
    },
    body,
  };
}

function isRetryableStatus(status: number): boolean {
  return status === 429 || (status >= 500 && status <= 599);
}

async function cancelBody(response: Response): Promise<void> {
  try {
    await response.body?.cancel();
  } catch {
    // A retry decision must not depend on draining an upstream error response.
  }
}

async function callProvider(
  primary: ModelReference,
  fallbacks: ModelReference[],
  request: ChatRequest,
  outputLimit: number,
): Promise<{ model: ModelReference; response: Response }> {
  const candidates = [primary, ...fallbacks.slice(0, 2)];
  for (let index = 0; index < candidates.length; index++) {
    const model = candidates[index];
    const providerRequest = buildProviderRequest(model, request, outputLimit);
    let response: Response;
    try {
      response = await fetch(providerRequest.url, {
        method: "POST",
        headers: providerRequest.headers,
        body: JSON.stringify(providerRequest.body),
      });
    } catch {
      throw failure(
        502,
        "upstream_unavailable",
        "The model provider is temporarily unavailable.",
        "Provider network request failed.",
      );
    }
    if (response.ok) return { model, response };

    const retryable = isRetryableStatus(response.status);
    await cancelBody(response);
    if (retryable && index < candidates.length - 1) continue;
    if (response.status === 429) {
      throw failure(
        429,
        "upstream_rate_limited",
        "The model provider is temporarily rate limited.",
        "Provider returned HTTP 429.",
      );
    }
    if (retryable) {
      throw failure(
        502,
        "upstream_unavailable",
        "The model provider is temporarily unavailable.",
        `Provider returned HTTP ${response.status}.`,
      );
    }
    throw failure(
      502,
      "upstream_error",
      "The model provider could not complete the request.",
      `Provider returned HTTP ${response.status}.`,
    );
  }
  throw failure(
    502,
    "upstream_unavailable",
    "The model provider is temporarily unavailable.",
    "No configured provider fallback succeeded.",
  );
}

function responseTokenUsage(value: unknown, route: ProviderRoute): TokenUsage {
  if (!isRecord(value)) return {};
  if (route === "anthropic") {
    const usage = isRecord(value.usage) ? value.usage : {};
    const input = finiteInteger(usage.input_tokens);
    const output = finiteInteger(usage.output_tokens);
    return {
      ...(input !== null ? { input } : {}),
      ...(output !== null ? { output } : {}),
    };
  }
  if (route === "gemini") {
    const usage = isRecord(value.usageMetadata) ? value.usageMetadata : {};
    const input = finiteInteger(usage.promptTokenCount);
    const output = finiteInteger(usage.candidatesTokenCount);
    const total = finiteInteger(usage.totalTokenCount);
    return {
      ...(input !== null ? { input } : {}),
      ...(output !== null
        ? { output }
        : input !== null && total !== null
        ? { output: Math.max(0, total - input) }
        : {}),
    };
  }
  const usage = isRecord(value.usage) ? value.usage : {};
  const input = finiteInteger(usage.prompt_tokens ?? usage.input_tokens);
  const output = finiteInteger(usage.completion_tokens ?? usage.output_tokens);
  return {
    ...(input !== null ? { input } : {}),
    ...(output !== null ? { output } : {}),
  };
}

function makeOpenAIUsage(input: number, output: number): JsonObject {
  return {
    prompt_tokens: input,
    completion_tokens: output,
    total_tokens: input + output,
  };
}

function openAIOutputText(choices: unknown): string {
  if (!Array.isArray(choices)) return "";
  const parts: string[] = [];
  for (const choice of choices) {
    if (!isRecord(choice) || !isRecord(choice.message)) continue;
    parts.push(contentText(choice.message.content));
    if (Array.isArray(choice.message.tool_calls)) {
      for (const call of choice.message.tool_calls) {
        if (isRecord(call) && isRecord(call.function)) {
          parts.push(String(call.function.arguments ?? ""));
        }
      }
    }
  }
  return parts.join(" ");
}

function normalizeOpenAIJson(
  payload: unknown,
  model: ModelReference,
  inputEstimate: number,
): { response: JsonObject; usage: TokenUsage } {
  if (!isRecord(payload) || !Array.isArray(payload.choices)) {
    throw failure(
      502,
      "invalid_provider_response",
      "The model provider returned an invalid response.",
      "Provider response could not be normalized.",
    );
  }
  const choices = payload.choices.map((choice, index) => {
    const item = isRecord(choice) ? choice : {};
    const message = isRecord(item.message) ? item.message : {};
    const normalizedMessage: JsonObject = {
      role: typeof message.role === "string" ? message.role : "assistant",
      content: message.content ?? null,
    };
    if (Array.isArray(message.tool_calls)) {
      normalizedMessage.tool_calls = message.tool_calls;
    }
    if (typeof message.refusal === "string") {
      normalizedMessage.refusal = message.refusal;
    }
    return {
      index: finiteInteger(item.index) ?? index,
      message: normalizedMessage,
      finish_reason: typeof item.finish_reason === "string"
        ? item.finish_reason
        : null,
    };
  });
  const rawUsage = responseTokenUsage(payload, model.route);
  const outputEstimate = estimateTextTokens(openAIOutputText(choices));
  const input = rawUsage.input ?? inputEstimate;
  const output = rawUsage.output ?? outputEstimate;
  return {
    response: {
      id: typeof payload.id === "string"
        ? payload.id
        : `chatcmpl-${crypto.randomUUID()}`,
      object: "chat.completion",
      created: finiteInteger(payload.created) ?? Math.floor(Date.now() / 1000),
      model: model.modelId,
      choices,
      usage: makeOpenAIUsage(input, output),
    },
    usage: { input, output },
  };
}

function geminiFinishReason(reason: unknown): string {
  switch (String(reason ?? "").toUpperCase()) {
    case "MAX_TOKENS":
      return "length";
    case "SAFETY":
    case "BLOCKLIST":
    case "PROHIBITED_CONTENT":
    case "IMAGE_SAFETY":
      return "content_filter";
    default:
      return "stop";
  }
}

function geminiJson(
  payload: unknown,
  model: ModelReference,
  inputEstimate: number,
): {
  response: JsonObject;
  usage: TokenUsage;
} {
  if (!isRecord(payload)) {
    throw failure(
      502,
      "invalid_provider_response",
      "The model provider returned an invalid response.",
      "Gemini response could not be normalized.",
    );
  }
  const candidates = Array.isArray(payload.candidates)
    ? payload.candidates
    : [];
  const candidate = isRecord(candidates[0]) ? candidates[0] : {};
  const content = isRecord(candidate.content) ? candidate.content : {};
  const parts = Array.isArray(content.parts) ? content.parts : [];
  const text: string[] = [];
  const toolCalls: JsonObject[] = [];
  for (const part of parts) {
    if (!isRecord(part)) continue;
    if (typeof part.text === "string") text.push(part.text);
    if (
      isRecord(part.functionCall) && typeof part.functionCall.name === "string"
    ) {
      const call = part.functionCall;
      toolCalls.push({
        id: typeof call.id === "string"
          ? call.id
          : `call_${crypto.randomUUID()}`,
        type: "function",
        function: {
          name: call.name,
          arguments: typeof call.args === "string"
            ? call.args
            : JSON.stringify(call.args ?? {}),
        },
      });
    }
  }
  const toolUsage = responseTokenUsage(payload, "gemini");
  const outputEstimate = estimateTextTokens(
    `${text.join(" ")} ${
      toolCalls.map((call) =>
        isRecord(call.function) ? String(call.function.arguments ?? "") : ""
      ).join(" ")
    }`,
  );
  const input = toolUsage.input ?? inputEstimate;
  const output = toolUsage.output ?? outputEstimate;
  const finish = toolCalls.length
    ? "tool_calls"
    : geminiFinishReason(candidate.finishReason);
  const message: JsonObject = {
    role: "assistant",
    content: text.length ? text.join("") : null,
  };
  if (toolCalls.length) message.tool_calls = toolCalls;
  return {
    response: {
      id: `chatcmpl-${String(payload.responseId ?? crypto.randomUUID())}`,
      object: "chat.completion",
      created: Math.floor(Date.now() / 1000),
      model: model.modelId,
      choices: [{ index: 0, message, finish_reason: finish }],
      usage: makeOpenAIUsage(input, output),
    },
    usage: { input, output },
  };
}

function anthropicFinishReason(reason: unknown): string {
  switch (String(reason ?? "")) {
    case "max_tokens":
      return "length";
    case "tool_use":
      return "tool_calls";
    default:
      return "stop";
  }
}

function anthropicJson(
  payload: unknown,
  model: ModelReference,
  inputEstimate: number,
): {
  response: JsonObject;
  usage: TokenUsage;
} {
  if (!isRecord(payload) || !Array.isArray(payload.content)) {
    throw failure(
      502,
      "invalid_provider_response",
      "The model provider returned an invalid response.",
      "Anthropic response could not be normalized.",
    );
  }
  const text: string[] = [];
  const toolCalls: JsonObject[] = [];
  for (const block of payload.content) {
    if (!isRecord(block)) continue;
    if (block.type === "text" && typeof block.text === "string") {
      text.push(block.text);
    }
    if (block.type === "tool_use" && typeof block.name === "string") {
      toolCalls.push({
        id: typeof block.id === "string"
          ? block.id
          : `call_${crypto.randomUUID()}`,
        type: "function",
        function: {
          name: block.name,
          arguments: JSON.stringify(block.input ?? {}),
        },
      });
    }
  }
  const rawUsage = responseTokenUsage(payload, "anthropic");
  const outputEstimate = estimateTextTokens(
    `${text.join(" ")} ${
      toolCalls.map((call) =>
        isRecord(call.function) ? String(call.function.arguments ?? "") : ""
      ).join(" ")
    }`,
  );
  const input = rawUsage.input ?? inputEstimate;
  const output = rawUsage.output ?? outputEstimate;
  const message: JsonObject = {
    role: "assistant",
    content: text.length ? text.join("") : null,
  };
  if (toolCalls.length) message.tool_calls = toolCalls;
  return {
    response: {
      id: `chatcmpl-${String(payload.id ?? crypto.randomUUID())}`,
      object: "chat.completion",
      created: Math.floor(Date.now() / 1000),
      model: model.modelId,
      choices: [{
        index: 0,
        message,
        finish_reason: toolCalls.length
          ? "tool_calls"
          : anthropicFinishReason(payload.stop_reason),
      }],
      usage: makeOpenAIUsage(input, output),
    },
    usage: { input, output },
  };
}

async function parseProviderJson(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch {
    throw failure(
      502,
      "invalid_provider_response",
      "The model provider returned an invalid response.",
      "Provider response was not valid JSON.",
    );
  }
}

async function recordUsage(
  service: ReturnType<typeof getServiceClient>,
  userId: string,
  inputTokens: number,
  outputTokens: number,
): Promise<boolean> {
  try {
    const { error } = await service.rpc("record_usage", {
      p_user: userId,
      p_requests: 1,
      p_in: finiteInteger(inputTokens) ?? 0,
      p_out: finiteInteger(outputTokens) ?? 0,
      p_cost: 0,
    });
    return !error;
  } catch {
    return false;
  }
}

async function writeFailureLog(
  service: ReturnType<typeof getServiceClient>,
  userId: string,
  mode: Mode | null,
  model: ModelReference | null,
  summary: string,
): Promise<void> {
  const errorSummary = summary.slice(0, APP_LOG_ERROR_MAX);
  try {
    await service.from("app_logs").insert({
      user_id: userId,
      app_version: null,
      mode,
      model_used: model ? modelLabel(model).slice(0, 256) : null,
      connector_used: null,
      status: "error",
      error_summary: errorSummary,
    });
  } catch {
    // Logging is best-effort; never replace the sanitized client response.
  }
}

function errorBody(error: ProxyFailure): JsonObject {
  const type = error.status === 429
    ? "rate_limit_error"
    : error.status === 401
    ? "authentication_error"
    : error.status >= 500
    ? "server_error"
    : "invalid_request_error";
  return {
    error: { message: error.clientMessage, type, code: error.code },
  };
}

function errorResponse(
  error: ProxyFailure,
  extraHeaders?: HeadersInit,
): Response {
  return jsonResponse(errorBody(error), error.status, extraHeaders);
}

interface QuotaSnapshot {
  requestLimit: number;
  tokenLimit: number;
  requestsUsed: number;
  tokensUsed: number;
}

async function loadConfigAndQuota(
  service: ReturnType<typeof getServiceClient>,
  userId: string,
): Promise<{
  config: AppConfigRow;
  userState: JsonObject;
  quota: QuotaSnapshot;
}> {
  const { data: configData, error: configError } = await service
    .from("app_config")
    .select(
      "chat_model,chat_base_url,chat_api_key_secret,agent_model,agent_base_url,agent_api_key_secret,fallback_models,proxy_enabled,default_daily_request_limit,default_daily_token_limit",
    )
    .eq("id", 1)
    .maybeSingle();
  if (configError || !isRecord(configData)) {
    throw failure(
      503,
      "proxy_configuration_unavailable",
      "Proxy settings are unavailable.",
      "app_config singleton lookup failed.",
    );
  }
  const config = configData as AppConfigRow;
  if (config.proxy_enabled !== true) {
    throw failure(
      503,
      "proxy_disabled",
      "AI requests are temporarily disabled.",
      "Global proxy kill switch is disabled.",
    );
  }

  const utcDay = new Date().toISOString().slice(0, 10);
  const [stateResult, usageResult] = await Promise.all([
    service.from("user_admin_state")
      .select(
        "status,daily_request_limit,daily_token_limit,override_chat_model,override_chat_base_url,override_chat_api_key_secret,override_agent_model,override_agent_base_url,override_agent_api_key_secret",
      )
      .eq("user_id", userId)
      .maybeSingle(),
    service.from("model_usage_daily")
      .select("requests,input_tokens,output_tokens")
      .eq("user_id", userId)
      .eq("day", utcDay)
      .maybeSingle(),
  ]);
  if (stateResult.error || usageResult.error) {
    throw failure(
      503,
      "quota_unavailable",
      "Quota information is unavailable.",
      "User quota lookup failed.",
    );
  }

  const state = isRecord(stateResult.data) ? stateResult.data : {};
  const usage = isRecord(usageResult.data) ? usageResult.data : {};
  if (state.status === "suspended") {
    throw failure(
      403,
      "account_suspended",
      "This account is suspended.",
      "Account is suspended.",
    );
  }

  const defaults = {
    requestLimit: requiredNumber(
      config.default_daily_request_limit,
      "app_config.default_daily_request_limit",
    ),
    tokenLimit: requiredNumber(
      config.default_daily_token_limit,
      "app_config.default_daily_token_limit",
    ),
  };
  const requestLimit = state.daily_request_limit === null ||
      state.daily_request_limit === undefined
    ? defaults.requestLimit
    : requiredNumber(
      state.daily_request_limit,
      "user_admin_state.daily_request_limit",
    );
  const tokenLimit =
    state.daily_token_limit === null || state.daily_token_limit === undefined
      ? defaults.tokenLimit
      : requiredNumber(
        state.daily_token_limit,
        "user_admin_state.daily_token_limit",
      );
  const requestsUsed = requiredNumber(
    usage.requests ?? 0,
    "model_usage_daily.requests",
  );
  const inputUsed = requiredNumber(
    usage.input_tokens ?? 0,
    "model_usage_daily.input_tokens",
  );
  const outputUsed = requiredNumber(
    usage.output_tokens ?? 0,
    "model_usage_daily.output_tokens",
  );
  return {
    config,
    userState: state,
    quota: {
      requestLimit,
      tokenLimit,
      requestsUsed,
      tokensUsed: inputUsed + outputUsed,
    },
  };
}

function allowedOutputTokens(
  request: ChatRequest,
  quota: QuotaSnapshot,
  inputEstimate: number,
): number {
  if (quota.requestsUsed >= quota.requestLimit) {
    throw failure(
      429,
      "daily_request_limit",
      "The daily request limit has been reached.",
      "Daily request limit reached.",
    );
  }
  const remaining = quota.tokenLimit - quota.tokensUsed - inputEstimate;
  if (remaining < 1) {
    throw failure(
      429,
      "daily_token_limit",
      "The daily token limit has been reached.",
      "Daily token limit reached.",
    );
  }
  return Math.max(
    1,
    Math.min(request.max_tokens ?? DEFAULT_OUTPUT_TOKENS, remaining),
  );
}

interface UsageTracker {
  input?: number;
  output?: number;
  outputText: string;
}

function updateUsageTracker(tracker: UsageTracker, usage: TokenUsage): void {
  if (usage.input !== undefined) tracker.input = usage.input;
  if (usage.output !== undefined) tracker.output = usage.output;
}

function textFromDelta(value: unknown): string {
  if (typeof value === "string") return value;
  if (Array.isArray(value)) return contentText(value);
  return "";
}

interface StreamContext {
  id: string;
  model: string;
  created: number;
  usage: UsageTracker;
  finishSent: boolean;
  finishReason: string | null;
  toolCallsSeen: boolean;
}

function newStreamContext(
  model: ModelReference,
  inputEstimate: number,
): StreamContext {
  return {
    id: `chatcmpl-${crypto.randomUUID()}`,
    model: model.modelId,
    created: Math.floor(Date.now() / 1000),
    usage: { input: inputEstimate, outputText: "" },
    finishSent: false,
    finishReason: null,
    toolCallsSeen: false,
  };
}

function openAIChunk(
  context: StreamContext,
  delta: JsonObject,
  finishReason: string | null = null,
): JsonObject {
  return {
    id: context.id,
    object: "chat.completion.chunk",
    created: context.created,
    model: context.model,
    choices: [{ index: 0, delta, finish_reason: finishReason }],
  };
}

interface StreamCallbacks {
  emitEvent(value: unknown): void;
  emitDone(): void;
  emitError(error: ProxyFailure): void;
}

interface StreamProcessor {
  onStart?(callbacks: StreamCallbacks): void;
  onEvent(
    event: { event?: string; data: string },
    callbacks: StreamCallbacks,
  ): void;
  onEnd(callbacks: StreamCallbacks): Promise<void>;
  onError(callbacks: StreamCallbacks): Promise<void>;
  onCancel?(): Promise<void>;
}

class ServerSentEventParser {
  private buffer = "";
  private eventName: string | undefined;
  private dataLines: string[] = [];

  constructor(
    private readonly onEvent: (event: { event?: string; data: string }) => void,
  ) {}

  push(chunk: string): void {
    this.buffer += chunk;
    let newline = this.buffer.indexOf("\n");
    while (newline >= 0) {
      let line = this.buffer.slice(0, newline);
      this.buffer = this.buffer.slice(newline + 1);
      if (line.endsWith("\r")) line = line.slice(0, -1);
      this.consumeLine(line);
      newline = this.buffer.indexOf("\n");
    }
  }

  finish(): void {
    if (this.buffer.length) {
      let line = this.buffer;
      this.buffer = "";
      if (line.endsWith("\r")) line = line.slice(0, -1);
      this.consumeLine(line);
    }
    this.dispatch();
  }

  private consumeLine(line: string): void {
    if (line === "") {
      this.dispatch();
      return;
    }
    if (line.startsWith(":")) return;
    const colon = line.indexOf(":");
    const field = colon < 0 ? line : line.slice(0, colon);
    let value = colon < 0 ? "" : line.slice(colon + 1);
    if (value.startsWith(" ")) value = value.slice(1);
    if (field === "event") this.eventName = value;
    if (field === "data") this.dataLines.push(value);
  }

  private dispatch(): void {
    if (this.dataLines.length || this.eventName) {
      this.onEvent({ event: this.eventName, data: this.dataLines.join("\n") });
    }
    this.dataLines = [];
    this.eventName = undefined;
  }
}

function makeStreamResponse(
  body: ReadableStream<Uint8Array>,
  processor: StreamProcessor,
): Response {
  let reader: ReadableStreamDefaultReader<Uint8Array> | null = null;
  let parser: ServerSentEventParser | null = null;
  let decoder: TextDecoder | null = null;
  let controllerRef: ReadableStreamDefaultController<Uint8Array> | null = null;
  let outputCount = 0;
  let finished = false;
  let cancelled = false;
  let doneSent = false;
  const encoder = new TextEncoder();

  const callbacks: StreamCallbacks = {
    emitEvent(value: unknown) {
      if (!controllerRef || finished || cancelled) return;
      controllerRef.enqueue(
        encoder.encode(`data: ${JSON.stringify(value)}\n\n`),
      );
      outputCount++;
    },
    emitDone() {
      if (!controllerRef || doneSent || cancelled) return;
      doneSent = true;
      controllerRef.enqueue(encoder.encode("data: [DONE]\n\n"));
      outputCount++;
    },
    emitError(error: ProxyFailure) {
      callbacks.emitEvent(errorBody(error));
    },
  };

  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      controllerRef = controller;
      reader = body.getReader();
      decoder = new TextDecoder();
      parser = new ServerSentEventParser((event) =>
        processor.onEvent(event, callbacks)
      );
      processor.onStart?.(callbacks);
    },
    async pull(controller) {
      if (finished || cancelled || !reader || !parser || !decoder) return;
      try {
        while (!finished && !cancelled) {
          const result = await reader.read();
          if (result.done) {
            parser.push(decoder.decode());
            parser.finish();
            await processor.onEnd(callbacks);
            finished = true;
            controller.close();
            return;
          }
          const before = outputCount;
          parser.push(decoder.decode(result.value, { stream: true }));
          if (outputCount > before) return;
        }
      } catch {
        if (cancelled || finished) return;
        try {
          await processor.onError(callbacks);
        } catch {
          callbacks.emitError(
            failure(
              502,
              "stream_error",
              "The model stream ended unexpectedly.",
              "Provider stream failed.",
            ),
          );
          callbacks.emitDone();
        }
        finished = true;
        try {
          controller.close();
        } catch {
          // The consumer may already have cancelled the response.
        }
      }
    },
    async cancel(reason) {
      if (finished || cancelled) return;
      cancelled = true;
      try {
        await reader?.cancel(reason);
      } catch {
        // Cancellation is best-effort.
      }
      try {
        await processor.onCancel?.();
      } catch {
        // Do not surface cancelled-stream cleanup failures to the runtime.
      }
    },
  });

  return new Response(stream, { status: 200, headers: eventStreamHeaders() });
}

function readSseJson(
  event: { event?: string; data: string },
): JsonObject | null {
  if (!event.data || event.data === "[DONE]") return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(event.data);
  } catch {
    throw new Error("Invalid provider event");
  }
  if (!isRecord(parsed)) return null;
  if (parsed.error !== undefined || event.event === "error") {
    throw new Error("Provider stream error");
  }
  return parsed;
}

function makeUsageCommitter(
  service: ReturnType<typeof getServiceClient>,
  userId: string,
  mode: Mode,
  model: ModelReference,
  usage: UsageTracker,
  inputEstimate: number,
): { commit: () => Promise<boolean>; log: (summary: string) => Promise<void> } {
  let committed: boolean | null = null;
  const commit = async (): Promise<boolean> => {
    if (committed !== null) return committed;
    const input = usage.input ?? inputEstimate;
    const output = usage.output ?? estimateTextTokens(usage.outputText);
    committed = await recordUsage(service, userId, input, output);
    return committed;
  };
  const log = (summary: string) =>
    writeFailureLog(service, userId, mode, model, summary);
  return { commit, log };
}

function createOpenAIStreamProcessor(
  service: ReturnType<typeof getServiceClient>,
  userId: string,
  mode: Mode,
  model: ModelReference,
  inputEstimate: number,
): StreamProcessor {
  const context = newStreamContext(model, inputEstimate);
  const committer = makeUsageCommitter(
    service,
    userId,
    mode,
    model,
    context.usage,
    inputEstimate,
  );
  let finishSeen = false;
  return {
    onEvent(event, callbacks) {
      if (event.data === "[DONE]") return;
      const payload = readSseJson(event);
      if (!payload) return;
      if (typeof payload.id === "string") context.id = payload.id;
      if (typeof payload.model === "string") context.model = payload.model;
      if (
        typeof payload.created === "number" && Number.isFinite(payload.created)
      ) context.created = payload.created;
      updateUsageTracker(
        context.usage,
        responseTokenUsage(payload, model.route),
      );
      if (Array.isArray(payload.choices)) {
        for (const choice of payload.choices) {
          if (!isRecord(choice)) continue;
          const delta = isRecord(choice.delta) ? choice.delta : {};
          const content = textFromDelta(delta.content);
          if (content) context.usage.outputText += content;
          if (Array.isArray(delta.tool_calls)) {
            for (const call of delta.tool_calls) {
              if (isRecord(call) && isRecord(call.function)) {
                context.usage.outputText += String(
                  call.function.arguments ?? "",
                );
              }
            }
          }
          if (typeof choice.finish_reason === "string") {
            finishSeen = true;
            context.finishSent = true;
            context.finishReason = choice.finish_reason;
          }
        }
      }
      callbacks.emitEvent(payload);
    },
    async onEnd(callbacks) {
      if (!finishSeen) callbacks.emitEvent(openAIChunk(context, {}, "stop"));
      if (!await committer.commit()) {
        await committer.log("Usage recording failed.");
        callbacks.emitError(
          failure(
            503,
            "usage_tracking_error",
            "The completion could not be recorded.",
            "Usage recording failed.",
          ),
        );
      }
      callbacks.emitDone();
    },
    async onError(callbacks) {
      await committer.log("Provider stream failed.");
      if (!await committer.commit()) {
        await committer.log("Usage recording failed.");
      }
      callbacks.emitError(
        failure(
          502,
          "stream_error",
          "The model stream ended unexpectedly.",
          "Provider stream failed.",
        ),
      );
      callbacks.emitDone();
    },
    async onCancel() {
      await committer.log("Client disconnected during streaming.");
      if (!await committer.commit()) {
        await committer.log("Usage recording failed.");
      }
    },
  };
}

function geminiStreamProcessor(
  service: ReturnType<typeof getServiceClient>,
  userId: string,
  mode: Mode,
  model: ModelReference,
  inputEstimate: number,
): StreamProcessor {
  const context = newStreamContext(model, inputEstimate);
  const committer = makeUsageCommitter(
    service,
    userId,
    mode,
    model,
    context.usage,
    inputEstimate,
  );
  const toolCalls = new Map<
    string,
    { index: number; id: string; name: string; args: unknown }
  >();
  let nextToolIndex = 0;
  let toolCallsFlushed = false;

  const emitFinish = (callbacks: StreamCallbacks, reason: string) => {
    if (context.finishSent) return;
    context.finishSent = true;
    context.finishReason = reason;
    callbacks.emitEvent(openAIChunk(context, {}, reason));
  };
  const flushToolCalls = (callbacks: StreamCallbacks) => {
    if (toolCallsFlushed) return;
    toolCallsFlushed = true;
    for (const call of toolCalls.values()) {
      const args = typeof call.args === "string"
        ? call.args
        : JSON.stringify(call.args ?? {});
      context.usage.outputText += args;
      callbacks.emitEvent(openAIChunk(context, {
        tool_calls: [{
          index: call.index,
          id: call.id,
          type: "function",
          function: { name: call.name, arguments: args },
        }],
      }));
    }
  };
  const finalize = async (callbacks: StreamCallbacks) => {
    if (!context.finishSent) {
      flushToolCalls(callbacks);
      emitFinish(callbacks, toolCalls.size ? "tool_calls" : "stop");
    }
    if (!await committer.commit()) {
      await committer.log("Usage recording failed.");
      callbacks.emitError(
        failure(
          503,
          "usage_tracking_error",
          "The completion could not be recorded.",
          "Usage recording failed.",
        ),
      );
    }
    callbacks.emitDone();
  };

  return {
    onStart(callbacks) {
      callbacks.emitEvent(openAIChunk(context, { role: "assistant" }));
    },
    onEvent(event, callbacks) {
      const payload = readSseJson(event);
      if (!payload) return;
      if (isRecord(payload.usageMetadata)) {
        updateUsageTracker(
          context.usage,
          responseTokenUsage(payload, "gemini"),
        );
      }
      const candidates = Array.isArray(payload.candidates)
        ? payload.candidates
        : [];
      const candidate = isRecord(candidates[0]) ? candidates[0] : {};
      const content = isRecord(candidate.content) ? candidate.content : {};
      const parts = Array.isArray(content.parts) ? content.parts : [];
      let localCallIndex = 0;
      for (const part of parts) {
        if (!isRecord(part)) continue;
        if (typeof part.text === "string" && part.text) {
          context.usage.outputText += part.text;
          callbacks.emitEvent(openAIChunk(context, { content: part.text }));
        }
        if (
          isRecord(part.functionCall) &&
          typeof part.functionCall.name === "string"
        ) {
          const fn = part.functionCall;
          const callKey = typeof fn.id === "string"
            ? fn.id
            : `${fn.name}:${localCallIndex}`;
          localCallIndex++;
          const existing = toolCalls.get(callKey);
          if (existing) {
            if (isRecord(existing.args) && isRecord(fn.args)) {
              existing.args = { ...existing.args, ...fn.args };
            } else if (fn.args !== undefined) existing.args = fn.args;
          } else {
            toolCalls.set(callKey, {
              index: nextToolIndex++,
              id: typeof fn.id === "string"
                ? fn.id
                : `call_${crypto.randomUUID()}`,
              name: String(fn.name),
              args: fn.args ?? {},
            });
          }
        }
      }
      if (candidate.finishReason !== undefined) {
        flushToolCalls(callbacks);
        emitFinish(
          callbacks,
          toolCalls.size
            ? "tool_calls"
            : geminiFinishReason(candidate.finishReason),
        );
      }
    },
    onEnd: finalize,
    async onError(callbacks) {
      await committer.log("Provider stream failed.");
      if (!await committer.commit()) {
        await committer.log("Usage recording failed.");
      }
      callbacks.emitError(
        failure(
          502,
          "stream_error",
          "The model stream ended unexpectedly.",
          "Provider stream failed.",
        ),
      );
      callbacks.emitDone();
    },
    async onCancel() {
      await committer.log("Client disconnected during streaming.");
      if (!await committer.commit()) {
        await committer.log("Usage recording failed.");
      }
    },
  };
}

function anthropicStreamProcessor(
  service: ReturnType<typeof getServiceClient>,
  userId: string,
  mode: Mode,
  model: ModelReference,
  inputEstimate: number,
): StreamProcessor {
  const context = newStreamContext(model, inputEstimate);
  const committer = makeUsageCommitter(
    service,
    userId,
    mode,
    model,
    context.usage,
    inputEstimate,
  );
  const toolIndices = new Map<number, number>();
  let nextToolIndex = 0;

  const emitFinish = (callbacks: StreamCallbacks, reason: string) => {
    if (context.finishSent) return;
    context.finishSent = true;
    context.finishReason = reason;
    callbacks.emitEvent(openAIChunk(context, {}, reason));
  };
  const finalize = async (callbacks: StreamCallbacks) => {
    emitFinish(
      callbacks,
      context.finishReason ?? (context.toolCallsSeen ? "tool_calls" : "stop"),
    );
    if (!await committer.commit()) {
      await committer.log("Usage recording failed.");
      callbacks.emitError(
        failure(
          503,
          "usage_tracking_error",
          "The completion could not be recorded.",
          "Usage recording failed.",
        ),
      );
    }
    callbacks.emitDone();
  };

  return {
    onStart(callbacks) {
      callbacks.emitEvent(openAIChunk(context, { role: "assistant" }));
    },
    onEvent(event, callbacks) {
      const payload = readSseJson(event);
      if (!payload) return;
      switch (event.event) {
        case "message_start": {
          const message = isRecord(payload.message) ? payload.message : {};
          if (isRecord(message.usage)) {
            updateUsageTracker(
              context.usage,
              responseTokenUsage({ usage: message.usage }, "anthropic"),
            );
          }
          break;
        }
        case "content_block_start": {
          const index = finiteInteger(payload.index) ?? 0;
          const block = isRecord(payload.content_block)
            ? payload.content_block
            : {};
          if (
            block.type === "text" && typeof block.text === "string" &&
            block.text
          ) {
            context.usage.outputText += block.text;
            callbacks.emitEvent(openAIChunk(context, { content: block.text }));
          } else if (
            block.type === "tool_use" && typeof block.name === "string"
          ) {
            const toolIndex = nextToolIndex++;
            toolIndices.set(index, toolIndex);
            context.toolCallsSeen = true;
            callbacks.emitEvent(openAIChunk(context, {
              tool_calls: [{
                index: toolIndex,
                id: typeof block.id === "string"
                  ? block.id
                  : `call_${crypto.randomUUID()}`,
                type: "function",
                function: { name: block.name, arguments: "" },
              }],
            }));
          }
          break;
        }
        case "content_block_delta": {
          const index = finiteInteger(payload.index) ?? 0;
          const delta = isRecord(payload.delta) ? payload.delta : {};
          if (delta.type === "text_delta" && typeof delta.text === "string") {
            context.usage.outputText += delta.text;
            callbacks.emitEvent(openAIChunk(context, { content: delta.text }));
          } else if (
            delta.type === "input_json_delta" &&
            typeof delta.partial_json === "string"
          ) {
            const toolIndex = toolIndices.get(index) ?? nextToolIndex++;
            toolIndices.set(index, toolIndex);
            context.toolCallsSeen = true;
            context.usage.outputText += delta.partial_json;
            callbacks.emitEvent(openAIChunk(context, {
              tool_calls: [{
                index: toolIndex,
                function: { arguments: delta.partial_json },
              }],
            }));
          }
          break;
        }
        case "message_delta": {
          const delta = isRecord(payload.delta) ? payload.delta : {};
          if (isRecord(payload.usage)) {
            const output = finiteInteger(payload.usage.output_tokens);
            if (output !== null) context.usage.output = output;
          }
          if (typeof delta.stop_reason === "string") {
            const reason = anthropicFinishReason(delta.stop_reason);
            emitFinish(
              callbacks,
              context.toolCallsSeen ? "tool_calls" : reason,
            );
          }
          break;
        }
        case "error":
          throw new Error("Anthropic stream error");
      }
    },
    onEnd: finalize,
    async onError(callbacks) {
      await committer.log("Provider stream failed.");
      if (!await committer.commit()) {
        await committer.log("Usage recording failed.");
      }
      callbacks.emitError(
        failure(
          502,
          "stream_error",
          "The model stream ended unexpectedly.",
          "Provider stream failed.",
        ),
      );
      callbacks.emitDone();
    },
    async onCancel() {
      await committer.log("Client disconnected during streaming.");
      if (!await committer.commit()) {
        await committer.log("Usage recording failed.");
      }
    },
  };
}

function streamProcessor(
  route: ProviderRoute,
  service: ReturnType<typeof getServiceClient>,
  userId: string,
  mode: Mode,
  model: ModelReference,
  inputEstimate: number,
): StreamProcessor {
  if (route === "gemini") {
    return geminiStreamProcessor(service, userId, mode, model, inputEstimate);
  }
  if (route === "anthropic") {
    return anthropicStreamProcessor(
      service,
      userId,
      mode,
      model,
      inputEstimate,
    );
  }
  return createOpenAIStreamProcessor(
    service,
    userId,
    mode,
    model,
    inputEstimate,
  );
}

async function handleChatCompletion(
  auth: AuthenticatedUser,
  service: ReturnType<typeof getServiceClient>,
  request: ChatRequest,
  context: { mode: Mode | null; model: ModelReference | null },
): Promise<Response> {
  context.mode = request.mode;
  const { config, userState, quota } = await loadConfigAndQuota(
    service,
    auth.user.id,
  );
  const inputEstimate = estimatePromptTokens(request);
  const outputLimit = allowedOutputTokens(request, quota, inputEstimate);
  const model = await resolveModel(service, config, userState, request);
  context.model = model;
  const fallbacks = configuredFallbacks(config.fallback_models, model);
  const upstream = await callProvider(model, fallbacks, request, outputLimit);
  context.model = upstream.model;

  if (request.stream) {
    const contentType =
      upstream.response.headers.get("content-type")?.toLowerCase() ?? "";
    if (!contentType.includes("text/event-stream") || !upstream.response.body) {
      await cancelBody(upstream.response);
      throw failure(
        502,
        "invalid_provider_response",
        "The model provider returned an invalid stream.",
        "Provider stream response was not an event stream.",
      );
    }
    const processor = streamProcessor(
      upstream.model.route,
      service,
      auth.user.id,
      request.mode,
      upstream.model,
      inputEstimate,
    );
    return makeStreamResponse(upstream.response.body, processor);
  }

  const payload = await parseProviderJson(upstream.response);
  let normalized: { response: JsonObject; usage: TokenUsage };
  if (upstream.model.route === "gemini") {
    normalized = geminiJson(payload, upstream.model, inputEstimate);
  } else if (upstream.model.route === "anthropic") {
    normalized = anthropicJson(payload, upstream.model, inputEstimate);
  } else {
    normalized = normalizeOpenAIJson(payload, upstream.model, inputEstimate);
  }
  const input = normalized.usage.input ?? inputEstimate;
  const output = normalized.usage.output ?? 0;
  if (!await recordUsage(service, auth.user.id, input, output)) {
    throw failure(
      503,
      "usage_tracking_error",
      "The completion could not be recorded.",
      "Usage recording failed.",
    );
  }
  return jsonResponse(normalized.response);
}

Deno.serve(async (req: Request): Promise<Response> => {
  const preflight = handleOptions(req);
  if (preflight) return preflight;
  if (req.method.toUpperCase() !== "POST") {
    return errorResponse(
      failure(
        405,
        "method_not_allowed",
        "Only POST requests are supported.",
        "Unsupported HTTP method.",
      ),
      { Allow: "POST, OPTIONS" },
    );
  }

  let auth: AuthenticatedUser | null = null;
  let service: ReturnType<typeof getServiceClient> | null = null;
  const context: { mode: Mode | null; model: ModelReference | null } = {
    mode: null,
    model: null,
  };
  try {
    auth = await getAuthenticatedUser(req);
    if (!auth) {
      return errorResponse(
        failure(
          401,
          "unauthorized",
          "A valid bearer token is required.",
          "Authentication failed.",
        ),
      );
    }
    service = getServiceClient();

    const contentLength = Number(req.headers.get("content-length") ?? 0);
    if (Number.isFinite(contentLength) && contentLength > MAX_REQUEST_BYTES) {
      throw failure(
        413,
        "request_too_large",
        "The request body is too large.",
        "Request body exceeded size limit.",
      );
    }
    const rawBody = await req.text();
    if (byteLength(rawBody) > MAX_REQUEST_BYTES) {
      throw failure(
        413,
        "request_too_large",
        "The request body is too large.",
        "Request body exceeded size limit.",
      );
    }
    let parsed: unknown;
    try {
      parsed = JSON.parse(rawBody);
    } catch {
      throw failure(
        400,
        "invalid_request",
        "Request body must be valid JSON.",
        "Request body was not valid JSON.",
      );
    }
    const request = parseRequest(parsed);
    return await handleChatCompletion(auth, service, request, context);
  } catch (error) {
    const handled = error instanceof ProxyFailure ? error : failure(
      500,
      "internal_error",
      "The proxy could not complete the request.",
      "Unexpected proxy failure.",
    );
    if (auth && service) {
      await writeFailureLog(
        service,
        auth.user.id,
        context.mode,
        context.model,
        handled.logSummary,
      );
    }
    return errorResponse(handled);
  }
});
