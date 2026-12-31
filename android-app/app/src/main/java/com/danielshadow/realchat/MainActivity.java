package com.danielshadow.realchat;

import android.*;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final int REQ_CAM = 101, REQ_GAL = 102, REQ_GGUF = 103, REQ_PERM_CAM = 201;
    private static final String HY_BOS = "<\uFF5Chy_begin\u00B7of\u00B7sentence\uFF5C>";
    private static final String HY_USR = "<\uFF5Chy_User\uFF5C>";
    private static final String HY_AST = "<\uFF5Chy_Assistant\uFF5C>";

    private WebView wv;
    private ModelDownloader dl;
    private File camFile, memFile;
    private String activeKey = "";
    private final ExecutorService aiExec = Executors.newSingleThreadExecutor();
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();

    private interface Sink { void onThought(String s); void onAnswer(String s); }

    private static class ThinkSplitter {
        private final StringBuilder buf = new StringBuilder();
        private final Sink sink;
        private boolean inThink = false, startedAns = false;
        ThinkSplitter(Sink s) { sink = s; }
        private int tailMatch(String tag) {
            int max = Math.min(tag.length() - 1, buf.length());
            for (int len = max; len >= 1; len--) {
                boolean ok = true;
                int off = buf.length() - len;
                for (int i = 0; i < len; i++) {
                    if (buf.charAt(off + i) != tag.charAt(i)) { ok = false; break; }
                }
                if (ok) return len;
            }
            return 0;
        }
        private void emitAns(String s) {
            if (!startedAns) { s = s.replaceFirst("^\\s+", ""); if (s.isEmpty()) return; startedAns = true; }
            sink.onAnswer(s);
        }
        void feed(String chunk) {
            buf.append(chunk);
            while (buf.length() > 0) {
                if (!inThink) {
                    int idx = buf.indexOf("<think>");
                    if (idx >= 0) {
                        if (idx > 0) emitAns(buf.substring(0, idx));
                        buf.delete(0, idx + 7); inThink = true;
                    } else {
                        int safe = buf.length() - tailMatch("<think>");
                        if (safe > 0) { emitAns(buf.substring(0, safe)); buf.delete(0, safe); }
                        break;
                    }
                } else {
                    int idx = buf.indexOf("</think>");
                    if (idx >= 0) {
                        if (idx > 0) sink.onThought(buf.substring(0, idx));
                        buf.delete(0, idx + 8); inThink = false;
                    } else {
                        int safe = buf.length() - tailMatch("</think>");
                        if (safe > 0) { sink.onThought(buf.substring(0, safe)); buf.delete(0, safe); }
                        break;
                    }
                }
            }
        }
        void flush() {
            if (buf.length() == 0) return;
            String rest = buf.toString(); buf.setLength(0);
            if (inThink) sink.onThought(rest); else emitAns(rest);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dl = new ModelDownloader(new File(getFilesDir(), "models"), getExternalFilesDir("models"));
        memFile = new File(getFilesDir(), "realchat_memory.json");
        FrameLayout root = new FrameLayout(this); root.setBackgroundColor(Color.parseColor("#1e1c1a"));
        wv = new WebView(this); wv.setBackgroundColor(Color.parseColor("#f7f0df"));
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true); ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true); ws.setDatabaseEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        wv.setWebChromeClient(new WebChromeClient()); wv.setWebViewClient(new WebViewClient());
        wv.addJavascriptInterface(new Bridge(), "Native");
        root.addView(wv, new FrameLayout.LayoutParams(-1, -1));
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets s = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            v.setPadding(s.left, s.top, s.right, s.bottom); return insets;
        });
        setContentView(root); wv.loadUrl("file:///android_asset/www/index.html");
        ioExec.execute(() -> { ensureChatModelLocked(); emitInfo(); });
    }

    private boolean ensureChatModelLocked() {
        if (LlamaBridge.isLoaded() && !activeKey.equals("hymt3")) return true;
        File custom = new File(getFilesDir(), "models/custom.gguf");
        File old05 = new File(getFilesDir(), "models/qwen05b/qwen2.5-0.5b-instruct-q4_k_m.gguf");
        if (dl.isReady("hakim3")) {
            if (LlamaBridge.loadModel(dl.ggufFile("hakim3").getAbsolutePath(), 2048, 0)) { activeKey = "hakim3"; return true; }
        } else if (dl.isReady("qwen15b")) {
            if (LlamaBridge.loadModel(dl.ggufFile("qwen15b").getAbsolutePath(), 2048, 0)) { activeKey = "qwen15b"; return true; }
        } else if (old05.exists() && old05.length() > 50000000L) {
            if (LlamaBridge.loadModel(old05.getAbsolutePath(), 2048, 0)) { activeKey = "qwen05b"; return true; }
        } else if (custom.exists() && custom.length() > 10000000L) {
            if (LlamaBridge.loadModel(custom.getAbsolutePath(), 2048, 0)) { activeKey = "custom"; return true; }
        }
        return false;
    }

    private boolean ensureHyMt3Locked() {
        if (!dl.isReady("hymt3")) return false;
        if (LlamaBridge.isLoaded() && activeKey.equals("hymt3")) return true;
        if (LlamaBridge.loadModel(dl.ggufFile("hymt3").getAbsolutePath(), 1024, 0)) { activeKey = "hymt3"; return true; }
        return false;
    }

    private String cleanLang(String raw) { if (raw == null) return "English"; int idx = raw.indexOf(" ("); return (idx > 0 ? raw.substring(0, idx) : raw).trim(); }
    private String hyMt3Prompt(String text, String dst) { return HY_BOS + HY_USR + "Translate the following segment into " + cleanLang(dst) + ", without additional explanation.\n\n" + text + HY_AST; }

    private JSONObject readMemory() {
        JSONObject m = new JSONObject();
        try {
            if (memFile.exists()) {
                byte[] d = new byte[(int) memFile.length()];
                try (FileInputStream in = new FileInputStream(memFile)) { in.read(d); }
                m = new JSONObject(new String(d, StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
        return m;
    }
    private void writeMemory(String about, String style) {
        try {
            JSONObject m = new JSONObject().put("about", about == null ? "" : about.trim()).put("style", style == null ? "" : style.trim());
            try (FileOutputStream out = new FileOutputStream(memFile)) { out.write(m.toString().getBytes(StandardCharsets.UTF_8)); }
        } catch (Exception ignored) {}
    }

    private String buildSystemPrompt() {
        JSONObject m = readMemory();
        String about = m.optString("about", "").trim(), style = m.optString("style", "").trim();
        String ver = activeKey.equals("hakim3") ? "Hakim 3" : "Hakim 2.5";
        StringBuilder sb = new StringBuilder();
        sb.append("Your name is Hakim (").append(ver).append("), an offline AI assistant built by Daniel Shadow inside RealChat.\n");
        sb.append("Always structure every answer with these exact Markdown sections:\n");
        sb.append("### Title\nOne short title.\n### Main Explanation\nBullet points starting with '- ' and **bold:** key terms. Never write one plain wall of text.\n### Conclusion\nA short 1-2 sentence takeaway.\n");
        if (!about.isEmpty()) sb.append("\nUSER PROFILE (MEMORY):\n").append(about).append("\n");
        if (!style.isEmpty()) sb.append("\nHOW HAKIM MUST THINK & RESPOND:\n").append(style).append("\n");
        return sb.toString();
    }

    private void emit(String type, JSONObject data) {
        final String b64 = Base64.encodeToString(data.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        runOnUiThread(() -> wv.evaluateJavascript("if(window.__nativeEvent)window.__nativeEvent(" + JSONObject.quote(type) + "," + JSONObject.quote(b64) + ");", null));
    }

    private JSONObject buildInfo() {
        JSONObject o = new JSONObject();
        try {
            StatFs sf = new StatFs(getFilesDir().getAbsolutePath());
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo(); am.getMemoryInfo(mi);
            JSONObject mem = readMemory();
            o.put("freeDiskMb", (sf.getAvailableBlocksLong() * sf.getBlockSizeLong()) / 1048576L);
            o.put("availRamMb", mi.availMem / 1048576L); o.put("totalRamMb", mi.totalMem / 1048576L);
            o.put("loaded", LlamaBridge.isLoaded()); o.put("activeKey", activeKey);
            o.put("hasRapidOcr", dl.isReady("rapidocr")); o.put("hasHyMt3", dl.isReady("hymt3")); o.put("hasOldNllb", dl.hasOldNllb());
            o.put("memoryAbout", mem.optString("about", "")); o.put("memoryStyle", mem.optString("style", ""));
            JSONArray arr = new JSONArray();
            for (ModelDownloader.ModelSpec m : dl.catalog) {
                JSONObject jm = new JSONObject();
                jm.put("key", m.key); jm.put("title", m.title); jm.put("desc", m.desc); jm.put("sizeLabel", m.sizeLabel);
                jm.put("ready", dl.isReady(m.key)); jm.put("downloading", dl.isDownloading(m.key));
                jm.put("active", m.key.equals(activeKey) && LlamaBridge.isLoaded()); jm.put("isGguf", !m.key.equals("rapidocr"));
                arr.put(jm);
            }
            o.put("models", arr);
        } catch (Exception ignored) {}
        return o;
    }

    private void emitInfo() { emit("info", buildInfo()); }
    private void emitToast(String msg) { try { emit("toast", new JSONObject().put("msg", msg)); } catch (Exception ignored) {} }

    private void launchCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERM_CAM); return; }
        try {
            File dir = new File(getCacheDir(), "cam"); dir.mkdirs(); camFile = new File(dir, "scan.jpg");
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", camFile);
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_CAM);
        } catch (Exception e) { emitToast("Camera error: " + e.getMessage()); }
    }

    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] g) {
        if (rc == REQ_PERM_CAM && g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) launchCamera();
        else if (rc == REQ_PERM_CAM) emitToast("Camera permission denied.");
    }
    @Override protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data); if (res != RESULT_OK) return;
        if (rc == REQ_CAM && camFile != null && camFile.exists()) runOcr(camFile.getAbsolutePath());
        else if (rc == REQ_GAL && data != null && data.getData() != null) {
            final Uri u = data.getData();
            ioExec.execute(() -> { try { File dir = new File(getCacheDir(), "cam"); dir.mkdirs(); File tmp = new File(dir, "gal.jpg"); copyUri(u, tmp); runOcr(tmp.getAbsolutePath()); } catch (Exception e) { emitToast("Gallery error: " + e.getMessage()); } });
        } else if (rc == REQ_GGUF && data != null && data.getData() != null) {
            final Uri u = data.getData();
            ioExec.execute(() -> {
                try {
                    emitToast("Importing GGUF file..."); File dst = new File(getFilesDir(), "models/custom.gguf"); dst.getParentFile().mkdirs(); copyUri(u, dst);
                    if (LlamaBridge.loadModel(dst.getAbsolutePath(), 2048, 0)) { activeKey = "custom"; emitToast("Custom GGUF loaded!"); } else emitToast("Failed to load GGUF.");
                    emitInfo();
                } catch (Exception e) { emitToast("Import error: " + e.getMessage()); }
            });
        }
    }
    private void copyUri(Uri u, File dst) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(u); FileOutputStream out = new FileOutputStream(dst)) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) != -1) out.write(b, 0, n); }
    }
    private void runOcr(final String path) {
        ioExec.execute(() -> {
            emitToast(dl.isReady("rapidocr") ? "Scanning text with RapidOCR ONNX..." : "Scanning text (Offline MLKit)...");
            OcrEngine.Result r = OcrEngine.recognize(path, dl.modelDir("rapidocr"), dl.isReady("rapidocr"));
            try { emit("ocr_result", new JSONObject().put("text", r.text).put("engine", r.engine)); } catch (Exception ignored) {}
        });
    }
    private String chatml(String sys, String hist, String user, boolean primeNoThink) {
        return "<|im_start|>system\n" + sys + "<|im_end|>\n" + hist + "<|im_start|>user\n" + user + "<|im_end|>\n<|im_start|>assistant\n" + (primeNoThink ? "<think>\n\n</think>\n\n" : "");
    }
    private String buildHist(JSONArray msgs) {
        StringBuilder sb = new StringBuilder(); int start = Math.max(0, msgs.length() - 7);
        for (int i = start; i < msgs.length() - 1; i++) {
            JSONObject m = msgs.optJSONObject(i); if (m == null) continue;
            String r = "user".equals(m.optString("role")) ? "user" : "assistant";
            String t = m.optString("text"); if (t.length() > 700) t = t.substring(0, 700);
            sb.append("<|im_start|>").append(r).append("\n").append(t).append("<|im_end|>\n");
        }
        return sb.toString();
    }
    @Override public void onBackPressed() { emit("back_press", new JSONObject()); }
    @Override protected void onDestroy() { LlamaBridge.cancel(); super.onDestroy(); }

    private class Bridge {
        @JavascriptInterface public void requestInfo() { emitInfo(); }
        @JavascriptInterface public void saveMemory(String a, String s) { writeMemory(a, s); emitToast("Hakim memory saved!"); emitInfo(); }
        @JavascriptInterface public void deleteOldNllb() { dl.deleteOldNllb(); emitToast("Removed old unused NLLB pack."); emitInfo(); }
        @JavascriptInterface public String getClipboardText() {
            final String[] res = {""}; final CountDownLatch latch = new CountDownLatch(1);
            runOnUiThread(() -> {
                try { ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE); if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) { CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(MainActivity.this); if (cs != null) res[0] = cs.toString(); } } catch (Exception ignored) {}
                latch.countDown();
            });
            try { latch.await(1, TimeUnit.SECONDS); } catch (Exception ignored) {} return res[0];
        }
        @JavascriptInterface public void copyText(String text) {
            runOnUiThread(() -> { try { ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE); if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("RealChat", text == null ? "" : text)); } catch (Exception ignored) {} });
        }
        @JavascriptInterface public void backupModel(String key) {
            ioExec.execute(() -> { try { emitToast("Copying to Download/RealChatModels..."); emitToast("Saved: " + dl.backupToDownloads(MainActivity.this, key)); } catch (Exception e) { emitToast("Backup failed: " + e.getMessage()); } });
        }
        @JavascriptInterface public void downloadModel(String key) {
            dl.download(key, new ModelDownloader.Listener() {
                public void onProgress(String k, int p, double dm, double tm, double kb) { try { emit("dl_progress", new JSONObject().put("key", k).put("pct", p).put("dlMb", dm).put("totMb", tm).put("kbps", kb)); } catch (Exception ignored) {} }
                public void onDone(String k) { try { emit("dl_done", new JSONObject().put("key", k)); } catch (Exception ignored) {} emitInfo(); }
                public void onError(String k, String e) { try { emit("dl_err", new JSONObject().put("key", k).put("err", e)); } catch (Exception ignored) {} emitInfo(); }
            }); emitInfo();
        }
        @JavascriptInterface public void cancelDownload(String k) { dl.cancel(k); emitInfo(); }
        @JavascriptInterface public void deleteModel(String k) { if (k.equals(activeKey)) { LlamaBridge.freeModel(); activeKey = ""; } dl.delete(k); emitInfo(); }
        @JavascriptInterface public void loadModel(String k) {
            ioExec.execute(() -> {
                File f = "custom".equals(k) ? new File(getFilesDir(), "models/custom.gguf") : dl.ggufFile(k);
                if (f == null || !f.exists()) { emitToast("Download the model first."); return; }
                int ctx = k.equals("hymt3") ? 1024 : 2048;
                emitToast("Loading " + (k.equals("hymt3") ? "Hy-MT3" : k.equals("hakim3") ? "Hakim 3" : "Hakim 2.5") + "...");
                if (LlamaBridge.loadModel(f.getAbsolutePath(), ctx, 0)) { activeKey = k; emitToast("Model ready!"); } else emitToast("Could not load model.");
                emitInfo();
            });
        }
        @JavascriptInterface public void pickLocalGguf() { Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT); i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("*/*"); startActivityForResult(i, REQ_GGUF); }
        @JavascriptInterface public void openCameraScan() { runOnUiThread(() -> launchCamera()); }
        @JavascriptInterface public void openGalleryScan() { Intent i = new Intent(Intent.ACTION_GET_CONTENT); i.setType("image/*"); startActivityForResult(i, REQ_GAL); }
        @JavascriptInterface public void stopGeneration() { LlamaBridge.cancel(); }
        @JavascriptInterface public void exitApp() { runOnUiThread(() -> finish()); }

        @JavascriptInterface
        public void translateText(final String reqId, final String text, final String srcLang, final String dstLang) {
            aiExec.execute(() -> {
                try {
                    if (!dl.isReady("hymt3")) { emit("tr_done", new JSONObject().put("reqId", reqId).put("error", "Download Hy-MT3 Translator (768 MB) in Menu -> Settings first.")); return; }
                    if (!activeKey.equals("hymt3") || !LlamaBridge.isLoaded()) {
                        emitToast("Switching to Hy-MT3 Translator...");
                        if (!ensureHyMt3Locked()) { emit("tr_done", new JSONObject().put("reqId", reqId).put("error", "Could not load Hy-MT3.")); return; }
                        emitInfo();
                    }
                    int rc = LlamaBridge.generate(hyMt3Prompt(text, dstLang), 512, 0.20f, b -> {
                        try { emit("tr_token", new JSONObject().put("reqId", reqId).put("text", new String(b, StandardCharsets.UTF_8))); } catch (Exception ignored) {}
                    });
                    emit("tr_done", new JSONObject().put("reqId", reqId).put("stopped", rc == 1));
                } catch (Exception e) { try { emit("tr_done", new JSONObject().put("reqId", reqId).put("error", String.valueOf(e.getMessage()))); } catch (Exception ignored) {} }
            });
        }

        @JavascriptInterface
        public void generateChat(final String reqId, final String msgsJson, final int level,
                                 final boolean trMode, final String srcLang, final String dstLang) {
            aiExec.execute(() -> {
                long t0 = System.currentTimeMillis(); final int[] cnt = {0};
                try {
                    JSONArray msgs = new JSONArray(msgsJson);
                    String userQ = msgs.getJSONObject(msgs.length() - 1).optString("text");
                    if (trMode) {
                        if (!dl.isReady("hymt3")) { emit("ai_done", new JSONObject().put("reqId", reqId).put("error", "Download **Hy-MT3 Translator (768 MB)** in Menu -> Settings first.")); return; }
                        if (!activeKey.equals("hymt3") || !LlamaBridge.isLoaded()) {
                            emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Loading Hy-MT3..."));
                            if (!ensureHyMt3Locked()) { emit("ai_done", new JSONObject().put("reqId", reqId).put("error", "Could not load Hy-MT3.")); return; }
                            emitInfo();
                        }
                        emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Hy-MT3 -> " + cleanLang(dstLang)));
                        int rc = LlamaBridge.generate(hyMt3Prompt(userQ, dstLang), 512, 0.20f, b -> {
                            cnt[0]++; try { emit("ai_token", new JSONObject().put("reqId", reqId).put("text", new String(b, StandardCharsets.UTF_8))); } catch (Exception ignored) {}
                        });
                        double secs = Math.max(0.1, (System.currentTimeMillis() - t0) / 1000.0);
                        emit("ai_done", new JSONObject().put("reqId", reqId).put("meta", (rc == 1 ? "Stopped - " : "") + "Hy-MT3 -> " + cleanLang(dstLang) + " (" + String.format("%.1f", cnt[0] / secs) + " tok/s)"));
                        return;
                    }
                    if (!LlamaBridge.isLoaded() || activeKey.equals("hymt3")) {
                        emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Loading Hakim..."));
                        if (!ensureChatModelLocked()) { emit("ai_done", new JSONObject().put("reqId", reqId).put("error", "Open Menu -> Settings to download **Hakim 3 (1.7B Q4_K_M, 1.11 GB)**.")); return; }
                        emitInfo();
                    }
                    String hist = buildHist(msgs), sysBase = buildSystemPrompt();
                    boolean isQ3 = activeKey.equals("hakim3"); int rc = 0;

                    if (isQ3) {
                        if (level <= 1) {
                            emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Hakim 3 Fast..."));
                            rc = LlamaBridge.generate(chatml(sysBase, hist, userQ + " /no_think", true), 520, 0.35f, b -> {
                                cnt[0]++; try { emit("ai_token", new JSONObject().put("reqId", reqId).put("text", new String(b, StandardCharsets.UTF_8))); } catch (Exception ignored) {}
                            });
                        } else if (level == 2) {
                            emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Hakim 3 Thinking..."));
                            ThinkSplitter sp = new ThinkSplitter(new Sink() {
                                public void onThought(String s) { try { emit("ai_thought", new JSONObject().put("reqId", reqId).put("text", s)); } catch (Exception ignored) {} }
                                public void onAnswer(String s) { cnt[0]++; try { emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Hakim 3 Answering...")); emit("ai_token", new JSONObject().put("reqId", reqId).put("text", s)); } catch (Exception ignored) {} }
                            });
                            rc = LlamaBridge.generate(chatml(sysBase, hist, userQ + "\n(Think briefly under 150 words, then give the structured answer.) /think", false), 900, 0.60f, b -> sp.feed(new String(b, StandardCharsets.UTF_8)));
                            sp.flush();
                        } else {
                            emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Hakim 3 Pro 1/2 (thinking)..."));
                            final StringBuilder draft = new StringBuilder();
                            ThinkSplitter sp = new ThinkSplitter(new Sink() {
                                public void onThought(String s) { try { emit("ai_thought", new JSONObject().put("reqId", reqId).put("text", s)); } catch (Exception ignored) {} }
                                public void onAnswer(String s) { draft.append(s); }
                            });
                            rc = LlamaBridge.generate(chatml(sysBase, hist, userQ + "\n(Think briefly under 150 words, then draft the answer.) /think", false), 700, 0.60f, b -> sp.feed(new String(b, StandardCharsets.UTF_8)));
                            sp.flush();
                            if (rc == 0) {
                                emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Hakim 3 Pro 2/2 (verifying)..."));
                                rc = LlamaBridge.generate(chatml(sysBase, hist, "Question: " + userQ + "\nDraft:\n" + draft + "\nVerify facts, fix any mistakes, and write the polished final answer using ### Title, ### Main Explanation, and ### Conclusion. /no_think", true), 680, 0.25f, b -> {
                                    cnt[0]++; try { emit("ai_token", new JSONObject().put("reqId", reqId).put("text", new String(b, StandardCharsets.UTF_8))); } catch (Exception ignored) {}
                                });
                            }
                        }
                    } else {
                        emit("ai_phase", new JSONObject().put("reqId", reqId).put("phase", "Hakim 2.5 L" + level + "..."));
                        rc = LlamaBridge.generate(chatml(sysBase, hist, userQ, false), level == 1 ? 480 : 600, 0.30f, b -> {
                            cnt[0]++; try { emit("ai_token", new JSONObject().put("reqId", reqId).put("text", new String(b, StandardCharsets.UTF_8))); } catch (Exception ignored) {}
                        });
                    }
                    double secs = Math.max(0.1, (System.currentTimeMillis() - t0) / 1000.0);
                    String lbl = (isQ3 ? "Hakim 3 L" : "Hakim 2.5 L") + level;
                    emit("ai_done", new JSONObject().put("reqId", reqId).put("meta", (rc == 1 ? "Stopped - " : "") + lbl + " - " + cnt[0] + " tok (" + String.format("%.1f", cnt[0] / secs) + " tok/s)"));
                } catch (Exception e) { try { emit("ai_done", new JSONObject().put("reqId", reqId).put("error", String.valueOf(e.getMessage()))); } catch (Exception ignored) {} }
            });
        }
    }
}
