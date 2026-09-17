package com.overseas.reschiper.plugin.internal;

import com.overseas.reschiper.plugin.ResChiper;
import org.gradle.api.GradleException;
import org.jetbrains.annotations.NotNull;

/**
 * AGP 版本读取与门禁。
 *
 * <p>自 0.1.5 起插件基于新 Variant API（{@code androidComponents.onVariants}），
 * 旧 Variant API（applicationVariants / AppExtension）已不再可用，因此要求宿主 AGP &gt;= 8.0。
 * 新 Variant API 的公开接口在 AGP 8.x 与 9.x 上保持兼容，无需再按版本分支。
 */
public class AGP {

    /** 本插件要求宿主的最低 AGP 大版本。 */
    public static final int MIN_AGP_MAJOR = 8;

    /**
     * 读取当前宿主使用的 AGP 版本号（来自 AGP 自带的公开常量类，替代对 Gradle 内部类的遍历）。
     */
    public static @NotNull String getAgpVersion() {
        try {
            return com.android.Version.ANDROID_GRADLE_PLUGIN_VERSION;
        } catch (Throwable t) {
            throw new GradleException("Failed to determine the Android Gradle Plugin version", t);
        }
    }

    /**
     * 校验宿主 AGP 版本，不满足最低要求时快速失败并给出可操作的提示。
     */
    public static void checkMinVersion() {
        String version = getAgpVersion();
        int major = parseMajor(version);
        if (major < MIN_AGP_MAJOR) {
            throw new GradleException(
                    "ResChiper plugin " + ResChiper.VERSION + " requires Android Gradle Plugin "
                            + MIN_AGP_MAJOR + ".0 or newer (the legacy Variant API is no longer supported), "
                            + "but AGP " + version + " was found. "
                            + "Please upgrade AGP, or use an older version of this plugin.");
        }
    }

    /**
     * 宿主 AGP 版本是否不低于 {@code major.minor}。
     */
    public static boolean isAtLeast(int major, int minor) {
        String version = getAgpVersion();
        int currentMajor = parseMajor(version);
        if (currentMajor != major) {
            return currentMajor > major;
        }
        return parseMinor(version) >= minor;
    }

    private static int parseMajor(@NotNull String version) {
        return parsePart(version, 0);
    }

    private static int parseMinor(@NotNull String version) {
        return parsePart(version, 1);
    }

    private static int parsePart(@NotNull String version, int index) {
        String[] parts = version.split("[.\\-]");
        if (index >= parts.length) {
            return -1;
        }
        try {
            return Integer.parseInt(parts[index]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
