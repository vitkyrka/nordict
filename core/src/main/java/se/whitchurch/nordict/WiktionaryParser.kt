package se.whitchurch.nordict

import com.google.gson.JsonParser
import okhttp3.HttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

class WiktionaryParser {
    companion object {

        /**
         * Decodes the Wiktionary REST API `/v1/search/title` response.
         * The JSON shape is `{"pages":[{"title","id"}]}`.
         */
        fun parseSearch(
            body: String,
            shortName: String,
            uriOf: (id: Int, title: String) -> HttpUrl
        ): List<SearchResult> {
            val results = ArrayList<SearchResult>()
            try {
                val pages = JsonParser.parseString(body).asJsonObject.getAsJsonArray("pages")
                for (el in pages) {
                    if (!el.isJsonObject) continue
                    val page = el.asJsonObject
                    val title = page.get("title")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: continue
                    val id = page.get("id")?.takeIf { it.isJsonPrimitive }?.asInt
                        ?: continue
                    results.add(SearchResult(title, uriOf(id, title)))
                }
            } catch (_: Exception) {
            }
            return results
        }

        fun parse(
            page: String,
            uri: HttpUrl,
            tag: String,
            shortName: String,
            baseUrl: String = "https://${shortName}.m.wiktionary.org"
        ): List<Word> {
            val words: ArrayList<Word> = ArrayList()
            val finalBaseUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
            val doc = Jsoup.parse(page, finalBaseUrl)

            val heading = doc.selectFirst("#section_0")
                ?: doc.selectFirst("#firstHeading")
                ?: return words

            val word = heading.text()
            val element = doc.selectFirst("#bodyContent") ?: return words
            val content = element.outerHtml()
            val cleanpage = doc.head().html() + "<body>" + content

            // Remove other languages: find the language section that contains
            // a span with id matching shortName (e.g. #fr).
            // In the current layout, .mw-parser-output children are <section>
            // elements, each wrapping one language.
            val mwo = element.selectFirst(".mw-parser-output") ?: return words
            var langSection: Element? = null

            for (child in mwo.children()) {
                val langSpan = child.selectFirst("#$shortName")
                if (langSpan != null || isLanguageHeading(child, shortName)) {
                    langSection = child
                    // Mark children as open-block for the renderer
                    child.addClass("open-block")
                    break
                }
                child.remove()
            }

            if (langSection == null) {
                // Fallback: try the old approach where h3 headings were
                // direct children of a section
                return parseLegacy(element, mwo, uri, tag, shortName, finalBaseUrl, doc, word, cleanpage)
            }

            // Remove translations (Traductions sections)
            langSection.selectFirst("section h3 span[id^=Traductions]")?.let { trad ->
                var ancestor = trad.parent()
                while (ancestor != null && ancestor.tagName() != "section") {
                    ancestor = ancestor.parent()
                }
                ancestor?.remove()
            }

            // Handle lazy images
            element.select("span.lazy-image-placeholder").forEach { it.remove() }
            element.select("noscript").forEach { noscript ->
                val outside = noscript.parent() ?: return@forEach
                noscript.select("img").forEach { img ->
                    val src = "https:${img.attr("src")}"
                    if (!src.contains("upload.wikimedia.org")) return@forEach
                    img.attr("src", src)
                    img.appendTo(outside)
                }
            }

            val images = ArrayList<String>()
            element.select("img[src*=upload.wikimedia.org]").forEach {
                images.add(it.attr("src"))
            }

            // Extract pronunciation and etymology from sub-sections.
            var pronunciationText = ""
            var pronunciationAudio = ArrayList<String>()
            var etymologyText = ""

            for (sub in langSection.select("section")) {
                val h3 = sub.selectFirst("h3") ?: continue

                when {
                    h3.selectFirst("span.titrepron") != null -> {
                        pronunciationText = extractPronunciationText(sub)
                        pronunciationAudio = extractAudio(sub, finalBaseUrl)
                    }
                    h3.selectFirst("span.titreetym") != null -> {
                        etymologyText = extractEtymologyText(sub)
                    }
                }
            }

            // The Catalan Wiktionary layout keeps pronunciation (Phonos/IPA)
            // and etymology in a metadata <dl> at the top of the language
            // section rather than in dedicated h3 sub-sections.
            val catalanPronunciations = if (shortName == "ca") {
                extractCatalanPronunciations(langSection, finalBaseUrl)
            } else {
                emptyList()
            }
            if (pronunciationText.isEmpty() && catalanPronunciations.isEmpty()) {
                pronunciationText = extractIpa(langSection)
            }
            if (pronunciationAudio.isEmpty() && catalanPronunciations.isEmpty()) {
                pronunciationAudio = collectAudio(langSection, finalBaseUrl)
            }
            if (etymologyText.isEmpty()) {
                etymologyText = extractLabelledEtymology(langSection)
            }

            // Collect definition sections (h3 with span.titredef, or the
            // Catalan layout's headword paragraph + <ol> under a POS h3).
            val defSections = ArrayList<Element>()
            for (sub in langSection.select("section")) {
                val h3 = directHeading(sub, "h3") ?: sub.selectFirst("h3") ?: continue
                if (h3.selectFirst("span.titredef") != null) {
                    defSections.add(sub)
                }
            }
            if (defSections.isEmpty()) {
                defSections.addAll(catalanDefSections(langSection))
            }

            var first = true
            for ((sectionIndex, defSection) in defSections.withIndex()) {
                val h3 = directHeading(defSection, "h3")
                    ?: defSection.selectFirst("h3") ?: continue
                val titledef = h3.selectFirst("span.titredef")

                val pos = titledef?.text()?.takeIf { it.isNotEmpty() } ?: h3.text().trim()
                val ref = titledef?.id()?.takeIf { it.isNotEmpty() }
                    ?: h3.id().takeIf { it.isNotEmpty() }
                    ?: "def-${sectionIndex + 1}"
                if (titledef == null && pos.isEmpty()) continue

                val newUri = if (first) {
                    uri
                } else {
                    uri.withQueryParam("__ref", ref)
                }
                first = false

                val headword = Word(
                    tag, word, word, "$word $pos", newUri,
                    xrefs = arrayListOf(ref)
                )

                val pronunciation = catalanPronunciationForSection(
                    catalanPronunciations, pos, defSection.text()
                )

                headword.images.addAll(images)
                headword.pos = posToEnum(pos)
                headword.rawHeadword = word
                headword.pronunciation = pronunciation?.text ?: pronunciationText
                headword.etymology = etymologyText

                // Extract gender from the lemma paragraph
                val genderWord = extractGender(defSection)
                headword.gender = genderOf(genderWord)

                // Audio
                headword.audio.addAll(pronunciation?.audio ?: pronunciationAudio)

                // Parse definitions from the <ol> list. The <ol> position is the
                // original's displayed numbering (1, 2, 3, …), carried as the
                // definition's senseNumber so the renderer needs no <ol>.
                val ol = defSection.selectFirst("ol") ?: continue
                ol.children().forEachIndexed { index, li ->
                    parseDefinition(headword, li, pos, genderWord, (index + 1).toString())
                }

                words.add(headword)
            }

            // Also check for inline definitions (ol > li not inside a sub-section)
            // If no defSections found but there's an ol in the langSection, try
            // that as a single definition section
            if (words.isEmpty()) {
                val ol = langSection.selectFirst("ol") ?: return words
                val ref = "def"
                val headword = Word(
                    tag, word, word, word, uri,
                    xrefs = arrayListOf(ref)
                )
                val pronunciation = catalanPronunciationForSection(
                    catalanPronunciations, "", langSection.text()
                )
                headword.images.addAll(images)
                headword.pronunciation = pronunciation?.text ?: pronunciationText
                headword.etymology = etymologyText
                headword.audio.addAll(pronunciation?.audio ?: pronunciationAudio)

                for ((index, li) in ol.children().withIndex()) {
                    parseDefinition(headword, li, "", "", (index + 1).toString())
                }
                words.add(headword)
            }

            if (words.size > 1) {
                val entries = Word.homonymEntries(words)

                for (w in words) {
                    w.mHomonymEntries.addAll(entries)
                }
            }

            return words
        }

        private fun parseLegacy(
            element: Element,
            mwo: Element,
            uri: HttpUrl,
            tag: String,
            shortName: String,
            baseUrl: String,
            doc: org.jsoup.nodes.Document,
            word: String,
            cleanpage: String
        ): List<Word> {
            // Fallback for old HTML where h3 headings are direct children
            // of the first section element
            val words: ArrayList<Word> = ArrayList()
            var preserve = false
            mwo.children().forEach {
                if (preserve) {
                    it.addClass("open-block")
                } else {
                    it.remove()
                }
                preserve = false
                it.selectFirst("#$shortName")?.let { preserve = true }
            }

            val lemmas = ArrayList<Element>()
            var current = Element("div")
            var etymology: Element? = null
            var pronunciation: Element? = null
            element.selectFirst("section")?.children()?.forEach {
                if (it.tagName() == "h3") {
                    current = Element("div")
                    when {
                        it.selectFirst("span.titreetym") != null -> etymology = current
                        it.selectFirst("span.titrepron") != null -> pronunciation = current
                        it.selectFirst("span.titredef") != null -> lemmas.add(current)
                    }
                }
                current.appendChild(it)
            }

            var first = true
            lemmas.forEach { lemma ->
                val titledef = lemma.selectFirst(".titredef") ?: return@forEach
                val pos = titledef.text()
                val ref = titledef.id() ?: return@forEach

                val newUri = if (first) uri else uri.withQueryParam("__ref", ref)
                first = false

                val headword = Word(
                    tag, word, word, "$word $pos", newUri,
                    xrefs = arrayListOf(ref)
                )
                headword.rawHeadword = word

                pronunciation?.select("audio")?.forEach { audio ->
                    val source = audio.selectFirst("source") ?: return@forEach
                    val url = source.attr("src")
                    if (url.isNotEmpty()) {
                        headword.audio.add(if (url.startsWith("http")) url else "https:$url")
                    }
                }

                lemma.selectFirst("ol")?.children()?.forEachIndexed { index, li ->
                    parseDefinition(headword, li, pos, "", (index + 1).toString())
                }

                words.add(headword)
            }

            if (words.size > 1) {
                val entries = Word.homonymEntries(words)
                for (w in words) {
                    w.mHomonymEntries.addAll(entries)
                }
            }

            return words
        }

        private fun parseDefinition(
            headword: Word,
            li: Element,
            pos: String,
            genderWord: String,
            senseNumber: String = ""
        ) {
            val clone = li.clone()
            // Examples are collected separately below.
            clone.select("ul").forEach { it.remove() }
            clone.select("dl").forEach { it.remove() }

            // Extract domain from span.term (French Wiktionary) or the
            // Catalan ib-content marker, and register from span.emploi.
            val term = li.selectFirst("span.term .texte")
                ?: li.selectFirst("span.ib-content")?.takeIf { it.text().isNotBlank() }
            // Extract register from span.emploi
            val emploi = li.selectFirst("span.emploi .texte")

            var defText = clone.text().trim()
            if (defText.isEmpty()) return

            // Strip the leading "(Mobilier)"/"(En particulier)" marker from the
            // gloss, since it's carried separately as domain/register. Catalan
            // marker spans can leave a space before the closing parenthesis.
            if (term != null) {
                val marker = Regex.escape(term.text().trim())
                defText = defText.replaceFirst(Regex("""^\($marker\s*\)\s*"""), "").trim()
            }
            if (emploi != null) {
                val marker = Regex.escape(emploi.text().trim())
                defText = defText.replaceFirst(Regex("""^\($marker\s*\)\s*"""), "").trim()
            }

            val definition = Word.Definition(defText, li)
            definition.pos = pos
            definition.grammar = pos
            definition.gender = genderOf(genderWord)
            definition.senseNumber = senseNumber

            if (term != null) {
                definition.domain = term.text().trim()
            }
            if (emploi != null) {
                definition.register = emploi.text().trim()
            }

            val gloss = Word.Gloss()
            gloss.definition = defText
            gloss.grammar = pos
            gloss.gender = genderOf(genderWord)

            // Extract examples from the nested ul (French Wiktionary) and
            // dl > dd (Catalan Wiktionary).
            li.selectFirst("ul")?.children()?.forEach { exampleLi ->
                val exampleText = exampleLi.selectFirst("q")?.text()
                    ?: exampleLi.text()
                if (exampleText.contains("Exemple d'utilisation manquant")) return@forEach
                if (exampleText.isNotEmpty()) {
                    gloss.examples.add(exampleText.trim())
                }
            }
            li.select("dl > dd").forEach { exampleDd ->
                val exampleText = exampleDd.selectFirst("q")?.text()
                    ?: exampleDd.text()
                if (exampleText.isNotBlank()) {
                    gloss.examples.add(exampleText.trim())
                }
            }

            definition.glosses.add(gloss)
            headword.definitions.add(definition)
        }

        private fun extractGender(defSection: Element): String {
            val ligneDeForme = defSection.selectFirst("span.ligne-de-forme")
            if (ligneDeForme != null) return ligneDeForme.text()
            // Catalan: the headword paragraph carries a span.gender whose
            // abbr titles spell out "femení"/"masculí" (the visible text is
            // the abbreviation "f."/"m.").
            val gender = defSection.selectFirst("p span.gender") ?: return ""
            val titles = gender.select("abbr[title]")
                .map { it.attr("title").trim() }
                .filter { it.isNotEmpty() }
            return if (titles.isNotEmpty()) titles.joinToString(", ") else gender.text()
        }

        private fun extractPronunciationText(section: Element): String {
            val text = section.text()
            // Extract the phonetic transcription between \...\ or IPA in [...]
            val match = Regex("""\\([^\\]+)\\""").find(text)
                ?: Regex("""\[([^\]]+)]""").find(text)
            return match?.value ?: ""
        }

        private fun extractEtymologyText(section: Element): String {
            // Get all text content after the heading
            val content = StringBuilder()
            for (child in section.children()) {
                if (child.tagName() == "div" && child.hasClass("mw-heading")) continue
                content.append(child.text())
            }
            return content.toString().trim()
        }

        private fun extractAudio(section: Element, baseUrl: String): ArrayList<String> =
            collectAudio(section, baseUrl)

        private fun collectAudio(root: Element, baseUrl: String): ArrayList<String> {
            val audio = ArrayList<String>()
            fun add(rawSrc: String) {
                val src = rawSrc.trim()
                if (src.isEmpty()) return
                // Keep only the playable mp3 transcodes, drop ogg/wav originals
                if (!src.contains(".mp3", ignoreCase = true)) return
                val url = when {
                    src.startsWith("http") -> src
                    src.startsWith("//") -> "https:$src"
                    src.startsWith("/") -> baseUrl.trimEnd('/') + src
                    else -> baseUrl.trimEnd('/') + "/" + src
                }
                if (url !in audio) audio.add(url)
            }
            root.select("audio source").forEach { add(it.attr("src")) }
            // Catalan Phonos buttons render an anchor whose href is the
            // transcoded mp3 (protocol-relative upload.wikimedia.org URL).
            root.select("span.ext-phonos a[href]").forEach { add(it.attr("href")) }
            return audio
        }

        private fun extractIpa(root: Element): String {
            val seen = LinkedHashSet<String>()
            root.select("span.IPA").forEach {
                val text = it.text().trim()
                if (text.isNotEmpty()) seen.add(text)
            }
            if (seen.isEmpty()) {
                root.select("span.API").forEach {
                    val text = it.text().trim()
                    if (text.isNotEmpty()) seen.add(text)
                }
            }
            return seen.joinToString(" ")
        }

        private data class CatalanPronunciation(
            val label: String,
            val selected: String,
            val audio: List<String>
        )

        private data class CatalanPronunciationSelection(
            val text: String,
            val audio: List<String>
        )

        /**
         * Reads the Catalan ca-pron metadata entries. Each entry may be
         * labelled with the POS/lemma it applies to (e.g. "(vendre)",
         * "(adjectiu, adverbi)") and lists regional pronunciations. Only
         * central Catalan is kept, falling back to the generic oriental
         * pronunciation and then to an unqualified common pronunciation.
         */
        private fun extractCatalanPronunciations(
            langSection: Element,
            baseUrl: String
        ): List<CatalanPronunciation> {
            val result = ArrayList<CatalanPronunciation>()
            for (li in langSection.select("li")) {
                if (!isPronunciaLabel(li)) continue
                val context = catalanPronunciationContext(li) ?: continue
                val regions = LinkedHashMap<String, MutableSet<String>>()
                collectPronunciationRegions(context, "", regions)
                val selected = when {
                    !regions["central"].isNullOrEmpty() ->
                        regions["central"]!!.joinToString(" ")
                    !regions["oriental"].isNullOrEmpty() ->
                        regions["oriental"]!!.joinToString(" ")
                    !regions["common"].isNullOrEmpty() ->
                        regions["common"]!!.joinToString(" ")
                    else -> ""
                }
                if (selected.isEmpty()) continue
                result.add(
                    CatalanPronunciation(
                        catalanPronunciationLabel(li),
                        selected,
                        collectAudio(context, baseUrl)
                    )
                )
            }
            return result
        }

        private fun isPronunciaLabel(li: Element): Boolean {
            val label = metadataLabel(li)?.text()?.trim() ?: return false
            return label.startsWith("Pronúncia", ignoreCase = true)
        }

        private fun catalanPronunciationContext(li: Element): Element? {
            if (hasIpa(li)) return li
            var node: Element? = li
            repeat(3) {
                var sibling = node?.nextElementSibling()
                while (sibling != null) {
                    if (hasIpa(sibling)) return sibling
                    if (isPronunciaLabel(sibling) ||
                        sibling.select("li").any { isPronunciaLabel(it) }) {
                        return null
                    }
                    sibling = sibling.nextElementSibling()
                }
                node = node?.parent() ?: return null
            }
            return null
        }

        private fun hasIpa(element: Element): Boolean =
            element.selectFirst("span.IPA") != null ||
                element.selectFirst("span.API") != null

        private fun catalanPronunciationLabel(li: Element): String {
            val clone = li.clone()
            clone.select("sup").remove()
            metadataLabel(clone)?.remove()
            val text = clone.text()
                .replace('\u00a0', ' ')
                .trim()
                .trimStart(':', ' ', '·', '-', '\u200e', '\u200f')
            val match = Regex("""^\(([^)]*)\)""").find(text) ?: return ""
            return match.groupValues[1].trim()
        }

        private fun collectPronunciationRegions(
            root: Element,
            initialRegion: String,
            out: MutableMap<String, MutableSet<String>>
        ) {
            var region = initialRegion
            fun visit(node: org.jsoup.nodes.Node) {
                if (node is org.jsoup.nodes.TextNode) {
                    region = updateCatalanRegion(region, node.text())
                    return
                }
                if (node !is Element) return
                when (node.tagName()) {
                    "script", "style", "link", "meta" -> return
                    "span" -> if (node.hasClass("IPA") || node.hasClass("API")) {
                        val text = node.text().trim()
                        if (text.isNotEmpty()) {
                            out.getOrPut(region.ifEmpty { "common" }) { LinkedHashSet() }
                                .add(text)
                        }
                        return
                    }
                }
                for (child in node.childNodes()) visit(child)
            }
            visit(root)
        }

        private fun updateCatalanRegion(current: String, text: String): String {
            if (text.isBlank()) return current
            val lower = text.lowercase()
            return when {
                lower.contains("central") -> "central"
                lower.contains("balear") -> "balear"
                lower.contains("nord-occidental") || lower.contains("nord occidental") ->
                    "occidental"
                lower.contains("valencià") || lower.contains("valencia") -> "occidental"
                lower.contains("occidental") -> "occidental"
                lower.contains("oriental") -> "oriental"
                else -> current
            }
        }

        private fun catalanPronunciationForSection(
            entries: List<CatalanPronunciation>,
            heading: String,
            sectionText: String
        ): CatalanPronunciationSelection? {
            if (entries.isEmpty()) return null

            if (entries.all { it.label.isBlank() }) {
                return selectionFrom(entries)
            }

            val normalizedHeading = normalizePronunciationMatch(heading)
            fun labelParts(label: String): List<String> =
                label.split(',', ';', '/', '|', '·')
                    .map { normalizePronunciationMatch(it) }
                    .filter { it.isNotEmpty() }

            val headingMatches = if (normalizedHeading.isEmpty()) {
                emptyList()
            } else {
                entries.filter { entry ->
                    labelParts(entry.label).any { it == normalizedHeading }
                }
            }
            val matching = if (headingMatches.isNotEmpty()) {
                headingMatches
            } else {
                entries.filter { entry ->
                    labelParts(entry.label).any { part ->
                        part.length >= 2 && containsWord(sectionText, part)
                    }
                }
            }

            if (matching.isNotEmpty()) {
                return selectionFrom(matching)
            }

            // No simple match: show each labelled pronunciation so the
            // user can still tell which entry owns which pronunciation.
            val details = entries.filter { it.selected.isNotEmpty() }.map { entry ->
                if (entry.label.isNotBlank()) "${entry.label}: ${entry.selected}"
                else entry.selected
            }
            return CatalanPronunciationSelection(
                details.joinToString("; "),
                entries.flatMap { it.audio }.distinct()
            )
        }

        private fun selectionFrom(
            entries: List<CatalanPronunciation>
        ): CatalanPronunciationSelection {
            val selected = entries.map { it.selected }
                .filter { it.isNotEmpty() }
                .distinct()
            val text = if (selected.size > 1 && entries.map { it.label }.distinct().size > 1) {
                entries.filter { it.selected.isNotEmpty() }.joinToString("; ") { entry ->
                    if (entry.label.isNotBlank()) "${entry.label}: ${entry.selected}"
                    else entry.selected
                }
            } else {
                selected.joinToString(" ")
            }
            return CatalanPronunciationSelection(
                text,
                entries.flatMap { it.audio }.distinct()
            )
        }

        private fun normalizePronunciationMatch(text: String): String {
            val decomposed = java.text.Normalizer.normalize(
                text.trim().lowercase(),
                java.text.Normalizer.Form.NFD
            )
            return decomposed.replace(Regex("""\p{M}+"""), "")
        }

        private fun containsWord(haystack: String, needle: String): Boolean {
            val normalizedNeedle = normalizePronunciationMatch(needle)
            if (normalizedNeedle.isEmpty()) return false
            val normalizedHaystack = normalizePronunciationMatch(haystack)
            val pattern = Regex(
                "(?<!\\p{L})" + Regex.escape(normalizedNeedle) + "(?!\\p{L})"
            )
            return pattern.containsMatchIn(normalizedHaystack)
        }

        private fun extractLabelledEtymology(langSection: Element): String {
            for (li in langSection.select("li")) {
                val label = metadataLabel(li) ?: continue
                if (!label.text().trim().equals("Etimologia", ignoreCase = true)) continue
                val clone = li.clone()
                metadataLabel(clone)?.remove()
                return clone.text().trim().removePrefix(":").trim()
                    .replace("\u200e", "")
                    .replace(Regex("""\s+([.,;:!?])"""), "$1")
            }
            return ""
        }

        private fun metadataLabel(li: Element): Element? {
            for (child in li.children()) {
                val isBold = child.tagName() == "b" || child.tagName() == "strong" ||
                    (child.tagName() == "span" && child.attr("style").contains("font-weight"))
                if (isBold) return child
            }
            return null
        }

        private fun directHeading(section: Element, tag: String): Element? {
            for (child in section.children()) {
                if (child.tagName() == tag) return child
                if (child.hasClass("mw-heading")) {
                    child.children().firstOrNull { it.tagName() == tag }?.let { return it }
                }
            }
            return null
        }

        private fun catalanDefSections(langSection: Element): List<Element> {
            return langSection.select("section").filter { sec ->
                val h3 = directHeading(sec, "h3") ?: return@filter false
                h3.text().trim().isNotEmpty() &&
                    (sec.selectFirst("p strong.headword") != null ||
                        sec.selectFirst("p strong") != null ||
                        sec.selectFirst("p b") != null) &&
                    sec.selectFirst("ol") != null
            }
        }

        private fun isLanguageHeading(section: Element, shortName: String): Boolean {
            val heading = directHeading(section, "h2") ?: return false
            val expected = when (shortName) {
                "ca" -> "català"
                "fr" -> "français"
                else -> return false
            }
            return heading.text().trim().equals(expected, ignoreCase = true)
        }

        private fun posToEnum(pos: String): Pos {
            val lower = pos.lowercase()
            return when {
                lower.contains("pronom") -> Pos.PRONOUN
                lower.contains("nom commun") || lower.contains("nom propre") ||
                    lower == "nom" || lower.startsWith("nom ") -> Pos.NOUN
                lower.contains("verbe") || lower.contains("verb") ||
                    lower.contains("forma de verb") -> Pos.VERB
                lower.contains("adjectif") || lower.contains("adjectiu") -> Pos.ADJECTIVE
                lower.contains("adverbe") || lower.contains("adverbi") -> Pos.ADVERB
                lower.contains("préposition") || lower.contains("preposició") -> Pos.PREPOSITION
                lower.contains("conjonction") || lower.contains("conjunció") -> Pos.CONJUNCTION
                lower.contains("interjection") || lower.contains("interjecció") -> Pos.INTERJECTION
                else -> Pos.UNKNOWN
            }
        }

        private fun genderOf(genderText: String): String {
            val lower = genderText.lowercase()
            val feminine = lower.contains("féminin") || lower.contains("femení") ||
                lower.contains("femeni")
            val masculine = lower.contains("masculin") || lower.contains("masculí") ||
                lower.contains("masculi")
            return when {
                feminine && !masculine -> Genders.FEMININE
                masculine && !feminine -> Genders.MASCULINE
                else -> ""
            }
        }
    }
}
