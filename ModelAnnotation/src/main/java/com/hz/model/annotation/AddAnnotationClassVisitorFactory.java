package com.hz.model.annotation;

import com.android.build.api.instrumentation.AsmClassVisitorFactory;
import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationParameters;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.objectweb.asm.ClassVisitor;

/**
 * 通过 AGP Instrumentation API 为指定包下的 model 类字段注入 Gson 的 @SerializedName。
 * <p>
 * 替代原先 finalizedBy 编译任务、再原地改写 build/intermediates 下 class 文件的做法：
 * AGP 9 下 Kotlin 编译产物目录（built-in Kotlin）与 javac 目录均已变化，硬编码路径不再可靠；
 * Instrumentation API 自 AGP 7.2 起稳定提供，AGP 8.x / 9.x 通用，且支持增量与构建缓存。
 */
public abstract class AddAnnotationClassVisitorFactory
        implements AsmClassVisitorFactory<AddAnnotationClassVisitorFactory.Params> {

    // Gson 的 SerializedName 描述符
    static final String ANNOTATION_DESC = "Lcom/google/gson/annotations/SerializedName;";

    public interface Params extends InstrumentationParameters {
        @Input
        ListProperty<String> getSubPackagePaths();

        @Input
        Property<String> getChannel();
    }

    @Override
    public ClassVisitor createClassVisitor(ClassContext classContext, ClassVisitor nextClassVisitor) {
        String channel = getParameters().get().getChannel().get();
        return new AddAnnotationClassVisitor(nextClassVisitor, ANNOTATION_DESC, channel);
    }

    @Override
    public boolean isInstrumentable(ClassData classData) {
        String className = classData.getClassName();
        for (String subPackage : getParameters().get().getSubPackagePaths().get()) {
            // 与原实现一致：包含子包下的所有类
            if (subPackage.isEmpty() || className.startsWith(subPackage + ".")) {
                return true;
            }
        }
        return false;
    }
}
