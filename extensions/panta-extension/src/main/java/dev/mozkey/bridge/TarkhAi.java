package dev.mozkey.bridge;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * AI writing via Tarkh running on this same tablet (mi's choice, 2026-12-27).
 *
 * Replaces the stock Gboard AI writing tools, whose backend is Google's servers
 * (BACKEND_GBOARD_SERVER). Text is sent only when the user taps the AI button and
 * picks an action, and only to 127.0.0.1:8080, so it never leaves the tablet.
 *
 * The pairing key is entered by the user in TarkhAiActivity and stored in this
 * app's private SharedPreferences. It is never hardcoded, shown, or logged.
 */
final class TarkhAi {
    static final String PREFS = "tarkh_ai";
    static final String KEY_TOKEN = "pairing_key";
    private static final String ENDPOINT = "http://127.0.0.1:8080/v1/chat/completions";
    private static final String MODEL = "quanta-local";

    private TarkhAi() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean hasKey(Context ctx) {
        String k = prefs(ctx).getString(KEY_TOKEN, "");
        return k != null && !k.trim().isEmpty();
    }

    /** Actions offered in TarkhAiActivity: {label, instruction}. */
    static final String[][] ACTIONS = {
        {"校正", "次の日本語の文章の誤字脱字と不自然な表現だけを直してください。"
            + "意味は変えず、直した文章だけを出力してください。"},
        {"書き直し", "次の日本語の文章を、意味を変えずに読みやすく書き直してください。"
            + "書き直した文章だけを出力してください。"},
        {"丁寧に", "次の日本語の文章を、丁寧な敬語の文章に書き換えてください。"
            + "書き換えた文章だけを出力してください。"},
        {"短く", "次の日本語の文章を、意味を変えずに短くしてください。"
            + "短くした文章だけを出力してください。"},
    };

    /**
     * Blocking call; run on a background thread. Returns the model's reply text.
     * Throws with a user-readable Japanese message on failure.
     */
    static String ask(Context ctx, String instruction, String text) throws Exception {
        String key = prefs(ctx).getString(KEY_TOKEN, "");
        if (key == null || key.trim().isEmpty()) {
            throw new Exception("ペアリング鍵が未設定です。先に鍵を入力してください。");
        }
        JSONObject body = new JSONObject();
        body.put("model", MODEL);
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject()
            .put("role", "system")
            .put("content", instruction + "説明や前置きは付けないでください。"));
        messages.put(new JSONObject().put("role", "user").put("content", text));
        body.put("messages", messages);
        body.put("temperature", 0.3);

        HttpURLConnection conn = (HttpURLConnection) new URL(ENDPOINT).openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(180000); // local model can be slow; calculation took ~12s before
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Authorization", "Bearer " + key.trim());
        conn.setDoOutput(true);
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(payload);
        }
        int code = conn.getResponseCode();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) sb.append(line);
        } finally {
            conn.disconnect();
        }
        if (code == 401 || code == 403) {
            throw new Exception("ペアリング鍵が合いませんでした。鍵を確認してください。");
        }
        if (code < 200 || code >= 300) {
            throw new Exception("Tarkhがエラーを返しました（" + code + "）。");
        }
        JSONObject res = new JSONObject(sb.toString());
        String reply = res.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content");
        return reply.trim();
    }
}
