/**
 * InkGlass v10.0.0 Free-Tier Stateless AI Failover Worker (Zero WebSockets)
 * Deploy on Cloudflare Workers with:
 *   - Binding: AI (Workers AI, 10,000 free Neurons/day)
 *   - Optional secret: GEMINI_API_KEY (for live-verified Gemini 3 / 3.5 SSE cascade)
 *
 * Failover chain:
 *   1. gemini-3-flash-preview (SSE)
 *   2. gemini-3.5-flash-lite (SSE)
 *   3. gemini-3.1-flash-lite (SSE)
 *   4. @cf/google/gemma-4-26b-a4b-it (Workers AI free tier)
 */
export default {
  async fetch(request, env) {
    if (request.method !== "POST") {
      return new Response("InkGlass AI Worker v10.0 Ready", { status: 200 });
    }
    const { prompt = "Solve what is circled or handwritten.", system = "", image_base64 = "", mime_type = "image/jpeg" } = await request.json();

    const geminiKey = env.GEMINI_API_KEY || "";
    if (geminiKey) {
      for (const model of ["gemini-3-flash-preview", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite"]) {
        const res = await fetch(
          `https://generativelanguage.googleapis.com/v1beta/models/${model}:streamGenerateContent?alt=sse&key=${geminiKey}`,
          {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
              systemInstruction: system ? { parts: [{ text: system }] } : undefined,
              contents: [{
                role: "user",
                parts: [
                  ...(image_base64 ? [{ inlineData: { mimeType: mime_type, data: image_base64 } }] : []),
                  { text: prompt }
                ]
              }]
            })
          }
        );
        if (res.ok && res.body) {
          return new Response(res.body, {
            headers: {
              "Content-Type": "text/event-stream; charset=utf-8",
              "X-InkGlass-Model": model
            }
          });
        }
      }
    }

    if (env.AI) {
      const result = await env.AI.run("@cf/google/gemma-4-26b-a4b-it", {
        messages: [
          ...(system ? [{ role: "system", content: system }] : []),
          {
            role: "user",
            content: image_base64
              ? [
                  { type: "text", text: prompt },
                  { type: "image_url", image_url: { url: `data:${mime_type};base64,${image_base64}` } }
                ]
              : prompt
          }
        ]
      });
      return new Response(JSON.stringify({ text: result.response || result.text || "" }), {
        headers: {
          "Content-Type": "application/json",
          "X-InkGlass-Model": "@cf/google/gemma-4-26b-a4b-it"
        }
      });
    }

    return new Response(JSON.stringify({ error: "No GEMINI_API_KEY or Workers AI binding configured" }), { status: 503 });
  }
};
