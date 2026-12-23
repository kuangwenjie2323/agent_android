package com.karewinkcloud.agentweb.client.ui

/** Safe window dimensions in dp, measured before the soft keyboard consumes space. */
internal data class PanePolicy(val rail: Boolean, val split: Boolean, val inspector: Boolean)

internal fun panePolicy(width: Int, height: Int, fontScale: Float): PanePolicy {
    val comfortable = height >= 480
    val split = comfortable && width >= (if (fontScale > 1.3f) 1000 else 840)
    return PanePolicy(
        rail = width >= 600 && height >= 320,
        split = split,
        inspector = split && width >= (if (fontScale > 1.3f) 1440 else 1200)
    )
}
