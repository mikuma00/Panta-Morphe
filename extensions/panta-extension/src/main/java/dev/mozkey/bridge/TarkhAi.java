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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * AI writing via Tarkh running on this same tablet (mi's choice, 2026-12-27).
 *
 * Replaces the stock Gboard AI writing tools, whose backend is Google's servers
 * (BACKEND_GBOARD_SERVER). Text is sent only when the user taps the AI button and
 * picks an action, and only to 127.0.0.1:8080, so it never leaves the tablet.
 *
 * The pairing key is per-client: a key issued to another app (e.g. MacroDroid)
 * is rejected with 401, confirmed on device 2026-12-28. So this keyboard pairs
 * by itself, same flow as the Tarkh Voice app: POST /tarkh/pair/request, the
 * user approves in Tarkh, then GET /tarkh/pair/status returns the key once.
 * The key is stored in this app's private SharedPreferences and is never
 * hardcoded, shown, or logged. Manual key entry remains as a fallback.
 */
final class TarkhAi {
    static final String PREFS = "tarkh_ai";
    static final String KEY_TOKEN = "pairing_key";
    private static final String BASE = "http://127.0.0.1:8080";
    private static final String ENDPOINT = BASE + "/v1/chat/completions";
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
            throw new Exception("ペアリング鍵が合いませんでした。"
                + "「Tarkhとペアリング」で鍵を取り直してください。");
        }
        if (code < 200 || code >= 300) {
            throw new Exception("Tarkhがエラーを返しました（" + code + "）。");
        }
        JSONObject res = new JSONObject(sb.toString());
        String reply = res.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content");
        return reply.trim();
    }

    /** Callbacks for pairing; invoked from the worker thread. */
    interface PairCallback {
        void onCode(String code);
        void onDone();
        void onError(String message);
    }

    private static final class HttpResult {
        final int code;
        final String text;
        HttpResult(int code, String text) { this.code = code; this.text = text; }
    }

    private static HttpResult httpJson(String method, String url, JSONObject body)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(15000);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Accept", "application/json");
        if (body != null) {
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setDoOutput(true);
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
        }
        int code = conn.getResponseCode();
        StringBuilder sb = new StringBuilder();
        java.io.InputStream stream =
            code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        if (stream != null) {
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) sb.append(line);
            }
        }
        conn.disconnect();
        return new HttpResult(code, sb.toString());
    }

    /**
     * Blocking pairing flow; run on a background thread. The returned key is
     * issued once, so it is saved only on "approved" with a non-empty token
     * and never overwritten by a later empty/failed status check.
     */
    static void pair(Context ctx, PairCallback cb) {
        try {
            JSONObject body = new JSONObject().put("client_name", "Panta Keyboard");
            HttpResult req = httpJson("POST", BASE + "/tarkh/pair/request", body);
            if (req.code < 200 || req.code >= 300) {
                throw new Exception("申し込みに失敗しました（HTTP " + req.code
                    + "）。Tarkhでモデルが読み込まれているか確認してください。");
            }
            JSONObject json = new JSONObject(req.text);
            String requestId = json.getString("request_id");
            String code = json.optString("code", json.optString("raw_code", ""));
            int expires = Math.max(30, json.optInt("expires_in", 120));
            cb.onCode(code);
            long deadline = System.currentTimeMillis() + expires * 1000L;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(2000);
                String url = BASE + "/tarkh/pair/status?id="
                    + URLEncoder.encode(requestId, "UTF-8");
                HttpResult res = httpJson("GET", url, null);
                if (res.code < 200 || res.code >= 300) continue;
                JSONObject st = new JSONObject(res.text);
                String status = st.optString("status", "");
                if ("approved".equals(status)) {
                    String token = st.optString("token", "");
                    if (token.isEmpty()) {
                        throw new Exception("許可されましたが、鍵を受け取れませんでした。"
                            + "もう一度ペアリングしてください。");
                    }
                    prefs(ctx).edit().putString(KEY_TOKEN, token).apply();
                    cb.onDone();
                    return;
                }
                if ("denied".equals(status) || "expired".equals(status)
                        || "rejected".equals(status)) {
                    throw new Exception("ペアリングは「" + status
                        + "」になりました。もう一度試してください。");
                }
            }
            throw new Exception("ペアリングの待ち時間が終わりました。もう一度試してください。");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cb.onError("ペアリングを中止しました。");
        } catch (Exception e) {
            String msg = e.getMessage();
            cb.onError(msg == null ? e.toString() : msg);
        }
    }
}
