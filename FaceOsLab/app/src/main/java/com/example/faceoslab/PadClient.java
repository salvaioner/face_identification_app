package com.example.faceoslab;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

final class PadClient {
    private record Reply(float live, String error, int pid, int tid, long start, long end, long received) {}

    private static final int MAX_EVENTS = 5;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger replies = new Messenger(new Handler(Looper.getMainLooper(), this::onMessage));
    private final ConcurrentHashMap<Long, CompletableFuture<Reply>> pending = new ConcurrentHashMap<>();
    private final ArrayDeque<String> events = new ArrayDeque<>();
    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong lastRtt = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private volatile Messenger remote;
    volatile String status = "未连接";
    volatile int pid, tid, pss;
    private boolean enabled, bound, loggedConnected;
    private final Runnable retry = this::rebind;

    PadClient(Context context) { this.context = context.getApplicationContext(); }

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (!enabled || !bound) return;
            main.removeCallbacks(retry);
            remote = new Messenger(binder);
            status = "已连接";
            try {
                Message message = Message.obtain(null, PadService.HELLO);
                message.replyTo = replies;
                remote.send(message);
            } catch (RemoteException error) {
                disconnected("握手失败");
            }
        }
        @Override public void onServiceDisconnected(ComponentName name) { disconnected("服务已断开"); }
        @Override public void onBindingDied(ComponentName name) { disconnected("绑定失效"); }
        @Override public void onNullBinding(ComponentName name) { disconnected("服务绑定失败"); }
    };

    void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        if (enabled) rebind();
        else {
            main.removeCallbacks(retry);
            logEvent("切回单进程，已解绑服务");
            disconnect("未连接");
            unbind();
        }
    }

    private void disconnected(String reason) {
        int oldPid = pid;
        logEvent(reason + (oldPid > 0 ? " (旧PID " + oldPid + ")" : "") + "，等待重连");
        disconnect(reason + "，等待重连");
        if (enabled) {
            main.removeCallbacks(retry);
            main.postDelayed(retry, 900);
        }
    }

    private void disconnect(String reason) {
        remote = null;
        loggedConnected = false;
        pid = tid = pss = 0;
        status = reason;
        pending.forEach((id, reply) -> reply.completeExceptionally(new IOException(reason)));
    }

    private void unbind() {
        if (!bound) return;
        context.unbindService(connection);
        bound = false;
    }

    private void rebind() {
        if (!enabled) return;
        unbind();
        status = "正在绑定";
        logEvent("绑定 :inference 服务");
        bound = context.bindService(new Intent(context, PadService.class),
                connection, Context.BIND_AUTO_CREATE);
        if (!bound) disconnected("无法绑定服务");
    }

    boolean isConnected() { return remote != null; }
    long requests() { return requests.get(); }
    long failures() { return failures.get(); }
    long lastRtt() { return lastRtt.get(); }

    float infer(long id, int threads, byte[] crop, Metrics.Sample sample) throws Exception {
        CompletableFuture<Reply> reply = new CompletableFuture<>();
        pending.put(id, reply);
        Messenger target = remote;
        try {
            if (target == null) throw new IOException(status);
            Message message = Message.obtain(null, PadService.INFER);
            Bundle data = new Bundle();
            data.putLong("id", id);
            data.putInt("threads", threads);
            data.putByteArray("crop", crop);
            sample.ipcSent = SystemClock.elapsedRealtimeNanos();
            data.putLong("sent", sample.ipcSent);
            message.setData(data);
            message.replyTo = replies;
            requests.incrementAndGet();
            target.send(message);
            Reply received = reply.get(3000, TimeUnit.MILLISECONDS);
            sample.ipcStart = received.start();
            sample.ipcEnd = received.end();
            sample.ipcReceived = received.received();
            sample.remotePid = received.pid();
            sample.remoteTid = received.tid();
            if (received.error() != null) throw new IOException(received.error());
            return received.live();
        } catch (TimeoutException error) {
            failures.incrementAndGet();
            main.post(() -> { if (remote == target) disconnected("活体服务请求超时"); });
            throw new IOException("活体服务请求超时（3 秒）", error);
        } catch (ExecutionException error) {
            failures.incrementAndGet();
            throw new IOException(error.getCause().getMessage(), error.getCause());
        } catch (IOException | RemoteException error) {
            failures.incrementAndGet();
            throw error;
        } finally {
            pending.remove(id);
        }
    }

    private boolean onMessage(Message message) {
        if (message.what != PadService.DONE && message.what != PadService.HELLO) return false;
        Bundle result = message.getData();
        if (remote == null) return true;
        CompletableFuture<Reply> reply = pending.get(result.getLong("id"));
        if (message.what == PadService.DONE && reply == null) return true;
        long now = SystemClock.elapsedRealtimeNanos();
        pid = result.getInt("pid");
        tid = result.getInt("tid");
        if (message.what == PadService.HELLO && !loggedConnected && pid > 0) {
            loggedConnected = true;
            logEvent("已连接 (PID " + pid + ", TID " + tid + ")");
        }
        if (message.what == PadService.DONE) {
            lastRtt.set(now - result.getLong("sent"));
            pss = result.getInt("pss");
            String error = result.getString("error");
            reply.complete(new Reply(result.getFloat("live"), error, pid, tid,
                    result.getLong("serverStart"), result.getLong("serverEnd"), now));
            Log.d("FaceLab", "IPC id=" + result.getLong("id") + " pid=" + pid
                    + " sendNs=" + result.getLong("sent") + " replyNs=" + now
                    + " status=" + (error == null ? "ok" : "error"));
        }
        return true;
    }

    void crashForExperiment() {
        Messenger target = remote;
        if (target == null) return;
        logEvent("故障注入：终止推理进程 (PID " + pid + ")");
        try {
            target.send(Message.obtain(null, PadService.CRASH));
        } catch (RemoteException error) {
            disconnected("故障注入时服务已断开");
        }
    }

    private synchronized void logEvent(String detail) {
        if (events.size() == MAX_EVENTS) events.removeFirst();
        events.addLast(LocalTime.now().format(TIME_FMT) + "  " + detail);
    }

    synchronized String recentEvents() {
        if (events.isEmpty()) return "暂无 IPC 事件";
        return String.join("\n", events);
    }
}
