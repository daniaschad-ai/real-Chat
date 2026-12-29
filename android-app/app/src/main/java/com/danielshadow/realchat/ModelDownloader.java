package com.danielshadow.realchat;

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
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Map<String, AtomicBoolean> cancels = new ConcurrentHashMap<>();
    public final List<ModelSpec> catalog = new ArrayList<>();

    public ModelDownloader(File dir) {
        baseDir = dir;
        baseDir.mkdirs();
        catalog.add(new ModelSpec(
            "qwen15b",
            "Qwen2.5-1.5B-Instruct (Q4_K_M)",
            "Primary offline chat & 3-level thinking engine (llama.cpp)",
            "1.12 GB",
            new FileSpec[]{
                new FileSpec(
                    "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
                    "qwen2.5-1.5b-instruct-q4_k_m.gguf", 1117000000L, 50000000L)
            }
        ));
        catalog.add(new ModelSpec(
            "qwen05b",
            "Qwen2.5-0.5B-Instruct (Q4_K_M)",
            "Lightweight fast offline chat backup",
            "~400 MB",
            new FileSpec[]{
                new FileSpec(
                    "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
                    "qwen2.5-0.5b-instruct-q4_k_m.gguf", 400000000L, 50000000L)
            }
        ));
        catalog.add(new ModelSpec(
            "nllb600m",
            "NLLB-200-distilled-600M (Ref Pack)",
            "Cached from your Python reference; offline Android translate uses Qwen2.5 (no CTranslate2 AAR)",
            "~631 MB",
            new FileSpec[]{
                new FileSpec("https://huggingface.co/mydubber-org/nllb-200-distilled-600M-ct2-int8/resolve/main/config.json", "config.json", 1000L, 100L),
                new FileSpec("https://huggingface.co/mydubber-org/nllb-200-distilled-600M-ct2-int8/resolve/main/shared_vocabulary.json", "shared_vocabulary.json", 3300000L, 100000L),
                new FileSpec("https://huggingface.co/mydubber-org/nllb-200-distilled-600M-ct2-int8/resolve/main/sentencepiece.bpe.model", "sentencepiece.bpe.model", 4850000L, 100000L),
                new FileSpec("https://huggingface.co/mydubber-org/nllb-200-distilled-600M-ct2-int8/resolve/main/model.bin", "model.bin", 623000000L, 100000000L)
            }
        ));
        catalog.add(new ModelSpec(
            "rapidocr",
            "RapidOCR ONNX Pack (PP-OCRv4)",
            "Runs on-device via ONNX Runtime (plus bundled offline ML Kit fallback)",
            "~15.7 MB",
            new FileSpec[]{
                new FileSpec("https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx", "ch_PP-OCRv4_det_infer.onnx", 4750000L, 1000000L),
                new FileSpec("https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx", "ch_PP-OCRv4_rec_infer.onnx", 10900000L, 1000000L),
                new FileSpec("https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/ppocr/utils/ppocr_keys_v1.txt", "ppocr_keys_v1.txt", 26250L, 5000L)
            }
        ));
    }

    public ModelSpec find(String key) {
        for (ModelSpec s : catalog) if (s.key.equals(key)) return s;
        return null;
    }
    public File modelDir(String key) { return new File(baseDir, key); }
    public File ggufFile(String key) {
        ModelSpec s = find(key);
        return (s == null) ? null : new File(modelDir(key), s.files[0].name);
    }
    public boolean isReady(String key) {
        ModelSpec s = find(key);
        if (s == null) return false;
        File d = modelDir(key);
        for (FileSpec f : s.files) {
            File tf = new File(d, f.name);
            if (!tf.exists() || tf.length() < f.minOk) return false;
        }
        return true;
    }
    public boolean isDownloading(String key) { return cancels.containsKey(key); }
    public void cancel(String key) { AtomicBoolean b = cancels.get(key); if (b != null) b.set(true); }
    public void delete(String key) {
        cancel(key);
        File d = modelDir(key);
        if (d.exists()) {
            File[] fs = d.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            d.delete();
        }
    }

    private HttpURLConnection openRedirects(String urlStr, long start) throws Exception {
        String cur = urlStr;
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(25000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "RealChatAndroid/1.0");
            if (start > 0) c.setRequestProperty("Range", "bytes=" + start + "-");
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Bad redirect");
                cur = new URL(new URL(cur), loc).toString();
                continue;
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
                File d = modelDir(key);
                d.mkdirs();
                long baseDone = 0;
                for (FileSpec fs : s.files) {
                    File dest = new File(d, fs.name);
                    if (dest.exists() && dest.length() >= fs.minOk) { baseDone += dest.length(); continue; }
                    File part = new File(d, fs.name + ".part");
                    long existing = part.exists() ? part.length() : 0;
                    HttpURLConnection c = openRedirects(fs.url, existing);
                    int code = c.getResponseCode();
                    if (code == 416 && part.exists()) {
                        c.disconnect();
                        part.renameTo(dest);
                        baseDone += dest.length();
                        continue;
                    }
                    if (code != 200 && code != 206) {
                        c.disconnect();
                        throw new IOException("HTTP " + code);
                    }
                    boolean append = (code == 206);
                    if (!append) existing = 0;
                    long t0 = System.currentTimeMillis(), lastEmit = 0, got = existing;
                    byte[] buf = new byte[65536];
                    try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part, append)) {
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            if (stop.get()) throw new InterruptedException("Paused");
                            out.write(buf, 0, n);
                            got += n;
                            long now = System.currentTimeMillis();
                            if (now - lastEmit >= 250) {
                                lastEmit = now;
                                long ov = baseDone + got;
                                double secs = Math.max(0.1, (now - t0) / 1000.0);
                                double kbps = ((got - existing) / 1024.0) / secs;
                                int pct = (int) Math.min(99, (ov * 100L) / Math.max(1L, s.total));
                                li.onProgress(key, pct, ov / 1048576.0, s.total / 1048576.0, kbps);
                            }
                        }
                    } finally {
                        c.disconnect();
                    }
                    if (dest.exists()) dest.delete();
                    part.renameTo(dest);
                    baseDone += dest.length();
                }
                li.onProgress(key, 100, baseDone / 1048576.0, baseDone / 1048576.0, 0);
                li.onDone(key);
            } catch (InterruptedException ie) {
                li.onError(key, "Paused. Tap Download to resume.");
            } catch (Exception ex) {
                li.onError(key, String.valueOf(ex.getMessage()));
            } finally {
                cancels.remove(key);
            }
        });
    }
}
