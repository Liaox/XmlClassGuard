// buildSrc/src/main/kotlin/com/example/PackageCollectorTask.kt
package com.example

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import org.objectweb.asm.ClassReader
import java.io.File
import java.io.FileInputStream
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.zip.ZipException

@CacheableTask
abstract class PackageCollectorTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classesDirs: ConfigurableFileCollection

    @get:Input
    abstract val enabled: Property<Boolean>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @get:Input
    abstract val excludedPackages: ListProperty<String>

    @get:Input
    abstract val includedPackages: ListProperty<String>

    @TaskAction
    fun collectPackages() {
        if (!enabled.get()) {
            logger.lifecycle("Package collection is disabled")
            return
        }

        val packageSet = mutableSetOf<String>()

        // 处理类文件目录
        classesDirs.files.forEach { classesDir ->
            if (classesDir.exists() && classesDir.isDirectory) {
                processDirectory(classesDir, packageSet)
            } else if (classesDir.exists() && classesDir.isFile && classesDir.extension == "jar") {
                processJar(classesDir, packageSet)
            }
        }

        // 生成报告
        generateReport(packageSet)
    }

    private fun processDirectory(dir: File, packageSet: MutableSet<String>) {
        dir.walk().filter { it.isFile && it.extension == "class" }
            .forEach { classFile ->
                val packageName = extractPackageNameFromClassFile(classFile, dir)
                packageName?.let {
                    if (shouldIncludePackage(it)) {
                        packageSet.add(it)
                    }
                }
            }
    }

    private fun processJar(jarFile: File, packageSet: MutableSet<String>) {
        try {
            JarFile(jarFile).use { jar ->
                jar.entries().iterator().forEach { entry ->
                    if (entry.name.endsWith(".class")) {
                        val packageName = extractPackageNameFromJarEntry(entry)
                        packageName?.let {
                            if (shouldIncludePackage(it)) {
                                packageSet.add(it)
                            }
                        }
                    }
                }
            }
        } catch (e: ZipException) {
            logger.warn("Failed to process JAR file: ${jarFile.name}", e)
        } catch (e: Exception) {
            logger.warn("Unexpected error processing JAR file: ${jarFile.name}", e)
        }
    }

    private fun extractPackageNameFromClassFile(classFile: File, baseDir: File): String? {
        return try {
            FileInputStream(classFile).use { fis ->
                val classReader = ClassReader(fis)
                val className = classReader.className.replace("/", ".")
                className.substringBeforeLast(".")
            }
        } catch (e: Exception) {
            logger.warn("Failed to read class file: ${classFile.name}", e)
            null
        }
    }

    private fun extractPackageNameFromJarEntry(entry: JarEntry): String? {
        val className = entry.name.replace("/", ".")
            .substringBeforeLast(".")
        return if (className.contains(".")) {
            className.substringBeforeLast(".")
        } else {
            ""
        }
    }

    private fun shouldIncludePackage(packageName: String): Boolean {
        // 检查排除列表
        if (excludedPackages.get().any { packageName.startsWith(it) }) {
            return false
        }

        // 检查包含列表（如果配置了）
        if (includedPackages.get().isNotEmpty() &&
            !includedPackages.get().any { packageName.startsWith(it) }) {
            return false
        }

        return true
    }

    private fun generateReport(packages: Set<String>) {
        val outputFile = outputFile.get().asFile
        outputFile.parentFile.mkdirs()

        outputFile.bufferedWriter().use { writer ->
            writer.write("Package collection report\n")
            writer.write("Generated at: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(java.util.Date())}\n")
            writer.write("Total packages found: ${packages.size}\n\n")

            packages.sorted().forEach { packageName ->
                writer.write("$packageName\n")
            }
        }

        logger.lifecycle("Package collection completed. Found ${packages.size} packages.")
        logger.lifecycle("Report generated at: ${outputFile.absolutePath}")
    }
}