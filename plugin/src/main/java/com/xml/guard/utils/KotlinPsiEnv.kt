package com.xml.guard.utils

import org.jetbrains.kotlin.cli.common.CLIConfigurationKeys
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.Disposable
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.*
import org.jetbrains.kotlin.resolve.ImportPath
import java.io.File

/**
 * 轻量 Kotlin PSI 环境，支持 AST 修改，不依赖 IntelliJ SDK。
 */
class KotlinPsiEnv {

    // 内部 Disposable（空实现即可）
    private val disposable = object {
        fun dispose() {}
    }

    // 创建 Kotlin 项目环境
    val project = KotlinCoreEnvironment.createForProduction(
        parentDisposable = Disposable { },
        configuration = CompilerConfiguration().apply {
            put(CLIConfigurationKeys.MESSAGE_COLLECTOR_KEY, MessageCollector.NONE)
            put(CommonConfigurationKeys.MODULE_NAME, "guard-psi")
        },
        configFiles = EnvironmentConfigFiles.JVM_CONFIG_FILES
    ).project

    private val psiFactory by lazy { KtPsiFactory(project, false) }

    /**
     * 从 Kotlin 文件创建 KtFile
     */
    fun createKtFile(file: File): KtFile {
        val text = file.readText()
        return psiFactory.createFile(file.name, text)
    }

    /**
     * 替换类名及所有引用
     */
    fun renameClass(file: File, oldFqName: String, newFqName: String) {
        val ktFile = createKtFile(file)

        val oldName = oldFqName.substringAfterLast('.')
        val newName = newFqName.substringAfterLast('.')
        val oldPackage = oldFqName.substringBeforeLast('.', "")
        val newPackage = newFqName.substringBeforeLast('.', "")

        // 1. 修改 package 名（如果有变化）
        if (oldPackage != newPackage && ktFile.packageDirective != null) {
            val pkgDirective = ktFile.packageDirective!!
            val newPkg = psiFactory.createPackageDirective(FqName(newPackage))
            pkgDirective.replace(newPkg)
        }

        // 2. 修改类名 / 枚举名 / object
        ktFile.declarations.forEach { decl ->
            if (decl is KtClassOrObject && decl.name == oldName) {
                decl.setName(newName)
            }
        }

        // 3. 修改 import
        ktFile.importDirectives.forEach { imp ->
            val impFq = imp.importPath?.fqName?.asString() ?: return@forEach
            if (impFq == oldFqName) {
                val newImport = psiFactory.createImportDirective(
                    ImportPath(FqName(newFqName), false)
                )
                imp.replace(newImport)
            }
        }

        // 4. 修改属性类型、函数参数和返回值类型
        ktFile.accept(object : KtTreeVisitorVoid() {
            override fun visitTypeReference(typeReference: KtTypeReference) {
                val text = typeReference.text
                if (text == oldName || text == oldFqName) {
                    val newType = psiFactory.createType(newName)
                    typeReference.replace(newType)
                }
                super.visitTypeReference(typeReference)
            }

            override fun visitCallExpression(expression: KtCallExpression) {
                // 构造函数调用：A(...) -> D(...)
                val callee = expression.calleeExpression
                if (callee != null && callee.text == oldName) {
                    val newCallee = psiFactory.createSimpleName(newName)
                    callee.replace(newCallee)
                }
                super.visitCallExpression(expression)
            }

            override fun visitSimpleNameExpression(expression: KtSimpleNameExpression) {
                if (expression.getReferencedName() == oldName) {
                    val newSimple = psiFactory.createSimpleName(newName)
                    expression.replace(newSimple)
                }
                super.visitSimpleNameExpression(expression)
            }
        })

        // 写回文件
        file.writeText(ktFile.text)
    }
}
