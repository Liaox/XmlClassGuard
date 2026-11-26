package com.xml.guard.utils

import com.android.build.api.dsl.AndroidSourceDirectorySet
import com.android.build.api.dsl.AndroidSourceSet
import com.android.build.api.dsl.CommonExtension
import com.xml.guard.model.ClassInfo
import groovy.util.Node
import groovy.util.NodeList
import groovy.xml.XmlParser
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import java.io.File

/**
 * User: ljx
 * Date: 2022/3/6
 * Time: 22:54
 *
 * AGP 9 兼容改造：
 * 1. 移除 [com.android.build.gradle.BaseExtension] 等旧 API
 *    （AGP 9 的 android.newDsl=true 默认下已不存在）。
 *    sourceSets 目录改为读取公开 DSL [CommonExtension.getSourceSets] 的
 *    [AndroidSourceDirectorySet.getDirectories]（AGP 8.6+），可读到 DSL 中自定义的 srcDirs；
 *    AGP < 8.6 无该接口，回退约定路径 src/<sourceSet>/{java,kotlin,aidl,res}。
 *    manifest 在公开 DSL 中只有写接口，反射 DefaultAndroidSourceFile.getSrcFile() 读取，
 *    读不到时回退 src/main/AndroidManifest.xml、模块根目录 AndroidManifest.xml，都没有则构建失败。
 * 2. namespace 读取改为 [CommonExtension.getNamespace]，为空时回退解析 manifest 的 package 属性。
 * 3. Gradle 9 移除了 ProjectDependency.getDependencyProject()，改用
 *    getPath() + Project.findProject() 定位依赖工程（Gradle 8/9 通用）。
 */

val whiteList = arrayListOf(
    "layout", "data", "merge", "ViewStub", "include",
    "LinearLayout", "RelativeLayout", "FrameLayout", "AbsoluteLayout",
    "Button", "TextView", "View", "ImageView", "EditText", "ProgressBar",
    "androidx.constraintlayout.widget.ConstraintLayout",
    "androidx.core.widget.NestedScrollView",
    "androidx.constraintlayout.widget.Group",
    "androidx.constraintlayout.widget.Guideline",
    "androidx.appcompat.widget.Toolbar",
    "com.google.android.material.button.MaterialButton",
    "GridLayout", "GridView",
)

fun Project.findPackage(): String {
    val namespace = extensions.findByType(CommonExtension::class.java)?.namespace
    if (!namespace.isNullOrBlank()) {
        return namespace
    }
    val rootNode = XmlParser(false, false).parse(manifestFile())
    return rootNode.attribute("package").toString()
}

//返回java/kotlin代码目录,可能有多个
fun Project.javaDirs(variantName: String): List<File> =
    sourceDirs(variantName, listOf("java", "kotlin")) { listOf(it.java, it.kotlin) }

fun Project.aidlDirs(variantName: String): List<File> =
    sourceDirs(variantName, listOf("aidl")) { listOf(it.aidl) }

fun Project.findLayoutDirs(variantName: String) = findXmlDirs(variantName, "layout")
fun Project.findXmlDirs(variantName: String, vararg dirName: String): ArrayList<File> {
    return resDirs(variantName).flatMapTo(ArrayList()) { dir ->
        dir.listFiles { file, name ->
            //过滤res目录下xxx目录
            file.isDirectory && dirName.any { name.startsWith(it) }
        }?.toList() ?: emptyList()
    }
}

//返回res目录,可能有多个
fun Project.resDirs(variantName: String): List<File> =
    sourceDirs(variantName, listOf("res")) { listOf(it.res) }

/**
 * 返回 main sourceSet 的 manifest 文件，有且仅有一个。
 *
 * 模块可能通过 `sourceSets.main.manifest.srcFile 'AndroidManifest.xml'` 自定义路径
 * （如 NIM uikit），不能写死 src/main/AndroidManifest.xml，否则该 manifest 会被静默跳过、
 * 里面的四大组件类名得不到同步，运行时 ClassNotFoundException。
 * 找不到时直接失败，不再静默跳过。
 */
