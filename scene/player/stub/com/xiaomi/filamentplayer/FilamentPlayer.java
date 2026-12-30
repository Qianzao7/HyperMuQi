package com.xiaomi.filamentplayer;

import android.content.Context;
import android.util.Pair;
import android.view.SurfaceHolder;

/** Compile-time stub matching the real FilamentPlayer in StarfallScene.apk (never packaged into dex). */
public class FilamentPlayer {
    public static final String EVENT_AOD = "AOD";
    public static final String EVENT_AOD0 = "AOD_0";
    public static final String EVENT_AOD1 = "AOD_1";
    public static final String EVENT_AOD2 = "AOD_2";
    public static final String EVENT_DESK = "Desk";
    public static final String EVENT_LOCK = "Lock";
    public static final String EVENT_FORCE_LOCK = "ForceLock";
    public static final String EVENT_FORCE_AOD = "ForceAOD";

    public boolean isLandscape;
    public boolean isLowMemory;
    public boolean isPowerSaveMode;
    public boolean isPreview;
    public boolean lowLoadMode;

    private Context mContext;
    private Context mDisplayContext;
    private SurfaceHolder mSurfaceHolder;

    public FilamentPlayer() {
    }

    public FilamentPlayer(Context context, SurfaceHolder holder, Context displayContext) {
        init(context, holder, displayContext);
    }

    protected void init(Context context, SurfaceHolder holder, Context displayContext) {
        mContext = context;
        mDisplayContext = displayContext;
        mSurfaceHolder = holder;
        onInit(context, holder, displayContext);
    }

    protected void onInit(Context context, SurfaceHolder holder, Context displayContext) {
    }

    public void destroy() {
    }

    public void displayChanged(int rotation, SurfaceHolder holder) {
    }

    public Pair<Integer, Integer> getRealWidthAndHeightPixels() {
        return new Pair<Integer, Integer>(1080, 2400);
    }

    public void lowMemory() {
    }

    public void pause() {
    }

    public void quit() {
    }

    public void resume() {
    }

    public void sendMessage(String message) {
    }
}
