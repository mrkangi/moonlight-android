package com.limelight.shell;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;

import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.binding.PlatformBinding;
import com.limelight.computers.ComputerManagerListener;
import com.limelight.computers.ComputerManagerService;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.wol.WakeOnLanSender;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.preferences.StreamSettings;
import com.limelight.utils.ServerHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ShellActivity extends AppCompatActivity {
    private static final String ASSET_ORIGIN = "https://appassets.androidplatform.net";
    private static final String UI_ENTRY_URL = ASSET_ORIGIN + "/ui/index.html";
    private static final String UI_PATH_PREFIX = "/ui/";

    private WebView webView;
    private ComputerManagerService.ComputerManagerBinder managerBinder;
    private boolean serviceBound = false;
    private boolean inForeground = false;
    private boolean pollingActive = false;
    private boolean pageReady = false;

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, ComputerDetails> hostMap = new ConcurrentHashMap<>();
    private final Map<String, List<NvApp>> cachedApps = new ConcurrentHashMap<>();

    // Analog stick repeat tracking for smooth console navigation
    private String activeStickDir = null;
    private Runnable stickRepeatRunnable = null;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName className, IBinder binder) {
            managerBinder = (ComputerManagerService.ComputerManagerBinder) binder;
            executor.execute(() -> {
                if (managerBinder == null) {
                    return;
                }
                managerBinder.waitForReady();
                mainHandler.post(() -> {
                    startComputerUpdates();
                    if (pageReady) {
                        emitEvent("hostsSnapshot", serializeAllHosts().toString());
                    }
                });
            });
        }

        @Override
        public void onServiceDisconnected(ComponentName className) {
            managerBinder = null;
            pollingActive = false;
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        PreferenceManager.setDefaultValues(this, R.xml.preferences, false);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#0A0C10"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        settings.setTextZoom(100);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);

        webView.addJavascriptInterface(new MoonlightBridge(this), "MoonlightBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) {
                    return null;
                }
                String url = request.getUrl().toString();
                if (!url.startsWith(ASSET_ORIGIN + UI_PATH_PREFIX)) {
                    return null;
                }
                String rel = request.getUrl().getPath();
                if (rel == null || !rel.startsWith(UI_PATH_PREFIX)) {
                    return null;
                }
                String assetPath = rel.substring(1); // strip leading '/'
                if (assetPath.endsWith("/")) {
                    assetPath += "index.html";
                }
                try {
                    InputStream is = getAssets().open(assetPath);
                    return new WebResourceResponse(guessMimeType(assetPath), "UTF-8", is);
                } catch (IOException e) {
                    // SPA fallback for client routes
                    if (!assetPath.contains(".")) {
                        try {
                            InputStream is = getAssets().open("ui/index.html");
                            return new WebResourceResponse("text/html", "UTF-8", is);
                        } catch (IOException ignored) {
                            return null;
                        }
                    }
                    LimeLog.warning("Missing UI asset: " + assetPath);
                    return null;
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                emitEvent("hostsSnapshot", serializeAllHosts().toString());
            }
        });

        setContentView(webView);
        webView.loadUrl(UI_ENTRY_URL);

        bindService(new Intent(this, ComputerManagerService.class), serviceConnection, BIND_AUTO_CREATE);
        serviceBound = true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        inForeground = true;
        applyImmersiveMode();
        if (webView != null) {
            webView.onResume();
            webView.requestFocus();
        }
        startComputerUpdates();
        if (pageReady) {
            emitEvent("streamFinished", "{}");
            emitEvent("hostsSnapshot", serializeAllHosts().toString());
        }
    }

    @Override
    protected void onPause() {
        inForeground = false;
        stopStickRepeat();
        stopComputerUpdates();
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopStickRepeat();
        stopComputerUpdates();
        if (serviceBound) {
            unbindService(serviceConnection);
            serviceBound = false;
        }
        executor.shutdownNow();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @SuppressWarnings("deprecation")
    private void applyImmersiveMode() {
        View decor = getWindow().getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        decor.setSystemUiVisibility(flags);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
    }

    private void startComputerUpdates() {
        if (managerBinder == null || !inForeground || pollingActive) {
            return;
        }
        pollingActive = true;
        managerBinder.startPolling(new ComputerManagerListener() {
            @Override
            public void notifyComputerUpdated(final ComputerDetails details) {
                if (details == null || details.uuid == null) {
                    return;
                }
                hostMap.put(details.uuid, details);
                if (pageReady) {
                    try {
                        emitEvent("hostChanged", serializeHost(details).toString());
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private void stopComputerUpdates() {
        if (managerBinder != null && pollingActive) {
            managerBinder.stopPolling();
        }
        pollingActive = false;
    }

    // ---------- Native Gamepad & Back Key Forwarding ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event == null) {
            return super.dispatchKeyEvent(event);
        }
        int code = event.getKeyCode();
        int source = event.getSource();
        boolean isGamepad = (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (source & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD;

        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (code == KeyEvent.KEYCODE_BACK) {
                emitInput("back");
                return true;
            }
            if (isGamepad || isGamepadButtonKey(code)) {
                boolean flip = PreferenceConfiguration.readPreferences(this).flipFaceButtons;
                String action = mapKeyCodeToAction(code, flip);
                if (action != null) {
                    if (event.getRepeatCount() == 0 || isDirectionAction(action)) {
                        emitInput(action);
                    }
                    return true;
                }
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            if (code == KeyEvent.KEYCODE_BACK || (isGamepad && isGamepadButtonKey(code))) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (event != null
                && (event.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && event.getAction() == MotionEvent.ACTION_MOVE) {
            float hx = event.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
            float lx = event.getAxisValue(MotionEvent.AXIS_X);
            float ly = event.getAxisValue(MotionEvent.AXIS_Y);
            float x = Math.abs(hx) > 0.5f ? hx : lx;
            float y = Math.abs(hy) > 0.5f ? hy : ly;

            String dir = null;
            if (x < -0.55f) dir = "left";
            else if (x > 0.55f) dir = "right";
            else if (y < -0.55f) dir = "up";
            else if (y > 0.55f) dir = "down";

            if (dir == null) {
                stopStickRepeat();
            } else if (!dir.equals(activeStickDir)) {
                startStickRepeat(dir);
            }
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private void startStickRepeat(final String dir) {
        stopStickRepeat();
        activeStickDir = dir;
        emitInput(dir);
        stickRepeatRunnable = new Runnable() {
            @Override
            public void run() {
                if (dir.equals(activeStickDir)) {
                    emitInput(dir);
                    mainHandler.postDelayed(this, 110);
                }
            }
        };
        mainHandler.postDelayed(stickRepeatRunnable, 280);
    }

    private void stopStickRepeat() {
        activeStickDir = null;
        if (stickRepeatRunnable != null) {
            mainHandler.removeCallbacks(stickRepeatRunnable);
            stickRepeatRunnable = null;
        }
    }

    private static boolean isGamepadButtonKey(int code) {
        return code == KeyEvent.KEYCODE_BUTTON_A
                || code == KeyEvent.KEYCODE_BUTTON_B
                || code == KeyEvent.KEYCODE_BUTTON_X
                || code == KeyEvent.KEYCODE_BUTTON_Y
                || code == KeyEvent.KEYCODE_BUTTON_L1
                || code == KeyEvent.KEYCODE_BUTTON_R1
                || code == KeyEvent.KEYCODE_BUTTON_START
                || code == KeyEvent.KEYCODE_BUTTON_SELECT
                || code == KeyEvent.KEYCODE_MENU
                || code == KeyEvent.KEYCODE_DPAD_LEFT
                || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_CENTER;
    }

    private static boolean isDirectionAction(String action) {
        return "left".equals(action) || "right".equals(action)
                || "up".equals(action) || "down".equals(action);
    }

    private static String mapKeyCodeToAction(int code, boolean flipFace) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            case KeyEvent.KEYCODE_DPAD_UP: return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case KeyEvent.KEYCODE_DPAD_CENTER: return "confirm";
            case KeyEvent.KEYCODE_BUTTON_A: return flipFace ? "back" : "confirm";
            case KeyEvent.KEYCODE_BUTTON_B: return flipFace ? "confirm" : "back";
            case KeyEvent.KEYCODE_BUTTON_X: return flipFace ? "options" : "actionX";
            case KeyEvent.KEYCODE_BUTTON_Y: return flipFace ? "actionX" : "options";
            case KeyEvent.KEYCODE_BUTTON_L1: return "lb";
            case KeyEvent.KEYCODE_BUTTON_R1: return "rb";
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_MENU:
                return "menu";
            default:
                return null;
        }
    }

    // ---------- JS Bridge Dispatch ----------

    void handleBridgeCall(final int callId, final String method, final String paramsJson) {
        executor.execute(() -> {
            try {
                JSONObject params = paramsJson.isEmpty() ? new JSONObject() : new JSONObject(paramsJson);
                Object result = dispatchMethod(method, params);
                String serialized = result == null ? "null" : result.toString();
                resolveCall(callId, serialized);
            } catch (Exception e) {
                rejectCall(callId, e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
        });
    }

    private Object dispatchMethod(String method, JSONObject params) throws Exception {
        switch (method) {
            case "ready":
                mainHandler.post(() -> {
                    pageReady = true;
                    emitEvent("hostsSnapshot", serializeAllHosts().toString());
                });
                return Boolean.TRUE;

            case "getHosts":
                return serializeAllHosts();

            case "addHost": {
                String address = params.optString("address", "").trim();
                if (address.isEmpty()) {
                    throw new IllegalArgumentException("主机地址不能为空");
                }
                requireBinder();
                String host = address;
                int port = NvHTTP.DEFAULT_HTTP_PORT;
                int colon = address.lastIndexOf(':');
                if (colon > 0 && colon < address.length() - 1 && !address.contains("]")) {
                    try {
                        port = Integer.parseInt(address.substring(colon + 1));
                        host = address.substring(0, colon);
                    } catch (NumberFormatException ignored) {
                    }
                }
                ComputerDetails fake = new ComputerDetails();
                fake.manualAddress = new ComputerDetails.AddressTuple(host, port);
                boolean ok = managerBinder.addComputerBlocking(fake);
                JSONObject ev = new JSONObject();
                ev.put("success", ok);
                emitEvent("addHostResult", ev.toString());
                if (!ok) {
                    throw new IOException("无法连接到指定主机");
                }
                return Boolean.TRUE;
            }

            case "deleteHost": {
                String uuid = params.optString("uuid", "");
                requireBinder();
                ComputerDetails details = findComputer(uuid);
                if (details != null) {
                    managerBinder.removeComputer(details);
                    hostMap.remove(uuid);
                    cachedApps.remove(uuid);
                }
                return Boolean.TRUE;
            }

            case "wakeHost": {
                String uuid = params.optString("uuid", "");
                ComputerDetails details = findComputer(uuid);
                if (details == null || details.macAddress == null) {
                    throw new IOException("未找到该主机的 MAC 地址");
                }
                WakeOnLanSender.sendWolPacket(details);
                return Boolean.TRUE;
            }

            case "pairHost": {
                final String uuid = params.optString("uuid", "");
                final String pin = params.optString("pin", "");
                requireBinder();
                ComputerDetails computer = findComputer(uuid);
                if (computer == null || computer.state == ComputerDetails.State.OFFLINE) {
                    throw new IOException("主机当前离线");
                }
                JSONObject immediate = new JSONObject();
                immediate.put("pin", pin);

                executor.execute(() -> {
                    JSONObject ev = new JSONObject();
                    try {
                        ev.put("uuid", uuid);
                        NvHTTP httpConn = createHttp(computer);
                        if (httpConn.getPairState() == PairingManager.PairState.PAIRED) {
                            ev.put("error", "");
                        } else {
                            PairingManager pm = httpConn.getPairingManager();
                            PairingManager.PairState st = pm.pair(httpConn.getServerInfo(true), pin, null);
                            if (st == PairingManager.PairState.PAIRED) {
                                ComputerDetails stored = managerBinder.getComputer(uuid);
                                if (stored != null) {
                                    stored.serverCert = pm.getPairedCert();
                                }
                                managerBinder.invalidateStateForComputer(uuid);
                                ev.put("error", "");
                            } else if (st == PairingManager.PairState.PIN_WRONG) {
                                ev.put("error", "配对码错误");
                            } else if (st == PairingManager.PairState.ALREADY_IN_PROGRESS) {
                                ev.put("error", "正在配对中，请稍候");
                            } else {
                                ev.put("error", "配对失败");
                            }
                        }
                    } catch (Exception ex) {
                        try {
                            ev.put("error", ex.getMessage() != null ? ex.getMessage() : "配对失败");
                        } catch (Exception ignored) {
                        }
                    }
                    emitEvent("pairResult", ev.toString());
                });
                return immediate;
            }

            case "listApps": {
                final String uuid = params.optString("uuid", "");
                requireBinder();
                final ComputerDetails computer = findComputer(uuid);
                if (computer == null) {
                    throw new IOException("主机不存在");
                }
                final NvHTTP httpConn = createHttp(computer);
                final List<NvApp> apps;
                if (computer.rawAppList != null && !computer.rawAppList.isEmpty()) {
                    apps = NvHTTP.getAppListByReader(new StringReader(computer.rawAppList));
                } else {
                    apps = httpConn.getAppList();
                }
                cachedApps.put(uuid, apps);
                JSONArray arr = new JSONArray();
                for (NvApp app : apps) {
                    JSONObject item = new JSONObject();
                    item.put("id", app.getAppId());
                    item.put("name", app.getAppName());
                    item.put("hdrSupported", app.isHdrSupported());
                    item.put("appCollectorGame", false);
                    item.put("hidden", false);
                    item.put("directLaunch", false);
                    item.put("running", computer.runningGameId != 0 && computer.runningGameId == app.getAppId());
                    item.put("boxartUrl", "");
                    arr.put(item);
                }

                // Fetch box art asynchronously so app list opens immediately
                executor.execute(() -> {
                    for (NvApp app : apps) {
                        try (InputStream is = httpConn.getBoxArt(app)) {
                            if (is == null) continue;
                            byte[] bytes = readAllBytes(is);
                            if (bytes.length == 0) continue;
                            String dataUrl = "data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP);
                            JSONObject ev = new JSONObject();
                            ev.put("uuid", uuid);
                            ev.put("appId", app.getAppId());
                            ev.put("dataUrl", dataUrl);
                            emitEvent("boxArtLoaded", ev.toString());
                        } catch (Exception ignored) {
                        }
                    }
                });
                return arr;
            }

            case "startStream": {
                String uuid = params.optString("uuid", "");
                int appId = params.optInt("appId", 0);
                String appName = params.optString("appName", "Game");
                boolean useVirtualDisplay = params.optBoolean("useVirtualDisplay", false);
                requireBinder();
                ComputerDetails computer = findComputer(uuid);
                if (computer == null) {
                    throw new IOException("主机不存在");
                }
                NvApp target = null;
                List<NvApp> apps = cachedApps.get(uuid);
                if (apps != null) {
                    for (NvApp app : apps) {
                        if (app.getAppId() == appId) {
                            target = app;
                            break;
                        }
                    }
                }
                if (target == null) {
                    target = new NvApp(appName);
                    target.setAppId(appId);
                }
                final NvApp launchApp = target;
                mainHandler.post(() ->
                        ServerHelper.doStart(ShellActivity.this, launchApp, computer, managerBinder, useVirtualDisplay));
                return Boolean.TRUE;
            }

            case "quitApp": {
                String uuid = params.optString("uuid", "");
                requireBinder();
                ComputerDetails computer = findComputer(uuid);
                if (computer == null) {
                    throw new IOException("主机不存在");
                }
                NvHTTP httpConn = createHttp(computer);
                ServerHelper.doQuit(
                        this,
                        httpConn,
                        "",
                        () -> emitEvent("quitAppResult", "{\"error\":\"\"}"),
                        () -> emitEvent("quitAppResult", "{\"error\":\"退出应用失败\"}")
                );
                return Boolean.TRUE;
            }

            case "getPrefs":
                return serializePrefs();

            case "setPrefs":
                applyPrefs(params);
                return Boolean.TRUE;

            case "openNativeSettings":
                mainHandler.post(() -> startActivity(new Intent(ShellActivity.this, StreamSettings.class)));
                return Boolean.TRUE;

            case "quitShell":
                mainHandler.post(this::finish);
                return Boolean.TRUE;

            default:
                throw new IllegalArgumentException("Unknown bridge method: " + method);
        }
    }

    private JSONObject serializePrefs() throws Exception {
        PreferenceConfiguration p = PreferenceConfiguration.readPreferences(this);
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(this);
        JSONObject obj = new JSONObject();
        obj.put("width", p.width);
        obj.put("height", p.height);
        obj.put("fps", Math.round(p.fps));
        obj.put("bitrateKbps", p.bitrate);
        obj.put("hdr", p.enableHdr);
        obj.put("audioOnHost", p.playHostAudio);
        obj.put("gameOptimization", p.enableSops);
        obj.put("multiController", p.multiController);
        obj.put("swapFaceButtons", p.flipFaceButtons);
        obj.put("performanceOverlay", p.enablePerfOverlay);
        obj.put("absoluteMouse", p.absoluteMouseMode);
        obj.put("useVirtualDisplay", p.useVirtualDisplay);
        obj.put("framePacing", p.framePacing != PreferenceConfiguration.FRAME_PACING_MIN_LATENCY);
        obj.put("vsync", true);

        String vf = sp.getString("video_format", "auto");
        if ("neverh265".equals(vf)) obj.put("videoCodec", "H.264");
        else if ("forceh265".equals(vf)) obj.put("videoCodec", "HEVC");
        else if ("forceav1".equals(vf)) obj.put("videoCodec", "AV1");
        else obj.put("videoCodec", "auto");

        String ac = sp.getString("list_audio_config", "2");
        if ("51".equals(ac)) obj.put("audioConfig", "5.1-surround");
        else if ("71".equals(ac)) obj.put("audioConfig", "7.1-surround");
        else obj.put("audioConfig", "stereo");

        return obj;
    }

    private void applyPrefs(JSONObject p) {
        SharedPreferences.Editor ed = PreferenceManager.getDefaultSharedPreferences(this).edit();
        if (p.has("width") && p.has("height")) {
            ed.putString("list_resolution", p.optInt("width", 1920) + "x" + p.optInt("height", 1080));
        }
        if (p.has("fps")) {
            ed.putString("list_fps", String.valueOf(p.optInt("fps", 60)));
        }
        if (p.has("bitrateKbps")) {
            ed.putInt("seekbar_bitrate_kbps", p.optInt("bitrateKbps", 20000));
        }
        if (p.has("hdr")) ed.putBoolean("checkbox_enable_hdr", p.optBoolean("hdr"));
        if (p.has("audioOnHost")) ed.putBoolean("checkbox_host_audio", p.optBoolean("audioOnHost"));
        if (p.has("gameOptimization")) ed.putBoolean("checkbox_enable_sops", p.optBoolean("gameOptimization"));
        if (p.has("multiController")) ed.putBoolean("checkbox_multi_controller", p.optBoolean("multiController"));
        if (p.has("swapFaceButtons")) ed.putBoolean("checkbox_flip_face_buttons", p.optBoolean("swapFaceButtons"));
        if (p.has("performanceOverlay")) ed.putBoolean("checkbox_enable_perf_overlay", p.optBoolean("performanceOverlay"));
        if (p.has("absoluteMouse")) ed.putBoolean("checkbox_absolute_mouse_mode", p.optBoolean("absoluteMouse"));
        if (p.has("useVirtualDisplay")) ed.putBoolean("checkbox_use_virtual_display", p.optBoolean("useVirtualDisplay"));
        if (p.has("framePacing")) {
            ed.putString("frame_pacing", p.optBoolean("framePacing") ? "balanced" : "latency");
        }
        if (p.has("videoCodec")) {
            String vc = p.optString("videoCodec", "auto");
            if ("H.264".equals(vc)) ed.putString("video_format", "neverh265");
            else if ("HEVC".equals(vc)) ed.putString("video_format", "forceh265");
            else if ("AV1".equals(vc)) ed.putString("video_format", "forceav1");
            else ed.putString("video_format", "auto");
        }
        if (p.has("audioConfig")) {
            String ac = p.optString("audioConfig", "stereo");
            if ("5.1-surround".equals(ac)) ed.putString("list_audio_config", "51");
            else if ("7.1-surround".equals(ac)) ed.putString("list_audio_config", "71");
            else ed.putString("list_audio_config", "2");
        }
        ed.apply();
    }

    private void requireBinder() throws IOException {
        if (managerBinder == null) {
            throw new IOException("服务尚未就绪，请稍候重试");
        }
    }

    private ComputerDetails findComputer(String uuid) {
        if (uuid == null || uuid.isEmpty()) return null;
        ComputerDetails cached = hostMap.get(uuid);
        if (cached != null) return cached;
        if (managerBinder != null) {
            return managerBinder.getComputer(uuid);
        }
        return null;
    }

    private NvHTTP createHttp(ComputerDetails computer) throws IOException {
        return new NvHTTP(
                ServerHelper.getCurrentAddressFromComputer(computer),
                computer.httpsPort,
                managerBinder.getUniqueId(),
                computer.serverCert,
                PlatformBinding.getCryptoProvider(this)
        );
    }

    private JSONArray serializeAllHosts() {
        JSONArray arr = new JSONArray();
        for (ComputerDetails details : hostMap.values()) {
            try {
                arr.put(serializeHost(details));
            } catch (Exception ignored) {
            }
        }
        return arr;
    }

    private JSONObject serializeHost(ComputerDetails c) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("id", c.uuid);
        obj.put("uuid", c.uuid);
        obj.put("name", c.name != null ? c.name : "");
        String addr = "";
        int port = NvHTTP.DEFAULT_HTTP_PORT;
        if (c.activeAddress != null) {
            addr = c.activeAddress.address;
            port = c.activeAddress.port;
        } else if (c.localAddress != null) {
            addr = c.localAddress.address;
            port = c.localAddress.port;
        }
        obj.put("address", addr);
        obj.put("port", c.httpsPort > 0 ? c.httpsPort : port);
        obj.put("mac", c.macAddress != null ? c.macAddress : "");
        obj.put("software", c.nvidiaServer ? "GeForce Experience" : "Sunshine / Apollo");
        obj.put("online", c.state == ComputerDetails.State.ONLINE);
        obj.put("statusUnknown", c.state == ComputerDetails.State.UNKNOWN);
        obj.put("paired", c.pairState == PairingManager.PairState.PAIRED);
        obj.put("wakeable", c.macAddress != null && !c.macAddress.isEmpty());
        obj.put("latencyMs", JSONObject.NULL);
        obj.put("currentGameId", c.runningGameId);
        obj.put("deleted", false);
        return obj;
    }

    private void resolveCall(int callId, String jsonPayload) {
        evalJs("window.__MOONLIGHT_RESOLVE__ && window.__MOONLIGHT_RESOLVE__("
                + callId + "," + JSONObject.quote(jsonPayload) + ");");
    }

    private void rejectCall(int callId, String errorMessage) {
        evalJs("window.__MOONLIGHT_REJECT__ && window.__MOONLIGHT_REJECT__("
                + callId + "," + JSONObject.quote(errorMessage) + ");");
    }

    private void emitEvent(String eventName, String jsonPayload) {
        evalJs("window.__MOONLIGHT_EVENT__ && window.__MOONLIGHT_EVENT__("
                + JSONObject.quote(eventName) + "," + JSONObject.quote(jsonPayload) + ");");
    }

    private void emitInput(String action) {
        evalJs("window.__MOONLIGHT_INPUT__ && window.__MOONLIGHT_INPUT__("
                + JSONObject.quote(action) + ");");
    }

    private void evalJs(final String script) {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(script, null);
            }
        });
    }

    private static byte[] readAllBytes(InputStream is) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String guessMimeType(String path) {
        String lower = path.toLowerCase();
        if (lower.endsWith(".html")) return "text/html";
        if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".woff")) return "font/woff";
        return "application/octet-stream";
    }
}
