# How every repo lives inside Awaken

Awaken doesn't copy all 26 repos wholesale (that would be many GB and mostly desktop/server code that can't run on a phone). Each repo was read and its important part rebuilt for Android, bundled as data, or added to the optional PC companion server. Exact commits are pinned in [`references/repos.json`](../references/repos.json); run `scripts/fetch_references.sh` to download the sources locally.

| Repo | Upstream | What Awaken uses |
|---|---|---|
| [riko_project](https://github.com/JebetrexxMC/riko_project) | rayenfeng/riko_project | Persona config + voice-chat loop design → character/awaken_riko_config.yaml, Persona.java, Voice.java |
| [airi](https://github.com/JebetrexxMC/airi) | moeru-ai/airi | Companion 'soul container', always-on overlay idea, character card → OverlayService, character/awaken.card.json |
| [DeepTimeKB](https://github.com/JebetrexxMC/DeepTimeKB) | xgmachina/DeepTimeKB | Geologic time scale → assets/knowledge/geologic_time.json (deep-time answers) |
| [cognee](https://github.com/JebetrexxMC/cognee) | topoteretes/cognee | Memory graph idea → MemoryStore facts; optional cognee memory in server/companion |
| [supermemory](https://github.com/JebetrexxMC/supermemory) | supermemoryai/supermemory | Fast fact recall + 'remember/forget' commands → MemoryStore |
| [honcho](https://github.com/JebetrexxMC/honcho) | plastic-labs/honcho | User modelling (who the user is) → facts injected into every prompt |
| [agent-memory](https://github.com/JebetrexxMC/agent-memory) | neo4j-labs/agent-memory | Entity/relationship memory → fact extraction regexes in MemoryStore |
| [awesome-llm-knowledge-bases](https://github.com/JebetrexxMC/awesome-llm-knowledge-bases) | SingggggYee/awesome-llm-knowledge-bases | Knowledge-base design → offline Encyclopedia (FTS4) + KnowledgeBase |
| [Awesome-RAG-Reasoning](https://github.com/JebetrexxMC/Awesome-RAG-Reasoning) | DavidZWZ/Awesome-RAG-Reasoning | Retrieve-then-reason pipeline → Brain.java (wiki/search context before LLM) |
| [memvid](https://github.com/JebetrexxMC/memvid) | memvid/memvid | Single-file portable memory → compressed wiki DB split into asset parts |
| [nanobot](https://github.com/JebetrexxMC/nanobot) | HKUDS/nanobot | Lightweight agent + tool loop → Brain tool pipeline, JS skills |
| [QwenPaw](https://github.com/JebetrexxMC/QwenPaw) | agentscope-ai/QwenPaw | Personal assistant on Qwen → on-device Qwen2.5 via MediaPipe (LocalLlm) |
| [historical-basemaps](https://github.com/JebetrexxMC/historical-basemaps) | aourednik/historical-basemaps | World borders 123000 BC–2010 → assets/atlas (History Atlas), GPL-3.0 |
| [Vane](https://github.com/JebetrexxMC/Vane) | ItzCrazyKns/Vane | AI answering engine (search + cite) → WebSearch + sources in replies |
| [local-llm-searxng-agent](https://github.com/JebetrexxMC/local-llm-searxng-agent) | Dev-TechT/local-llm-searxng-agent | Local LLM + SearXNG agent → searxng_url setting, server/companion |
| [searxng](https://github.com/JebetrexxMC/searxng) | searxng/searxng | Metasearch engine → WebSearch first backend, docker in server/companion |
| [ask-search](https://github.com/JebetrexxMC/ask-search) | ythx-101/ask-search | Search wrapper for agents → WebSearch fallback chain (SearXNG→DuckDuckGo→Wikipedia) |
| [crawl4ai](https://github.com/JebetrexxMC/crawl4ai) | unclecode/crawl4ai | Page → clean text → WebReader; crawl4ai container in server/companion |
| [firecrawl](https://github.com/JebetrexxMC/firecrawl) | firecrawl/firecrawl | Read any URL for the LLM → WebReader 'read <url>' |
| [kokoro-onnx](https://github.com/JebetrexxMC/kokoro-onnx) | thewh1teagle/kokoro-onnx | High quality TTS → /tts endpoint in server/companion |
| [fish-speech](https://github.com/JebetrexxMC/fish-speech) | fishaudio/fish-speech | Voice cloning TTS (optional) → documented in server/companion |
| [Open-LLM-VTuber](https://github.com/JebetrexxMC/Open-LLM-VTuber) | Open-LLM-VTuber/Open-LLM-VTuber | VTuber overlay + expressions + hands-free voice → OverlayService, Avatar, mic input |
| [Soul-of-Waifu](https://github.com/JebetrexxMC/Soul-of-Waifu) | jofizcd/Soul-of-Waifu | Character roleplay & emotion sprites → 8 expression sprites + emotion tags |
| [awesome-ai-vtubers](https://github.com/JebetrexxMC/awesome-ai-vtubers) | proj-airi/awesome-ai-vtubers | Reference list of AI VTubers → design inspiration |
| [SentiCore](https://github.com/JebetrexxMC/SentiCore) | chuchuyei/SentiCore | Multi-dimensional emotion engine → EmotionEngine (valence/arousal/affection) |
| [OpenHer](https://github.com/JebetrexxMC/OpenHer) | kellyvv/OpenHer | Persona engine where personality emerges → Persona + mood drift + idle chatter |


## Tools and assistants added in v1.4
- [Python-ai-assistant](https://github.com/JebetrexxMC/Python-ai-assistant): skill/intent routing idea. Awaken checks spoken requests against local tools first (media, math, calendar, memory) and only then asks the LLM.
- [calculator-ai-assistant](https://github.com/JebetrexxMC/calculator-ai-assistant): calculator-as-a-tool. Implemented natively in `tools/MathEngine.java` (number words, multiplication, times tables).
- [ai-assistant](https://github.com/JebetrexxMC/ai-assistant): date/calendar tool-calling. Implemented natively in `tools/CalendarTool.java`; today's date is also injected into the system prompt.
- [forge](https://github.com/JebetrexxMC/forge): reliable tool-calling loops for small local models. Useful if the owner runs a local model behind the companion server.
- [composio](https://github.com/JebetrexxMC/composio): optional toolkits (Gmail, Google Calendar, and others) the owner can connect on their own companion server with their own Composio key. Not bundled in the APK, and no chats are sent to Composio by default.
