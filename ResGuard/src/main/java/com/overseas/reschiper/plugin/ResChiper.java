package com.overseas.reschiper.plugin;

/**
 * Main class for the ResChiper command-line tool.
 */
public class ResChiper {
    public static final String VERSION = "0.1.5";
    /** classpath 上的 bundletool（与 AGP 9.0.1 绑定版本对齐）。 */
    public static final String BT_VERSION = "1.18.3";
    /** aabToApk 独立进程使用的内嵌 fat jar（AAB 格式向后兼容，无需随 classpath 升级）。 */
    public static final String BT_CLI_VERSION = "1.15.6";
    public static final String MIN_AGP_VERSION = "8.0";
    public static final String GRADLE_WRAPPER_VERSION = "8.0";
}
