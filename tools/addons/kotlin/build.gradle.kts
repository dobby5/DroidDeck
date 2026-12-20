// The Gradle plugin com.droiddeck.addon. Every add-on's build.gradle.kts applies it; it compiles the add-on's Kotlin
// with the compiler version the app builds with, so add-ons and the app never drift apart.
plugins {
    `kotlin-dsl`
}

val kotlinVersion: String = Regex("""org\.jetbrains\.kotlin:kotlin-gradle-plugin:([0-9][^'"]*)""")
    .find(rootDir.resolve("../../../build.gradle").readText())?.groupValues?.get(1)
    ?: error("the root build.gradle names no kotlin-gradle-plugin version")

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
}

val tools = layout.buildDirectory.dir("generated/tools")
val toolsLocation = tasks.register("toolsLocation") {
    val folder = projectDir.invariantSeparatorsPath
    val version = kotlinVersion
    inputs.property("folder", folder)
    inputs.property("version", version)
    outputs.dir(tools)
    doLast {
        val file = tools.get().file("com/droiddeck/addon/gradle/Tools.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            "package com.droiddeck.addon.gradle\n\n" +
                "internal const val TOOLS_DIR = \"$folder\"\n" +
                "internal const val KOTLIN_VERSION = \"$version\"\n",
        )
    }
}
kotlin.sourceSets.named("main") { kotlin.srcDir(toolsLocation) }

gradlePlugin {
    plugins {
        create("addon") {
            id = "com.droiddeck.addon"
            implementationClass = "com.droiddeck.addon.gradle.AddonPlugin"
        }
    }
}
