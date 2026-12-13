import { handler, kaggleFailure } from "./index.ts";

function equal(a: unknown, b: unknown) {
  if (JSON.stringify(a) !== JSON.stringify(b)) throw new Error("Unexpected test result");
}
const headers = { "apikey": "fixture", "x-device-id": "5614511e-3f83-4015-9fbc-f59a795a2ecb" };
const call = () => handler(new Request("https://example.test", {method:"POST", headers, body:"{}"}));

Deno.test("classifies quota and auth errors", () => {
  equal(kaggleFailure(403,"GPU quota reached"), "quota_exhausted");
  equal(kaggleFailure(401, "Rejected"), "auth_failed");
  equal(kaggleFailure(429, "Too many requests"), "api_error");
});

Deno.test("skips push for a Kaggle default QUEUED status; pushes after COMPLETE", async () => {
  const fetchOriginal = globalThis.fetch;
  const env = {SUPABASE_PUBLISHABLE_KEYS:'{"default":"fixture"}', SUPABASE_URL:"https://example.test",
    SUPABASE_SERVICE_ROLE_KEY:"internal-fixture", KAGGLE_API_TOKEN:"fake-kaggle-test-token"};
  for (const [k,v] of Object.entries(env)) Deno.env.set(k,v);
  let saveCalls = 0;
  let canClaim = true;
  let status: Record<string, string> = {};
  try {
    globalThis.fetch = (url, opts) => {
      const path = String(url);
      if (path.endsWith("claim_worker_start")) {
        const body = canClaim ? [{attempt_at:"2026-11-14T00:00:00Z"}] : [];
        canClaim = false;
        return Promise.resolve(Response.json(body));
      }
      if (path.endsWith("GetKernelSessionStatus")) return Promise.resolve(Response.json(status));
      if (path.endsWith("SaveKernel")) {
        saveCalls++;
        const body = JSON.parse(String(opts?.body));
        equal([body.isPrivate, body.enableGpu, body.enableInternet, body.machineShape],
          [true,true,true,"NvidiaTeslaT4"]);
        return Promise.resolve(Response.json({versionNumber:1}));
      }
      throw new Error("Unexpected request");
    };
    equal(await (await call()).json(), {started:false, already_running:true});
    equal(await (await call()).json(), {started:false});
    equal(saveCalls,0);
    canClaim = true;
    status = {status:"COMPLETE"};
    equal(await (await call()).json(), {started:true});
    equal(saveCalls,1);
  } finally {
    globalThis.fetch = fetchOriginal;
    for (const k of Object.keys(env)) Deno.env.delete(k);
  }
});

Deno.test("records start errors without sending a second Kaggle request", async () => {
  const fetchOriginal = globalThis.fetch;
  const env = {SUPABASE_PUBLISHABLE_KEYS:'{"default":"fixture"}', SUPABASE_URL:"https://example.test",
    SUPABASE_SERVICE_ROLE_KEY:"internal-fixture", KAGGLE_API_TOKEN:"fake-kaggle-test-token"};
  for (const [key, value] of Object.entries(env)) Deno.env.set(key, value);
  try {
    for (const [status, message, expected] of [
      [401, "Invalid token", "auth_failed"],
      [403, "GPU quota exhausted", "quota_exhausted"],
    ] as const) {
      let failure: { state: string; last_start_error: string } | undefined;
      globalThis.fetch = (url, options) => {
        const path = String(url);
        if (path.endsWith("claim_worker_start"))
          return Promise.resolve(Response.json([{attempt_at:"2026-11-14T00:00:00Z"}]));
        if (path.endsWith("GetKernelSessionStatus"))
          return Promise.resolve(status === 401 ? new Response(message, {status}) : Response.json({status:"COMPLETE"}));
        if (status === 403 && path.endsWith("SaveKernel"))
          return Promise.resolve(new Response(message, {status}));
        if (path.includes("worker_status?") && path.includes("state=eq.starting")) {
          failure = JSON.parse(String(options?.body));
          return Promise.resolve(Response.json([]));
        }
        throw new Error("Unexpected request after a rejected status lookup");
      };
      const result = await call();
      equal(result.status, 503);
      equal(await result.json(), {error: expected});
      equal([failure?.state, failure?.last_start_error], ["offline", expected]);
    }
  } finally {
    globalThis.fetch = fetchOriginal;
    for (const key of Object.keys(env)) Deno.env.delete(key);
  }
});

