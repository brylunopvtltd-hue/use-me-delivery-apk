// USE ME Owner Approval Edge Function — Draft 04
// Not deployed. Requires the matching Draft 04 SQL migration first.
// Keep SUPABASE_SERVICE_ROLE_KEY and all secrets server-side.

import { createClient } from "npm:@supabase/supabase-js@2.121.0";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SUPABASE_ANON_KEY = Deno.env.get("SUPABASE_ANON_KEY") ?? "";
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
const ALLOWED_ORIGINS = new Set(
  (Deno.env.get("ALLOWED_ORIGINS") ?? "")
    .split(",").map((value) => value.trim()).filter(Boolean),
);

const ALLOWED_ROLES = new Set(["shop_owner", "reseller", "staff", "rider"]);
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function json(status: number, body: Record<string, unknown>, origin?: string) {
  const headers = new Headers({
    "Content-Type": "application/json",
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "Vary": "Origin",
  });
  if (origin && ALLOWED_ORIGINS.has(origin)) {
    headers.set("Access-Control-Allow-Origin", origin);
    headers.set("Access-Control-Allow-Headers", "authorization, apikey, content-type");
    headers.set("Access-Control-Allow-Methods", "POST, OPTIONS");
  }
  return new Response(JSON.stringify(body), { status, headers });
}

