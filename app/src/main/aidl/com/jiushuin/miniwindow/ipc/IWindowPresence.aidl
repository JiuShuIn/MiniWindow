package com.jiushuin.miniwindow.ipc;

// An odd revision indicates at least one attached scene. Carries no app or task identifiers.
oneway interface IWindowPresence {
    void changed(long revision);
}
