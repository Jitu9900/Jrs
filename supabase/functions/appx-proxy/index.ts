import { serve } from "https://deno.land/std@0.224.0/http/server.ts";

const APPX_BASE = "https://jrsmantraapi.akamai.net.in";
const APPX_KEY = "appxapi";
const SUPABASE_PUBLISHABLE_KEY = "sb_publishable_CerFO7ArVLxCIdyALRg9xA_IEpro1jR";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json; charset=utf-8",
};

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: cors });
}

function validPath(path: unknown): path is string {
  return typeof path === "string" &&
    path.length <= 2000 &&
    /^\/get\/[a-zA-Z0-9_]+(?:\?[a-zA-Z0-9_=&%+.-]*)?$/.test(path) &&
    !path.includes("..") &&
    !path.includes("\\");
}

serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);

  try {
    // Publishable keys are public client identifiers, not user credentials.
    // Exact matching prevents arbitrary callers from spoofing any sb_publishable_* value.
    if (req.headers.get("apikey") !== SUPABASE_PUBLISHABLE_KEY) {
      return json({ error: "Unauthorized client" }, 401);
    }

    let input: { path?: unknown };
    try {
      input = await req.json();
    } catch {
      return json({ error: "Invalid JSON request" }, 400);
    }
    if (!validPath(input.path)) return json({ error: "Invalid Appx API path" }, 400);

    const token = Deno.env.get("APPX_AUTH_TOKEN")?.trim() ?? "";
    const userId = Deno.env.get("APPX_USER_ID")?.trim() ?? "";
    if (!token || !userId) return json({ error: "Appx server credentials are not configured" }, 503);

    let upstreamPath = input.path;
    const route = input.path.split("?")[0];
    if (/^\/get\/(mycoursev2|mycourse|get_all_purchases)$/.test(route) &&
        !/[?&]userid=/.test(input.path)) {
      upstreamPath += (input.path.includes("?") ? "&" : "?") +
        "userid=" + encodeURIComponent(userId);
    }

    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 20000);
    let upstream: Response;
    try {
      upstream = await fetch(APPX_BASE + upstreamPath, {
        method: "GET",
        headers: {
          "Client-Service": "Appx",
          "source": "website",
          "Auth-Key": APPX_KEY,
          "Authorization": token,
          "User-ID": userId,
          "User-Agent": "okhttp/4.9.1",
          "Accept": "application/json",
        },
        signal: controller.signal,
      });
    } finally {
      clearTimeout(timeout);
    }

    const body = await upstream.text();
    // Preserve the upstream JSON shape. The Android client handles both array
    // responses and { data: [...] } / { data: {...} } responses.
    return new Response(body, {
      status: upstream.status,
      headers: { ...cors, "Content-Type": upstream.headers.get("content-type") ?? "application/json; charset=utf-8" },
    });
  } catch (error) {
    const message = error instanceof Error
      ? (error.name === "AbortError" ? "Appx request timed out" : error.message)
      : "Proxy failure";
    return json({ error: message }, 502);
  }
});
