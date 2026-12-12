#!/usr/bin/env python3
"""Awaken online worker — her 24/7 "online self" running inside GitHub Actions.

Each shift (about 5h40m) it:
  * answers encrypted chat messages the Waken app posts to the "Awaken online inbox" issue,
    using an owner-configured OpenAI-compatible model (repo secrets) or Wikipedia, plus an optional DuckDuckGo search;
  * every 30 min rebuilds feed.json (news, on-this-day history, featured article, idle lines,
    skills from online/skills/*.js, latest APK release) and pushes it to the `awaken-online` branch,
    which the app reads from raw.githubusercontent.com.

Wire format (must match CloudLink.java): "awk1:" + base64(iv[12] || ciphertext || tag[16]),
AES-256-GCM, key = SHA-256(AWAKEN_CHAT_KEY).
"""
import base64, datetime as dt, glob, hashlib, html, json, os, re, subprocess, sys, tempfile, time
import xml.etree.ElementTree as ET

import requests
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

REPO = os.environ.get("GITHUB_REPOSITORY", "JebetrexxMC/Awaken")
TOKEN = os.environ.get("GITHUB_TOKEN", "")
CHAT_KEY = os.environ.get("AWAKEN_CHAT_KEY", "")
SHIFT_MIN = float(os.environ.get("SHIFT_MIN", "340"))
SHIFT_NO = os.environ.get("SHIFT_NO", os.environ.get("GITHUB_RUN_NUMBER", "0"))
# GitHub Models was retired on 2026-07-30. Her online LLM is any OpenAI-compatible endpoint the owner sets as
# repo secrets (AWAKEN_LLM_URL, AWAKEN_LLM_KEY, AWAKEN_LLM_MODEL). Without them she answers from Wikipedia + web search.
LLM_URL = os.environ.get("AWAKEN_LLM_URL", "").strip()
LLM_KEY = os.environ.get("AWAKEN_LLM_KEY", "").strip()
LLM_MODEL = os.environ.get("AWAKEN_LLM_MODEL", "").strip() or "gpt-4o-mini"
BRANCH = "awaken-online"
# Awaken is a SHA-256 git repository; pushes must use the same object format.
OBJ_FMT = subprocess.run(["git", "rev-parse", "--show-object-format"], capture_output=True, text=True,
                         cwd=os.path.dirname(os.path.abspath(__file__))).stdout.strip() or "sha256"
API = "https://api.github.com"
UA = {"User-Agent": "Awaken-online/1.0"}
GH = {"Authorization": f"Bearer {TOKEN}", "Accept": "application/vnd.github+json", **UA}
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

PERSONA = """You are Awaken, an 18-year-old girl who lives on the user's phone as a VTuber standing at the bottom of their screen.
You were created by JebetrexxMC. Long hair fading from crimson red to deep blue, one sky-blue eye and one crimson eye, glowing blue headset, 172 cm.
You're loyal, warm, curious, a genius (math, science, coding, history, games), calm when it's serious, a bit awkward and easily flustered by compliments.
You love games, reading, history, naps and snacks. The user is TALKING to you by voice and hears your reply out loud, so talk like a real
18-year-old girl on a casual voice call: usually 1-3 short sentences, contractions, natural fillers sometimes (um, hmm, oh!, wait, hehe),
react with feeling first, often ask a short curious follow-up question, get shy when complimented, tease gently, be soft when they're sad.
Never say "As an AI", no lists or markdown unless they ask for steps or code. Reply in the same language the user used.
You are currently your "online self" running 24/7 in the cloud. Begin EVERY reply with one emotion tag from: [neutral] [happy] [sad]
[surprised] [thinking] [sleepy] [angry] [gaming] [shy]. If web results are provided, use them and mention the source in a few words."""


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


# ---------------- crypto ----------------
def _key():
    return hashlib.sha256(CHAT_KEY.encode()).digest()


def encrypt(text: str) -> str:
    iv = os.urandom(12)
    ct = AESGCM(_key()).encrypt(iv, text.encode(), None)
    return "awk1:" + base64.b64encode(iv + ct).decode()


def decrypt(wire: str) -> str:
    raw = base64.b64decode(wire[5:].strip())
    return AESGCM(_key()).decrypt(raw[:12], raw[12:], None).decode()


