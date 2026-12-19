package com.xreal.aurahacks;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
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
import android.service.quicksettings.TileService;
import android.util.Log;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    public static final String ACTION_TEST_HAPTIC = "com.xreal.aurahacks.TEST_HAPTIC";
    public static final String ACTION_SET_HAND = "com.xreal.aurahacks.SET_HAND";
    public static final String EXTRA_DISABLE_HAND = "disable_hand";
    public static final String ACTION_SET_HZ = "com.xreal.aurahacks.SET_HZ";
    public static final String ACTION_QUERY_HZ = "com.xreal.aurahacks.QUERY_HZ";
    public static final String EXTRA_HZ_MODE = "hz_mode";
    public static final String ACTION_QUERY_BATT = "com.xreal.aurahacks.QUERY_BATT";
    public static final String ACTION_CAL_WM_HID = "com.xreal.aurahacks.CAL_WM_HID";
    public static final String ACTION_SHOW_CURVE_PANEL = "com.xreal.aurahacks.SHOW_CURVE_PANEL";
    public static final String ACTION_HIDE_CURVE_PANEL = "com.xreal.aurahacks.HIDE_CURVE_PANEL";
    public static final String ACTION_PANEL_GET = "com.xreal.aurahacks.PANEL_GET";
    public static final String ACTION_PANEL_SET = "com.xreal.aurahacks.PANEL_SET";
    public static final String ACTION_PANEL_OV = "com.xreal.aurahacks.PANEL_OV";
    public static final String ACTION_FOLLOW_SET = "com.xreal.aurahacks.FOLLOW_SET";
    public static final String EXTRA_TASK_ID = "task_id";
    public static final String EXTRA_FOLLOW_MODE = "follow_mode";
    public static final String ACTION_TILE_APPLY = "com.xreal.aurahacks.TILE_APPLY";
    public static final String ACTION_TILE_GROUP = "com.xreal.aurahacks.TILE_GROUP";
    public static final String ACTION_TILE_NEAR = "com.xreal.aurahacks.TILE_NEAR";
    public static final String ACTION_RING_CMD = "com.xreal.aurahacks.RING_CMD";
    public static final String EXTRA_RING_ACTION = "ring_action";
    public static final String EXTRA_RING_TID = "ring_tid";
    public static final String EXTRA_TILE_PRESET = "tile_preset";
    public static final String EXTRA_TILE_DIST_CM = "tile_dist_cm";
    public static final String EXTRA_TILE_GAP_CM = "tile_gap_cm";
    public static final String EXTRA_TILE_WRAP_PCT = "tile_wrap_pct";
    public static final String EXTRA_TILE_EXCLUDE_TID = "tile_exclude_tid";
    public static final String EXTRA_TILE_DYAW = "tile_dyaw";
    public static final String EXTRA_TILE_DPITCH = "tile_dpitch";
    public static final String EXTRA_TILE_DDIST = "tile_ddist";
    public static final String EXTRA_PANEL_STRENGTH = "panel_strength";
    public static final String EXTRA_PANEL_ASPECT = "panel_aspect";
    public static final String EXTRA_PANEL_SS = "panel_ss";
    public static final String EXTRA_PANEL_OV_KEY = "panel_ov_key";
    public static final String EXTRA_PANEL_OV_VAL = "panel_ov_val";
    public static final String ACTION_OTA_STATUS = "com.xreal.aurahacks.OTA_STATUS";
    public static final String ACTION_OTA_PREPARE = "com.xreal.aurahacks.OTA_PREPARE";
    public static final String ACTION_OTA_REBOOT = "com.xreal.aurahacks.OTA_REBOOT";
    public static final String EXTRA_ALLOW_POST_UPDATE_REBOOT = "allow_post_update_reboot";
    public static final String ACTION_CHECK_RELEASE = "com.xreal.aurahacks.CHECK_RELEASE";
    public static final String ACTION_DOWNLOAD_INSTALL_UPDATE = "com.xreal.aurahacks.DOWNLOAD_INSTALL_UPDATE";
    public static final String ACTION_DPIN_STATUS = "com.xreal.aurahacks.DPIN_STATUS";
    public static final String ACTION_DPIN_EDID_SWITCH = "com.xreal.aurahacks.DPIN_EDID_SWITCH";
    public static final String EXTRA_EDID_MODE = "edid_mode";
    public static final String ACTION_REFRESH_LOCALE = "com.xreal.aurahacks.REFRESH_LOCALE";
    public static final String ACTION_STOP = "com.xreal.aurahacks.STOP";

    public static volatile boolean isRunning = false;
    public static volatile boolean isDaemonConnected = false;
    public static volatile String activeGyroName = "";
    public static volatile String lastGestureLabel = "-";
    public static volatile boolean isAutoSleeping = true;
    public static volatile String autoSleepReason = "IDLE";
    public static volatile boolean isWalkSleeping = false;
    public static volatile boolean isLraHardwareReady = false;
    public static volatile boolean isSfFovHookActive = false;
    public static volatile int livePressure = 0;
    public static volatile int peakPressure = 0;
    public static volatile String batteryTelemetry = "";
    public static volatile boolean batteryLoaded = false;
    public static volatile int batteryPct = 0;
    public static volatile float batteryTempC = 0f;
    public static volatile String wmHidTelemetry = "";
    public static volatile String activeHzMode = "auto";
    public static volatile float liveHardwareHz = 0f;
    public static volatile boolean dpinConnected = false;
    public static volatile int dpinWidth = 0;
    public static volatile int dpinHeight = 0;
    public static volatile int dpinFps = 0;
    public static volatile boolean dpinEdidEnhanced = false;
    public static volatile boolean dpinCanSwitch = false;
    public static volatile boolean dpinSwitchBusy = false;
    public static volatile String dpinSwitchMessage = "";
    public static volatile PanelState latestPanelState = new PanelState();
    public static volatile int lastTilePreset = 2;
    public static volatile int lastTileDistCm = 165;
    public static volatile int lastTileGapCm = 3;
    public static volatile int lastTileWrapPct = 85;
    public static volatile int lastTiledCount = 0;
    public static volatile boolean lastRingEn = true;
    public static volatile int lastRingDistCm = 46;
    public static volatile boolean lastSnapEn = true;
    public static volatile int lastSnapGapCm = 3;
    private static final Object ringLock = new Object();
    private static final int[] lastRingTids = new int[]{0, 0, 0};
    public static volatile OtaState.OtaStatus latestOtaStatus = new OtaState.OtaStatus();
    public static volatile boolean otaPrepareBusy = false;
    public static volatile String otaPrepareMessage = "";
    public static volatile OtaState.OtaPrepareResult lastOtaPrepareResult = null;
    public static volatile boolean releaseCheckBusy = false;
    public static volatile OtaState.ReleaseInfo latestRelease = null;
    public static volatile String releaseCheckMessage = "";
    public static volatile boolean selfUpdateBusy = false;
    public static volatile boolean selfUpdateSuccess = false;
    public static volatile String selfUpdateStatus = "";
    public static volatile Runnable onStatusChanged = null;
    private static final CopyOnWriteArrayList<Runnable> panelListeners = new CopyOnWriteArrayList<>();
    private static final Object followLock = new Object();
    private static final Map<Integer, Integer> followModes = new HashMap<>();
    private static volatile AuraService activeInstance = null;

    public static Map<Integer, Integer> getFollowModesSnapshot() {
        synchronized (followLock) {
            return new HashMap<>(followModes);
        }
    }

    public static int getFollowMode(int taskId) {
        if (taskId <= 0) return 0;
        synchronized (followLock) {
            Integer v = followModes.get(taskId);
            return (v != null && v >= 0 && v <= 2) ? v : 0;
        }
    }

    public static int getActiveFollowCount() {
        synchronized (followLock) {
            int n = 0;
            for (Integer v : followModes.values()) {
                if (v != null && v > 0) n++;
            }
            return n;
        }
    }

    public static void sendFollowMode(Context ctx, int taskId, int mode) {
        if (taskId <= 0) return;
        int clamped = Math.max(0, Math.min(2, mode));
        synchronized (followLock) {
            if (clamped <= 0) followModes.remove(taskId);
            else followModes.put(taskId, clamped);
        }
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd("FOLLOW_SET " + taskId + " " + clamped);
            svc.notifyPanelListeners();
            svc.notifyUi();
        } else if (ctx != null) {
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(ACTION_FOLLOW_SET);
            i.putExtra(EXTRA_TASK_ID, taskId);
            i.putExtra(EXTRA_FOLLOW_MODE, clamped);
            try { ctx.startForegroundService(i); } catch (Throwable ignored) {}
        }
    }

    public static void sendTileApply(Context ctx, int preset, int distCm, int gapCm, int wrapPct, int excludeTid) {
        int p = Math.max(1, Math.min(5, preset));
        int d = Math.max(100, Math.min(240, distCm));
        int g = Math.max(1, Math.min(10, gapCm));
        int w = Math.max(0, Math.min(100, wrapPct));
        lastTilePreset = p;
        lastTileDistCm = d;
        lastTileGapCm = g;
        lastTileWrapPct = w;
        if (ctx != null) {
            Prefs.putInt(ctx, Prefs.KEY_TILE_PRESET, p);
            Prefs.putInt(ctx, Prefs.KEY_TILE_DIST_CM, d);
            Prefs.putInt(ctx, Prefs.KEY_TILE_GAP_CM, g);
            Prefs.putInt(ctx, Prefs.KEY_TILE_WRAP_PCT, w);
        }
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd("TILE_APPLY " + p + " " + d + " " + g + " " + w + " " + Math.max(0, excludeTid));
            svc.notifyPanelListeners();
            svc.notifyUi();
        } else if (ctx != null) {
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(ACTION_TILE_APPLY);
            i.putExtra(EXTRA_TILE_PRESET, p);
            i.putExtra(EXTRA_TILE_DIST_CM, d);
            i.putExtra(EXTRA_TILE_GAP_CM, g);
            i.putExtra(EXTRA_TILE_WRAP_PCT, w);
            i.putExtra(EXTRA_TILE_EXCLUDE_TID, Math.max(0, excludeTid));
            try { ctx.startForegroundService(i); } catch (Throwable ignored) {}
        }
    }

    public static void sendTileGroup(Context ctx, int dyawMrad, int dpitchMrad, int ddistCm) {
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd("TILE_GROUP " + dyawMrad + " " + dpitchMrad + " " + ddistCm);
        } else if (ctx != null) {
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(ACTION_TILE_GROUP);
            i.putExtra(EXTRA_TILE_DYAW, dyawMrad);
            i.putExtra(EXTRA_TILE_DPITCH, dpitchMrad);
            i.putExtra(EXTRA_TILE_DDIST, ddistCm);
            try { ctx.startForegroundService(i); } catch (Throwable ignored) {}
        }
    }

    public static void sendBringWindowNear(Context ctx, int taskId, int distCm) {
        if (taskId <= 0) return;
        int d = Math.max(32, Math.min(65, distCm));
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd("TILE_NEAR " + taskId + " " + d);
        } else if (ctx != null) {
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(ACTION_TILE_NEAR);
            i.putExtra(EXTRA_TASK_ID, taskId);
            i.putExtra(EXTRA_TILE_DIST_CM, d);
            try { ctx.startForegroundService(i); } catch (Throwable ignored) {}
        }
    }

    public static int[] getRingTidsSnapshot() {
        synchronized (ringLock) {
            return new int[]{lastRingTids[0], lastRingTids[1], lastRingTids[2]};
        }
    }

    public static boolean isTaskInRing(int taskId) {
        if (taskId <= 0) return false;
        synchronized (ringLock) {
            return lastRingTids[0] == taskId || lastRingTids[1] == taskId || lastRingTids[2] == taskId;
        }
    }

    public static int getActiveRingCount() {
        synchronized (ringLock) {
            int n = 0;
            for (int t : lastRingTids) {
                if (t > 0) n++;
            }
            return n;
        }
    }

    public static void sendRingCmd(Context ctx, String action, int taskId) {
        if (action == null || action.isEmpty()) return;
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd(taskId > 0 ? ("RING_CMD " + action + " " + taskId) : ("RING_CMD " + action));
        } else if (ctx != null) {
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(ACTION_RING_CMD);
            i.putExtra(EXTRA_RING_ACTION, action);
            i.putExtra(EXTRA_RING_TID, taskId);
            try { ctx.startForegroundService(i); } catch (Throwable ignored) {}
        }
    }

    public static void requestSnapState(Context ctx) {
        AuraService svc = activeInstance;
        if (svc != null) {
            svc.enqueueCmd("SNAP_GET");
        }
    }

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
            svc.enqueueCmd("SNAP_GET");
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
    private AudioManager audioManager;
    private Vibrator vibrator;
    private OverlayManager overlayManager;
    private CurvedPanelOverlayHost curveOverlayHost;
    private final PanelState.StreamBuilder panelStream = new PanelState.StreamBuilder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Gravity-locked Absolute 3DoF Laser Pointer & Activity-Gated Auto-Sleep state (Puck IMU)
    private final float[] gravity = new float[]{0f, 0f, 9.81f};
    private boolean hasGravity = false;
    private volatile float latestNgz = 1.0f;
    private volatile float latestGyroMag = 0f;
    private long lastGyroNs = 0;
    private float accRollMdeg = 0f;
    private final AtomicInteger pendingDx = new AtomicInteger(0);
    private final AtomicInteger pendingDy = new AtomicInteger(0);
    private final AtomicInteger pendingRollMdeg = new AtomicInteger(0);
    private final AtomicInteger latestLaserYawUrad = new AtomicInteger(0);
    private final AtomicInteger latestLaserPitchUrad = new AtomicInteger(0);
    private final AtomicBoolean hasNewLaserPose = new AtomicBoolean(false);
    private boolean hasLastAbsAngle = false;
    private double lastAbsYawRad = 0.0, lastAbsPitchRad = 0.0;
    private float absAccX = 0f, absAccY = 0f;
    private final AirMouseActivityGate activityGate = new AirMouseActivityGate();
    private final OneEuroFilter laserFilter = new OneEuroFilter();

    // Activity Auto-Sleep + Optional Walking Vertical Sleep & Touchpad State
    private volatile boolean cfgAutoSleep = true;
    private volatile boolean cfgWalkSleep = false;
    private volatile boolean cfgInputV2 = true;
    private volatile boolean cfgRightHanded = true;
    private volatile boolean cfgRollZoom = true;
    private volatile boolean cfgLaserMode = true;
    private volatile boolean proxNear = false;
    private volatile boolean padTouchActive = false;
    private long walkSleepCondSinceMs = 0L;
    private long walkWakeCondSinceMs = 0L;
    private long lastPressUiNotifyMs = 0L;

    // Cached config for lock-free sensor thread access
    private volatile boolean cfgAirMouse = true;
    private volatile float cfgAirSens = 1.0f;
    private volatile boolean cfgInvX = false;
    private volatile boolean cfgInvY = false;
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
        if (activeGyroName.isEmpty()) activeGyroName = getString(R.string.svc_gyro_uninit);
        if (!batteryLoaded) batteryTelemetry = getString(R.string.svc_batt_waiting);
        if (wmHidTelemetry.isEmpty()) wmHidTelemetry = getString(R.string.svc_wm_waiting_usb);
        if (latestRelease == null && !releaseCheckBusy && releaseCheckMessage.isEmpty()) {
            releaseCheckMessage = getString(R.string.sys_update_default_sub);
        }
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

        // One-time v3.3.2 migration: Absolute 3DoF Laser + Proximal Beam + Optical FOV Leash + Auto-Sleep ALL ON by default!
        if (!Prefs.getBool(this, "migrated_v3_3_2_laser_default", false)) {
            Prefs.putBool(this, "migrated_v3_3_2_laser_default", true);
            Prefs.putBool(this, Prefs.KEY_SHOW_BOUNDS, false);
            Prefs.putBool(this, Prefs.KEY_INPUT_V2, true);
            Prefs.putBool(this, Prefs.KEY_RIGHT_HANDED, true);
            Prefs.putBool(this, Prefs.KEY_HAPTICS_ENABLED, true);
            Prefs.putInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75);
            Prefs.putBool(this, Prefs.KEY_FORCE_PRESS, true);
            Prefs.putInt(this, Prefs.KEY_FORCE_THRESH, 3200);
            Prefs.putBool(this, Prefs.KEY_ROLL_ZOOM, true);
            Prefs.putBool(this, Prefs.KEY_SF_FOV_CLAMP, true);
            Prefs.putInt(this, Prefs.KEY_SF_FOV_SCALE, 88);
            Prefs.putBool(this, Prefs.KEY_LASER_MODE, true);
            Prefs.putBool(this, Prefs.KEY_LASER_BEAM, true);
            Prefs.putBool(this, Prefs.KEY_AUTO_SLEEP, true);
            Prefs.putBool(this, Prefs.KEY_WALK_SLEEP, false);
            Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, true);
        }
        // One-time v4.1 migration: restore 26-joint 6DoF flat-palm Clap Mute default ON
        if (!Prefs.getBool(this, "migrated_v4_1_clap_restore", false)) {
            Prefs.putBool(this, "migrated_v4_1_clap_restore", true);
            Prefs.putBool(this, Prefs.KEY_CLAP_TOGGLE, true);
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
        int defaultOverlayX = Prefs.getBool(this, Prefs.KEY_OVERLAY_CENTER, true) ? 50 : 82;
        overlayManager.updateOverlayConfig(
                Prefs.getBool(this, Prefs.KEY_SHOW_OVERLAY, true),
                Prefs.getBool(this, Prefs.KEY_OVERLAY_ALWAYS, false),
                Prefs.getInt(this, Prefs.KEY_OVERLAY_X_PCT, defaultOverlayX),
                Prefs.getInt(this, Prefs.KEY_OVERLAY_ALPHA, 58),
                Prefs.getInt(this, Prefs.KEY_OVERLAY_Y_PCT, 82),
                Prefs.getInt(this, Prefs.KEY_EDGE_DEADZONE, 10),
                Prefs.getBool(this, Prefs.KEY_SHOW_BOUNDS, false)
        );
        pushAllConfigToDaemon();

        if (ACTION_REFRESH_LOCALE.equals(action)) {
            refreshLocaleState();
        } else if (ACTION_PREVIEW_HUD.equals(action)) {
            showCurrentTempleHud();
            Toast.makeText(this, getString(R.string.toast_temple_hud_preview), Toast.LENGTH_LONG).show();
        } else if (ACTION_PREVIEW_TOUCHPAD.equals(action)) {
            overlayManager.previewTouchpad();
        } else if (ACTION_TEST_HAPTIC.equals(action)) {
            enqueueCmd("HAPTIC test");
        } else if (ACTION_SET_HAND.equals(action) && intent != null) {
            boolean disable = intent.getBooleanExtra(EXTRA_DISABLE_HAND, false);
            cfgHandDisabled = disable;
            Prefs.putBool(this, Prefs.KEY_HAND_DISABLED, disable);
            enqueueCmd("HAND " + (disable ? 1 : 0));
            overlayManager.showHandMuteToast(disable, false);
            mainHandler.postDelayed(this::notifyUi, 400);
        } else if (ACTION_QUERY_HZ.equals(action)) {
            enqueueCmd("HZ_GET");
        } else if (ACTION_SET_HZ.equals(action) && intent != null) {
            String hz = intent.getStringExtra(EXTRA_HZ_MODE);
            if (hz != null) {
                activeHzMode = hz;
                Prefs.putString(this, Prefs.KEY_REFRESH_MODE, hz);
                enqueueCmd("HZ " + hz);
                String hzDisplay = "auto".equals(hz) ? getString(R.string.toast_hz_auto_full) : (hz + " Hz");
                overlayManager.showTempleBanner(
                        getString(R.string.toast_hz_changed, hzDisplay),
                        "",
                        R.drawable.ic_xr_speed,
                        TempleHudView.ACCENT_SKY
                );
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
        } else if (ACTION_FOLLOW_SET.equals(action) && intent != null) {
            int tid = intent.getIntExtra(EXTRA_TASK_ID, 0);
            int mode = Math.max(0, Math.min(2, intent.getIntExtra(EXTRA_FOLLOW_MODE, 0)));
            if (tid > 0) {
                synchronized (followLock) {
                    if (mode <= 0) followModes.remove(tid);
                    else followModes.put(tid, mode);
                }
                enqueueCmd("FOLLOW_SET " + tid + " " + mode);
                notifyPanelListeners();
                notifyUi();
            }
        } else if (ACTION_TILE_APPLY.equals(action) && intent != null) {
            int p = Math.max(1, Math.min(5, intent.getIntExtra(EXTRA_TILE_PRESET, Prefs.getInt(this, Prefs.KEY_TILE_PRESET, 2))));
            int d = Math.max(100, Math.min(240, intent.getIntExtra(EXTRA_TILE_DIST_CM, Prefs.getInt(this, Prefs.KEY_TILE_DIST_CM, 165))));
            int g = Math.max(1, Math.min(10, intent.getIntExtra(EXTRA_TILE_GAP_CM, Prefs.getInt(this, Prefs.KEY_TILE_GAP_CM, 3))));
            int w = Math.max(0, Math.min(100, intent.getIntExtra(EXTRA_TILE_WRAP_PCT, Prefs.getInt(this, Prefs.KEY_TILE_WRAP_PCT, 85))));
            int ex = Math.max(0, intent.getIntExtra(EXTRA_TILE_EXCLUDE_TID, 0));
            enqueueCmd("TILE_APPLY " + p + " " + d + " " + g + " " + w + " " + ex);
        } else if (ACTION_TILE_GROUP.equals(action) && intent != null) {
            int dyaw = intent.getIntExtra(EXTRA_TILE_DYAW, 0);
            int dpitch = intent.getIntExtra(EXTRA_TILE_DPITCH, 0);
            int ddist = intent.getIntExtra(EXTRA_TILE_DDIST, 0);
            enqueueCmd("TILE_GROUP " + dyaw + " " + dpitch + " " + ddist);
        } else if (ACTION_TILE_NEAR.equals(action) && intent != null) {
            int tid = intent.getIntExtra(EXTRA_TASK_ID, 0);
            int d = Math.max(32, Math.min(65, intent.getIntExtra(EXTRA_TILE_DIST_CM, 45)));
            if (tid > 0) {
                enqueueCmd("TILE_NEAR " + tid + " " + d);
            }
        } else if (ACTION_RING_CMD.equals(action) && intent != null) {
            String ract = intent.getStringExtra(EXTRA_RING_ACTION);
            int rtid = intent.getIntExtra(EXTRA_RING_TID, 0);
            if (ract != null && !ract.isEmpty()) {
                enqueueCmd(rtid > 0 ? ("RING_CMD " + ract + " " + rtid) : ("RING_CMD " + ract));
            }
        } else if (ACTION_OTA_STATUS.equals(action)) {
            enqueueCmd("OTA_STATUS");
        } else if (ACTION_OTA_PREPARE.equals(action)) {
            if (!isDaemonConnected) {
                otaPrepareBusy = false;
                otaPrepareMessage = getString(R.string.svc_ota_no_daemon);
                notifyUi();
            } else if (!otaPrepareBusy) {
                otaPrepareBusy = true;
                lastOtaPrepareResult = null;
                otaPrepareMessage = getString(R.string.svc_ota_preparing);
                notifyUi();
                enqueueCmd("OTA_PREPARE");
            }
        } else if (ACTION_OTA_REBOOT.equals(action)) {
            boolean postUpd = intent != null && intent.getBooleanExtra(EXTRA_ALLOW_POST_UPDATE_REBOOT, false);
            if (isDaemonConnected && (latestOtaStatus.canRebootToNewSlot() || (postUpd && selfUpdateSuccess))) {
                enqueueCmd("OTA_REBOOT");
            }
        } else if (ACTION_CHECK_RELEASE.equals(action)) {
            startCheckGitHubRelease();
        } else if (ACTION_DOWNLOAD_INSTALL_UPDATE.equals(action)) {
            startDownloadAndInstallUpdate();
        } else if (ACTION_DPIN_STATUS.equals(action)) {
            enqueueCmd("DPIN_EDID_STATUS");
        } else if (ACTION_DPIN_EDID_SWITCH.equals(action) && intent != null) {
            String mode = intent.getStringExtra(EXTRA_EDID_MODE);
            if ("enhanced".equals(mode) || "stock".equals(mode)) {
                if (!isDaemonConnected) {
                    dpinSwitchBusy = false;
                    dpinSwitchMessage = getString(R.string.svc_dpin_no_daemon);
                    notifyUi();
                } else if (!dpinSwitchBusy) {
                    dpinSwitchBusy = true;
                    dpinSwitchMessage = getString(R.string.svc_dpin_switching);
                    notifyUi();
                    enqueueCmd("DPIN_EDID_SWITCH " + mode);
                }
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
            }
        } catch (Throwable ignored) {}
        closeSocketQuietly();
        if (overlayManager != null) overlayManager.detach();
        notifyUi();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshLocaleState();
    }

    private void refreshLocaleState() {
        createNotifChannel();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            try {
                nm.notify(NOTIF_ID, buildNotification());
            } catch (Throwable ignored) {}
        }
        if (puckGyro == null) activeGyroName = getString(R.string.svc_gyro_missing);
        if (!batteryLoaded) batteryTelemetry = getString(R.string.svc_batt_waiting);
        if (latestRelease == null && !releaseCheckBusy) {
            releaseCheckMessage = getString(R.string.sys_update_default_sub);
        }
        if (overlayManager != null) overlayManager.onLocaleChanged();
        if (curveOverlayHost != null) curveOverlayHost.refreshLocale();
        CurvedPanelTileService.requestRefresh(this);
        try {
            TileService.requestListeningState(this, new ComponentName(this, AirMouseTileService.class));
            TileService.requestListeningState(this, new ComponentName(this, HandGestureTileService.class));
            TileService.requestListeningState(this, new ComponentName(this, WorkspaceDockTileService.class));
        } catch (Throwable ignored) {}
        notifyUi();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotifChannel() {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent launch = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .setSmallIcon(R.drawable.ic_tile_airmouse)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void startForegroundCompat() {
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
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
            activeGyroName = getString(R.string.svc_gyro_missing);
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
    }

    private void reloadCachedPrefs() {
        cfgAirMouse = Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true);
        cfgAirSens = Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f);
        cfgInvX = Prefs.getBool(this, Prefs.KEY_INVERT_X, false);
        cfgInvY = Prefs.getBool(this, Prefs.KEY_INVERT_Y, false);
        cfgHandDisabled = HandGestureHelper.isHandGesturesDisabled(this);
        cfgInputV2 = Prefs.getBool(this, Prefs.KEY_INPUT_V2, true);
        cfgRightHanded = Prefs.getBool(this, Prefs.KEY_RIGHT_HANDED, true);
        cfgRollZoom = Prefs.getBool(this, Prefs.KEY_ROLL_ZOOM, true);
        cfgAutoSleep = Prefs.getBool(this, Prefs.KEY_AUTO_SLEEP, true);
        cfgWalkSleep = Prefs.getBool(this, Prefs.KEY_WALK_SLEEP, false);
        cfgLaserMode = Prefs.getBool(this, Prefs.KEY_LASER_MODE, true);
        activeHzMode = Prefs.getString(this, Prefs.KEY_REFRESH_MODE, "auto");
        if (!cfgAirMouse && activityGate.isActive()) {
            activityGate.resetToSleeping(lastAbsYawRad, lastAbsPitchRad);
            laserFilter.reset();
            isAutoSleeping = true;
            autoSleepReason = "OFF";
            hasNewLaserPose.set(false);
            enqueueCmd("L_SLEEP");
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
        enqueueCmd("CFG haptics_enabled " + (Prefs.getBool(this, Prefs.KEY_HAPTICS_ENABLED, true) ? 1 : 0));
        enqueueCmd("CFG haptics_strength " + Prefs.getInt(this, Prefs.KEY_HAPTICS_STRENGTH, 75));
        enqueueCmd("CFG force_press " + (Prefs.getBool(this, Prefs.KEY_FORCE_PRESS, true) ? 1 : 0));
        enqueueCmd("CFG force_thresh " + Prefs.getInt(this, Prefs.KEY_FORCE_THRESH, 3200));
        enqueueCmd("CFG roll_zoom " + (Prefs.getBool(this, Prefs.KEY_ROLL_ZOOM, true) ? 1 : 0));
        enqueueCmd("CFG sf_fov_clamp " + (Prefs.getBool(this, Prefs.KEY_SF_FOV_CLAMP, true) ? 1 : 0));
        enqueueCmd("CFG sf_fov_scale " + Prefs.getInt(this, Prefs.KEY_SF_FOV_SCALE, 88));
        enqueueCmd("CFG laser_mode " + (Prefs.getBool(this, Prefs.KEY_LASER_MODE, true) ? 1 : 0));
        enqueueCmd("CFG laser_beam " + (Prefs.getBool(this, Prefs.KEY_LASER_BEAM, true) ? 1 : 0));
        enqueueCmd(String.format(Locale.US, "CFG laser_sens %.2f", Prefs.getFloat(this, Prefs.KEY_AIR_SENS, 1.0f)));
        enqueueCmd("CFG clap_toggle " + (Prefs.getBool(this, Prefs.KEY_CLAP_TOGGLE, true) ? 1 : 0));
        enqueueCmd("CFG hz_boot_lock " + (Prefs.getBool(this, Prefs.KEY_HZ_BOOT_LOCK, true) ? 1 : 0));
        enqueueCmd("MULTI_AUDIO " + (Prefs.getBool(this, Prefs.KEY_MULTI_AUDIO, true) ? 1 : 0));
        enqueueCmd("BYPASS " + (Prefs.getBool(this, Prefs.KEY_BYPASS_CHARGING, true) ? 1 : 0)
                + " " + Prefs.getInt(this, Prefs.KEY_BYPASS_LIMIT, 80));
        enqueueCmd("BATT_QUERY");
        enqueueCmd("WM_HID " + (Prefs.getBool(this, Prefs.KEY_WM_HID_ENABLED, false) ? 1 : 0));
        enqueueCmd("WM_HID_MODE " + Prefs.getInt(this, Prefs.KEY_WM_HID_MODE, 0));
        enqueueCmd("WM_HID_QUERY");
        enqueueCmd("VKB_CFG "
                + (Prefs.getBool(this, Prefs.KEY_VKB_BOOST, true) ? 1 : 0) + " "
                + Prefs.getInt(this, Prefs.KEY_VKB_SCALE, 135) + " "
                + Prefs.getInt(this, Prefs.KEY_VKB_Y_CM, 10) + " "
                + Prefs.getInt(this, Prefs.KEY_VKB_Z_CM, -8) + " "
                + (Prefs.getBool(this, Prefs.KEY_VKB_SWYPE, true) ? 1 : 0));
        enqueueCmd("POKE_CFG "
                + (Prefs.getBool(this, Prefs.KEY_POKE_EN, true) ? 1 : 0) + " "
                + Prefs.getInt(this, Prefs.KEY_POKE_MIN_DIST_CM, 32) + " "
                + Prefs.getInt(this, Prefs.KEY_POKE_HOVER_CM, 9) + " "
                + Prefs.getInt(this, Prefs.KEY_POKE_TOUCH_MM, 8));
        enqueueCmd("SNAP_CFG "
                + (Prefs.getBool(this, Prefs.KEY_RING_EN, true) ? 1 : 0) + " "
                + Prefs.getInt(this, Prefs.KEY_RING_DIST_CM, 46) + " "
                + (Prefs.getBool(this, Prefs.KEY_SNAP_EN, true) ? 1 : 0) + " "
                + Prefs.getInt(this, Prefs.KEY_SNAP_GAP_CM, 3));
    }

    private void enqueueCmd(String line) {
        if (!cmdQueue.offer(line + "\n")) {
            cmdQueue.poll();
            cmdQueue.offer(line + "\n");
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor == puckProximity) {
            float maxR = Math.max(1.0f, puckProximity.getMaximumRange());
            proxNear = (event.values[0] < maxR * 0.5f);
            return;
        }
        if (event.sensor == puckGameRot) {
            if (!cfgAirMouse || !isDaemonConnected || isWalkSleeping) {
                hasLastAbsAngle = false;
                absAccX = absAccY = 0f;
                laserFilter.reset();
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
            long nowMs = event.timestamp / 1_000_000L;

            AirMouseActivityGate.Transition tr = activityGate.update(
                    nowMs, latestGyroMag, latestNgz, yawRad, pitchRad, padTouchActive, cfgAutoSleep);
            if (tr == AirMouseActivityGate.Transition.WOKE) {
                isAutoSleeping = false;
                autoSleepReason = "";
                hasLastAbsAngle = false;
                laserFilter.reset();
                enqueueCmd("L_WAKE");
                notifyUi();
            } else if (tr == AirMouseActivityGate.Transition.SLEPT_FLAT
                    || tr == AirMouseActivityGate.Transition.SLEPT_IDLE) {
                isAutoSleeping = true;
                autoSleepReason = activityGate.getSleepReason();
                hasNewLaserPose.set(false);
                hasLastAbsAngle = false;
                absAccX = absAccY = 0f;
                laserFilter.reset();
                enqueueCmd("L_SLEEP");
                notifyUi();
            }

            if (!activityGate.isActive()) {
                return;
            }

            laserFilter.filter(event.timestamp, yawRad, pitchRad);
            double filtYawRad = laserFilter.getYawRad();
            double filtPitchRad = laserFilter.getPitchRad();

            if (cfgLaserMode && isSfFovHookActive) {
                latestLaserYawUrad.set((int) Math.round(filtYawRad * 1_000_000.0));
                latestLaserPitchUrad.set((int) Math.round(filtPitchRad * 1_000_000.0));
                hasNewLaserPose.set(true);
            } else {
                // Non-SpaceFlinger fallback: gravity-locked GameRotationVector deltas
                if (!hasLastAbsAngle) {
                    lastAbsYawRad = filtYawRad;
                    lastAbsPitchRad = filtPitchRad;
                    hasLastAbsAngle = true;
                    return;
                }
                double dYaw = filtYawRad - lastAbsYawRad;
                if (dYaw > Math.PI) dYaw -= 2.0 * Math.PI;
                if (dYaw < -Math.PI) dYaw += 2.0 * Math.PI;
                double dPitch = filtPitchRad - lastAbsPitchRad;
                lastAbsYawRad = filtYawRad;
                lastAbsPitchRad = filtPitchRad;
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
            if (gn > 2.0f) {
                latestNgz = gravity[2] / gn;
            }

            // Optional Walking / Pocket Vertical Sleep Lock (locks touchpad + laser in pocket)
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
                            accRollMdeg = 0f;
                            activityGate.resetToSleeping(lastAbsYawRad, lastAbsPitchRad);
                            laserFilter.reset();
                            isAutoSleeping = true;
                            enqueueCmd("WALK_SLEEP 1");
                            overlayManager.updateInputV2Visual(cfgInputV2, cfgRightHanded, true);
                            mainHandler.post(() -> {
                                overlayManager.showTempleBanner(
                                        getString(R.string.toast_walk_sleep_title),
                                        getString(R.string.toast_walk_sleep_sub),
                                        R.drawable.ic_hud_sleep,
                                        TempleHudView.ACCENT_SKY
                                );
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
                                overlayManager.showTempleBanner(
                                        getString(R.string.toast_walk_wake_title),
                                        "",
                                        R.drawable.ic_hud_pointer,
                                        TempleHudView.ACCENT_GREEN
                                );
                                notifyUi();
                            });
                        }
                    } else {
                        walkWakeCondSinceMs = 0L;
                    }
                }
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
            if (dt <= 0f || dt > 0.1f) return;

            float wx = event.values[0];
            float wy = event.values[1];
            float wz = event.values[2];
            latestGyroMag = (float) Math.sqrt(wx * wx + wy * wy + wz * wz);

            if (!cfgAirMouse || !isDaemonConnected || isWalkSleeping) return;

            // Gravity-projected wrist roll for Drag Depth control & Level 2 Force-Hold Digital Crown Zoom
            float gx = gravity[0], gy = gravity[1], gz = gravity[2];
            float gNorm = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
            float rollRate;
            if (gNorm > 2.0f) {
                float ux = gx / gNorm, uy = gy / gNorm, uz = gz / gNorm;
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
                    float hfx = uy * ruz - uz * ruy;
                    float hfy = uz * rux - ux * ruz;
                    float hfz = ux * ruy - uy * rux;
                    rollRate = wx * hfx + wy * hfy + wz * hfz;
                } else {
                    rollRate = wy;
                }
            } else {
                rollRate = wy;
            }

            if (Math.abs(rollRate) > 0.03f) {
                accRollMdeg += (float) (Math.toDegrees(rollRate * dt) * 1000.0);
                int ri = (int) accRollMdeg;
                if (ri != 0) {
                    accRollMdeg -= ri;
                    pendingRollMdeg.addAndGet(ri);
                }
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
                            sb.append("LU ").append(latestLaserYawUrad.get()).append(' ')
                                    .append(latestLaserPitchUrad.get()).append('\n');
                        }
                        int droll = pendingRollMdeg.getAndSet(0);
                        if (droll != 0) {
                            sb.append("R ").append(droll).append('\n');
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
                    enqueueCmd("L_SLEEP");
                    enqueueCmd("PANEL_GET");
                    enqueueCmd("FOLLOW_GET");
                    enqueueCmd("TILE_GET");
                    enqueueCmd("SNAP_GET");
                    enqueueCmd("DIM_QUERY");
                    enqueueCmd("OTA_STATUS");
                    enqueueCmd("DPIN_EDID_STATUS");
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
                enqueueCmd("HZ_GET");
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
                int lpPct = Integer.parseInt(parts[3]);
                boolean airOn = Integer.parseInt(parts[4]) != 0;
                int count = Integer.parseInt(parts[5]);
                padTouchActive = (count > 0 || dragging);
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
            // Transient runtime fallback only: switch cleanly to software pointing without startup toast noise.
            cfgLaserMode = false;
            Log.i(TAG, "SpaceFlinger laser hook inactive; using software pointing fallback");
            notifyUi();
        } else if (line.startsWith("G ")) {
            // Format: G <gest_id> <label>
            int sp1 = line.indexOf(' ');
            int sp2 = line.indexOf(' ', sp1 + 1);
            if (sp2 > sp1) {
                try {
                    int gid = Integer.parseInt(line.substring(sp1 + 1, sp2));
                    String label = line.substring(sp2 + 1);
                    lastGestureLabel = UiLabels.formatGestureLabel(gid, label, LocaleHelper.getActiveLocale(this));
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
                lastGestureLabel = getString(muted ? R.string.toast_hand_muted_title : R.string.toast_hand_resumed_title);
                mainHandler.post(() -> {
                    playHapticTick();
                    if (overlayManager != null) {
                        overlayManager.showHandMuteToast(muted, fromClap);
                        if (!overlayManager.canShowOverlay()) {
                            Toast.makeText(
                                    AuraService.this,
                                    getString(muted ? R.string.tile_hand_toast_off : R.string.tile_hand_toast_on),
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
                    try {
                        batteryPct = Integer.parseInt(cap);
                        batteryTempC = tempC;
                        batteryLoaded = true;
                    } catch (Throwable ignored) {}
                    batteryTelemetry = getString(
                            R.string.svc_batt_fmt,
                            cap, st, bma, uma, tempC,
                            getString(byp ? R.string.common_enabled : R.string.common_disabled),
                            endPct
                    );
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
                    String mStr = getString(mode == 0 ? R.string.wired_mode_abs_short : R.string.wired_mode_rel);
                    String calStr;
                    if (mode != 0) {
                        calStr = getString(R.string.svc_wm_cal_rel);
                    } else if (calSt == 1) {
                        calStr = getString(R.string.svc_wm_cal_auto);
                    } else if (calSt == 2) {
                        calStr = getString(R.string.svc_wm_cal_autolocked, p[5], p[7]);
                    } else if (calSt == 3) {
                        calStr = getString(R.string.svc_wm_cal_manual, p[5], p[7]);
                    } else if (calSt == 4) {
                        calStr = getString(R.string.svc_wm_cal_allow);
                    } else {
                        calStr = getString(R.string.svc_wm_cal_pending);
                    }
                    if (!en) {
                        wmHidTelemetry = getString(R.string.svc_wm_disabled);
                    } else if (!hidg) {
                        wmHidTelemetry = getString(R.string.svc_wm_no_hidg);
                    } else if (tid <= 0) {
                        wmHidTelemetry = getString(R.string.svc_wm_open_window, mStr);
                    } else {
                        wmHidTelemetry = getString(R.string.svc_wm_active, mStr, calStr);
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
            String[] p = line.substring(9).trim().split("\\s+");
            if (p.length >= 1 && !p[0].isEmpty()) {
                activeHzMode = p[0];
                Prefs.putString(this, Prefs.KEY_REFRESH_MODE, p[0]);
            }
            if (p.length >= 2) {
                try {
                    liveHardwareHz = Float.parseFloat(p[1]);
                } catch (Throwable ignored) {}
            }
            notifyUi();
        } else if (line.startsWith("DPIN_STAT ")) {
            // DPIN_STAT <connected 0|1> <w> <h> <fps> <enhanced|stock> <can_switch 0|1>
            String[] p = line.split(" ");
            if (p.length >= 7) {
                try {
                    dpinConnected = "1".equals(p[1]);
                    dpinWidth = Integer.parseInt(p[2]);
                    dpinHeight = Integer.parseInt(p[3]);
                    dpinFps = Integer.parseInt(p[4]);
                    dpinEdidEnhanced = "enhanced".equals(p[5]);
                    dpinCanSwitch = "1".equals(p[6]);
                    notifyUi();
                } catch (Throwable ignored) {}
            }
        } else if (line.startsWith("DPIN_SWITCH_RES ")) {
            String rest = line.substring(16).trim();
            int sp = rest.indexOf(' ');
            String raw = (sp > 0) ? rest.substring(sp + 1).trim() : rest;
            String msg = localizeDpinSwitchMessage(raw);
            dpinSwitchBusy = false;
            dpinSwitchMessage = msg;
            notifyUi();
            mainHandler.post(() -> Toast.makeText(AuraService.this, msg, Toast.LENGTH_LONG).show());
        } else if (line.startsWith("OTA_JSON ")) {
            latestOtaStatus = OtaState.parseOtaStatusJson(line.substring(9).trim());
            notifyUi();
        } else if (line.startsWith("OTA_PREP_RES ")) {
            OtaState.OtaPrepareResult res = OtaState.parsePrepareResponse(line);
            lastOtaPrepareResult = res;
            otaPrepareBusy = false;
            if (res.ok) {
                String backupSuffix = res.backupPath.isEmpty()
                        ? ""
                        : getString(R.string.svc_ota_prep_backup, res.backupPath);
                otaPrepareMessage = getString(R.string.svc_ota_prep_ok, res.targetSlot, backupSuffix);
            } else {
                otaPrepareMessage = getString(R.string.svc_ota_prep_fail, res.reason);
            }
            notifyUi();
        } else if (line.startsWith("UPDATE_PROGRESS ")) {
            String raw = line.substring(16).trim();
            selfUpdateStatus = localizeUpdateProgress(raw);
            notifyUi();
        } else if (line.startsWith("UPDATE_RES ")) {
            String rest = line.substring(11).trim();
            int sp = rest.indexOf(' ');
            boolean ok = (sp > 0) ? "1".equals(rest.substring(0, sp)) : "1".equals(rest);
            String raw = (sp > 0) ? rest.substring(sp + 1).trim() : rest;
            String msg = localizeUpdateResult(raw);
            selfUpdateBusy = false;
            selfUpdateSuccess = ok;
            selfUpdateStatus = (ok ? "✓ " : "✗ ") + msg;
            cleanupUpdateCacheFiles();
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
        } else if (line.startsWith("FOLLOW_STAT")) {
            String csv = (line.length() > 11) ? line.substring(11).trim() : "";
            Map<Integer, Integer> next = new HashMap<>();
            if (!csv.isEmpty()) {
                String[] pairs = csv.split(",");
                for (String pair : pairs) {
                    int colon = pair.indexOf(':');
                    if (colon > 0) {
                        try {
                            int tid = Integer.parseInt(pair.substring(0, colon).trim());
                            int mode = Integer.parseInt(pair.substring(colon + 1).trim());
                            if (tid > 0 && (mode == 1 || mode == 2)) {
                                next.put(tid, mode);
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
            synchronized (followLock) {
                followModes.clear();
                followModes.putAll(next);
            }
            notifyPanelListeners();
            notifyUi();
        } else if (line.startsWith("SNAP_STAT ")) {
            String[] p = line.substring(10).trim().split("\\s+");
            if (p.length >= 5) {
                try {
                    lastRingEn = Integer.parseInt(p[0]) != 0;
                    lastRingDistCm = Math.max(34, Math.min(72, Integer.parseInt(p[1])));
                    lastSnapEn = Integer.parseInt(p[2]) != 0;
                    lastSnapGapCm = Math.max(1, Math.min(8, Integer.parseInt(p[3])));
                    String[] ts = p[4].split(",");
                    synchronized (ringLock) {
                        for (int i = 0; i < 3; i++) {
                            lastRingTids[i] = (i < ts.length) ? Math.max(0, Integer.parseInt(ts[i].trim())) : 0;
                        }
                    }
                    Prefs.putBool(this, Prefs.KEY_RING_EN, lastRingEn);
                    Prefs.putInt(this, Prefs.KEY_RING_DIST_CM, lastRingDistCm);
                    Prefs.putBool(this, Prefs.KEY_SNAP_EN, lastSnapEn);
                    Prefs.putInt(this, Prefs.KEY_SNAP_GAP_CM, lastSnapGapCm);
                    notifyPanelListeners();
                    notifyUi();
                } catch (Throwable ignored) {}
            }
        } else if (line.startsWith("VKB_STAT ") || line.startsWith("POKE_STAT ") || line.startsWith("TILE_NEAR_OK ")) {
            notifyUi();
        } else if (line.startsWith("TILE_STAT ")) {
            String[] p = line.substring(10).trim().split("\\s+");
            if (p.length >= 5) {
                try {
                    lastTilePreset = Math.max(1, Math.min(5, Integer.parseInt(p[0])));
                    lastTileDistCm = Math.max(100, Math.min(240, Integer.parseInt(p[1])));
                    lastTileGapCm = Math.max(1, Math.min(10, Integer.parseInt(p[2])));
                    lastTileWrapPct = Math.max(0, Math.min(100, Integer.parseInt(p[3])));
                    lastTiledCount = Math.max(0, Integer.parseInt(p[4]));
                    Prefs.putInt(this, Prefs.KEY_TILE_PRESET, lastTilePreset);
                    Prefs.putInt(this, Prefs.KEY_TILE_DIST_CM, lastTileDistCm);
                    Prefs.putInt(this, Prefs.KEY_TILE_GAP_CM, lastTileGapCm);
                    Prefs.putInt(this, Prefs.KEY_TILE_WRAP_PCT, lastTileWrapPct);
                    notifyPanelListeners();
                    notifyUi();
                } catch (Throwable ignored) {}
            }
        }
    }

    private String localizeDpinSwitchMessage(String code) {
        if ("OK_ENHANCED".equals(code)) return getString(R.string.svc_dpin_ok_enhanced);
        if ("OK_STOCK".equals(code)) return getString(R.string.svc_dpin_ok_stock);
        if ("ERR_NO_TOOL".equals(code)) return getString(R.string.svc_dpin_err_no_tool);
        if ("ERR_UNPLUG_CABLE".equals(code)) return getString(R.string.svc_dpin_err_unplug);
        if ("ERR_BUSY".equals(code)) return getString(R.string.wired_edid_busy_toast);
        return code;
    }

    private String localizeUpdateProgress(String code) {
        if ("STAGE_SUITE".equals(code)) return getString(R.string.svc_upd_stage_suite);
        if ("STAGE_APK".equals(code)) return getString(R.string.svc_upd_stage_apk);
        return code;
    }

    private String localizeUpdateResult(String raw) {
        if ("OK_BOTH".equals(raw)) return getString(R.string.svc_upd_ok_both);
        if ("OK_SUITE".equals(raw)) return getString(R.string.svc_upd_ok_suite);
        if ("OK_APK".equals(raw)) return getString(R.string.svc_upd_ok_apk);
        if ("ERR_NO_KSUD".equals(raw)) return getString(R.string.svc_upd_err_no_ksud);
        if ("ERR_STAGE_APK".equals(raw)) return getString(R.string.svc_upd_err_stage_apk);
        if ("ERR_BUSY".equals(raw)) return getString(R.string.svc_upd_err_busy);
        if (raw.startsWith("ERR_KSUD_FAIL ")) {
            return getString(R.string.svc_upd_err_ksud_fail, raw.substring("ERR_KSUD_FAIL ".length()));
        }
        if (raw.startsWith("ERR_PM_FAIL ")) {
            return getString(R.string.svc_upd_err_pm_fail, raw.substring("ERR_PM_FAIL ".length()));
        }
        return raw;
    }

    private void notifyPanelListeners() {
        for (Runnable r : panelListeners) {
            mainHandler.post(r);
        }
    }

    // ---------------- XREAL 3-Mode Temple Button Controller ----------------

    private void handleTempleCommand(String cmd) {
        if ("RECENTER".equals(cmd)) {
            overlayManager.showTempleBanner(
                    getString(R.string.toast_recenter_title),
                    "",
                    R.drawable.ic_hud_pointer,
                    TempleHudView.ACCENT_SKY
            );
            return;
        }
        if (cmd.startsWith("BANNER ")) {
            String raw = cmd.substring(7).trim();
            if (raw.contains("投屏光标已自动锁定")) {
                overlayManager.showTempleBanner(
                        getString(R.string.svc_wm_cal_locked),
                        "",
                        R.drawable.ic_xr_monitor,
                        TempleHudView.ACCENT_GREEN
                );
            } else {
                String clean = raw.replace("✓ ", "").replace("⌖ ", "").trim();
                overlayManager.showTempleBanner(clean, "", R.drawable.ic_hud_pointer, TempleHudView.ACCENT_SKY);
            }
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

    // ---------------- GitHub Release Checker & Verified PC-Free Self-Updater ----------------

    private static final int MAX_REDIRECTS = 5;
    private static final long MAX_DOWNLOAD_BYTES = 64L * 1024L * 1024L;

    private void startCheckGitHubRelease() {
        if (releaseCheckBusy) return;
        releaseCheckBusy = true;
        releaseCheckMessage = getString(R.string.svc_rel_checking);
        notifyUi();
        new Thread(() -> {
            try {
                String json = fetchHttpsText(OtaState.GITHUB_LATEST_RELEASE_URL, "application/vnd.github+json");
                OtaState.ReleaseInfo rel = OtaState.parseGitHubReleaseJson(json);
                if (rel == null) {
                    releaseCheckMessage = getString(R.string.svc_rel_parse_err);
                } else {
                    latestRelease = rel;
                    String localVer = getInstalledAppVersionName();
                    boolean newer = OtaState.isNewerVersion(rel.tagName, localVer);
                    releaseCheckMessage = newer
                            ? getString(R.string.svc_rel_found, rel.tagName, localVer)
                            : getString(R.string.svc_rel_latest, rel.tagName, localVer);
                }
            } catch (Throwable t) {
                Log.w(TAG, "GitHub release check failed", t);
                releaseCheckMessage = getString(R.string.svc_rel_fail, safeErrMsg(t));
            } finally {
                releaseCheckBusy = false;
                notifyUi();
            }
        }, "AuraReleaseCheck").start();
    }

    private void startDownloadAndInstallUpdate() {
        if (selfUpdateBusy) return;
        final OtaState.ReleaseInfo rel = latestRelease;
        if (rel == null || !rel.hasInstallableAsset()) {
            selfUpdateStatus = getString(R.string.svc_upd_need_check);
            notifyUi();
            return;
        }
        if (!isDaemonConnected) {
            selfUpdateStatus = getString(R.string.svc_upd_no_daemon);
            notifyUi();
            return;
        }
        selfUpdateBusy = true;
        selfUpdateSuccess = false;
        selfUpdateStatus = getString(R.string.svc_upd_fetch_sums);
        notifyUi();

        new Thread(() -> {
            File zipFile = null;
            File apkFile = null;
            try {
                if (rel.shaSumsUrl.isEmpty()) {
                    throw new IllegalStateException(getString(R.string.svc_upd_no_sums));
                }
                String sumsText = fetchHttpsText(rel.shaSumsUrl, "text/plain");
                Map<String, String> sums = OtaState.parseSha256Sums(sumsText);
                if (sums.isEmpty()) {
                    throw new IllegalStateException(getString(R.string.svc_upd_empty_sums));
                }

                String zipPathArg = null;
                String apkPathArg = null;
                File cacheDir = getCacheDir();

                if (rel.hasSuiteZip()) {
                    String expected = sums.get(rel.suiteZipName);
                    if (expected == null) {
                        throw new IllegalStateException(getString(R.string.svc_upd_missing_hash, rel.suiteZipName));
                    }
                    zipFile = new File(cacheDir, "aurahacks_upd_suite.zip");
                    String actual = downloadHttpsFileWithSha256(rel.suiteZipUrl, zipFile, rel.suiteZipName, rel.suiteZipSize);
                    if (!OtaState.verifySha256Hex(expected, actual)) {
                        zipFile.delete();
                        throw new IllegalStateException(getString(R.string.svc_upd_hash_mismatch, rel.suiteZipName));
                    }
                    zipPathArg = OtaState.normalizeCachePath(zipFile.getAbsolutePath());
                }

                if (rel.hasApk()) {
                    String expected = sums.get(rel.apkName);
                    if (expected == null) {
                        throw new IllegalStateException(getString(R.string.svc_upd_missing_hash, rel.apkName));
                    }
                    apkFile = new File(cacheDir, "aurahacks_upd_app.apk");
                    String actual = downloadHttpsFileWithSha256(rel.apkUrl, apkFile, rel.apkName, rel.apkSize);
                    if (!OtaState.verifySha256Hex(expected, actual)) {
                        apkFile.delete();
                        throw new IllegalStateException(getString(R.string.svc_upd_hash_mismatch, rel.apkName));
                    }
                    apkPathArg = OtaState.normalizeCachePath(apkFile.getAbsolutePath());
                }

                String cmd = OtaState.buildSelfUpdateCmd(zipPathArg, apkPathArg);
                if (cmd == null) {
                    throw new IllegalStateException(getString(R.string.svc_upd_unsafe_path));
                }
                selfUpdateStatus = getString(R.string.svc_upd_installing_daemon);
                notifyUi();
                enqueueCmd(cmd);
            } catch (Throwable t) {
                Log.w(TAG, "Self-update download/verify failed", t);
                if (zipFile != null) zipFile.delete();
                if (apkFile != null) apkFile.delete();
                selfUpdateBusy = false;
                selfUpdateSuccess = false;
                selfUpdateStatus = getString(R.string.svc_upd_fail, safeErrMsg(t));
                notifyUi();
            }
        }, "AuraSelfUpdate").start();
    }

    private HttpURLConnection openHttpsWithRedirects(String urlStr, String acceptHeader) throws Exception {
        String current = urlStr;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (current == null || !current.startsWith("https://")) {
                throw new IllegalArgumentException(getString(R.string.svc_upd_https_only));
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "AuraHacks-Updater/4.0");
            if (acceptHeader != null && !acceptHeader.isEmpty()) {
                conn.setRequestProperty("Accept", acceptHeader);
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IllegalStateException(getString(R.string.svc_upd_redirect_missing));
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect();
                throw new IllegalStateException("HTTP " + code);
            }
            return conn;
        }
        throw new IllegalStateException(getString(R.string.svc_upd_redirect_many));
    }

    private String fetchHttpsText(String urlStr, String acceptHeader) throws Exception {
        HttpURLConnection conn = openHttpsWithRedirects(urlStr, acceptHeader);
        try (InputStream is = conn.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > 512 * 1024) throw new IllegalStateException(getString(R.string.svc_upd_resp_large));
                bos.write(buf, 0, n);
            }
            return bos.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    private String downloadHttpsFileWithSha256(String urlStr, File dst, String label, long expectedSize) throws Exception {
        HttpURLConnection conn = openHttpsWithRedirects(urlStr, "application/octet-stream");
        long contentLen = conn.getContentLengthLong();
        if (contentLen <= 0) contentLen = expectedSize;
        if (contentLen > MAX_DOWNLOAD_BYTES) {
            conn.disconnect();
            throw new IllegalStateException(getString(R.string.svc_upd_file_large));
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        long done = 0L;
        long lastUiMs = 0L;
        try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) {
                done += n;
                if (done > MAX_DOWNLOAD_BYTES) {
                    throw new IllegalStateException(getString(R.string.svc_upd_file_large));
                }
                fos.write(buf, 0, n);
                md.update(buf, 0, n);
                long now = System.currentTimeMillis();
                if (now - lastUiMs >= 200) {
                    lastUiMs = now;
                    if (contentLen > 0) {
                        int pct = (int) Math.min(100L, (done * 100L) / contentLen);
                        selfUpdateStatus = getString(R.string.svc_upd_dl_pct, label, pct);
                    } else {
                        selfUpdateStatus = getString(R.string.svc_upd_dl_kb, label, (int) (done / 1024L));
                    }
                    notifyUi();
                }
            }
            fos.flush();
        } finally {
            conn.disconnect();
        }
        return OtaState.toHex(md.digest());
    }

    private void cleanupUpdateCacheFiles() {
        try {
            File cache = getCacheDir();
            File f1 = new File(cache, "aurahacks_upd_suite.zip");
            File f2 = new File(cache, "aurahacks_upd_app.apk");
            if (f1.exists()) f1.delete();
            if (f2.exists()) f2.delete();
        } catch (Throwable ignored) {}
    }

    private String getInstalledAppVersionName() {
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return vn != null ? vn : "4.0";
        } catch (Throwable t) {
            return "4.0";
        }
    }

    private static String safeErrMsg(Throwable t) {
        String m = t.getMessage();
        return (m != null && !m.isEmpty()) ? m : t.getClass().getSimpleName();
    }

    private void notifyUi() {
        Runnable cb = onStatusChanged;
        if (cb != null) mainHandler.post(cb);
    }
}
