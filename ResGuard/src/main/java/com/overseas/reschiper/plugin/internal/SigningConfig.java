package com.overseas.reschiper.plugin.internal;

import com.overseas.reschiper.plugin.android.AndroidDebugKeyStoreHelper;
import com.overseas.reschiper.plugin.android.JarSigner;
import com.overseas.reschiper.plugin.model.KeyStore;
import org.gradle.api.Project;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.lang.reflect.Method;

/**
 * 从 AGP 的公开 DSL 解析 variant 的签名配置。
 *
 * <p>旧实现依赖 {@code ApplicationVariant.getSigningConfig()}（旧 Variant API，AGP 9 已移除）。
 * 新 Variant API 的 {@code variant.signingConfig} 只暴露配置入口（enableV1Signing 等），
 * 不提供 keystore 信息的读取，因此改走 DSL 的 buildTypes。
 *
 * <p><b>AGP 8 与 9 的接口差异</b>：AGP 8 的 {@code dsl.BuildType.getSigningConfig()} 返回
 * {@code dsl.SigningConfig}；AGP 9 从 DSL 接口中移除了该属性，仅在内部 {@code BuildType}
 * 实现上保留 {@code getSigningConfig()}，且返回类型细化为 {@code dsl.ApkSigningConfig}
 * （其仍继承 {@code dsl.SigningConfig}）。JVM 方法解析要求描述符（含返回类型）完全匹配，
 * 直接调用会在 AGP 9 上抛 {@link NoSuchMethodError}，因此这里使用反射按方法名读取，
 * 返回值统一按 {@code dsl.SigningConfig} 处理。反射不可用时（未来版本再次变化）安全降级。
 */
public final class SigningConfig {

    private SigningConfig() {
    }

    /**
     * 在配置期（onVariants 回调内）解析指定构建类型的签名信息。
     *
     * @param project       宿主工程
     * @param buildTypeName variant 的 buildType 名称（{@code variant.getBuildType()}），可为 null
     * @return 解析出的签名信息；无法解析（未配置签名且无 debug 兜底）时返回 null
     */
    @Contract("_, null -> null")
    public static @Nullable KeyStore resolve(@NotNull Project project, @Nullable String buildTypeName) {
        if (buildTypeName == null) {
            return null;
        }
        com.android.build.api.dsl.ApplicationExtension android =
                project.getExtensions().findByType(com.android.build.api.dsl.ApplicationExtension.class);
        if (android == null) {
            return null;
        }
        com.android.build.api.dsl.ApplicationBuildType buildType = android.getBuildTypes().findByName(buildTypeName);
        if (buildType == null) {
            return null;
        }

        com.android.build.api.dsl.SigningConfig signing = readSigningConfig(buildType);
        if (signing != null) {
            File storeFile = signing.getStoreFile();
            String storePassword = signing.getStorePassword();
            String keyAlias = signing.getKeyAlias();
            String keyPassword = signing.getKeyPassword();
            if (storeFile != null && storeFile.exists()
                    && storePassword != null && keyAlias != null && keyPassword != null) {
                return new KeyStore(storeFile, storePassword, keyAlias, keyPassword);
            }
            // DSL 上配了 signingConfig 但 keystore 尚未生成/字段不全时，继续走 debug 兜底
        }

        // debug keystore 兜底：AGP 在 DSL 层面可能尚未生成默认 debug.keystore
        JarSigner.Signature debug = AndroidDebugKeyStoreHelper.debugSigningConfig();
        if (debug != null) {
            return new KeyStore(
                    debug.storeFile.toFile(),
                    debug.storePassword,
                    debug.keyAlias,
                    debug.keyPassword
            );
        }
        return null;
    }

    /**
     * 反射读取 buildType 上的 signingConfig，兼容 AGP 8（dsl 接口方法）与
     * AGP 9（内部实现方法，返回类型为 dsl.ApkSigningConfig）。
     */
    private static @Nullable com.android.build.api.dsl.SigningConfig readSigningConfig(
            @NotNull com.android.build.api.dsl.ApplicationBuildType buildType) {
        try {
            Method getter = buildType.getClass().getMethod("getSigningConfig");
            Object value = getter.invoke(buildType);
            if (value instanceof com.android.build.api.dsl.SigningConfig) {
                return (com.android.build.api.dsl.SigningConfig) value;
            }
        } catch (ReflectiveOperationException | SecurityException ignored) {
            // 接口再次变化时静默降级，走 debug 兜底
        }
        return null;
    }
}