fun Project.manifestFile(): File =
    sourceSetManifest("main")
        ?: listOf(file("src/main/AndroidManifest.xml"), file("AndroidManifest.xml"))
            .firstOrNull { it.isFile }
        ?: throw GradleException(
            "XmlClassGuard: 找不到模块 $path 的 AndroidManifest.xml" +
                    "（已尝试 sourceSets.main.manifest.srcFile、src/main/AndroidManifest.xml、AndroidManifest.xml）"
        )

//返回与 variant 相关的全部已存在的 manifest 文件（main 必有，另含 debug、flavor 等 sourceSet 的）
fun Project.manifestFiles(variantName: String): List<File> {
    val main = manifestFile()
    val others = sourceSetNameSet(variantName).filter { it != "main" }.mapNotNull { name ->
        sourceSetManifest(name) ?: file("src/$name/AndroidManifest.xml").takeIf { it.isFile }
    }
    return (listOf(main) + others).distinct()
}

/**
 * 读取 DSL 中 sourceSet 的 manifest 路径：公开 DSL 的 [com.android.build.api.dsl.AndroidSourceFile]
 * 只有 srcFile(Any) 写接口，实现类 DefaultAndroidSourceFile（AGP 8/9 均有）提供 getSrcFile()，反射读取。
 */
private fun Project.sourceSetManifest(sourceSetName: String): File? = runCatching read@{
    val sourceSet = extensions.findByType(CommonExtension::class.java)
        ?.sourceSets?.findByName(sourceSetName) ?: return@read null
    val manifest = sourceSet.manifest
    manifest.javaClass.getMethod("getSrcFile").invoke(manifest) as? File
}.getOrNull()?.takeIf { it.isFile }

/**
 * 返回与 variant 相关的各 sourceSet 下已存在的源码目录（去重）。
 *
 * @param fallbackDirNames AGP < 8.6 时使用的约定目录名，即 src/<sourceSet>/<dirName>
 * @param selector         从 sourceSet 中选出目标目录集合，如 res、java + kotlin
 */
private fun Project.sourceDirs(
    variantName: String,
    fallbackDirNames: List<String>,
    selector: (AndroidSourceSet) -> List<AndroidSourceDirectorySet>,
): List<File> {
    val android = extensions.findByType(CommonExtension::class.java)
    // AndroidSourceDirectorySet.getDirectories() 自 AGP 8.6 起提供
    val canReadDsl = android != null && AgpVersion.versionCompare("8.6.0") >= 0
    return sourceSetNameSet(variantName).flatMap { name ->
        if (canReadDsl) {
            val sourceSet = android!!.sourceSets.findByName(name) ?: return@flatMap emptyList()
            // directories 为相对工程目录的路径字符串，可能重复（如 java 与 kotlin 均含 src/main/java）
            selector(sourceSet).flatMap { it.directories }.map { file(it) }
        } else {
            fallbackDirNames.map { file("src/$name/$it") }
        }
    }.distinct().filter { it.exists() }
}

private fun Project.sourceSetNameSet(variantName: String): MutableSet<String> {
    val nameSet = mutableSetOf<String>()
    nameSet.add("main")
    if (isAndroidProject()) {
        nameSet.addAll(variantName.splitWords())
        // 完整 variant 名对应的 sourceSet，如 buildType 为 preRelease 时的 src/preRelease
        nameSet.add(variantName.replaceFirstChar { it.lowercase() })
    }
    return nameSet
}


//查找依赖的Android Project，也就是子 module，包括间接依赖的子 module
fun Project.findDependencyAndroidProject(
    projects: MutableList<Project>,
    names: List<String> = mutableListOf("api", "implementation")
) {
    names.forEach { name ->
        val configuration = configurations.findByName(name) ?: return@forEach
        configuration.dependencies
            .withType(ProjectDependency::class.java)
            .forEach { dependency ->
                val dependencyProject = resolveDependencyProject(dependency) ?: return@forEach
                if (dependencyProject.isAndroidProject()) {
                    projects.add(dependencyProject)
                    dependencyProject.findDependencyAndroidProject(projects, mutableListOf("api"))
                }
            }
    }
}

