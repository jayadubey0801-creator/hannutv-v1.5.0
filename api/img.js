export const config = {
  runtime: "edge",
};

export default async function handler(req) {
  if (req.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: { "Access-Control-Allow-Origin": "*" } });
  }
  try {
    const p = (new URL(req.url)).searchParams.get("path") || "";
    if (!p || !/^\/(w\d+|original)\/[a-zA-Z0-9_.-]+$/.test(p)) {
      return new Response("Invalid image path", { status: 400, headers: { "Access-Control-Allow-Origin": "*" } });
    }
    const upstream = await fetch("https://image.tmdb.org/t/p" + p);
    if (!upstream.ok) return new Response("Image not found", { status: upstream.status });
    return new Response(upstream.body, {
      status: 200,
      headers: {
        "Content-Type": upstream.headers.get("content-type") || "image/jpeg",
        "Access-Control-Allow-Origin": "*",
        "Cache-Control": "public, max-age=604800, s-maxage=604800"
      }
    });
  } catch {
    return new Response("Image proxy error", { status: 502 });
  }
}
