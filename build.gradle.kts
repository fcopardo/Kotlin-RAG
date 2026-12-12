plugins {
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
    id("com.android.library") version "9.4.1" apply false
}

// Android modules configure themselves (AGP has Kotlin built in); everything else is plain JVM.
val androidModules = setOf("android", "pdf-pdfbox-android")
/**
 * Apps read the library with their own Kotlin compiler, which reads metadata up to one version
 * newer than itself. AGP 9's built-in Kotlin is 2.2, so the library targets 2.2 (language, API and
 * stdlib) while building with Kotlin 2.4 (docs/ANDROID.md).
 */
fun org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension.consumerKotlinCompatibility() {
    coreLibrariesVersion = "2.2.21"
    (this as org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension).compilerOptions {
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2)
    }
}

// Modules apps never depend on: not published.
val unpublished = setOf("cli", "integration-tests", "query-rewrite")

allprojects {
    group = "rag"
    version = "0.1.0"
}

configure(subprojects.filter { it.name !in androidModules }) {
    apply(plugin = "org.jetbrains.kotlin.jvm")

    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
        // Build and test with JDK 21 (an installed one, or downloaded by the Foojay resolver). The
        // output runs on any Java 21+. A native JDK also matters for native libraries (SQLite drivers).
        jvmToolchain(21)
        consumerKotlinCompatibility()
    }

    dependencies {
        "testImplementation"(kotlin("test"))
        "testImplementation"(platform("org.junit:junit-bom:5.14.4"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        // Env vars aren't task inputs by default: without this, toggling RAG_OLLAMA reuses a stale result.
        listOf("RAG_OLLAMA", "RAG_OLLAMA_URL", "RAG_BOOK_PDF", "RAG_KOTLIN_PDF", "RAG_CTCI_PDF", "RAG_SUMMARY_MODEL", "RAG_ONNX_MODEL_DIR", "RAG_ONNX_NOMIC_DIR", "RAG_SCALE", "RAG_SCALE_PARAGRAPHS", "RAG_SCALE_DIR", "RAG_BOOK_ES_PDF", "RAG_EVAL_MODEL", "RAG_EVAL_DIM", "RAG_REWRITE_MODEL", "RAG_DUMP_CANDIDATES").forEach { name ->
            inputs.property(name, providers.environmentVariable(name).orElse(""))
        }
    }
}

// Libraries publish as rag:<module>:<version> (`./gradlew publishToMavenLocal`), so apps depend on
// them like any Maven artifact (docs/ANDROID.md). Test fixtures stay out of the published variants.
configure(subprojects.filter { it.name !in androidModules && it.name !in unpublished }) {
    apply(plugin = "maven-publish")
    extensions.configure<JavaPluginExtension> { withSourcesJar() }
    afterEvaluate {
        val java = components["java"] as AdhocComponentWithVariants
        listOf("testFixturesApiElements", "testFixturesRuntimeElements").forEach { name ->
            configurations.findByName(name)?.let { java.withVariantsFromConfiguration(it) { skip() } }
        }
        extensions.configure<PublishingExtension> {
            publications.create<MavenPublication>("maven") { from(java) }
        }
    }
}

/**
 * Fails if git tracks model weights, tokenizer files, anything under a `models/` folder or the local
 * `.qwen-runs/` folder (test books, phone models). Users download models from their source, so the
 * repository never redistributes them (SPEC §19.4). Runs with every module's `check`.
 */
val checkRepositoryFiles by tasks.registering {
    group = "verification"
    description = "Fails if git tracks model files or local run data (SPEC §19.4)."
    val tracked = providers.exec { commandLine("git", "ls-files"); isIgnoreExitValue = true }.standardOutput.asText
    doLast {
        val forbidden = Regex("""(^|/)models/|(^|/)\.qwen-runs/|\.(onnx|ort|gguf|safetensors)$|(^|/)tokenizer\.(model|json)$""", RegexOption.IGNORE_CASE)
        val found = tracked.get().lines().filter { it.isNotBlank() && forbidden.containsMatchIn(it) }
        if (found.isNotEmpty()) throw GradleException(
            "These files must not be in the repository (SPEC §19.4); untrack them with `git rm --cached`:\n" + found.joinToString("\n"),
        )
    }
}

/**
 * Fails if a `core` file outside `rag/platform/jvm`, or any `:platform` file, uses Java (SPEC §23): `java.*`/`javax.*` names, `java.lang` classes
 * called by name (`System.`, `Character.`, `Math.`, `Long.bitCount`…), `Charsets`, `"…".format`, `javaClass` and
 * `::class.java`. Files in `core/java-allowlist.txt` are exempt until moved; a listed file with no Java left fails
 * too, so the list only shrinks. Runs with `core`'s `check`.
 */
val checkCoreJava by tasks.registering {
    group = "verification"
    description = "Fails if core uses Java outside rag.platform.jvm, or :platform uses any (SPEC §23)."
    val sources = layout.projectDirectory.dir("core/src/main/kotlin")
    val platformSources = layout.projectDirectory.dir("platform/src/main/kotlin")
    inputs.dir(platformSources)
    val allowList = layout.projectDirectory.file("core/java-allowlist.txt")
    inputs.dir(sources)
    inputs.file(allowList)
    doLast {
        val java = Regex(
            // A class name only when bare: `Clock.System.now()` is Kotlin's, not java.lang.System.
            """(?<![\w.])javax?\.[a-z]|(?<![\w.])(System|Character|Math|Charsets|Thread|Runtime|Objects|Arrays|Collections)\.|""" +
                """(?<![\w.])(Long|Integer|Short|Byte|Double|Float)\.[a-z]|"[^"\n]*"\.format\(|\.javaClass\b|::class\.java\b""",
        )
        // Comments may name the Java class a Kotlin one replaces; only code counts.
        val comment = Regex("""^\s*(//|/\*|\*).*$""", RegexOption.MULTILINE)
        fun code(text: String) = text.replace(comment, "")
        val root = sources.asFile
        val allowed = allowList.asFile.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        fun usingJava(dir: File) = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(dir).invariantSeparatorsPath }
            .filter { path -> java.containsMatchIn(code(dir.resolve(path).readText())) }
            .toSet()
        val using = usingJava(root).filterNot { it.startsWith("rag/platform/jvm/") }.toSet()
        val problems = (using - allowed).map { "uses Java outside rag/platform/jvm: $it" } +
            (allowed - using).map { "no Java left, remove it from core/java-allowlist.txt: $it" } +
            usingJava(platformSources.asFile).map { "uses Java in :platform (its interfaces must be plain Kotlin): $it" }
        if (problems.isNotEmpty()) throw GradleException(problems.sorted().joinToString("\n"))
    }
}

subprojects {
    tasks.matching { it.name == "check" }.configureEach { dependsOn(rootProject.tasks.named("checkRepositoryFiles")) }
}

project(":core") {
    tasks.matching { it.name == "check" }.configureEach { dependsOn(rootProject.tasks.named("checkCoreJava")) }
}
