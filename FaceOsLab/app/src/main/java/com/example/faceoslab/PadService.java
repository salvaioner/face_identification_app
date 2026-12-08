package com.example.faceoslab;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.Trace;
import android.util.Log;

public final class PadService extends Service {
    static final int INFER = 1, DONE = 2, CRASH = 3, HELLO = 4;
    private HandlerThread thread;
    private Handler worker;
    private Messenger messenger;
    private FaceModels models;
    private int activeThreads;
    private long lastPssSample;
    private int pssKb;

    @Override public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("face-pad");
        thread.start();
        worker = new Handler(thread.getLooper(), this::handle);
        messenger = new Messenger(worker);
    }

    @Override public IBinder onBind(Intent intent) { return messenger.getBinder(); }

    private boolean handle(Message message) {
        if (message.what == CRASH) {
            Process.killProcess(Process.myPid());
            return true;
        }
        if (message.what != INFER && message.what != HELLO) return false;
        Bundle input = message.getData();
        Bundle result = new Bundle();
        result.putInt("pid", Process.myPid());
        result.putInt("tid", Process.myTid());
        result.putLong("id", input.getLong("id"));
        result.putLong("sent", input.getLong("sent"));
        result.putLong("serverStart", SystemClock.elapsedRealtimeNanos());
        if (message.what == INFER) {
            Trace.beginSection("FaceLab.pad.remote");
            try {
                int count = input.getInt("threads");
                if (models == null || count != activeThreads) {
                    if (models != null) models.close();
                    models = new FaceModels(getApplicationContext(), count, true);
                    activeThreads = count;
                }
                result.putFloat("live", models.liveProbability(input.getByteArray("crop")));
            } catch (Exception | LinkageError error) {
                result.putString("error", error.getMessage() == null
                        ? error.getClass().getSimpleName() : error.getMessage());
            } finally {
                Trace.endSection();
            }
        }
        result.putLong("serverEnd", SystemClock.elapsedRealtimeNanos());
        if (message.what == INFER) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastPssSample >= 1500) {
                pssKb = (int) Math.min(Integer.MAX_VALUE, android.os.Debug.getPss());
                lastPssSample = now;
            }
            result.putInt("pss", pssKb);
        }
        if (message.replyTo != null) {
            Message reply = Message.obtain(null, message.what == INFER ? DONE : HELLO);
            reply.setData(result);
            try {
                message.replyTo.send(reply);
            } catch (RemoteException error) {
                Log.w("FaceLab", "主进程已断开", error);
            }
        }
        return true;
    }

    @Override public void onDestroy() {
        worker.post(() -> {
            if (models != null) models.close();
            thread.quitSafely();
        });
        super.onDestroy();
    }
}
