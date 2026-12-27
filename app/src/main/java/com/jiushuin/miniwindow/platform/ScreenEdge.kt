package com.jiushuin.miniwindow.platform

import android.view.Gravity

/** The user's setting is a physical screen side. It must not flip with the text direction. */
internal fun physicalEdge(right: Boolean) = if (right) Gravity.RIGHT else Gravity.LEFT
