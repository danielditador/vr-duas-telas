package com.vrduastelas.app;

import android.annotation.SuppressLint;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Navegador nativo que fica por cima da WebView do Capacitor, na área (x, y, w, h)
 * enviada pelo HTML, e avisa quando a página carrega um vídeo.
 *
 * Métodos: open, load, back, show, hide, setBounds
 * Eventos: "media" {url} e "nav" {url, canBack}
 */
@CapacitorPlugin(name = "MediaBrowser")
public class MediaBrowserPlugin extends Plugin {

    private static final Pattern MEDIA = Pattern.compile(
            "\\.(mp4|m4v|webm|mov|m3u8)(\\?.*)?$", Pattern.CASE_INSENSITIVE);

    private WebView web;
    private final Set<String> seen = Collections.synchronizedSet(new HashSet<String>());
    private String pageKey = "";

    // Procura <video> e <source> na página e avisa o app (cobre sites que montam o player por script)
    private static final String HOOK =
            "(function(){if(window.__vrHook)return;window.__vrHook=true;" +
            "function send(u){try{if(u&&/^https?:/i.test(u))VRBridge.media(u);}catch(e){}}" +
            "function scan(){var vs=document.querySelectorAll('video');" +
            "for(var i=0;i<vs.length;i++){var v=vs[i];send(v.currentSrc||v.src);" +
            "var ss=v.querySelectorAll('source');for(var j=0;j<ss.length;j++){send(ss[j].src);}}}" +
            "scan();" +
            "try{new MutationObserver(scan).observe(document.documentElement," +
            "{subtree:true,childList:true,attributes:true,attributeFilter:['src']});}catch(e){}" +
            "document.addEventListener('loadedmetadata',scan,true);" +
            "document.addEventListener('play',scan,true);" +
            "})();";

    private class Bridge {
        @JavascriptInterface
        public void media(String url) {
            report(url);
        }
    }

    // ---------------------------------------------------------------- métodos

    @PluginMethod
    public void open(final PluginCall call) {
        final String url = call.getString("url", "https://duckduckgo.com/");
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (web == null) createWebView();
                    applyBounds(call);
                    web.setVisibility(View.VISIBLE);
                    web.loadUrl(url);
                    call.resolve();
                } catch (Exception e) {
                    call.reject(e.getMessage() != null ? e.getMessage() : "Falha ao abrir o navegador", e);
                }
            }
        });
    }

    @PluginMethod
    public void load(final PluginCall call) {
        final String url = call.getString("url");
        if (url == null || url.isEmpty()) {
            call.reject("Endereço vazio");
            return;
        }
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web == null) {
                    call.reject("Navegador não foi aberto");
                    return;
                }
                web.loadUrl(url);
                call.resolve();
            }
        });
    }

    @PluginMethod
    public void back(final PluginCall call) {
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null && web.canGoBack()) web.goBack();
                call.resolve();
            }
        });
    }

    @PluginMethod
    public void show(final PluginCall call) {
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) {
                    web.setVisibility(View.VISIBLE);
                    web.onResume();
                }
                call.resolve();
            }
        });
    }

    @PluginMethod
    public void hide(final PluginCall call) {
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.setVisibility(View.GONE);
                call.resolve();
            }
        });
    }

    @PluginMethod
    public void setBounds(final PluginCall call) {
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) applyBounds(call);
                call.resolve();
            }
        });
    }

    // ---------------------------------------------------------------- internos

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void createWebView() {
        web = new WebView(getActivity());
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        web.addJavascriptInterface(new Bridge(), "VRBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                // só http(s) abre aqui; intent:, market: e afins são ignorados
                return !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String u = request.getUrl().toString();
                if (MEDIA.matcher(u).find()) report(u);
                return null;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                String key = url == null ? "" : url.split("#")[0];
                if (!key.equals(pageKey)) {
                    pageKey = key;
                    seen.clear();
                }
                notifyNav(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                notifyNav(url);
                view.evaluateJavascript(HOOK, null);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                notifyNav(url);
            }
        });

        // Fica por cima da WebView do app, no mesmo quadro de conteúdo da Activity
        ViewGroup root = getActivity().findViewById(android.R.id.content);
        root.addView(web, new FrameLayout.LayoutParams(1, 1));
    }

    // O HTML manda pixels CSS; o Android trabalha em pixels físicos
    private void applyBounds(PluginCall call) {
        float d = getActivity().getResources().getDisplayMetrics().density;
        View host = getBridge().getWebView();
        int x = host.getLeft() + Math.round(num(call, "x") * d);
        int y = host.getTop() + Math.round(num(call, "y") * d);
        int w = Math.max(1, Math.round(num(call, "w") * d));
        int h = Math.max(1, Math.round(num(call, "h") * d));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = x;
        lp.topMargin = y;
        web.setLayoutParams(lp);
    }

    private static float num(PluginCall call, String key) {
        Double v = call.getDouble(key);
        return v == null ? 0f : v.floatValue();
    }

    private void notifyNav(String url) {
        JSObject o = new JSObject();
        o.put("url", url == null ? "" : url);
        o.put("canBack", web != null && web.canGoBack());
        notifyListeners("nav", o);
    }

    private void report(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return;
        if (!seen.add(url)) return;
        JSObject o = new JSObject();
        o.put("url", url);
        notifyListeners("media", o);
    }

    @Override
    protected void handleOnDestroy() {
        if (web != null) {
            final WebView w = web;
            web = null;
            getActivity().runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    ViewGroup p = (ViewGroup) w.getParent();
                    if (p != null) p.removeView(w);
                    w.destroy();
                }
            });
        }
        super.handleOnDestroy();
    }
}
