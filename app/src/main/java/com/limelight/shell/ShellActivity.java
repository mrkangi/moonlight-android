package com.limelight.shell;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.net.Uri;
import android.net.wifi.WifiManager;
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
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.preference.PreferenceManager;

import com.limelight.DebugInfoActivity;
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.binding.PlatformBinding;
import com.limelight.binding.input.virtual_controller.VirtualControllerConfigurationLoader;
import com.limelight.binding.input.virtual_controller.keyboard.KeyBoardControllerConfigurationLoader;
import com.limelight.computers.ComputerManagerListener;
import com.limelight.computers.ComputerManagerService;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.HostHttpResponseException;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.wol.WakeOnLanSender;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.preferences.StreamSettings;
import com.limelight.utils.PerformanceDataTracker;
import com.limelight.utils.ServerHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ShellActivity extends AppCompatActivity {
    private static final String ASSET_ORIGIN = "https://appassets.androidplatform.net";
    private static final String UI_ENTRY_URL = ASSET_ORIGIN + "/ui/index.html";
    private static final String UI_PATH_PREFIX = "/ui/";
    private static final String SETTINGS_SCHEMA_ASSET = "ui-schema/settings-schema.android.json";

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
    private final Map<String, String> schemaItemTypes = new ConcurrentHashMap<>();
    private final Map<String, Object> schemaDefaultValues = new ConcurrentHashMap<>();
    private final Set<String> schemaGlobalOnlyKeys = Collections.newSetFromMap(new ConcurrentHashMap<>());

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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setDefaultFocusHighlightEnabled(false);
        }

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
            executor.execute(() -> {
                try {
                    JSONObject ev = new JSONObject();
                    ev.put("patch", buildCurrentSchemaPatch());
                    emitEvent("settingsChanged", ev.toString());
                } catch (Exception ignored) {
                }
            });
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
                HostOverridesStore.clearHost(this, uuid);
                PsWakeStore.removeRegistration(this, uuid);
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
                SharedPreferences effStartPrefs = HostOverridesStore.wrapPreferences(
                        this,
                        PreferenceManager.getDefaultSharedPreferences(this),
                        uuid
                );
                boolean useVirtualDisplay = effStartPrefs.getBoolean("checkbox_use_virtual_display", false);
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
                final String uuid = params.optString("uuid", "");
                requireBinder();
                final ComputerDetails computer = findComputer(uuid);
                if (computer == null) {
                    throw new IOException("主机不存在");
                }
                final NvHTTP httpConn = createHttp(computer);
                executor.execute(() -> {
                    JSONObject ev = new JSONObject();
                    try {
                        boolean ok = httpConn.quitApp();
                        if (managerBinder != null) {
                            managerBinder.invalidateStateForComputer(uuid);
                        }
                        ev.put("error", ok ? "" : "主机拒绝退出请求 (cancel=0)");
                    } catch (HostHttpResponseException e) {
                        if (managerBinder != null && e.getErrorCode() == 599) {
                            managerBinder.invalidateStateForComputer(uuid);
                        }
                        try {
                            if (e.getErrorCode() == 599) {
                                ev.put("error", "无法结束该会话：可能由其他设备发起，或主机仍在退出中 (599)");
                            } else {
                                ev.put("error", e.getMessage() != null ? e.getMessage() : "退出应用失败 (" + e.getErrorCode() + ")");
                            }
                        } catch (Exception ignored) {
                        }
                    } catch (Exception e) {
                        try {
                            ev.put("error", e.getMessage() != null && !e.getMessage().isEmpty() ? e.getMessage() : "退出应用失败");
                        } catch (Exception ignored) {
                        }
                    }
                    emitEvent("quitAppResult", ev.toString());
                });
                return Boolean.TRUE;
            }

            case "getPrefs":
                return serializePrefs();

            case "setPrefs":
                applyPrefs(params);
                return Boolean.TRUE;

            case "getSettingsSchema":
                return buildSettingsSchema(params.optString("hostId", "").trim());

            case "setSetting":
                return applySingleSetting(params);

            case "resetSetting":
                return resetSingleSetting(
                        params.optString("hostId", "").trim(),
                        params.optString("key", "").trim()
                );

            case "clearHostSettings":
                return clearHostSettings(params.optString("hostId", "").trim());

            case "invokeSettingAction":
                return invokeSettingAction(params.optString("actionId", "").trim());

            case "psWakeList":
                return PsWakeStore.listPublicEntries(this);

            case "psWakeSearch": {
                String host = params.optString("host", "").trim();
                int timeoutMs = params.optInt("timeoutMs", 1500);
                boolean ps4 = params.optBoolean("ps4", false);
                WifiManager.MulticastLock lock = null;
                try {
                    if (host.isEmpty() && Build.VERSION.SDK_INT <= Build.VERSION_CODES.TIRAMISU) {
                        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                        if (wm != null) {
                            lock = wm.createMulticastLock("ps-wake-ddp");
                            lock.setReferenceCounted(false);
                            lock.acquire();
                        }
                    }
                } catch (Exception ignored) {
                }
                List<PsWakeClient.DdpHost> found;
                try {
                    found = PsWakeClient.search(host.isEmpty() ? null : host, Math.max(400, Math.min(timeoutMs, 8000)), ps4);
                } finally {
                    if (lock != null) {
                        try {
                            lock.release();
                        } catch (Exception ignored) {
                        }
                    }
                }
                JSONArray arr = new JSONArray();
                for (PsWakeClient.DdpHost h : found) {
                    JSONObject obj = new JSONObject();
                    obj.put("ip", h.ip != null ? h.ip : "");
                    obj.put("statusCode", h.statusCode >= 0 ? h.statusCode : JSONObject.NULL);
                    obj.put("statusReason", h.statusReason != null ? h.statusReason : "");
                    obj.put("state", h.state != null ? h.state : "unknown");
                    obj.put("hostId", h.hostId != null ? h.hostId : "");
                    obj.put("hostName", h.hostName != null ? h.hostName : "");
                    obj.put("hostType", h.hostType != null ? h.hostType : "");
                    obj.put("systemVersion", h.systemVersion != null ? h.systemVersion : "");
                    obj.put("runningAppName", h.runningAppName != null ? h.runningAppName : "");
                    arr.put(obj);
                }
                return arr;
            }

            case "psWakeRegister": {
                String hostId = params.optString("hostId", "").trim();
                String host = params.optString("host", "").trim();
                String pin = params.optString("pin", "").trim();
                String accountId = params.optString("accountId", "").trim();
                boolean isUserId = params.optBoolean("isUserId", false);
                if (hostId.isEmpty()) {
                    throw new IllegalArgumentException("缺少主机 ID");
                }
                if (isUserId || (!accountId.isEmpty() && accountId.matches("\\d+"))) {
                    accountId = PsWakeClient.encodePsnAccountIdFromDecimal(accountId);
                }
                boolean useBroadcast = host.isEmpty() || "255.255.255.255".equals(host);
                String target = host.isEmpty() ? "255.255.255.255" : host;
                PsWakeClient.RegistrationResult reg = PsWakeClient.register(target, pin, accountId, useBroadcast, 8000);
                PsWakeStore.saveRegistration(this, hostId, reg);
                JSONObject pub = new JSONObject();
                pub.put("registered", true);
                pub.put("canSleep", reg.rpKeyHex != null && !reg.rpKeyHex.trim().isEmpty());
                pub.put("host", reg.host != null ? reg.host : "");
                pub.put("nickname", reg.nickname != null ? reg.nickname : "");
                pub.put("mac", reg.mac != null ? reg.mac : "");
                pub.put("registeredAt", reg.registeredAt);
                return pub;
            }

            case "psWakeImportKey": {
                String hostId = params.optString("hostId", "").trim();
                String host = params.optString("host", "").trim();
                String keyHex = params.optString("registKeyHex", "").trim();
                String nickname = params.optString("nickname", "").trim();
                if (hostId.isEmpty()) {
                    throw new IllegalArgumentException("缺少主机 ID");
                }
                long cred = PsWakeClient.parseRegistKeyToCredential(keyHex);
                long now = System.currentTimeMillis() / 1000L;
                PsWakeClient.RegistrationResult reg = new PsWakeClient.RegistrationResult(
                        host, nickname, keyHex, cred, "", "", "", "", now
                );
                PsWakeStore.saveRegistration(this, hostId, reg);
                JSONObject pub = new JSONObject();
                pub.put("registered", true);
                pub.put("canSleep", false);
                pub.put("host", host);
                pub.put("nickname", nickname);
                pub.put("mac", "");
                pub.put("registeredAt", now);
                return pub;
            }

            case "psWakeWakeup": {
                String hostId = params.optString("hostId", "").trim();
                String hostOverride = params.optString("host", "").trim();
                boolean ps4 = params.optBoolean("ps4", false);
                PsWakeClient.RegistrationResult reg = PsWakeStore.getRegistration(this, hostId);
                if (reg == null) {
                    throw new IOException("此主机尚未绑定 PS5 唤醒凭据");
                }
                String target = !hostOverride.isEmpty() ? hostOverride : (reg.host != null ? reg.host.trim() : "");
                if (target.isEmpty()) {
                    throw new IllegalArgumentException("缺少 PS5 IP 地址");
                }
                PsWakeClient.wakeup(target, reg.userCredential, ps4, 3, 200);
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("target", target);
                return out;
            }

            case "psWakeSleep": {
                String hostId = params.optString("hostId", "").trim();
                String hostOverride = params.optString("host", "").trim();
                int timeoutMs = params.optInt("timeoutMs", 8000);
                PsWakeClient.RegistrationResult reg = PsWakeStore.getRegistration(this, hostId);
                if (reg == null) {
                    throw new IOException("此主机尚未绑定 PS5 唤醒凭据");
                }
                String target = !hostOverride.isEmpty() ? hostOverride : (reg.host != null ? reg.host.trim() : "");
                if (target.isEmpty()) {
                    throw new IllegalArgumentException("缺少 PS5 IP 地址");
                }
                byte[] rpKey = PsWakeClient.parseRpKeyHex(reg.rpKeyHex);
                PsWakeClient.sleep(target, reg.registKeyPlaintext, rpKey, timeoutMs);
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("target", target);
                return out;
            }

            case "psWakeRemove": {
                String hostId = params.optString("hostId", "").trim();
                PsWakeStore.removeRegistration(this, hostId);
                JSONObject out = new JSONObject();
                out.put("ok", true);
                return out;
            }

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

    private JSONObject loadSettingsSchemaAsset() throws Exception {
        try (InputStream is = getAssets().open(SETTINGS_SCHEMA_ASSET)) {
            String json = new String(readAllBytes(is), StandardCharsets.UTF_8);
            return new JSONObject(json);
        }
    }

    private void ensureSchemaIndexLoaded() {
        if (!schemaItemTypes.isEmpty()) {
            return;
        }
        try {
            buildSettingsSchema();
        } catch (Exception ignored) {
        }
    }

    private Object readTypedPref(SharedPreferences sp, String key, String type, JSONObject item) {
        if (!sp.contains(key)) {
            return item.has("defaultValue") ? item.opt("defaultValue") : item.opt("value");
        }
        try {
            if ("toggle".equals(type)) {
                return sp.getBoolean(key, item.optBoolean("defaultValue", false));
            }
            if ("slider".equals(type)) {
                return sp.getInt(key, item.optInt("defaultValue", 0));
            }
            if ("select".equals(type) || "text".equals(type)) {
                return sp.getString(key, item.optString("defaultValue", ""));
            }
        } catch (ClassCastException e) {
            Object raw = sp.getAll().get(key);
            if (raw != null) {
                if ("toggle".equals(type)) {
                    return raw instanceof Boolean ? raw : Boolean.parseBoolean(String.valueOf(raw));
                }
                if ("slider".equals(type)) {
                    try {
                        return Integer.parseInt(String.valueOf(raw));
                    } catch (NumberFormatException ignored) {
                        return item.optInt("defaultValue", 0);
                    }
                }
                return String.valueOf(raw);
            }
        }
        return item.opt("defaultValue");
    }

    private JSONObject buildSettingsSchema() throws Exception {
        return buildSettingsSchema(null);
    }

    private JSONObject buildSettingsSchema(String hostId) throws Exception {
        final boolean isHostMode = hostId != null && !hostId.isEmpty();
        JSONObject schema = loadSettingsSchemaAsset();
        SharedPreferences globalSp = PreferenceManager.getDefaultSharedPreferences(this);
        JSONObject overrides = isHostMode ? HostOverridesStore.getHostOverrides(this, hostId) : new JSONObject();
        SharedPreferences effectiveSp = isHostMode
                ? HostOverridesStore.wrapPreferences(this, globalSp, hostId)
                : globalSp;

        JSONArray cats = schema.optJSONArray("categories");
        if (cats == null) {
            return schema;
        }
        JSONArray outCats = new JSONArray();
        for (int ci = 0; ci < cats.length(); ci++) {
            JSONObject cat = cats.getJSONObject(ci);
            JSONArray groups = cat.optJSONArray("groups");
            if (groups == null) continue;
            JSONArray outGroups = new JSONArray();
            for (int gi = 0; gi < groups.length(); gi++) {
                JSONObject grp = groups.getJSONObject(gi);
                JSONArray items = grp.optJSONArray("items");
                if (items == null) continue;
                JSONArray outItems = new JSONArray();
                for (int ii = 0; ii < items.length(); ii++) {
                    JSONObject item = items.getJSONObject(ii);
                    String key = item.optString("key", "");
                    String type = item.optString("type", "");
                    if (key.isEmpty()) continue;
                    boolean isGlobalOnly = "global".equals(item.optString("scope", ""));
                    if (isGlobalOnly) {
                        schemaGlobalOnlyKeys.add(key);
                    }
                    if ("toggle".equals(type) || "slider".equals(type)
                            || "select".equals(type) || "text".equals(type)) {
                        schemaItemTypes.put(key, type);
                        Object defVal = item.has("defaultValue") ? item.opt("defaultValue") : item.opt("value");
                        if (defVal != null) {
                            schemaDefaultValues.put(key, defVal);
                        }
                    }
                    if (isHostMode && (isGlobalOnly || "status".equals(type) || "action".equals(type))) {
                        continue;
                    }
                    if ("toggle".equals(type) || "slider".equals(type)
                            || "select".equals(type) || "text".equals(type)) {
                        Object globalVal = readTypedPref(globalSp, key, type, item);
                        Object effectiveVal = isHostMode ? readTypedPref(effectiveSp, key, type, item) : globalVal;
                        if (effectiveVal != null) {
                            item.put("value", effectiveVal);
                        }
                        if (isHostMode) {
                            if (globalVal != null) {
                                item.put("defaultValue", globalVal);
                            }
                            item.put("overridden", overrides.has(key));
                        }
                        if ("select".equals(type) && effectiveVal != null
                                && ("list_resolution".equals(key) || "list_fps".equals(key))) {
                            String sv = String.valueOf(effectiveVal);
                            JSONArray opts = item.optJSONArray("options");
                            if (opts != null && !sv.isEmpty()) {
                                boolean found = false;
                                for (int oi = 0; oi < opts.length(); oi++) {
                                    if (sv.equals(opts.getJSONObject(oi).optString("value"))) {
                                        found = true;
                                        break;
                                    }
                                }
                                if (!found) {
                                    JSONObject customOpt = new JSONObject();
                                    customOpt.put("value", sv);
                                    customOpt.put("label", sv + " (自定义)");
                                    opts.put(customOpt);
                                }
                            }
                        }
                    }
                    outItems.put(item);
                }
                if (outItems.length() > 0) {
                    grp.put("items", outItems);
                    outGroups.put(grp);
                }
            }
            if (outGroups.length() > 0) {
                cat.put("groups", outGroups);
                outCats.put(cat);
            }
        }
        schema.put("categories", outCats);
        return schema;
    }

    private JSONObject buildCurrentSchemaPatch() throws Exception {
        JSONObject schema = buildSettingsSchema();
        JSONObject patch = new JSONObject();
        JSONArray cats = schema.optJSONArray("categories");
        if (cats == null) return patch;
        for (int ci = 0; ci < cats.length(); ci++) {
            JSONArray groups = cats.getJSONObject(ci).optJSONArray("groups");
            if (groups == null) continue;
            for (int gi = 0; gi < groups.length(); gi++) {
                JSONArray items = groups.getJSONObject(gi).optJSONArray("items");
                if (items == null) continue;
                for (int ii = 0; ii < items.length(); ii++) {
                    JSONObject item = items.getJSONObject(ii);
                    String type = item.optString("type", "");
                    if ("toggle".equals(type) || "slider".equals(type)
                            || "select".equals(type) || "text".equals(type)) {
                        patch.put(item.optString("key"), item.opt("value"));
                    }
                }
            }
        }
        return patch;
    }

    private Object readGlobalScalar(SharedPreferences sp, String key, String type) {
        JSONObject tmp = new JSONObject();
        try {
            Object defVal = schemaDefaultValues.get(key);
            if (defVal != null) {
                tmp.put("defaultValue", defVal);
            }
        } catch (Exception ignored) {
        }
        return readTypedPref(sp, key, type, tmp);
    }

    private JSONObject applySingleSetting(JSONObject params) throws Exception {
        String key = params.optString("key", "").trim();
        String hostId = params.optString("hostId", "").trim();
        if (key.isEmpty()) {
            JSONObject err = new JSONObject();
            err.put("ok", false);
            err.put("error", "Missing setting key");
            return err;
        }
        ensureSchemaIndexLoaded();
        String type = schemaItemTypes.get(key);
        if (type == null) {
            JSONObject err = new JSONObject();
            err.put("ok", false);
            err.put("error", "Unknown setting key: " + key);
            return err;
        }

        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(this);
        JSONObject res = new JSONObject();
        res.put("ok", true);
        JSONObject patch = new JSONObject();

        if (!hostId.isEmpty()) {
            if (schemaGlobalOnlyKeys.contains(key)) {
                res.put("ok", false);
                res.put("error", "Setting is global-only: " + key);
                return res;
            }
            Object newVal;
            if ("toggle".equals(type)) {
                newVal = params.optBoolean("value", false);
            } else if ("slider".equals(type)) {
                newVal = params.optInt("value", 0);
            } else {
                newVal = params.optString("value", "");
            }
            Object globalVal = readGlobalScalar(sp, key, type);
            boolean sameAsGlobal = newVal.equals(globalVal);
            if (sameAsGlobal) {
                HostOverridesStore.removeOverride(this, hostId, key);
            } else {
                HostOverridesStore.setOverride(this, hostId, key, newVal);
            }
            if ("edit_diy_bitrate".equals(key)) {
                String trimmed = String.valueOf(newVal).trim();
                if (!trimmed.isEmpty()) {
                    try {
                        float mbps = Float.parseFloat(trimmed);
                        if (mbps > 0f) {
                            int kbps = Math.round(mbps * 1000f);
                            HostOverridesStore.setOverride(this, hostId, "seekbar_bitrate_kbps", kbps);
                            patch.put("seekbar_bitrate_kbps", kbps);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            res.put("overridden", !sameAsGlobal);
            patch.put(key, newVal);
            res.put("patch", patch);
            return res;
        }

        SharedPreferences.Editor ed = sp.edit();
        if ("toggle".equals(type)) {
            boolean val = params.optBoolean("value", false);
            ed.putBoolean(key, val);
            if ("checkbox_enable_perf_logging".equals(key) && !val) {
                new PerformanceDataTracker().clearLogs(this);
            }
        } else if ("slider".equals(type)) {
            ed.putInt(key, params.optInt("value", 0));
        } else if ("select".equals(type) || "text".equals(type)) {
            String strVal = params.optString("value", "");
            if ("edit_diy_bitrate".equals(key)) {
                String trimmed = strVal.trim();
                if (!trimmed.isEmpty()) {
                    try {
                        float mbps = Float.parseFloat(trimmed);
                        if (mbps > 0f) {
                            int kbps = Math.round(mbps * 1000f);
                            ed.putInt("seekbar_bitrate_kbps", kbps);
                            patch.put("seekbar_bitrate_kbps", kbps);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            ed.putString(key, strVal);
            if ("list_languages".equals(key)) {
                res.put("restartRequired", true);
            }
        }

        ed.apply();
        if (patch.length() > 0) {
            res.put("patch", patch);
        }
        return res;
    }

    private JSONObject resetSingleSetting(String hostId, String key) throws Exception {
        JSONObject res = new JSONObject();
        if (hostId.isEmpty() || key.isEmpty()) {
            res.put("ok", false);
            res.put("error", "hostId and key are required");
            return res;
        }
        ensureSchemaIndexLoaded();
        HostOverridesStore.removeOverride(this, hostId, key);
        res.put("ok", true);
        res.put("overridden", false);
        String type = schemaItemTypes.get(key);
        if (type != null) {
            SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(this);
            Object globalVal = readGlobalScalar(sp, key, type);
            if (globalVal != null) {
                JSONObject patch = new JSONObject();
                patch.put(key, globalVal);
                res.put("patch", patch);
            }
        }
        res.put("toast", "已恢复全局默认");
        return res;
    }

    private JSONObject clearHostSettings(String hostId) throws Exception {
        JSONObject res = new JSONObject();
        if (hostId.isEmpty()) {
            res.put("ok", false);
            res.put("error", "hostId is required");
            return res;
        }
        HostOverridesStore.clearHost(this, hostId);
        res.put("ok", true);
        res.put("toast", "已恢复全部全局设置");
        return res;
    }

    private JSONObject invokeSettingAction(String actionId) throws Exception {
        JSONObject res = new JSONObject();
        res.put("ok", true);

        if ("openNativeSettings".equals(actionId)) {
            mainHandler.post(() -> startActivity(new Intent(ShellActivity.this, StreamSettings.class)));
            return res;
        }
        if ("openDebugInfo".equals(actionId)) {
            mainHandler.post(() -> startActivity(new Intent(ShellActivity.this, DebugInfoActivity.class)));
            return res;
        }
        if ("resetOsc".equals(actionId)) {
            getSharedPreferences(VirtualControllerConfigurationLoader.OSC_PREFERENCE, MODE_PRIVATE)
                    .edit().clear().apply();
            res.put("toast", getString(R.string.toast_reset_osc_success));
            return res;
        }
        if ("resetKeyboardLayout".equals(actionId)) {
            String name = PreferenceManager.getDefaultSharedPreferences(this).getString(
                    KeyBoardControllerConfigurationLoader.OSC_PREFERENCE,
                    KeyBoardControllerConfigurationLoader.OSC_PREFERENCE_VALUE
            );
            getSharedPreferences(name, MODE_PRIVATE).edit().clear().apply();
            res.put("toast", getString(R.string.toast_reset_osc_success));
            return res;
        }
        if ("resetDefaults".equals(actionId)) {
            ensureSchemaIndexLoaded();
            SharedPreferences.Editor ed = PreferenceManager.getDefaultSharedPreferences(this).edit();
            for (String k : schemaItemTypes.keySet()) {
                ed.remove(k);
            }
            ed.commit();
            PreferenceManager.setDefaultValues(this, R.xml.preferences, true);
            res.put("toast", "已恢复全部默认设置");
            return res;
        }
        if ("sharePerformanceLogs".equals(actionId)) {
            mainHandler.post(() -> {
                PerformanceDataTracker tracker = new PerformanceDataTracker();
                String logs = tracker.getLog(ShellActivity.this);
                if (logs == null || logs.trim().isEmpty()) {
                    Toast.makeText(ShellActivity.this, getString(R.string.toast_no_logs), Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    File logFile = new File(getCacheDir(), "artemistics_logs.txt");
                    try (FileOutputStream fos = new FileOutputStream(logFile)) {
                        fos.write(logs.getBytes(StandardCharsets.UTF_8));
                    }
                    Uri uri = FileProvider.getUriForFile(
                            ShellActivity.this,
                            getPackageName() + ".fileprovider",
                            logFile
                    );
                    Intent emailIntent = new Intent(Intent.ACTION_SEND);
                    emailIntent.setType("text/plain");
                    emailIntent.putExtra(Intent.EXTRA_EMAIL, new String[]{getString(R.string.email_recipient)});
                    emailIntent.putExtra(Intent.EXTRA_SUBJECT, getString(R.string.email_subject));
                    emailIntent.putExtra(Intent.EXTRA_TEXT, getString(R.string.email_prefix_message));
                    emailIntent.putExtra(Intent.EXTRA_STREAM, uri);
                    emailIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(emailIntent, getString(R.string.email_chooser_title)));
                } catch (Exception ex) {
                    Toast.makeText(ShellActivity.this, getString(R.string.toast_no_email_clients), Toast.LENGTH_SHORT).show();
                }
            });
            return res;
        }
        if ("openObtainium".equals(actionId)) {
            String url = getString(R.string.obtainium_app_url);
            mainHandler.post(() -> openExternalUrl(url));
            return res;
        }
        if (actionId.startsWith("openUrl:")) {
            String url = actionId.substring("openUrl:".length()).trim();
            mainHandler.post(() -> openExternalUrl(url));
            return res;
        }

        res.put("ok", false);
        res.put("error", "Unknown action: " + actionId);
        return res;
    }

    private void openExternalUrl(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception ex) {
            Toast.makeText(this, "无法打开链接", Toast.LENGTH_SHORT).show();
        }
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
