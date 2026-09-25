package com.hz.model.annotation;

import com.android.build.api.instrumentation.InstrumentationScope;
import com.android.build.api.variant.AndroidComponentsExtension;
import com.android.build.api.variant.Variant;

import org.gradle.api.Action;
import org.gradle.api.Plugin;
import org.gradle.api.Project;

/**
 * AGP 9 兼容改造：
 * 1. 移除 AppExtension / LibraryExtension / ApplicationVariant 等旧 API
 *    （AGP 9 的 android.newDsl=true 默认下已不存在），改用新 Variant API
 *    {@link AndroidComponentsExtension#onVariants}，AGP 8.x / 9.x 通用。
 * 2. 不再注册 addAnnotationTask{Variant} 任务去原地改写编译产物，
 *    改为 {@link AddAnnotationClassVisitorFactory} 通过 Instrumentation API 注入注解。
 * 3. 通过 pluginManager.withPlugin 监听 Android 插件，不再要求本插件必须在其之后 apply。
 */
public class ModelAnnotationPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        // 注册扩展，允许用户配置多个包名
        AnnotationConfig extension = project.getExtensions().create("annotationConfig", AnnotationConfig.class, project);
        project.getPluginManager().withPlugin("com.android.application", plugin -> register(project, extension));
        project.getPluginManager().withPlugin("com.android.library", plugin -> register(project, extension));
    }

    @SuppressWarnings("unchecked")
    private void register(Project project, AnnotationConfig extension) {
        AndroidComponentsExtension<?, ?, Variant> androidComponents =
                project.getExtensions().getByType(AndroidComponentsExtension.class);
        androidComponents.onVariants(androidComponents.selector().all(), (Action<Variant>) variant -> {
            variant.getInstrumentation().transformClassesWith(
                    AddAnnotationClassVisitorFactory.class,
                    InstrumentationScope.PROJECT,
                    params -> {
                        // 惰性读取，annotationConfig {} 写在 android {} 之后也能生效
                        params.getSubPackagePaths().set(project.provider(extension::getSubPackagePaths));
                        // 与原实现一致：channel 未配置时按 "null" 参与哈希
                        params.getChannel().set(project.provider(() -> String.valueOf(extension.getChannel())));
                        return kotlin.Unit.INSTANCE;
                    });
        });
    }
}
