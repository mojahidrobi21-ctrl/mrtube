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
    // Mini player (swipe-down from watch page): MainActivity shows
    // this video in a bottom bar while playback continues here.
    public static volatile boolean miniActive = false;
    public static volatile Yt.Video miniVideo = null;
    public static volatile boolean miniAudioOnly = false;

    private ExoPlayer player;
    private MediaSession session;
    private static volatile PlaybackService instance;

    /** v2.6: opening a new video stops the old mini/PiP stream
     *  downloading at once — at 42KB/s it was eating half the
     *  bandwidth while the new video tried to start. */
    public static void stopForNewVideo() {
        miniActive = false;
        PlaybackService s = instance;
        if (s != null && s.player != null) {
            try {
                s.player.pause();
                s.player.clearMediaItems();
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        // Low/fluctuating net: start after a small buffer, then
        // buffer far ahead whenever speed bursts (up to 2 min /
        // ~60MB) so dips don't stall playback.
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 120_000, 500, 1_500)
                .setTargetBufferBytes(60 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        // v2.1: NO 720p cap. The old setMaxVideoSize(1280,720)
        // made manual 1080p/1440p/4K tracks unselectable, so
        // quality change appeared to do nothing / reverted low.
        // Manual stream is a single format; allow up to 4K.
        androidx.media3.exoplayer.trackselection.DefaultTrackSelector
                selector = new androidx.media3.exoplayer.trackselection
                        .DefaultTrackSelector(this);
        selector.setParameters(selector.buildUponParameters()
                .setMaxVideoSize(3840, 2160)
                .setMaxVideoBitrate(Integer.MAX_VALUE)
                // H.264 first: VP9/AV1 without hardware decode
                // renders black with audio on many phones.
                .setPreferredVideoMimeTypes(
                        androidx.media3.common.MimeTypes.VIDEO_H264,
                        androidx.media3.common.MimeTypes.VIDEO_VP9,
                        androidx.media3.common.MimeTypes.VIDEO_AV1));
        player = new ExoPlayer.Builder(this)
                .setTrackSelector(selector)
                .setBandwidthMeter(new androidx.media3.exoplayer.upstream
                        .DefaultBandwidthMeter.Builder(this)
                        .setInitialBitrateEstimate(2_500_000).build())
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
        if (instance == this) instance = null;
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
