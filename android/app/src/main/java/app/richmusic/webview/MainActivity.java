package app.richmusic.webview;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

public class MainActivity extends AppCompatActivity {

    /** The site the app wraps. */
    private static final String START_URL = "https://richmusic.vercel.app";
    private static final String APP_HOST = "richmusic.vercel.app";
    private static final int DOWNLOAD_PERMISSION_REQUEST = 100;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 101;

    /**
     * In Android WebView a cross-origin iframe (the hidden YouTube player) is
     * composited in its own layer and can swallow touches even though the page
     * sets pointer-events:none on its wrapper. While music plays, taps over the
     * player region stop reaching the bottom nav. This moves the hidden player
     * fully offscreen and forces pointer-events:none on the iframe itself.
     * The player is created asynchronously and may be rebuilt, so we re-apply
     * it with a MutationObserver plus a short interval.
     */
    private static final String TOUCH_FIX_JS =
            "(function(){"
            + "if(window.__rmTouchFix)return;window.__rmTouchFix=1;"
            + "var css='#yt-holder{left:-10000px!important;top:-10000px!important;"
            + "pointer-events:none!important;}"
            + "#yt-holder iframe,#yt-player{pointer-events:none!important;}';"
            + "var s=document.createElement('style');s.textContent=css;"
            + "document.head.appendChild(s);"
            + "function fix(){var h=document.getElementById('yt-holder');if(h){"
            + "h.style.left='-10000px';h.style.top='-10000px';"
            + "h.style.pointerEvents='none';"
            + "var f=h.querySelector('iframe');if(f)f.style.pointerEvents='none';}}"
            + "fix();setInterval(fix,1000);"
            + "try{new MutationObserver(fix).observe(document.body,"
            + "{childList:true,subtree:true});}catch(e){}"
            + "})();";

