// USE ME Owner Approval Edge Function — Draft 03
// NOT DEPLOYED. Deploy only after the matching RLS migration is reviewed/applied.
// Required server-side secrets: SUPABASE_URL, SUPABASE_ANON_KEY,
// SUPABASE_SERVICE_ROLE_KEY, ALLOWED_ORIGINS (comma-separated exact origins).

import { createClient } from "npm:@supabase/supabase-js@2";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL")!;
const SUPABASE_ANON_KEY = Deno.env.get("SUPABASE_ANON_KEY")!;
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
const ALLOWED_ORIGINS = new Set(
  (Deno.env.get("ALLOWED_ORIGINS") ?? "")
    .split(",")
    .map((value) => value.trim())
    .filter(Boolean),
);

const ALLOWED_ROLES = new Set(["shop_owner", "reseller", "staff", "rider"]);
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function json(status: number, body: Record<string, unknown>, origin?: string) {
  const headers = new Headers({
    "Content-Type": "application/json",
    "Cache-Control": "no-store",
    "Vary": "Origin",
  });
  if (origin && ALLOWED_ORIGINS.has(origin)) {
    headers.set("Access-Control-Allow-Origin", origin);
    headers.set("Access-Control-Allow-Headers", "authorization, apikey, content-type");
    headers.set("Access-Control-Allow-Methods", "POST, OPTIONS");
  }
  return new Response(JSON.stringify(body), { status, headers });
}

Deno.serve(async (req: Request) => {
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

  const authorization = req.headers.get("Authorization") ?? "";
  const match = authorization.match(/^Bearer\s+(.+)$/i);
  if (!match) return json(401, { error: "Authentication required" }, origin);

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

  let body: { action?: unknown; target_user_id?: unknown; role?: unknown };
  try {
    body = await req.json();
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

  if (targetUserId === caller.id) {
    return json(400, { error: "Owner cannot approve or reject their own account" }, origin);
  }

  if (action === "approve" && (typeof selectedRole !== "string" || !ALLOWED_ROLES.has(selectedRole))) {
    return json(400, { error: "A valid approval role is required" }, origin);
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

  if (targetProfile.approval_status !== "pending" || targetProfile.is_active === true) {
    return json(409, { error: "Only pending inactive registrations can be reviewed" }, origin);
  }

  const { data: targetAuthData, error: targetAuthError } = await admin.auth.admin.getUserById(targetUserId);
  const targetAuthUser = targetAuthData.user;
  if (targetAuthError || !targetAuthUser) {
    return json(404, { error: "Authentication account not found" }, origin);
  }

  const previousAppMetadata = { ...(targetAuthUser.app_metadata ?? {}) };
  const previousRole = previousAppMetadata.role;
  const finalRole = action === "approve" ? selectedRole as string : "reseller";

  // Fail closed: the profile update is made first. The RLS helper in the
  // matching migration denies access until the JWT app_metadata role matches.
  const { data: changedRows, error: profileUpdateError } = await admin
    .from("profiles")
    .update({
      role: finalRole,
      is_active: action === "approve",
      approval_status: action === "approve" ? "approved" : "rejected",
    })
    .eq("id", targetUserId)
    .eq("approval_status", "pending")
    .eq("is_active", false)
    .select("id");

  if (profileUpdateError || !changedRows || changedRows.length !== 1) {
    return json(409, { error: "Request changed during review; refresh and try again" }, origin);
  }

  const nextAppMetadata = { ...previousAppMetadata, role: finalRole };
  const { error: authUpdateError } = await admin.auth.admin.updateUserById(targetUserId, {
    app_metadata: nextAppMetadata,
  });

  if (authUpdateError) {
    await admin.from("profiles").update({
      role: targetProfile.role,
      is_active: false,
      approval_status: "pending",
    }).eq("id", targetUserId);

    return json(502, { error: "Could not update trusted authentication role; profile was returned to pending where possible" }, origin);
  }

  const { error: auditError } = await admin.from("activity_logs").insert({
    actor_id: caller.id,
    action: action === "approve" ? "registration.approved" : "registration.rejected",
    entity_type: "profile",
    entity_id: targetUserId,
    details: {
      requested_role: targetProfile.requested_role,
      assigned_role: finalRole,
      decision: action,
    },
  });

  if (auditError) {
    // Attempt a full compensation so a decision without an audit entry is not
    // silently accepted. Existing sessions keep old JWT claims until refreshed.
    if (previousRole === undefined || previousRole === null) {
      delete previousAppMetadata.role;
    }
    await admin.auth.admin.updateUserById(targetUserId, {
      app_metadata: previousAppMetadata,
    });
    await admin.from("profiles").update({
      role: targetProfile.role,
      is_active: false,
      approval_status: "pending",
    }).eq("id", targetUserId);

    return json(500, { error: "Audit log failed; approval/rejection was rolled back where possible" }, origin);
  }

  return json(200, {
    success: true,
    action,
    user_id: targetUserId,
    assigned_role: finalRole,
    approval_status: action === "approve" ? "approved" : "rejected",
    message: "The user must refresh their session or sign in again to receive the updated role.",
  }, origin);
});
