package com.overseas.reschiper.plugin.tasks;

import com.overseas.reschiper.plugin.Extension;
import com.overseas.reschiper.plugin.command.Command;
import com.overseas.reschiper.plugin.command.model.DuplicateResMergerCommand;
import com.overseas.reschiper.plugin.command.model.FileFilterCommand;
import com.overseas.reschiper.plugin.command.model.ObfuscateBundleCommand;
import com.overseas.reschiper.plugin.command.model.StringFilterCommand;
import com.overseas.reschiper.plugin.model.KeyStore;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFile;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Custom Gradle task for running ResChiper.
 *
 * <p>所有外部输入均通过 Gradle {@code Property} 声明（由插件在配置期接线），
 * 任务自身不再持有 Project/Variant 状态，兼容 AGP 8/9 的新 Variant API 与 Configuration Cache。
 */
public abstract class ResChiperTask extends DefaultTask {

    private static final Logger logger = Logger.getLogger(ResChiperTask.class.getName());

    /** variant 名称，如 {@code release}、{@code paidRelease}。 */
    @Input
    public abstract Property<String> getVariantName();

    /** 输入：AGP 的最终 AAB（{@code SingleArtifact.BUNDLE}，即 sign&lt;Variant&gt;Bundle 的产物）。 */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getBundlePath();

    /** 输出：混淆后的 AAB（与原 AAB 同目录，文件名来自 resChiper DSL）。 */
    @OutputFile
    public abstract RegularFileProperty getObfuscatedBundlePath();

    /** resChiper DSL 配置（配置期接线，值由 Configuration Cache 做快照）。 */
    @Nested
    public abstract Property<Extension> getResChiperExtension();

    /** {@link RCFindConstraintReferencedIdsTask} 收集的 constraint ids 白名单补充文件（可选）。 */
    @Optional
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getReferencedIdsFile();

    /** 解析出的签名配置（来自注入参数或 AGP DSL），解析失败时为空，原因见 {@link #getSigningProblem()}。 */
    @Optional
    @Nested
    public abstract Property<KeyStore> getSigning();

    /** 签名解析失败的原因；非空时任务执行即报错。 */
    @Internal
    public abstract Property<String> getSigningProblem();

    /**
     * Executes the ResChiperTask.
     */
    @TaskAction
    public void execute() throws Exception {
        Extension resChiperExtension = getResChiperExtension().get();
        logger.log(Level.INFO, resChiperExtension.toString());

        Path bundlePath = getBundlePath().get().getAsFile().toPath();
        Path obfuscatedBundlePath = getObfuscatedBundlePath().get().getAsFile().toPath();
        KeyStore keyStore = requireSigning();

        printSignConfiguration(keyStore);
        printOutputFileLocation(obfuscatedBundlePath);

        Command.Builder builder = Command.builder();
        builder.setBundlePath(bundlePath);
        builder.setOutputPath(obfuscatedBundlePath);

        ObfuscateBundleCommand.Builder obfuscateBuilder = ObfuscateBundleCommand.builder()
                .setEnableObfuscate(resChiperExtension.getEnableObfuscation())
                .setObfuscationMode(resChiperExtension.getObfuscationMode())
                .setMergeDuplicatedResources(resChiperExtension.getMergeDuplicateResources())
                .setWhiteList(mergeWhiteList(resChiperExtension.getWhiteList()))
                .setFilterFile(resChiperExtension.getEnableFileFiltering())
                .setFileFilterRules(resChiperExtension.getFileFilterList())
                .setRemoveStr(resChiperExtension.getEnableFilterStrings())
                .setUnusedStrPath(resolveUnusedStringsPath(resChiperExtension))
                .setLanguageWhiteList(resChiperExtension.getLocaleWhiteList());
        if (resChiperExtension.getMappingFile() != null)
            obfuscateBuilder.setMappingPath(resChiperExtension.getMappingFile());

        if (keyStore != null && keyStore.storeFile != null && keyStore.storeFile.exists())
            builder.setStoreFile(keyStore.storeFile.toPath())
                    .setKeyAlias(keyStore.keyAlias)
                    .setKeyPassword(keyStore.keyPassword)
                    .setStorePassword(keyStore.storePassword);

        builder.setObfuscateBundleBuilder(obfuscateBuilder.build());

        FileFilterCommand.Builder fileFilterBuilder = FileFilterCommand.builder();
        fileFilterBuilder.setFileFilterRules(resChiperExtension.getFileFilterList());
        builder.setFileFilterBuilder(fileFilterBuilder.build());

        StringFilterCommand.Builder stringFilterBuilder = StringFilterCommand.builder();
        builder.setStringFilterBuilder(stringFilterBuilder.build());

        DuplicateResMergerCommand.Builder duplicateResMergeBuilder = DuplicateResMergerCommand.builder();
        builder.setDuplicateResMergeBuilder(duplicateResMergeBuilder.build());

        Command command = builder.build(builder.build(), Command.TYPE.OBFUSCATE_BUNDLE);
        command.execute(Command.TYPE.OBFUSCATE_BUNDLE);

        aabToApk(keyStore, obfuscatedBundlePath.toFile().getParentFile());
    }

