package app.pelletofen.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android compiles regular expressions with ICU, the JVM (and therefore Robolectric) with
 * java.util.regex. ICU rejects an unescaped `}` (and `{` outside a quantifier) that the JVM
 * accepts, which crashed the app on devices while all JVM tests were green. Since ICU is not
 * available here, this test checks every regex literal in the main sources of all modules.
 */
class RegexPortabilityTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    @Test fun allRegexLiteralsEscapeBraces() {
        val literals = root.listFiles()!!
            .map { File(it, "src/main") }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walk().filter { it.extension == "kt" }.toList() }
            .flatMap { file -> regexLiterals(file.readText()).map { file.relativeTo(root).path to it } }
        assertTrue("regex literals found: ${literals.size}", literals.size >= 8)
        val problems = literals.mapNotNull { (path, regex) -> braceProblem(regex)?.let { "$path: $regex -> $it" } }
        assertEquals(emptyList<String>(), problems)
    }

    @Test fun checkerFindsTheDeviceCrash() {
        // the pattern from RegisterDef.unit that crashed on the device
        assertTrue(braceProblem("\\{[^}]*}") != null)
        assertTrue(braceProblem("\\{[^\\}]*}") != null)
        assertEquals(null, braceProblem("\\{[^\\}]*\\}"))
        assertEquals(null, braceProblem("[A-Za-z]{2,}"))
        assertEquals(null, braceProblem("[0-9a-f]{8}-x{1,3}"))
        assertEquals(null, braceProblem("\\p{L}+"))
        assertTrue(braceProblem("[^,\\s}]+") != null)
        assertTrue(braceProblem("a{b}") != null)
    }

    @Test fun extractsKotlinLiterals() {
        val source = "val a = Regex(\"\\\\{x\\\\}\")\nval b = Regex(\"\"\"\\d{2}\"\"\")\nval c = \"a}\".toRegex()\nval d = Pattern.compile(\"q\")"
        assertEquals(listOf("\\{x\\}", "\\d{2}", "a}", "q"), regexLiterals(source))
    }

    companion object {
        private val CALL = Regex("""(?:Regex|Pattern\.compile)\(\s*("{3}|")""")
        private val TO_REGEX = Regex(""""([^"\\\n]*+(?:\\.[^"\\\n]*+)*+)"\s*\.toRegex\(""")
        private val QUANTIFIER = Regex("""\{\d+(,\d*)?\}""")

        /** String literals passed to Regex(…), Pattern.compile(…) or "…".toRegex(), with Kotlin escapes resolved. */
        fun regexLiterals(source: String): List<String> {
            val found = mutableListOf<Pair<Int, String>>()
            CALL.findAll(source).forEach { m ->
                val start = m.range.last + 1
                val raw = m.groupValues[1] == "\"\"\""
                found += m.range.first to if (raw) source.substring(start, source.indexOf("\"\"\"", start)) else unescape(source, start)
            }
            TO_REGEX.findAll(source).forEach { m -> found += m.range.first to unescape(m.groupValues[1] + "\"", 0) }
            return found.sortedBy { it.first }.map { it.second }
        }

        private fun unescape(s: String, start: Int): String {
            val out = StringBuilder()
            var i = start
            while (s[i] != '"') {
                if (s[i] == '\\') {
                    i++
                    out.append(
                        when (s[i]) {
                            'n' -> '\n'
                            't' -> '\t'
                            else -> s[i]
                        },
                    )
                } else {
                    out.append(s[i])
                }
                i++
            }
            return out.toString()
        }

        /** Returns a description of the first brace ICU would reject, or null. */
        fun braceProblem(regex: String): String? {
            var i = 0
            var inClass = false
            while (i < regex.length) {
                val c = regex[i]
                when {
                    c == '\\' -> {
                        val next = regex.getOrNull(i + 1)
                        i += if ((next == 'p' || next == 'P') && regex.getOrNull(i + 2) == '{') regex.indexOf('}', i) - i + 1 else 2
                        continue
                    }
                    inClass && c == ']' -> inClass = false
                    !inClass && c == '[' -> {
                        inClass = true
                        if (regex.getOrNull(i + 1) == '^') i++
                        if (regex.getOrNull(i + 1) == ']') i++
                    }
                    // ICU may treat braces in a class specially, so they must be escaped there as well
                    inClass && (c == '{' || c == '}') -> return "unescaped '$c' in a class at $i (ICU)"
                    c == '{' -> {
                        val quantifier = QUANTIFIER.matchAt(regex, i) ?: return "unescaped '{' at $i (ICU)"
                        i = quantifier.range.last
                    }
                    c == '}' -> return "unescaped '}' at $i (ICU)"
                }
                i++
            }
            return null
        }
    }
}
