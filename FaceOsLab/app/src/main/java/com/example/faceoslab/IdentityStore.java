package com.example.faceoslab;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class IdentityStore {
    private static final float DUPLICATE = .60f;
    static final int DIMENSIONS = 512;
    static final int GALLERY_COUNT = 5727;
    static final float ACCEPTANCE = .52f;
    static final float MINIMUM_GAP = .06f;
    static final float GALLERY_ACCEPTANCE = .412f;
    static final float GALLERY_MINIMUM_GAP = 0f;
    private static final String GALLERY_ENABLED = "lfw_gallery_enabled";
    private final Context context;
    private final SharedPreferences preferences;
    private volatile Map<String, float[]> fp32;
    private volatile Map<String, float[]> int8;
    private volatile List<Template> gallery;
    private volatile boolean galleryEnabled;

    private record Template(String name, float[] vector) {}
    record Match(String name, float score, float runnerUp, float threshold, float minimumGap) {
        boolean accepted() {
            return name != null && score >= threshold
                    && (runnerUp < -1 || score - runnerUp >= minimumGap);
        }
        String decision() {
            if (name == null) return "当前模型下没有可用模板";
            if (score < threshold) return "最高相似度低于阈值";
            if (!accepted()) return "前两名分差不足";
            return "通过身份匹配";
        }
    }

    IdentityStore(Context context) {
        this.context = context.getApplicationContext();
        preferences = this.context.getSharedPreferences("face_templates_edgeface_v1", Context.MODE_PRIVATE);
        reloadLocal();
        galleryEnabled = preferences.getBoolean(GALLERY_ENABLED, true);
    }

    private static String prefix(boolean int8) { return int8 ? "int8/" : "fp32/"; }

    boolean galleryEnabled() { return galleryEnabled; }

    void setGalleryEnabled(boolean enabled) {
        galleryEnabled = enabled;
        preferences.edit().putBoolean(GALLERY_ENABLED, enabled).apply();
    }

    private void reloadLocal() {
        Map<String, float[]> fp32 = new HashMap<>();
        Map<String, float[]> int8 = new HashMap<>();
        for (var item : preferences.getAll().entrySet()) {
            String key = item.getKey();
            boolean isInt8 = key.startsWith(prefix(true));
            if ((!isInt8 && !key.startsWith(prefix(false))) || !(item.getValue() instanceof String)) continue;
            try {
                byte[] encoded = Base64.decode((String) item.getValue(), Base64.DEFAULT);
                if (encoded.length != DIMENSIONS * Float.BYTES) continue;
                ByteBuffer input = ByteBuffer.wrap(encoded);
                float[] vector = new float[DIMENSIONS];
                for (int i = 0; i < DIMENSIONS; i++) vector[i] = input.getFloat();
                (isInt8 ? int8 : fp32).put(key.substring(prefix(isInt8).length()), FaceModels.normalize(vector));
            } catch (IllegalArgumentException ignored) {
                // Skip a corrupted local entry.
            }
        }
        this.fp32 = fp32;
        this.int8 = int8;
    }

    private synchronized List<Template> loadGallery() throws IOException {
        if (gallery != null) return gallery;
        List<Template> loaded = new ArrayList<>(GALLERY_COUNT);
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(
                context.getAssets().open("gallery/edgeface-fp32.bin")))) {
            if (input.readInt() != 0x46474c31 || input.readInt() != DIMENSIONS
                    || input.readInt() != GALLERY_COUNT || input.readInt() != 0) {
                throw new IOException("内置 FP32 模板库格式错误");
            }
            for (int i = 0; i < GALLERY_COUNT; i++) {
                byte[] bytes = new byte[input.readUnsignedShort()];
                input.readFully(bytes);
                String name = new String(bytes, StandardCharsets.UTF_8);
                float[] vector = new float[DIMENSIONS];
                for (int j = 0; j < DIMENSIONS; j++) vector[j] = input.readFloat();
                loaded.add(new Template(name, vector));
            }
            if (input.read() != -1) throw new IOException("内置 FP32 模板库长度错误");
        } catch (IOException error) {
            Log.e("FaceLab", "Could not load bundled FP32 gallery", error);
            throw new IOException("无法读取内置 FP32 模板库", error);
        }
        gallery = loaded;
        return loaded;
    }

    private static float cosine(float[] left, float[] right) {
        float sum = 0;
        for (int i = 0; i < DIMENSIONS; i++) sum += left[i] * right[i];
        return sum;
    }

    Match match(float[] query, boolean int8, boolean useGallery) throws IOException {
        Map<String, float[]> local = int8 ? this.int8 : fp32;
        String name = null;
        float best = -2, second = -2;
        for (var item : local.entrySet()) {
            float score = cosine(query, item.getValue());
            if (score > best) {
                second = best;
                best = score;
                name = item.getKey();
            } else if (score > second) {
                second = score;
            }
        }
        useGallery = useGallery && !int8;
        if (useGallery) {
            List<Template> bundled = gallery;
            if (bundled == null) bundled = loadGallery();
            for (Template template : bundled) {
                if (local.containsKey(template.name())) continue;
                float score = cosine(query, template.vector());
                if (score > best) {
                    second = best;
                    best = score;
                    name = template.name();
                } else if (score > second) {
                    second = score;
                }
            }
        }
        return new Match(name, best, second,
                useGallery ? GALLERY_ACCEPTANCE : ACCEPTANCE,
                useGallery ? GALLERY_MINIMUM_GAP : MINIMUM_GAP);
    }

    synchronized String enroll(String name, float[] embedding, boolean int8) {
        if (embedding.length != DIMENSIONS) return "特征向量维度错误";
        String key = prefix(int8) + name;
        if (preferences.contains(key)) return "此名称已注册，请先删除原模板";
        for (var item : (int8 ? this.int8 : fp32).entrySet()) {
            if (cosine(embedding, item.getValue()) >= DUPLICATE) {
                return "此人脸已与本机模板「" + item.getKey() + "」匹配";
            }
        }
        ByteBuffer encoded = ByteBuffer.allocate(embedding.length * 4);
        for (float v : embedding) encoded.putFloat(v);
        if (!preferences.edit().putString(key, Base64.encodeToString(encoded.array(), Base64.NO_WRAP)).commit()) {
            return "保存失败";
        }
        reloadLocal();
        return "已注册「" + name + "」";
    }

    List<String> names(boolean int8) {
        List<String> names = new ArrayList<>((int8 ? this.int8 : fp32).keySet());
        Collections.sort(names);
        return names;
    }

    int count(boolean int8) {
        return (int8 ? this.int8 : fp32).size();
    }

    synchronized boolean delete(String name, boolean int8) {
        if (!preferences.edit().remove(prefix(int8) + name).commit()) return false;
        reloadLocal();
        return true;
    }

    synchronized int clearAll(boolean int8) {
        String prefix = prefix(int8);
        SharedPreferences.Editor editor = preferences.edit();
        int removed = 0;
        for (String key : preferences.getAll().keySet()) {
            if (key.startsWith(prefix)) {
                editor.remove(key);
                removed++;
            }
        }
        if (removed == 0 || !editor.commit()) return 0;
        reloadLocal();
        return removed;
    }
}
