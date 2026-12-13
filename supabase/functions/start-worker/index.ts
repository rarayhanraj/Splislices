import { metadata, notebook } from "./notebook.ts";

const root = "https://api.kaggle.com/v1/kernels.KernelsApiService";
const [userName, kernelSlug] = metadata.id.split("/");
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
type Failure = "quota_exhausted" | "auth_failed" | "api_error" | "network" | "not_configured";

export function kaggleFailure(status: number, message: string): Failure {
  if (status === 401 || /(unauthenticated|invalid.{0,12}token|authentication)/i.test(message)) return "auth_failed";
  if (/(quota|gpu.{0,40}limit|accelerator.{0,40}limit)/i.test(message)) return "quota_exhausted";
  if (status === 403) return "auth_failed";
  return "api_error";
}

class KaggleError extends Error {
  constructor(readonly reason: Failure) { super(reason); }
}

async function kaggleCall(method: string, payload: unknown, token: string) {
  let response: Response;
  try {
    response = await fetch(root + "/" + method, {
      method: "POST",
      headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(20_000),
    });
  } catch {
    throw new KaggleError("network");
  }
  const raw = await response.text();
  if (!response.ok) throw new KaggleError(kaggleFailure(response.status, raw));
  const body = JSON.parse(raw);
  if (body.error || body.errorMessage) {
    throw new KaggleError(kaggleFailure(response.status, String(body.error || body.errorMessage)));
  }
  return body;
}

const json = (body: object, status = 200) => Response.json(body, {
  status, headers: { "Cache-Control": "private, no-store" },
});