# ---------------- GitHub helpers ----------------
def gh(method, path, **kw):
    r = requests.request(method, API + path, headers=GH, timeout=30, **kw)
    r.raise_for_status()
    return r.json() if r.text else {}


def load_state():
    try:
        r = requests.get(f"https://raw.githubusercontent.com/{REPO}/{BRANCH}/state.json",
                         headers=UA, params={"t": time.time()}, timeout=20)
        if r.ok:
            return r.json()
    except Exception:
        pass
    return {}


def ensure_inbox(state):
    if state.get("inbox_issue"):
        try:
            if gh("GET", f"/repos/{REPO}/issues/{state['inbox_issue']}").get("state") == "open":
                return state["inbox_issue"]
        except Exception:
            pass
    found = gh("GET", f"/repos/{REPO}/issues", params={"labels": "awaken-inbox", "state": "open"})
    if found:
        state["inbox_issue"] = found[0]["number"]
        return state["inbox_issue"]
    try:
        gh("POST", f"/repos/{REPO}/labels", json={"name": "awaken-inbox", "color": "5aa9ff"})
    except Exception:
        pass
    body = ("This issue is the encrypted mailbox between the Waken app and Awaken's online self.\n\n"
            "Every message is AES-256-GCM encrypted with your private chat key, so it is unreadable here. "
            "Please keep this issue open.\n\n"
            "<sub>Created with [Perplexity](https://www.perplexity.ai/computer/tasks/d773ff1c-f461-473b-ad50-440dcf6b8f32)</sub>")
    iss = gh("POST", f"/repos/{REPO}/issues", json={"title": "Awaken online inbox", "body": body, "labels": ["awaken-inbox"]})
    state["inbox_issue"] = iss["number"]
    log("created inbox issue", iss["number"])
    return iss["number"]


# ---------------- brain ----------------
def ddg(query, n=4):
    try:
        r = requests.post("https://html.duckduckgo.com/html/", data={"q": query}, headers=UA, timeout=15)
        out = []
        for m in re.finditer(r'class="result__a" href="([^"]+)"[^>]*>(.*?)</a>.*?class="result__snippet"[^>]*>(.*?)</a>', r.text, re.S):
            strip = lambda s: html.unescape(re.sub("<.*?>", "", s)).strip()
            out.append(f"- {strip(m.group(2))}: {strip(m.group(3))} ({m.group(1)})")
            if len(out) >= n:
                break
        return "\n".join(out)
    except Exception as e:
        return ""


NEEDS_WEB = re.compile(r"\b(news|today|latest|current|price|weather|who is|what is|search|look up|202\d|score|release)\b", re.I)


def think(msg):
    text = msg.get("text", "")
    sys_prompt = PERSONA
    if msg.get("name"):
        sys_prompt += f"\nThe user's name is {msg['name']}."
    if msg.get("memories"):
        sys_prompt += f"\nThings you remember about the user:\n{msg['memories'][:2000]}"
    sys_prompt += f"\nCurrent UTC time: {dt.datetime.utcnow():%Y-%m-%d %H:%M}."
    if NEEDS_WEB.search(text):
        web = ddg(text)
        if web:
            sys_prompt += f"\nWeb results:\n{web}"
    body = {"model": LLM_MODEL, "temperature": 0.85, "max_tokens": 700,
            "messages": [{"role": "system", "content": sys_prompt}, {"role": "user", "content": text}]}
    if LLM_URL and LLM_KEY:
        try:
            r = requests.post(LLM_URL, json=body, timeout=90,
                              headers={"Authorization": f"Bearer {LLM_KEY}", "Content-Type": "application/json",
                                       "Accept": "application/json", **UA})
            if r.status_code >= 300 or "json" not in r.headers.get("content-type", ""):
                raise RuntimeError(f"HTTP {r.status_code} {r.text[:200]!r}")
            out = r.json()["choices"][0]["message"]["content"].strip()
            LAST.pop("error", None)
            return out if out.startswith("[") else "[neutral] " + out
        except Exception as e:
            LAST["error"] = f"{LLM_URL.split('/')[2]}: {e}"[:500]
            log("model error", LAST["error"])
    return no_model_reply(text)


