package com.xml.guard

import com.xml.guard.tasks.RenameSourceFilesWithReferencesTask
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.xml.guard.entensions.GuardExtension
import com.xml.guard.model.aabResGuard
import com.xml.guard.model.andResGuard
import com.xml.guard.model.resChiper
import com.xml.guard.tasks.FindConstraintReferencedIdsTask
import com.xml.guard.tasks.ImageChangeMd5Task
import com.xml.guard.tasks.RenameSourceFilesWithReferencesTaskNew
import com.xml.guard.tasks.XmlClassGuardTask
import com.xml.guard.tasks.XmlClassGuardWithMappingTask
import com.xml.guard.utils.AgpVersion
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider
import kotlin.reflect.KClass

/**
 * User: ljx
 * Date: 2022/2/25
 * Time: 19:03
 *
 * AGP 9 兼容改造：
 * 1. 移除 [AppExtension]/[com.android.build.gradle.api.ApplicationVariant] 等旧 API
 *    （AGP 9 的 android.newDsl=true 默认下已不存在），
 *    改用新 Variant API [ApplicationAndroidComponentsExtension.onVariants] 注册任务。
 *    新 API 在 AGP 7.x 起稳定存在，且在 AGP 9 的 android.newDsl=true/false 两种模式下均可用。
 * 2. `tasks.create` 已在 Gradle 9 中移除，改用 [Project.tasks.register]（惰性注册）。
 * 3. 对 AndResGuard/AabResGuard 的任务挂接改为 `tasks.matching {}.configureEach {}` 惰性挂接，
 *    不再依赖其它插件任务先于本插件注册（onVariants 的执行时机早于旧插件的 afterEvaluate）。
 *    行为差异：若对应插件未安装，不再抛 GradleException，而是不挂接（find 任务不会出现在任务图中）。
 */
class XmlClassGuardPlugin : Plugin<Project> {

    override fun apply(project: Project) {
        checkApplicationPlugin(project)
        println("XmlClassGuard version is $version, agpVersion=${AgpVersion.agpVersion}")
        val guardExt = project.extensions.create("xmlClassGuard", GuardExtension::class.java)
        val androidComponents =
            project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        androidComponents.onVariants(androidComponents.selector().all()) { variant ->
            project.createTasks(guardExt, variant.name.capitalize())
        }
    }

    private fun Project.createTasks(guardExt: GuardExtension, variantName: String) {
        val xmlClassTask =
            createTask("xmlClassGuard$variantName", XmlClassGuardTask::class, guardExt, variantName)
        val xmlMappingTask =
            createTask("xmlClassWithMapping$variantName", XmlClassGuardWithMappingTask::class, guardExt, variantName)
        val renameTask =
            createTask("renameModels$variantName", RenameSourceFilesWithReferencesTaskNew::class, guardExt, variantName)
        if (guardExt.findAndConstraintReferencedIds) {
            createAndFindConstraintReferencedIdsTask(variantName)
        }
        if (guardExt.findAabConstraintReferencedIds) {
            createAabFindConstraintReferencedIdsTask(variantName)
        }
        if (guardExt.findResChiperConstraintReferencedIds) {
//            createResChiperFindConstraintReferencedIdsTask(variantName)
        }
        var changeImageTask: TaskProvider<out Task>? = null
        //需要修改图片文件md5.目前仅支持修改jpg或png。
        if (guardExt.changeImageMD5Count > 0) {
            val taskName = "imageChangeMD5$variantName"
            changeImageTask = createTask(taskName, ImageChangeMd5Task::class, guardExt, variantName)
        }
        if (changeImageTask != null) {
            xmlClassTask.configure { it.dependsOn(changeImageTask, renameTask) }
            xmlMappingTask.configure { it.dependsOn(changeImageTask, renameTask) }
        }
    }

    private fun Project.createAndFindConstraintReferencedIdsTask(variantName: String) {
        val taskName = "andFindConstraintReferencedIds$variantName"
        val task = createTask(taskName, FindConstraintReferencedIdsTask::class, andResGuard, variantName)
        // AndResGuard 的任务可能在本插件的 onVariants 之后才注册，用 configureEach 惰性挂接
        tasks.matching { it.name == "resguard$variantName" }.configureEach { it.dependsOn(task) }
    }

    private fun Project.createAabFindConstraintReferencedIdsTask(variantName: String) {
        val taskName = "aabFindConstraintReferencedIds$variantName"
        val task = createTask(taskName, FindConstraintReferencedIdsTask::class, aabResGuard, variantName)
        // AabResGuard 的任务可能在本插件的 onVariants 之后才注册，用 configureEach 惰性挂接
        tasks.matching { it.name == "aabresguard$variantName" }.configureEach { it.dependsOn(task) }
    }

    private fun Project.createResChiperFindConstraintReferencedIdsTask(variantName: String) {
        val taskName = "resChiperFindConstraintReferencedIds$variantName"
        val task = createTask(taskName, FindConstraintReferencedIdsTask::class, resChiper, variantName)
        tasks.matching { it.name == "resChiper$variantName" }.configureEach { it.dependsOn(task) }
    }

    private fun checkApplicationPlugin(project: Project) {
        if (!project.plugins.hasPlugin("com.android.application")) {
            throw GradleException("Android Application plugin required")
        }
    }

    private fun <T : Task> Project.createTask(
        taskName: String,
        taskClass: KClass<T>,
        vararg params: Any
    ): TaskProvider<T> {
        val exists = tasks.names.contains(taskName)
        if (exists) {
            @Suppress("UNCHECKED_CAST")
            return tasks.named(taskName, taskClass.java) as TaskProvider<T>
        }
        return tasks.register(taskName, taskClass.java, *params)
    }
}