    /**
     * Background-playback bridge. Two parts:
     *   1. Suppress the page-hidden signals (visibilitychange / blur / pagehide)
     *      so the YouTube iframe does not auto-pause when the WebView is not
     *      visible, and keep document.visibilityState reporting "visible".
     *   2. Poll the web player's state (document.body classes + mediaSession
     *      metadata) and report title/artist/playing to Android via the
     *      RichMusic bridge, so the foreground service can show a media
     *      notification and keep the process alive.
     * Transport commands coming back from the notification click the existing
     * in-app buttons (#mini-play / #mini-next / #mini-prev), reusing the app's
     * own intent-aware playback path.
     */
    private static final String BACKGROUND_JS =
            "(function(){"
            + "if(window.__rmBg)return;window.__rmBg=1;"
            // 1. keep the page looking visible to the YouTube player
            + "try{Object.defineProperty(document,'visibilityState',"
            + "{get:function(){return 'visible';},configurable:true});"
            + "Object.defineProperty(document,'hidden',"
            + "{get:function(){return false;},configurable:true});}catch(e){}"
            + "['visibilitychange','webkitvisibilitychange','blur','pagehide','freeze']"
            + ".forEach(function(ev){window.addEventListener(ev,function(e){"
            + "e.stopImmediatePropagation();},true);"
            + "document.addEventListener(ev,function(e){"
            + "e.stopImmediatePropagation();},true);});"
            // helper: is the YouTube player actually playing (state 1)?
            + "function ytPlaying(){try{return window.Player&&Player.yt"
            + "&&Player.yt.getPlayerState&&Player.yt.getPlayerState()===1;}"
            + "catch(e){return false;}}"
            // 2. report state to Android. Report the user's *intent* (wantPlay)
            //    when available, so the notification shows Play even during a
            //    brief background re-buffer.
            + "function state(){try{"
            + "var want=window.Player?!!Player.wantPlay:null;"
            + "var cls=document.body.classList.contains('has-player')"
            + "&&!document.body.classList.contains('paused');"
            + "var playing=(want===null)?cls:(want||ytPlaying());"
            + "var t='',a='';"
            + "if(navigator.mediaSession&&navigator.mediaSession.metadata){"
            + "t=navigator.mediaSession.metadata.title||'';"
            + "a=navigator.mediaSession.metadata.artist||'';}"
            + "var hasPlayer=document.body.classList.contains('has-player');"
            + "if(window.RichMusic&&RichMusic.onPlaybackState)"
            + "RichMusic.onPlaybackState(t,a,playing,hasPlayer);"
            + "}catch(e){}}"
            + "setInterval(state,1000);state();"
            // 3. background keep-alive: the web app only retries a refused
            //    background play when its floating widget is open. In the
            //    WebView wrapper we run our own retry whenever the user wants
            //    playback but the YouTube iframe has stalled.
            + "setInterval(function(){try{"
            + "if(window.Player&&Player.wantPlay&&Player.yt&&Player.ready"
            + "&&!ytPlaying()){Player.yt.playVideo();}"
            + "}catch(e){}},1000);"
            // 4. transport commands from the notification. Drive the web
            //    player's intent-aware functions directly (not a button click),
            //    then retry play briefly so a background-refused play catches.
            + "window.__rmTransport=function(cmd){try{"
            + "if(cmd==='next'){"
            + "if(window.nextTrack)nextTrack(false);"
            + "else{var n=document.getElementById('mini-next');if(n)n.click();}"
            + "return;}"
            + "if(cmd==='prev'){"
            + "if(window.prevTrack)prevTrack();"
            + "else{var p=document.getElementById('mini-prev');if(p)p.click();}"
            + "return;}"
            // play/pause toggle based on real player state
            + "if(ytPlaying()){"
            + "if(window.userPause)userPause();"
            + "else if(window.Player&&Player.yt)Player.yt.pauseVideo();"
            + "}else{"
            + "if(window.userPlay)userPlay();"
            + "else if(window.togglePlay)togglePlay();"
            + "else{var b=document.getElementById('mini-play');if(b)b.click();}"
            // nudge a few times in case the first play is refused
            + "var n=0,iv=setInterval(function(){"
            + "if(n++>6||ytPlaying()){clearInterval(iv);return;}"
            + "try{if(window.Player&&Player.yt)Player.yt.playVideo();}catch(e){}"
            + "},400);"
            + "}"
            + "}catch(e){}};"
            + "})();";

    private WebView webView;
    private SwipeRefreshLayout swipeRefresh;
    private PendingDownload pendingDownload;
    private boolean serviceRunning = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        swipeRefresh = findViewById(R.id.swipeRefresh);
        webView = findViewById(R.id.webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);

        // Keep cookies / local data between launches so the user's library sticks.
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        // Bridge for background-playback state reporting.
        webView.addJavascriptInterface(new PlaybackBridge(), "RichMusic");

        // WebView timers are global: pauseTimers() halts ALL JS, timers and
        // media across the WebView, and Android pauses them when the activity
        // stops. Keep them running so background audio and the retry loop live
        // on while the screen is off.
        webView.resumeTimers();

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (isAppUrl(uri)) {
                    return false;
                }

