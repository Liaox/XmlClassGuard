plugins {
    id("java")
    id("maven-publish")
}

// AGP 9 / Gradle 9 要求 JDK 17 起；本插件以 JDK 17 字节码发布
java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

// 编译基线：AGP 8.6（AndroidSourceDirectorySet.getDirectories() 自 8.6 起提供；
// 运行时 8.0~8.5 宿主不会调用该接口，见 AGP.isAtLeast 分支）
val agpVersion = "8.6.1"

val sourcesJar by tasks.registering(Jar::class) {
    from(sourceSets["main"].allJava)
    archiveClassifier.set("sources")
}

val javadocJar by tasks.registering(Jar::class) {
    from(tasks.javadoc)
    archiveClassifier.set("javadoc")
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.10.1"))
    testImplementation("org.junit.jupiter:junit-jupiter")

    // gradleApi / AGP / aapt2-proto 全部 compileOnly：
    // 插件不携带这些依赖，运行时由宿主工程（Gradle + 宿主 AGP 8.x / 9.x）提供
    compileOnly(gradleApi())
    compileOnly("com.android.tools.build:gradle:$agpVersion")
    compileOnly("com.android.tools.build:aapt2-proto:$agpVersion-11315950")
    // com.android.Version 常量类所在（AGP 的传递依赖，compileOnly 不会传递，需显式声明）
    compileOnly("com.android.tools:common:30.0.2")

    // 对齐 AGP 9.0.1 绑定的 bundletool 版本，消除宿主 classpath 上的版本漂移
    implementation("com.android.tools.build:bundletool:1.18.3")
    implementation("com.google.guava:guava:32.1.3-jre")
    implementation("io.grpc:grpc-protobuf:1.59.1")
    implementation("commons-codec:commons-codec:1.16.0")
    implementation("commons-io:commons-io:2.15.1")
    implementation("org.dom4j:dom4j:2.1.4")
    implementation("com.google.auto.value:auto-value:1.5.4")
    annotationProcessor("com.google.auto.value:auto-value:1.5.4")
}

publishing {
    repositories {
        repositories {
            // 本地目录仓库（settings.gradle 已将其配置为构建仓库，便于不依赖私服联调）
//            maven {
//                name = "LocalDir"
//                url = uri("../localmaven")
//            }
            maven {
                isAllowInsecureProtocol = true
//            url = uri("../localmaven")
                url = uri("http://52.74.70.123:7777/repository/maven-releases/")
//            allowInsecureProtocol = true
                if (url.toString().startsWith("http")) {
                    credentials {
                        username = "admin"
                        password = "admin123"
                    }
                }
            }
        }
    }
    publications {
        create<MavenPublication>("mavenJava") {
            groupId = "com.overseas.reschiper"
            version = "0.1.5-2"
            artifactId = "plugin"
            from(components["java"])
        }
    }
}
