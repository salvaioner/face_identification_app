package com.example.faceoslab;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class IdentityStore {
    // OpenCV Zoo SFace cosine reference on LFW. Recalibrate with consented phone data.
    static final float ACCEPT = .363f;
    private static final int DIMENSIONS = 128;
    private final SharedPreferences preferences;

    record Match(String name, float score) {}

    IdentityStore(Context context) {
        preferences = context.getSharedPreferences("face_templates_v1", Context.MODE_PRIVATE);
    }

    private static String prefix(boolean int8) { return int8 ? "int8/" : "fp32/"; }

    Match match(float[] query, boolean int8) {
        String prefix = prefix(int8);
        float best = -2;
        String name = null;
        for (var item : preferences.getAll().entrySet()) {
            if (!item.getKey().startsWith(prefix) || !(item.getValue() instanceof String)) continue;
            try {
                byte[] encoded = Base64.decode((String) item.getValue(), Base64.DEFAULT);
                if (encoded.length != query.length * 4) continue;
                ByteBuffer input = ByteBuffer.wrap(encoded);
                float current = 0;
                for (float x : query) current += x * input.getFloat();
                if (current > best) {
                    best = current;
                    name = item.getKey().substring(prefix.length());
                }
            } catch (IllegalArgumentException ignored) {
                // Skip a corrupted local entry.
            }
        }
        return new Match(name, best);
    }

    synchronized String enroll(String name, float[] embedding, boolean int8) {
        if (embedding.length != DIMENSIONS) return "特征向量维度错误";
        String key = prefix(int8) + name;
        if (preferences.contains(key)) return "此名称已注册，请先删除原模板";
        Match previous = match(embedding, int8);
        if (previous.name() != null && previous.score() >= ACCEPT) {
            return "此人脸已与「" + previous.name() + "」匹配";
        }
        ByteBuffer encoded = ByteBuffer.allocate(embedding.length * 4);
        for (float v : embedding) encoded.putFloat(v);
        return preferences.edit().putString(key, Base64.encodeToString(encoded.array(), Base64.NO_WRAP))
                .commit() ? "已注册「" + name + "」" : "保存失败";
    }

    List<String> names(boolean int8) {
        String prefix = prefix(int8);
        List<String> names = new ArrayList<>();
        for (String key : preferences.getAll().keySet()) {
            if (key.startsWith(prefix)) names.add(key.substring(prefix.length()));
        }
        Collections.sort(names);
        return names;
    }

    synchronized int count(boolean int8) {
        return names(int8).size();
    }

    synchronized boolean delete(String name, boolean int8) {
        return preferences.edit().remove(prefix(int8) + name).commit();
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
        return removed > 0 && editor.commit() ? removed : 0;
    }
}