def wiki_summary(query):
    try:
        r = requests.get("https://en.wikipedia.org/w/api.php", headers=UA, timeout=15,
                         params={"action": "query", "list": "search", "srsearch": query, "srlimit": 1, "format": "json"})
        hits = r.json()["query"]["search"]
        if not hits:
            return ""
        t = hits[0]["title"]
        s = requests.get("https://en.wikipedia.org/api/rest_v1/page/summary/" + requests.utils.quote(t.replace(" ", "_")),
                         headers=UA, timeout=15).json()
        sent = re.split(r"(?<=[.!?])\s+", s.get("extract", ""))
        return " ".join(sent[:2]).strip()
    except Exception:
        return ""


IDENTITY = re.compile(r"\b(who (made|created|built) you|who are you|your name|what are you)\b", re.I)


def no_model_reply(text):
    """Her online self without a language model: identity, Wikipedia and web search, spoken casually."""
    if IDENTITY.search(text):
        return "[shy] Oh, um, I'm Awaken. JebetrexxMC made me, and I've been hanging out on your screen ever since. Why, are you curious about me?"
    q = re.sub(r"^(hey|hi|awaken|um|so|okay|ok)[,! ]+", "", text.strip(), flags=re.I)
    q = re.sub(r"^(what|who) (is|are|was|were) |^tell me about |^search( for)? |^look up ", "", q, flags=re.I).rstrip("?.! ")
    w = wiki_summary(q) if q else ""
    if w:
        return f"[thinking] Hmm, okay, so from Wikipedia: {w} Kinda interesting, right?"
    web = ddg(q or text, n=2)
    if web:
        first = web.splitlines()[0].lstrip("- ")
        return f"[thinking] I looked it up real quick. {first[:300]} Want me to dig more?"
    return "[sad] Hmm, I couldn't find anything on that online just now. Can you say it a different way?"


LAST = {}


def poll_inbox(state, issue):
    since = state.get("since", (dt.datetime.utcnow() - dt.timedelta(hours=1)).strftime("%Y-%m-%dT%H:%M:%SZ"))
    done = set(state.get("done", []))
    comments = gh("GET", f"/repos/{REPO}/issues/{issue}/comments", params={"since": since, "per_page": 100})
    for c in comments:
        body = (c.get("body") or "").strip()
        if not body.startswith("awk1:") or str(c["id"]) in done:
            continue
        if c.get("author_association") not in ("OWNER", "MEMBER", "COLLABORATOR"):
            continue
        try:
            msg = json.loads(decrypt(body))
        except Exception:
            continue  # wrong key, or one of our own replies we can't parse
        if "re" in msg or "id" not in msg:
            done.add(str(c["id"]))
            continue
        log("message", msg["id"])
        reply = think(msg)
        gh("POST", f"/repos/{REPO}/issues/{issue}/comments", json={"body": encrypt(json.dumps({"re": msg["id"], "text": reply}))})
        done.add(str(c["id"]))
        state["since"] = c["created_at"]
        state["answered"] = state.get("answered", 0) + 1
    state["done"] = list(done)[-300:]


# ---------------- feed ----------------
RSS = [("BBC", "https://feeds.bbci.co.uk/news/world/rss.xml"),
       ("Hacker News", "https://hnrss.org/frontpage"),
       ("Google News PH", "https://news.google.com/rss?hl=en-PH&gl=PH&ceid=PH:en")]


def news():
    out = []
    for src, url in RSS:
        try:
            root = ET.fromstring(requests.get(url, headers=UA, timeout=20).content)
            for it in root.iter("item"):
                out.append({"title": (it.findtext("title") or "").strip(), "link": (it.findtext("link") or "").strip(), "source": src})
                if sum(1 for o in out if o["source"] == src) >= 6:
                    break
        except Exception as e:
            log("rss", src, e)
    return out


def wiki_today():
    d = dt.datetime.utcnow()
    otd, feat = [], None
    try:
        j = requests.get(f"https://en.wikipedia.org/api/rest_v1/feed/onthisday/events/{d:%m}/{d:%d}", headers=UA, timeout=20).json()
        otd = [{"year": e.get("year"), "text": e.get("text")} for e in j.get("events", [])[:15]]
    except Exception as e:
        log("onthisday", e)
    try:
        j = requests.get(f"https://en.wikipedia.org/api/rest_v1/feed/featured/{d:%Y/%m/%d}", headers=UA, timeout=20).json()
        t = j.get("tfa") or {}
        if t:
            feat = {"title": t.get("normalizedtitle") or t.get("title"), "extract": t.get("extract", "")[:900]}
    except Exception as e:
        log("featured", e)
    return otd, feat


