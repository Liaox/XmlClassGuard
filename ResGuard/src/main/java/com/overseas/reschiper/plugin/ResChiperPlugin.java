package com.overseas.reschiper.plugin;

import com.android.build.api.artifact.SingleArtifact;
import com.android.build.api.dsl.AndroidSourceSet;
import com.android.build.api.dsl.CommonExtension;
import com.android.build.api.variant.ApplicationAndroidComponentsExtension;
import com.android.build.api.variant.ApplicationVariant;
import com.overseas.reschiper.plugin.internal.AGP;
import com.overseas.reschiper.plugin.internal.SigningConfig;
import com.overseas.reschiper.plugin.tasks.RCFindConstraintReferencedIdsTask;
import com.overseas.reschiper.plugin.tasks.ResChiperTask;
import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Plugin for integrating ResChiper into an Android Gradle project.
 *
 * <p>自 0.1.5 起基于 AGP 新 Variant API（{@code androidComponents.onVariants}）接线：
 * AAB 输入通过 {@link SingleArtifact#BUNDLE} 声明（自动建立对 AAB 生成任务链的依赖），
 * 不再依赖旧 Variant API 与任务名/反射探测，兼容 AGP 8.x 与 9.x，并兼容 Configuration Cache。
 */
public class ResChiperPlugin implements Plugin<Project> {

    private static final String APP_PLUGIN_ID = "com.android.application";

    @Override
    public void apply(@NotNull Project project) {
        checkApplicationPlugin(project);
        AGP.checkMinVersion();
        Extension extension = project.getExtensions().create("resChiper", Extension.class);

        project.getPlugins().withId(APP_PLUGIN_ID, plugin -> {
            ApplicationAndroidComponentsExtension components =
                    project.getExtensions().getByType(ApplicationAndroidComponentsExtension.class);
            // 显式使用 org.gradle.api.Action，避免与 Kotlin Function1 重载在 Java 中的歧义
            org.gradle.api.Action<ApplicationVariant> onVariant =
                    variant -> configureVariant(project, variant, extension);
            components.onVariants(components.selector().all(), onVariant);
        });

        printResChiperBuildConfiguration();
        printProjectBuildConfiguration(project);
    }

    /**
     * 通过新 Variant API 为每个 variant 注册 resChiper 任务链。
     */
    private void configureVariant(@NotNull Project project,
                                  @NotNull ApplicationVariant variant,
                                  @NotNull Extension extension) {
        String variantName = variant.getName();
        String capitalized = capitalize(variantName);

        // 1. 约束布局 constraint_referenced_ids 收集任务（输出文件，供 resChiper 任务读入白名单）
        Provider<RCFindConstraintReferencedIdsTask> findIdsTask = project.getTasks().register(
                "resChiperFindConstraintReferencedIds" + capitalized,
                RCFindConstraintReferencedIdsTask.class,
                task -> {
                    task.setGroup("guard");
                    task.setDescription("Collects app:constraint_referenced_ids values for the ResChiper whitelist");
                    task.getVariantName().set(variantName);
                    task.getIdsOutput().set(project.getLayout().getBuildDirectory()
                            .file("resChiper/referenced-ids/" + variantName + ".txt"));
                });
        collectLayoutDirs(project, variantName, findIdsTask);

        // 2. 资源混淆任务：输入为 AGP 的最终 AAB（SingleArtifact.BUNDLE 自动建立对 AAB 生成链的依赖）
        Provider<ResChiperTask> resChiperTask = project.getTasks().register(
                "resChiper" + capitalized,
                ResChiperTask.class,
                task -> {
                    task.setGroup("bundle");
                    task.setDescription("Assemble resource proguard for bundle file");
                    task.getOutputs().upToDateWhen(t -> false);
                    task.getVariantName().set(variantName);
                    task.getBundlePath().set(variant.getArtifacts().get(SingleArtifact.BUNDLE.INSTANCE));
                    task.getObfuscatedBundlePath().set(obfuscatedBundlePath(project, variantName, extension));
                    task.getResChiperExtension().set(extension);
                    task.getReferencedIdsFile().set(
                            findIdsTask.flatMap(RCFindConstraintReferencedIdsTask::getIdsOutput));
                    SigningConfig.Result signing = SigningConfig.resolve(project, variant);
                    task.getSigning().set(signing.keyStore);
                    task.getSigningProblem().set(signing.problem);
                });

        // 3. 接入 bundle 任务链：bundle<Variant> 先跑资源混淆（惰性挂接，任务不存在时不生效）
        project.getTasks().matching(task -> task.getName().equals("bundle" + capitalized))
                .configureEach(bundleTask -> bundleTask.dependsOn(resChiperTask));
    }

    /**
     * 混淆产物路径：与 AGP 的 AAB 输出同目录（{@code build/outputs/bundle/<variant>/}），文件名取自 DSL 配置。
     * 文件名与目录均在配置期解析，Provider 链不捕获 extension/variant 对象，Configuration Cache 兼容。
     */
    private static @NotNull Provider<RegularFile> obfuscatedBundlePath(@NotNull Project project,
                                                                       @NotNull String variantName,
                                                                       @NotNull Extension extension) {
        String name = extension.getObfuscatedBundleName();
        if (name == null || name.isBlank()) {
            name = variantName + "-obfuscated.aab";
        }
        return project.getLayout().getBuildDirectory().file("outputs/bundle/" + variantName + "/" + name);
    }

    /**
     * 在所有工程配置完成后，收集各 Android 工程（含 app 自身）中与 variant 相关的 layout 目录
     * （配置期收集，Configuration Cache 兼容）。
     *
     * <p>res 目录读取公开 DSL {@code android.sourceSets.<name>.res.directories}（AGP 8.6+），
     * 包含 DSL 中通过 {@code res.srcDirs(...)} 追加的自定义目录。
     */
    private void collectLayoutDirs(@NotNull Project project,
                                   @NotNull String variantName,
                                   @NotNull Provider<RCFindConstraintReferencedIdsTask> findIdsTask) {
        project.getGradle().projectsEvaluated(gradle -> {
            List<File> layoutDirs = new ArrayList<>();
            for (Project subProject : project.getRootProject().getSubprojects()) {
                if (!isAndroidProject(subProject)) {
                    continue;
                }
                for (File resDir : resDirs(subProject, variantName)) {
                    addLayoutChildren(resDir, layoutDirs);
                }
            }
            findIdsTask.get().getLayoutDirs().setFrom(layoutDirs);
        });
    }

    /** 在 res 目录下收集 layout* 子目录。 */
    private static void addLayoutChildren(@NotNull File resDir, @NotNull List<File> layoutDirs) {
        if (!resDir.isDirectory()) {
            return;
        }
        File[] children = resDir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory() && child.getName().startsWith("layout")) {
                layoutDirs.add(child);
            }
        }
    }

    private static boolean isAndroidProject(@NotNull Project project) {
        return project.getPlugins().hasPlugin(APP_PLUGIN_ID)
                || project.getPlugins().hasPlugin("com.android.library");
    }

    /**
     * Android 工程中与 variant 相关的各 sourceSet 的 res 目录（已去重、仅保留存在的目录）。
     *
     * <p>AGP 8.6+ 读取公开 DSL {@code AndroidSourceDirectorySet#getDirectories()}（相对工程目录的路径，
     * 可能重复）；AGP 8.6 以下无该接口，回退 {@code src/<sourceSet>/res} 约定路径。
     */
    private static @NotNull List<File> resDirs(@NotNull Project project, @NotNull String variantName) {
        Set<String> wanted = new LinkedHashSet<>();
        wanted.add("main");
        wanted.addAll(splitWords(variantName));
        // 完整 variant 名对应的 sourceSet，如 buildType 为 preRelease 时的 src/preRelease
        wanted.add(variantName);

        CommonExtension<?, ?, ?, ?, ?, ?> android = project.getExtensions().findByType(CommonExtension.class);
        boolean canReadDsl = android != null && AGP.isAtLeast(8, 6);

        Set<File> resDirs = new LinkedHashSet<>();
        for (String name : wanted) {
            if (canReadDsl) {
                AndroidSourceSet sourceSet = android.getSourceSets().findByName(name);
                if (sourceSet == null) {
                    continue;
                }
                for (String dir : sourceSet.getRes().getDirectories()) {
                    resDirs.add(project.file(dir));
                }
            } else {
                resDirs.add(new File(project.getProjectDir(), "src/" + name + "/res"));
            }
        }
        List<File> existing = new ArrayList<>();
        for (File dir : resDirs) {
            if (dir.isDirectory()) {
                existing.add(dir);
            }
        }
        return existing;
    }

    /**
     * 与旧实现一致的驼峰拆词逻辑："paidRelease" -> [paid, release]。
     */
    private static @NotNull List<String> splitWords(@NotNull String variantName) {
        List<String> words = new ArrayList<>();
        int start = 0;
        for (int i = 1; i < variantName.length(); i++) {
            char prev = variantName.charAt(i - 1);
            char curr = variantName.charAt(i);
            boolean boundary = (Character.isLowerCase(prev) && Character.isUpperCase(curr))
                    || (Character.isUpperCase(prev) && Character.isUpperCase(curr)
                    && i + 1 < variantName.length() && Character.isLowerCase(variantName.charAt(i + 1)));
            if (boundary) {
                words.add(variantName.substring(start, i).toLowerCase(Locale.ROOT));
                start = i;
            }
        }
        words.add(variantName.substring(start).toLowerCase(Locale.ROOT));
        return words;
    }

    private static @NotNull String capitalize(@NotNull String str) {
        return Character.toUpperCase(str.charAt(0)) + str.substring(1);
    }

    /**
     * Checks if the Android Application plugin is applied to the project.
     */
    private void checkApplicationPlugin(@NotNull Project project) {
        if (!project.getPlugins().hasPlugin(APP_PLUGIN_ID)) {
            throw new GradleException("Android Application plugin '" + APP_PLUGIN_ID + "' is required");
        }
    }

    /**
     * Prints the ResChiper build configuration information.
     */
    private void printResChiperBuildConfiguration() {
        System.out.println("----------------------------------------");
        System.out.println(" ResChiper Plugin Configuration:");
        System.out.println("----------------------------------------");
        System.out.println("- ResChiper version:\t" + ResChiper.VERSION);
        System.out.println("- BundleTool version:\t" + ResChiper.BT_VERSION);
    }

    /**
     * Prints the project's build information.
     */
    private void printProjectBuildConfiguration(@NotNull Project project) {
        System.out.println("- AGP version:\t\t" + AGP.getAgpVersion());
        System.out.println("- Running Gradle version:\t" + project.getGradle().getGradleVersion());
    }
}
