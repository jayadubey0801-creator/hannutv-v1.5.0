export const config = {
  runtime: "edge",
};

export default async function handler(req) {
  if (req.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: { "Access-Control-Allow-Origin": "*" } });
  }
  const target = (new URL(req.url)).searchParams.get("url") || "https://iptv-org.github.io/iptv/index.m3u";
  if (!/^https?:\/\//i.test(target)) return new Response("Invalid URL", { status: 400 });
  try {
    const upstream = await fetch(target, { headers: { "User-Agent": "HANNUTV-IPTV/2.6" } });
    return new Response(upstream.body, {
      status: upstream.status,
      headers: {
        "Content-Type": "text/plain; charset=utf-8",
        "Access-Control-Allow-Origin": "*",
        "Cache-Control": "s-maxage=1800, stale-while-revalidate=3600"
      }
    });
  } catch {
    return new Response("IPTV fetch failed", { status: 502 });
  }
}
