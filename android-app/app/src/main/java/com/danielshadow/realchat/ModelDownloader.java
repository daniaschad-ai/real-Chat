package com.danielshadow.realchat;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class ModelDownloader {
    public static class FileSpec {
        public final String url, name;
        public final long approx, minOk;
        public FileSpec(String u, String n, long a, long m) { url = u; name = n; approx = a; minOk = m; }
    }
    public static class ModelSpec {
        public final String key, title, desc, sizeLabel;
        public final FileSpec[] files;
        public final long total;
        public ModelSpec(String k, String t, String d, String s, FileSpec[] f) {
            key = k; title = t; desc = d; sizeLabel = s; files = f;
            long sum = 0; for (FileSpec fs : f) sum += fs.approx; total = sum;
        }
    }
    public interface Listener {
        void onProgress(String key, int pct, double dlMb, double totMb, double kbps);
        void onDone(String key);
        void onError(String key, String err);
    }

    private final File baseDir;
    private final File extBaseDir;
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Map<String, AtomicBoolean> cancels = new ConcurrentHashMap<>();
    public final List<ModelSpec> catalog = new ArrayList<>();

    public ModelDownloader(File internalDir, File externalDir) {
        baseDir = internalDir;
        extBaseDir = externalDir;
        baseDir.mkdirs();
        if (extBaseDir != null) extBaseDir.mkdirs();

        catalog.add(new ModelSpec(
            "qwen15b", "Hakim 2.5 (1.5B) - Chat & Reasoning",
            "Primary offline chat, structured colored answers & 3 thinking levels (1.5B Q4_K_M)",
            "1.12 GB",
            new FileSpec[]{new FileSpec(
                "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
                "qwen2.5-1.5b-instruct-q4_k_m.gguf", 1117000000L, 50000000L)}
        ));
        catalog.add(new ModelSpec(
            "hymt3", "Hy-MT3 Translator (1.8B IQ3_S)",
            "Dedicated 102-language offline translator (Amharic, Somali, Swahili, Arabic, English & more). Auto-loads in Translate. Apache-2.0.",
            "768 MB",
            new FileSpec[]{new FileSpec(
                "https://huggingface.co/bloo-i/Hy-MT3-1.8B-3bit-GGUF/resolve/main/Hy-MT3-1.8B-IQ3_S-embIQ4XS.gguf",
                "Hy-MT3-1.8B-IQ3_S-embIQ4XS.gguf", 804787648L, 200000000L)}
        ));
        catalog.add(new ModelSpec(
            "qwen05b", "Hakim 2.5 (0.5B) - Fast Backup",
            "Lightweight fast offline chat backup (0.5B Q4_K_M)",
            "~469 MB",
            new FileSpec[]{new FileSpec(
                "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
                "qwen2.5-0.5b-instruct-q4_k_m.gguf", 491400000L, 50000000L)}
        ));
        catalog.add(new ModelSpec(
            "rapidocr", "RapidOCR ONNX Pack (PP-OCRv4)",
            "Runs on-device via ONNX Runtime (plus bundled offline ML Kit fallback)",
            "~15.7 MB",
            new FileSpec[]{
                new FileSpec("https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx", "ch_PP-OCRv4_det_infer.onnx", 4750000L, 1000000L),
                new FileSpec("https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx", "ch_PP-OCRv4_rec_infer.onnx", 10900000L, 1000000L),
                new FileSpec("https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/ppocr/utils/ppocr_keys_v1.txt", "ppocr_keys_v1.txt", 26250L, 5000L)}
        ));
    }

    public boolean hasOldNllb() { File d = new File(baseDir, "nllb600m"); return d.exists() && d.isDirectory(); }
    public void deleteOldNllb() { wipeDir(new File(baseDir, "nllb600m")); if (extBaseDir != null) wipeDir(new File(extBaseDir, "nllb600m")); }
    public ModelSpec find(String key) { for (ModelSpec s : catalog) if (s.key.equals(key)) return s; return null; }

    private boolean dirReady(ModelSpec s, File d) {
        if (s == null || d == null || !d.exists()) return false;
        for (FileSpec f : s.files) { File tf = new File(d, f.name); if (!tf.exists() || tf.length() < f.minOk) return false; }
        return true;
    }
    public File modelDir(String key) {
        ModelSpec s = find(key);
        File intD = new File(baseDir, key);
        if (dirReady(s, intD)) return intD;
        if (extBaseDir != null) { File extD = new File(extBaseDir, key); if (dirReady(s, extD)) return extD; }
        return intD;
    }
    public File ggufFile(String key) { ModelSpec s = find(key); return (s == null) ? null : new File(modelDir(key), s.files[0].name); }
    public boolean isReady(String key) {
        ModelSpec s = find(key);
        return dirReady(s, new File(baseDir, key)) || (extBaseDir != null && dirReady(s, new File(extBaseDir, key)));
    }
    public boolean isDownloading(String key) { return cancels.containsKey(key); }
    public void cancel(String key) { AtomicBoolean b = cancels.get(key); if (b != null) b.set(true); }

    private void wipeDir(File d) {
        if (d == null || !d.exists()) return;
        File[] fs = d.listFiles(); if (fs != null) for (File f : fs) f.delete();
        d.delete();
    }
    public void delete(String key) { cancel(key); wipeDir(new File(baseDir, key)); if (extBaseDir != null) wipeDir(new File(extBaseDir, key)); }

    public String backupToDownloads(Context ctx, String key) throws Exception {
        File src = ggufFile(key);
        if (src == null || !src.exists()) throw new FileNotFoundException("Model file not found.");
        String outName = key.equals("qwen15b") ? "hakim2.5-1.5b-q4_k_m.gguf"
                       : key.equals("qwen05b") ? "hakim2.5-0.5b-q4_k_m.gguf"
                       : key.equals("hymt3") ? "hy-mt3-1.8b-iq3_s.gguf" : src.getName();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, outName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/RealChatModels");
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IOException("Could not create Downloads entry.");
            try (InputStream in = new FileInputStream(src); OutputStream out = ctx.getContentResolver().openOutputStream(uri)) {
                byte[] buf = new byte[131072]; int n; while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
            cv.clear(); cv.put(MediaStore.Downloads.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, cv, null, null);
            return "Download/RealChatModels/" + outName;
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "RealChatModels");
            dir.mkdirs(); File dst = new File(dir, outName);
            try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[131072]; int n; while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
            return dst.getAbsolutePath();
        }
    }

    private HttpURLConnection openRedirects(String urlStr, long start) throws Exception {
        String cur = urlStr;
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false); c.setConnectTimeout(25000); c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "RealChatAndroid/1.2");
            if (start > 0) c.setRequestProperty("Range", "bytes=" + start + "-");
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location"); c.disconnect();
                if (loc == null) throw new IOException("Bad redirect");
                cur = new URL(new URL(cur), loc).toString(); continue;
            }
            return c;
        }
        throw new IOException("Too many redirects");
    }

    public void download(final String key, final Listener li) {
        final ModelSpec s = find(key);
        if (s == null || cancels.containsKey(key)) return;
        final AtomicBoolean stop = new AtomicBoolean(false);
        cancels.put(key, stop);
        pool.execute(() -> {
            try {
                File d = new File(baseDir, key); d.mkdirs(); long baseDone = 0;
                for (FileSpec fs : s.files) {
                    File dest = new File(d, fs.name);
                    if (dest.exists() && dest.length() >= fs.minOk) { baseDone += dest.length(); continue; }
                    File part = new File(d, fs.name + ".part"); long existing = part.exists() ? part.length() : 0;
                    HttpURLConnection c = openRedirects(fs.url, existing);
                    int code = c.getResponseCode();
                    if (code == 416 && part.exists()) { c.disconnect(); part.renameTo(dest); baseDone += dest.length(); continue; }
                    if (code != 200 && code != 206) { c.disconnect(); throw new IOException("HTTP " + code); }
                    boolean append = (code == 206); if (!append) existing = 0;
                    long t0 = System.currentTimeMillis(), lastEmit = 0, got = existing; byte[] buf = new byte[65536];
                    try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part, append)) {
                        int n; while ((n = in.read(buf)) != -1) {
                            if (stop.get()) throw new InterruptedException("Paused");
                            out.write(buf, 0, n); got += n; long now = System.currentTimeMillis();
                            if (now - lastEmit >= 250) {
                                lastEmit = now; long ov = baseDone + got;
                                double secs = Math.max(0.1, (now - t0) / 1000.0);
                                double kbps = ((got - existing) / 1024.0) / secs;
                                int pct = (int) Math.min(99, (ov * 100L) / Math.max(1L, s.total));
                                li.onProgress(key, pct, ov / 1048576.0, s.total / 1048576.0, kbps);
                            }
                        }
                    } finally { c.disconnect(); }
                    if (dest.exists()) dest.delete(); part.renameTo(dest); baseDone += dest.length();
                }
                li.onProgress(key, 100, baseDone / 1048576.0, baseDone / 1048576.0, 0);
                li.onDone(key);
            } catch (InterruptedException ie) { li.onError(key, "Paused. Tap Download to resume."); }
            catch (Exception ex) { li.onError(key, String.valueOf(ex.getMessage())); }
            finally { cancels.remove(key); }
        });
    }
}
