plugins {
    id("java")
    id("maven-publish")
}

// AGP 8 / 9 宿主均要求 JDK 17 起；本插件以 JDK 17 字节码发布
java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

// 编译基线：AGP 8.0（Instrumentation API 自此稳定）；运行时兼容 AGP 8.x / 9.x
val agpVersion = "8.0.2"

val sourcesJar by tasks.registering(Jar::class) {
    from(sourceSets["main"].allJava)
    archiveClassifier.set("sources")
}

val javadocJar by tasks.registering(Jar::class) {
    from(tasks.javadoc)
    archiveClassifier.set("javadoc")
}

repositories {
    mavenCentral()
    google()
}

dependencies {
    // gradleApi / AGP / ASM 全部 compileOnly：运行时由宿主工程（Gradle + 宿主 AGP）提供，
    // 避免插件把旧版 AGP 带上宿主 buildscript classpath
    compileOnly(gradleApi())
    compileOnly("com.android.tools.build:gradle-api:$agpVersion")
    compileOnly("org.ow2.asm:asm:9.5")

}

publishing {
    repositories {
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
    publications {
        create<MavenPublication>("mavenJava") {
            groupId = "com.hz.model.annotation"
            version = "1.0.5"
            artifactId = "plugin"
            from(components["java"])
        }
    }
}