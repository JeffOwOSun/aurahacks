package com.xreal.aurahacks;

import android.app.Activity;
import android.graphics.Color;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hardware-accelerated H.264 Virtual Monitor receiver for AuraDesk (corporate Mac ultrawide / multi-monitor).
 *
 * Protocol (TCP, big-endian, 16-byte frame header + Annex-B H.264 payload):
 *   [0..3]   Magic "AURD" (0x41555244)
 *   [4..5]   uint16 width
 *   [6..7]   uint16 height
 *   [8..9]   uint16 flags (bit0 = keyframe/config, bit1 = keepalive)
 *   [10..11] uint16 reserved
 *   [12..15] uint32 payloadLength
 *
 * Launch multiple instances on ports 19850, 19851, 19852 for simultaneous floating XR monitors!
 */
public class VirtualMonitorActivity extends Activity implements SurfaceHolder.Callback {
    private static final String TAG = "AuraDesk.Rx";
    private static final int MAGIC_AURD = 0x41555244;
    private static final int MAX_PACKET_BYTES = 8 * 1024 * 1024;

    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_LABEL = "label";

    private int listenPort = 19850;
    private String monitorLabel = "主屏 / 超宽屏";

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private TextView statusBadge;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile Surface activeSurface;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile ServerSocket serverSocket;
    private volatile Socket clientSocket;
    private Thread rxThread;

    private MediaCodec decoder;
    private int curWidth = 0;
    private int curHeight = 0;
    private long frameCount = 0;
    private long fpsWindowStartMs = 0;
    private int fpsFrames = 0;

    private final Runnable hideBadgeRunnable = () -> {
        if (statusBadge != null) {
            statusBadge.animate().alpha(0f).setDuration(400).withEndAction(() -> {
                if (statusBadge != null) statusBadge.setVisibility(View.GONE);
            }).start();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (getIntent() != null) {
            listenPort = getIntent().getIntExtra(EXTRA_PORT, 19850);
            String lbl = getIntent().getStringExtra(EXTRA_LABEL);
            if (lbl != null && !lbl.isEmpty()) monitorLabel = lbl;
        }
        setTitle("AuraDesk · " + monitorLabel + " (:" + listenPort + ")");

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(this);
        FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        rootLayout.addView(surfaceView, svLp);

        statusBadge = new TextView(this);
        statusBadge.setTextColor(Color.WHITE);
        statusBadge.setBackgroundColor(Color.argb(190, 14, 22, 34));
        statusBadge.setTextSize(14f);
        int pad = Math.round(14 * getResources().getDisplayMetrics().density);
        statusBadge.setPadding(pad, pad / 2, pad, pad / 2);
        statusBadge.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        rootLayout.addView(statusBadge, bLp);

        // Tap anywhere on the monitor window to momentarily peek status
        rootLayout.setOnClickListener(v -> {
            if (curWidth > 0 && curHeight > 0) {
                showBadge(String.format(Locale.US, "AuraDesk · %s · %dx%d · :%d",
                        monitorLabel, curWidth, curHeight, listenPort), true);
            }
        });

        setContentView(rootLayout);
        showBadge("等待 Mac AuraDesk 连接…\n端口 :" + listenPort + " (" + monitorLabel + ")\n请拖动窗口边缘调整至喜欢的超宽比例", false);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        activeSurface = holder.getSurface();
        startReceiverThread();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        activeSurface = holder.getSurface();
        if (curWidth > 0 && curHeight > 0) {
            applyAspectRatioLayout(curWidth, curHeight);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        activeSurface = null;
        stopReceiverThread();
    }

    @Override
    protected void onDestroy() {
        stopReceiverThread();
        super.onDestroy();
    }

    private void showBadge(String text, boolean autoHide) {
        mainHandler.removeCallbacks(hideBadgeRunnable);
        mainHandler.post(() -> {
            if (statusBadge == null) return;
            statusBadge.animate().cancel();
            statusBadge.setAlpha(1f);
            statusBadge.setVisibility(View.VISIBLE);
            statusBadge.setText(text);
            if (autoHide) {
                mainHandler.postDelayed(hideBadgeRunnable, 2600);
            }
        });
    }

    private void applyAspectRatioLayout(int videoW, int videoH) {
        mainHandler.post(() -> {
            if (rootLayout == null || surfaceView == null || videoW <= 0 || videoH <= 0) return;
            int rw = rootLayout.getWidth();
            int rh = rootLayout.getHeight();
            if (rw <= 0 || rh <= 0) return;

            float videoAspect = (float) videoW / (float) videoH;
            float viewAspect = (float) rw / (float) rh;
            int targetW, targetH;
            if (viewAspect > videoAspect) {
                targetH = rh;
                targetW = Math.round(rh * videoAspect);
            } else {
                targetW = rw;
                targetH = Math.round(rw / videoAspect);
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
            if (lp.width != targetW || lp.height != targetH) {
                lp.width = targetW;
                lp.height = targetH;
                lp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(lp);
            }
        });
    }

    private void startReceiverThread() {
        if (running.getAndSet(true)) return;
        rxThread = new Thread(this::receiverLoop, "AuraDeskRx-" + listenPort);
        rxThread.start();
    }

    private void stopReceiverThread() {
        running.set(false);
        closeQuietly(clientSocket);
        closeQuietly(serverSocket);
        clientSocket = null;
        serverSocket = null;
        if (rxThread != null) {
            rxThread.interrupt();
            rxThread = null;
        }
        releaseDecoder();
    }

    private void receiverLoop() {
        while (running.get()) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(listenPort));
                serverSocket = ss;
                Log.i(TAG, "Listening on TCP :" + listenPort);

                while (running.get()) {
                    showBadge("等待 Mac AuraDesk 连接…\n端口 :" + listenPort + " (" + monitorLabel + ")", false);
                    Socket cli = ss.accept();
                    cli.setTcpNoDelay(true);
                    cli.setReceiveBufferSize(1024 * 1024);
                    clientSocket = cli;
                    Log.i(TAG, "Mac AuraDesk connected on :" + listenPort);
                    showBadge("已连接 AuraDesk，正在同步画面…", false);
                    handleClientStream(cli);
                    closeQuietly(cli);
                    clientSocket = null;
                    releaseDecoder();
                }
            } catch (Throwable t) {
                if (running.get()) {
                    Log.w(TAG, "Server loop error on :" + listenPort + ": " + t.getMessage());
                    try { Thread.sleep(800); } catch (InterruptedException ignored) {}
                }
            } finally {
                closeQuietly(serverSocket);
                serverSocket = null;
                releaseDecoder();
            }
        }
    }

