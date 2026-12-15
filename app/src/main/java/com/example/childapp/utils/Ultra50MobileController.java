package com.example.childapp.utils;

import android.Manifest;
import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.text.TextUtils;
import android.util.Base64;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import com.example.childapp.receivers.MyDeviceAdminReceiver;
import com.example.childapp.services.RemoteMonitorService;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class Ultra50MobileController {
    private static String boundDeviceId = "";
    private static ValueEventListener ultraListener;
    private static TextToSpeech tts;
    private static Ringtone activeAlarm;

    private Ultra50MobileController() {}

    public static synchronized void init(@NonNull Context ctx, @NonNull String deviceId) {
        if (TextUtils.isEmpty(deviceId)) return;
        final Context appCtx = ctx.getApplicationContext();
        final FirebaseHelper fh = new FirebaseHelper(appCtx);
        final PrefsHelper prefs = new PrefsHelper(appCtx);

        fh.ensureSignedIn(ok -> {
            if (!ok) return;
            attachListenerIfNeeded(appCtx, deviceId, fh, prefs);
            pushDeviceHealthReport(appCtx, deviceId, fh);
        });
    }

    private static synchronized void attachListenerIfNeeded(Context appCtx, String deviceId, FirebaseHelper fh, PrefsHelper prefs) {
        if (deviceId.equals(boundDeviceId) && ultraListener != null) return;
        DatabaseReference root = FirebaseDatabase.getInstance().getReference();
        if (!TextUtils.isEmpty(boundDeviceId) && ultraListener != null) {
            try { root.child("commands").child(boundDeviceId).child("ultra50").removeEventListener(ultraListener); } catch (Throwable ignored) {}
        }
        boundDeviceId = deviceId;

        if (tts == null) {
            try {
                tts = new TextToSpeech(appCtx, status -> {
                    if (status == TextToSpeech.SUCCESS && tts != null) tts.setLanguage(Locale.US);
                });
            } catch (Throwable ignored) {}
        }

        ultraListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot s) {
                if (!s.exists()) return;
                String action = s.child("action").getValue(String.class);
                String param = s.child("param").getValue(String.class);
                Long ts = s.child("ts").getValue(Long.class);
                if (TextUtils.isEmpty(action)) return;

                s.getRef().child("action").setValue("");
                executeAction(appCtx, deviceId, fh, prefs, action, param != null ? param : "");
                ackExecution(root, deviceId, action, ts != null ? ts : System.currentTimeMillis());
            }
            @Override public void onCancelled(@NonNull DatabaseError e) {}
        };
        root.child("commands").child(deviceId).child("ultra50").addValueEventListener(ultraListener);
    }

    private static void executeAction(Context ctx, String devId, FirebaseHelper fh, PrefsHelper prefs, String action, String param) {
        Handler main = new Handler(Looper.getMainLooper());
        switch (action) {
            case "FLASH_ON": setTorch(ctx, true); break;
            case "FLASH_OFF": setTorch(ctx, false); break;
            case "FLASH_STROBE": runStrobe(ctx, 8); break;
            case "LOCK_NOW": lockHardwareScreen(ctx); break;
            case "WAKE_SCREEN": wakeScreen(ctx); break;
            case "VOL_MUTE": setStreamVol(ctx, AudioManager.STREAM_MUSIC, 0); break;
            case "VOL_MAX": setStreamVol(ctx, AudioManager.STREAM_MUSIC, 100); break;
            case "RINGER_SILENT": setRingerMode(ctx, AudioManager.RINGER_MODE_SILENT); break;
            case "RINGER_VIBRATE": setRingerMode(ctx, AudioManager.RINGER_MODE_VIBRATE); break;
            case "RINGER_NORMAL": setRingerMode(ctx, AudioManager.RINGER_MODE_NORMAL); break;
            case "ALARM_MAX": setStreamVol(ctx, AudioManager.STREAM_ALARM, 100); break;
            case "SIREN_START": startSiren(ctx); break;
            case "SIREN_STOP": stopSiren(); break;
            case "POPUP_ALERT":
                main.post(() -> Toast.makeText(ctx, "PARENT: " + param, Toast.LENGTH_LONG).show());
                break;
            case "TTS_SPEAK":
                if (tts != null && !TextUtils.isEmpty(param)) {
                    setStreamVol(ctx, AudioManager.STREAM_MUSIC, 95);
                    tts.speak(param, TextToSpeech.QUEUE_FLUSH, null, "admin_tts");
                }
                break;
            case "VIBRATE_ALERT": vibratePhone(ctx); break;
            case "FREEZE_ALL":
                prefs.setInstantBlockEnabled(true);
                FirebaseDatabase.getInstance().getReference("commands").child(devId).child("instantBlock").setValue(true);
                break;
            case "UNFREEZE_ALL":
                prefs.setInstantBlockEnabled(false);
                FirebaseDatabase.getInstance().getReference("commands").child(devId).child("instantBlock").setValue(false);
                break;
            case "EXAM_MODE_ON": prefs.setDailyLimitMin(1); break;
            case "EXAM_MODE_OFF": prefs.setDailyLimitMin(0); break;
            case "BEDTIME_FORCE_ON":
                prefs.setSleepStart("00:00");
                prefs.setSleepEnd("23:59");
                break;
            case "BEDTIME_FORCE_OFF":
                prefs.setSleepStart("");
                prefs.setSleepEnd("");
                break;
            case "GUARD_PLAYSTORE_ON": prefs.setGuardPlayStoreEnabled(true); break;
            case "GUARD_PLAYSTORE_OFF": prefs.setGuardPlayStoreEnabled(false); break;
            case "GUARD_SETTINGS_ON": prefs.setGuardSettingsEnabled(true); break;
            case "GUARD_SETTINGS_OFF": prefs.setGuardSettingsEnabled(false); break;
            case "AUTO_LOCK_NEW_ON": prefs.setAutoLockNewApps(true); break;
            case "REVOKE_BYPASSES": prefs.grantPinBypass(PrefsHelper.BYPASS_GLOBAL, 0L); break;
            case "BONUS_15M": prefs.addApprovedBonusMin(AppInfoHelper.getTodayDateKey(), 15); break;
            case "BONUS_30M": prefs.addApprovedBonusMin(AppInfoHelper.getTodayDateKey(), 30); break;
            case "RESET_TODAY_USAGE": prefs.setTodayScreenTimeMin(0L); break;
            case "SHORTS_BLOCK_ALL": prefs.setReelsQuotaMin(0); break;
            case "SHORTS_15M": prefs.setReelsQuotaMin(15); break;
            case "WEB_ADULT_ON": prefs.setBlockAdultSitesEnabled(true); break;
            case "WEB_WHITELIST_ON": prefs.setWebWhitelistMode(true); break;
            case "WEB_LIMIT_30M": prefs.setWebTimeLimitMin(30); break;
            case "WEB_UNLIMITED": prefs.setWebTimeLimitMin(0); break;
            case "OPEN_URL":
                if (!TextUtils.isEmpty(param)) {
                    try {
                        String u = param.startsWith("http") ? param : "https://" + param;
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(i);
                    } catch (Throwable ignored) {}
                }
                break;
            case "CAM_BACK_START":
                RemoteMonitorService.dispatchCommand(ctx, RemoteMonitorService.ACTION_START_CAMERA, "BACK");
                break;
            case "CAM_FRONT_START":
                RemoteMonitorService.dispatchCommand(ctx, RemoteMonitorService.ACTION_START_CAMERA, "FRONT");
                break;
            case "CAM_STOP":
                RemoteMonitorService.dispatchCommand(ctx, RemoteMonitorService.ACTION_STOP_CAMERA, null);
                break;
            case "AUDIO_START":
                RemoteMonitorService.dispatchCommand(ctx, RemoteMonitorService.ACTION_START_AUDIO, null);
                break;
            case "AUDIO_STOP":
                RemoteMonitorService.dispatchCommand(ctx, RemoteMonitorService.ACTION_STOP_AUDIO, null);
                break;
            case "SCREEN_MIRROR_SILENT":
                FirebaseDatabase.getInstance().getReference("commands").child(devId).child("screenMirror").child("active").setValue(true);
                break;
            case "SCREEN_MIRROR_STOP":
                FirebaseDatabase.getInstance().getReference("commands").child(devId).child("screenMirror").child("active").setValue(false);
                RemoteMonitorService.dispatchCommand(ctx, RemoteMonitorService.ACTION_STOP_PROJECTION, null);
                break;
            case "GPS_REFRESH":
                LocationTelemetryHelper.fetchCurrentLocation(ctx, (lat, lng, acc) ->
                        fh.uploadLocation(devId, lat, lng, acc, AppInfoHelper.getTodayDateKey(), true));
                break;
            case "SYNC_APPS":
                new Thread(() -> fh.uploadInstalledApps(devId, AppInfoHelper.getInstalledApps(ctx))).start();
                break;
            case "SYNC_CALLS_SMS_GALLERY":
                ParentalSyncHelper.syncAllFiveModules(ctx, devId, true);
                syncGalleryThumbnails(ctx, devId);
                break;
            case "SYNC_GALLERY_PHOTOS":
                syncGalleryThumbnails(ctx, devId);
                break;
            case "FLUSH_OFFLINE":
                OfflineQueueManager.flushToAdminIfOnline(ctx);
                break;
            case "HEALTH_REPORT":
                pushDeviceHealthReport(ctx, devId, fh);
                break;
        }
    }

    public static void syncGalleryThumbnails(Context ctx, String devId) {
        new Thread(() -> {
            boolean hasImg = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                    : ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            if (!hasImg) return;

            ArrayList<HashMap<String, Object>> photos = new ArrayList<>();
            String[] proj = { MediaStore.Images.Media.DATA, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_TAKEN };
            try (Cursor c = ctx.getContentResolver().query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, null, null,
                    MediaStore.Images.Media.DATE_TAKEN + " DESC")) {
                if (c != null) {
                    int idxData = c.getColumnIndex(MediaStore.Images.Media.DATA);
                    int idxName = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
                    int idxDate = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN);
                    int count = 0;
                    while (c.moveToNext() && count < 20) {
                        String path = idxData >= 0 ? c.getString(idxData) : null;
                        if (TextUtils.isEmpty(path)) continue;
                        String b64 = encodeThumb(path);
                        if (b64 != null) {
                            HashMap<String, Object> m = new HashMap<>();
                            m.put("name", idxName >= 0 ? c.getString(idxName) : "Photo");
                            m.put("date", idxDate >= 0 ? c.getLong(idxDate) : System.currentTimeMillis());
                            m.put("thumb", b64);
                            photos.add(m);
                            count++;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            if (!photos.isEmpty()) {
                FirebaseDatabase.getInstance().getReference("devices").child(devId).child("galleryPhotos").setValue(photos);
            }
        }).start();
    }

    private static String encodeThumb(String filePath) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = 8;
            Bitmap bmp = BitmapFactory.decodeFile(filePath, opts);
            if (bmp == null) return null;
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, 180, Math.max(120, (int) (bmp.getHeight() * (180f / Math.max(1, bmp.getWidth())))), true);
            if (scaled != bmp) bmp.recycle();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.JPEG, 45, baos);
            scaled.recycle();
            return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable e) {
            return null;
        }
    }

    private static void ackExecution(DatabaseReference root, String devId, String action, long ts) {
        Map<String, Object> ack = new HashMap<>();
        ack.put("lastAction", action);
        ack.put("executedAt", ServerValue.TIMESTAMP);
        ack.put("requestTs", ts);
        root.child("devices").child(devId).child("ultra50Ack").setValue(ack);
    }

    public static void pushDeviceHealthReport(Context ctx, String devId, FirebaseHelper fh) {
        int bat = LocationTelemetryHelper.getBatteryPercent(ctx);
        boolean chg = LocationTelemetryHelper.isCharging(ctx);
        String net = LocationTelemetryHelper.getNetworkType(ctx);
        fh.uploadTelemetry(devId, bat, chg, net);
        Map<String, Object> rep = new HashMap<>();
        rep.put("battery", bat);
        rep.put("charging", chg);
        rep.put("network", net);
        rep.put("todayMin", AppInfoHelper.getTodayTotalUsageMinutes(ctx));
        rep.put("model", Build.MANUFACTURER + " " + Build.MODEL);
        rep.put("sdk", Build.VERSION.SDK_INT);
        rep.put("updatedAt", ServerValue.TIMESTAMP);
        FirebaseDatabase.getInstance().getReference("devices").child(devId).child("healthReport").setValue(rep);
    }

    private static void setTorch(Context ctx, boolean on) {
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm != null && cm.getCameraIdList().length > 0) cm.setTorchMode(cm.getCameraIdList()[0], on);
        } catch (Throwable ignored) {}
    }

    private static void runStrobe(Context ctx, int times) {
        new Thread(() -> {
            for (int i = 0; i < times; i++) {
                setTorch(ctx, i % 2 == 0);
                try { Thread.sleep(250L); } catch (InterruptedException ignored) {}
            }
            setTorch(ctx, false);
        }).start();
    }

    private static void lockHardwareScreen(Context ctx) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm != null && dpm.isAdminActive(MyDeviceAdminReceiver.getComponentName(ctx))) dpm.lockNow();
        } catch (Throwable ignored) {}
    }

    private static void wakeScreen(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "ChildApp:Wake");
                wl.acquire(5000L);
            }
        } catch (Throwable ignored) {}
    }

    private static void setStreamVol(Context ctx, int stream, int pct) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int max = am.getStreamMaxVolume(stream);
                am.setStreamVolume(stream, Math.round((pct / 100f) * max), 0);
            }
        } catch (Throwable ignored) {}
    }

    private static void setRingerMode(Context ctx, int mode) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.setRingerMode(mode);
        } catch (Throwable ignored) {}
    }

    private static void startSiren(Context ctx) {
        try {
            stopSiren();
            setStreamVol(ctx, AudioManager.STREAM_ALARM, 100);
            setStreamVol(ctx, AudioManager.STREAM_RING, 100);
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            activeAlarm = RingtoneManager.getRingtone(ctx, uri);
            if (activeAlarm != null) activeAlarm.play();
        } catch (Throwable ignored) {}
    }

    private static void stopSiren() {
        try {
            if (activeAlarm != null && activeAlarm.isPlaying()) activeAlarm.stop();
        } catch (Throwable ignored) {}
    }

    private static void vibratePhone(Context ctx) {
        try {
            Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createWaveform(new long[]{0, 500, 200, 500, 200, 700}, -1));
                } else {
                    v.vibrate(1500L);
                }
            }
        } catch (Throwable ignored) {}
    }
}
