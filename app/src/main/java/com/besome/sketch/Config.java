package com.besome.sketch;

public class Config {
    public static final int VAR_DEFAULT_MIN_SDK_VERSION = 24;
    /**
     * The lowest minSdkVersion the built-in libraries support (AndroidX / Material / Glide need 23,
     * emoji2 / WorkManager 24). Lower project values are raised to this when building.
     */
    public static final int MIN_SUPPORTED_SDK_VERSION = 24;
    public static final int VAR_DEFAULT_TARGET_SDK_VERSION = 37;
}