    private void handleClientStream(Socket cli) {
        try {
            DataInputStream dis = new DataInputStream(new BufferedInputStream(cli.getInputStream(), 256 * 1024));
            byte[] payload = new byte[256 * 1024];
            fpsWindowStartMs = System.currentTimeMillis();
            fpsFrames = 0;

            while (running.get()) {
                int magic = dis.readInt();
                if (magic != MAGIC_AURD) {
                    Log.w(TAG, "Bad magic: 0x" + Integer.toHexString(magic));
                    return;
                }
                int w = dis.readUnsignedShort();
                int h = dis.readUnsignedShort();
                int flags = dis.readUnsignedShort();
                dis.readUnsignedShort(); // reserved
                int len = dis.readInt();
                if (len < 0 || len > MAX_PACKET_BYTES) {
                    Log.w(TAG, "Invalid packet len=" + len);
                    return;
                }
                if (len == 0 || (flags & 2) != 0) {
                    if (len > 0) dis.skipBytes(len);
                    continue; // keepalive
                }
                if (len > payload.length) {
                    payload = new byte[Math.max(len, payload.length * 2)];
                }
                dis.readFully(payload, 0, len);

                if (w > 0 && h > 0 && (decoder == null || w != curWidth || h != curHeight)) {
                    if (!configureDecoder(w, h)) {
                        return;
                    }
                    applyAspectRatioLayout(w, h);
                    showBadge(String.format(Locale.US, "AuraDesk · %s · %dx%d · 已连接 ✓",
                            monitorLabel, w, h), true);
                }
                if (decoder != null) {
                    feedDecoder(payload, len, (flags & 1) != 0);
                    drainDecoder();
                    fpsFrames++;
                    long now = System.currentTimeMillis();
                    if (now - fpsWindowStartMs >= 5000) {
                        Log.i(TAG, String.format(Locale.US, "Port %d: %dx%d @ %.1f fps",
                                listenPort, curWidth, curHeight, fpsFrames * 1000f / (now - fpsWindowStartMs)));
                        fpsWindowStartMs = now;
                        fpsFrames = 0;
                    }
                }
            }
        } catch (EOFException eof) {
            Log.i(TAG, "Client disconnected cleanly on :" + listenPort);
        } catch (Throwable t) {
            if (running.get()) {
                Log.w(TAG, "Stream error on :" + listenPort + ": " + t.getMessage());
            }
        }
    }

    private boolean configureDecoder(int w, int h) {
        releaseDecoder();
        Surface surf = activeSurface;
        if (surf == null || !surf.isValid()) return false;
        try {
            MediaCodec mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(2 * 1024 * 1024, w * h));
            mc.configure(fmt, surf, null, 0);
            mc.start();
            decoder = mc;
            curWidth = w;
            curHeight = h;
            frameCount = 0;
            Log.i(TAG, "Hardware H.264 MediaCodec configured: " + w + "x" + h);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "configureDecoder failed for " + w + "x" + h, t);
            showBadge("硬件解码初始化失败: " + t.getMessage(), false);
            return false;
        }
    }

    private void feedDecoder(byte[] data, int len, boolean isKey) {
        MediaCodec mc = decoder;
        if (mc == null) return;
        try {
            int inIdx = mc.dequeueInputBuffer(20_000);
            if (inIdx >= 0) {
                ByteBuffer buf = mc.getInputBuffer(inIdx);
                if (buf != null) {
                    buf.clear();
                    buf.put(data, 0, len);
                    long ptsUs = (frameCount++) * 16_666L;
                    int codecFlags = isKey ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    mc.queueInputBuffer(inIdx, 0, len, ptsUs, codecFlags);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "feedDecoder error: " + t.getMessage());
        }
    }

    private void drainDecoder() {
        MediaCodec mc = decoder;
        if (mc == null) return;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (true) {
                int outIdx = mc.dequeueOutputBuffer(info, 0);
                if (outIdx >= 0) {
                    mc.releaseOutputBuffer(outIdx, true);
                } else {
                    break;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "drainDecoder error: " + t.getMessage());
        }
    }

    private void releaseDecoder() {
        MediaCodec mc = decoder;
        decoder = null;
        curWidth = 0;
        curHeight = 0;
        if (mc != null) {
            try { mc.stop(); } catch (Throwable ignored) {}
            try { mc.release(); } catch (Throwable ignored) {}
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try { c.close(); } catch (IOException ignored) {}
        }
    }
}
