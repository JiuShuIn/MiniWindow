package com.jiushuin.miniwindow.ipc;

// A fresh callback belongs to exactly one launcher gesture.
oneway interface ISwipePreviewCallback {
    void onPreviewSubmitted();
}
