package com.ardia.android

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.w3c.dom.Element

internal object OrloResourceCatalog {
    private val sourceDirectory = File("src/main/res")
    private val ids by lazy { R.string::class.java.fields.associate { it.getInt(null) to it.name } }
    private val escaped = Regex("""\\(['"\\])""")
    private val english by lazy { strings("values") }

    fun strings(directory: String): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val catalog = factory.newDocumentBuilder()
            .parse(File(sourceDirectory, "$directory/orlo_strings.xml"))
            .documentElement.childNodes
        return buildMap {
            for (index in 0 until catalog.length) {
                val element = catalog.item(index) as? Element ?: continue
                val name = element.getAttribute("name")
                when (element.tagName) {
                    "string" -> put(name, decode(element.textContent))
                    "plurals" -> {
                        val forms = element.getElementsByTagName("item")
                        for (form in 0 until forms.length) {
                            val item = forms.item(form) as Element
                            put("$name:${item.getAttribute("quantity")}", decode(item.textContent))
                        }
                    }
                }
            }
        }
    }

    private fun decode(text: String): String =
        escaped.replace(text.removeSurrounding('"'.toString())) { it.groupValues[1] }

    fun english(id: Int, arguments: Array<out Any?>): String {
        val template = english.getValue(ids.getValue(id))
        return if (arguments.isEmpty()) template else String.format(Locale.ROOT, template, *arguments)
    }
}

class OrloResourceCatalogTest {
    private val placeholder = Regex("""%[0-9]+\$[ds]""")

    @Test
    fun catalogsCoverTheSameKeysAndKeepFormattingArguments() {
        val default = OrloResourceCatalog.strings("values")
        assertFalse(default.isEmpty())
        fun args(value: String) = placeholder.findAll(value).map { it.value }.sorted().toList()
        for (locale in listOf("values-it", "values-fr")) {
            val translated = OrloResourceCatalog.strings(locale)
            assertEquals(default.keys, translated.keys - "save_to_orlo")
            for ((key, text) in default) {
                val inLocale = translated.getValue(key)
                assertFalse("$locale/$key is blank", inLocale.isBlank())
                assertEquals("$locale/$key", args(text), args(inLocale))
            }
        }
    }

    @Test
    fun qrComparisonPreservesEveryDigit() {
        val key = R.string.orlo_check_that_matches_on_your_mac_531c88
        val code = "00123456"
        assertEquals(
            "Check that 00123456 matches on your Mac.",
            OrloResourceCatalog.english(key, arrayOf(code)),
        )
    }
}
