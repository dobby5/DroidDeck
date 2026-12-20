package com.droiddeck.addon.gradle

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.JsModuleKind
import org.jetbrains.kotlin.gradle.dsl.JsSourceMapEmbedMode
import org.jetbrains.kotlin.gradle.dsl.JsSourceMapNamesPolicy
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinJsBinaryMode
import org.jetbrains.kotlin.gradle.targets.js.ir.JsIrBinary
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsExec
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension
import java.io.File

/**
 * Builds a DroidDeck add-on from Kotlin: `src/` and the API library into one ES5 CommonJS module, `scripts/main.js`, with
 * its source map. Tasks: `addonScripts` builds the module, `addonTest` runs `tests/` in Node.js. Gradle's own files go
 * to `.droiddeck/`, which `dlc.py pack` leaves out.
 */
class AddonPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val folder = project.layout.projectDirectory
        val state = folder.dir(".droiddeck")
        val tools = File(TOOLS_DIR)
        project.layout.buildDirectory.set(state.dir("build"))
        project.extensions.extraProperties["kotlin.js.ir.output.granularity"] = "whole-program"
        project.extensions.extraProperties["kotlin.mpp.stability.nowarn"] = "true"
        project.repositories.mavenCentral()
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.plugins.withType(YarnPlugin::class.java) {
            project.extensions.getByType(YarnRootExtension::class.java).lockFileDirectory = state.dir("kotlin-js-store").asFile
        }

        val kmp = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        val js = kmp.js {
            moduleName = "main"
            nodejs { testTask { enabled = false } }
            binaries.executable()
            compilerOptions {
                target.set("es5")
                moduleKind.set(JsModuleKind.MODULE_COMMONJS)
                sourceMap.set(true)
                sourceMapEmbedSources.set(JsSourceMapEmbedMode.SOURCE_MAP_SOURCE_CONTENT_NEVER)
                sourceMapNamesPolicy.set(JsSourceMapNamesPolicy.SOURCE_MAP_NAMES_POLICY_NO)
                optIn.add("kotlin.js.ExperimentalJsExport")
            }
        }
        kmp.sourceSets.named("commonMain") { kotlin.setSrcDirs(emptyList<Any>()); resources.setSrcDirs(emptyList<Any>()) }
        kmp.sourceSets.named("commonTest") { kotlin.setSrcDirs(emptyList<Any>()); resources.setSrcDirs(emptyList<Any>()) }
        kmp.sourceSets.named("jsMain") {
            kotlin.setSrcDirs(listOf(folder.dir("src"), File(tools, "api/src"), state.dir("generated")))
            resources.setSrcDirs(emptyList<Any>())
        }
        kmp.sourceSets.named("jsTest") {
            kotlin.setSrcDirs(listOf(folder.dir("tests"), File(tools, "api/testing")))
            resources.setSrcDirs(emptyList<Any>())
            dependencies { implementation(kotlin("test")) }
        }

        val python = project.providers.gradleProperty("droiddeck.python")
            .orElse(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3")
        val declarations = project.tasks.register("addonDeclarations", Exec::class.java) {
            group = "droiddeck"
            description = "Writes the Kotlin declarations of the manifest, the storage schema, the screens and the default locale."
            inputs.files(project.fileTree(folder) { include("manifest.json", "storage/**", "ui/**", "locales/**") })
                .withPathSensitivity(PathSensitivity.RELATIVE)
            inputs.file(File(tools, "../dlc.py"))
            outputs.dir(state.dir("generated"))
            outputs.dir(state.dir("schemas"))
            commandLine(python.get(), File(tools, "../dlc.py").path, "generate", folder.asFile.path)
        }
        project.tasks.named("compileKotlinJs") { dependsOn(declarations) }
        project.tasks.matching { it.name == "prepareKotlinIdeaImport" }.configureEach { dependsOn(declarations) }

        val production = js.binaries.withType(JsIrBinary::class.java).matching {
            it.compilation.name == KotlinCompilation.MAIN_COMPILATION_NAME && it.mode == KotlinJsBinaryMode.PRODUCTION
        }
        project.tasks.register("addonScripts", AddonScripts::class.java) {
            group = "droiddeck"
            description = "Compiles the add-on into scripts/main.js and its source map."
            production.all {
                val binary = this
                dependsOn(binary.linkTask)
                module.set(binary.mainFile)
            }
            map.set(module.map { project.layout.projectDirectory.file(it.asFile.path + ".map") })
            this.folder.set(folder)
            api.set(File(tools, "api").path)
            scripts.set(folder.dir("scripts"))
        }

        val test = js.compilations.getByName(KotlinCompilation.TEST_COMPILATION_NAME)
        NodeJsExec.create(test, "addonTest") {
            group = "droiddeck"
            description = "Runs the add-on's tests in Node.js, each with a fresh in-memory app."
            sourceMapStackTraces = false
            nodeArgs.add("--enable-source-maps")
            inputFileProperty.set(File(tools, "testing/runner.js"))
            test.binaries.withType(JsIrBinary::class.java).matching { it.mode == KotlinJsBinaryMode.DEVELOPMENT }.all {
                val binary = this
                dependsOn(binary.linkTask)
                val module = binary.mainFile
                argumentProviders.add(CommandLineArgumentProvider { listOf(module.get().asFile.path, folder.file("manifest.json").asFile.path) })
            }
        }
    }
}

