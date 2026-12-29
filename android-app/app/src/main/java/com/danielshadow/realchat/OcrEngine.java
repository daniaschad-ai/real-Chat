package com.danielshadow.realchat;

import ai.onnxruntime.*;
import android.graphics.*;
import android.media.ExifInterface;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.*;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.io.*;
import java.nio.FloatBuffer;
import java.util.*;

public class OcrEngine {
    public static class Result {
        public final String text, engine;
        public Result(String t, String e) { text = t; engine = e; }
    }

    private static OrtEnvironment env;
    private static OrtSession detS, recS;
    private static List<String> dict;

    private static Bitmap loadOriented(String path) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, opts);
        int maxSide = Math.max(opts.outWidth, opts.outHeight), sample = 1;
        while (maxSide / sample > 1600) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        Bitmap bmp = BitmapFactory.decodeFile(path, o2);
        if (bmp == null) return null;
        try {
            int ori = new ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            int deg = (ori == ExifInterface.ORIENTATION_ROTATE_90) ? 90
                    : (ori == ExifInterface.ORIENTATION_ROTATE_180) ? 180
                    : (ori == ExifInterface.ORIENTATION_ROTATE_270) ? 270 : 0;
            if (deg != 0) {
                Matrix m = new Matrix();
                m.postRotate(deg);
                Bitmap r = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                bmp.recycle();
                return r;
            }
        } catch (Exception ignored) {}
        return bmp;
    }

    private static synchronized void ensureOnnx(File dir) throws Exception {
        if (detS != null && recS != null && dict != null) return;
        if (env == null) env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        so.setIntraOpNumThreads(2);
        detS = env.createSession(new File(dir, "ch_PP-OCRv4_det_infer.onnx").getAbsolutePath(), so);
        recS = env.createSession(new File(dir, "ch_PP-OCRv4_rec_infer.onnx").getAbsolutePath(), so);
        dict = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(new File(dir, "ppocr_keys_v1.txt")), "UTF-8"))) {
            String ln;
            while ((ln = br.readLine()) != null) dict.add(ln);
        }
    }

    private static String runRapidOnnx(Bitmap orig, File dir) throws Exception {
        ensureOnnx(dir);
        int ow = orig.getWidth(), oh = orig.getHeight();
        float sc = Math.min(1f, 640f / Math.max(ow, oh));
        int nw = Math.max(32, ((int) (ow * sc) / 32) * 32);
        int nh = Math.max(32, ((int) (oh * sc) / 32) * 32);
        Bitmap db = Bitmap.createScaledBitmap(orig, nw, nh, true);
        int[] px = new int[nw * nh];
        db.getPixels(px, 0, nw, 0, 0, nw, nh);
        db.recycle();

        FloatBuffer fb = FloatBuffer.allocate(3 * nw * nh);
        int hw = nw * nh;
        float[] mean = {0.485f, 0.456f, 0.406f}, std = {0.229f, 0.224f, 0.225f};
        for (int i = 0; i < hw; i++) {
            int c = px[i];
            fb.put(i, ((c & 255) / 255f - mean[0]) / std[0]);
            fb.put(hw + i, (((c >> 8) & 255) / 255f - mean[1]) / std[1]);
            fb.put(2 * hw + i, (((c >> 16) & 255) / 255f - mean[2]) / std[2]);
        }

        String dIn = detS.getInputNames().iterator().next();
        float[][] prob;
        try (OnnxTensor t = OnnxTensor.createTensor(env, fb, new long[]{1, 3, nh, nw});
             OrtSession.Result r = detS.run(Collections.singletonMap(dIn, t))) {
            prob = ((float[][][][]) r.get(0).getValue())[0][0];
        }

        int ph = prob.length, pw = prob[0].length;
        boolean[] vis = new boolean[ph * pw];
        int[] qx = new int[ph * pw], qy = new int[ph * pw];
        int[] dx = {1, -1, 0, 0}, dy = {0, 0, 1, -1};
        List<int[]> boxes = new ArrayList<>();

        for (int y = 0; y < ph; y++) {
            for (int x = 0; x < pw; x++) {
                if (vis[y * pw + x] || prob[y][x] <= 0.30f) continue;
                int head = 0, tail = 0, minX = x, maxX = x, minY = y, maxY = y;
                qx[tail] = x; qy[tail] = y; tail++;
                vis[y * pw + x] = true;
                while (head < tail) {
                    int cx = qx[head], cy = qy[head]; head++;
                    if (cx < minX) minX = cx;
                    if (cx > maxX) maxX = cx;
                    if (cy < minY) minY = cy;
                    if (cy > maxY) maxY = cy;
                    for (int k = 0; k < 4; k++) {
                        int xx = cx + dx[k], yy = cy + dy[k];
                        if (xx >= 0 && xx < pw && yy >= 0 && yy < ph && !vis[yy * pw + xx] && prob[yy][xx] > 0.30f) {
                            vis[yy * pw + xx] = true;
                            qx[tail] = xx; qy[tail] = yy; tail++;
                        }
                    }
                }
                int bw = maxX - minX + 1, bh = maxY - minY + 1;
                if (tail >= 10 && bw >= 6 && bh >= 4) {
                    int padY = Math.max(2, bh / 3), padX = Math.max(3, bh / 2);
                    int x0 = Math.max(0, (int) ((minX - padX) * (ow / (float) pw)));
                    int y0 = Math.max(0, (int) ((minY - padY) * (oh / (float) ph)));
                    int x1 = Math.min(ow, (int) ((maxX + padX) * (ow / (float) pw)));
                    int y1 = Math.min(oh, (int) ((maxY + padY) * (oh / (float) ph)));
                    if (x1 - x0 > 6 && y1 - y0 > 6) boxes.add(new int[]{x0, y0, x1, y1});
                }
            }
        }
        if (boxes.isEmpty()) return "";

        Collections.sort(boxes, (a, b) -> Integer.compare(a[1], b[1]));
        List<List<int[]>> rows = new ArrayList<>();
        for (int[] bx : boxes) {
            boolean placed = false;
            for (List<int[]> row : rows) {
                int[] ref = row.get(0);
                int minH = Math.min(bx[3] - bx[1], ref[3] - ref[1]);
                int cyA = (bx[1] + bx[3]) / 2, cyB = (ref[1] + ref[3]) / 2;
                if (Math.abs(cyA - cyB) <= Math.max(8, minH * 0.6)) {
                    row.add(bx);
                    placed = true;
                    break;
                }
            }
            if (!placed) {
                List<int[]> nr = new ArrayList<>();
                nr.add(bx);
                rows.add(nr);
            }
        }

        String rIn = recS.getInputNames().iterator().next();
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (List<int[]> row : rows) {
            Collections.sort(row, (a, b) -> Integer.compare(a[0], b[0]));
            StringBuilder line = new StringBuilder();
            for (int[] bx : row) {
                if (count++ >= 48) break;
                int cw = bx[2] - bx[0], ch = bx[3] - bx[1];
                int rw = Math.max(32, Math.min(640, ((int) Math.ceil(cw * 48f / ch) + 7) / 8 * 8));
                Bitmap crop = Bitmap.createBitmap(orig, bx[0], bx[1], cw, ch);
                Bitmap scB = Bitmap.createScaledBitmap(crop, rw, 48, true);
                crop.recycle();
                int[] cpx = new int[rw * 48];
                scB.getPixels(cpx, 0, rw, 0, 0, rw, 48);
                scB.recycle();

                FloatBuffer rfb = FloatBuffer.allocate(3 * rw * 48);
                int rhw = rw * 48;
                for (int i = 0; i < rhw; i++) {
                    int c = cpx[i];
                    rfb.put(i, ((c & 255) / 255f - 0.5f) / 0.5f);
                    rfb.put(rhw + i, (((c >> 8) & 255) / 255f - 0.5f) / 0.5f);
                    rfb.put(2 * rhw + i, (((c >> 16) & 255) / 255f - 0.5f) / 0.5f);
                }

                try (OnnxTensor rt = OnnxTensor.createTensor(env, rfb, new long[]{1, 3, 48, rw});
                     OrtSession.Result rr = recS.run(Collections.singletonMap(rIn, rt))) {
                    float[][] seq = ((float[][][]) rr.get(0).getValue())[0];
                    int prev = 0;
                    StringBuilder seg = new StringBuilder();
                    for (float[] probs : seq) {
                        int best = 0;
                        float bv = probs[0];
                        for (int j = 1; j < probs.length; j++) {
                            if (probs[j] > bv) { bv = probs[j]; best = j; }
                        }
                        if (best != 0 && best != prev) {
                            int idx = best - 1;
                            if (idx >= 0 && idx < dict.size()) seg.append(dict.get(idx));
                            else if (idx == dict.size()) seg.append(" ");
                        }
                        prev = best;
                    }
                    String t = seg.toString().trim();
                    if (!t.isEmpty()) {
                        if (line.length() > 0) line.append(" ");
                        line.append(t);
                    }
                }
            }
            if (line.length() > 0) {
                if (out.length() > 0) out.append('\n');
                out.append(line);
            }
        }
        return out.toString().trim();
    }

    private static String runMlKit(Bitmap bmp) throws Exception {
        TextRecognizer tr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        try {
            Text res = Tasks.await(tr.process(InputImage.fromBitmap(bmp, 0)));
            return res.getText() == null ? "" : res.getText().trim();
        } finally {
            tr.close();
        }
    }

    public static Result recognize(String path, File rapidDir, boolean hasRapid) {
        Bitmap bmp = loadOriented(path);
        if (bmp == null) return new Result("", "Error");
        try {
            if (hasRapid) {
                try {
                    String t = runRapidOnnx(bmp, rapidDir);
                    if (!t.isEmpty()) return new Result(t, "RapidOCR ONNX");
                } catch (Exception ignored) {}
            }
            try {
                String t = runMlKit(bmp);
                if (!t.isEmpty()) return new Result(t, "Offline MLKit");
            } catch (Exception ignored) {}
            return new Result("", hasRapid ? "RapidOCR ONNX" : "Offline MLKit");
        } finally {
            bmp.recycle();
        }
    }
}