export async function handler(req: Request): Promise<Response> {
  if (req.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const device = req.headers.get("x-device-id")?.toLowerCase();
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const envKeys = JSON.parse(Deno.env.get("SUPABASE_PUBLISHABLE_KEYS") || "{}");
  const apiKey = req.headers.get("apikey");
  if (!device || !uuid.test(device) || !apiKey ||
      (apiKey !== anon && apiKey !== envKeys.default)) {
    return json({ error: "unauthorized" }, 401);
  }

  const project = Deno.env.get("SUPABASE_URL");
  const secret = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  const headers = {
    apikey: secret ?? "",
    Authorization: "Bearer " + secret,
    "Content-Type": "application/json",
    Prefer: "return=representation",
  };
  const db = async (path: string, method: string, body?: unknown) => {
    const res = await fetch(project + "/rest/v1/" + path, {
      method, headers, body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(10_000),
    });
    if (!res.ok) throw new Error("database");
    return await res.json();
  };
  const removeObject = async (bucket: "inputs" | "outputs", path: string) => {
    const res = await fetch(project + "/storage/v1/object/" + bucket, {
      method: "DELETE", headers, body: JSON.stringify({ prefixes: [path] }),
      signal: AbortSignal.timeout(10_000),
    });
    if (!res.ok && res.status !== 404) throw new Error("storage");
  };
  let attempt: string | undefined;
  try {
    const payload = await req.json().catch(() => null);
    if (!payload || typeof payload !== "object") return json({ error: "bad_request" }, 400);
    if (["ack", "delete_output", "download", "remove", "cancel"].includes(payload.action)) {
      const id = String(payload.job);
      if (!uuid.test(id)) return json({ error: "bad_request" }, 400);
      const filter = "jobs?id=eq." + id + "&device_id=eq." + device;
      if (payload.action === "download" || payload.action === "delete_output") {
        const rows = await db(filter + "&status=eq.done&select=output_path,downloaded_at", "GET");
        const row = rows[0];
        const path = device + "/" + id + "/result.stempack.zip";
        if (!row || row.output_path !== path) return json({ error: "not_found" }, 404);
        if (payload.action === "delete_output") {
          if (!row.downloaded_at) return json({ error: "not_acknowledged" }, 409);
          await removeObject("outputs", path);
          return json({ ok: true });
        }
        const signed = await fetch(project + "/storage/v1/object/sign/outputs/" + path, {
          method: "POST", headers, body: JSON.stringify({ expiresIn: 60 }), signal: AbortSignal.timeout(10_000),
        });
        if (!signed.ok) return json({ error: "not_found" }, signed.status === 404 || signed.status === 400 ? 404 : 503);
        const signedPath = (await signed.json()).signedURL;
        if (typeof signedPath !== "string" || !signedPath.startsWith("/object/sign/outputs/"))
          throw new Error("storage");
        return json({ path: "/storage/v1" + signedPath });
      }
      if (payload.action === "ack") {
        await db(filter + "&status=eq.done&downloaded_at=is.null", "PATCH", {
          downloaded_at: new Date().toISOString(),
        });
      } else if (payload.action === "remove") {
        const rows = await db(filter + "&status=eq.failed&select=input_path", "GET");
        if (rows.length) {
          const path = String(rows[0].input_path);
          if (path.startsWith(device + "/" + id + "/source.")) await removeObject("inputs", path);
          await db(filter + "&status=eq.failed", "DELETE");
        }
      } else {
        // For Uploading, materialize a cancellation only if a row already exists.
        const cancelled = await db(filter + "&status=in.(queued,processing)&select=status,input_path,started_at",
          "PATCH", { status: "cancelled" });
        const rows = cancelled.length ? cancelled : await db(filter + "&select=status,input_path,started_at", "GET");
        const row = rows[0];
        if (row && !["cancelled","failed"].includes(row.status)) return json({ error: "already_finished" }, 409);
        const path = String(payload.path ?? row?.input_path ?? "");
        if ((!row || !row.started_at) && path.startsWith(device + "/" + id + "/") &&
            /^source\.(mp3|m4a|wav|flac|aiff|aif|ogg|opus|oga)$/.test(path.split("/")[2] ?? "") &&
            path.split("/").length === 3) await removeObject("inputs", path);
      }
      return json({ ok: true });
    }
    if (payload.action !== undefined) return json({ error: "bad_request" }, 400);

    const claims = await db("rpc/claim_worker_start", "POST", { p_device: device });
    if (!claims.length) return json({ started: false });
    attempt = claims[0].attempt_at;
    const token = Deno.env.get("KAGGLE_API_TOKEN");
    if (!token) throw new KaggleError("not_configured");
    const response = await kaggleCall("GetKernelSessionStatus", {userName, kernelSlug}, token);
    // Kaggle protobuf JSON omits the default enum value (QUEUED).
    const status = response.status ?? "QUEUED";
    if (typeof status !== "string") throw new KaggleError("api_error");
    if (["RUNNING", "QUEUED", "CANCEL_REQUESTED", "NEW_SCRIPT"].includes(status.toUpperCase())) {
      return json({ started: false, already_running: true });
    }
    if (!["COMPLETE", "ERROR", "CANCEL_ACKNOWLEDGED"].includes(status.toUpperCase())) {
      throw new KaggleError("api_error");
    }
    const result = await kaggleCall("SaveKernel", {
      slug: metadata.id, newTitle: metadata.title, language: metadata.language,
      kernelType: metadata.kernel_type, text: notebook, isPrivate: metadata.is_private,
      enableGpu: metadata.enable_gpu, enableInternet: metadata.enable_internet, enableTpu: false,
      datasetDataSources: metadata.dataset_sources, machineShape: metadata.machine_shape,
      sessionTimeoutSeconds: 3000,
    }, token);
    if (!(result.versionNumber || result.version || result.ref)) throw new KaggleError("api_error");
    return json({ started: true });
  } catch (err) {
    const code = err instanceof KaggleError ? err.reason : "api_error";
    if (attempt) {
      try {
        // Never overwrite a worker that has already started to heartbeat.
        await db("worker_status?id=eq.1&state=eq.starting&last_start_at=eq." + encodeURIComponent(attempt),
          "PATCH", { state: "offline", state_changed_at: new Date().toISOString(), last_start_error: code });
      } catch { /* the lease can expire and be retried */ }
    }
    return json({ error: code }, 503);
  }
}

if (import.meta.main) Deno.serve(handler);
