package com.limelight.shell;

import android.webkit.JavascriptInterface;

public class MoonlightBridge {
    private final ShellActivity activity;

    public MoonlightBridge(ShellActivity activity) {
        this.activity = activity;
    }

    @JavascriptInterface
    public void invoke(int callId, String method, String paramsJson) {
        activity.handleBridgeCall(callId, method, paramsJson != null ? paramsJson : "{}");
    }
}
