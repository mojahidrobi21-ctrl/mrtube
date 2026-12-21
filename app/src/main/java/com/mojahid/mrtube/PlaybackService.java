package com.mojahid.mrtube;

import android.content.Intent;
import android.net.Uri;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

/**
 * Background playback (Media3): phone lock / screen off, audio keeps
 * playing; media notification + lock-screen controls from the session.
 * The current item is handed over through static fields (same process).
 */
public class PlaybackService extends MediaSessionService {
    public static volatile String streamUri = null;
    public static volatile String audioUri = null; // adaptive audio merge
    public static volatile boolean isHls = false;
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
        // ABR: assume slow net first (360p), upgrade as bandwidth proves.
        androidx.media3.exoplayer.trackselection.DefaultTrackSelector
                selector = new androidx.media3.exoplayer.trackselection
                        .DefaultTrackSelector(this);
        selector.setParameters(selector.buildUponParameters()
                .setMaxVideoSize(1280, 720));
        player = new ExoPlayer.Builder(this)
                .setTrackSelector(selector)
                .setBandwidthMeter(new androidx.media3.exoplayer.upstream
                        .DefaultBandwidthMeter.Builder(this)
                        .setInitialBitrateEstimate(500_000).build())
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
        MediaItem.Builder itemBuilder = new MediaItem.Builder()
                .setUri(Uri.parse(streamUri));
        if (isHls) {
            itemBuilder.setMimeType(
                    androidx.media3.common.MimeTypes.APPLICATION_M3U8);
        }
        MediaItem item = itemBuilder
                .setMediaId(streamUri)
                .setMediaMetadata(meta.build())
                .build();
        if (audioUri != null && !audioUri.isEmpty()) {
            // Adaptive quality (e.g. 1080p): merge video + audio streams.
            DefaultHttpDataSource.Factory http =
                    new DefaultHttpDataSource.Factory()
                            .setUserAgent("Mozilla/5.0 (Linux; Android 15)");
            MediaSource video = new ProgressiveMediaSource.Factory(http)
                    .createMediaSource(item);
            MediaSource audio = new ProgressiveMediaSource.Factory(http)
                    .createMediaSource(MediaItem.fromUri(
                            Uri.parse(audioUri)));
            player.setMediaSource(new MergingMediaSource(video, audio),
                    Math.max(0, startPositionMs));
        } else {
            player.setMediaItem(item, Math.max(0, startPositionMs));
        }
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
