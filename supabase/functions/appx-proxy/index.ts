import { serve } from "https://deno.land/std@0.224.0/http/server.ts";

const APPX_BASE = "https://jrsmantraapi.akamai.net.in";
const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  const json = (body: unknown, status = 200) =>
    new Response(JSON.stringify(body), { status, headers: { ...cors, "Content-Type": "application/json" } });

  try {
    if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
    const suppliedKey = req.headers.get("apikey") ?? "";
    if (!suppliedKey.startsWith("sb_publishable_")) return json({ error: "Unauthorized" }, 401);

    const { path } = await req.json();
    if (typeof path !== "string" || !path.startsWith("/get/") || path.length > 2000 ||
        path.includes("..") || path.includes("\\") ||
        !/^\/get\/[a-zA-Z0-9_]+(?:\?[a-zA-Z0-9_=&%.-]*)?$/.test(path)) {
      return json({ error: "Invalid Appx API path" }, 400);
    }

    const token = Deno.env.get("APPX_AUTH_TOKEN") ?? "";
    const userId = Deno.env.get("APPX_USER_ID") ?? "";
    if (!token || !userId) return json({ error: "Appx server credentials are not configured" }, 503);

    let upstreamPath = path;
    if (/^\\/get\\/(mycoursev2|mycourse|get_all_purchases)$/.test(path.split("?")[0]) && !/[?&]userid=/.test(path)) {
      const separator = path.includes("?") ? "&" : "?";
      upstreamPath = path + separator + "userid=" + encodeURIComponent(userId);
    }
    const upstream = await fetch(APPX_BASE + upstreamPath, {
      headers: {
        "Client-Service": "Appx",
        "source": "website",
        "Auth-Key": "appxapi",
        "Authorization": token,
        "User-ID": userId,
        "User-Agent": "okhttp/4.9.1",
        "Accept": "application/json",
      },
    });
    const body = await upstream.text();
    return new Response(body, {
      status: upstream.status,
      headers: { ...cors, "Content-Type": "application/json; charset=utf-8" },
    });
  } catch (error) {
    return json({ error: error instanceof Error ? error.message : "Proxy failure" }, 500);
  }
});
