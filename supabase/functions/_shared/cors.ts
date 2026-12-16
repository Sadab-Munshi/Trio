export const corsHeaders: Readonly<Record<string, string>> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers":
    "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Max-Age": "86400",
};

/** Return the standard CORS preflight response, or null for a normal request. */
export function handleOptions(req: Request): Response | null {
  if (req.method.toUpperCase() !== "OPTIONS") return null;
  return new Response("ok", { status: 200, headers: corsHeaders });
}

export function jsonResponse(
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

export function eventStreamHeaders(): Headers {
  const headers = new Headers(corsHeaders);
  headers.set("Content-Type", "text/event-stream; charset=utf-8");
  headers.set("Cache-Control", "no-cache, no-transform");
  headers.set("Connection", "keep-alive");
  return headers;
}
