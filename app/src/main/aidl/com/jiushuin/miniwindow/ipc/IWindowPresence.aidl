package com.jiushuin.miniwindow.ipc;

// Odd revisions request primary input for window focus or an open dock picker.
// No app or task identifiers cross the process boundary.
oneway interface IWindowPresence {
    void changed(long revision);
}