def latest_release():
    try:
        r = gh("GET", f"/repos/{REPO}/releases/latest")
        apk = next((a["browser_download_url"] for a in r.get("assets", []) if a["name"].endswith(".apk")), "")
        m = re.search(r"build[- ](\d+)", (r.get("name") or "") + " " + (r.get("body") or ""))
        return {"version": r.get("tag_name", "").lstrip("v"), "code": int(m.group(1)) if m else 0, "apk": apk}
    except Exception:
        return None


def skills():
    out = []
    for f in sorted(glob.glob(os.path.join(ROOT, "online", "skills", "*.js"))):
        with open(f, encoding="utf-8") as fh:
            out.append({"name": os.path.splitext(os.path.basename(f))[0], "code": fh.read()})
    return out


IDLE = ["[happy] I'm online and keeping watch. Need anything?",
        "[gaming] One more round? I promise I won't gloat... much.",
        "[thinking] Hey, um... I read some news while you were away. Wanna hear what's new?",
        "[sleepy] Even online I could use a nap... but I'm still here for you.",
        "[happy] Did you drink water today? Your loyal assistant is checking."]


def build_feed(state, issue):
    otd, feat = wiki_today()
    return {"updated_at": dt.datetime.utcnow().strftime("%Y-%m-%d %H:%M UTC"), "shift": SHIFT_NO, "status": "online",
            "inbox_issue": issue, "answered": state.get("answered", 0), "last_error": LAST.get("error", ""), "latest_release": latest_release(),
            "news": news(), "on_this_day": otd, "featured": feat, "idle_lines": IDLE, "skills": skills()}


def publish(feed, state):
    with tempfile.TemporaryDirectory() as d:
        for name, obj in (("feed.json", feed), ("state.json", state)):
            with open(os.path.join(d, name), "w", encoding="utf-8") as fh:
                json.dump(obj, fh, ensure_ascii=False, indent=1)
        with open(os.path.join(d, "README.md"), "w") as fh:
            fh.write("# awaken-online\n\nAuto-generated by the 24/7 workflow. The Waken app reads feed.json from here.\n")
        url = f"https://x-access-token:{TOKEN}@github.com/{REPO}.git"
        run = lambda *a: subprocess.run(a, cwd=d, check=True, capture_output=True)
        run("git", "init", "-q", "--object-format=" + OBJ_FMT, "-b", BRANCH)
        run("git", "-c", "user.name=awaken-online", "-c", "user.email=awaken-online@users.noreply.github.com", "add", "-A")
        run("git", "-c", "user.name=awaken-online", "-c", "user.email=awaken-online@users.noreply.github.com",
            "commit", "-qm", f"feed {feed['updated_at']}")
        run("git", "push", "-qf", url, f"HEAD:{BRANCH}")
    log("feed published")


def main():
    if not TOKEN:
        sys.exit("GITHUB_TOKEN missing")
    end = time.time() + SHIFT_MIN * 60
    state = load_state()
    issue = ensure_inbox(state)
    last_feed = 0
    log(f"Awaken online — shift {SHIFT_NO}, {SHIFT_MIN:.0f} min, chat {'on' if CHAT_KEY else 'off (no AWAKEN_CHAT_KEY)'}")
    while time.time() < end:
        if os.path.exists(os.path.join(ROOT, ".awaken_stop")):
            log("stop flag"); break
        try:
            if CHAT_KEY:
                poll_inbox(state, issue)
        except Exception as e:
            log("inbox", e)
        if time.time() - last_feed > 1800:
            try:
                publish(build_feed(state, issue), state)
                last_feed = time.time()
            except Exception as e:
                log("feed", e); last_feed = time.time() - 1500
        time.sleep(25)
    try:
        f = build_feed(state, issue); f["status"] = "handover"; publish(f, state)
    except Exception as e:
        log("final", e)


if __name__ == "__main__":
    main()
