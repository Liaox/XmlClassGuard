package com.code.transform;

import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.jdom2.Document;
import org.jdom2.Element;
import org.jdom2.input.SAXBuilder;
import org.jdom2.output.Format;
import org.jdom2.output.XMLOutputter;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Collectors;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

public class CodeTransformPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        // 在 Gradle 配置中添加一个 `codeTransform` 扩展，供用户配置包名和 XML 文件路径
        project.getExtensions().create("codeTransform", CodeTransformExtension.class);

        // 注册任务，只在声明了插件的模块中执行
        project.getTasks().register("transformCodeAndXml", task -> {
            task.doLast(t -> {
                // 检查当前模块是否配置了插件的扩展
                CodeTransformExtension extension = project.getExtensions().findByType(CodeTransformExtension.class);

                if (extension == null || (extension.getTargetPackages().isEmpty() && extension.getTargetXmlPaths().isEmpty())) {
                    project.getLogger().lifecycle("No target packages or XML paths specified. Skipping transformation.");
                    return;
                }

                project.getLogger().lifecycle("Executing transformation for module: " + project.getName());

                // 处理 Java 文件
                if (!extension.getTargetPackages().isEmpty()) {
                    File javaSrcDir = new File(project.getProjectDir(), "src/main/java");
                    if (javaSrcDir.exists()) {
                        try {
                            transformJavaDirectory(javaSrcDir, extension.getTargetPackages());
                            project.getLogger().lifecycle("Java code transformation completed for target packages: " + extension.getTargetPackages());
                        } catch (IOException e) {
                            project.getLogger().error("Error during Java code transformation", e);
                        }
                    } else {
                        project.getLogger().lifecycle("Java source directory not found: " + javaSrcDir.getAbsolutePath());
                    }
                }

                // 处理 XML 文件
                if (!extension.getTargetXmlPaths().isEmpty()) {
                    try {
                        for (String xmlPath : extension.getTargetXmlPaths()) {
                            File xmlDir = new File(project.getProjectDir(), xmlPath);
                            if (xmlDir.exists()) {
                                transformXmlDirectory(xmlDir);
                                project.getLogger().lifecycle("XML transformation completed for path: " + xmlDir.getAbsolutePath());
                            } else {
                                project.getLogger().lifecycle("XML path not found: " + xmlDir.getAbsolutePath());
                            }
                        }
                    } catch (IOException e) {
                        project.getLogger().error("Error during XML transformation", e);
                    }
                }
            });
        });
    }

    private void transformJavaDirectory(File srcDir, List<String> targetPackages) throws IOException {
        for (File file : srcDir.listFiles()) {
            if (file.isDirectory()) {
                transformJavaDirectory(file, targetPackages);
            } else if (file.getName().endsWith(".java")) {
                String relativePath = srcDir.toPath().relativize(file.toPath()).toString();
                String packagePath = relativePath.replace(File.separator, ".");
                // 检查文件是否属于目标包名
                if (isTargetPackage(packagePath, targetPackages)) {
                    transformJavaFile(file);
                }
            }
        }
    }

    private boolean isTargetPackage(String packagePath, List<String> targetPackages) {
        return targetPackages.stream().anyMatch(packagePath::startsWith);
    }

    private void transformJavaFile(File inputFile) throws IOException {
        String content = new String(Files.readAllBytes(inputFile.toPath()));
        String transformedContent = insertJavaLogic(content);
        Files.write(inputFile.toPath(), transformedContent.getBytes());
    }

    private String insertJavaLogic(String content) {
        String[] lines = content.split("\n");
        StringBuilder transformedContent = new StringBuilder();
        Random random = new Random();

        // 随机代码片段
        String[] codeSnippets = {
                "if (System.currentTimeMillis() % 2 == 0) {\n        System.out.println(\"Even timestamp logic executed.\");\n    }",
                "for (int i = 0; i < "+ (random.nextInt(3)+1) +"; i++) {\n        System.out.println(\"Loop logic: \" + i);\n    }",
                "try {\n        int result = 10 / (new Random().nextInt(3));\n        System.out.println(\"Random division result: \" + result);\n    } catch (Exception e) {\n        e.printStackTrace();\n    }",
                "System.out.println(\"Unique identifier: \" + java.util.UUID.randomUUID().toString());",
                "if (" + random.nextInt(100) + " > 50) {\n        System.out.println(\"Condition met: random > 50\");\n    } else {\n        System.out.println(\"Condition not met.\");\n    }"
        };

        for (String line : lines) {
            transformedContent.append(line).append("\n");

            // 严格判断方法定义
            if (isMethodDeclaration(line)) {
                int snippetIndex = random.nextInt(codeSnippets.length);
                String snippet = codeSnippets[snippetIndex];

                // 插入注释和代码片段
                transformedContent.append("    // Auto-generated logic start\n");
                transformedContent.append("    ").append(snippet).append("\n");
                transformedContent.append("    // Auto-generated logic end\n");
            }
        }

        return transformedContent.toString();
    }

    private boolean isMethodDeclaration(String line) {
        // 去除多余空格
        String trimmedLine = line.trim();

        // 排除类和接口声明，包括静态内部类
        if (trimmedLine.matches(".*\\s+class\\s+.*") || trimmedLine.matches(".*\\s+interface\\s+.*")) {
            // 排除静态类
            if (trimmedLine.contains("static")) {
                return false;  // 静态类或接口，排除
            }
        }

        // 使用正则表达式判断方法声明
        // 方法声明：可选的访问修饰符 + 返回类型 + 方法名 + 参数列表 + 方法体的起始符号 {
        String methodPattern = "^(public|protected|private|static|final|synchronized|volatile)?\\s*\\w+\\s+\\w+\\s*\\(.*\\)\\s*\\{";

        // 如果匹配方法的正则表达式，则为方法
        return trimmedLine.matches(methodPattern);
    }

    private void transformXmlDirectory(File xmlDir) throws IOException {
        for (File file : xmlDir.listFiles()) {
            if (file.isDirectory()) {
                transformXmlDirectory(file);
            } else if (file.getName().endsWith(".xml")) {
                transformXmlFile(file);
            }
        }
    }

    private void transformXmlFile(File inputFile) throws IOException {
        String content = new String(Files.readAllBytes(inputFile.toPath()));
        try {
            String transformedContent = insertXmlLogic(content);
            Files.write(inputFile.toPath(), transformedContent.getBytes());
        }catch (Exception e){
            e.printStackTrace();
        }
    }

    public String insertXmlLogic(String content) throws Exception {
        // 生成一个随机值
        String randomValue = UUID.randomUUID().toString().replace("-", "").substring(0, 8);  // 可调整为合适的随机长度

        // 解析 XML
        SAXBuilder saxBuilder = new SAXBuilder();
        Document document = saxBuilder.build(new StringReader(content));
        Element rootElement = document.getRootElement();

        // 随机化属性
        randomizeAttributes(rootElement);

        // 输出结果
        XMLOutputter xmlOutputter = new XMLOutputter(Format.getPrettyFormat());
        StringWriter writer = new StringWriter();
        xmlOutputter.output(document, writer);
        System.out.println(writer);
        return writer.toString();
    }

    private static void randomizeAttributes(Element element) {
        // 获取当前标签的属性列表
        List<org.jdom2.Attribute> attributes = element.getAttributes();

        // 创建副本以避免 parent 冲突
        List<org.jdom2.Attribute> attributeCopies = attributes.stream()
                .map(attr -> new org.jdom2.Attribute(attr.getName(), attr.getValue(), attr.getAttributeType(), attr.getNamespace()))
                .collect(Collectors.toList()); // 使用 Collectors.toList()

        // 随机化属性顺序
        Collections.shuffle(attributeCopies);

        // 清空原始属性并重新添加
        element.getAttributes().clear();
        element.getAttributes().addAll(attributeCopies);

        // 递归处理子元素
        for (Element child : element.getChildren()) {
            randomizeAttributes(child);
        }
    }

    public static class CodeTransformExtension {
        private List<String> targetPackages;
        private List<String> targetXmlPaths;

        public List<String> getTargetPackages() {
            return targetPackages;
        }

        public void setTargetPackages(List<String> targetPackages) {
            this.targetPackages = targetPackages;
        }

        public List<String> getTargetXmlPaths() {
            return targetXmlPaths;
        }

        public void setTargetXmlPaths(List<String> targetXmlPaths) {
            this.targetXmlPaths = targetXmlPaths;
        }
    }
}
