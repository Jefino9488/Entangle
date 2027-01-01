package dev.entangle.app.features.discover.plugins

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor

/**
 * Stateful Jsoup-backed HTML DOM session exposed synchronously to QuickJS as a
 * Cheerio-compatible bridge. Instances live only for a single plugin call.
 */
internal class CheerioJsoupSession {
    private val docs = HashMap<Int, Document>()
    private val elements = HashMap<Int, Element>()
    private val elementIds = java.util.IdentityHashMap<Element, Int>()
    private var nextDocId = 1
    private var nextElemId = 1

    fun parse(html: String): Pair<Int, Int> {
        val doc = Jsoup.parse(html)
        val docId = nextDocId++
        docs[docId] = doc
        val rootId = register(doc)
        return docId to rootId
    }

    private fun register(element: Element): Int =
        elementIds[element] ?: run {
            val id = nextElemId++
            elements[id] = element
            elementIds[element] = id
            id
        }

    fun select(
        docId: Int,
        contextIds: List<Int>?,
        selector: String,
    ): List<Int> {
        val normalized = normalizeSelector(selector)
        val roots: List<Element> =
            if (!contextIds.isNullOrEmpty()) {
                contextIds.mapNotNull { elements[it] }
            } else {
                listOfNotNull(docs[docId])
            }
        val seen = LinkedHashSet<Int>()
        for (root in roots) {
            val found = runCatching { root.select(normalized) }.getOrNull() ?: continue
            for (el in found) {
                seen += register(el)
            }
        }
        return seen.toList()
    }

    fun filter(
        ids: List<Int>,
        selector: String,
    ): List<Int> {
        val normalized = normalizeSelector(selector)
        return ids.filter { id ->
            val el = elements[id] ?: return@filter false
            runCatching { el.`is`(normalized) }.getOrDefault(false)
        }
    }

    fun not(
        ids: List<Int>,
        selector: String,
    ): List<Int> {
        val normalized = normalizeSelector(selector)
        return ids.filter { id ->
            val el = elements[id] ?: return@filter false
            !runCatching { el.`is`(normalized) }.getOrDefault(false)
        }
    }

    fun isMatch(
        ids: List<Int>,
        selector: String,
    ): Boolean {
        val normalized = normalizeSelector(selector)
        return ids.any { id ->
            val el = elements[id] ?: return@any false
            runCatching { el.`is`(normalized) }.getOrDefault(false)
        }
    }

    fun find(
        ids: List<Int>,
        selector: String,
    ): List<Int> {
        val normalized = normalizeSelector(selector)
        val seen = LinkedHashSet<Int>()
        for (id in ids) {
            val el = elements[id] ?: continue
            val found = runCatching { el.select(normalized) }.getOrNull() ?: continue
            for (child in found) {
                seen += register(child)
            }
        }
        return seen.toList()
    }

    fun parent(
        ids: List<Int>,
        selector: String?,
    ): List<Int> {
        val normalized = selector?.takeIf { it.isNotBlank() }?.let(::normalizeSelector)
        val seen = LinkedHashSet<Int>()
        for (id in ids) {
            val p = elements[id]?.parent() ?: continue
            if (p is Document) continue
            if (normalized == null || runCatching { p.`is`(normalized) }.getOrDefault(false)) {
                seen += register(p)
            }
        }
        return seen.toList()
    }

    fun parents(
        ids: List<Int>,
        selector: String?,
    ): List<Int> {
        val normalized = selector?.takeIf { it.isNotBlank() }?.let(::normalizeSelector)
        val seen = LinkedHashSet<Int>()
        for (id in ids) {
            var cur = elements[id]?.parent()
            while (cur != null && cur !is Document) {
                if (normalized == null || runCatching { cur.`is`(normalized) }.getOrDefault(false)) {
                    seen += register(cur)
                }
                cur = cur.parent()
            }
        }
        return seen.toList()
    }

    fun closest(
        ids: List<Int>,
        selector: String,
    ): List<Int> {
        val normalized = normalizeSelector(selector)
        val seen = LinkedHashSet<Int>()
        for (id in ids) {
            var cur: Element? = elements[id]
            while (cur != null && cur !is Document) {
                if (runCatching { cur.`is`(normalized) }.getOrDefault(false)) {
                    seen += register(cur)
                    break
                }
                cur = cur.parent()
            }
        }
        return seen.toList()
    }

    fun children(
        ids: List<Int>,
        selector: String?,
    ): List<Int> {
        val normalized = selector?.takeIf { it.isNotBlank() }?.let(::normalizeSelector)
        val seen = LinkedHashSet<Int>()
        for (id in ids) {
            val el = elements[id] ?: continue
            for (child in el.children()) {
                if (normalized == null || runCatching { child.`is`(normalized) }.getOrDefault(false)) {
                    seen += register(child)
                }
            }
        }
        return seen.toList()
    }

