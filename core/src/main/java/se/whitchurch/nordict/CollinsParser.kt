package se.whitchurch.nordict

import com.google.gson.JsonParser
import okhttp3.HttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

class CollinsParser {
    companion object {
        // Human-readable labels for the two sub-dictionaries a Collins page can
        // carry, keyed by dictCode. "easy" is the learner's dictionary;
        // "benedict" is the main Collins bilingual dictionary.
        private const val EASY_LABEL_ES = "Collins Easy Learning"
        private const val MAIN_LABEL_ES = "Collins Spanish-English"
        private const val EASY_LABEL_FR = "Collins Easy Learning"
        private const val MAIN_LABEL_FR = "Collins French-English"

        /**
         * Collins `/api/autocomplete` search responses: a JSON array of
         * `{"headword": "...", "url": "..."}` objects (older fixtures use
         * `{"title": "..."}`). The slug for the target word page is built by
         * [uriOf] (lower-cased, spaces as hyphens) — Collins-specific, so no
         * other dictionary shares this decoder.
         */
        fun parseSearch(body: String, uriOf: (title: String) -> HttpUrl): List<SearchResult> {
            val results = ArrayList<SearchResult>()
            try {
                val array = JsonParser.parseString(body)
                if (!array.isJsonArray) return results
                array.asJsonArray.forEach { element ->
                    if (!element.isJsonObject) return@forEach
                    val obj = element.asJsonObject
                    val title = (obj["headword"] ?: obj["title"])?.takeIf { it.isJsonPrimitive }?.asString
                        ?: return@forEach
                    if (title.isNotEmpty()) results.add(SearchResult(title, uriOf(title)))
                }
            } catch (_: Exception) {
            }
            return results
        }

        fun parse(page: String, uri: HttpUrl, tag: String, dictCode: String, baseUrl: String = "https://www.collinsdictionary.com"): List<Word> {
            val words: ArrayList<Word> = ArrayList()
            val baseRoot = "$baseUrl/dictionary/${dictCode}"
            val doc = Jsoup.parse(page, baseRoot)

            resolveStreamedTemplates(doc)

            doc.select("script").forEach { it.remove() }
            doc.select("link[rel=preload]").forEach { it.remove() }
            doc.select("link[rel=preconnect]").forEach { it.remove() }
            doc.select("div.mpuslot_b-container").forEach { it.remove() }
            doc.select("div.parallax-container").forEach { it.remove() }
            doc.select("div.carousel").forEach { it.remove() }
            doc.select("div.navigation").forEach { it.remove() }
            doc.select("div.topslot_container").forEach { it.remove() }
            doc.select("div.am-dictionary").forEach { it.remove() }

            if (doc.selectFirst("main") == null) return words

            val mainLabel = if (dictCode == "french-english") MAIN_LABEL_FR else MAIN_LABEL_ES
            val easyLabel = if (dictCode == "french-english") EASY_LABEL_FR else EASY_LABEL_ES

            // A single renderable unit: one headword. The main (benedict)
            // dictionary may carry several homographs (POS groups) under one
            // `div.cB`; each such hom becomes its own headword, just as the
            // easy-learning dictionary spreads its headwords across separate
            // `div.cB` blocks. `content` is the element whose `div.hom`
            // children (and any roaming idioms/phrases) get parsed.
            data class Head(
                val title: String,
                val isMain: Boolean,
                val label: String,
                val ref: String,
                val block: Element,
                val content: Element,
                val singleHom: Element? = null
            )

            var ref = 0
            val heads = ArrayList<Head>()
            doc.select("div.cB.cB-def").forEach { block ->
                // `data-xrentry` marks a main-dictionary entry embedded in a
                // cross-reference stub page (e.g. the full "ley" entry inside
                // "ley de la gravedad"). Unlike a plain `benedict` block it
                // carries neither the benedict nor the easy marker, but it is
                // still a first-class main headword.
                val isMain = block.hasClass("benedict") || block.hasAttr("data-xrentry")
                val isEasy = block.hasClass("easy")
                if (!isMain && !isEasy) return@forEach

                val title = block.selectFirst("h2.h2_entry .orth")?.text()?.trim()
                    ?: return@forEach
                val content = block.selectFirst("div.content.definitions")
                    ?: return@forEach
                val label = if (isMain) mainLabel else easyLabel

                if (isMain) {
                    // Each POS-group hom is a distinct headword.
                    val homs = content.children().filter { it.tagName() == "div" && it.hasClass("hom") }
                    if (homs.isEmpty()) {
                        ref += 1
                        heads.add(Head(title, true, label, ref.toString(), block, content))
                    } else {
                        for (hom in homs) {
                            ref += 1
                            heads.add(Head(title, true, label, ref.toString(), block, content, hom))
                        }
                    }
                } else {
                    ref += 1
                    heads.add(Head(title, false, label, ref.toString(), block, content))
                }
            }

            // Default (no-__ref) view shows the easy-learning headwords first;
            // main dictionary headwords follow. Order within each group is the
            // document order.
            heads.sortBy { if (it.isMain) 1 else 0 }

            heads.forEachIndexed { index, head ->
                // The first headword keeps the canonical (search-result) URL so
                // history stays clean; every other headword resolves via
                // its own __ref.
                val headUri = if (index == 0) uri
                else uri.newBuilder().addQueryParameter(REFPARAM, head.ref).build()

                val headword = Word(
                    tag, head.title, head.title, head.title, headUri,
                    xrefs = arrayListOf(head.ref)
                )
                headword.rawHeadword = rawHeadword(head.title)
                headword.dictionary = head.label

                // The headword pronunciation lives in the mini_h2 strip.
                // Spanish pages carry both a Spain (ES-ES) and a Latin American
                // (ES-419) clip — keep only the Spain one. French pages carry a
                // single French clip (FR-… in the main dictionary, fr_<word>.mp3
                // in Easy Learning). If no Spain clip is found (e.g. "feble"
                // which only has ES-419), fall back to whatever is available.
                if (dictCode == "french-english") {
                    val audioLocales = listOf("FR-", "/fr_")
                    head.block.select("div.mini_h2 .hwd_sound[data-src-mp3]").forEach { audio ->
                        val url = audio.attr("data-src-mp3")
                        if (audioLocales.any { url.contains(it) }) {
                            headword.audio.add(url)
                        }
                    }
                } else {
                    val all = head.block.select("div.mini_h2 .hwd_sound[data-src-mp3]")
                        .map { it.attr("data-src-mp3") }
                    // Spain clips come as "ES-ES-W..." or the lower-cased
                    // "es_es_pocima.mp3" underscore variant.
                    val spain = all.filter { url ->
                        val lowered = url.lowercase()
                        lowered.contains("es-es") || lowered.contains("es_es")
                    }
                    headword.audio.addAll(if (spain.isNotEmpty()) spain else all)
                }

                if (head.singleHom != null) {
                    headword.definitions.add(parseHom(head.singleHom))
                } else {
                    parseContent(head.content, headword)
                }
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

        /**
         * Collins' Next.js site streams blog-style HTML: the server sends
         * `<template id="P:…">` placeholders plus hidden `<div id="S:…">`
         * sources, and inline `$RS("S:x","P:x")` scripts swap the source's
         * children into the template at runtime. A WebView executes that JS,
         * but a plain HTTP fetch (and jsoup) does not — without this step the
         * parsed senses are empty and the entry looks truncated. Replay the
         * same swap on the parsed DOM before any selectors run.
         */
        private fun resolveStreamedTemplates(doc: org.jsoup.nodes.Document) {
            val rs = Regex("[$]RS\\(\\s*\"([^\"]+)\"\\s*,\\s*\"([^\"]+)\"\\s*\\)")
            doc.select("script").forEach { script ->
                rs.findAll(script.data()).forEach { match ->
                    val src = doc.getElementById(match.groupValues[1]) ?: return@forEach
                    val dst = doc.getElementById(match.groupValues[2]) ?: return@forEach
                    dst.before(src.html())
                    dst.remove()
                    src.remove()
                }
            }
        }

        private const val REFPARAM = "__ref"

        // Spanish determiners shown in Collins Easy Learning headwords ("la
        // frente") that the RAE dictionaries do not key on.
        private val ARTICLES = listOf("el ", "la ", "los ", "las ")

        // The bare headword form used when searching other dictionaries: strip a
        // leading article ("la frente" -> "frente"). Main-dictionary entries keep
        // their title unchanged (no article prefix to strip).
        private fun rawHeadword(title: String): String {
            for (article in ARTICLES) {
                if (title.startsWith(article)) {
                    return title.removePrefix(article).trim()
                }
            }
            return title
        }

        private fun parseContent(content: Element, headword: Word) {
            var currentDef: Word.Definition? = null

            content.children().forEach { child ->
                if (child.hasClass("hom")) {
                    currentDef = parseHom(child)
                    headword.definitions.add(currentDef)
                } else if (child.hasClass("re") && child.hasClass("type-idm")) {
                    currentDef?.idioms?.add(parsePhrase(child))
                } else if (child.hasClass("re") && child.hasClass("type-phr")) {
                    currentDef?.phrases?.add(parsePhrase(child))
                }
            }
        }

        private fun parseHom(hom: Element): Word.Definition {
            val definition = Word.Definition("", hom)

            // The POS label lives in the hom's gramGrp — but current Collins
            // pages leave that span unclosed, so it swallows the senses (the
            // browser keeps the invalid span>div nesting). Strip block
            // descendants before reading it, or the whole entry text becomes
            // the "pos" (rendered as one red span) and no senses are found.
            val gramText = hom.selectFirst(".gramGrp")?.clone()?.apply {
                // select() includes the context element itself, and jsoup
                // refuses to remove a parentless root — skip it.
                select("div").toList().forEach { child ->
                    if (child !== this && child.parent() != null) child.remove()
                }
            }?.text()
            val pos = gramText
                ?.replace("Full verb table", "")?.replace(Regex("\\s+"), " ")?.trim() ?: ""
            definition.pos = pos
            definition.grammar = pos
            definition.gender = genderOf(pos)

            // A POS-group's own region/register/field markers can sit directly
            // on the hom, outside any sense (e.g. the intransitive "alegar"
            // carries "(Latin America)"). In-sense markers are extracted by
            // parseSense; capture the hom-level ones on the definition header
            // so they aren't lost.
            fun extractHomMarkers(className: String, target: (String) -> Unit) {
                hom.select("span.lbl.$className").filter { marker ->
                    marker.parents().none {
                        it.hasClass("sense") || it.hasClass("re") ||
                            (it.hasClass("cit") && it.hasClass("type-example"))
                    }
                }.forEach { marker ->
                    val text = marker.text().trim()
                    if (text.isNotEmpty()) target(text)
                    marker.remove()
                }
            }
            extractHomMarkers("type-geo") { definition.geo = it }
            extractHomMarkers("type-subj") { definition.domain = it }
            extractHomMarkers("type-register") { definition.register = it }

            // The hom's top-level senses: direct children on older pages,
            // nested inside the unclosed gramGrp span on current ones. A
            // sense nested inside another sense is a sub-sense and stays
            // inline in its parent's rich HTML.
            hom.select("div.sense").filter { sense ->
                sense.parents().takeWhile { it != hom }
                    .none { it.tagName() == "div" && it.hasClass("sense") }
            }.forEach { child ->
                definition.glosses.add(parseSense(child))
            }

            // A cross-reference stub (e.g. "ley de la gravedad" -> "law of
            // gravity") collapses the hom and its single sense into one element,
            // `<div class="hom sense">`, holding the translation directly rather
            // than nesting `<div class="sense">` children. Treat the hom itself
            // as the sense when it carries the `sense` class.
            if (definition.glosses.isEmpty() && hom.hasClass("sense")) {
                definition.glosses.add(parseSense(hom))
            }

            // Idioms and phrases living directly on the hom (roaming, outside any
            // sense) are hoisted to the POS-group definition. Those nested inside
            // a specific sense stay on that gloss, rendered inline under it.
            hom.select("div.re.type-idm").forEach { re ->
                definition.idioms.add(parsePhrase(re))
                re.remove()
            }
            hom.select("div.re.type-phr").forEach { re ->
                definition.phrases.add(parsePhrase(re))
                re.remove()
            }

            return definition
        }

        private fun parseSense(sense: Element): Word.Gloss {
            val gloss = Word.Gloss()

            // The sense's own number (span.sensenum, e.g. "1."): the source's
            // numbering for this sense, carried as the gloss's senseNumber so
            // the renderer prints it instead of an auto-generated <ol> index.
            // Nested sub-sense markers (a./b./c.) stay inline in the rich HTML.
            sense.children().firstOrNull { it.hasClass("sensenum") }?.let {
                gloss.senseNumber = it.text().replace("\u00a0", " ").trim().trimEnd('.').trim()
                it.remove()
            }

            // Extract geo/domain/register markers (span.lbl.type-geo, type-subj, type-register)
            // from anywhere in the sense (including nested in translations) before
            // building the definition HTML, so they become structured fields
            // instead of remaining inline.
            fun extractMarkers(root: Element, className: String, target: (String) -> Unit) {
                root.select("span.lbl.$className").filter { marker ->
                    // Markers belonging to a nested idiom/phrase or example
                    // describe that sub-part, not the whole sense.
                    marker.parents().takeWhile { it != root }.none {
                        it.hasClass("re") ||
                            (it.hasClass("cit") && it.hasClass("type-example"))
                    }
                }.forEach { marker ->
                    val text = marker.text().trim()
                    if (text.isNotEmpty()) target(text)
                    marker.remove()
                }
            }
            extractMarkers(sense, "type-geo") { gloss.geo = it }
            extractMarkers(sense, "type-subj") { gloss.domain = it }
            extractMarkers(sense, "type-register") { gloss.register = it }

            // Examples are direct child .cit.type-example cells of the sense;
            // their inner HTML includes the source phrase, any English
            // translation(s), and inline register/geo markers.
            sense.children().forEach { child ->
                if (child.hasClass("cit") && child.hasClass("type-example")) {
                    gloss.examples.add(cleanHtml(child.html()))
                    child.remove()
                }
            }

            // Idioms and phrases nested inside this sense stay attached to the
            // gloss, then are pruned so they don't also appear in the rich HTML.
            sense.select("div.re.type-idm").forEach { re ->
                gloss.idioms.add(parsePhrase(re))
                re.remove()
            }
            sense.select("div.re.type-phr").forEach { re ->
                gloss.phrases.add(parsePhrase(re))
                re.remove()
            }

            // Definition HTML = the sense's remaining children: markers,
            // nested sub-senses and translations (examples, idioms/phrases and
            // the sense's own sensenum were pruned above).
            val definition = StringBuilder()
            sense.children().forEach { child ->
                definition.append(child.outerHtml())
            }
            gloss.definition = cleanHtml(definition.toString())
            // Keep the pruned sense fragment on the model (split card copies
            // share this gloss instance, which is their stable identity).
            gloss.element = sense.clone()
            return gloss
        }

        private fun parsePhrase(re: Element): Word.Phrase {
            val form = re.selectFirst(".form")
            val orth = form?.selectFirst(".orth")?.text()?.trim()
            val formText = form?.text()?.replace(Regex("^▪\\s*idiom:\\s*"), "")?.trim() ?: ""
            // Keep any geo/register markers that follow the headword in the
            // form ("cada muerte de obispo (Latin America) (informal)") so
            // they stay with the idiom instead of labelling the whole sense.
            val headword = if (orth == null) {
                formText
            } else {
                val rest = if (formText.startsWith(orth)) formText.removePrefix(orth).trim() else ""
                if (rest.isEmpty() || rest == ":") orth else "$orth $rest"
            }

            // Translation = the re children minus the headword form and any
            // example cells (which become the phrase's structured examples).
            val translation = StringBuilder()
            re.children().forEach { child ->
                if (child.hasClass("form")) return@forEach
                if (child.hasClass("cit") && child.hasClass("type-example")) return@forEach
                translation.append(child.outerHtml())
            }

            val phrase = Word.Phrase(headword, cleanHtml(translation.toString()))
            re.select("div.cit.type-example").forEach { ex ->
                phrase.examples.add(cleanHtml(ex.html()))
            }
            return phrase
        }

        // Collapse excess whitespace introduced around inline HTML while
        // preserving the structural markup.
        private fun cleanHtml(html: String): String {
            return html.replace(Regex(">\\s+<"), "> <").trim()
        }

        private fun genderOf(pos: String): String {
            return when {
                pos.contains("feminine") -> if (pos.contains("masculine")) "" else Genders.FEMININE
                pos.contains("masculine") -> Genders.MASCULINE
                else -> ""
            }
        }
    }
}