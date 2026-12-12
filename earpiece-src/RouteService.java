package com.saif.earpiece;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.graphics.drawable.Icon;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcelable;
import android.os.SystemClock;

import java.util.List;

/**
 * Version 1.6.
 *
 * Method 1 (the one that works on this phone) puts the phone into
 * MODE_IN_COMMUNICATION so that every app's sound comes out of the call
 * earpiece. The catch, documented by Android ("Voice call + ordinary app":
 * a voice call is active when AudioManager.getMode() is MODE_IN_COMMUNICATION,
 * the call always receives the input audio and an ordinary app gets silence),
 * is that while that mode is held no other app can record. That is why
 * WhatsApp voice notes failed.
 *
 * So the call mode is now held only while some other app is actually playing
 * sound. When nothing is playing the service steps out of the call mode and
 * the microphone is free for WhatsApp. A recording that starts while the
 * routing is on releases it immediately, and the user can release it by hand
 * for two minutes from the app or the notification.
 */
public final class RouteService extends Service {

    public static final String ACTION_STOP = "com.saif.earpiece.action.STOP";
    public static final String ACTION_PAUSE = "com.saif.earpiece.action.PAUSE";
    public static final String EXTRA_PAUSE_MS = "pause_ms";

    private static final String CHANNEL = "route";
    static final int NOTIF_ID = 1;

    public static final String PREFS = "earpiece";
    public static final String KEY_GAIN = "gain_percent";
    public static final int DEFAULT_GAIN = 180;

    private static final int KNEE = 26000;
    /** How long the call mode is kept after the sound stops, so short gaps do not flap. */
    private static final long GRACE_MS = 700L;
    private static final long POLL_MS = 600L;

    /** 0 = off, 1 = routing through the earpiece, 2 = on but the mic is free, 3 = mic freed by hand. */
    public static volatile int state = 0;
    public static volatile boolean running = false;

    private AudioManager am;
    private NotificationManager nm;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private volatile float gain = 1.8f;
    private volatile boolean captureMode;
    private volatile boolean engaged;
    private volatile boolean run;

    private AudioTrack keepAlive;
    private AudioRecord rec;
    private AudioTrack track;
    private MediaProjection proj;
    private int savedMusic;
    private boolean volSaved;

    private AudioManager.AudioPlaybackCallback playCb;
    private AudioManager.AudioRecordingCallback recCb;

