export const config = {
  runtime: "edge",
};

const TMDB_TOKEN = "eyJhbGciOiJIUzI1NiJ9.eyJhdWQiOiIzZDJkOTExNmM5ZGU3MjA5ZWUyNzdiYjhjYzlhZWVkOCIsIm5iZiI6MTc5MDI2OTE4NC42MjksInN1YiI6IjZhYjU1NzAwNzZiMTg1ODU3MGFjNDM4NSIsInNjb3BlcyI6WyJhcGlfcmVhZCJdLCJ2ZXJzaW9uIjoxfQ.xZJX8fowhVhVJsgl-5wOW6Y7ZfUr9Zu_Ey1qMkhnPd0";

export default async function handler(req) {
  if (req.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: { "Access-Control-Allow-Origin": "*" } });
  }
  try {
    const reqUrl = new URL(req.url);
    const rawPath = reqUrl.searchParams.get("path") || "";
    if (!rawPath || !rawPath.startsWith("/")) {
      return new Response(JSON.stringify({ error: "Missing valid TMDB path" }), {
        status: 400, headers: { "Content-Type": "application/json", "Access-Control-Allow-Origin": "*" }
      });
    }
    const upstream = await fetch("https://api.themoviedb.org/3" + rawPath, {
      headers: {
        Authorization: "Bearer " + TMDB_TOKEN,
        Accept: "application/json",
        "User-Agent": "HANNUTV-Edge-Proxy/2.6"
      }
    });
    const text = await upstream.text();
    return new Response(text, {
      status: upstream.status,
      headers: {
        "Content-Type": "application/json; charset=utf-8",
        "Access-Control-Allow-Origin": "*",
        "Cache-Control": "s-maxage=300, stale-while-revalidate=600"
      }
    });
  } catch (err) {
    return new Response(JSON.stringify({ error: "TMDB proxy error" }), {
      status: 502, headers: { "Content-Type": "application/json", "Access-Control-Allow-Origin": "*" }
    });
  }
}
