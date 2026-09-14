package com.overseas.reschiper.plugin.tasks;

import org.dom4j.Document;
import org.dom4j.DocumentException;
import org.dom4j.Element;
import org.dom4j.io.SAXReader;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 收集布局 XML 中 {@code app:constraint_referenced_ids} 引用的 id，输出到文件供
 * {@link ResChiperTask} 合并进资源混淆白名单。
 *
 * <p>自 0.1.5 起改为纯 Java + dom4j 实现（原 Kotlin + groovy XmlParser 版本依赖已移除的
 * {@code BaseExtension}，且 Groovy 4 下存在包名兼容风险）。id 收集结果通过输出文件在任务链中传递，
 * 不再于执行期修改共享的 extension 对象，兼容 Configuration Cache。
 */
public abstract class RCFindConstraintReferencedIdsTask extends DefaultTask {

    /** variant 名称，用于确定参与收集的 source set。 */
    @Input
    public abstract Property<String> getVariantName();

    /** 布局 XML 目录集合（由插件在配置期收集所有 Android 子工程的相关 source set）。 */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getLayoutDirs();

    /** 输出：每行一个 {@code *.R.id.<id>} 白名单条目。 */
    @OutputFile
    public abstract RegularFileProperty getIdsOutput();

    @TaskAction
    public void execute() throws IOException {
        Set<String> ids = new LinkedHashSet<>();
        for (File layoutDir : getLayoutDirs()) {
            File[] xmlFiles = layoutDir.listFiles((dir, name) -> name.endsWith(".xml"));
            if (xmlFiles == null) {
                continue;
            }
            for (File layoutFile : xmlFiles) {
                ids.addAll(findReferencedIds(layoutFile));
            }
        }
        getLogger().lifecycle("ids size is {} \n{}", ids.size(), ids);

        List<String> lines = new ArrayList<>(ids.size());
        for (String id : ids) {
            lines.add("*.R.id." + id);
        }
        File output = getIdsOutput().get().getAsFile();
        File parent = output.getParentFile();
        if (parent != null && !parent.exists()) {
            Files.createDirectories(parent.toPath());
        }
        Files.write(output.toPath(), lines, StandardCharsets.UTF_8);
    }

    /**
     * 解析单个布局文件，按属性 local name 匹配 {@code constraint_referenced_ids}（与旧实现等价且更健壮）。
     */
    private @NotNull Set<String> findReferencedIds(@NotNull File layoutFile) {
        Set<String> ids = new LinkedHashSet<>();
        SAXReader reader = new SAXReader();
        reader.setEncoding("UTF-8");
        Document document;
        try {
            document = reader.read(layoutFile);
        } catch (DocumentException e) {
            throw new IllegalStateException("Failed to parse layout file: " + layoutFile, e);
        }
        Element root = document.getRootElement();
        if (root == null) {
            return ids;
        }
        // 广度优先遍历所有元素，与旧实现的 breadthFirst 语义一致
        Deque<Element> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            Element element = queue.poll();
            for (Object attrObj : element.attributes()) {
                org.dom4j.Attribute attribute = (org.dom4j.Attribute) attrObj;
                if ("constraint_referenced_ids".equals(attribute.getName())) {
                    String value = attribute.getValue();
                    if (value != null && !value.isBlank()) {
                        for (String id : value.split(",")) {
                            String trimmed = id.trim();
                            if (!trimmed.isEmpty()) {
                                ids.add(trimmed);
                            }
                        }
                    }
                }
            }
            queue.addAll(element.elements());
        }
        return ids;
    }
}
