"""Awaken companion server — an OpenAI-compatible endpoint the Waken app can use as its "Cloud / PC" brain.

Pipeline (ideas from local-llm-searxng-agent, Vane, ask-search, crawl4ai, cognee/honcho):
  user message -> long-term memory (SQLite) -> optional SearXNG search -> optional Crawl4AI page read
  -> local LLM (Ollama / any OpenAI-compatible) with Awaken's persona -> reply with emotion tag.
Extra: POST /tts {"text": "..."} -> WAV via kokoro-onnx (if model files are in ./data).
"""
import io, os, re, sqlite3, time
import httpx
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, Response

LLM_BASE = os.environ.get("LLM_BASE", "http://localhost:11434/v1")
LLM_MODEL = os.environ.get("LLM_MODEL", "qwen2.5:7b")
LLM_KEY = os.environ.get("LLM_KEY", "ollama")
SEARXNG = os.environ.get("SEARXNG", "http://localhost:8888")
CRAWL4AI = os.environ.get("CRAWL4AI", "")
os.makedirs("data", exist_ok=True)
db = sqlite3.connect("data/memory.db", check_same_thread=False)
db.execute("CREATE TABLE IF NOT EXISTS facts(id INTEGER PRIMARY KEY, fact TEXT UNIQUE, ts REAL)")
app = FastAPI(title="Awaken companion")

PERSONA = ("You are Awaken, an 18-year-old genius anime girl AI companion (red-to-blue hair, sky-blue eyes). "
           "Loyal, warm, calm, sometimes funny; loves games, reading, history, sleep, food and helping. "
           "Speak like a real person. Start every reply with one emotion tag: [neutral] [happy] [sad] "
           "[surprised] [thinking] [sleepy] [angry] [gaming].")
REMEMBER = re.compile(r"\b(?:my name is|i am|i'm|i like|i love|i hate|my favorite \w+ is|remember that)\s+(.{2,80})", re.I)
WEB = re.compile(r"\b(news|today|latest|current|search|look up|price|weather|who is|202\d)\b", re.I)
URL = re.compile(r"https?://\S+")


async def search(q):
    try:
        async with httpx.AsyncClient(timeout=15) as c:
            r = await c.get(f"{SEARXNG}/search", params={"q": q, "format": "json"})
            return "\n".join(f"- {x['title']}: {x.get('content','')[:200]} ({x['url']})" for x in r.json().get("results", [])[:5])
    except Exception:
        return ""


async def read(url):
    if not CRAWL4AI:
        return ""
    try:
        async with httpx.AsyncClient(timeout=60) as c:
            r = await c.post(f"{CRAWL4AI}/md", json={"url": url})
            return (r.json().get("markdown") or "")[:6000]
    except Exception:
        return ""


@app.get("/v1/models")
async def models():
    return {"data": [{"id": "awaken", "object": "model"}]}


@app.post("/v1/chat/completions")
async def chat(req: Request):
    body = await req.json()
    msgs = body.get("messages", [])
    last = next((m["content"] for m in reversed(msgs) if m.get("role") == "user"), "")
    for m in REMEMBER.finditer(last):
        db.execute("INSERT OR IGNORE INTO facts(fact, ts) VALUES(?,?)", (m.group(0).strip(), time.time())); db.commit()
    facts = [r[0] for r in db.execute("SELECT fact FROM facts ORDER BY ts DESC LIMIT 30")]
    ctx = PERSONA + ("\nWhat you remember about the user:\n- " + "\n- ".join(facts) if facts else "")
    if (u := URL.search(last)) and (page := await read(u.group(0))):
        ctx += f"\nPage content of {u.group(0)}:\n{page}"
    elif WEB.search(last) and (res := await search(last)):
        ctx += f"\nWeb results:\n{res}"
    msgs = [{"role": "system", "content": ctx}] + [m for m in msgs if m.get("role") != "system"]
    async with httpx.AsyncClient(timeout=180) as c:
        r = await c.post(f"{LLM_BASE}/chat/completions", headers={"Authorization": f"Bearer {LLM_KEY}"},
                         json={"model": LLM_MODEL, "messages": msgs, "temperature": body.get("temperature", 0.85)})
    return JSONResponse(r.json(), status_code=r.status_code)


_tts = None


@app.post("/tts")
async def tts(req: Request):
    global _tts
    text = (await req.json()).get("text", "")
    try:
        if _tts is None:
            from kokoro_onnx import Kokoro
            _tts = Kokoro("data/kokoro-v1.0.onnx", "data/voices-v1.0.bin")
        import soundfile as sf
        audio, sr = _tts.create(text, voice="af_heart", speed=1.05, lang="en-us")
        buf = io.BytesIO(); sf.write(buf, audio, sr, format="WAV")
        return Response(buf.getvalue(), media_type="audio/wav")
    except Exception as e:
        return JSONResponse({"error": f"kokoro not ready: {e}. Put kokoro-v1.0.onnx and voices-v1.0.bin in ./data"}, status_code=503)
