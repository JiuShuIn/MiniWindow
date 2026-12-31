package com.jiushuin.miniwindow

import com.jiushuin.miniwindow.host.runtime.HostStrings
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class LocalizationTest {
    private val formatRegex = Regex("""%(?:\d+\$)?[sdf]""")
    private val cjkRegex = Regex("""[\u4e00-\u9fff]""")

    private fun readStrings(file: File): Map<String, String> {
        assertTrue("Missing strings file: ${file.path}", file.isFile)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            val name = element.getAttribute("name")
            map[name] = element.textContent
        }
        return map
    }

    private fun assertMatchingResources(enFile: File, zhFile: File, label: String) {
        val en = readStrings(enFile)
        val zh = readStrings(zhFile)
        assertEquals("$label missing in zh-rCN: ${en.keys - zh.keys}", emptySet<String>(), en.keys - zh.keys)
        assertEquals("$label extra in zh-rCN: ${zh.keys - en.keys}", emptySet<String>(), zh.keys - en.keys)
        for ((key, enValue) in en) {
            val zhValue = zh.getValue(key)
            val enArgs = formatRegex.findAll(enValue).map { it.value }.sorted().toList()
            val zhArgs = formatRegex.findAll(zhValue).map { it.value }.sorted().toList()
            assertEquals("$label format placeholders mismatch for '$key'", enArgs, zhArgs)
        }
    }

    @Test
    fun appStringsMatchBetweenEnAndZhCn() {
        assertMatchingResources(
            File("src/main/res/values/strings.xml"),
            File("src/main/res/values-zh-rCN/strings.xml"),
            "app",
        )
    }

    @Test
    fun blurComposeStringsMatchBetweenEnAndZhCn() {
        assertMatchingResources(
            File("../blur-compose/src/main/res/values/strings.xml"),
            File("../blur-compose/src/main/res/values-zh-rCN/strings.xml"),
            "blur-compose",
        )
    }

    @Test
    fun hostStringsRespectOverrideAndLocaleFallback() {
        assertTrue(HostStrings.resolveChinese("", "zh"))
        assertFalse(HostStrings.resolveChinese("", "en"))
        assertFalse(HostStrings.resolveChinese("", null))
        assertTrue(HostStrings.resolveChinese("zh", "en"))
        assertTrue(HostStrings.resolveChinese("zh-CN", "en"))
        assertFalse(HostStrings.resolveChinese("en", "zh"))
        assertFalse(HostStrings.resolveChinese("en-US", "zh"))
    }

    @Test
    fun noHardcodedCjkStringsOutsideHostStrings() {
        val roots = listOf(File("src/main/java"), File("../blur-compose/src/main/java"))
        val stringLiteral = Regex(""""(?:\\.|[^"\\])*"""")
        val offenders = mutableListOf<String>()
        for (root in roots) {
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
                val isAndroidHostServices = file.name == "AndroidHostServices.kt"
                var inHostStrings = false
                file.readLines().forEachIndexed { idx, line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                    if (isAndroidHostServices && trimmed.startsWith("internal object HostStrings")) {
                        inHostStrings = true
                    }
                    if (inHostStrings) return@forEachIndexed
                    // Allow explicit native language display names only in XML resources.
                    val hasCjkLiteral = stringLiteral.findAll(line).any { cjkRegex.containsMatchIn(it.value) }
                    if (hasCjkLiteral) {
                        offenders += "${file.path}:${idx + 1}: $trimmed"
                    }
                }
            }
        }
        assertTrue("Hardcoded CJK string literals found:\n${offenders.joinToString("\n")}", offenders.isEmpty())
    }
}
