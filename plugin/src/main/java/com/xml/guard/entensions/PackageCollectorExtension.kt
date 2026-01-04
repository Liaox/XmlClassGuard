package com.xml.guard.entensions

// 配置扩展
open class PackageCollectorExtension {
    var enabled: Boolean = true
    var outputFile: String? = null
    var excludedPackages: List<String> = listOf()
    var includedPackages: List<String> = listOf()
}