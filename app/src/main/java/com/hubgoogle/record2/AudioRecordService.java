package com.hubgoogle.record2;

import android.Manifest;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.IBinder;
import java.io.File;

public class AudioRecordService extends Service {
    public static final String START = "com.hubgoogle.record2.audio.START";
    public static final String STOP = "com.hubgoogle.record2.audio.STOP";
    public static volatile boolean running = false;
    // The recording service and library share this process; after process death this is
    // null and an abandoned disk fragment becomes manageable, but never playable.
    private static volatile File activePartial;

    static boolean isWriting(File file) { return file.equals(activePartial); }

    private MediaRecorder recorder;
    private File pendingFile;
    private File completedFile;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!START.equals(intent.getAction()) || running) return START_NOT_STICKY;
        if (!Notifications.sensorsAllowed(this)) {
            Store.event(this, "audio_denied", "visible stop notification unavailable");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!PlatformCompat.hasPermission(this, Manifest.permission.RECORD_AUDIO)) {
            Store.event(this, "audio_denied", "microphone permission absent");
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(101, Notifications.activeWithStop(this, "Record2 正在錄音", "點擊停止可儲存音檔",
                        AudioRecordService.class, STOP, 201),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(101, Notifications.activeWithStop(this, "Record2 正在錄音", "點擊停止可儲存音檔",
                        AudioRecordService.class, STOP, 201));
            }
            completedFile = Store.newFile(this, "audio", ".m4a");
            pendingFile = new File(completedFile.getPath() + ".partial");
            activePartial = pendingFile;
            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioEncodingBitRate(128000);
            recorder.setAudioSamplingRate(44100);
            recorder.setOutputFile(pendingFile.getAbsolutePath());
            recorder.prepare();
            recorder.start();
            running = true;
            Store.event(this, "audio_started", completedFile.getName());
        } catch (Exception ex) {
            Store.event(this, "audio_error", ex.getClass().getSimpleName() + ": " + ex.getMessage());
            releaseRecorder(false);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void releaseRecorder(boolean save) {
        boolean finished = false;
        MediaRecorder previous = recorder;
        recorder = null;
        if (previous != null) {
            try {
                if (save && running) {
                    previous.stop();
                    finished = true;
                }
            } catch (RuntimeException ex) {
                Store.event(this, "audio_error", "Recorder stop failed: " + ex.getMessage());
            } finally {
                try { previous.reset(); } catch (RuntimeException ignored) {}
                try { previous.release(); } catch (RuntimeException ignored) {}
            }
        }
        running = false;
        if (finished && pendingFile != null && completedFile != null && pendingFile.length() > 0 &&
                !completedFile.exists() && pendingFile.renameTo(completedFile)) {
            Store.event(this, "audio_saved", completedFile.getName());
        } else if (pendingFile != null && pendingFile.isFile()) {
            // Preserve written bytes after interruption or a failed rename; these are not
            // validated recordings and are never presented as playable audio.
            Store.event(this, "audio_incomplete", pendingFile.getName());
        }
        activePartial = null;
        pendingFile = null;
        completedFile = null;
    }

    @Override public void onDestroy() {
        releaseRecorder(true);
        super.onDestroy();
    }
}
