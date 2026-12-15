package rag.platform.jvm

import rag.platform.Log
import rag.platform.Platform
import rag.platform.Plugins
import rag.platform.UnicodeText
import java.text.Normalizer
import java.util.ServiceLoader
import kotlin.reflect.KClass

/** The JVM's [Platform], also Android's: every service here works on both. */
object JvmPlatform : Platform {
    override val files = JvmFileSystem
    override val unicode = JvmUnicodeText
    override val log = JvmLog
    override val plugins = JvmPlugins

    override fun setting(name: String): String? = System.getProperty(name)
}

/** `java.text.Normalizer`. */
object JvmUnicodeText : UnicodeText {
    override fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)
    override fun nfkc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
}

/** Standard error. */
object JvmLog : Log {
    override fun warn(line: String) = System.err.println(line)
}

/** `ServiceLoader`: implementations registered in `META-INF/services`. */
object JvmPlugins : Plugins {
    override fun <T : Any> installed(type: KClass<T>): List<T> = ServiceLoader.load(type.java).toList()
}
