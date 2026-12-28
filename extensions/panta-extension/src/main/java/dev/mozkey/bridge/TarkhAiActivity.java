package dev.mozkey.bridge;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Screen behind the strip's AI button: pick 校正/書き直し/丁寧に/短く, see Tarkh's
 * reply, then replace the open sentence with it or copy it.
 *
 * Also where the pairing key is entered (password field, stored app-private,
 * never displayed back). Opened from SegmentStrip with the sentence as an extra.
 */
public final class TarkhAiActivity extends Activity {
    static final String EXTRA_TEXT = "tarkh_text";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView status;
    private EditText result;
    private String sourceText = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (intent != null) {
            String t = intent.getStringExtra(EXTRA_TEXT);
            if (t != null) sourceText = t;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("AI作成（タブレット内のTarkh） kuma-glass2");
        title.setTextSize(18);
        root.addView(title);

        // Floating-glass diagnostic (last scan; no secrets): float/away, keys found,
        // the keyboard area, and how many opaque sheets were cleared over the glass.
        TextView diag = new TextView(this);
        diag.setText("診断: " + GlassLayer.diag());
        diag.setTextSize(12);
        diag.setTextIsSelectable(true);
        root.addView(diag);

        TextView source = new TextView(this);
        source.setText(sourceText.isEmpty() ? "（対象の文がありません）" : sourceText);
        source.setPadding(0, dp(8), 0, dp(8));
        root.addView(source);

        // Pairing key entry: only shown as a field to type into; the stored value
        // is never read back into the UI.
        EditText keyField = new EditText(this);
        keyField.setHint(TarkhAi.hasKey(this)
            ? "ペアリング鍵（設定済み。変える時だけ入力）"
            : "ペアリング鍵を入力");
        keyField.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(keyField);
        Button saveKey = new Button(this);
        saveKey.setText("鍵を保存");
        saveKey.setOnClickListener(v -> {
            String k = keyField.getText().toString().trim();
            if (k.isEmpty()) {
                toast("鍵が空です");
                return;
            }
            TarkhAi.prefs(this).edit().putString(TarkhAi.KEY_TOKEN, k).apply();
            keyField.setText("");
            keyField.setHint("ペアリング鍵（設定済み。変える時だけ入力）");
            toast("保存しました");
        });
        root.addView(saveKey);

        // Self-pairing: keys are per-client, so a key from another app is
        // rejected. This button runs the same flow as the Tarkh Voice app.
        Button pair = new Button(this);
        pair.setText("Tarkhとペアリング");
        pair.setOnClickListener(v -> startPairing(pair, keyField));
        root.addView(pair);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        for (String[] action : TarkhAi.ACTIONS) {
            Button b = new Button(this);
            b.setText(action[0]);
            b.setOnClickListener(v -> run(action[1]));
            actions.addView(b, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(actions);

        status = new TextView(this);
        root.addView(status);

        result = new EditText(this);
        result.setHint("ここに結果が出ます");
        result.setMinLines(4);
        root.addView(result);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        Button replace = new Button(this);
        replace.setText("文を置き換える");
        replace.setOnClickListener(v -> {
            String text = result.getText().toString().trim();
            if (text.isEmpty()) {
                toast("結果がまだありません");
                return;
            }
            if (SoftCommit.replaceOpenSentence(sourceText, text)) {
                toast("置き換えました");
                finish();
            } else {
                toast("置き換えできませんでした。コピーして貼ってください");
            }
        });
        bottom.addView(replace, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button copy = new Button(this);
        copy.setText("コピー");
        copy.setOnClickListener(v -> {
            ClipboardManager cm =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("tarkh", result.getText()));
                toast("コピーしました");
            }
        });
        bottom.addView(copy, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(bottom);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    private boolean pairing;

    private void startPairing(Button pairButton, EditText keyField) {
        if (pairing) return;
        pairing = true;
        pairButton.setEnabled(false);
        status.setText("Tarkhへペアリングを申し込んでいます…");
        worker.execute(() -> TarkhAi.pair(this, new TarkhAi.PairCallback() {
            @Override
            public void onCode(String code) {
                runOnUiThread(() -> status.setText(
                    "ペアリングコード: " + code
                        + "\nTarkhを開いて、同じコードなら許可してください。"
                        + "この画面は自動で待ちます。"));
            }

            @Override
            public void onDone() {
                runOnUiThread(() -> {
                    pairing = false;
                    pairButton.setEnabled(true);
                    keyField.setHint("ペアリング鍵（設定済み。変える時だけ入力）");
                    status.setText("ペアリングできました。校正などを試してください。");
                    toast("ペアリングできました");
                });
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    pairing = false;
                    pairButton.setEnabled(true);
                    status.setText("ペアリングできませんでした: " + message
                        + "\nTarkhが起動してモデルが読み込まれているか確認してください。");
                });
            }
        }));
    }

    private void run(String instruction) {
        if (sourceText.isEmpty()) {
            toast("対象の文がありません");
            return;
        }
        status.setText("Tarkhに聞いています…（少し時間がかかります）");
        worker.execute(() -> {
            try {
                String reply = TarkhAi.ask(this, instruction, sourceText);
                runOnUiThread(() -> {
                    status.setText("");
                    result.setText(reply);
                });
            } catch (Exception e) {
                String msg = e.getMessage();
                runOnUiThread(() -> status.setText(
                    "失敗しました: " + (msg == null ? e.toString() : msg)
                        + "\nTarkhが起動してモデルが読み込まれているか確認してください。"));
            }
        });
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