/**
 * 解析项目依赖对应的 [Project]：
 * - Gradle 8.x：[ProjectDependency.getDependencyProject]（Gradle 9 已移除，
 *   直接调用会抛 [NoSuchMethodError]，由 runCatching 兜住）；
 * - Gradle 9.x：[ProjectDependency.getPath]（Gradle 8.11 起提供）+ [Project.findProject] 定位。
 * 两条链覆盖 Gradle 8/9 全部宿主。
 */
private fun Project.resolveDependencyProject(dependency: ProjectDependency): Project? {
    val direct = runCatching {
        dependency.dependencyProject
    }.getOrNull()
    if (direct != null) {
        return direct
    }
    val projectPath = runCatching {
        dependency.javaClass.getMethod("getPath").invoke(dependency) as? String
    }.getOrNull() ?: return null
    return findProject(projectPath)
}

fun Project.isAndroidProject() =
    plugins.hasPlugin("com.android.application")
            || plugins.hasPlugin("com.android.library")

//查找dir所在的Project，dir不存在，返回null
fun Project.findLocationProject(dir: String, variantName: String): Project? {
    val packageName = dir.replace(".", File.separator)
    val javaDirs = javaDirs(variantName)
    if (javaDirs.any { File(it, packageName).exists() }) {
        return this
    }
    val dependencyProjects = mutableListOf<Project>()
    findDependencyAndroidProject(dependencyProjects)
    dependencyProjects.forEach {
        val project = it.findLocationProject(dir, variantName)
        if (project != null) return project
    }
    return null
}

fun findClassByLayoutXml(text: String, packageName: String): List<ClassInfo> {
    val classInfoList = mutableListOf<ClassInfo>()
    val childrenList = XmlParser(false, false).parseText(text).breadthFirst()
    val destAttributes =
        mutableListOf("tools:context", "app:layout_behavior", "app:layoutManager", "android:name")
    for (children in childrenList) {
        val childNode = children as? Node ?: continue
        destAttributes.forEach { attributeName ->
            val attributeValue = childNode.attribute(attributeName)?.toString()
            if (!attributeValue.isNullOrBlank()) {
                val classname =
                    if (attributeValue.startsWith(".")) "$packageName$attributeValue" else attributeValue
                classInfoList.add(ClassInfo(classname))
            }
        }
        val nodeName = childNode.name().toString()
        if (nodeName !in whiteList) {
            if (nodeName == "variable" || nodeName == "import") {
                val typeValue = childNode.attribute("type").toString()
                classInfoList.add(ClassInfo(typeValue, fromImportNode = nodeName == "import"))
            } else {
                classInfoList.add(ClassInfo(nodeName))
            }
        }
    }
    return classInfoList
}

fun findFragmentInfoList(text: String): List<ClassInfo> {
    val classInfoList = mutableListOf<ClassInfo>()
    val rootNode = XmlParser(false, false).parseText(text)
    for (children in rootNode.children()) {
        val childNode = children as? Node ?: continue
        val childName = childNode.name()
        if ("fragment" == childName) {
            val classPath = childNode.attribute("android:name").toString()
            classInfoList.add(ClassInfo(classPath, childNode.children().isNotEmpty()))
        }
    }
    return classInfoList
}

//在manifest文件里，查找四大组件及Application，返回文件的package属性，即包名
fun findClassByManifest(text: String, packageName: String): List<ClassInfo> {
    val classInfoList = mutableListOf<ClassInfo>()
    val rootNode = XmlParser(false, false).parseText(text)
    val nodeList = rootNode.get("application") as? NodeList ?: return classInfoList
    val applicationNode = nodeList.firstOrNull() as? Node ?: return classInfoList
    val application = applicationNode.attribute("android:name")?.toString()
    if (application != null) {
        val classPath = if (application.startsWith(".")) "$packageName$application" else application
        classInfoList.add(ClassInfo(classPath))
    }
    for (children in applicationNode.children()) {
        val childNode = children as? Node ?: continue
        val childName = childNode.name()
        if ("activity" == childName || "service" == childName ||
            "receiver" == childName || "provider" == childName
        ) {
            val name = childNode.attribute("android:name").toString()
            val classPath = if (name.startsWith(".")) "$packageName$name" else name
            classInfoList.add(ClassInfo(classPath))
        }
    }
    return classInfoList
}