                // External top-level links open in the matching browser or app.
                try {
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, uri));
                    return true;
                } catch (Exception ignored) {
                    return false;
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                swipeRefresh.setRefreshing(false);
                if (isAppUrl(Uri.parse(url))) {
                    view.evaluateJavascript(TOUCH_FIX_JS, null);
                    view.evaluateJavascript(BACKGROUND_JS, null);
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient());
        webView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            PendingDownload download = new PendingDownload(url, userAgent, contentDisposition, mimetype);
            if (needsLegacyStoragePermission()) {
                pendingDownload = download;
                requestPermissions(
                        new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                        DOWNLOAD_PERMISSION_REQUEST
                );
                return;
            }
            enqueueDownload(download);
        });

        // Pull-to-refresh reloads the page.
        swipeRefresh.setOnRefreshListener(() -> webView.reload());

        // Back button navigates WebView history before exiting the app.
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            webView.loadUrl(START_URL);
        }

        requestNotificationPermissionIfNeeded();
        handleTransportIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleTransportIntent(intent);
    }

    /** Notification / lock-screen button taps click the matching web button. */
    private void handleTransportIntent(Intent intent) {
        if (intent == null || !PlaybackService.ACTION_TRANSPORT.equals(intent.getAction())) {
            return;
        }
        String command = intent.getStringExtra(PlaybackService.EXTRA_COMMAND);
        if (command == null || webView == null) {
            return;
        }
        String js = "if(window.__rmTransport)window.__rmTransport('" + command + "');";
        webView.evaluateJavascript(js, null);
    }

    /** Called from JS (any thread) with the current web-player state. */
    private void onPlaybackStateChanged(String title, String artist,
                                        boolean playing, boolean hasPlayer) {
        if (!hasPlayer) {
            stopPlaybackService();
            return;
        }
        if (playing && webView != null) {
            webView.resumeTimers(); // safeguard: keep media alive in background
        }
        Intent intent = new Intent(this, PlaybackService.class)
                .setAction(PlaybackService.ACTION_UPDATE)
                .putExtra(PlaybackService.EXTRA_TITLE, title)
                .putExtra(PlaybackService.EXTRA_ARTIST, artist)
                .putExtra(PlaybackService.EXTRA_PLAYING, playing);
        ContextCompat.startForegroundService(this, intent);
        serviceRunning = true;
    }

    private void stopPlaybackService() {
        if (!serviceRunning) {
            return;
        }
        serviceRunning = false;
        Intent intent = new Intent(this, PlaybackService.class)
                .setAction(PlaybackService.ACTION_STOP);
        try {
            startService(intent);
        } catch (Exception ignored) {
            // Starting a service to stop it can throw in the background; ignore.
        }
    }

    /** JS → Android bridge. Methods run on a binder thread, so hop to the UI thread. */
    private final class PlaybackBridge {
        @JavascriptInterface
        public void onPlaybackState(String title, String artist,
                                    boolean playing, boolean hasPlayer) {
            runOnUiThread(() -> onPlaybackStateChanged(title, artist, playing, hasPlayer));
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST
            );
        }
    }

    private boolean isAppUrl(Uri uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && APP_HOST.equalsIgnoreCase(uri.getHost());
    }

    private boolean needsLegacyStoragePermission() {
        return Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED;
    }

    private void enqueueDownload(PendingDownload download) {
        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(download.url));
            request.setMimeType(download.mimeType);
            request.addRequestHeader("User-Agent", download.userAgent);
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_MUSIC,
                    URLUtil.guessFileName(download.url, download.contentDisposition, download.mimeType)
            );
            request.allowScanningByMediaScanner();

            DownloadManager manager =
                    (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (manager == null) {
                throw new IllegalStateException("Download service is unavailable");
            }
            manager.enqueue(request);
            Toast.makeText(this, R.string.downloading, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != DOWNLOAD_PERMISSION_REQUEST) {
            return;
        }

        PendingDownload download = pendingDownload;
        pendingDownload = null;
        if (download != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            enqueueDownload(download);
        } else {
            Toast.makeText(this, R.string.download_permission_denied, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        webView.saveState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Keep audio playing in the background: do NOT call webView.onPause()
        // or webView.pauseTimers() — either would stop JS and media execution.
        if (webView != null) {
            webView.resumeTimers();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Android pauses WebView timers when the activity stops; undo it so the
        // YouTube iframe keeps decoding audio while backgrounded.
        if (webView != null) {
            webView.resumeTimers();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        webView.onResume();
        webView.resumeTimers();
    }

    @Override
    protected void onDestroy() {
        stopPlaybackService();
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    private static final class PendingDownload {
        final String url;
        final String userAgent;
        final String contentDisposition;
        final String mimeType;

        PendingDownload(String url, String userAgent, String contentDisposition, String mimeType) {
            this.url = url;
            this.userAgent = userAgent;
            this.contentDisposition = contentDisposition;
            this.mimeType = mimeType;
        }
    }
}