    fun next(
        ids: List<Int>,
        selector: String?,
    ): List<Int> {
        val normalized = selector?.takeIf { it.isNotBlank() }?.let(::normalizeSelector)
        val seen = LinkedHashSet<Int>()
        for (id in ids) {
            val nxt = elements[id]?.nextElementSibling() ?: continue
            if (normalized == null || runCatching { nxt.`is`(normalized) }.getOrDefault(false)) {
                seen += register(nxt)
            }
        }
        return seen.toList()
    }

    fun prev(
        ids: List<Int>,
        selector: String?,
    ): List<Int> {
        val normalized = selector?.takeIf { it.isNotBlank() }?.let(::normalizeSelector)
        val seen = LinkedHashSet<Int>()
        for (id in ids) {
            val prv = elements[id]?.previousElementSibling() ?: continue
            if (normalized == null || runCatching { prv.`is`(normalized) }.getOrDefault(false)) {
                seen += register(prv)
            }
        }
        return seen.toList()
    }

    fun siblings(
        ids: List<Int>,
        selector: String?,
    ): List<Int> {
        val normalized = selector?.takeIf { it.isNotBlank() }?.let(::normalizeSelector)
        val seen = LinkedHashSet<Int>()
        for (id in ids) {
            val el = elements[id] ?: continue
            for (sib in el.siblingElements()) {
                if (normalized == null || runCatching { sib.`is`(normalized) }.getOrDefault(false)) {
                    seen += register(sib)
                }
            }
        }
        return seen.toList()
    }

    fun text(ids: List<Int>): String = ids.mapNotNull { elements[it]?.text() }.joinToString("")

    fun html(ids: List<Int>): String? = ids.firstOrNull()?.let { elements[it]?.html() }

    fun outerHtml(ids: List<Int>): String = ids.mapNotNull { elements[it]?.outerHtml() }.joinToString("")

    fun attr(
        ids: List<Int>,
        name: String,
    ): String? {
        val el = ids.firstOrNull()?.let { elements[it] } ?: return null
        return if (el.hasAttr(name)) el.attr(name) else null
    }

    fun setAttr(
        ids: List<Int>,
        name: String,
        value: String,
    ) {
        ids.forEach { id -> elements[id]?.attr(name, value) }
    }

    fun remove(ids: List<Int>) {
        ids.forEach { id -> elements[id]?.remove() }
    }

    fun empty(ids: List<Int>) {
        ids.forEach { id -> elements[id]?.empty() }
    }

    fun append(
        ids: List<Int>,
        html: String,
    ) {
        ids.forEach { id -> elements[id]?.append(html) }
    }

    fun prepend(
        ids: List<Int>,
        html: String,
    ) {
        ids.forEach { id -> elements[id]?.prepend(html) }
    }

    fun hasClass(
        ids: List<Int>,
        cls: String,
    ): Boolean = ids.any { elements[it]?.hasClass(cls) == true }

    fun saxEventsJson(html: String): String {
        val doc = Jsoup.parse(html)
        val events = JSONArray()
        NodeTraversor.traverse(
            object : NodeVisitor {
                override fun head(
                    node: Node,
                    depth: Int,
                ) {
                    when (node) {
                        is Element -> {
                            if (node is Document) return
                            val attrs = JSONObject()
                            for (a in node.attributes()) attrs.put(a.key, a.value)
                            events.put(JSONArray().put("o").put(node.tagName()).put(attrs))
                        }
                        is TextNode -> {
                            val txt = node.wholeText
                            if (txt.isNotEmpty()) {
                                events.put(JSONArray().put("t").put(txt))
                            }
                        }
                    }
                }

                override fun tail(
                    node: Node,
                    depth: Int,
                ) {
                    if (node is Element && node !is Document) {
                        events.put(JSONArray().put("c").put(node.tagName()))
                    }
                }
            },
            doc,
        )
        return events.toString()
    }

    fun nodeMeta(id: Int): NodeMeta? {
        val el = elements[id] ?: return null
        val attrs = LinkedHashMap<String, String>()
        for (a in el.attributes()) {
            attrs[a.key] = a.value
        }
        val childNodes =
            el.childNodes().mapNotNull { child ->
                when (child) {
                    is Element -> ChildNodeRef.ElementRef(register(child))
                    is TextNode -> ChildNodeRef.TextRef(child.wholeText)
                    else -> null
                }
            }
        return NodeMeta(
            id = id,
            tagName = el.tagName(),
            attrs = attrs,
            childNodes = childNodes,
        )
    }

    sealed class ChildNodeRef {
        data class ElementRef(
            val id: Int,
        ) : ChildNodeRef()

        data class TextRef(
            val data: String,
        ) : ChildNodeRef()
    }

    data class NodeMeta(
        val id: Int,
        val tagName: String,
        val attrs: Map<String, String>,
        val childNodes: List<ChildNodeRef>,
    )

    companion object {
        private val firstRegex = Regex(""":first(?![a-zA-Z0-9_-])""")
        private val lastRegex = Regex(""":last(?![a-zA-Z0-9_-])""")

        internal fun normalizeSelector(selector: String): String =
            selector
                .trim()
                .replace(firstRegex, ":first-of-type")
                .replace(lastRegex, ":last-of-type")
    }
}
