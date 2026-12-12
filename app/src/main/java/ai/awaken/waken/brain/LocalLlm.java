package ai.awaken.waken.brain;

import android.content.Context;

import com.google.mediapipe.tasks.genai.llminference.LlmInference;

import java.io.File;
import java.util.List;

/**
 * On-device brain using MediaPipe LLM Inference with a Qwen2.5 model downloaded inside the app.
 * Fully offline once the model file exists.
 */
public class LocalLlm {
    public static final String[][] MODELS = {
            {"Qwen2.5 0.5B Instruct (q8, ~550 MB, fast)", "qwen2.5-0.5b.task",
                    "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"},
            {"Qwen2.5 1.5B Instruct (q8, ~1.6 GB, smarter)", "qwen2.5-1.5b.task",
                    "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"},
    };

    private static LlmInference engine;
    private static String loadedPath;

    public static File modelDir(Context ctx) {
        File d = new File(ctx.getExternalFilesDir(null), "models");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Returns the best downloaded model, or null. */
    public static File installedModel(Context ctx) {
        for (int i = MODELS.length - 1; i >= 0; i--) {
            File f = new File(modelDir(ctx), MODELS[i][1]);
            if (f.exists() && f.length() > 100_000_000L) return f;
        }
        return null;
    }

    public static synchronized String generate(Context ctx, String system, List<LlmClient.Msg> history, String user) throws Exception {
        File model = installedModel(ctx);
        if (model == null) throw new IllegalStateException("No on-device model downloaded");
        if (engine == null || !model.getAbsolutePath().equals(loadedPath)) {
            if (engine != null) engine.close();
            LlmInference.LlmInferenceOptions opts = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(model.getAbsolutePath())
                    .setMaxTokens(1280)
                    .build();
            engine = LlmInference.createFromOptions(ctx.getApplicationContext(), opts);
            loadedPath = model.getAbsolutePath();
        }
        // Qwen chat template (ChatML)
        StringBuilder p = new StringBuilder();
        p.append("<|im_start|>system\n").append(system).append("<|im_end|>\n");
        int start = Math.max(0, history.size() - 6);
        for (int i = start; i < history.size(); i++) {
            LlmClient.Msg m = history.get(i);
            p.append("<|im_start|>").append(m.role).append('\n').append(m.content).append("<|im_end|>\n");
        }
        p.append("<|im_start|>user\n").append(user).append("<|im_end|>\n<|im_start|>assistant\n");
        String out = engine.generateResponse(p.toString());
        int end = out.indexOf("<|im_end|>");
        return (end >= 0 ? out.substring(0, end) : out).trim();
    }
}
