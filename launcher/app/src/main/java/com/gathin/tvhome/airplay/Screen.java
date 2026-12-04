package com.gathin.tvhome.airplay;

/**
 * The display the phone is told about: 1920x1080 at 60 Hz on every TV. Many sets draw their UI at 720p while the
 * panel is 1080p or 4K, so the UI size would undersell them; and a 4K request would only add delay on slower sets,
 * while every TV's hardware decoder handles a 1080p stream with time to spare.
 */
final class Screen {
    private Screen() {
    }

    /** {width, height, refresh rate} */
    static int[] size() {
        return new int[]{1920, 1080, 60};
    }
}
