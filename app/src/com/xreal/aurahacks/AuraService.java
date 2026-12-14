package com.xreal.aurahacks;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Core background service:
 *  - Connects to native aura_inputd on 127.0.0.1:19837
 *  - Reads Puck's icm45686 200Hz Gyro + Accel for roll-invariant 3DoF Air Mouse
 *  - Updates spatial TouchpadOverlayView (live fingers + gestures)
 *  - Drives XREAL 3-mode Temple HUD (Brightness / Electrochromic Dimming / Volume)
 */
public class AuraService extends Service implements SensorEventListener {
    private static final String TAG = "AuraHacks.Service";
    private static final String CHANNEL_ID = "aurahacks_svc";
    private static final int NOTIF_ID = 1001;
    private static final int DAEMON_PORT = 19837;

    public static final String ACTION_START = "com.xreal.aurahacks.START";
    public static final String ACTION_SYNC_CONFIG = "com.xreal.aurahacks.SYNC_CONFIG";
    public static final String ACTION_PREVIEW_HUD = "com.xreal.aurahacks.PREVIEW_HUD";
    public static final String ACTION_PREVIEW_TOUCHPAD = "com.xreal.aurahacks.PREVIEW_TOUCHPAD";
    public static final String ACTION_RECENTER_CURSOR = "com.xreal.aurahacks.RECENTER_CURSOR";
    public static final String ACTION_TEST_HAPTIC = "com.xreal.aurahacks.TEST_HAPTIC";
    public static final String ACTION_SET_HAND = "com.xreal.aurahacks.SET_HAND";
    public static final String EXTRA_DISABLE_HAND = "disable_hand";
    public static final String ACTION_SET_HZ = "com.xreal.aurahacks.SET_HZ";
    public static final String EXTRA_HZ_MODE = "hz_mode";
    public static final String ACTION_QUERY_BATT = "com.xreal.aurahacks.QUERY_BATT";
    public static final String ACTION_CAL_WM_HID = "com.xreal.aurahacks.CAL_WM_HID";
    public static final String ACTION_SHOW_CURVE_PANEL = "com.xreal.aurahacks.SHOW_CURVE_PANEL";
    public static final String ACTION_HIDE_CURVE_PANEL = "com.xreal.aurahacks.HIDE_CURVE_PANEL";
    public static final String ACTION_PANEL_GET = "com.xreal.aurahacks.PANEL_GET";
    public static final String ACTION_PANEL_SET = "com.xreal.aurahacks.PANEL_SET";
    public static final String ACTION_PANEL_OV = "com.xreal.aurahacks.PANEL_OV";
    public static final String EXTRA_PANEL_STRENGTH = "panel_strength";
    public static final String EXTRA_PANEL_ASPECT = "panel_aspect";
    public static final String EXTRA_PANEL_SS = "panel_ss";
    public static final String EXTRA_PANEL_OV_KEY = "panel_ov_key";
    public static final String EXTRA_PANEL_OV_VAL = "panel_ov_val";
    public static final String ACTION_STOP = "com.xreal.aurahacks.STOP";

    public static volatile boolean isRunning = false;
    public static volatile boolean isDaemonConnected = false;
    public static volatile String activeGyroName = "未初始化";
    public static volatile String activeHeadGyroName = "未连接";
    public static volatile String lastGestureLabel = "-";
    public static volatile boolean isFlipPaused = false;
    public static volatile boolean isWalkSleeping = false;
    public static volatile boolean isLraHardwareReady = false;
    public static volatile boolean isSfFovHookActive = false;
    public static volatile int livePressure = 0;
    public static volatile int peakPressure = 0;
    public static volatile String batteryTelemetry = "等待 Root 电池数据…";
    public static volatile String wmHidTelemetry = "USB HID 待开启（通过 DP-In 同一根 USB-C 线直控 Mac/PC）";
    public static volatile String activeHzMode = "auto";
    public static volatile PanelState latestPanelState = new PanelState();
    public static volatile Runnable onStatusChanged = null;
    private static final CopyOnWriteArrayList<Runnable> panelListeners = new CopyOnWriteArrayList<>();
    private static volatile AuraService activeInstance = null;

    public static void addPanelListener(Runnable r) {
        if (r != null && !panelListeners.contains(r)) panelListeners.add(r);
    }

    public static void removePanelListener(Runnable r) {
        if (r != null) panelListeners.remove(r);
    }

