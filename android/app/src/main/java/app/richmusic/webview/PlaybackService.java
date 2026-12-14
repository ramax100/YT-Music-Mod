package app.richmusic.webview;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.view.KeyEvent;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.media.app.NotificationCompat.MediaStyle;
import androidx.media.session.MediaButtonReceiver;

/**
 * Foreground service that keeps WebView audio playing while the app is in the
 * background or the screen is off. It shows a MediaStyle notification backed by
 * a MediaSession, holds a partial wake lock, and relays transport actions
 * (play/pause/next/previous) to {@link MainActivity}, which forwards them into
 * the web player via JavaScript.
 */
public class PlaybackService extends Service {

    static final String CHANNEL_ID = "rich_music_playback";
    static final int NOTIFICATION_ID = 1;

    static final String ACTION_UPDATE = "app.richmusic.webview.UPDATE";
    static final String ACTION_STOP = "app.richmusic.webview.STOP";

    static final String EXTRA_TITLE = "title";
    static final String EXTRA_ARTIST = "artist";
    static final String EXTRA_PLAYING = "playing";

    /** Transport commands relayed from the notification/lock screen to the web player. */
    static final String ACTION_TRANSPORT = "app.richmusic.webview.TRANSPORT";
    static final String EXTRA_COMMAND = "command";
    static final String CMD_PLAY_PAUSE = "playpause";
    static final String CMD_NEXT = "next";
    static final String CMD_PREV = "prev";

    private MediaSessionCompat session;
    private PowerManager.WakeLock wakeLock;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();

        session = new MediaSessionCompat(this, "RichMusic");
        session.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onPlay() {
                relay(CMD_PLAY_PAUSE);
            }

            @Override
            public void onPause() {
                relay(CMD_PLAY_PAUSE);
            }

            @Override
            public void onSkipToNext() {
                relay(CMD_NEXT);
            }

            @Override
            public void onSkipToPrevious() {
                relay(CMD_PREV);
            }

            @Override
            public boolean onMediaButtonEvent(Intent mediaButtonEvent) {
                KeyEvent key = mediaButtonEvent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (key != null && key.getAction() == KeyEvent.ACTION_DOWN) {
                    switch (key.getKeyCode()) {
                        case KeyEvent.KEYCODE_MEDIA_PLAY:
                        case KeyEvent.KEYCODE_MEDIA_PAUSE:
                        case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                        case KeyEvent.KEYCODE_HEADSETHOOK:
                            relay(CMD_PLAY_PAUSE);
                            return true;
                        case KeyEvent.KEYCODE_MEDIA_NEXT:
                            relay(CMD_NEXT);
                            return true;
                        case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                            relay(CMD_PREV);
                            return true;
                        default:
                            break;
                    }
                }
                return super.onMediaButtonEvent(mediaButtonEvent);
            }
        });
        session.setActive(true);

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RichMusic:playback");
            wakeLock.setReferenceCounted(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopEverything();
            return START_NOT_STICKY;
        }

        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopEverything();
            return START_NOT_STICKY;
        }

        // Notification button taps: relay the command to the web player.
        if (ACTION_TRANSPORT.equals(action)) {
            String command = intent.getStringExtra(EXTRA_COMMAND);
            if (command != null) {
                relay(command);
            }
            return START_STICKY;
        }

        // Media-button broadcasts routed to the session callback.
        MediaButtonReceiver.handleIntent(session, intent);

        String title = intent.getStringExtra(EXTRA_TITLE);
        String artist = intent.getStringExtra(EXTRA_ARTIST);
        boolean playing = intent.getBooleanExtra(EXTRA_PLAYING, true);

        if (title == null) title = getString(R.string.app_name);
        if (artist == null) artist = "";

        updateSession(title, artist, playing);
        startForegroundWithNotification(buildNotification(title, artist, playing));
        acquireWakeLock(playing);
        return START_STICKY;
    }

    private void updateSession(String title, String artist, boolean playing) {
        session.setMetadata(new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                .build());

        long actions = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS;

        session.setPlaybackState(new PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(
                        playing ? PlaybackStateCompat.STATE_PLAYING
                                : PlaybackStateCompat.STATE_PAUSED,
                        PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN,
                        playing ? 1f : 0f)
                .build());
    }

    private Notification buildNotification(String title, String artist, boolean playing) {
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPending = PendingIntent.getActivity(
                this, 0, open, pendingFlags());

        int playPauseIcon = playing
                ? android.R.drawable.ic_media_pause
                : android.R.drawable.ic_media_play;
        String playPauseLabel = playing ? "Pause" : "Play";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(artist)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(openPending)
                .setDeleteIntent(transportPending(CMD_PLAY_PAUSE, 10))
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(playing)
                .addAction(android.R.drawable.ic_media_previous, "Previous",
                        transportPending(CMD_PREV, 1))
                .addAction(playPauseIcon, playPauseLabel,
                        transportPending(CMD_PLAY_PAUSE, 2))
                .addAction(android.R.drawable.ic_media_next, "Next",
                        transportPending(CMD_NEXT, 3))
                .setStyle(new MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));

        return builder.build();
    }

    private void startForegroundWithNotification(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void acquireWakeLock(boolean playing) {
        if (wakeLock == null) return;
        if (playing) {
            if (!wakeLock.isHeld()) {
                wakeLock.acquire(3 * 60 * 60 * 1000L /* 3h safety cap */);
            }
        } else if (wakeLock.isHeld()) {
            wakeLock.release();
        }
    }

    private PendingIntent transportPending(String command, int requestCode) {
        Intent intent = new Intent(this, PlaybackService.class)
                .setAction(ACTION_TRANSPORT)
                .putExtra(EXTRA_COMMAND, command);
        return PendingIntent.getService(this, requestCode, intent, pendingFlags());
    }

    private void relay(String command) {
        Intent intent = new Intent(this, MainActivity.class)
                .setAction(ACTION_TRANSPORT)
                .putExtra(EXTRA_COMMAND, command)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    private int pendingFlags() {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return flags;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private void stopEverything() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        if (session != null) {
            session.setActive(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        if (session != null) {
            session.release();
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
