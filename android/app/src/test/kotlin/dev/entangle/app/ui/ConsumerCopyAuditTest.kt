package dev.entangle.app.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ConsumerCopyAuditTest {
    @Test
    fun consumerStringsAndComposeLiteralsAvoidInternalJargon() {
        val bannedTerms =
            listOf(
                "knowledge graph",
                "semantic indexing",
                "semantic search",
                "semantic retrieval",
                "retrieval mode",
                "vector similarity",
                "embedding model",
                "local knowledge engine",
                "fp32 exact",
                "hybrid binary",
                "gguf model",
                "unique id",
                "evidence only",
                "research trail",
                "indexed books",
            )
        val hits = mutableListOf<String>()

        val stringsXml = File("src/main/res/values/strings.xml")
        assertTrue("strings.xml should exist", stringsXml.isFile)
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.isNamespaceAware = false
        val document = factory.newDocumentBuilder().parse(stringsXml).documentElement
        val resources = mutableListOf<Element>()

        fun collect(element: Element) {
            if (element.tagName in setOf("string", "item")) resources += element
            var child = element.firstChild
            while (child != null) {
                if (child is Element) collect(child)
                child = child.nextSibling
            }
        }
        collect(document)
        resources.forEach { resource ->
            val value = resource.textContent.lowercase()
            bannedTerms.filter(value::contains).forEach { term ->
                hits += "strings.xml contains '$term': ${resource.textContent.take(160)}"
            }
        }

        val sourceRoot = File("src/main/kotlin/dev/entangle/app")
        sourceRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val source = file.readText()
            kotlinStringLiterals(source).forEach { (offset, value) ->
                val literal = value.lowercase()
                if (literal !in setOf("\"collections\"")) {
                    bannedTerms.filter(literal::contains).forEach { term ->
                        val line = source.take(offset).count { it == '\n' } + 1
                        hits += "${file.relativeTo(sourceRoot)}:$line contains '$term': ${value.take(160)}"
                    }
                }
            }
        }

        assertTrue(hits.joinToString("\n"), hits.isEmpty())
    }

    private fun kotlinStringLiterals(source: String): List<Pair<Int, String>> {
        val literals = mutableListOf<Pair<Int, String>>()
        var index = 0
        while (index < source.length) {
            if (source.startsWith("\"\"\"", index)) {
                val start = index
                val end = source.indexOf("\"\"\"", start + 3)
                if (end < 0) break
                literals += start to source.substring(start, end + 3)
                index = end + 3
                continue
            }
            if (source[index] != '"') {
                index += 1
                continue
            }
            val start = index
            index += 1
            while (index < source.length) {
                when {
                    source[index] == '\\' -> index += 2
                    source[index] == '"' -> {
                        literals += start to source.substring(start, index + 1)
                        index += 1
                        break
                    }
                    else -> index += 1
                }
            }
        }
        return literals
    }
}