export async function handleRequest(req: Request) {
  const origin = req.headers.get("Origin") ?? undefined;

  if (origin && !ALLOWED_ORIGINS.has(origin)) {
    return json(403, { error: "Origin not allowed" });
  }

  if (req.method === "OPTIONS") {
    return new Response(null, {
      status: 204,
      headers: origin
        ? {
            "Access-Control-Allow-Origin": origin,
            "Access-Control-Allow-Headers": "authorization, apikey, content-type",
            "Access-Control-Allow-Methods": "POST, OPTIONS",
            "Vary": "Origin",
          }
        : {},
    });
  }

  if (req.method !== "POST") {
    return json(405, { error: "Method not allowed" }, origin);
  }

  if (!SUPABASE_URL || !SUPABASE_ANON_KEY || !SUPABASE_SERVICE_ROLE_KEY) {
    return json(500, { error: "Server configuration is incomplete" }, origin);
  }

  const contentType = req.headers.get("Content-Type") ?? "";
  if (!/^application\/json(?:\s*;|\s*$)/i.test(contentType)) {
    return json(415, { error: "Content-Type must be application/json" }, origin);
  }

  const declaredLength = Number(req.headers.get("Content-Length") ?? "0");
  if (declaredLength > 4096) return json(413, { error: "Request too large" }, origin);

  const authorization = req.headers.get("Authorization") ?? "";
  const match = authorization.match(/^Bearer\s+(.+)$/i);
  if (!match) return json(401, { error: "Authentication required" }, origin);

  let body: { action?: unknown; target_user_id?: unknown; role?: unknown };
  try {
    const raw = await req.text();
    if (raw.length > 4096) return json(413, { error: "Request too large" }, origin);
    const parsed: unknown = JSON.parse(raw);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return json(400, { error: "JSON body must be an object" }, origin);
    }
    body = parsed as { action?: unknown; target_user_id?: unknown; role?: unknown };
  } catch {
    return json(400, { error: "Invalid JSON body" }, origin);
  }

  const action = body.action;
  const targetUserId = body.target_user_id;
  const selectedRole = body.role;

  if (
    (action !== "approve" && action !== "reject") ||
    typeof targetUserId !== "string" ||
    !UUID_RE.test(targetUserId)
  ) {
    return json(400, { error: "Invalid action or target user ID" }, origin);
  }

  if (action === "approve" && (typeof selectedRole !== "string" || !ALLOWED_ROLES.has(selectedRole))) {
    return json(400, { error: "A valid approval role is required" }, origin);
  }

  const token = match[1];
  const userClient = createClient(SUPABASE_URL, SUPABASE_ANON_KEY, {
    auth: { persistSession: false, autoRefreshToken: false },
    global: { headers: { Authorization: `Bearer ${token}` } },
  });
  const admin = createClient(SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  const { data: authData, error: authError } = await userClient.auth.getUser(token);
  const caller = authData.user;
  if (authError || !caller) {
    return json(401, { error: "Invalid or expired session" }, origin);
  }

  const { data: callerProfile, error: callerProfileError } = await admin
    .from("profiles")
    .select("id, role, is_active")
    .eq("id", caller.id)
    .maybeSingle();

  if (
    callerProfileError ||
    !callerProfile ||
    caller.app_metadata?.role !== "owner" ||
    callerProfile.role !== "owner" ||
    callerProfile.is_active !== true
  ) {
    return json(403, { error: "Active Owner access required" }, origin);
  }

  if (targetUserId === caller.id) {
    return json(400, { error: "Owner cannot approve or reject its own account" }, origin);
  }

  const { data: targetProfile, error: targetProfileError } = await admin
    .from("profiles")
    .select("id, role, requested_role, approval_status, is_active")
    .eq("id", targetUserId)
    .maybeSingle();

  if (targetProfileError || !targetProfile) {
    return json(404, { error: "Registration request not found" }, origin);
  }

  if (targetProfile.role === "owner") {
    return json(403, { error: "Owner account cannot be changed by this workflow" }, origin);
  }

  if (
    targetProfile.role !== "reseller" ||
    targetProfile.approval_status !== "pending" ||
    targetProfile.is_active !== false
  ) {
    return json(409, { error: "Only pending inactive registrations can be reviewed" }, origin);
  }

  const { data: targetAuthData, error: targetAuthError } =
    await admin.auth.admin.getUserById(targetUserId);
  const targetAuthUser = targetAuthData.user;

  if (targetAuthError || !targetAuthUser) {
    return json(404, { error: "Authentication account not found" }, origin);
  }
  if (targetAuthUser.app_metadata?.role === "owner") {
    return json(403, { error: "Owner authentication account is protected" }, origin);
  }

  // Atomic claim prevents two Owners' sessions from deciding the same request.
  const { data: claimedRows, error: claimError } = await admin
    .from("profiles")
    .update({ approval_status: "reviewing" })
    .eq("id", targetUserId)
    .eq("role", "reseller")
    .eq("approval_status", "pending")
    .eq("is_active", false)
    .select("id");

  if (claimError || !claimedRows || claimedRows.length !== 1) {
    return json(409, { error: "Request is already being reviewed; refresh the list" }, origin);
  }

  const previousAppMetadata = { ...(targetAuthUser.app_metadata ?? {}) };
  const finalRole = action === "approve" ? selectedRole as string : "reseller";
  const { error: authUpdateError } = await admin.auth.admin.updateUserById(targetUserId, {
    app_metadata: { ...previousAppMetadata, role: finalRole },
  });

  if (authUpdateError) {
    await admin.from("profiles")
      .update({ approval_status: "pending" })
      .eq("id", targetUserId)
      .eq("approval_status", "reviewing");
    return json(502, { error: "Could not update trusted authentication role; request remains inactive" }, origin);
  }

  // This RPC changes profile status and writes the audit row in one DB transaction.
  const { data: finalized, error: finalizeError } = await admin.rpc(
    "useme_finalize_owner_approval",
    {
      p_actor_id: caller.id,
      p_target_user_id: targetUserId,
      p_action: action,
      p_assigned_role: finalRole,
    },
  );

  if (finalizeError || !finalized) {
    const { error: rollbackAuthError } = await admin.auth.admin.updateUserById(targetUserId, {
      app_metadata: previousAppMetadata,
    });

    if (!rollbackAuthError) {
      await admin.from("profiles")
        .update({ approval_status: "pending" })
        .eq("id", targetUserId)
        .eq("approval_status", "reviewing");
    }

    return json(500, {
      error: rollbackAuthError
        ? "Finalization failed; account remains inactive in reviewing state and needs Owner recovery"
        : "Finalization failed; trusted role was restored and request returned to pending",
    }, origin);
  }

  return json(200, {
    success: true,
    action,
    result: finalized,
    message: "The user must refresh their session or sign in again to receive the updated role.",
  }, origin);
}

if (import.meta.main) {
  Deno.serve(handleRequest);
}
