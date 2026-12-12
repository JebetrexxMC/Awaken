"""Awaken companion server — an OpenAI-compatible endpoint the Waken app can use as its "Cloud / PC" brain.

Pipeline (ideas from local-llm-searxng-agent, Vane, ask-search, crawl4ai, cognee/honcho):
  user message -> long-term memory (SQLite) -> optional SearXNG search -> optional Crawl4AI page read
  -> local LLM (Ollama / any OpenAI-compatible) with Awaken's persona -> reply with emotion tag.
Extra: POST /tts {"text", "engine": f5|csm|kokoro} -> human-sounding WAV; /media/* plays YouTube (yt-dlp, PyWhatKit)
and Spotify (spotipy) on the PC.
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


# ---------------- human-sounding voice ----------------
# engine "f5"     -> F5-TTS (github.com/JebetrexxMC/F5-TTS): zero-shot voice cloning from data/awaken_ref.wav (+ .txt transcript)
# engine "csm"    -> Sesame CSM-1B (github.com/JebetrexxMC/csm): conversational speech, natural pauses and breaths (GPU)
# engine "kokoro" -> kokoro-onnx: fast CPU voice (af_heart)
_engines = {}
REF_WAV = os.environ.get("AWAKEN_REF_WAV", "data/awaken_ref.wav")
REF_TXT = os.environ.get("AWAKEN_REF_TXT", "data/awaken_ref.txt")


def _wav(audio, sr):
    import soundfile as sf
    buf = io.BytesIO(); sf.write(buf, audio, sr, format="WAV")
    return buf.getvalue()


def _say_kokoro(text, speed):
    if "kokoro" not in _engines:
        from kokoro_onnx import Kokoro
        _engines["kokoro"] = Kokoro("data/kokoro-v1.0.onnx", "data/voices-v1.0.bin")
    audio, sr = _engines["kokoro"].create(text, voice=os.environ.get("KOKORO_VOICE", "af_heart"), speed=speed, lang="en-us")
    return _wav(audio, sr)


def _say_f5(text, speed):
    if "f5" not in _engines:
        from f5_tts.api import F5TTS
        _engines["f5"] = F5TTS()
    ref_text = open(REF_TXT, encoding="utf-8").read().strip() if os.path.exists(REF_TXT) else ""
    wav, sr, _ = _engines["f5"].infer(ref_file=REF_WAV, ref_text=ref_text, gen_text=text, speed=speed)
    return _wav(wav, sr)


def _say_csm(text, speed):
    if "csm" not in _engines:
        import sys, torch
        sys.path.insert(0, os.environ.get("CSM_DIR", "csm"))
        from generator import load_csm_1b
        _engines["csm"] = load_csm_1b(device="cuda" if torch.cuda.is_available() else "cpu")
    gen = _engines["csm"]
    audio = gen.generate(text=text, speaker=int(os.environ.get("CSM_SPEAKER", "0")), context=[], max_audio_length_ms=30_000)
    return _wav(audio.cpu().numpy(), gen.sample_rate)


@app.post("/tts")
async def tts(req: Request):
    body = await req.json()
    text = body.get("text", "")
    engine = (body.get("engine") or os.environ.get("AWAKEN_VOICE", "kokoro")).lower()
    speed = float(body.get("speed", 1.0))
    order = [engine] + [e for e in ("f5", "csm", "kokoro") if e != engine]
    errors = []
    for e in order:
        try:
            fn = {"f5": _say_f5, "csm": _say_csm, "kokoro": _say_kokoro}.get(e)
            if fn:
                return Response(fn(text, speed), media_type="audio/wav", headers={"X-Awaken-Voice": e})
        except Exception as ex:
            errors.append(f"{e}: {ex}")
    return JSONResponse({"error": "no voice engine ready", "details": errors,
                         "help": "See server/companion/README.md (Human voice)"}, status_code=503)


# ---------------- music & videos on the PC (desktop playback) ----------------
@app.get("/media/youtube/search")
async def yt_search(q: str, n: int = 5):
    """yt-dlp ytsearch: returns ids, titles, durations (no API key)."""
    import yt_dlp
    with yt_dlp.YoutubeDL({"quiet": True, "skip_download": True, "extract_flat": True}) as y:
        info = y.extract_info(f"ytsearch{n}:{q}", download=False)
    return [{"id": e.get("id"), "title": e.get("title"), "duration": e.get("duration"),
             "url": f"https://www.youtube.com/watch?v={e.get('id')}"} for e in info.get("entries", [])]


@app.post("/media/youtube/play")
async def yt_play(req: Request):
    """Opens and plays the top YouTube result in the PC's browser (PyWhatKit playonyt)."""
    q = (await req.json()).get("q", "")
    import pywhatkit
    url = pywhatkit.playonyt(q, open_video=True)
    return {"ok": True, "url": url}


_sp = None


@app.post("/media/spotify/play")
async def sp_play(req: Request):
    """spotipy: search a track/artist/playlist and start it on your active Spotify device (PC or phone).
    Needs SPOTIPY_CLIENT_ID, SPOTIPY_CLIENT_SECRET, SPOTIPY_REDIRECT_URI and a Spotify Premium account."""
    global _sp
    q = (await req.json()).get("q", "")
    import spotipy
    from spotipy.oauth2 import SpotifyOAuth
    if _sp is None:
        _sp = spotipy.Spotify(auth_manager=SpotifyOAuth(scope="user-modify-playback-state user-read-playback-state",
                                                        cache_path="data/.spotify_cache", open_browser=True))
    res = _sp.search(q=q, type="track,playlist", limit=1)
    tracks = res.get("tracks", {}).get("items", [])
    if tracks:
        _sp.start_playback(uris=[tracks[0]["uri"]])
        return {"ok": True, "playing": f"{tracks[0]['name']} - {tracks[0]['artists'][0]['name']}"}
    pls = res.get("playlists", {}).get("items", [])
    if pls:
        _sp.start_playback(context_uri=pls[0]["uri"])
        return {"ok": True, "playing": pls[0]["name"]}
    return JSONResponse({"ok": False, "error": "nothing found"}, status_code=404)


@app.post("/media/control")
async def media_control(req: Request):
    verb = (await req.json()).get("verb", "pause")
    if _sp is None:
        return JSONResponse({"ok": False, "error": "spotify not connected"}, status_code=400)
    {"pause": _sp.pause_playback, "resume": _sp.start_playback, "next": _sp.next_track, "prev": _sp.previous_track}[verb]()
    return {"ok": True}
