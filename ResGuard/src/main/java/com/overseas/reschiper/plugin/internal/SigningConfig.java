package com.overseas.reschiper.plugin.internal;

import com.android.build.api.dsl.ApkSigningConfig;
import com.android.build.api.dsl.ApplicationExtension;
import com.android.build.api.dsl.ApplicationVariantDimension;
import com.android.build.api.variant.ApplicationVariant;
import com.overseas.reschiper.plugin.model.KeyStore;
import kotlin.Pair;
import org.gradle.api.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 从 AGP 的公开 DSL 解析 variant 的签名配置。
 *
 * <p>旧实现依赖 {@code ApplicationVariant.getSigningConfig()}（旧 Variant API，AGP 9 已移除）。
 * 新 Variant API 的 {@code variant.signingConfig} 只暴露配置入口（enableV1Signing 等），
 * 不提供 keystore 信息的读取，因此改走 DSL。{@link ApplicationVariantDimension#getSigningConfig()}
 * 在 AGP 8.0 ~ 9.x 的公开 DSL 中签名一致，可直接调用。
 *
 * <p>取值优先级与 AGP 自身的签名解析一致：
 * <ol>
 *     <li>Android Studio「Generate Signed Bundle」或命令行注入的 {@code -Pandroid.injected.signing.*}；</li>
 *     <li>buildType 的 signingConfig；</li>
 *     <li>productFlavor 的 signingConfig（按 variant 的 flavor 优先级顺序）；</li>
 *     <li>defaultConfig 的 signingConfig。</li>
 * </ol>
 *
 * <p>解析不到签名或签名字段不完整时<b>不做任何兜底</b>（不再回退 debug keystore），
 * 由 {@code ResChiperTask} 在执行时直接报错，避免产出与预期签名不一致的包。
 */
public final class SigningConfig {

    private static final String INJECTED_STORE_FILE = "android.injected.signing.store.file";
    private static final String INJECTED_STORE_PASSWORD = "android.injected.signing.store.password";
    private static final String INJECTED_KEY_ALIAS = "android.injected.signing.key.alias";
    private static final String INJECTED_KEY_PASSWORD = "android.injected.signing.key.password";

    private SigningConfig() {
    }

    /** 签名解析结果：{@link #keyStore} 与 {@link #problem} 有且仅有一个非空。 */
    public static final class Result {
        public final @Nullable KeyStore keyStore;
        public final @Nullable String problem;

        private Result(@Nullable KeyStore keyStore, @Nullable String problem) {
            this.keyStore = keyStore;
            this.problem = problem;
        }

        static @NotNull Result of(@NotNull KeyStore keyStore) {
            return new Result(keyStore, null);
        }

        static @NotNull Result error(@NotNull String problem) {
            return new Result(null, problem);
        }
    }

    /**
     * 在配置期（onVariants 回调内）解析 variant 的签名信息。
     * keystore 文件是否存在留到任务执行时校验（debug keystore 等可能在构建过程中才生成）。
     */
    public static @NotNull Result resolve(@NotNull Project project, @NotNull ApplicationVariant variant) {
        Result injected = resolveInjected(project);
        if (injected != null) {
            return injected;
        }

        ApplicationExtension android = project.getExtensions().findByType(ApplicationExtension.class);
        if (android == null) {
            return Result.error("未找到 com.android.application 的 android 扩展");
        }

        String buildTypeName = variant.getBuildType();
        if (buildTypeName != null) {
            ApplicationVariantDimension buildType = android.getBuildTypes().findByName(buildTypeName);
            if (buildType != null && buildType.getSigningConfig() != null) {
                return fromDsl("buildTypes." + buildTypeName, buildType.getSigningConfig());
            }
        }

        for (Pair<String, String> flavor : variant.getProductFlavors()) {
            String flavorName = flavor.getSecond();
            ApplicationVariantDimension productFlavor = android.getProductFlavors().findByName(flavorName);
            if (productFlavor != null && productFlavor.getSigningConfig() != null) {
                return fromDsl("productFlavors." + flavorName, productFlavor.getSigningConfig());
            }
        }

        ApplicationVariantDimension defaultConfig = android.getDefaultConfig();
        if (defaultConfig.getSigningConfig() != null) {
            return fromDsl("defaultConfig", defaultConfig.getSigningConfig());
        }

        return Result.error("未指定签名：buildTypes." + buildTypeName
                + "、productFlavors、defaultConfig 均未配置 signingConfig，"
                + "也没有通过 -P" + INJECTED_STORE_FILE + " 等参数注入签名");
    }

    /** 读取 AS 向导 / 命令行注入的签名；未注入时返回 null。 */
    private static @Nullable Result resolveInjected(@NotNull Project project) {
        String storeFile = project.getProviders().gradleProperty(INJECTED_STORE_FILE).getOrNull();
        if (storeFile == null) {
            return null;
        }
        String storePassword = project.getProviders().gradleProperty(INJECTED_STORE_PASSWORD).getOrNull();
        String keyAlias = project.getProviders().gradleProperty(INJECTED_KEY_ALIAS).getOrNull();
        String keyPassword = project.getProviders().gradleProperty(INJECTED_KEY_PASSWORD).getOrNull();
        return build("注入参数 -P" + INJECTED_STORE_FILE, project.file(storeFile),
                storePassword, keyAlias, keyPassword);
    }

    private static @NotNull Result fromDsl(@NotNull String source, @NotNull ApkSigningConfig signing) {
        String name = source + ".signingConfig(" + signing.getName() + ")";
        return build(name, signing.getStoreFile(), signing.getStorePassword(),
                signing.getKeyAlias(), signing.getKeyPassword());
    }

    private static @NotNull Result build(@NotNull String source,
                                         @Nullable File storeFile,
                                         @Nullable String storePassword,
                                         @Nullable String keyAlias,
                                         @Nullable String keyPassword) {
        List<String> missing = new ArrayList<>();
        if (storeFile == null) missing.add("storeFile");
        if (storePassword == null) missing.add("storePassword");
        if (keyAlias == null) missing.add("keyAlias");
        if (keyPassword == null) missing.add("keyPassword");
        if (!missing.isEmpty()) {
            return Result.error("签名配置不完整：" + source + " 缺少 " + String.join("、", missing));
        }
        return Result.of(new KeyStore(storeFile, storePassword, keyAlias, keyPassword));
    }
}
