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


const OWNER_ID = "10000000-0000-4000-8000-000000000001";
const TARGET_ID = "80000000-0000-4000-8000-000000000008";

type MockOptions = {
  invalidToken?: boolean;
  inactiveOwner?: boolean;
  authUpdateFails?: boolean;
  finalizeFails?: boolean;
};

async function withMockSupabase(
  options: MockOptions,
  run: (state: { profileStatus: string; authRole: string; authUpdateCount: number }) => Promise<void>,
) {
  const state = {
    profileStatus: "pending",
    authRole: "reseller",
    authUpdateCount: 0,
  };
  const originalFetch = globalThis.fetch;

  globalThis.fetch = async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = new URL(typeof input === "string" || input instanceof URL ? input : input.url);
    const method = (init?.method ?? (input instanceof Request ? input.method : "GET")).toUpperCase();
    const headers = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
    const respond = (body: unknown, status = 200) =>
      new Response(JSON.stringify(body), {
        status,
        headers: { "Content-Type": "application/json" },
      });

    if (url.pathname === "/auth/v1/user" && method === "GET") {
      if (options.invalidToken || headers.get("Authorization") !== "Bearer test-token") {
        return respond({ message: "Invalid JWT" }, 401);
      }
      return respond({
        id: OWNER_ID,
        app_metadata: { role: "owner" },
        user_metadata: {},
      });
    }

    if (url.pathname === "/rest/v1/profiles" && method === "GET") {
      const id = url.searchParams.get("id")?.replace("eq.", "");
      if (id === OWNER_ID) {
        return respond({
          id: OWNER_ID,
          role: "owner",
          is_active: !options.inactiveOwner,
        });
      }
      if (id === TARGET_ID) {
        return respond({
          id: TARGET_ID,
          role: "reseller",
          requested_role: "rider",
          approval_status: state.profileStatus,
          is_active: false,
        });
      }
      return respond(null, 406);
    }

    if (url.pathname === "/auth/v1/admin/users/" + TARGET_ID && method === "GET") {
      return respond({
        user: { id: TARGET_ID, app_metadata: { role: state.authRole, marker: "keep-me" } },
      });
    }

    if (url.pathname === "/rest/v1/profiles" && method === "PATCH") {
      const filters = [...url.searchParams.values()];
      const patch = JSON.parse(String(init?.body ?? "{}"));
      const isClaim = filters.includes("eq.pending") &&
        filters.includes("eq.false") && state.profileStatus === "pending" &&
        patch.approval_status === "reviewing";
      const isRelease = filters.includes("eq.reviewing") &&
        state.profileStatus === "reviewing" &&
        patch.approval_status === "pending";
      if (!isClaim && !isRelease) return respond([]);
      state.profileStatus = patch.approval_status;
      return respond([{ id: TARGET_ID }]);
    }

    if (url.pathname === "/auth/v1/admin/users/" + TARGET_ID && method === "PUT") {
      state.authUpdateCount++;
      if (options.authUpdateFails && state.authUpdateCount === 1) {
        return respond({ message: "simulated Auth Admin failure" }, 500);
      }
      const body = JSON.parse(String(init?.body ?? "{}"));
      state.authRole = body.app_metadata?.role ?? state.authRole;
      return respond({ user: { id: TARGET_ID, app_metadata: body.app_metadata } });
    }

    if (url.pathname === "/rest/v1/rpc/useme_finalize_owner_approval" && method === "POST") {
      if (options.finalizeFails) return respond({ message: "simulated RPC failure" }, 500);
      state.profileStatus = "approved";
      return respond({ success: true, status: "approved" });
    }

    return respond({ message: "Unhandled mock request", path: url.pathname, method }, 500);
  };

  try {
    await run(state);
  } finally {
    globalThis.fetch = originalFetch;
  }
}

function approvalRequest(): Request {
  return request("POST", JSON.stringify({
    action: "approve",
    target_user_id: TARGET_ID,
    role: "rider",
  }), {
    "Content-Type": "application/json",
    Authorization: "Bearer test-token",
  });
}

Deno.test("rejects an invalid Supabase session", async () => {
  await withMockSupabase({ invalidToken: true }, async () => {
    const response = await handleRequest(approvalRequest());
    if (response.status !== 401) throw new Error(`Expected 401, got ${response.status}`);
  });
});

Deno.test("rejects an inactive Owner profile even with an Owner JWT claim", async () => {
  await withMockSupabase({ inactiveOwner: true }, async () => {
    const response = await handleRequest(approvalRequest());
    if (response.status !== 403) throw new Error(`Expected 403, got ${response.status}`);
  });
});

Deno.test("only one concurrent Owner decision can claim a pending request", async () => {
  await withMockSupabase({}, async (state) => {
    const [first, second] = await Promise.all([
      handleRequest(approvalRequest()),
      handleRequest(approvalRequest()),
    ]);
    const statuses = [first.status, second.status].sort((a, b) => a - b);
    if (statuses[0] !== 200 || statuses[1] !== 409) {
      throw new Error(`Expected one 200 and one 409; got ${statuses.join(", ")}`);
    }
    if (state.profileStatus !== "approved") {
      throw new Error(`Expected approved state, got ${state.profileStatus}`);
    }
  });
});

Deno.test("Auth Admin failure restores pending state and leaves the user inactive", async () => {
  await withMockSupabase({ authUpdateFails: true }, async (state) => {
    const response = await handleRequest(approvalRequest());
    if (response.status !== 502) throw new Error(`Expected 502, got ${response.status}`);
    if (state.profileStatus !== "pending") {
      throw new Error(`Expected pending state, got ${state.profileStatus}`);
    }
    if (state.authRole !== "reseller") {
      throw new Error(`Expected original auth role, got ${state.authRole}`);
    }
  });
});

Deno.test("finalize RPC failure compensates Auth metadata and returns request to pending", async () => {
  await withMockSupabase({ finalizeFails: true }, async (state) => {
    const response = await handleRequest(approvalRequest());
    if (response.status !== 500) throw new Error(`Expected 500, got ${response.status}`);
    if (state.profileStatus !== "pending") {
      throw new Error(`Expected pending state after compensation, got ${state.profileStatus}`);
    }
    if (state.authRole !== "reseller") {
      throw new Error(`Expected original auth role after compensation, got ${state.authRole}`);
    }
    if (state.authUpdateCount !== 2) {
      throw new Error(`Expected Auth update and rollback, got ${state.authUpdateCount} calls`);
    }
  });
});