    /**
     * 校验签名配置：未指定签名、字段不完整或 keystore 文件不存在时直接失败，
     * 不回退 debug keystore，避免产出签名与预期不一致的包。
     */
    private @NotNull KeyStore requireSigning() {
        String prefix = "ResChiper [" + getVariantName().get() + "] 签名校验失败，已终止资源混淆：";
        String problem = getSigningProblem().getOrNull();
        KeyStore keyStore = getSigning().getOrNull();
        if (problem != null || keyStore == null) {
            throw new GradleException(prefix + (problem != null ? problem : "未指定签名"));
        }
        if (!keyStore.storeFile.isFile()) {
            throw new GradleException(prefix + "keystore 文件不存在：" + keyStore.storeFile.getAbsolutePath());
        }
        return keyStore;
    }

    /**
     * 合并白名单：resChiper DSL 白名单 + 约束布局收集任务输出的 referenced ids。
     */
    private @NotNull Set<String> mergeWhiteList(@NotNull Set<String> dslWhiteList) throws IOException {
        Set<String> whiteList = new LinkedHashSet<>(dslWhiteList);
        RegularFile idsFile = getReferencedIdsFile().getOrNull();
        if (idsFile != null && idsFile.getAsFile().exists()) {
            List<String> lines = Files.readAllLines(idsFile.getAsFile().toPath(), StandardCharsets.UTF_8);
            for (String line : lines) {
                if (!line.isBlank()) {
                    whiteList.add(line.trim());
                }
            }
            logger.log(Level.INFO, "Merged " + lines.size()
                    + " constraint_referenced_ids entries into the whitelist");
        }
        return whiteList;
    }

    /**
     * 解析 unused strings 文件路径：优先使用 DSL 显式配置；未配置时按旧实现探测
     * {@code build/outputs/mapping/<variant>/release/unused_strings.txt}（保留原路径行为）。
     */
    private @Nullable String resolveUnusedStringsPath(@NotNull Extension resChiperExtension) {
        if (resChiperExtension.getEnableFilterStrings()
                && resChiperExtension.getUnusedStringFile() != null
                && !resChiperExtension.getUnusedStringFile().isBlank()) {
            return resChiperExtension.getUnusedStringFile();
        }

        String variantName = getVariantName().get();
        String simpleName = variantName.replace("Release", "");
        String name = Character.toLowerCase(simpleName.charAt(0)) + simpleName.substring(1);
        File usedFile = getProject().getLayout().getBuildDirectory()
                .file("outputs/mapping/" + name + "/release/unused_strings.txt").get().getAsFile();

        if (usedFile.exists()) {
            logger.log(Level.INFO, "find unused_strings.txt: " + usedFile.getAbsolutePath());
            return usedFile.getAbsolutePath();
        }
        logger.log(Level.SEVERE, "not exists unused_strings.txt: " + usedFile.getAbsolutePath()
                + "\nuse default path: " + resChiperExtension.getUnusedStringFile());
        return resChiperExtension.getUnusedStringFile();
    }

    /**
     * Prints the signing configuration.
     */
    private void printSignConfiguration(@Nullable KeyStore keyStore) {
        System.out.println("----------------------------------------");
        System.out.println(" Signing Configuration");
        System.out.println("----------------------------------------");
        if (keyStore == null || keyStore.storeFile == null) {
            System.out.println("\tKeyStoreFile:\t\tnone (unsigned)");
            return;
        }
        System.out.println("\tKeyStoreFile:\t\t" + keyStore.storeFile);
        System.out.println("\tKeyPassword:\t" + encrypt(keyStore.keyPassword));
        System.out.println("\tAlias:\t\t\t" + encrypt(keyStore.keyAlias));
        System.out.println("\tStorePassword:\t" + encrypt(keyStore.storePassword));
    }

    /**
     * Prints the output file location.
     */
    private void printOutputFileLocation(@NotNull Path obfuscatedBundlePath) {
        System.out.println("----------------------------------------");
        System.out.println(" Output configuration");
        System.out.println("----------------------------------------");
        System.out.println("\tFolder:\t\t" + obfuscatedBundlePath.getParent());
        System.out.println("\tFile:\t\t" + obfuscatedBundlePath.getFileName());
        System.out.println("----------------------------------------");
    }

    /**
     * Encrypts a value for printing (partially).
     */
    private @NotNull String encrypt(@Nullable String value) {
        if (value == null)
            return "/";
        if (value.length() > 2)
            return value.substring(0, value.length() / 2) + "****";
        return "****";
    }

