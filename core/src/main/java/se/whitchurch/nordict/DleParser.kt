package se.whitchurch.nordict

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

class DleParser {
    companion object {

        /** RAE `/srv/keys` search responses for DLE (see [KeyItemSearchResults]). */
        fun parseSearch(body: String, uriOf: (item: String) -> HttpUrl): List<SearchResult> =
            KeyItemSearchResults.parse(body, uriOf)

        fun parse(page: String, uri: HttpUrl, tag: String, baseUrl: String = "https://dle.rae.es/"): List<Word> {
            val words: ArrayList<Word> = ArrayList()
            var doc = Jsoup.parse(page)

            val finalBaseUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"

            val element = doc.selectFirst("#resultados") ?: return emptyList()

            element.selectFirst(".o-container")?.remove()
            element.selectFirst("#conjugacionfYMCdHV")?.remove()
            element.selectFirst("#sinonimosDgIqVCc")?.remove()

            val content = element.outerHtml()
            val cleanPage = doc.head().html() + "<body>" + content
            doc = Jsoup.parse(cleanPage)

            doc.select("abbr").forEach { el ->
                val title = el.attr("title")
                if (title.isNotEmpty()) {
                    el.text(title)
                }
            }

            var first = true
            var ref = 0

            doc.select("article").forEach { lemma ->
                ref += 1

                val newUri = if (first) {
                    uri
                } else {
                    uri.newBuilder().addQueryParameter("__ref", ref.toString()).build()
                }

                first = false

                val taglemma = lemma.selectFirst("header h1") ?: return@forEach
                val plain = taglemma.text().trim('"').trim()
                val rich = richSupText(taglemma).trim().trim('"').trim()
                val word = rich.ifEmpty { plain }
                val summary = StringBuilder(plain)

                val headword = Word(
                    tag, word, plain, summary.toString(), newUri
                )
                headword.rawHeadword = Word.raeSearchKey(plain)

                // Etymology: div.n2.c-text-intro (legacy) or div.c-text-intro > div.in2 (current)
                val etymEl = lemma.selectFirst("div.n2.c-text-intro") ?: lemma.selectFirst("div.c-text-intro > div.in2")
                if (etymEl != null) {
                    headword.etymology = etymEl.text()
                }

                // Conjugation/participle: div.n5.c-text-intro
                val morphEl = lemma.selectFirst("div.n5.c-text-intro")
                if (morphEl != null) {
                    val morphText = morphEl.text()
                    val conjMatch = Regex("(Conjug\\. c\\.|Conjugación como)\\s+(.+?)(?:;|$)").find(morphText)
                    if (conjMatch != null) {
                        headword.conjugation = conjMatch.groupValues[2].trim().trimEnd(';', '.', ' ')
                    }
                    val partMatch = Regex("part\\. irreg\\. (.+?)\\.?$").find(morphText)
                    if (partMatch == null) {
                        val partMatch2 = Regex("participio irregular\\s+(.+?)\\.?$").find(morphText)
                        if (partMatch2 != null) {
                            headword.participle = partMatch2.groupValues[1].trim().trimEnd('.', ' ')
                        }
                    } else {
                        headword.participle = partMatch.groupValues[1].trim().trimEnd('.', ' ')
                    }
                }

                headword.xrefs.add(ref.toString())

                // Idioms: one Idiom per h3 header (matching the original page,
                // which groups N numbered li senses under one headword). Each
                // li's gloss carries its .n_acep number; idiom-level markers
                // come from the first li. h3.l2 cross-references (e.g. "V.
                // enfrente.") head no senses and are skipped.
                var currentIdiom: String? = null
                val pendingIdiomItems = ArrayList<Element>()

                fun flushIdiomGroup() {
                    if (currentIdiom != null && pendingIdiomItems.isNotEmpty()) {
                        headword.idioms.add(parseIdiomGroup(currentIdiom!!, pendingIdiomItems))
                        pendingIdiomItems.clear()
                    }
                }

                // Select all h3 and li elements in the lemma subtree, but filter out
                // li elements that are inside a nested ol.c-definitions (to avoid
                // duplicates in the new DLE HTML structure where a wrapper li contains
                // an inner ol.c-definitions with the actual definitions).
                val candidates = lemma.select("h3, ol.c-definitions > li")
                val filtered = mutableListOf<Element>()
                candidates.forEach { el ->
                    if (el.tagName() == "h3") {
                        filtered.add(el)
                    } else if (el.tagName() == "li") {
                        // Check if this li's parent ol.c-definitions is nested inside another ol.c-definitions
                        val parentOl = el.parent()
                        if (parentOl is Element && parentOl.tagName() == "ol" && parentOl.hasClass("c-definitions")) {
                            val grandParent = parentOl.parent()
                            val isNested = grandParent is Element &&
                                    grandParent.tagName() == "li" &&
                                    grandParent.parent() is Element &&
                                    grandParent.parent()!!.tagName() == "ol" &&
                                    grandParent.parent()!!.hasClass("c-definitions")
                            if (!isNested) {
                                filtered.add(el)
                            }
                        } else {
                            filtered.add(el)
                        }
                    }
                }

                filtered.forEach { child ->
                    if (child.tagName() == "h3") {
                        flushIdiomGroup()
                        currentIdiom = if (child.hasClass("l2")) null else child.text()
                        return@forEach
                    }

                    // If this li contains a nested ol.c-definitions, process the nested li elements instead
                    val nestedOl = child.selectFirst("ol.c-definitions")
                    if (nestedOl != null) {
                        nestedOl.children().forEach { nestedChild ->
                            if (nestedChild.tagName() == "li") {
                                val meaning = nestedChild
                                val defItem = meaning.selectFirst(".c-definitions__item") ?: meaning
                                if (currentIdiom == null) {
                                    headword.definitions.add(parseDefinition(defItem, meaning, finalBaseUrl))
                                    meaning.remove()
                                } else {
                                    pendingIdiomItems.add(defItem)
                                }
                            }
                        }
                    } else {
                        val meaning = child
                        val defItem = meaning.selectFirst(".c-definitions__item") ?: meaning

                        if (currentIdiom == null) {
                            headword.definitions.add(parseDefinition(defItem, meaning, finalBaseUrl))
                            meaning.remove()
                        } else {
                            pendingIdiomItems.add(defItem)
                        }
                    }
                }
                flushIdiomGroup()

                lemma.remove()
                words.add(headword)
            }

            if (words.size > 1) {
                val entries = Word.homonymEntries(words)

                for (word in words) {
                    word.mHomonymEntries.addAll(entries)
                }
            }

            return words
        }

        // The original page number of a definition/idiom sense (DLE
        // `.n_acep`, e.g. "1. "). Stored without the trailing dot.
        private fun senseNumberOf(defItem: Element): String =
            defItem.selectFirst(".n_acep")?.text()?.trim()?.trimEnd('.')?.trim() ?: ""

        // Parse a definition <li> element into a Word.Definition.
        private fun parseDefinition(defItem: Element, meaning: Element, baseUrl: String): Word.Definition {
            val definition = Word.Definition(defItem.text(), meaning.clone())
            definition.senseNumber = senseNumberOf(defItem)

            val mainDiv = defItem.children().firstOrNull { it.tagName() == "div" && !it.hasClass("c-definitions__item-footer") }
                ?: defItem

            val (grammar, register, domain, geo, defText) = parseMainDiv(mainDiv)

            definition.grammar = grammar
            definition.register = register
            definition.domain = domain
            definition.geo = geo
            definition.gender = genderOf(grammar)

            if (defText.isNotEmpty()) {
                val gloss = Word.Gloss()
                gloss.definition = defText
                gloss.grammar = grammar
                gloss.gender = definition.gender
                definition.glosses.add(gloss)
            }

            // Examples are <span class="h"> inside the main div (legacy) or a
            // sibling/nested div.c-definitions__item-example (current). The
            // source can carry several per sense.
            definition.glosses.firstOrNull()?.let { gloss ->
                addExamples(defItem, gloss.examples)
            }
            addExtensionGlosses(defItem, definition.glosses)

            // Synonyms and antonyms from the footer.
            defItem.selectFirst(".c-definitions__item-footer")?.select(".c-word-list")?.forEach { wordList ->
                val label = wordList.selectFirst(".c-word-list__label")?.text() ?: ""
                val isAntonym = label.contains("Antón")
                val target = wordList.select(".c-word-list__items .sin")
                for (synEl in target) {
                    if (isAntonym) {
                        definition.antonyms.add(richSupText(synEl))
                    } else {
                        definition.synonyms.add(parseSynonym(synEl, baseUrl))
                    }
                }
            }

            return definition
        }

        private fun parseSynonym(synEl: Element, baseUrl: String): Word.Synonym {
            val wrapper = synEl.parent()
            // Usage labels live in the title attribute: on the anchor itself
            // in the current markup, or on the wrapper span (and/or its
            // sin_alert abbr) in the older one. "malsonante" is a warning,
            // kept in plev rather than shown as a note.
            val rawTitle = synEl.attr("title").ifEmpty { wrapper?.attr("title").orEmpty() }
            val alert = when {
                synEl.hasClass("sin_alert") -> synEl
                wrapper?.hasClass("sin_alert") == true -> wrapper
                else -> wrapper?.selectFirst("abbr.sin_alert")
            }
            val isPlev = alert != null || rawTitle.contains("malsonante", ignoreCase = true)
            val plev = if (isPlev) alert?.attr("title")?.ifEmpty { "malsonante" } ?: "malsonante" else ""
            val note = if (isPlev) {
                rawTitle.replace(Regex("(?i)\\bmalsonante\\b"), "")
                    .trim().trim(',', ';').trim()
            } else {
                rawTitle.trim()
            }
            val group = when {
                synEl.hasClass("dle24-afines") -> "afines"
                synEl.hasClass("dle24-sinonimos") -> "sinonimos"
                else -> ""
            }
            // Current DLE pages link each synonym with a real word-page href
            // ("/grati#S..."). Older pages only carry data-id, which is an
            // article id usable via "?id=<data-id>" (the new S… ids are not).
            val rawHref = synEl.attr("href")
            val dataId = synEl.attr("data-id")
            val href = when {
                rawHref.isNotEmpty() -> baseUrl.toHttpUrlOrNull()?.resolve(rawHref)?.toString() ?: ""
                dataId.isNotEmpty() -> "${baseUrl}?id=$dataId"
                else -> ""
            }
            return Word.Synonym(richSupText(synEl), href, plev, note, group)
        }

        // Serialize an element's text keeping RAE entry-number <sup> markers
        // (e.g. cara<sup>1</sup>, tapa<sup>2</sup>) as <sup> HTML so the
        // renderer shows them superscripted; all other markup is flattened to
        // text. The renderer injects synonym/headword strings as HTML.
        private fun richSupText(el: Element): String =
            el.childNodes().joinToString("") { richSupNode(it) }.trim()

        private fun richSupNode(node: org.jsoup.nodes.Node): String {
            return when (node) {
                is org.jsoup.nodes.TextNode -> node.text()
                is Element -> if (node.tagName() == "sup") {
                    "<sup>${node.text()}</sup>"
                } else {
                    node.childNodes().joinToString("") { richSupNode(it) }
                }
                else -> ""
            }
        }

        // Parse one h3 idiom group (all li senses under the header) into a
        // single Word.Idiom. Each sense becomes one gloss carrying its
        // .n_acep number; idiom-level markers come from the first sense.
        private fun parseIdiomGroup(idiomName: String, items: List<Element>): Word.Idiom {
            val first = items.first()
            val firstMain = first.children().firstOrNull { it.tagName() == "div" && !it.hasClass("c-definitions__item-footer") }
                ?: first

            val (grammar, register, domain, geo, _) = parseMainDiv(firstMain)

            val idiom = Word.Idiom(idiomName, first.text())
            idiom.grammar = grammar
            idiom.register = register
            idiom.domain = domain
            idiom.geo = geo
            idiom.gender = genderOf(grammar)

            items.forEach { defItem ->
                val mainDiv = defItem.children().firstOrNull { it.tagName() == "div" && !it.hasClass("c-definitions__item-footer") }
                    ?: defItem

                val (g, _, _, _, defText) = parseMainDiv(mainDiv)
                if (defText.isEmpty()) return@forEach

                val gloss = Word.Gloss()
                gloss.definition = defText
                gloss.grammar = g.ifEmpty { grammar }
                gloss.gender = genderOf(gloss.grammar)
                gloss.senseNumber = senseNumberOf(defItem)
                addExamples(defItem, gloss.examples)
                idiom.glosses.add(gloss)
                addExtensionGlosses(defItem, idiom.glosses)
            }

            idiom.glosses.firstOrNull()?.let {
                idiom.examples.addAll(it.examples)
            }

            return idiom
        }

        // Current DLE example cells (div.c-definitions__item-example) plus the
        // legacy inline span.h examples, in document order. Examples inside an
        // .e1 extension belong to that extension's own gloss.
        private fun addExamples(
            root: Element,
            target: MutableList<String>,
            includeExtensions: Boolean = false
        ) {
            root.select("span.h, .c-definitions__item-example").forEach { example ->
                if (!includeExtensions && example.parents().any { it.hasClass("e1") }) return@forEach
                target.add(example.text())
            }
        }

        // DLE .e1 blocks extend a sense with extra text ("U. t. c. intr." ->
        // "Usado también como intransitivo") followed by their own examples.
        // Model each as a secondary gloss so the example renders after that
        // text, like EST's .defP glosses.
        private fun addExtensionGlosses(defItem: Element, glosses: MutableList<Word.Gloss>) {
            defItem.select(".e1").forEach { extension ->
                val clone = extension.clone()
                clone.select(".c-definitions__item-example").remove()
                val extGloss = Word.Gloss()
                extGloss.definition = clone.text().trim()
                addExamples(extension, extGloss.examples, includeExtensions = true)
                if (extGloss.definition.isNotEmpty() || extGloss.examples.isNotEmpty()) {
                    glosses.add(extGloss)
                }
            }
        }

        private fun parseMainDiv(mainDiv: Element): ParsedMainDiv {
            val grammarParts = mutableListOf<String>()
            val registerParts = mutableListOf<String>()
            var domain = ""
            var geo = ""

            // Classify markers: abbr (legacy) and span.usg/span.usgc (current).
            fun processMarker(el: Element) {
                when (val marker = classifyMarker(el)) {
                    is Marker.Grammar -> grammarParts.add(marker.text)
                    is Marker.Register -> registerParts.add(marker.text)
                    is Marker.GrammarAndRegister -> {
                        grammarParts.add(marker.grammar)
                        registerParts.add(marker.register)
                    }
                    is Marker.Domain -> domain = marker.text
                    is Marker.Geo -> geo = marker.text
                    null -> {}
                }
            }

            mainDiv.select("abbr").forEach { processMarker(it) }
            mainDiv.select("span.usg, span.usgc, abbr.usgc").forEach { processMarker(it) }

            // Build the definition text by cloning the div, removing the number,
            // examples, and the classified markers, then taking the remaining text.
            val textDiv = mainDiv.clone()
            textDiv.select(".n_acep").remove()
            textDiv.select("span.h").remove()
            textDiv.select(".c-definitions__item-example").remove()
            textDiv.select(".e1").remove()
            textDiv.select("abbr").forEach { abbr ->
                if (classifyMarker(abbr) != null) {
                    abbr.remove()
                }
            }
            textDiv.select("span.usg, span.usgc, abbr.usgc").forEach { marker ->
                if (classifyMarker(marker) != null) {
                    marker.remove()
                }
            }
            // Remove footer inside clone if present
            textDiv.select(".c-definitions__item-footer").remove()
            val defText = textDiv.text().trim()

            val grammar = grammarParts.joinToString(" ")
            val register = registerParts.joinToString(" ")
            return ParsedMainDiv(grammar, register, domain, geo, defText)
        }

        private data class ParsedMainDiv(
            val grammar: String,
            val register: String,
            val domain: String,
            val geo: String,
            val defText: String
        )

        private sealed class Marker {
            class Grammar(val text: String) : Marker()
            class Register(val text: String) : Marker()
            class GrammarAndRegister(val grammar: String, val register: String) : Marker()
            class Domain(val text: String) : Marker()
            class Geo(val text: String) : Marker()
        }

        private fun classifyMarker(abbr: Element): Marker? {
            val t = abbr.text()
            if (isRegister(t)) return Marker.Register(t)
            if (isGrammar(t)) return Marker.Grammar(t)

            // Combined markers like "locución verbal coloquial" or
            // "verbo transitivo poco usado".
            val g = grammarPart(t)
            if (g != null) {
                val reg = registerPart(t)
                if (reg != null) return Marker.GrammarAndRegister(g, reg)
            }

            if (isDomain(t)) return Marker.Domain(t)

            // Class "c" (legacy) or "cat" (current) marks domain/geo markers in
            // the DLE markup; anything that is not a known domain is a geographic
            // marker (e.g. "España", "El Salvador y México", "Cuba y Venezuela").
            if (abbr.hasClass("c") || abbr.hasClass("cat") || isGeo(t)) return Marker.Geo(t)

            // "leyenda" marks legend headers (Sinónimos, Antónimos) and "abr" marks
            // abbreviation notes (e.g. "etcétera") — neither are grammar markers.
            if (abbr.hasClass("leyenda") || abbr.hasClass("abr")) return null

            return null
        }

        private fun isRegister(text: String): Boolean {
            return text in REGISTER_TERMS
        }

        private fun isGrammar(text: String): Boolean {
            return text in GRAMMAR_TITLES
        }

        private fun isDomain(text: String): Boolean {
            return text in DOMAIN_TERMS
        }

        // A combined marker like "locución verbal coloquial" pairs a grammar
        // phrase with a trailing register term. Split the grammar prefix.
        private fun grammarPart(text: String): String? {
            for (g in GRAMMAR_TITLES) {
                if (text == g) return null
                if (text.startsWith("$g ")) {
                    val rest = text.removePrefix("$g ").trim()
                    if (rest in REGISTER_TERMS) return g
                }
            }
            return null
        }

        private fun registerPart(text: String): String? {
            for (g in GRAMMAR_TITLES) {
                if (text == g) return null
                if (text.startsWith("$g ")) {
                    val rest = text.removePrefix("$g ").trim()
                    if (rest in REGISTER_TERMS) return rest
                }
            }
            return null
        }

        private fun isGeo(text: String): Boolean {
            // Geographic markers are two-plus-word abbr titles like "El Salvador y
            // México", "Cuba y Venezuela", "Colombia" or "Argentina".
            return text.length < 50 && !isDomain(text) && !isRegister(text) && !isGrammar(text) &&
                (text.contains(" y ") && !text.startsWith("Usado"))
        }

        private val REGISTER_TERMS = setOf(
            "coloquial", "coloquiales", "malsonante", "malsonantes", "vulgar",
            "familiar", "formal", "literal", "figurado", "ironía",
            "desusado", "desusada", "desusados", "desusadas",
            "antiguamente", "desueco",
            "poco usado", "poco usada", "poco usados", "poco usadas",
            "uso coloquial"
        )

        private val GRAMMAR_TITLES = setOf(
            Genders.GRAMMAR_MASCULINE, Genders.GRAMMAR_MASCULINE_PLURAL,
            Genders.GRAMMAR_FEMININE, Genders.GRAMMAR_FEMININE_PLURAL,
            "sustantivo masculino", "sustantivo masculino plural",
            "sustantivo femenino", "sustantivo femenino plural",
            "sustantivo masculino o femenino", "sustantivo femenino o masculino",
            "nombre masculino o femenino", "nombre femenino o masculino",
            "adjetivo", "adjetivo invariable",
            "adverbio", "artículo",
            "conjunción", "expresión", "expresiones", "interjección", "numeral", "participio",
            "preposición", "pronombre", "pronombre átono", "pronombre personal",
            "verbo intransitivo", "verbo intransitivo pronominal", "verbo transitivo",
            "verbo transitivo pronominal", "verbo pronominal", "verbo impersonal",
            "verbo copulativo", "verbo auxiliar", "verbo",
            "locución", "locución adjetiva", "locución adverbial", "locución conjuntiva",
            "locución interjectiva", "locución nominal", "locución preposicional",
            "locución prepositiva", "locución pronominal", "locución verbal",
            "locuciones adverbiales", "locuciones verbales"
        )

        private val DOMAIN_TERMS = setOf(
            "Meteorología", "Milicia", "Física", "Química", "Medicina",
            "Derecho", "Economía", "Informática", "Matemáticas", "Biología",
            "Geología", "Astronomía", "Música", "Historia", "Filosofía",
            "Literatura", "Arte", "Religión", "Deporte",
            "Mitología", "Óptica", "Mecánica", "Genética", "Militar"
        )

        private fun genderOf(gramTitle: String?): String {
            return when {
                gramTitle == null -> ""
                gramTitle.contains("femenino") -> if (gramTitle.contains("masculino")) "" else Genders.FEMININE
                gramTitle.contains("masculino") -> Genders.MASCULINE
                else -> ""
            }
        }
    }
}
