package com.xml.guard.utils

import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.File

/**
 * 混淆收尾：类重命名全部完成后，把所有模块 XML（layout/navigation/xml + manifest）里的旧类名
 * 统一同步为新类名，再校验 XML 引用的工程内类是否都存在。
 *
 * 之所以需要这一步：obfuscateAllClass 会把 dir mapping 中整个包的类全部改名，但 handleResDir
 * 只处理了「当时能在本模块及其依赖中找到」的类，以下情况 XML 会残留旧类名：
 * - library 的 layout 引用 app 模块中的类（library 依赖不到 app）；
 * - 某个 manifest/xml 没被扫描到（如自定义 manifest 路径）；
 * - 类在本次之前已被映射过，但 XML 是后来新增的引用。
 */
class XmlClassSync(
    private val androidProjects: List<Project>,
    private val variantName: String,
    /** 旧全类名 -> 新全类名（顶级类） */
    private val classMapping: Map<String, String>,
    /** 混淆前的包名，用于判断某个包是否属于工程自身 */
    private val rawPackages: Set<String>,
) {

    private val javaDirs: List<File> by lazy {
        androidProjects.flatMap { it.javaDirs(variantName) }.distinct()
    }
    private val namespaces: Set<String> by lazy {
        androidProjects.mapTo(mutableSetOf()) { it.findPackage() }
    }
    private val classExistsCache = mutableMapOf<String, Boolean>()

    fun syncAndVerify() {
        val errors = mutableListOf<String>()
        androidProjects.forEach { project ->
            val namespace = project.findPackage()
            xmlFiles(project).forEach { xmlFile ->
                val rawText = xmlFile.readText()
                val text = rawText.syncClassNames(namespace) { old ->
                    val new = classMapping[old] ?: return@syncClassNames null
                    // 新类存在且旧类已不存在才替换，避免 mapping 里有但实际没改名（如白名单）时误改
                    if (classExists(new) && !classExists(old)) new else null
                }
                if (text != rawText) {
                    println("[XmlClassSync] 同步残留类名: ${xmlFile.path}")
                    xmlFile.writeText(text)
                }
                verify(xmlFile, text, namespace, errors)
            }
        }
        if (errors.isNotEmpty()) {
            throw GradleException(
                "XmlClassGuard: 以下 XML 引用的工程内类在源码中不存在，运行时会 ClassNotFoundException：\n" +
                        errors.joinToString("\n") { "  $it" }
            )
        }
    }

    private fun xmlFiles(project: Project): List<File> {
        val dirs = project.findXmlDirs(variantName, "layout", "navigation", "xml")
        val files = dirs.flatMap { dir ->
            dir.walkTopDown().filter { it.isFile && it.name.endsWith(".xml") }.toList()
        }
        return files + project.manifestFiles(variantName)
    }

    private fun verify(xmlFile: File, text: String, namespace: String, errors: MutableList<String>) {
        val classInfoList = runCatching {
            val parentName = xmlFile.parentFile.name
            when {
                xmlFile.name == "AndroidManifest.xml" -> findClassByManifest(text, namespace)
                parentName.startsWith("navigation") -> findFragmentInfoList(text)
                else -> findClassByLayoutXml(text, namespace)
            }
        }.getOrElse { return }
        classInfoList.map { it.classPath.normalizeClassPath() }
            .filter { it.contains('.') && isProjectPackage(it.substringBefore('$').getDirPath()) }
            .distinct()
            .filterNot { referenceExists(it) }
            .forEach { errors.add("${xmlFile.path} -> $it") }
    }

    //包是否属于工程自身：源码中存在该目录 / 位于某模块 namespace 下 / 曾被 dir mapping 混淆过
    private fun isProjectPackage(pkg: String): Boolean {
        if (pkg in rawPackages) return true
        if (namespaces.any { pkg == it || pkg.startsWith("$it.") }) return true
        val path = pkg.replace('.', File.separatorChar)
        return javaDirs.any { File(it, path).isDirectory }
    }

    /**
     * XML 中的类引用是否存在。内部类可能写成 `a.B$C`，也可能写成 `a.B.C`（databinding 的 type），
     * 后者无法从字面区分包名和类名，因此逐级去掉末段，只要某一级是存在的顶级类即视为存在。
     */
    private fun referenceExists(classPath: String): Boolean {
        var name = classPath.substringBefore('$')
        while (name.contains('.')) {
            if (classExists(name)) return true
            name = name.substringBeforeLast('.')
        }
        return false
    }

    //顶级类是否存在（严格匹配，同步替换时用它判断旧类是否已改名）
    private fun classExists(classPath: String): Boolean = classExistsCache.getOrPut(classPath) {
        val topClass = classPath.substringBefore('$')
        val pkgPath = topClass.getDirPath().replace('.', File.separatorChar)
        val name = topClass.substringAfterLast('.')
        val declaration = Regex("""\b(class|interface|object)\s+${Regex.escape(name)}\b""")
        javaDirs.any { dir ->
            val pkgDir = File(dir, pkgPath)
            if (File(pkgDir, "$name.java").isFile || File(pkgDir, "$name.kt").isFile) return@any true
            //kotlin 一个文件可声明多个类
            pkgDir.listFiles { f -> f.isFile && f.name.endsWith(".kt") }
                ?.any { declaration.containsMatchIn(it.readText()) } == true
        }
    }
}

//去掉泛型、数组等修饰，如 databinding 的 type="java.util.List&lt;String&gt;"
private fun String.normalizeClassPath(): String = substringBefore('<').substringBefore('[').trim()

private val CLASS_NAME_TOKEN = Regex(
    // 1、全类名，前面不能是标识符字符或 . $ ；2、引号内以 . 开头的相对类名（相对 namespace）
    """(?<![\w.$])[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)+|(?<=["'])\.[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*"""
)

/**
 * 把 XML 文本中的类名按 [lookup] 替换为新全类名，[lookup] 返回 null 表示不替换。
 * - 支持 `.xxx` 相对类名（按 [namespace] 展开），替换后写成全类名；
 * - 支持内部类及嵌套引用：`a.B$C`、`a.B.C` 会按最长前缀 `a.B` 匹配，后缀保持不变。
 */
fun String.syncClassNames(namespace: String, lookup: (String) -> String?): String =
    CLASS_NAME_TOKEN.replace(this) { match ->
        val token = match.value
        val fullName = if (token.startsWith(".")) namespace + token else token
        var end = fullName.length
        while (end > 0) {
            val candidate = fullName.substring(0, end)
            if (candidate.contains('.')) {
                val replacement = lookup(candidate)
                if (replacement != null) return@replace replacement + fullName.substring(end)
            }
            end = candidate.lastIndexOf('.')
        }
        token
    }