    private void aabToApk(@Nullable KeyStore keyStore, @NotNull File bundleDir) {
        try {
            if (keyStore != null && keyStore.storeFile != null && keyStore.storeFile.exists()) {
                // 获取 bundletool-all-1.15.6.jar 的路径
                File jarFile = getProject().getLayout().getBuildDirectory()
                        .file("bundletool-all-1.15.6.jar").get().getAsFile();
                try (InputStream resourceStream = getClass().getClassLoader().getResourceAsStream("bundletool-all-1.15.6.jar");
                     FileOutputStream outputStream = new FileOutputStream(jarFile)) {
                    if (resourceStream == null) {
                        throw new IllegalStateException("bundletool-all-1.15.6.jar not found in resources");
                    }
                    byte[] buffer = new byte[4096];
                    int bytesRead;
                    while ((bytesRead = resourceStream.read(buffer)) != -1) {
                        outputStream.write(buffer, 0, bytesRead);
                    }
                }
                if (!jarFile.exists()) {
                    throw new IllegalStateException("bundletool JAR file not found: " + jarFile.getAbsolutePath());
                }

                File apks = new File(bundleDir, "app.apks");
                if (apks.exists()) {
                    apks.delete();
                }

                String outputPath = apks.getAbsolutePath();
                // 构造命令
                List<String> command = new ArrayList<>();
                command.add("java");
                command.add("-jar");
                command.add(jarFile.getAbsolutePath());
                command.add("build-apks");
                command.add("--bundle=" + getObfuscatedBundlePath().get().getAsFile().getAbsolutePath());
                command.add("--output=" + outputPath);
                command.add("--mode=universal");
                command.add("--ks=" + keyStore.storeFile.getAbsolutePath());
                command.add("--ks-pass=pass:" + keyStore.storePassword);
                command.add("--ks-key-alias=" + keyStore.keyAlias);
                command.add("--key-pass=pass:" + keyStore.keyPassword);

                // 执行命令
                System.out.println("Executing command: " + String.join(" ", command));
                ProcessBuilder processBuilder = new ProcessBuilder(command);
                processBuilder.directory(getProject().getProjectDir()); // 设置工作目录
                processBuilder.redirectErrorStream(true); // 合并标准输出和错误输出
                Process process = processBuilder.start();

                // 捕获输出
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        System.out.println(line);
                    }
                }

                // 检查退出状态
                int exitCode = process.waitFor();
                if (exitCode != 0) {
                    throw new RuntimeException("Command failed with exit code " + exitCode);
                }

                // 提取 APK 文件
                File apksFile = new File(bundleDir, "app.apks");
                File outApk = new File(bundleDir, "extracted-apks");

                // 清理输出目录
                if (outApk.exists()) {
                    deleteDirectory(outApk);
                }
                Files.createDirectories(outApk.toPath());

                // 根据操作系统选择解压方式
                String osName = System.getProperty("os.name").toLowerCase();
                System.out.println("osName: " + osName);
                List<String> extractCommand = new ArrayList<>();

                if (osName.contains("win")) {
                    // Windows 解决方案: 将 .apks 重命名为 .zip 再解压
                    File zipFile = new File(bundleDir, "app.zip");
                    if (zipFile.exists()) {
                        zipFile.delete();
                    }
                    // 重命名 .apks 为 .zip
                    if (!apksFile.renameTo(zipFile)) {
                        throw new IOException("Failed to rename .apks to .zip for Windows extraction");
                    }
                    // Windows 使用 PowerShell
                    extractCommand.add("powershell");
                    extractCommand.add("-Command");
                    extractCommand.add(String.format(
                            "Expand-Archive -Path '%s' -DestinationPath '%s' -Force",
                            zipFile.getAbsolutePath().replace("'", "''"),
                            outApk.getAbsolutePath().replace("'", "''")
                    ));
                } else {
                    // Linux/macOS 使用 unzip
                    extractCommand.add("unzip");
                    extractCommand.add("-o");
                    extractCommand.add(apksFile.getAbsolutePath());
                    extractCommand.add("-d");
                    extractCommand.add(outApk.getAbsolutePath());
                }

                // 执行提取命令
                System.out.println("Executing extract-apks command: " + String.join(" ", extractCommand));
                ProcessBuilder extractProcessBuilder = new ProcessBuilder(extractCommand);
                extractProcessBuilder.directory(getProject().getProjectDir());
                extractProcessBuilder.redirectErrorStream(true);
                Process extractProcess = extractProcessBuilder.start();

                // 捕获输出
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(extractProcess.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        System.out.println(line);
                    }
                }

                // 检查提取过程的退出状态
                int extractExitCode = extractProcess.waitFor();
                if (extractExitCode != 0) {
                    throw new RuntimeException("Extract command failed with exit code " + extractExitCode);
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to execute generateApks task", e);
        }
    }

    // 递归删除目录的辅助方法
    private void deleteDirectory(File directory) throws IOException {
        if (directory.isDirectory()) {
            File[] files = directory.listFiles();
            if (files != null) {
                for (File file : files) {
                    deleteDirectory(file);
                }
            }
        }
        if (!directory.delete()) {
            throw new IOException("Failed to delete: " + directory);
        }
    }
}
