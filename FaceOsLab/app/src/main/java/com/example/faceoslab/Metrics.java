package com.example.faceoslab;

import android.os.SystemClock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

final class Metrics {
    static final class Sample {
        final long id, sensor, callback;
        final Pipeline.Config config;
        int cameraTid, aiTid, mainPid, remotePid, remoteTid;
        long queued, started, detectNs, cropNs, padNs, identityNs, finished, displayed;
        long ipcSent, ipcStart, ipcEnd, ipcReceived;
        int faceCount = -1;
        float score = -1, rawLive = -1, stableLive = -1, similarity = -1;
        float runnerUp = -2, threshold = -1, minimumGap = -1;
        boolean gallery;
        String outcome = "error";
        Sample(long id, long sensor, Pipeline.Config config) {
            this.id = id;
            this.sensor = sensor;
            this.config = config;
            this.callback = SystemClock.elapsedRealtimeNanos();
        }
        String csv() {
            return String.format(Locale.US,
                    "%d,%s,%d,%d,%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.5f,%.5f,%.5f,%.5f,%d,%.5f,%.5f,%.5f,%b\n",
                    id, config.remote() ? "dual" : "single", config.threads(), config.capacity(),
                    config.int8() ? "int8" : "fp32", outcome, mainPid, remotePid, cameraTid, aiTid,
                    remoteTid, sensor, callback, queued, started, detectNs, cropNs, padNs, identityNs,
                    finished, displayed, ipcSent, ipcStart, ipcEnd, ipcReceived,
                    score, rawLive, stableLive, similarity, faceCount, runnerUp, threshold, minimumGap, gallery);
        }
    }

    static final String HEADER = "id,process_mode,ort_threads,inflight_limit,recognizer_precision,outcome,main_pid,remote_pid,"
            + "camera_tid,ai_tid,remote_tid,sensor_ns,callback_ns,queued_ns,started_ns,detect_ns,crop_ns,"
            + "pad_ns,identity_ns,finished_ns,displayed_ns,ipc_send_ns,ipc_server_start_ns,"
            + "ipc_server_end_ns,ipc_reply_ns,det_score,p_live_raw,p_live_stable,cosine,face_count,"
            + "runner_up_cosine,accept_threshold,minimum_gap,lfw_gallery\n";

    final AtomicLong processed = new AtomicLong();
    final AtomicLong dropped = new AtomicLong();
    final AtomicLong errors = new AtomicLong();
    private static final int MAX_SAMPLES = 12000;
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();

    synchronized void record(Sample row) {
        if (samples.size() == MAX_SAMPLES) samples.removeFirst();
        samples.addLast(row);
    }

    synchronized List<Sample> snapshot() { return new ArrayList<>(samples); }

    synchronized float[] recentLatenciesMs(int limit) {
        if (limit <= 0 || samples.isEmpty()) return new float[0];
        List<Float> reversed = new ArrayList<>(Math.min(limit, samples.size()));
        var it = samples.descendingIterator();
        while (it.hasNext() && reversed.size() < limit) {
            Sample row = it.next();
            if ("dropped".equals(row.outcome) || "cancelled".equals(row.outcome)) continue;
            if (row.displayed > row.callback && row.callback > 0) {
                reversed.add((float) ms(row.displayed - row.callback));
            }
        }
        float[] result = new float[reversed.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = reversed.get(result.length - 1 - i);
        }
        return result;
    }

    synchronized String recent() {
        long cutoff = SystemClock.elapsedRealtimeNanos() - 5_000_000_000L;
        List<Long> latency = new ArrayList<>();
        List<Long> waiting = new ArrayList<>();
        long sum = 0;
        int count = 0, losses = 0;
        for (Sample row : samples) {
            if (row.callback < cutoff) continue;
            if ("dropped".equals(row.outcome)) losses++;
            else if (row.displayed > 0) {
                long ns = row.displayed - row.callback;
                latency.add(ns);
                sum += ns;
                if (row.started >= row.queued && row.queued > 0) waiting.add(row.started - row.queued);
                if (!"error".equals(row.outcome)) count++;
            }
        }
        String base = String.format(Locale.CHINA, "近 5 秒  %.1f FPS  ·  应用丢帧 %d", count / 5.0, losses);
        if (latency.isEmpty()) return base;
        return base + String.format(Locale.CHINA,
                "\n端到端 n=%d  平均 %.1f  P50 %.1f  P95 %.1f ms\n排队 P50 %.1f  P95 %.1f ms",
                latency.size(), ms(sum) / latency.size(), percentile(latency, .50),
                percentile(latency, .95), percentile(waiting, .50), percentile(waiting, .95));
    }

    static double ms(long ns) { return ns / 1_000_000.0; }

    private static double percentile(List<Long> values, double fraction) {
        if (values.isEmpty()) return 0;
        Collections.sort(values);
        return ms(values.get((int) Math.ceil(values.size() * fraction) - 1));
    }
}
