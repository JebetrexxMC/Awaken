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

## She follows the conversation (v1.7)

- **"Hey" no longer swallows your sentence.** "Hey, what's 2+2" / "Hey Awaken, I went to the mall" is answered as the question itself. A bare "hey" makes her look up with "Hm?" and wait about 3 seconds for the rest instead of talking over you.
- **No more "go on / I'm listening" loops.** Interrupting her just stops her and listens; the recogniser keeps partial words, so a timeout doesn't drop what you said.
- **Replies use your words**: "I failed my exam" -> "Aww, you failed your exam? Are you okay?", "do you like cats", "can you cook", "I want to learn guitar", "my dog is cute" (remembered), "what did I say", "what were we talking about", "you're not listening".
- **She understands answers to her own questions** (your name, games, food, where you live, music, your day) and yes/no replies, and never says the same line twice in a row.
- The AI-model prompt now tells her to always answer your latest message and follow topic changes.

## Voice, mouth and math fixes (v1.6)

- **Her voice plays again.** Fixed the bug where she went silent: after she was interrupted (or a new reply started while one was playing) the audio thread got stuck writing to a paused output, so nothing played until the app was restarted. Each reply now gets a fresh audio output with non-blocking writes.
- **Never silent:** if her neural voice isn't loaded yet (or can't load on the phone), she answers with the phone voice right away instead of waiting in silence. She plays on the normal media volume, unmutes media if it was left muted, and turns it up a little if it's at 0 (Settings toggle).
- The old "hide the mic beep" trick muted media and could mute her too; it's now off by default.
- **Interrupt-to-listen no longer cuts her off.** It used to start before her sound did, then mistook her own first word for you talking. It now arms only after her voice is actually playing.
- **One mouth, no "something inside her mouth".** Happy, surprised, sleepy, gaming and other faces have a mouth painted into the art; the talking mouth was drawn half-transparent on top of it, so two mouths moved at once. While she talks the painted mouth is now covered with skin and a single solid mouth opens from her lips (`scripts/make_mouth_covers.py`). Her lips stay closed while a reply is loading, and they don't move at all when there's no sound.
- **Math answers are exact:** "1+1", "2+2 equals?", "what's 2 + 2 =", "hey Awaken, 7 times 8", "1 + 1 equals what", "is 2+2 equal to 4", "2+2=5?", "sum of 2 and 3", "subtract 3 from 10", "what's 15% of 200", "half of 90". Arithmetic is answered by her math engine directly, never guessed by a chat model, and she reads it naturally ("two plus two equals four").
- Settings > Test her voice now tells you which voice played and why you might not hear her (media muted, volume 0).

## Instant voice and 120 fps (v1.5)

- **Voice start-up** (Settings > Her voice): *Instant* (default) loads her neural voice on a high-priority thread as soon as the app opens, runs a warm-up line, and pre-records her greetings, goodbyes and quick replies to a small on-phone cache (up to 40 MB), so she speaks right after Launch. *Normal* loads at Launch; *Low memory* loads on first use and frees it when stopped. Settings shows how long the voice took to load.
- Long first sentences are split at the first comma so audio starts sooner.
- **120 fps rig**: animation is driven by the display's vsync (Choreographer), and the overlay requests the screen's highest refresh mode (90/120/144 Hz). All drawing is done on the GPU with meshes and no per-frame allocations.
- **Smoother lip-sync**: the mouth follows the audio clock (AudioTrack timestamps) with interpolated 10 ms loudness and a faster-open / softer-close spring; stressed syllables trigger small head nods.
- Settings: *Animation smoothness* now has Max / 120 / 60 / 30 fps, plus an optional on-screen frame-rate counter.

## Smooth animation and a human voice (v1.4)
- **Real-time rig, not frame swapping:** every screen refresh (60, 90 or 120 fps, whatever your phone supports) her sprite is warped through a deformation mesh, like Live2D. Her head turns in 3D (face features move more than the outline), tilts and nods around the neck; she breathes (chest and shoulders); her long hair lags behind her head with spring physics and swings when you drag her; and she shifts her weight from her feet. Everything runs on springs with real time steps, so motion stays smooth.
- **Eyelids, not a blink frame:** her eyelid slides down and back up (about 75 ms closing, 150 ms opening, eased), with occasional double blinks, glances to the side, a listening head tilt, and per-mood body language (shy sway, sad droop, sleepy nodding, happy bounce).
- **Lip-sync from her real voice:** the mouth opens continuously (0 to 100%) following the actual loudness of the audio she is playing, measured every 10 ms. Settings, Animation smoothness: Max / 60 fps / 30 fps battery saver.
- **Her own human voice, built in and offline:** a neural voice ([Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) v1.0 int8 through [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)), with espeak-ng as a fallback so she can say any name. She speaks sentence by sentence (starts talking right away), varies her pace slightly, and pauses naturally after commas, "...", questions and exclamations. Settings, Her voice: 7 voices (Heart by default) and a Tone option (Natural, Light anime, Anime, Extra cute). The robotic phone voice is only a fallback now. The model is downloaded at build time by `scripts/fetch_voice.sh`, which is why the APK is larger (about 420 MB).

## New look, calendar and multiplication (v1.4)
- **New art style:** redrawn to match the soft, hand-painted "Cute Live2D" VTuber commission look of [this Behance project](https://www.behance.net/gallery/247932535/2D-VTUBER-MODEL-LIVE2D-VTUBER-CHARACTER) the owner picked (style reference only; Awaken keeps her own design: crimson-to-blue hair, sky-blue / crimson eyes, white glowing headset, sailor collar with a red bow, white jacket, blue skirt). 9 expressions with blink and talk frames, plus a new launcher icon.
- **Knows today's date:** her AI prompt always includes the real local date, weekday, time and time zone for your phone (or the country/city you set in Settings). Offline answers: "what's the date today", "what time is it in Tokyo", "what day of the week was July 4 1776", "how many days until Christmas", "is 2028 a leap year", "what week is it", "is today a holiday", "next holiday", "when is Rizal Day", "show me the calendar", "calendar for February 2028". Philippine and common international holidays are built in (Easter-based ones are calculated).
- **Multiplication and spoken math:** "what's twelve times seven", "multiply 23 by 4", "7 x 8", "two hundred fifty six times three", "100 divided by 8", "square root of 144", "2 to the power of 10", "multiplication table of 7", "nine times table up to 20". Calendars and times tables show in a monospace bubble; she reads a short summary aloud.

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
Historical borders: [aourednik/historical-basemaps](https://github.com/aourednik/historical-basemaps) (GPL-3.0). Encyclopedia: Simple English Wikipedia (CC BY-SA 4.0). Periodic table data: CC BY-SA. Character art was generated for this project (style inspired by the Behance reference; not a copy of that character). Voice: Kokoro-82M (Apache-2.0) via sherpa-onnx (Apache-2.0) with espeak-ng data (GPL-3.0). Every referenced repo keeps its own license.