    public static void requestPanelState(Context ctx) {
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd("PANEL_GET");
        } else if (ctx != null) {
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(ACTION_PANEL_GET);
            try { ctx.startForegroundService(i); } catch (Throwable ignored) {}
        }
    }

    public static void sendPanelGlobal(Context ctx, int strengthPct, float minAspect, float supersample) {
        PanelState next = latestPanelState.copy();
        next.strengthPct = Math.max(0, Math.min(150, strengthPct));
        next.minAspect = minAspect;
        next.supersample = supersample;
        latestPanelState = next;
        String cmd = PanelState.buildPanelSetCmd(strengthPct, minAspect, supersample);
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd(cmd);
        } else if (ctx != null) {
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(ACTION_PANEL_SET);
            i.putExtra(EXTRA_PANEL_STRENGTH, strengthPct);
            i.putExtra(EXTRA_PANEL_ASPECT, minAspect);
            i.putExtra(EXTRA_PANEL_SS, supersample);
            try { ctx.startForegroundService(i); } catch (Throwable ignored) {}
        }
        if (ctx != null) CurvedPanelTileService.requestRefresh(ctx);
    }

    public static void sendPanelOverride(Context ctx, String key, int overrideVal) {
        String cmd = PanelState.buildPanelOvCmd(key, overrideVal);
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd(cmd);
        } else if (ctx != null) {
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(ACTION_PANEL_OV);
            i.putExtra(EXTRA_PANEL_OV_KEY, key);
            i.putExtra(EXTRA_PANEL_OV_VAL, overrideVal);
            try { ctx.startForegroundService(i); } catch (Throwable ignored) {}
        }
    }

    // Empirically measured on XREAL Aura Android XR: 200 REL_X = 0.07396 rad -> 2704 counts/rad
    private static final float HEAD_COUNTS_PER_RAD = 2704.0f;

    private SensorManager sensorManager;
    private Sensor puckGyro;
    private Sensor puckAccel;
    private Sensor puckGameRot;
    private Sensor puckProximity;
    private Sensor headGyro;
    private Sensor headAccel;
    private SensorManager.DynamicSensorCallback dynamicSensorCb;
    private AudioManager audioManager;
    private Vibrator vibrator;
    private OverlayManager overlayManager;
    private CurvedPanelOverlayHost curveOverlayHost;
    private final PanelState.StreamBuilder panelStream = new PanelState.StreamBuilder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Gravity-compensated Air Mouse & Absolute 3DoF Laser Pointer state (Puck IMU)
    private final float[] gravity = new float[]{0f, 0f, 9.81f};
    private boolean hasGravity = false;
    private long lastGyroNs = 0;
    private float accX = 0f, accY = 0f;
    private float accRollMdeg = 0f;
    private final AtomicInteger pendingDx = new AtomicInteger(0);
    private final AtomicInteger pendingDy = new AtomicInteger(0);
    private final AtomicInteger pendingRollMdeg = new AtomicInteger(0);
    private final AtomicInteger latestLaserYawMrad = new AtomicInteger(0);
    private final AtomicInteger latestLaserPitchMrad = new AtomicInteger(0);
    private final AtomicBoolean hasNewLaserPose = new AtomicBoolean(false);
    private boolean hasLastAbsAngle = false;
    private double lastAbsYawRad = 0.0, lastAbsPitchRad = 0.0;
    private float absAccX = 0f, absAccY = 0f;

    // Walking / Dog-Walking Vertical Auto-Sleep & Pocket Proximity state
    private volatile boolean cfgWalkSleep = true;
    private volatile boolean cfgInputV2 = true;
    private volatile boolean cfgRightHanded = true;
    private volatile boolean cfgRollZoom = true;
    private volatile boolean cfgLaserMode = true;
    private volatile boolean proxNear = false;
    private long walkSleepCondSinceMs = 0L;
    private long walkWakeCondSinceMs = 0L;
    private long lastPressUiNotifyMs = 0L;

    // Single-handed wrist-flick / shake-to-recenter detector on 200Hz Puck gyro
    private int lastShakeDir = 0;
    private int shakeReversals = 0;
    private long lastShakePeakMs = 0;
    private long lastShakeTriggerMs = 0;
    private volatile boolean isDraggingNow = false;

    // AuraPointer-inspired Flip-to-Pause & 4-level Click Stabilization state
    private final FlipGesture flipGesture = new FlipGesture();
    private volatile boolean flipHolding = false;
    private static final double[] HOLD_RADIUS = {
            0.0, Math.toRadians(0.13), Math.toRadians(0.32), Math.toRadians(0.65)
    };
    private static final double[] SLOW_RESPONSE_SEC = {0.0, 0.018, 0.036, 0.055};
    private double lagYaw = 0.0, lagPitch = 0.0;
    private double heldYaw = 0.0, heldPitch = 0.0;
    private boolean reanchorAfterTurn = false;
    private long quietNanos = 0L;
    private int prevStabilityLevel = -1;

    // Glasses Head IMU state (for 1:1 eye-locked / edge-drag cursor compensation)
    private final float[] headGravity = new float[]{0f, 9.81f, 0f};
    private boolean hasHeadGravity = false;
    private int headAccelLogCount = 0;
    private int headGyroLogCount = 0;
    private final float[] headGyroBias = new float[]{0f, 0f, 0f};
    private boolean hasHeadBias = false;
    private long lastHeadGyroNs = 0;
    private float headAccX = 0f, headAccY = 0f;
    private final AtomicInteger pendingHeadDx = new AtomicInteger(0);
    private final AtomicInteger pendingHeadDy = new AtomicInteger(0);

    // Cached config for lock-free sensor thread access
    private volatile boolean cfgAirMouse = true;
    private volatile float cfgAirSens = 1.0f;
    private volatile boolean cfgInvX = false;
    private volatile boolean cfgInvY = false;
    private volatile int cfgHeadFollow = 0; // 0=off (default), 1=1:1 eye-locked, 2=edge-drag
    private volatile boolean cfgShakeRecenter = true;
    private volatile boolean cfgFlipPause = true;
    private volatile int cfgStability = 2; // 0=Off, 1=Light, 2=Balanced(default), 3=Strong
    private volatile boolean cfgHandDisabled = false;
    private volatile long lastMouseBounceMs = 0L;

    // Anti-hijack ContentObserver: bounces any hand-mode auto-switch straight back to MOUSE (4)
    private ContentObserver inputPointerObserver;

    // Temple HUD mode (0=Brightness, 1=Dimming, 2=Volume)
    private int templeMode = TempleHudView.MODE_BRIGHTNESS;

    // Socket & IO threads
    private final AtomicBoolean alive = new AtomicBoolean(false);
    private volatile Socket socket;
    private final LinkedBlockingQueue<String> cmdQueue = new LinkedBlockingQueue<>(128);
    private Thread ioThread;
    private Thread gyroFlushThread;

    @Override
    public void onCreate() {
        super.onCreate();
        isRunning = true;
        activeInstance = this;
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        overlayManager = new OverlayManager(this);
        curveOverlayHost = new CurvedPanelOverlayHost(this);

        createNotifChannel();
        startForegroundCompat();
        overlayManager.attachIfAllowed();

        AuraAccessibilityService.onConnectionChanged = () -> {
            if (overlayManager != null) overlayManager.onAccessibilityStateChanged();
            notifyUi();
        };

        inputPointerObserver = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange) {
                if (!cfgHandDisabled) return;
                try {
                    int mode = Settings.System.getInt(getContentResolver(), "input_pointer", 1);
                    // Modes 1(RAYCAST_HANDS), 3(HEAD_WITH_HANDS), 5(EYE_WITH_HANDS), 10(HAND_GESTURE_CONTROL), 11(DIRECT_HANDS)
                    if (mode == 1 || mode == 3 || mode == 5 || mode == 10 || mode == 11) {
                        long now = System.currentTimeMillis();
                        if (now - lastMouseBounceMs >= 220) {
                            lastMouseBounceMs = now;
                            Log.i(TAG, "Blocked auto-switch to hand mode " + mode + " -> re-locking MOUSE (4)");
                            enqueueCmd("LOCK_MOUSE");
                        }
                    }
                } catch (Throwable ignored) {}
            }
        };
        try {
            getContentResolver().registerContentObserver(
                    Settings.System.getUriFor("input_pointer"), false, inputPointerObserver);
        } catch (Throwable t) {
            Log.w(TAG, "registerContentObserver(input_pointer) failed", t);
        }

        // One-time migration: turn off head-follow & persistent debug yellow box so
        // TouchpadOverlayView auto-hides on lift and re-anchors to current 6DoF head pose!
        if (!Prefs.getBool(this, "migrated_v2_no_headfollow", false)) {
            Prefs.putBool(this, "migrated_v2_no_headfollow", true);
            Prefs.putInt(this, Prefs.KEY_HEAD_FOLLOW, 0);
            Prefs.putBool(this, Prefs.KEY_SHOW_BOUNDS, false);
        }
        if (!Prefs.getBool(this, "migrated_v3_input_v2", false)) {
            Prefs.putBool(this, "migrated_v3_input_v2", true);
            Prefs.putBool(this, Prefs.KEY_PUCK_BTN_RECENTER, false);
            Prefs.putBool(this, Prefs.KEY_SHAKE_RECENTER, false);
            Prefs.putBool(this, Prefs.KEY_INPUT_V2, true);
            Prefs.putBool(this, Prefs.KEY_RIGHT_HANDED, true);
            Prefs.putBool(this, Prefs.KEY_HAPTICS_ENABLED, true);
            Prefs.putInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75);
            Prefs.putBool(this, Prefs.KEY_FORCE_PRESS, true);
            Prefs.putInt(this, Prefs.KEY_FORCE_THRESH, 3200);
            Prefs.putBool(this, Prefs.KEY_ROLL_ZOOM, true);
            Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, false);
            Prefs.putBool(this, Prefs.KEY_SF_FOV_CLAMP, false);
            Prefs.putInt(this, Prefs.KEY_SF_FOV_SCALE, 88);
            Prefs.putBool(this, Prefs.KEY_LASER_MODE, false);
            Prefs.putBool(this, Prefs.KEY_LASER_BEAM, false);
            Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, false);
        }
        // One-time safe-default migration: CPM XRMouseDevice bypasses SpaceFlinger MouseDevice::updateState,
        // so 3DoF laser mode & clap_toggle must default OFF so hand cursor & gyro Air Mouse always work!
        if (!Prefs.getBool(this, "migrated_v3_1_safe_defaults", false)) {
            Prefs.putBool(this, "migrated_v3_1_safe_defaults", true);
            Prefs.putBool(this, Prefs.KEY_LASER_MODE, false);
            Prefs.putBool(this, Prefs.KEY_LASER_BEAM, false);
            Prefs.putBool(this, Prefs.KEY_SF_FOV_CLAMP, false);
            Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, false);
            Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, false);
        }

        initSensors();
        reloadCachedPrefs();

        alive.set(true);
        startDaemonThreads();
        notifyUi();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null) ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        reloadCachedPrefs();
        overlayManager.attachIfAllowed();
        overlayManager.updateAirMouseVisual(cfgAirMouse);
        overlayManager.updateInputV2Visual(cfgInputV2, cfgRightHanded, isWalkSleeping);
        overlayManager.updateOverlayConfig(
                Prefs.getBool(this, Prefs.KEY_SHOW_OVERLAY, true),
                Prefs.getBool(this, Prefs.KEY_OVERLAY_ALWAYS, false),
                Prefs.getBool(this, Prefs.KEY_OVERLAY_CENTER, true),
                Prefs.getInt(this, Prefs.KEY_OVERLAY_ALPHA, 58),
                Prefs.getInt(this, Prefs.KEY_OVERLAY_Y_PCT, 78),
                Prefs.getInt(this, Prefs.KEY_EDGE_DEADZONE, 10),
                Prefs.getBool(this, Prefs.KEY_SHOW_BOUNDS, false)
        );
        pushAllConfigToDaemon();

        if (ACTION_PREVIEW_HUD.equals(action)) {
            showCurrentTempleHud();
        } else if (ACTION_PREVIEW_TOUCHPAD.equals(action)) {
            overlayManager.previewTouchpad();
        } else if (ACTION_RECENTER_CURSOR.equals(action)) {
            enqueueCmd("RECENTER_CURSOR");
        } else if (ACTION_TEST_HAPTIC.equals(action)) {
            enqueueCmd("HAPTIC test");
        } else if (ACTION_SET_HAND.equals(action) && intent != null) {
            boolean disable = intent.getBooleanExtra(EXTRA_DISABLE_HAND, false);
            cfgHandDisabled = disable;
            Prefs.putBool(this, Prefs.KEY_HAND_DISABLED, disable);
            enqueueCmd("HAND " + (disable ? 1 : 0));
            overlayManager.showHandMuteToast(disable, false);
            mainHandler.postDelayed(this::notifyUi, 400);
        } else if (ACTION_SET_HZ.equals(action) && intent != null) {
            String hz = intent.getStringExtra(EXTRA_HZ_MODE);
            if (hz != null) {
                activeHzMode = hz;
                Prefs.putString(this, Prefs.KEY_REFRESH_MODE, hz);
                enqueueCmd("HZ " + hz);
                overlayManager.showTempleBanner("刷新率已切换: " + ("auto".equals(hz) ? "Auto (60/72/90Hz)" : hz + " Hz"));
                notifyUi();
            }
        } else if (ACTION_QUERY_BATT.equals(action)) {
            enqueueCmd("BATT_QUERY");
            enqueueCmd("WM_HID " + (Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false) ? 1 : 0));
            enqueueCmd("WM_HID_MODE " + Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0));
            enqueueCmd("WM_HID_QUERY");
        } else if (ACTION_CAL_WM_HID.equals(action)) {
            enqueueCmd("WM_HID_CAL");
        } else if (ACTION_SHOW_CURVE_PANEL.equals(action)) {
            if (curveOverlayHost != null) curveOverlayHost.show();
            enqueueCmd("PANEL_GET");
        } else if (ACTION_HIDE_CURVE_PANEL.equals(action)) {
            if (curveOverlayHost != null) curveOverlayHost.hide();
        } else if (ACTION_PANEL_GET.equals(action)) {
            enqueueCmd("PANEL_GET");
        } else if (ACTION_PANEL_SET.equals(action) && intent != null) {
            int s = intent.getIntExtra(EXTRA_PANEL_STRENGTH, 85);
            float a = intent.getFloatExtra(EXTRA_PANEL_ASPECT, PanelState.ASPECT_16_10);
            float ss = intent.getFloatExtra(EXTRA_PANEL_SS, 2.0f);
            enqueueCmd(PanelState.buildPanelSetCmd(s, a, ss));
        } else if (ACTION_PANEL_OV.equals(action) && intent != null) {
            String k = intent.getStringExtra(EXTRA_PANEL_OV_KEY);
            int v = intent.getIntExtra(EXTRA_PANEL_OV_VAL, -1);
            if (k != null && !k.isEmpty()) {
                enqueueCmd(PanelState.buildPanelOvCmd(k, v));
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        if (activeInstance == this) activeInstance = null;
        isDaemonConnected = false;
        alive.set(false);
        if (curveOverlayHost != null) curveOverlayHost.hide();
        AuraAccessibilityService.onConnectionChanged = null;
        try {
            if (inputPointerObserver != null) {
                getContentResolver().unregisterContentObserver(inputPointerObserver);
            }
        } catch (Throwable ignored) {}
        try {
            if (sensorManager != null) {
                sensorManager.unregisterListener(this);
                if (dynamicSensorCb != null) {
                    sensorManager.unregisterDynamicSensorCallback(dynamicSensorCb);
                }
            }
        } catch (Throwable ignored) {}
        closeSocketQuietly();
        if (overlayManager != null) overlayManager.detach();
        notifyUi();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotifChannel() {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "AuraHacks 后台服务", NotificationManager.IMPORTANCE_LOW);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(ch);
    }

    private void startForegroundCompat() {
        Intent launch = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE);
        Notification notif = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("AuraHacks 运行中")
                .setContentText("空鼠激光 · 触控板叠加层 · 镜框三选一菜单")
                .setSmallIcon(R.drawable.ic_tile_airmouse)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
    }

    private void initSensors() {
        // Explicitly select Puck's onboard TDK icm45686 IMU (never the glasses frame IMU!)
        List<Sensor> gyros = sensorManager.getSensorList(Sensor.TYPE_GYROSCOPE);
        for (Sensor s : gyros) {
            if (s.getName().toLowerCase(Locale.US).contains("icm45686")) {
                puckGyro = s;
                break;
            }
        }
        if (puckGyro == null) puckGyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);

        List<Sensor> accels = sensorManager.getSensorList(Sensor.TYPE_ACCELEROMETER);
        for (Sensor s : accels) {
            if (s.getName().toLowerCase(Locale.US).contains("icm45686")) {
                puckAccel = s;
                break;
            }
        }
        if (puckAccel == null) puckAccel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);

        if (puckGyro != null) {
            activeGyroName = puckGyro.getName();
            // 5000us = 200Hz (smooth and battery-friendly)
            sensorManager.registerListener(this, puckGyro, 5000);
            Log.i(TAG, "Registered Puck gyro: " + puckGyro.getName());
        } else {
            activeGyroName = "未找到陀螺仪";
        }
        if (puckAccel != null) {
            sensorManager.registerListener(this, puckAccel, SensorManager.SENSOR_DELAY_GAME);
        }

        List<Sensor> grvs = sensorManager.getSensorList(Sensor.TYPE_GAME_ROTATION_VECTOR);
        for (Sensor s : grvs) {
            String n = s.getName().toLowerCase(Locale.US);
            if (n.contains("non-wakeup") || s.getVendor().toLowerCase(Locale.US).contains("qti")) {
                puckGameRot = s;
                break;
            }
        }
        if (puckGameRot == null) {
            puckGameRot = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
        }
        if (puckGameRot != null) {
            sensorManager.registerListener(this, puckGameRot, 5000);
            Log.i(TAG, "Registered Puck 3DoF GameRotationVector: " + puckGameRot.getName());
        }

        puckProximity = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        if (puckProximity == null) {
            for (Sensor s : sensorManager.getSensorList(Sensor.TYPE_ALL)) {
                String n = s.getName().toLowerCase(Locale.US);
                if (n.contains("proximity") && !n.contains("wakeup")) {
                    puckProximity = s;
                    break;
                }
            }
        }
        if (puckProximity != null) {
            sensorManager.registerListener(this, puckProximity, SensorManager.SENSOR_DELAY_NORMAL);
            Log.i(TAG, "Registered Puck proximity: " + puckProximity.getName() + " maxRange=" + puckProximity.getMaximumRange());
        }

        attachHeadSensors();
        if (sensorManager.isDynamicSensorDiscoverySupported()) {
            dynamicSensorCb = new SensorManager.DynamicSensorCallback() {
                @Override
                public void onDynamicSensorConnected(Sensor sensor) {
                    tryAttachHeadSensor(sensor);
                }

                @Override
                public void onDynamicSensorDisconnected(Sensor sensor) {
                    if (sensor == headGyro) {
                        headGyro = null;
                        activeHeadGyroName = "已断开";
                        notifyUi();
                    } else if (sensor == headAccel) {
                        headAccel = null;
                    }
                }
            };
            sensorManager.registerDynamicSensorCallback(dynamicSensorCb, mainHandler);
        }
    }

    private void attachHeadSensors() {
        try {
            List<Sensor> dyn = sensorManager.getDynamicSensorList(Sensor.TYPE_ALL);
            for (Sensor s : dyn) {
                tryAttachHeadSensor(s);
            }
        } catch (Throwable t) {
            Log.w(TAG, "getDynamicSensorList failed", t);
        }
        // Fallback scan in standard uncalibrated lists
        if (headGyro == null) {
            for (Sensor s : sensorManager.getSensorList(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)) {
                tryAttachHeadSensor(s);
            }
        }
        if (headAccel == null) {
            for (Sensor s : sensorManager.getSensorList(Sensor.TYPE_ACCELEROMETER_UNCALIBRATED)) {
                tryAttachHeadSensor(s);
            }
        }
    }

    private void tryAttachHeadSensor(Sensor s) {
        if (s == null) return;
        String name = s.getName().toLowerCase(Locale.US);
        int type = s.getType();
        if (headGyro == null && name.contains("main gyroscope")
                && (type == Sensor.TYPE_GYROSCOPE_UNCALIBRATED || type == Sensor.TYPE_GYROSCOPE)) {
            headGyro = s;
            lastHeadGyroNs = 0;
            headGyroLogCount = 0;
            boolean ok = sensorManager.registerListener(this, headGyro, 5000);
            activeHeadGyroName = ok ? (s.getName() + " ✓") : "注册失败";
            Log.i(TAG, "Registered Glasses Head Gyro: " + s.getName() + " ok=" + ok);
            notifyUi();
        } else if (headAccel == null && name.contains("main accelerometer")
                && (type == Sensor.TYPE_ACCELEROMETER_UNCALIBRATED || type == Sensor.TYPE_ACCELEROMETER)) {
            headAccel = s;
            headAccelLogCount = 0;
            boolean ok = sensorManager.registerListener(this, headAccel, SensorManager.SENSOR_DELAY_GAME);
            Log.i(TAG, "Registered Glasses Head Accel: " + s.getName() + " ok=" + ok);
        }
    }

    private void reloadCachedPrefs() {
        cfgAirMouse = Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true);
        cfgAirSens = Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f);
        cfgInvX = Prefs.getBool(this, Prefs.KEY_INVERT_X, false);
        cfgInvY = Prefs.getBool(this, Prefs.KEY_INVERT_Y, false);
        cfgHeadFollow = Prefs.getInt(this, Prefs.KEY_HEAD_FOLLOW, 0);
        cfgShakeRecenter = Prefs.getBool(this, Prefs.KEY_SHAKE_RECENTER, false);
        cfgFlipPause = Prefs.getBool(this, Prefs.KEY_FLIP_PAUSE, true);
        cfgStability = Math.max(0, Math.min(3, Prefs.getInt(this, Prefs.KEY_STABILITY, 2)));
        cfgHandDisabled = HandGestureHelper.isHandGesturesDisabled(this);
        cfgInputV2 = Prefs.getBool(this, Prefs.KEY_INPUT_V2, true);
        cfgRightHanded = Prefs.getBool(this, Prefs.KEY_RIGHT_HANDED, true);
        cfgRollZoom = Prefs.getBool(this, Prefs.KEY_ROLL_ZOOM, true);
        cfgWalkSleep = Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false);
        cfgLaserMode = Prefs.getBool(this, Prefs.KEY_LASER_MODE, false);
        activeHzMode = Prefs.getString(this, Prefs.KEY_REFRESH_MODE, "auto");
        if (!cfgFlipPause && isFlipPaused) {
            isFlipPaused = false;
            flipHolding = false;
            flipGesture.reset();
        }
        if (!cfgWalkSleep && isWalkSleeping) {
            isWalkSleeping = false;
            walkSleepCondSinceMs = 0L;
            walkWakeCondSinceMs = 0L;
            enqueueCmd("WALK_SLEEP 0");
        }
    }

    private void pushAllConfigToDaemon() {
        enqueueCmd("CFG custom_pad " + (Prefs.getBool(this, Prefs.KEY_CUSTOM_PAD, true) ? 1 : 0));
        enqueueCmd("CFG input_v2 " + (Prefs.getBool(this, Prefs.KEY_INPUT_V2, true) ? 1 : 0));
        enqueueCmd("CFG right_handed " + (Prefs.getBool(this, Prefs.KEY_RIGHT_HANDED, true) ? 1 : 0));
        enqueueCmd("CFG air_mouse " + (Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true) ? 1 : 0));
        enqueueCmd("CFG touch_clutch " + (Prefs.getBool(this, Prefs.KEY_TOUCH_CLUTCH, false) ? 1 : 0));
        enqueueCmd("CFG temple_hud " + (Prefs.getBool(this, Prefs.KEY_TEMPLE_HUD, true) ? 1 : 0));
        enqueueCmd("CFG edge_deadzone " + Prefs.getInt(this, Prefs.KEY_EDGE_DEADZONE, 10));
        enqueueCmd("CFG palm_major " + Prefs.getInt(this, Prefs.KEY_PALM_MAJOR, 115));
        enqueueCmd("CFG palm_pressure " + Prefs.getInt(this, Prefs.KEY_PALM_PRESSURE, 300));
        enqueueCmd("CFG long_press_ms " + Prefs.getInt(this, Prefs.KEY_LONG_PRESS_MS, 420));
        enqueueCmd(String.format(Locale.US, "CFG pad_sens %.2f", Prefs.getFloat(this, Prefs.KEY_PAD_SENS, 1.15f)));
        enqueueCmd(String.format(Locale.US, "CFG scroll_sens %.2f", Prefs.getFloat(this, Prefs.KEY_SCROLL_SENS, 1.0f)));
        enqueueCmd("CFG invert_scroll " + (Prefs.getBool(this, Prefs.KEY_INVERT_SCROLL, false) ? 1 : 0));
        enqueueCmd("CFG scroll_inertia " + (Prefs.getBool(this, Prefs.KEY_SCROLL_INERTIA, true) ? 1 : 0));
        enqueueCmd("CFG viewport_clamp " + (Prefs.getBool(this, Prefs.KEY_VIEWPORT_CLAMP, true) ? 1 : 0));
        enqueueCmd("CFG head_follow " + Prefs.getInt(this, Prefs.KEY_HEAD_FOLLOW, 0));
        enqueueCmd("CFG puck_btn_recenter " + (Prefs.getBool(this, Prefs.KEY_PUCK_BTN_RECENTER, false) ? 1 : 0));
        enqueueCmd("CFG haptics_enabled " + (Prefs.getBool(this, Prefs.KEY_HAPTICS_ENABLED, true) ? 1 : 0));
        enqueueCmd("CFG haptics_strength " + Prefs.getInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75));
        enqueueCmd("CFG force_press " + (Prefs.getBool(this, Prefs.KEY_FORCE_PRESS, true) ? 1 : 0));
        enqueueCmd("CFG force_thresh " + Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200));
        enqueueCmd("CFG roll_zoom " + (Prefs.getBool(this, Prefs.KEY_ROLL_ZOOM, true) ? 1 : 0));
        enqueueCmd("CFG sf_fov_clamp " + (Prefs.getBool(this, Prefs.KEY_SF_FOV_CLAMP, false) ? 1 : 0));
        enqueueCmd("CFG sf_fov_scale " + Prefs.getInt(this, Prefs.KEY_SF_FOV_SCALE, 88));
        enqueueCmd("CFG laser_mode " + (Prefs.getBool(this, Prefs.KEY_LASER_MODE, false) ? 1 : 0));
        enqueueCmd("CFG laser_beam " + (Prefs.getBool(this, Prefs.KEY_LASER_BEAM, false) ? 1 : 0));
        enqueueCmd(String.format(Locale.US, "CFG laser_sens %.2f", Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f)));
        enqueueCmd("CFG clap_toggle " + (Prefs.getBool(this, Prefs.KEY_CLAP_TOGGLE, false) ? 1 : 0));
        enqueueCmd("MULTI_AUDIO " + (Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true) ? 1 : 0));
        enqueueCmd("BYPASS " + (Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true) ? 1 : 0)
                + " " + Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80));
        enqueueCmd("BATT_QUERY");
        enqueueCmd("WM_HID " + (Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false) ? 1 : 0));
        enqueueCmd("WM_HID_MODE " + Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0));
        enqueueCmd("WM_HID_QUERY");
        int vpScale = Prefs.getInt(this, Prefs.KEY_VIEWPORT_SCALE, 100);
        int vpW = Math.round(2640f * vpScale / 100f);
        int vpH = Math.round(1620f * vpScale / 100f);
        enqueueCmd("CFG viewport_w " + vpW);
        enqueueCmd("CFG viewport_h " + vpH);
    }

    private void enqueueCmd(String line) {
        if (!cmdQueue.offer(line + "\n")) {
            cmdQueue.poll();
            cmdQueue.offer(line + "\n");
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        // 1. Glasses Head IMU (dynamic sensors) handled FIRST so they never mix with Puck IMU!
        if (event.sensor == headAccel) {
            float ax = event.values[0], ay = event.values[1], az = event.values[2];
            if (!hasHeadGravity) {
                headGravity[0] = ax;
                headGravity[1] = ay;
                headGravity[2] = az;
                hasHeadGravity = true;
            } else {
                final float alpha = 0.85f;
                headGravity[0] = alpha * headGravity[0] + (1f - alpha) * ax;
                headGravity[1] = alpha * headGravity[1] + (1f - alpha) * ay;
                headGravity[2] = alpha * headGravity[2] + (1f - alpha) * az;
            }
            if (headAccelLogCount < 12) {
                headAccelLogCount++;
                if (headAccelLogCount == 1 || headAccelLogCount == 10) {
                    Log.i(TAG, String.format(Locale.US, "HeadIMU accel#%d=(%.3f, %.3f, %.3f)",
                            headAccelLogCount, headGravity[0], headGravity[1], headGravity[2]));
                }
            }
            return;
        }

        if (event.sensor == headGyro) {
            long ts = event.timestamp;
            if (lastHeadGyroNs == 0) {
                lastHeadGyroNs = ts;
                return;
            }
            float dt = (ts - lastHeadGyroNs) * 1e-9f;
            lastHeadGyroNs = ts;
            if (dt <= 0f || dt > 0.1f) return;

            float rx = event.values[0], ry = event.values[1], rz = event.values[2];
            float bx = (event.values.length >= 6) ? event.values[3] : 0f;
            float by = (event.values.length >= 6) ? event.values[4] : 0f;
            float bz = (event.values.length >= 6) ? event.values[5] : 0f;
            float rawWx = rx - bx, rawWy = ry - by, rawWz = rz - bz;

            if (headGyroLogCount < 12) {
                headGyroLogCount++;
                if (headGyroLogCount == 1 || headGyroLogCount == 10) {
                    Log.i(TAG, String.format(Locale.US, "HeadIMU gyro#%d raw=(%.4f,%.4f,%.4f) bias=(%.4f,%.4f,%.4f)",
                            headGyroLogCount, rx, ry, rz, bx, by, bz));
                }
            }

            // Gentle dt-scaled stationary zero-bias tracker (tau ~ 2.5s) so uncalibrated gyro
            // removes static ~0.01 rad/s offset without ever absorbing slow deliberate head turns
            if (!hasHeadBias) {
                if (Math.abs(rawWx) < 0.06f && Math.abs(rawWy) < 0.06f && Math.abs(rawWz) < 0.06f) {
                    headGyroBias[0] = rawWx;
                    headGyroBias[1] = rawWy;
                    headGyroBias[2] = rawWz;
                    hasHeadBias = true;
                }
            } else {
                float dx0 = rawWx - headGyroBias[0];
                float dy0 = rawWy - headGyroBias[1];
                float dz0 = rawWz - headGyroBias[2];
                if (dx0 * dx0 + dy0 * dy0 + dz0 * dz0 < 0.0009f) { // < 0.03 rad/s truly stationary
                    float bAlpha = Math.min(0.05f, dt * 0.4f);
                    headGyroBias[0] += bAlpha * dx0;
                    headGyroBias[1] += bAlpha * dy0;
                    headGyroBias[2] += bAlpha * dz0;
                }
            }

            if (cfgHeadFollow == 0 || !isDaemonConnected) return;

            float wx = rawWx - headGyroBias[0];
            float wy = rawWy - headGyroBias[1];
            float wz = rawWz - headGyroBias[2];

            // Gravity-projected head yaw (100% independent of IMU PCB mount angle!)
            float gx = headGravity[0], gy = headGravity[1], gz = headGravity[2];
            float gNorm = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
            float headYawRate, headPitchRate;
            if (gNorm > 2.0f) {
                float ux = gx / gNorm, uy = gy / gNorm, uz = gz / gNorm;
                headYawRate = wx * ux + wy * uy + wz * uz;

                // Standard Android HMD frame: +X right, +Y up, -Z forward.
                // (Verified against live HeadIMU accel log on deploy.)
                float fx = 0f, fy = 0f, fz = -1f;
                if (Math.abs(uz) > 0.85f) {
                    fx = 0f; fy = 1f; fz = 0f;
                }
                // right = normalize(forward x up)
                float rvx = fy * uz - fz * uy;
                float rvy = fz * ux - fx * uz;
                float rvz = fx * uy - fy * ux;
                float rNorm = (float) Math.sqrt(rvx * rvx + rvy * rvy + rvz * rvz);
                if (rNorm > 0.05f) {
                    headPitchRate = (wx * rvx + wy * rvy + wz * rvz) / rNorm;
                } else {
                    headPitchRate = wx;
                }
            } else {
                headYawRate = wy;
                headPitchRate = wx;
            }

            // Tiny deadzone to kill resting micro-jitter while keeping ultra-slow pans 1:1
            float speed = (float) Math.sqrt(headYawRate * headYawRate + headPitchRate * headPitchRate);
            if (speed < 0.008f) return;

            // Turning head RIGHT => headYawRate < 0 => carry cursor RIGHT (+REL_X)
            // Tilting head UP    => headPitchRate > 0 => carry cursor UP (-REL_Y)
            float hdx = -headYawRate * dt * HEAD_COUNTS_PER_RAD;
            float hdy = -headPitchRate * dt * HEAD_COUNTS_PER_RAD;

            headAccX += hdx;
            headAccY += hdy;
            int ix = (int) headAccX;
            int iy = (int) headAccY;
            if (ix != 0 || iy != 0) {
                headAccX -= ix;
                headAccY -= iy;
                pendingHeadDx.addAndGet(ix);
                pendingHeadDy.addAndGet(iy);
            }
            return;
        }

        // 2. Puck onboard sensors (Proximity + GameRotationVector 3DoF Laser + IMU)
        if (event.sensor == puckProximity) {
            float maxR = Math.max(1.0f, puckProximity.getMaximumRange());
            proxNear = (event.values[0] < maxR * 0.5f);
            return;
        }
        if (event.sensor == puckGameRot) {
            if (!cfgLaserMode || !cfgAirMouse || !isDaemonConnected || isWalkSleeping || isFlipPaused || flipHolding) {
                hasLastAbsAngle = false;
                absAccX = absAccY = 0f;
                return;
            }
            float qx = event.values[0];
            float qy = event.values[1];
            float qz = event.values[2];
            float qw;
            if (event.values.length >= 4 && event.values[3] != 0f) {
                qw = event.values[3];
            } else {
                float s2 = 1f - (qx * qx + qy * qy + qz * qz);
                qw = (s2 > 0f) ? (float) Math.sqrt(s2) : 0f;
            }
            float vx = 2f * (qx * qy - qw * qz);
            float vy = 1f - 2f * (qx * qx + qz * qz);
            float vz = 2f * (qy * qz + qw * qx);
            if (vz > 1f) vz = 1f;
            if (vz < -1f) vz = -1f;

            double yawRad = Math.atan2(vx, vy);
            double pitchRad = Math.asin(vz);

            if (isSfFovHookActive) {
                latestLaserYawMrad.set((int) Math.round(yawRad * 1000.0));
                latestLaserPitchMrad.set((int) Math.round(pitchRad * 1000.0));
                hasNewLaserPose.set(true);
            } else {
                if (!hasLastAbsAngle) {
                    lastAbsYawRad = yawRad;
                    lastAbsPitchRad = pitchRad;
                    hasLastAbsAngle = true;
                    return;
                }
                double dYaw = yawRad - lastAbsYawRad;
                if (dYaw > Math.PI) dYaw -= 2.0 * Math.PI;
                if (dYaw < -Math.PI) dYaw += 2.0 * Math.PI;
                double dPitch = pitchRad - lastAbsPitchRad;
                lastAbsYawRad = yawRad;
                lastAbsPitchRad = pitchRad;
                if (Math.hypot(dYaw, dPitch) < 0.00045) return;

                float gain = HEAD_COUNTS_PER_RAD * cfgAirSens;
                float dx = (float) (dYaw * gain) * (cfgInvX ? -1f : 1f);
                float dy = (float) (-dPitch * gain) * (cfgInvY ? -1f : 1f);
                absAccX += dx;
                absAccY += dy;
                int ix = (int) absAccX;
                int iy = (int) absAccY;
                if (ix != 0 || iy != 0) {
                    absAccX -= ix;
                    absAccY -= iy;
                    pendingDx.addAndGet(ix);
                    pendingDy.addAndGet(iy);
                }
            }
            return;
        }
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_ACCELEROMETER) {
            if (!hasGravity) {
                gravity[0] = event.values[0];
                gravity[1] = event.values[1];
                gravity[2] = event.values[2];
                hasGravity = true;
            } else {
                final float alpha = 0.85f;
                gravity[0] = alpha * gravity[0] + (1f - alpha) * event.values[0];
                gravity[1] = alpha * gravity[1] + (1f - alpha) * event.values[1];
                gravity[2] = alpha * gravity[2] + (1f - alpha) * event.values[2];
            }

            float gn = (float) Math.sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2]);

            // Walking / Dog-Walking Vertical Auto-Sleep (with hysteresis + pocket proximity assist)
            if (cfgWalkSleep && cfgAirMouse && gn > 2.0f) {
                float ngx = Math.abs(gravity[0] / gn);
                float ngy = Math.abs(gravity[1] / gn);
                float ngz = gravity[2] / gn;
                long nowMs = event.timestamp / 1_000_000L;

                boolean verticalPosture = (ngy > 0.819f) || (ngx > 0.866f);
                boolean pocketProx = proxNear && (ngz < 0.72f);
                boolean faceDownSustained = (ngz < -0.60f);

                if (!isWalkSleeping) {
                    if (verticalPosture || pocketProx || faceDownSustained) {
                        if (walkSleepCondSinceMs == 0L) walkSleepCondSinceMs = nowMs;
                        long needMs = (verticalPosture || pocketProx) ? 300L : 650L;
                        if ((nowMs - walkSleepCondSinceMs) >= needMs) {
                            isWalkSleeping = true;
                            walkSleepCondSinceMs = 0L;
                            walkWakeCondSinceMs = 0L;
                            lagYaw = lagPitch = heldYaw = heldPitch = 0.0;
                            accX = accY = accRollMdeg = 0f;
                            enqueueCmd("WALK_SLEEP 1");
                            overlayManager.updateInputV2Visual(cfgInputV2, cfgRightHanded, true);
                            mainHandler.post(() -> {
                                overlayManager.showTempleBanner("⏸ 竖持休眠（空鼠与触控已锁定 · 抬手自动唤醒）");
                                notifyUi();
                            });
                        }
                    } else {
                        walkSleepCondSinceMs = 0L;
                    }
                } else {
                    boolean horizontalAwake = (ngy < 0.643f) && (ngx < 0.68f) && (ngz > 0.48f) && !pocketProx;
                    if (horizontalAwake) {
                        if (walkWakeCondSinceMs == 0L) walkWakeCondSinceMs = nowMs;
                        if ((nowMs - walkWakeCondSinceMs) >= 200L) {
                            isWalkSleeping = false;
                            walkWakeCondSinceMs = 0L;
                            walkSleepCondSinceMs = 0L;
                            enqueueCmd("WALK_SLEEP 0");
                            overlayManager.updateInputV2Visual(cfgInputV2, cfgRightHanded, false);
                            mainHandler.post(() -> {
                                overlayManager.showTempleBanner("▶ 已唤醒并自动回中光标");
                                notifyUi();
                            });
                        }
                    } else {
                        walkWakeCondSinceMs = 0L;
                    }
                }
            }

            if (cfgFlipPause && cfgAirMouse && !isWalkSleeping && gn > 2.0f) {
                float faceUp = gravity[2] / gn;
                FlipGesture.Result r = flipGesture.sample(event.timestamp, faceUp);
                if (r == FlipGesture.Result.TOGGLE) {
                    isFlipPaused = !isFlipPaused;
                    flipHolding = false;
                    lagYaw = lagPitch = heldYaw = heldPitch = 0.0;
                    accX = accY = 0f;
                    final boolean nowPaused = isFlipPaused;
                    Log.i(TAG, "Flip-to-Pause toggled -> paused=" + nowPaused);
                    mainHandler.post(() -> {
                        playHapticTick();
                        overlayManager.showTempleBanner(nowPaused
                                ? "⏸ 空鼠已暂停（再次翻转恢复 · 触控板仍可用）"
                                : "▶ 空鼠已恢复");
                        lastGestureLabel = nowPaused ? "翻转暂停空鼠" : "翻转恢复空鼠";
                        notifyUi();
                    });
                } else {
                    flipHolding = (r == FlipGesture.Result.HOLD);
                }
            } else {
                flipHolding = false;
                flipGesture.reset();
            }
            return;
        }

        if (type == Sensor.TYPE_GYROSCOPE) {
            long ts = event.timestamp;
            if (lastGyroNs == 0) {
                lastGyroNs = ts;
                return;
            }
            float dt = (ts - lastGyroNs) * 1e-9f;
            lastGyroNs = ts;
            if (dt <= 0f || dt > 0.1f || !cfgAirMouse || !isDaemonConnected) return;

            float wx = event.values[0];
            float wy = event.values[1];
            float wz = event.values[2];

            // Roll-invariant gravity-projected world yaw, pitch, AND orthogonal wrist roll!
            float gx = gravity[0], gy = gravity[1], gz = gravity[2];
            float gNorm = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
            float yawRate, pitchRate, rollRate;
            if (gNorm > 2.0f) {
                float ux = gx / gNorm, uy = gy / gNorm, uz = gz / gNorm;
                yawRate = wx * ux + wy * uy + wz * uz;

                float fx = 0f, fy = 1f, fz = 0f;
                if (Math.abs(uy) > 0.90f) {
                    fx = 0f; fy = 0f; fz = -1f;
                }
                float rx = fy * uz - fz * uy;
                float ry = fz * ux - fx * uz;
                float rz = fx * uy - fy * ux;
                float rNorm = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
                if (rNorm > 0.05f) {
                    float rux = rx / rNorm, ruy = ry / rNorm, ruz = rz / rNorm;
                    pitchRate = wx * rux + wy * ruy + wz * ruz;
                    float hfx = uy * ruz - uz * ruy;
                    float hfy = uz * rux - ux * ruz;
                    float hfz = ux * ruy - uy * rux;
                    rollRate = wx * hfx + wy * hfy + wz * hfz;
                } else {
                    pitchRate = wx;
                    rollRate = wy;
                }
            } else {
                yawRate = wz;
                pitchRate = wx;
                rollRate = wy;
            }

            if (cfgRollZoom && !isWalkSleeping && Math.abs(rollRate) > 0.03f) {
                accRollMdeg += (float) (Math.toDegrees(rollRate * dt) * 1000.0);
                int ri = (int) accRollMdeg;
                if (ri != 0) {
                    accRollMdeg -= ri;
                    pendingRollMdeg.addAndGet(ri);
                }
            }

            if (isWalkSleeping) {
                lagYaw = lagPitch = heldYaw = heldPitch = 0.0;
                accX = accY = 0f;
                return;
            }
            if (cfgLaserMode && puckGameRot != null) {
                return;
            }

            // Single-handed wrist-flick / shake-to-recenter detector (works even while clamped at edge!)
            if (cfgShakeRecenter && !isDraggingNow && Math.abs(yawRate) >= 3.9f) {
                long nowMs = ts / 1_000_000L;
                int dir = (yawRate > 0f) ? 1 : -1;
                if (dir != lastShakeDir) {
                    if (lastShakeDir != 0 && (nowMs - lastShakePeakMs) <= 290) {
                        shakeReversals++;
                        if (shakeReversals >= 2 && (nowMs - lastShakeTriggerMs) >= 950) {
                            lastShakeTriggerMs = nowMs;
                            shakeReversals = 0;
                            lastShakeDir = 0;
                            Log.i(TAG, "Wrist shake detected -> RECENTER_SHAKE");
                            enqueueCmd("RECENTER_SHAKE");
                            return;
                        }
                    } else {
                        shakeReversals = 0;
                    }
                    lastShakeDir = dir;
                    lastShakePeakMs = nowMs;
                } else {
                    lastShakePeakMs = nowMs;
                }
            }

            // Pause aiming immediately while Flip-to-Pause is active or mid-flip
            if (isFlipPaused || flipHolding) {
                lagYaw = lagPitch = heldYaw = heldPitch = 0.0;
                accX = accY = 0f;
                quietNanos = 0L;
                reanchorAfterTurn = false;
                return;
            }

            // 4-Level AuraPointer Click Stabilization (adaptive smoothing + radial target hold zone)
            double yawDelta = -yawRate * dt;
            double pitchDelta = -pitchRate * dt;
            int stab = cfgStability;
            if (stab != prevStabilityLevel) {
                lagYaw = lagPitch = heldYaw = heldPitch = 0.0;
                quietNanos = 0L;
                reanchorAfterTurn = false;
                prevStabilityLevel = stab;
            }
            if (stab > 0) {
                lagYaw += yawDelta;
                lagPitch += pitchDelta;
                double turnSize = Math.min(1.0, Math.hypot(lagYaw, lagPitch) / Math.toRadians(2.0));
                double response = SLOW_RESPONSE_SEC[stab] * (1.0 - turnSize) + 0.005 * turnSize;
                double blend = -Math.expm1(-dt / response);
                yawDelta = lagYaw * blend;
                pitchDelta = lagPitch * blend;
                lagYaw -= yawDelta;
                lagPitch -= pitchDelta;

                // Re-anchor radial hold zone once wrist rests for 100ms after a deliberate turn
                double angularSpeed = Math.hypot(yawDelta, pitchDelta) / dt;
                if (angularSpeed > Math.toRadians(5.0)) reanchorAfterTurn = true;
                long dtNs = (long) (dt * 1e9f);
                quietNanos = (angularSpeed < Math.toRadians(1.5) && reanchorAfterTurn) ? (quietNanos + dtNs) : 0L;
                if (quietNanos >= 100_000_000L) {
                    heldYaw = heldPitch = 0.0;
                    accX = accY = 0f;
                    reanchorAfterTurn = false;
                    quietNanos = 0L;
                }

                heldYaw += yawDelta;
                heldPitch += pitchDelta;
                double dist = Math.hypot(heldYaw, heldPitch);
                double radius = HOLD_RADIUS[stab];
                if (dist <= radius) return;
                double excess = (dist - radius) / dist;
                yawDelta = heldYaw * excess;
                pitchDelta = heldPitch * excess;
                heldYaw -= yawDelta;
                heldPitch -= pitchDelta;
            } else {
                // Level 0 (Off): original light micro-tremor deadzone
                float speed0 = (float) Math.sqrt(yawRate * yawRate + pitchRate * pitchRate);
                if (speed0 < 0.025f) return;
            }

            // Smooth dynamic acceleration: pinpoint slow aim + brisk cross-screen flicks
            float effSpeed = (float) (Math.hypot(yawDelta, pitchDelta) / dt);
            float accel = 1.0f + 0.32f * Math.min(effSpeed, 3.5f);
            float gain = 1150f * cfgAirSens * accel;

            float dx = (float) (yawDelta * gain) * (cfgInvX ? -1f : 1f);
            float dy = (float) (pitchDelta * gain) * (cfgInvY ? -1f : 1f);

            accX += dx;
            accY += dy;
            int ix = (int) accX;
            int iy = (int) accY;
            if (ix != 0 || iy != 0) {
                accX -= ix;
                accY -= iy;
                pendingDx.addAndGet(ix);
                pendingDy.addAndGet(iy);
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void startDaemonThreads() {
        // Dedicated 125Hz flush thread for outgoing gyro deltas & commands
        gyroFlushThread = new Thread(() -> {
            while (alive.get()) {
                try {
                    Socket s = socket;
                    if (s != null && s.isConnected() && !s.isClosed()) {
                        OutputStream os = s.getOutputStream();
                        StringBuilder sb = new StringBuilder();
                        int dx = pendingDx.getAndSet(0);
                        int dy = pendingDy.getAndSet(0);
                        if (dx != 0 || dy != 0) {
                            sb.append("M ").append(dx).append(' ').append(dy).append('\n');
                        }
                        if (hasNewLaserPose.getAndSet(false)) {
                            sb.append("L ").append(latestLaserYawMrad.get()).append(' ')
                                    .append(latestLaserPitchMrad.get()).append('\n');
                        }
                        int droll = pendingRollMdeg.getAndSet(0);
                        if (droll != 0) {
                            sb.append("R ").append(droll).append('\n');
                        }
                        int hdx = pendingHeadDx.getAndSet(0);
                        int hdy = pendingHeadDy.getAndSet(0);
                        if (hdx != 0 || hdy != 0) {
                            sb.append("H ").append(hdx).append(' ').append(hdy).append('\n');
                        }
                        String cmd;
                        while ((cmd = cmdQueue.poll()) != null) {
                            sb.append(cmd);
                        }
                        if (sb.length() > 0) {
                            os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                            os.flush();
                        }
                    }
                    Thread.sleep(8);
                } catch (Throwable t) {
                    closeSocketQuietly();
                    try { Thread.sleep(200); } catch (InterruptedException ignored) {}
                }
            }
        }, "AuraGyroFlush");
        gyroFlushThread.start();

        // Connection & incoming event reader thread
        ioThread = new Thread(() -> {
            while (alive.get()) {
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress("127.0.0.1", DAEMON_PORT), 1200);
                    s.setTcpNoDelay(true);
                    socket = s;
                    isDaemonConnected = true;
                    notifyUi();
                    pushAllConfigToDaemon();
                    enqueueCmd("RECENTER_CURSOR");
                    enqueueCmd("PANEL_GET");
                    enqueueCmd("DIM_QUERY");
                    if (cfgHandDisabled) {
                        enqueueCmd("HAND 1");
                    }
                    Log.i(TAG, "Connected to aura_inputd");

                    BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while (alive.get() && (line = br.readLine()) != null) {
                        handleDaemonLine(line);
                    }
                } catch (Throwable t) {
                    // Retry cleanly every 1.2s
                } finally {
                    isDaemonConnected = false;
                    closeSocketQuietly();
                    notifyUi();
                }
                try { Thread.sleep(1200); } catch (InterruptedException ignored) {}
            }
        }, "AuraDaemonReader");
        ioThread.start();
    }

    private void closeSocketQuietly() {
        Socket s = socket;
        socket = null;
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private void handleDaemonLine(String line) {
        if (line.startsWith("HELLO ")) {
            String[] p = line.split(" ");
            if (p.length >= 4) {
                isLraHardwareReady = "1".equals(p[2]);
                isSfFovHookActive = "1".equals(p[3]);
                notifyUi();
            }
            return;
        }
        if (line.startsWith("T ")) {
            String[] parts = line.split(" ");
            if (parts.length < 6) return;
            try {
                int state = Integer.parseInt(parts[1]);
                boolean dragging = Integer.parseInt(parts[2]) != 0;
                isDraggingNow = dragging;
                int lpPct = Integer.parseInt(parts[3]);
                boolean airOn = Integer.parseInt(parts[4]) != 0;
                int count = Integer.parseInt(parts[5]);
                int maxP = 0;
                List<TouchpadOverlayView.Finger> list = new ArrayList<>(count);
                for (int i = 0; i < count && (6 + i) < parts.length; i++) {
                    String[] f = parts[6 + i].split(",");
                    if (f.length >= 6) {
                        TouchpadOverlayView.Finger finger = new TouchpadOverlayView.Finger();
                        finger.slot = Integer.parseInt(f[0]);
                        finger.x = Integer.parseInt(f[1]);
                        finger.y = Integer.parseInt(f[2]);
                        finger.pressure = Integer.parseInt(f[3]);
                        finger.major = Integer.parseInt(f[4]);
                        finger.isPalm = Integer.parseInt(f[5]) != 0;
                        if (!finger.isPalm && finger.pressure > maxP) maxP = finger.pressure;
                        list.add(finger);
                    }
                }
                livePressure = maxP;
                if (maxP > peakPressure) peakPressure = maxP;
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastPressUiNotifyMs >= 120) {
                    lastPressUiNotifyMs = nowMs;
                    notifyUi();
                }
                overlayManager.updateTouchFrame(state, dragging, lpPct, airOn, list);
            } catch (Throwable ignored) {}
        } else if (line.startsWith("V ")) {
            // Format: V <cx> <cy> <vp_w> <vp_h> <clamp_mask> <clamp_on>
            String[] parts = line.split(" ");
            if (parts.length >= 7) {
                try {
                    int cx = Integer.parseInt(parts[1]);
                    int cy = Integer.parseInt(parts[2]);
                    int vpW = Integer.parseInt(parts[3]);
                    int vpH = Integer.parseInt(parts[4]);
                    int mask = Integer.parseInt(parts[5]);
                    boolean clampOn = Integer.parseInt(parts[6]) != 0;
                    overlayManager.updateViewportBounds(cx, cy, vpW, vpH, mask, clampOn);
                } catch (Throwable ignored) {}
            }
        } else if (line.startsWith("AIR_STATE ")) {
            boolean airOn = !"0".equals(line.substring(10).trim());
            cfgAirMouse = airOn;
            Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, airOn);
            overlayManager.updateAirMouseVisual(airOn);
            notifyUi();
        } else if (line.startsWith("LASER_UNAVAIL")) {
            cfgLaserMode = false;
            Prefs.putBool(this, Prefs.KEY_LASER_MODE, false);
            Prefs.putBool(this, Prefs.KEY_LASER_BEAM, false);
            mainHandler.post(() -> {
                if (overlayManager != null) {
                    overlayManager.showTempleBanner("ℹ 当前固件走 CPM 鼠标管线，已自动切回 200Hz 相对空鼠");
                }
                notifyUi();
            });
        } else if (line.startsWith("G ")) {
            // Format: G <gest_id> <label>
            int sp1 = line.indexOf(' ');
            int sp2 = line.indexOf(' ', sp1 + 1);
            if (sp2 > sp1) {
                try {
                    int gid = Integer.parseInt(line.substring(sp1 + 1, sp2));
                    String label = line.substring(sp2 + 1);
                    lastGestureLabel = label;
                    overlayManager.showGesture(gid, label);
                    notifyUi();
                } catch (Throwable ignored) {}
            }
        } else if (line.startsWith("K ")) {
            String keyCmd = line.substring(2).trim();
            mainHandler.post(() -> handleTempleCommand(keyCmd));
        } else if (line.startsWith("HAND_STATE ")) {
            mainHandler.postDelayed(this::notifyUi, 350);
        } else if (line.startsWith("CLAP_MUTE ")) {
            // Format: CLAP_MUTE <0|1> <dt_ms> <source: 1=clap, 2=prop/cli>
            String[] p = line.split(" ");
            if (p.length >= 2) {
                final boolean muted = !"0".equals(p[1].trim());
                final boolean fromClap = (p.length >= 4 && "1".equals(p[3].trim()));
                lastGestureLabel = muted ? "手势追踪已关闭" : "手势追踪已开启";
                mainHandler.post(() -> {
                    playHapticTick();
                    if (overlayManager != null) {
                        overlayManager.showHandMuteToast(muted, fromClap);
                        if (!overlayManager.canShowOverlay()) {
                            Toast.makeText(
                                    AuraService.this,
                                    muted ? "手势追踪已关闭（双击拍手可恢复）" : "手势追踪已开启",
                                    Toast.LENGTH_SHORT
                            ).show();
                        }
                    }
                });
                notifyUi();
            }
        } else if (line.startsWith("BATT_STAT ")) {
            // BATT_STAT <cap> <status> <batt_ma> <usb_ma> <temp_tenths> <bypass_en> <end_pct>
            String[] p = line.split(" ");
            if (p.length >= 8) {
                try {
                    String cap = p[1];
                    String st = p[2].replace('_', ' ');
                    int bma = Integer.parseInt(p[3]);
                    int uma = Integer.parseInt(p[4]);
                    float tempC = Integer.parseInt(p[5]) / 10f;
                    boolean byp = "1".equals(p[6]);
                    String endPct = p[7];
                    batteryTelemetry = String.format(Locale.US,
                            "电量 %s%% (%s) · 电池 %dmA · USB供电 %dmA · %.1f°C · 旁路%s(上限%s%%)",
                            cap, st, bma, uma, tempC, byp ? "已开✓" : "关", endPct);
                    notifyUi();
                } catch (Throwable ignored) {}
            }
        } else if (line.startsWith("WM_HID_STAT ")) {
            // WM_HID_STAT <en> <hidg_ok> <wm_tid> <mode> <x0> <y0> <x1> <y1>
            String[] p = line.split(" ");
            if (p.length >= 9) {
                try {
                    boolean en = "1".equals(p[1]);
                    boolean hidg = "1".equals(p[2]);
                    int tid = Integer.parseInt(p[3]);
                    int mode = Integer.parseInt(p[4]);
                    int calSt = (p.length >= 10) ? Integer.parseInt(p[9]) : 0;
                    String mStr = (mode == 0) ? "绝对定位" : "相对鼠标";
                    String calStr;
                    if (mode != 0) {
                        calStr = "相对模式免校准";
                    } else if (calSt == 1) {
                        calStr = "正在自动锁定当前投屏屏幕…";
                    } else if (calSt == 2) {
                        calStr = "已自动锁定当前屏 ✓ [" + p[5] + ".." + p[7] + "]";
                    } else if (calSt == 3) {
                        calStr = "已手动锁定 ✓ [" + p[5] + ".." + p[7] + "]";
                    } else if (calSt == 4) {
                        calStr = "等待电脑「允许」USB 配件或注视投屏窗口自动校准";
                    } else {
                        calStr = "待自动锁定（指向投屏窗口即自动校准）";
                    }
                    if (!en) {
                        wmHidTelemetry = "已关闭 · 开启后用隔空捏合或 Puck 鼠标点 WiredMirror 即可直控当前投屏屏幕";
                    } else if (!hidg) {
                        wmHidTelemetry = "等待 USB-C 连接到电脑（/dev/hidg0 未挂载）";
                    } else if (tid <= 0) {
                        wmHidTelemetry = "USB HID 已挂载 ✓ · 模式: " + mStr + " · 请打开有线投屏窗口";
                    } else {
                        wmHidTelemetry = "已激活 ✓ (Task #" + tid + ") · " + mStr + " · " + calStr;
                    }
                    notifyUi();
                } catch (Throwable ignored) {}
            }
        } else if (line.startsWith("DIM_STATE ")) {
            // Format: DIM_STATE <idx 0..4> <levels>
            String[] p = line.split(" ");
            if (p.length >= 3) {
                try {
                    int idx = Integer.parseInt(p[1]);
                    int lvls = Math.max(2, Integer.parseInt(p[2]));
                    idx = Math.max(0, Math.min(lvls - 1, idx));
                    Prefs.putInt(this, Prefs.KEY_DIMMING_LEVELS, lvls);
                    Prefs.putInt(this, Prefs.KEY_DIMMING_INDEX, idx);
                    mainHandler.post(() -> {
                        if (templeMode == TempleHudView.MODE_DIMMING && overlayManager != null && overlayManager.isTempleHudVisible()) {
                            showCurrentTempleHud();
                        }
                    });
                } catch (Throwable ignored) {}
            }
        } else if (line.startsWith("HZ_STATE ")) {
            activeHzMode = line.substring(9).trim();
            notifyUi();
        } else if (line.startsWith("PANEL_")) {
            if (line.startsWith("PANEL_ACK ")) {
                try {
                    PanelState updated = latestPanelState.copy();
                    updated.version = Integer.parseInt(line.substring(10).trim());
                    latestPanelState = updated;
                } catch (Throwable ignored) {}
                notifyPanelListeners();
            } else {
                PanelState completed = panelStream.feedLine(line);
                if (completed != null) {
                    latestPanelState = completed;
                    Prefs.putInt(this, Prefs.KEY_CURVE_STRENGTH, completed.strengthPct);
                    Prefs.putFloat(this, Prefs.KEY_CURVE_MIN_ASPECT, completed.minAspect);
                    Prefs.putFloat(this, Prefs.KEY_PANEL_SUPERSAMPLE, completed.supersample);
                    notifyPanelListeners();
                    CurvedPanelTileService.requestRefresh(this);
                    notifyUi();
                }
            }
        }
    }

    private void notifyPanelListeners() {
        for (Runnable r : panelListeners) {
            mainHandler.post(r);
        }
    }

    // ---------------- XREAL 3-Mode Temple Button Controller ----------------

    private void handleTempleCommand(String cmd) {
        if (cmd.startsWith("RECENTER_HAPTIC")) {
            playHapticTick();
            String[] parts = cmd.split(" ");
            if (parts.length >= 2) {
                try {
                    int volRestore = Integer.parseInt(parts[1]);
                    if (volRestore != 0) {
                        int dir = volRestore > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER;
                        int steps = Math.min(3, Math.abs(volRestore));
                        for (int i = 0; i < steps; i++) {
                            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            return;
        }
        if ("RECENTER".equals(cmd)) {
            overlayManager.showTempleBanner("⌖ 已居中 Recenter");
            return;
        }
        if (cmd.startsWith("BANNER ")) {
            overlayManager.showTempleBanner(cmd.substring(7));
            return;
        }
        if ("CYCLE".equals(cmd)) {
            // Small temple button short press: cycle Brightness -> Dimming -> Volume
            templeMode = (templeMode + 1) % 3;
            if (templeMode == TempleHudView.MODE_DIMMING) {
                enqueueCmd("DIM_QUERY");
            }
            showCurrentTempleHud();
            return;
        }
        if ("UP".equals(cmd) || "DOWN".equals(cmd)) {
            boolean up = "UP".equals(cmd);
            // Bring up HUD and adjust the currently selected parameter!
            if (templeMode == TempleHudView.MODE_BRIGHTNESS) {
                adjustBrightness(up ? +25 : -25);
            } else if (templeMode == TempleHudView.MODE_DIMMING) {
                adjustDimming(up);
            } else {
                adjustVolume(up);
            }
            showCurrentTempleHud();
        }
    }

    private int getBrightnessPct() {
        try {
            int val = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 140);
            return Math.round(val * 100f / 255f);
        } catch (Throwable t) {
            return 55;
        }
    }

    private void adjustBrightness(int delta) {
        try {
            ContentResolver cr = getContentResolver();
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            int cur = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 140);
            int next = Math.max(12, Math.min(255, cur + delta));
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, next);
        } catch (Throwable t) {
            Log.e(TAG, "adjustBrightness failed", t);
        }
    }

    private int getVolumePct() {
        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        return Math.round(cur * 100f / max);
    }

    private void adjustVolume(boolean up) {
        audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                0 // Flag 0 = silent UI so stock volume bar does not clash with XREAL 3-mode HUD
        );
    }

    private void adjustDimming(boolean up) {
        // XREAL Aura hardware has 5 native electrochromic levels (0..4 => 10%/30%/50%/70%/90%).
        // Drive SystemUI PassthroughDimmerManager directly in both directions (clamped, no wrap-around)
        // and auto-sync back from CPM hardware state after ramp completes.
        int levels = 5;
        int idx = Math.max(0, Math.min(levels - 1, Prefs.getInt(this, Prefs.KEY_DIMMING_INDEX, 0)));
        int next = Math.max(0, Math.min(levels - 1, idx + (up ? 1 : -1)));
        Prefs.putInt(this, Prefs.KEY_DIMMING_LEVELS, levels);
        Prefs.putInt(this, Prefs.KEY_DIMMING_INDEX, next);
        enqueueCmd(up ? "DIM_STEP 1" : "DIM_STEP -1");
    }

    private void playHapticTick() {
        if (isDaemonConnected && isLraHardwareReady) {
            enqueueCmd("HAPTIC click");
            return;
        }
        try {
            if (vibrator != null && vibrator.hasVibrator()) {
                VibrationAttributes attrs = new VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK)
                        .build();
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK), attrs);
            }
        } catch (Throwable ignored) {}
    }

    private void showCurrentTempleHud() {
        int levels = Math.max(2, Prefs.getInt(this, Prefs.KEY_DIMMING_LEVELS, 5));
        int idx = Math.max(0, Math.min(levels - 1, Prefs.getInt(this, Prefs.KEY_DIMMING_INDEX, 0)));
        overlayManager.showTempleHud(templeMode, getBrightnessPct(), idx, levels, getVolumePct());
    }

    private void notifyUi() {
        Runnable cb = onStatusChanged;
        if (cb != null) mainHandler.post(cb);
    }
}
