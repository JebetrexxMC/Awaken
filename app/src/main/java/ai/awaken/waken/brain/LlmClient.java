package ai.awaken.waken.brain;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ai.awaken.waken.tools.Http;

/**
 * OpenAI-compatible chat client. Works with OpenAI, OpenRouter, Groq, Together, DeepSeek,
 * Qwen/DashScope compatible mode, and local servers such as Ollama, LM Studio, llama.cpp
 * server or vLLM (e.g. http://192.168.1.10:11434/v1).
 */
public class LlmClient {
    public static class Msg {
        public final String role, content;
        public Msg(String r, String c) { role = r; content = c; }
    }

    private final String baseUrl, apiKey, model;

    public LlmClient(String baseUrl, String apiKey, String model) {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        this.baseUrl = b; this.apiKey = apiKey == null ? "" : apiKey.trim(); this.model = model == null ? "" : model.trim();
    }

    public boolean configured() { return !baseUrl.isEmpty() && !model.isEmpty(); }

    public String chat(List<Msg> messages, double temperature) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("temperature", temperature);
        body.put("max_tokens", 1200);
        JSONArray arr = new JSONArray();
        for (Msg m : messages) arr.put(new JSONObject().put("role", m.role).put("content", m.content));
        body.put("messages", arr);
        Map<String, String> h = new HashMap<>();
        h.put("Content-Type", "application/json");
        if (!apiKey.isEmpty()) h.put("Authorization", "Bearer " + apiKey);
        h.put("HTTP-Referer", "https://github.com/JebetrexxMC/Awaken");
        h.put("X-Title", "Waken");
        String url = baseUrl.endsWith("/chat/completions") ? baseUrl : baseUrl + "/chat/completions";
        JSONObject res = new JSONObject(Http.post(url, h, body.toString(), 120000));
        return res.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", "").trim();
    }
}
