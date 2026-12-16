import { createClient, type User } from "https://esm.sh/@supabase/supabase-js@2.49.8";

const MAX_REQUEST_BYTES = 8192;
const STORAGE_BUCKET = "trio-workspace-files";
const STORAGE_PAGE_SIZE = 1000;
const MAX_STORAGE_OBJECTS_PER_USER = 100_000;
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
  return { auth: { autoRefreshToken: false, persistSession: false, detectSessionInUrl: false } };
}

async function verifyAdmin(req: Request): Promise<AdminContext | HttpFailure> {
  const authorization = req.headers.get("Authorization") ?? req.headers.get("authorization");
  const match = authorization?.match(/^Bearer\s+(\S+)$/i);
  if (!match) return fail(401, "unauthorized", "A valid bearer token is required.");
  const url = requiredEnv("SUPABASE_URL");
  const userClient = createClient(url, requiredEnv("SUPABASE_ANON_KEY"), {
    ...clientOptions(),
    global: { headers: { Authorization: `Bearer ${match[1]}` } },
  });
  const { data: userData, error: userError } = await userClient.auth.getUser(match[1]);
  if (userError || !userData.user) return fail(401, "unauthorized", "A valid bearer token is required.");
  const { data: admin, error: adminError } = await userClient.rpc("is_admin");
  if (adminError) return fail(503, "admin_check_unavailable", "Administrator access could not be verified.");
  if (admin !== true) return fail(403, "forbidden", "Administrator access is required.");
  const serviceClient = createClient(url, requiredEnv("SUPABASE_SERVICE_ROLE_KEY"), clientOptions());
  return { user: userData.user, userClient, serviceClient };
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

async function removeUserStorageObjects(
  ctx: AdminContext,
  targetUserId: string,
): Promise<number> {
  const bucket = ctx.serviceClient.storage.from(STORAGE_BUCKET);
  const pendingFolders = [targetUserId];
  const visitedFolders = new Set<string>();
  const objectPaths: string[] = [];

  while (pendingFolders.length > 0) {
    const folder = pendingFolders.pop()!;
    if (visitedFolders.has(folder)) continue;
    visitedFolders.add(folder);
    let offset = 0;
    while (true) {
      const { data, error } = await bucket.list(folder, {
        limit: STORAGE_PAGE_SIZE,
        offset,
        sortBy: { column: "name", order: "asc" },
      });
      if (error) throw fail(503, "storage_list_failed", "The user's stored files could not be enumerated.");
      const entries = Array.isArray(data) ? data : [];
      for (const entry of entries) {
        if (!entry || typeof entry.name !== "string" || !entry.name ||
          entry.name === "." || entry.name === ".." || entry.name.includes("/") || entry.name.includes("\\")) {
          throw fail(503, "storage_list_invalid", "The user's stored files could not be safely enumerated.");
        }
        const path = `${folder}/${entry.name}`;
        if (entry.id === null || entry.id === undefined) {
          pendingFolders.push(path);
        } else {
          objectPaths.push(path);
          if (objectPaths.length > MAX_STORAGE_OBJECTS_PER_USER) {
            throw fail(413, "storage_object_limit", "This user has too many stored objects for one deletion request.");
          }
        }
      }
      if (entries.length < STORAGE_PAGE_SIZE) break;
      offset += entries.length;
    }
  }

  for (let index = 0; index < objectPaths.length; index += 100) {
    const { error } = await bucket.remove(objectPaths.slice(index, index + 100));
    if (error) throw fail(503, "storage_delete_failed", "Some user files could not be deleted; the account was not removed.");
  }
  return objectPaths.length;
}

async function deleteUser(ctx: AdminContext, body: JsonObject): Promise<Response> {
  const targetUserId = validUserId(body.target_user_id);
  if (targetUserId.toLowerCase() === ctx.user.id.toLowerCase()) {
    throw fail(400, "self_deletion_blocked", "Administrators cannot delete their own account.");
  }

  // Auth deletion cascades through the user-owned database tables. Supabase
  // Storage objects do not cascade with auth.users, so clear the user's UUID
  // folder first and fail closed if listing or deletion fails.
  const storageObjectsDeleted = await removeUserStorageObjects(ctx, targetUserId);
  const { error: deleteError } = await ctx.serviceClient.auth.admin.deleteUser(targetUserId);
  if (deleteError) throw fail(404, "user_delete_failed", "The user account could not be deleted.");

  // Insert with the caller's JWT: admin_audit_log intentionally grants INSERT
  // to authenticated admins, not to service_role.
  const { error: auditError } = await ctx.userClient.from("admin_audit_log").insert({
    admin_id: ctx.user.id,
    action: "user.delete",
    target_type: "user",
    target_id: targetUserId,
    details: { deleted_via: "admin-delete-user-data", storage_objects_deleted: storageObjectsDeleted },
  });
  if (auditError) {
    throw fail(503, "audit_log_failed", "The account was deleted, but the audit event could not be recorded.");
  }
  return jsonResponse({ deleted: true, target_user_id: targetUserId, storage_objects_deleted: storageObjectsDeleted });
}

Deno.serve(async (req: Request): Promise<Response> => {
  if (req.method.toUpperCase() === "OPTIONS") return new Response("ok", { status: 200, headers: corsHeaders });
  if (req.method.toUpperCase() !== "POST") return errorResponse(fail(405, "method_not_allowed", "Only POST requests are supported."));
  try {
    const result = await verifyAdmin(req);
    if (result instanceof HttpFailure) return errorResponse(result);
    const body = await readBody(req);
    return await deleteUser(result, body);
  } catch (error) {
    if (error instanceof HttpFailure) return errorResponse(error);
    return errorResponse(fail(500, "internal_error", "The user account could not be deleted."));
  }
});
