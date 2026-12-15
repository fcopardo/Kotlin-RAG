package rag.platform

/**
 * The services core takes from the platform it runs on (SPEC §23): everything else in core is plain Kotlin.
 * The JVM's is `rag.platform.jvm.JvmPlatform`; core uses it through `rag.platform.defaultPlatform`.
 */
interface Platform {
    val files: FileSystem
    val unicode: UnicodeText
    val log: Log
    val plugins: Plugins

    /** A setting the app was started with, or null: on the JVM a system property (`-Dname=value`). */
    fun setting(name: String): String?
}

/** Unicode normalization, which needs tables too large to carry in plain Kotlin. */
interface UnicodeText {
    /** [text] in Normalization Form C (canonical composition). */
    fun nfc(text: String): String

    /** [text] in Normalization Form KC (compatibility composition). */
    fun nfkc(text: String): String
}

/** Where warnings go: standard error on the JVM, the console on the web. */
interface Log {
    /** Writes [line] as one line. */
    fun warn(line: String)
}

/**
 * Implementations of an interface that the platform provides: on the JVM, those registered in
 * `META-INF/services` (as `BookSource`s and `SqlDriver`s are); elsewhere, a list the app registers.
 */
interface Plugins {
    /** The installed implementations of [type], in a stable order (on the JVM, the `ServiceLoader` order). */
    fun <T : Any> installed(type: kotlin.reflect.KClass<T>): List<T>
}