/** Copies the compiled module into `scripts/` and points its source map at the add-on's own files. */
abstract class AddonScripts : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val module: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val map: RegularFileProperty

    @get:Internal
    abstract val folder: DirectoryProperty

    @get:Input
    abstract val api: Property<String>

    @get:OutputDirectory
    abstract val scripts: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = scripts.get().asFile
        out.mkdirs()
        out.listFiles()?.filter { it.name != "main.js" && it.name != "main.js.map" }?.forEach { it.deleteRecursively() }
        File(out, "main.js").writeText(Intrinsics.apply(module.get().asFile.readText()))
        val map = map.get().asFile
        if (!map.isFile) {
            File(out, "main.js.map").delete()
            return
        }
        @Suppress("UNCHECKED_CAST")
        val json = JsonSlurper().parse(map) as MutableMap<String, Any?>
        val root = folder.get().asFile.canonicalFile
        val library = File(api.get(), "src").canonicalFile
        json["sources"] = (json["sources"] as List<*>).map { raw ->
            val source = File(map.parentFile, raw.toString()).canonicalFile
            when {
                !source.isFile -> "../lib/kotlin/" + raw.toString().replace('\\', '/').trimStart('.', '/')
                source.startsWith(library) -> "../lib/droiddeck/" + source.relativeTo(library).invariantSeparatorsPath
                source.startsWith(root) -> source.relativeTo(out).invariantSeparatorsPath
                else -> "../lib/" + source.name
            }
        }
        json.remove("sourceRoot")
        File(out, "main.js.map").writeText(JsonOutput.toJson(json))
    }
}

/**
 * Gives standard-library functions that are slow when interpreted a native path through the engine's `__droiddeck`.
 * A function qualifies only when its compiled body matches, so a Kotlin upgrade that changes one leaves it as it was.
 * Each call goes onto the function's first line, which keeps the source map's lines.
 */
internal object Intrinsics {
    private class Rule(val header: Regex, val body: List<String>, val call: (String) -> String)

    private val RULES = listOf(
        Rule(Regex("""function getStringHashCode\((\w+)\) \{"""), listOf("imul(hash, 31)", "charCodeAt(")) { s ->
            "if (typeof $s === 'string') return __droiddeck.stringHash($s);"
        },
        Rule(Regex("""function trim\w*\((\w+)\) \{"""), listOf("// Inline function 'kotlin.text.trim' call", "= isWhitespace(", "charSequenceSubSequence(")) { s ->
            "if (typeof $s === 'string') return __droiddeck.trim($s);"
        },
    )

    fun apply(js: String): String {
        val out = StringBuilder(js.length + 256)
        var from = 0
        val inserts = RULES.flatMap { rule -> rule.header.findAll(js).mapNotNull { m -> insertion(js, m, rule) }.toList() }.sortedBy { it.first }
        for ((at, text) in inserts) {
            out.append(js, from, at).append(' ').append(text)
            from = at
        }
        return out.append(js, from, js.length).toString()
    }

    private fun insertion(js: String, m: MatchResult, rule: Rule): Pair<Int, String>? {
        val lineStart = js.lastIndexOf('\n', m.range.first) + 1
        val indent = js.substring(lineStart, m.range.first)
        if (indent.isNotBlank() || !js.startsWith("\n", m.range.last + 1)) return null
        val end = js.indexOf("\n$indent}\n", m.range.last)
        if (end < 0) return null
        val body = js.substring(m.range.last + 1, end)
        if (rule.body.any { it !in body }) return null
        return m.range.last + 1 to rule.call(m.groupValues[1])
    }
}
