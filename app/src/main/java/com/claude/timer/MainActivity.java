package com.claude.timer;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONObject;

/** Shows the timer page and connects it to the background service. */
public class MainActivity extends Activity implements TimerService.Listener {
    WebView web;
    SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("timer", MODE_PRIVATE);
        Sounds.get(this);
        getWindow().setStatusBarColor(Color.parseColor("#141414"));
        getWindow().setNavigationBarColor(Color.parseColor("#141414"));

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("file".equals(u.getScheme())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "AndroidTimer");
        web.loadUrl("file:///android_asset/timer.html");
        setContentView(web);
        TimerService.listener = this;

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        TimerService.listener = this;
        if (web != null) web.evaluateJavascript("window.__resync&&__resync()", null);
    }

    @Override
    public void onBackPressed() {
        moveTaskToBack(true); // keep the timer alive instead of closing
    }

    @Override
    protected void onDestroy() {
        if (TimerService.listener == this) TimerService.listener = null;
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }

    @Override
    public void onState(final String json) {
        runOnUiThread(new Runnable() {
            public void run() {
                if (web != null)
                    web.evaluateJavascript("window.__fromNative&&__fromNative(" + JSONObject.quote(json) + ")", null);
            }
        });
    }

    /** Methods the page calls as window.AndroidTimer.* */
    class Bridge {
        @JavascriptInterface public String getCfg() { return prefs.getString("cfg", ""); }

        @JavascriptInterface public void saveCfg(String j) { prefs.edit().putString("cfg", j).apply(); }

        @JavascriptInterface public String getState() {
            TimerService t = TimerService.inst;
            return t == null ? "" : t.toJson();
        }

        @JavascriptInterface public void state(String j) {
            Intent i = new Intent(MainActivity.this, TimerService.class).setAction("STATE").putExtra("json", j);
            try { startService(i); } catch (Exception e) { /* app in background and service not running: nothing to do */ }
        }

        @JavascriptInterface public void ring(String id, double len, double vol) {
            Sounds.get(MainActivity.this).play(id, len, (float) vol);
        }

        @JavascriptInterface public void stopSound() {
            Sounds.get(MainActivity.this).stop();
        }
    }
}
