package com.xml.guard.utils

import com.xml.guard.model.ClassInfo
import groovy.util.Node
import groovy.util.NodeList
import groovy.xml.XmlParser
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
 *    sourceSets 目录读取改为约定路径（src/<sourceSet>/{java,kotlin,aidl,res}、
 *    src/main/AndroidManifest.xml），与 AGP 版本无关。
 *    注意：不再支持用户通过 DSL 配置的自定义 srcDirs。
 * 2. namespace 读取改为反射调用 android 扩展的 getNamespace()（AGP 7.4+ 的新旧实现均有该方法），
 *    失败时回退解析 manifest 的 package 属性。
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
    val androidExtension = extensions.findByName("android")
    if (androidExtension != null) {
        // AGP 7.4+ 的 android 扩展（新旧实现）均有 getNamespace()
        val namespace = runCatching {
            androidExtension.javaClass.getMethod("getNamespace")
                .invoke(androidExtension) as? String
        }.getOrNull()
        if (!namespace.isNullOrBlank()) {
            return namespace
        }
    }
    val rootNode = XmlParser(false, false).parse(manifestFile())
    return rootNode.attribute("package").toString()
}

//返回java/kotlin代码目录,可能有多个
fun Project.javaDirs(variantName: String): List<File> {
    val nameSet = sourceSetNameSet(variantName)
    val javaDirs = mutableListOf<File>()
    nameSet.forEach { name ->
        // AGP 语义：java sourceSet 同时包含 java 与 kotlin 目录
        listOf("java", "kotlin").forEach { lang ->
            val dir = file("src/$name/$lang")
            if (dir.exists()) {
                javaDirs.add(dir)
            }
        }
    }
    return javaDirs
}

fun Project.aidlDirs(variantName: String): List<File> {
    val nameSet = sourceSetNameSet(variantName)
    val aidlDirs = mutableListOf<File>()
    nameSet.forEach { name ->
        val dir = file("src/$name/aidl")
        if (dir.exists()) {
            aidlDirs.add(dir)
        }
    }
    return aidlDirs
}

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
fun Project.resDirs(variantName: String): List<File> {
    val nameSet = sourceSetNameSet(variantName)
    val resDirs = mutableListOf<File>()
    nameSet.forEach { name ->
        val dir = file("src/$name/res")
        if (dir.exists()) {
            resDirs.add(dir)
        }
    }
    return resDirs
}

//返回manifest文件目录,有且仅有一个
fun Project.manifestFile(): File = file("src/main/AndroidManifest.xml")

private fun Project.sourceSetNameSet(variantName: String): MutableSet<String> {
    val nameSet = mutableSetOf<String>()
    nameSet.add("main")
    if (isAndroidProject()) {
        nameSet.addAll(variantName.splitWords())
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
