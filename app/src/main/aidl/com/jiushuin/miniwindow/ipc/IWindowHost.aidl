package com.jiushuin.miniwindow.ipc;

import android.content.ComponentName;
import com.jiushuin.miniwindow.ipc.IWindowPresence;

interface IWindowHost {
    String getVersionName();
    int getVersionCode();
    int getUid();

    void createWindow(in ComponentName app, int profile, int task,
        int density, int portrait, int landscape, int miniature, int dim,
        boolean manual, int x, int y);
    void createMiniWindow(in ComponentName app, int profile, int task,
        int density, int portrait, int landscape, int miniature, int dim, boolean manual);
    void destroyWindow(int display);
    void destroyAllWindows();
    void moveWindowToTop(int display);
    int getOpenWindowCount();

    oneway void launchFromSwipeGesture(in ComponentName app, int profile, int task,
        int x, int y, boolean wide);
    oneway void prepareSwipeWindow(in ComponentName app, int profile, int task,
        int x, int y, boolean wide);
    oneway void commitSwipeWindow(in ComponentName app, int profile, int task,
        int x, int y, boolean wide);
    oneway void cancelSwipeWindow(int task);
    int getSwipeTargetWidthPx(boolean wide);

    boolean shouldInterceptSystemBack();
    boolean interceptSystemBack();
    oneway void onDisplay0TouchDown(float x, float y);
    void collapseStatusBarPanel();

    oneway void updateConfig(int density, int portrait, int landscape,
        int miniature, int dim, boolean manual, int limit);
    oneway void resetWindowPreferences();
    boolean isServiceReady();
    long observeWindows(IWindowPresence listener);

    oneway void prepareSwipeWindowBounds(in ComponentName app, int profile, int task,
        int left, int top, int width, int height, boolean wide);
    boolean revealSwipeWindow(int task, int left, int top, int width, int height);

    oneway void updateFrameRateConfig(int focusedFps, int unfocusedFps, int miniFps);

    oneway void updateAppLanguage(String languageTag);
    String getAppLanguage();
}
