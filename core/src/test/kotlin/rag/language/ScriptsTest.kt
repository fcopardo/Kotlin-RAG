package rag.language

import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [Scripts] (Phase 15 part 4b-scripts): the JDK's `Character.UnicodeScript` for every BMP letter, in plain Kotlin. */
@Timeout(20)
class ScriptsTest {

    /** The JDK's answer, mapped by name; scripts the detector doesn't name are OTHER. */
    private fun jdk(c: Char): Script {
        val name = Character.UnicodeScript.of(c.code).name
        return Script.entries.firstOrNull { it.name == name } ?: Script.OTHER
    }

    @Test
    fun `every letter of the BMP agrees with the JDK`() {
        val wrong = (0..0xFFFF).map { it.toChar() }
            .filter { !it.isSurrogate() && Character.isLetter(it) && Scripts.of(it) != jdk(it) }
        assertTrue(wrong.isEmpty(), "${wrong.size} letters differ, e.g. " +
            wrong.take(12).joinToString { "U+%04X %s (JDK %s)".format(it.code, Scripts.of(it), jdk(it)) })
    }

    @Test
    fun `a few by hand`() {
        assertEquals(Script.LATIN, Scripts.of('a'))
        assertEquals(Script.LATIN, Scripts.of('ñ'))
        assertEquals(Script.CYRILLIC, Scripts.of('ж'))
        assertEquals(Script.GREEK, Scripts.of('λ'))
        assertEquals(Script.HAN, Scripts.of('漢'))
        assertEquals(Script.HIRAGANA, Scripts.of('あ'))
        assertEquals(Script.KATAKANA, Scripts.of('カ'))
        assertEquals(Script.HANGUL, Scripts.of('한'))
        assertEquals(Script.ARABIC, Scripts.of('ع'))
        assertEquals(Script.HEBREW, Scripts.of('ש'))
        assertEquals(Script.DEVANAGARI, Scripts.of('क'))
        assertEquals(Script.THAI, Scripts.of('ก'))
        assertEquals(Script.OTHER, Scripts.of('ა')) // Georgian
        assertEquals(Script.OTHER, Scripts.of('1'))
        assertEquals(Script.OTHER, Scripts.of(' '))
    }
}
