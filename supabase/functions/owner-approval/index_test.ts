// Isolated request-boundary tests. No Supabase network calls or secrets required.
Deno.env.set("SUPABASE_URL", "https://example.supabase.co");
Deno.env.set("SUPABASE_ANON_KEY", "test-anon-key");
Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "test-service-role-key");
Deno.env.set("ALLOWED_ORIGINS", "https://useme.test");

const { handleRequest } = await import("./index.ts");

function request(
  method: string,
  body?: string,
  headers: Record<string, string> = {},
): Request {
  return new Request("https://edge.test/owner-approval", {
    method,
    headers,
    body: method === "GET" || method === "HEAD" ? undefined : body,
  });
}

Deno.test("rejects origins outside the exact allowlist", async () => {
  const response = await handleRequest(request("POST", "{}", {
    Origin: "https://attacker.test",
  }));
  if (response.status !== 403) throw new Error(`Expected 403, got ${response.status}`);
});

Deno.test("answers preflight only for an allowed origin", async () => {
  const response = await handleRequest(request("OPTIONS", undefined, {
    Origin: "https://useme.test",
  }));
  if (response.status !== 204) throw new Error(`Expected 204, got ${response.status}`);
  if (response.headers.get("Access-Control-Allow-Origin") !== "https://useme.test") {
    throw new Error("Allowed origin header missing");
  }
});

Deno.test("rejects methods other than POST", async () => {
  const response = await handleRequest(request("GET"));
  if (response.status !== 405) throw new Error(`Expected 405, got ${response.status}`);
});

Deno.test("requires application/json", async () => {
  const response = await handleRequest(request("POST", "{}", {
    "Content-Type": "text/plain",
    Authorization: "Bearer test-token",
  }));
  if (response.status !== 415) throw new Error(`Expected 415, got ${response.status}`);
});

Deno.test("rejects oversized declared bodies before parsing", async () => {
  const response = await handleRequest(request("POST", "{}", {
    "Content-Type": "application/json",
    "Content-Length": "4097",
    Authorization: "Bearer test-token",
  }));
  if (response.status !== 413) throw new Error(`Expected 413, got ${response.status}`);
});

Deno.test("requires a bearer token", async () => {
  const response = await handleRequest(request("POST", "{}", {
    "Content-Type": "application/json",
  }));
  if (response.status !== 401) throw new Error(`Expected 401, got ${response.status}`);
});

Deno.test("rejects malformed JSON", async () => {
  const response = await handleRequest(request("POST", "{", {
    "Content-Type": "application/json",
    Authorization: "Bearer test-token",
  }));
  if (response.status !== 400) throw new Error(`Expected 400, got ${response.status}`);
});

Deno.test("rejects JSON arrays instead of objects", async () => {
  const response = await handleRequest(request("POST", "[]", {
    "Content-Type": "application/json",
    Authorization: "Bearer test-token",
  }));
  if (response.status !== 400) throw new Error(`Expected 400, got ${response.status}`);
});

Deno.test("rejects invalid action and malformed target UUID", async () => {
  const response = await handleRequest(request("POST", JSON.stringify({
    action: "delete",
    target_user_id: "not-a-uuid",
  }), {
    "Content-Type": "application/json",
    Authorization: "Bearer test-token",
  }));
  if (response.status !== 400) throw new Error(`Expected 400, got ${response.status}`);
});

Deno.test("approval requires an allowlisted role", async () => {
  const response = await handleRequest(request("POST", JSON.stringify({
    action: "approve",
    target_user_id: "80000000-0000-4000-8000-000000000008",
    role: "owner",
  }), {
    "Content-Type": "application/json",
    Authorization: "Bearer test-token",
  }));
  if (response.status !== 400) throw new Error(`Expected 400, got ${response.status}`);
});
