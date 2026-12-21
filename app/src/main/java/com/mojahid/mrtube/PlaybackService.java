package com.mojahid.mrtube;

import android.content.Intent;
import android.net.Uri;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

/**
 * Background playback (Media3): phone lock / screen off, audio keeps
 * playing; media notification + lock-screen controls from the session.
 * The current item is handed over through static fields (same process).
 */
public class PlaybackService extends MediaSessionService {
    public static volatile String streamUri = null;
    public static volatile String title = "";
    public static volatile String artist = "";
    public static volatile String thumb = "";
    public static volatile long startPositionMs = 0;

    private ExoPlayer player;
    private MediaSession session;

    @Override
    public void onCreate() {
        super.onCreate();
        // Fast start on slow mobile data: play after a small buffer.
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 800, 2_000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        player = new ExoPlayer.Builder(this)
                .setLoadControl(loadControl)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                // Phone-lock / screen-off audio, incl. streamed video.
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build();
        session = new MediaSession.Builder(this, player).build();
        loadCurrent();
    }

    private void loadCurrent() {
        if (streamUri == null || streamUri.isEmpty()) return;
        MediaMetadata.Builder meta = new MediaMetadata.Builder()
                .setTitle(title == null || title.isEmpty() ? "MRTube" : title)
                .setArtist(artist == null || artist.isEmpty() ? "MRTube" : artist);
        if (thumb != null && !thumb.isEmpty()) {
            meta.setArtworkUri(Uri.parse(thumb));
        }
        MediaItem item = new MediaItem.Builder()
                .setUri(Uri.parse(streamUri))
                .setMediaId(streamUri)
                .setMediaMetadata(meta.build())
                .build();
        player.setMediaItem(item, Math.max(0, startPositionMs));
        player.prepare();
        player.play();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        if (intent != null && "LOAD".equals(intent.getAction())) loadCurrent();
        return START_STICKY;
    }

    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
        return session;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Keep playing when swiped away (setting, default ON), unless paused.
        Store.init(this);
        if (!Store.backgroundAudio()) {
            if (player != null) player.pause();
            stopSelf();
            return;
        }
        if (player == null || !player.isPlaying()) stopSelf();
    }

    @Override
    public void onDestroy() {
        if (session != null) {
            session.release();
            session = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}
