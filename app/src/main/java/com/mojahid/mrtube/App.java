package com.mojahid.mrtube;

import android.app.Application;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Store.init(this);
        // Warm up yt-dlp + prefetch the home feed so the first screen
        // and the first tap-to-play are as fast as possible.
        Engine.warmUp(this);
        Yt.prefetchFeed(this);
    }
}
