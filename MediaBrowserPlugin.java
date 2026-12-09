package com.vrduastelas.app;

import android.annotation.SuppressLint;
import android.app.DownloadManager;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Environment;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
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
 * Métodos: open, load, back, newTab, switchTab, closeTab, show, hide, setBounds
 * Eventos: "media" {url} e "nav" {url, canBack}
 */
@CapacitorPlugin(name = "MediaBrowser")
public class MediaBrowserPlugin extends Plugin {

    private static final Pattern MEDIA = Pattern.compile(
            "\\.(mp4|m4v|webm|mov|m3u8)(\\?.*)?$", Pattern.CASE_INSENSITIVE);

    private static class Tab {
        final int id;
        final WebView w;
        String key = "";
        volatile boolean live = true;   // false entre o início da navegação e a página nova aparecer
        final Set<String> seen = Collections.synchronizedSet(new HashSet<String>());
        Tab(int id, WebView w) { this.id = id; this.w = w; }
    }

    private WebView web;                       // WebView da aba ativa
    private final java.util.LinkedHashMap<Integer, Tab> tabs = new java.util.LinkedHashMap<Integer, Tab>();
    private int nextId = 1, activeId = -1;
    private FrameLayout.LayoutParams lastLp = new FrameLayout.LayoutParams(1, 1);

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
        private final Tab tab;
        Bridge(Tab tab) { this.tab = tab; }
        @JavascriptInterface
        public void media(String url) {
            report(tab, url);
        }
    }

    // ---------------------------------------------------------------- métodos

    @PluginMethod
    public void open(final PluginCall call) {
        final String url = call.getString("url", "https://www.google.com/");
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (web == null) addTab();
                    applyBounds(call);
                    web.setVisibility(View.VISIBLE);
                    web.loadUrl(url);
                    JSObject r = new JSObject();
                    r.put("id", activeId);
                    call.resolve(r);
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
                boolean went = false;
                if (web != null && web.canGoBack()) { web.goBack(); went = true; }
                JSObject r = new JSObject();
                r.put("went", went);
                call.resolve(r);
            }
        });
    }

    @PluginMethod
    public void newTab(final PluginCall call) {
        final String url = call.getString("url", "https://www.google.com/");
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    addTab();
                    web.setVisibility(View.VISIBLE);
                    web.loadUrl(url);
                    JSObject r = new JSObject();
                    r.put("id", activeId);
                    call.resolve(r);
                } catch (Exception e) {
                    call.reject(e.getMessage() != null ? e.getMessage() : "Falha ao abrir a aba", e);
                }
            }
        });
    }

    @PluginMethod
    public void switchTab(final PluginCall call) {
        final int id = call.getInt("id", -1);
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                activate(id);
                JSObject r = new JSObject();
                r.put("active", activeId);
                call.resolve(r);
            }
        });
    }

    @PluginMethod
    public void closeTab(final PluginCall call) {
        final int id = call.getInt("id", -1);
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                removeTab(id);
                JSObject r = new JSObject();
                r.put("active", activeId);
                call.resolve(r);
            }
        });
    }

    @PluginMethod
    public void forward(final PluginCall call) {
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null && web.canGoForward()) web.goForward();
                call.resolve();
            }
        });
    }

    @PluginMethod
    public void reload(final PluginCall call) {
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Tab cur = tabs.get(activeId);
                if (cur != null) cur.seen.clear();   // recarregar: os vídeos podem ser avisados de novo
                if (web != null) web.reload();
                call.resolve();
            }
        });
    }

    @PluginMethod
    public void stop(final PluginCall call) {
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web != null) web.stopLoading();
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

    // Baixa o vídeo para Download/VR Duas Telas usando o gerenciador do Android (com notificação).
    // Envia os cookies e o endereço da página, que muitos sites exigem.
    @PluginMethod
    public void download(final PluginCall call) {
        final String url = call.getString("url");
        final String name = call.getString("name", "video.mp4");
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            call.reject("Endereço inválido");
            return;
        }
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                    String cookie = CookieManager.getInstance().getCookie(url);
                    if (cookie != null) req.addRequestHeader("Cookie", cookie);
                    if (web != null) {
                        req.addRequestHeader("User-Agent", web.getSettings().getUserAgentString());
                        String ref = web.getUrl();
                        if (ref != null) req.addRequestHeader("Referer", ref);
                    }
                    req.setTitle(name);
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "VR Duas Telas/" + name);
                    DownloadManager dm = (DownloadManager) getContext().getSystemService(Context.DOWNLOAD_SERVICE);
                    dm.enqueue(req);
                    call.resolve();
                } catch (Exception e) {
                    call.reject(e.getMessage() != null ? e.getMessage() : "Falha ao iniciar o download", e);
                }
            }
        });
    }

    // ---------------------------------------------------------------- botões do fone

    private MediaSession session;

    private void mediaKey(String action, long position) {
        JSObject o = new JSObject();
        o.put("action", action);
        o.put("position", position);
        notifyListeners("mediaKey", o);
    }

    // Sessão de mídia: é ela que recebe play/pause/próximo do fone, do Bluetooth e da tela de bloqueio
    @SuppressWarnings("deprecation")
    private void ensureSession() {
        if (session != null) return;
        session = new MediaSession(getContext(), "VRDuasTelas");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { mediaKey("play", 0); }
            @Override public void onPause() { mediaKey("pause", 0); }
            @Override public void onStop() { mediaKey("pause", 0); }
            @Override public void onSkipToNext() { mediaKey("next", 0); }
            @Override public void onSkipToPrevious() { mediaKey("previous", 0); }
            @Override public void onFastForward() { mediaKey("forward", 0); }
            @Override public void onRewind() { mediaKey("rewind", 0); }
            @Override public void onSeekTo(long pos) { mediaKey("seek", pos); }
        });
        session.setActive(true);
    }

    @PluginMethod
    public void setMediaState(final PluginCall call) {
        final boolean playing = Boolean.TRUE.equals(call.getBoolean("playing", false));
        final String title = call.getString("title", "VR Duas Telas");
        final Double pos = call.getDouble("position", 0.0);
        final Double dur = call.getDouble("duration", 0.0);
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    ensureSession();
                    session.setMetadata(new MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                            .putString(MediaMetadata.METADATA_KEY_ARTIST, "VR Duas Telas")
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, dur == null ? 0L : dur.longValue())
                            .build());
                    long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                            | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND
                            | PlaybackState.ACTION_SEEK_TO;
                    session.setPlaybackState(new PlaybackState.Builder()
                            .setActions(actions)
                            .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                                    pos == null ? 0L : pos.longValue(), playing ? 1f : 0f)
                            .build());
                    call.resolve();
                } catch (Exception e) {
                    call.reject(e.getMessage() != null ? e.getMessage() : "Falha na sessão de mídia", e);
                }
            }
        });
    }

    // mode: "landscape" trava em paisagem (acompanha o sensor, nos dois lados); "auto" libera
    @PluginMethod
    public void setOrientation(final PluginCall call) {
        final String mode = call.getString("mode", "auto");
        getActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                getActivity().setRequestedOrientation("landscape".equals(mode)
                        ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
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

    private int addTab() {
        int id = nextId++;
        Tab t = new Tab(id, new WebView(getActivity()));
        configure(t);
        tabs.put(id, t);
        if (web != null) web.setVisibility(View.GONE);
        web = t.w;
        activeId = id;
        // Fica por cima da WebView do app, no mesmo quadro de conteúdo da Activity
        ViewGroup root = getActivity().findViewById(android.R.id.content);
        root.addView(t.w, new FrameLayout.LayoutParams(lastLp));
        return id;
    }

    private void activate(int id) {
        Tab t = tabs.get(id);
        if (t == null) return;
        if (web != null && web != t.w) web.setVisibility(View.GONE);
        web = t.w;
        activeId = id;
        t.w.setVisibility(View.VISIBLE);
        notifyNav(t, t.w.getUrl(), true);
    }

    private void removeTab(int id) {
        Tab t = tabs.remove(id);
        if (t == null) return;
        ViewGroup p = (ViewGroup) t.w.getParent();
        if (p != null) p.removeView(t.w);
        t.w.destroy();
        if (id == activeId) {
            web = null;
            activeId = -1;
            int last = -1;
            for (int k : tabs.keySet()) last = k;
            if (last != -1) activate(last);
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void configure(final Tab t) {
        final WebView w = t.w;
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        w.addJavascriptInterface(new Bridge(t), "VRBridge");

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                // só http(s) abre aqui; intent:, market: e afins são ignorados
                return !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String u = request.getUrl().toString();
                if (MEDIA.matcher(u).find()) report(t, u);
                return null;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                // página nova: esquece os vídeos da anterior e ignora pedidos atrasados dela
                t.live = false;
                t.key = url == null ? "" : url.split("#")[0];
                t.seen.clear();
                notifyNav(t, url, false, true);
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                t.live = true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                t.live = true;
                notifyNav(t, url, true);
                view.evaluateJavascript(HOOK, null);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                notifyNav(t, url, false);
            }
        });

        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (t.id != activeId) return;
                JSObject o = new JSObject();
                o.put("value", newProgress);
                notifyListeners("progress", o);
            }

            // Link com target=_blank / window.open vira uma aba nova
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                if (!isUserGesture) return false;
                int id = addTab();
                WebView.WebViewTransport tr = (WebView.WebViewTransport) resultMsg.obj;
                tr.setWebView(web);
                resultMsg.sendToTarget();
                JSObject o = new JSObject();
                o.put("id", id);
                notifyListeners("tabOpen", o);
                return true;
            }

            @Override
            public void onCloseWindow(WebView window) {
                for (Tab x : new java.util.ArrayList<Tab>(tabs.values())) {
                    if (x.w == window) {
                        removeTab(x.id);
                        JSObject o = new JSObject();
                        o.put("id", x.id);
                        o.put("active", activeId);
                        notifyListeners("tabClosed", o);
                        break;
                    }
                }
            }
        });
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
        lastLp = lp;
        for (Tab t : tabs.values()) t.w.setLayoutParams(new FrameLayout.LayoutParams(lp));
    }

    private static float num(PluginCall call, String key) {
        Double v = call.getDouble(key);
        return v == null ? 0f : v.floatValue();
    }

    private void notifyNav(Tab t, String url, boolean done) {
        notifyNav(t, url, done, false);
    }

    private void notifyNav(Tab t, String url, boolean done, boolean start) {
        JSObject o = new JSObject();
        o.put("tab", t.id);
        o.put("start", start);
        o.put("done", done);
        o.put("title", done && t.w.getTitle() != null ? t.w.getTitle() : "");
        o.put("url", url == null ? "" : url);
        o.put("canBack", t.w.canGoBack());
        o.put("canForward", t.w.canGoForward());
        notifyListeners("nav", o);
    }

    private void report(Tab t, String url) {
        if (t.id != activeId || !t.live) return;
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return;
        if (!t.seen.add(url)) return;
        JSObject o = new JSObject();
        o.put("tab", t.id);
        o.put("url", url);
        notifyListeners("media", o);
    }

    @Override
    protected void handleOnDestroy() {
        if (session != null) {
            try { session.setActive(false); session.release(); } catch (Exception ignored) { }
            session = null;
        }
        final java.util.List<Tab> all = new java.util.ArrayList<Tab>(tabs.values());
        tabs.clear();
        web = null;
        activeId = -1;
        if (!all.isEmpty()) {
            getActivity().runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    for (Tab t : all) {
                        ViewGroup p = (ViewGroup) t.w.getParent();
                        if (p != null) p.removeView(t.w);
                        t.w.destroy();
                    }
                }
            });
        }
        super.handleOnDestroy();
    }
}
