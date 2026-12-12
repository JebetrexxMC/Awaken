# Awaken — Waken.apk

Awaken is an anime-girl AI companion for Android, inspired by riko_project and AIRI. She's 18, 172 cm, with red-to-blue hair and sky-blue / crimson eyes, drawn in a soft Live2D VTuber style. She's loyal, a genius, calm, and sometimes funny. She loves games, reading, history, sleep, food, and helping. When you tap **Launch**, she walks onto your screen and stands on the bottom edge, like riko or AIRI on a desktop. She stays there, even outside the app, until you tap **Stop** in her notification. You talk to her by voice only, hands-free.

<p align="center"><img src="app/src/main/assets/art/awaken_happy.png" width="260"> <img src="app/src/main/assets/art/awaken_shy.png" width="260"></p>

## The app
- **Main screen:** only **Launch**, **Stop**, and a **settings gear**.
- **Overlay:** she stands on the bottom edge, about half the screen tall (adjustable). Dragging her is the only touch interaction; when you let go she lands back on the edge.
- **Hands-free voice:** she's always listening while she's on screen. Just talk, and she answers out loud with lip-sync. There's an optional "only when I say Awaken" mode. Subtitles appear above her head and let touches pass through.
- **Live2D-style rig:** 9 expressions (including shy), random blinking, a mouth that moves with her voice, breathing and a gentle sway pivoting at her feet, and cross-fades between expressions.
- **Talks like a person:** short, casual replies, curious follow-up questions, flustered when complimented, and knows who she is and who made her.
- **Notification:** Stop, Mute/Unmute mic, and Hide/Show.
- **Settings:** her (your name, voice, size, idle chatter), brain mode, API presets, on-device model download, Online (24/7), skills, About her / Memories / History Atlas, and **About & version** with an update check.
- **Sharing:** send text from any app to Waken and she answers it in the overlay.

## Music, videos and talking like a real conversation (v1.3)

- Spotify: "hey Awaken, um, can you play Blinding Lights on Spotify" - she searches it in the Spotify app and it starts playing.
  "Play <anything>" uses your default service (Settings > Music & videos).
- YouTube: "play YouTube how to cook adobo" / "watch cat videos" - she finds it (no API key) and plays it in a floating
  window on top of every app, so you can keep multitasking. Drag it by its title bar; buttons: smaller, bigger,
  PC (desktop YouTube site) / M (mobile), open in the YouTube app, close.
- Say "pause", "resume", "next", "previous", "bigger", "smaller", "close the video". While something plays she only
  reacts when you say "Awaken", so song lyrics don't trigger her, and she turns the video down while she talks.
- Interrupt her: talk while she's speaking and she stops mid-sentence and listens (echo-cancelled mic; Settings toggle).
- Human voice: run `server/companion` on your PC and pick F5-TTS (voice cloning), Sesame CSM (conversational) or
  Kokoro in Settings > Human voice. Falls back to the phone voice when the PC is off.
- "Play on my PC": sends the same commands to the companion server, which plays YouTube in the PC browser
  (PyWhatKit / yt-dlp) and Spotify on your active device (spotipy, Premium needed).

## Offline (no internet needed)
- Personality and emotion engine (valence, arousal, affection), with long-term memory of facts about you ("remember…", "forget…").
- **Math engine:** expressions, equations and quadratics, derivatives, integrals, primes, gcd/lcm, and percentages.
- **Encyclopedia:** 241,569 Simple English Wikipedia articles with full-text search, built in.
- **History Atlas:** world borders from 123,000 BC to 2010.
- Chemistry (periodic table), deep time (geologic scale), the solar system, and physical constants.
- Games and JavaScript **skills** (extensions). You can add your own in Settings.
- Optional **on-device LLM** (Qwen2.5 0.5B/1.5B via MediaPipe), downloaded from Settings.

## Online
- Web search (SearXNG → DuckDuckGo → Wikipedia) and reading any URL ("read https://…").
- Any OpenAI-compatible brain: OpenAI, Groq, OpenRouter, Ollama/LM Studio, or the PC companion in `server/companion`.
- **Her 24/7 online self** (below): live news, "on this day", the featured article, new skills pushed without an app update, an online chat brain, and app updates.

## 24/7 online (GitHub Actions, non-stop)
Workflow: `.github/workflows/awaken_run_24_7_github_workflows_action_nonstop.yml`. It uses the same shift-chain pattern as [wagu](https://github.com/JebetrexxMC/wagu):
- Each run is a ~5h40m shift. Near the end, it queues the next shift (`workflow_dispatch`, `handoff=true`).
- An hourly cron is a safety net that restarts the chain. A guard step plus `newer()` handover prevent duplicate chains.
- It hot-updates: when `server/awaken_online/` or `online/` changes on main, the worker restarts with the new code.
- The worker (`server/awaken_online/worker.py`) publishes `feed.json` to the `awaken-online` branch every 30 min.
- It also answers chats posted by the app to the "Awaken online inbox" issue, using **your own OpenAI-compatible model (repo secrets AWAKEN_LLM_URL, AWAKEN_LLM_KEY, AWAKEN_LLM_MODEL; GitHub Models was retired July 30, 2026)** (free with the workflow token).
- Chat messages are **AES-256-GCM encrypted** with your chat key, so they are unreadable in the public issue.
- To turn it off, set the repository variable `AWAKEN_RUNNER=off`.

To set up online chat in the app (Settings → Online):
1. **GitHub repo:** `JebetrexxMC/Awaken`.
2. **GitHub token:** a fine-grained token with *Issues: Read and write* on this repo.
3. **Online chat key:** the same value as the `AWAKEN_CHAT_KEY` repo secret.

News, history, skills, and updates work without a token.

## Build
JDK 21 and Android SDK 34 are required.
```bash
./gradlew assembleRelease     # app/build/outputs/apk/release/
```
`.github/workflows/build-apk.yml` builds and signs **Waken.apk** on every push to `main` and publishes a GitHub Release. The app's update check uses that release.

## All the repos
See [docs/INTEGRATIONS.md](docs/INTEGRATIONS.md) for how each of the 26 projects (riko_project, AIRI, Open-LLM-VTuber, Soul-of-Waifu, OpenHer, SentiCore, cognee, supermemory, honcho, agent-memory, memvid, nanobot, QwenPaw, Vane, SearXNG, ask-search, local-llm-searxng-agent, crawl4ai, firecrawl, kokoro-onnx, fish-speech, DeepTimeKB, historical-basemaps, Awesome-RAG-Reasoning, awesome-llm-knowledge-bases, awesome-ai-vtubers) is used. Pinned commits are in `references/repos.json`, and `scripts/fetch_references.sh` downloads their sources. Character files are in `character/`: a v2 card (AIRI/SillyTavern) and a riko-style config.

## Layout
`app/`: Android app (Java). `server/awaken_online/`: 24/7 worker. `server/companion/`: PC brain (Docker: SearXNG, Crawl4AI, Ollama, Kokoro TTS). `online/skills/`: skills shipped live. `character/`, `docs/`, `references/`.

## Licenses and credits
Historical borders: [aourednik/historical-basemaps](https://github.com/aourednik/historical-basemaps) (GPL-3.0). Encyclopedia: Simple English Wikipedia (CC BY-SA 4.0). Periodic table data: CC BY-SA. Character art was generated for this project. Every referenced repo keeps its own license.