    private long lastPlaybackAt;
    private long micFreeUntil;
    private boolean prevRec;
    private boolean modeOwned;
    private boolean leavePending;
    private boolean recRelease;
    private boolean configsSeen;
    private int blindEngages;
    private int lastNotifState = -1;

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            try {
                poll();
            } catch (Throwable t) {
                // never let one bad poll kill the watchdog
            }
            if (running) {
                handler.postDelayed(poller, POLL_MS);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Route", NotificationManager.IMPORTANCE_LOW));
        }
        loadGain();
    }

    private void loadGain() {
        try {
            gain = Math.max(1.0f, Math.min(3.0f, getSharedPreferences(PREFS, 0).getInt(KEY_GAIN, DEFAULT_GAIN) / 100.0f));
        } catch (Throwable t) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_PAUSE.equals(intent.getAction())) {
            if (!running) {
                // nothing is routing, so there is nothing to pause
                stopSelf();
                return START_NOT_STICKY;
            }
            long ms = intent.getLongExtra(EXTRA_PAUSE_MS, 120000L);
            if (ms < 5000L) {
                ms = 5000L;
            }
            micFreeUntil = SystemClock.elapsedRealtime() + ms;
            setEngaged(false);
            state = 3;
            updateNotification(true);
            handler.removeCallbacks(poller);
            handler.postDelayed(poller, POLL_MS);
            return START_STICKY;
        }

        captureMode = intent != null && intent.hasExtra("data");
        loadGain();

        Notification n = buildNotification(state);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, 32);
        } else {
            startForeground(NOTIF_ID, n);
        }
        running = true;
        lastNotifState = -1;

        if (captureMode) {
            // No call mode here on purpose: this method plays the sound itself, so it
            // can send it to the earpiece per track and leave the phone out of call mode.
            state = 1;
            startCapture(intent);
            updateNotification(true);
            return START_STICKY;
        }

        startWatchdogs();
        handler.removeCallbacks(poller);
        handler.post(poller);
        return START_STICKY;
    }

    private void startWatchdogs() {
        try {
            if (playCb == null) {
                playCb = new AudioManager.AudioPlaybackCallback() {
                    @Override
                    public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> list) {
                        handler.removeCallbacks(poller);
                        handler.post(poller);
                    }
                };
                am.registerAudioPlaybackCallback(playCb, handler);
            }
        } catch (Throwable t) {
            playCb = null;
        }
        try {
            if (recCb == null) {
                recCb = new AudioManager.AudioRecordingCallback() {
                    @Override
                    public void onRecordingConfigChanged(List<AudioRecordingConfiguration> list) {
                        handler.removeCallbacks(poller);
                        handler.post(poller);
                    }
                };
                am.registerAudioRecordingCallback(recCb, handler);
            }
        } catch (Throwable t) {
            recCb = null;
        }
    }

    private void poll() {
        if (!running || captureMode) {
            return;
        }
        long now = SystemClock.elapsedRealtime();

        if (externalCall()) {
            // Another app is in a call (Gemini voice, a WhatsApp call, a phone call).
            // Drop our silent track and touch nothing: the mode and the route are theirs.
            if (engaged) {
                engaged = false;
                stopKeepAlive();
                leavePending = modeOwned;
            }
            state = 4;
            updateNotification(false);
            return;
        }
        if (leavePending) {
            leaveComm();
            modeOwned = false;
            leavePending = false;
        }

        boolean playing = otherPlaying();
        if (playing) {
            configsSeen = true;
        }
        boolean rec = otherRecording();

        // A recording that starts while we are holding the call mode: let go now and
        // keep letting go until that recording has finished.
        if (engaged && rec && !prevRec) {
            recRelease = true;
        }
        if (!rec) {
            recRelease = false;
        }
        prevRec = rec;

        if (playing) {
            lastPlaybackAt = now;
        }

        boolean want = playing || (now - lastPlaybackAt) < GRACE_MS;

        // If the playback list never names another app but the system says music is
        // playing, believe the system: engage, and if that keeps happening stop
        // trusting the list and stay engaged like 1.5 did.
        if (!want && !engaged && !rec && now >= micFreeUntil && am.isMusicActive()) {
            want = true;
            blindEngages++;
            if (blindEngages >= 2) {
                lastPlaybackAt = now + 3600000L;
            }
        }
        if (playing) {
            blindEngages = 0;
        }

        if (recRelease || now < micFreeUntil) {
            want = false;
        }

        setEngaged(want);
        state = engaged ? 1 : (now < micFreeUntil ? 3 : 2);
        updateNotification(false);
    }

    private boolean otherPlaying() {
        try {
            List<AudioPlaybackConfiguration> list = am.getActivePlaybackConfigurations();
            if (list == null) {
                return false;
            }
            for (int i = 0; i < list.size(); i++) {
                AudioPlaybackConfiguration c = list.get(i);
                if (c == null) {
                    continue;
                }
                AudioAttributes a = c.getAudioAttributes();
                if (a != null
                        && a.getUsage() == AudioAttributes.USAGE_MEDIA
                        && a.getContentType() == AudioAttributes.CONTENT_TYPE_SONIFICATION) {
                    continue; // our own silent keep-alive track
                }
                if (a != null && a.getUsage() == AudioAttributes.USAGE_VOICE_COMMUNICATION) {
                    continue; // a call or a voice session, never ours to route
                }
                return true; // the list only holds players that are running right now
            }
        } catch (Throwable t) {
        }
        return false;
    }

    private boolean otherRecording() {
        try {
            List<AudioRecordingConfiguration> list = am.getActiveRecordingConfigurations();
            if (list == null) {
                return false;
            }
            for (int i = 0; i < list.size(); i++) {
                AudioRecordingConfiguration c = list.get(i);
                if (c == null) {
                    continue;
                }
                int src = c.getClientAudioSource();
                // our own capture, a real phone call, and always-on hotword listeners
                if (src == MediaRecorder.AudioSource.REMOTE_SUBMIX) {
                    continue;
                }
                if (src == MediaRecorder.AudioSource.VOICE_UPLINK
                        || src == MediaRecorder.AudioSource.VOICE_DOWNLINK
                        || src == MediaRecorder.AudioSource.VOICE_CALL) {
                    continue;
                }
                if (src == 1999) {
                    continue;
                }
                return true;
            }
        } catch (Throwable t) {
        }
        return false;
    }

    private void setEngaged(boolean want) {
        if (want == engaged) {
            return;
        }
        if (want) {
            if (externalCall()) {
                return;
            }
            enterComm();
            modeOwned = true;
            startKeepAlive();
            engaged = true;
        } else {
            engaged = false;
            stopKeepAlive();
            if (modeOwned) {
                if (externalCall()) {
                    leavePending = true; // let the other app finish its call first
                } else {
                    leaveComm();
                    modeOwned = false;
                }
            }
        }
    }

    /** True when some other app is in a call and the audio mode is not ours to touch. */
    private boolean externalCall() {
        try {
            int mode = am.getMode();
            if (mode == AudioManager.MODE_IN_CALL) {
                return true;
            }
            if (mode == AudioManager.MODE_IN_COMMUNICATION && !modeOwned) {
                return true;
            }
            List<AudioRecordingConfiguration> list = am.getActiveRecordingConfigurations();
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    AudioRecordingConfiguration c = list.get(i);
                    if (c == null) {
                        continue;
                    }
                    int src = c.getClientAudioSource();
                    if (src == MediaRecorder.AudioSource.VOICE_COMMUNICATION
                            || src == MediaRecorder.AudioSource.VOICE_CALL) {
                        if (modeOwned && c.isClientSilenced()) {
                            // Our own call mode is what is blocking this capture, so it is
                            // a recorder we should let go of, not somebody else's call.
                            continue;
                        }
                        return true;
                    }
                }
            }
        } catch (Throwable t) {
        }
        return false;
    }

    private AudioDeviceInfo earpiece() {
        try {
            AudioDeviceInfo[] devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            if (devices != null) {
                for (int i = 0; i < devices.length; i++) {
                    if (devices[i].getType() == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                        return devices[i];
                    }
                }
            }
        } catch (Throwable t) {
        }
        return null;
    }

    private void enterComm() {
        try {
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            am.setSpeakerphoneOn(false);
            if (Build.VERSION.SDK_INT >= 31) {
                List<AudioDeviceInfo> devices = am.getAvailableCommunicationDevices();
                if (devices != null) {
                    for (int i = 0; i < devices.size(); i++) {
                        if (devices.get(i).getType() == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                            am.setCommunicationDevice(devices.get(i));
                            break;
                        }
                    }
                }
            }
        } catch (Throwable t) {
        }
    }

    private void leaveComm() {
        try {
            am.setMode(AudioManager.MODE_NORMAL);
            if (Build.VERSION.SDK_INT >= 31) {
                am.clearCommunicationDevice();
            }
        } catch (Throwable t) {
        }
    }

    private void raiseVolume() {
        try {
            if (!volSaved) {
                savedMusic = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                volSaved = true;
            }
            am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
        } catch (Throwable t) {
        }
    }

    private void restoreVolume() {
        if (volSaved) {
            volSaved = false;
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusic, 0);
            } catch (Throwable t) {
            }
        }
    }

    private String titleFor(int s) {
        if (s == 1) {
            return "الصوت في سماعة المكالمات";
        }
        if (s == 3) {
            return "الميكروفون سايب (إيقاف مؤقت)";
        }
        if (s == 4) {
            return "مكالمة شغالة — التطبيق واقف على جنب";
        }
        return "الميكروفون سايب — مستني صوت";
    }

    private Notification buildNotification(int s) {
        PendingIntent stop = PendingIntent.getBroadcast(this, 11,
                new Intent(this, StopReceiver.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause = PendingIntent.getBroadcast(this, 12,
                new Intent(this, StopReceiver.class).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setContentTitle(titleFor(s))
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                        "سيب المايك ٢ د", pause).build())
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                        "وقّف", stop).build());
        return b.build();
    }

    private void updateNotification(boolean force) {
        int s = state;
        if (!force && s == lastNotifState) {
            return;
        }
        lastNotifState = s;
        try {
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification(s));
            }
        } catch (Throwable t) {
        }
    }

    private void startCapture(Intent intent) {
        try {
            Parcelable extra = intent.getParcelableExtra("data");
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            if (extra == null || mpm == null) {
                return;
            }
            proj = mpm.getMediaProjection(intent.getIntExtra("code", 0), (Intent) extra);
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(44100)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();
            AudioPlaybackCaptureConfiguration cfg = new AudioPlaybackCaptureConfiguration.Builder(proj)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            final int buf = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 4;
            rec = new AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(cfg)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(buf)
                    .build();
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(44100)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(buf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            AudioDeviceInfo ear = earpiece();
            if (ear != null) {
                track.setPreferredDevice(ear);
            }
            rec.startRecording();
            track.play();
            run = true;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] b = new byte[buf];
                    while (run && rec != null && track != null) {
                        int n = rec.read(b, 0, buf);
                        if (n > 0) {
                            amplify(b, n, gain);
                            track.write(b, 0, n);
                        }
                    }
                }
            }).start();
        } catch (Throwable t) {
        }
    }

    static void amplify(byte[] buf, int len, float f) {
        if (f <= 1.001f) {
            return;
        }
        for (int i = 0; i + 1 < len; i += 2) {
            int v = (int) (((short) ((buf[i] & 0xff) | (buf[i + 1] << 8))) * f);
            if (v > KNEE) {
                int o = v - KNEE;
                v = KNEE + (o * 6767) / (o + 6767);
            } else if (v < -KNEE) {
                int o = (-v) - KNEE;
                v = -(((o * 6767) / (o + 6767)) + KNEE);
            }
            buf[i] = (byte) (v & 0xff);
            buf[i + 1] = (byte) ((v >> 8) & 0xff);
        }
    }

    private void startKeepAlive() {
        if (keepAlive != null) {
            return;
        }
        try {
            final int buf = AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            keepAlive = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(8000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(buf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            keepAlive.play();
            run = true;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] b = new byte[buf];
                    while (run && keepAlive != null) {
                        try {
                            keepAlive.write(b, 0, buf);
                        } catch (Throwable t) {
                            return;
                        }
                    }
                }
            }).start();
        } catch (Throwable t) {
            keepAlive = null;
        }
    }

    private void stopKeepAlive() {
        AudioTrack k = keepAlive;
        keepAlive = null;
        run = false;
        if (k != null) {
            try {
                k.pause();
                k.flush();
                k.stop();
                k.release();
            } catch (Throwable t) {
            }
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        state = 0;
        handler.removeCallbacks(poller);
        run = false;
        try {
            if (recCb != null) {
                am.unregisterAudioRecordingCallback(recCb);
            }
        } catch (Throwable t) {
        }
        recCb = null;
        try {
            if (playCb != null) {
                am.unregisterAudioPlaybackCallback(playCb);
            }
        } catch (Throwable t) {
        }
        playCb = null;
        try {
            if (rec != null) {
                rec.stop();
                rec.release();
            }
        } catch (Throwable t) {
        }
        rec = null;
        try {
            if (track != null) {
                track.stop();
                track.release();
            }
        } catch (Throwable t) {
        }
        track = null;
        stopKeepAlive();
        try {
            if (proj != null) {
                proj.stop();
            }
        } catch (Throwable t) {
        }
        proj = null;
        try {
            if (am != null && modeOwned && !externalCall()) {
                am.setMode(AudioManager.MODE_NORMAL);
                if (Build.VERSION.SDK_INT >= 31) {
                    am.clearCommunicationDevice();
                }
            }
        } catch (Throwable t) {
        }
        modeOwned = false;
        restoreVolume();
        try {
            stopForeground(true);
        } catch (Throwable t) {
        }
        try {
            if (nm != null) {
                nm.cancel(NOTIF_ID);
            }
        } catch (Throwable t) {
        }
        super.onDestroy();
    }
}
