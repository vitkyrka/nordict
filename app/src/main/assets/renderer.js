// Gender values carried in the Word JSON (`gender` field on each gloss of
// Definition/Idiom). Mirrors Genders.kt (app/src/main/java/se/whitchurch/nordict/Genders.kt).
// Keep both in sync.
const GENDERS = {
    FEMININE: 'femenino',
    MASCULINE: 'masculino'
};

const genderClass = (gender) =>
    gender === GENDERS.FEMININE ? 'feminine' :
    gender === GENDERS.MASCULINE ? 'masculine' : '';

// Word-level SO gender ("t" neuter / "n" common, set by SoParser from the
// böjningstabell indefinite article). Neuter headwords get the "(ett)"
// prefix and green declined-form highlighting per Olle Kjellin's
// EN-ETT technique (see renderer.css).
const soGenderClass = (gender) =>
    gender === 't' ? 'so-neuter' :
    gender === 'n' ? 'so-common' : '';

const trimMarker = (text) => (text || '').replace(/\s+/g, ' ').trim();

// Collins nests extra labels inside the geo marker ("(Latin America)
// (= discutir)", "(US) (vulgar)"). Style only the leading region as geo; the
// trailing nested label keeps the muted .lbl styling of the other Collins
// inline markers.
const splitGeo = (text) => {
    const idx = text.indexOf(') (');
    if (idx === -1) return [text, ''];
    return [text.slice(0, idx + 1), text.slice(idx + 2)];
};

// Collins senses carry their own region/register/field markers, extracted
// from the rich HTML into the gloss by CollinsParser. Render them next to the
// gloss, skipping a register that a geo/domain marker already contains
// ("(US) (vulgar)" also yields register "(vulgar)").
const renderGlossMarkers = (gloss) => {
    const geo = trimMarker(gloss.geo);
    const domain = trimMarker(gloss.domain);
    const register = trimMarker(gloss.register);
    const alreadyShown = (text) => text && (geo.includes(text) || domain.includes(text));
    const [geoPrimary, geoRest] = splitGeo(geo);
    return `
        ${register && !alreadyShown(register) ? `<span class="register">${register}</span> ` : ''}
        ${domain ? `<span class="domain">${domain}</span> ` : ''}
        ${geo ? `<span class="geo">${geoPrimary}</span>${geoRest ? ` <span class="lbl">${geoRest}</span>` : ''} ` : ''}
    `;
};

const renderGlosses = (glosses) => (glosses || []).map(gloss => `
    <div class="gloss">
        ${gloss.senseNumber ? `<span class="sense-number">${gloss.senseNumber}</span> ` : ''}
        ${gloss.headword ? `<span class="headword">${gloss.headword}</span> ` : ''}
        ${gloss.grammar ? `<span class="grammar ${genderClass(gloss.gender)}">${gloss.grammar}</span> ` : ''}
        ${renderGlossMarkers(gloss)}
        <span class="definition">${gloss.definition}</span>
        ${gloss.examples && gloss.examples.length > 0 ? `
            <ul class="examples">
                ${gloss.examples.map(ex => `<li>${ex}</li>`).join('')}
            </ul>
        ` : ''}
        ${renderCollinsIdioms(gloss.idioms)}
        ${renderCollinsPhrases(gloss.phrases)}
    </div>
`).join('');

// Structured synonyms carry the source's link target, a usage note (shown in
// parentheses because mobile has no tooltips), and a DLE malsonante warning
// (`plev`). A plain string renders unlinked.
const renderSynonym = (s) => typeof s === 'string'
    ? `<span class="synonym">${s}</span>`
    : `<a class="synonym" href="${s.href}">${s.text}</a>` +
      (s.plev ? `<span class="synonym-plev" title="${s.plev}">⚠️</span>` : '') +
      (s.note ? `<span class="synonym-note">(${s.note})</span>` : '');

// DLE splits "Sinónimos y afines" into "afines" and strict "sinónimos"
// groups (a ⇆ separates them on the site). Keep the groups and label them.
const SYNONYM_GROUP_LABELS = { afines: 'afines', sinonimos: 'sinónimos' };

const renderSynonyms = (synonyms) => {
    const list = synonyms || [];
    if (list.length === 0) return '';
    const groupOf = (s) => (typeof s === 'object' && s && s.group) || '';
    const hasGroups = list.some(s => groupOf(s));
    if (!hasGroups) {
        return `<div class="synonyms"><span class="synonyms-label">→ </span>${list.map(renderSynonym).join(', ')}</div>`;
    }
    const groups = [];
    list.forEach(s => {
        const group = groupOf(s);
        let bucket = groups[groups.length - 1];
        if (!bucket || bucket.group !== group) {
            bucket = { group: group, items: [] };
            groups.push(bucket);
        }
        bucket.items.push(s);
    });
    const body = groups.map((bucket, i) => {
        const divider = i > 0 ? `<span class="synonym-sep">⇆</span> ` : '';
        const label = bucket.group
            ? `<span class="synonym-group">${SYNONYM_GROUP_LABELS[bucket.group] || bucket.group}:</span> `
            : '';
        return `${divider}${label}${bucket.items.map(renderSynonym).join(', ')}`;
    }).join('');
    return `<div class="synonyms"><span class="synonyms-label">→ </span>${body}</div>`;
};

// Collins per-definition idioms and phrases (bilingual dictionaries).
const renderCollinsIdioms = (idioms) => (idioms || []).length === 0 ? '' : `
    <ul class="def-idioms">
        ${(idioms || []).map(idiom => `
            <li>
                <span class="idiom-marker">▪</span>
                <b class="idiom-headword">${idiom.headword}</b>
                ${idiom.translation ? `: ${idiom.translation}` : ''}
                ${idiom.examples && idiom.examples.length > 0 ? `
                    <ul class="def-examples">
                        ${idiom.examples.map(ex => `<li>${ex}</li>`).join('')}
                    </ul>
                ` : ''}
            </li>
        `).join('')}
    </ul>
`;

const renderCollinsPhrases = (phrases) => (phrases || []).length === 0 ? '' : `
    <ul class="def-phrases">
        ${(phrases || []).map(phrase => `
            <li>
                <b class="phrase-headword">${phrase.headword}</b>
                ${phrase.translation ? ` ${phrase.translation}` : ''}
                ${phrase.examples && phrase.examples.length > 0 ? `
                    <ul class="def-examples">
                        ${phrase.examples.map(ex => `<li>${ex}</li>`).join('')}
                    </ul>
                ` : ''}
            </li>
        `).join('')}
    </ul>
`;

// Compare two number-bearing senses by their senseNumber ("1.4", "13").
// Hierarchical page numbering is preserved numerically so cross-nested
// locutions (idioms are interleaved with definitions on diccionari.cat
// pages) come out in the same order the source page lists them.
const senseKey = (s) => (s || '').split('.').map(n => parseInt(n, 10) || 0);
const compareSenses = (a, b) => {
    const ka = senseKey(a.senseNumber);
    const kb = senseKey(b.senseNumber);
    const len = Math.max(ka.length, kb.length);
    for (let i = 0; i < len; i++) {
        const d = (ka[i] || 0) - (kb[i] || 0);
        if (d !== 0) return d;
    }
    return 0;
};

const renderDefinitionBlock = (def) => `
    <div class="definition-row">
        ${def.senseNumber ? `<span class="sense-number">${def.senseNumber}</span> ` : ''}
        ${def.pos ? `<span class="pos">${def.pos}</span> ` : ''}
        ${def.register ? `<span class="register">${def.register}</span> ` : ''}
        ${def.domain ? `<span class="domain">${def.domain}</span> ` : ''}
        ${def.geo ? `<span class="geo">${def.geo}</span> ` : ''}
        ${def.plev ? `<span class="plev">${def.plev}</span> ` : ''}
        ${renderGlosses(def.glosses)}
        ${renderSynonyms(def.synonyms)}
        ${def.antonyms && def.antonyms.length > 0 ? `
            <div class="antonyms">
                <span class="antonyms-label">↛ </span>${def.antonyms.map(a => `<span class="antonym">${a}</span>`).join(', ')}
            </div>
        ` : ''}
        ${renderCollinsIdioms(def.idioms)}
        ${renderCollinsPhrases(def.phrases)}
    </div>
`;

const renderIdiomMeta = (idiom) => `
        ${idiom.senseNumber ? `<span class="sense-number">${idiom.senseNumber}</span> ` : ''}
        ${idiom.register ? `<span class="register">${idiom.register}</span> ` : ''}
        ${idiom.domain ? `<span class="domain">${idiom.domain}</span> ` : ''}
        ${idiom.geo ? `<span class="geo">${idiom.geo}</span> ` : ''}
        ${idiom.plev ? `<span class="plev">${idiom.plev}</span> ` : ''}
`;

const renderIdiomBlock = (idiom) => `
    <div class="definition-row idiom-row">
        ${renderIdiomMeta(idiom)}
        <b class="idiom-name">${idiom.idiom}</b>:
        ${renderGlosses(idiom.glosses)}
    </div>
`;

// Standalone locutions (DLE/EST-style): one section per idiom under its own
// <h2> (one level below the h1 headword), no "Locuciones" heading, no list.
const renderIdiomSection = (idiom) => {
    const meta = renderIdiomMeta(idiom).trim();
    return `
    <section class="idiom">
        <h2 class="idiom-heading">${idiom.idiom}</h2>
        ${meta ? `<div class="idiom-markers">${meta}</div>` : ''}
        ${renderGlosses(idiom.glosses)}
    </section>
`;
};

const template = (word) => {
    const defs = word.definitions || [];
    const idioms = word.idioms || [];

    // diccionari.cat and DIDAC keep locutions interleaved with the senses in
    // the source page (no separate "locuciones" section), so their idioms
    // carry an idiom-level senseNumber. Render them inline in the single
    // numbered list, sorted back into page order. DLE/EST group their senses
    // under one locution header (one Idiom, one gloss per numbered sense, the
    // number on the gloss) and keep the separate per-idiom sections below.
    const numberedIdioms = idioms.some(i => i.senseNumber);
    const senses = numberedIdioms
        ? [...defs, ...idioms].sort(compareSenses)
        : defs;

    // All numbering comes from the originals via `senseNumber` (definition-
    // or gloss-level); the list itself is never auto-numbered.
    return `
    <article>
        <header>
            ${word.dictionary ? `<div class="dictionary-label">${word.dictionary}</div>` : ''}
            <h1 class="${soGenderClass(word.gender)}">${word.mTitle}</h1>
            ${word.pronunciation ? `<div class="pronunciation"><a class="normalx">${word.pronunciation}</a></div>` : ''}
            ${word.conjugation || word.participle ? `
                <div class="morphology">
                    ${word.conjugation ? `<span class="conjugation">conjug. <i>${word.conjugation}</i></span>` : ''}
                    ${word.conjugation && word.participle ? '; ' : ''}
                    ${word.participle ? `<span class="participle">part. <b>${word.participle}</b></span>` : ''}
                </div>
            ` : ''}
        </header>
        ${senses.length > 0 ? `
            <div class="definitions">
                ${senses.map(s => s.idiom ? renderIdiomBlock(s) : renderDefinitionBlock(s)).join('')}
            </div>
        ` : ''}
        ${word.etymology ? `<div class="etymology">${word.etymology}</div>` : ''}
        ${!numberedIdioms && idioms.length > 0 ? `
            ${idioms.map(renderIdiomSection).join('')}
        ` : ''}
    </article>
`;
};

// ---- Homonym page ----
//
// When a JSON dictionary page carries several entries (RAE homographs and
// .sols sub-entries, Collins POS-group homs), every entry's full renderable
// data is attached to the word under `mHomonymEntries` (page order, entry
// included). The renderer draws all entries stacked on one page with a nav
// row above each heading, each entry identified by an in-page anchor
// (`#hom-N`). Each nav row shows the entry that follows it as bold text and
// the others as `#hom-N` links. All labels are anchors (the current one
// self-links) so word.js auto-linking skips them.

// Label each entry; entries with a title that appears more than once get a
// RAE-style ordinal (frente¹, frente², ...) so same-name homographs are
// distinguishable in the nav. On a combined multi-dictionary page (entries
// span more than one distinct `dictionary` label) every label is prefixed
// with its dictionary tag, so a shared word rendered by DLE and EST reads
// "DLE frente¹ | EST frente¹" with ordinals grouped per dictionary.
const homonymLabels = (entries) => {
    const mixed = new Set(entries.map(e => e.dictionary)).size > 1;
    const counts = {};
    entries.forEach(e => {
        const k = e.dictionary + '|' + e.mTitle;
        counts[k] = (counts[k] || 0) + 1;
    });

    const seen = {};
    return entries.map(e => {
        const k = e.dictionary + '|' + e.mTitle;
        const t = e.mTitle;
        const n = (seen[k] = (seen[k] || 0) + 1);
        const prefix = mixed && e.dictionary ? e.dictionary + ' ' : '';
        return { title: prefix + t, ordinal: counts[k] > 1 ? n : '' };
    });
};

const renderHomonymNav = (entries, labels, currentIndex) => `
    <nav class="homonym-nav">
        ${entries.map((e, i) => `
            ${i > 0 ? '<span class="homonym-sep">|</span>' : ''}
            <a class="${i === currentIndex ? 'homonym-current' : 'homonym-link'}"
               href="#hom-${i + 1}">${labels[i].title}${labels[i].ordinal ? `<sup class="homonym-ordinal">${labels[i].ordinal}</sup>` : ''}</a>
        `).join('')}
    </nav>
`;

const pronunciationBlock = (text, className = '') => text
    ? `<div class="pronunciation${className ? ` ${className}` : ''}"><a class="normalx">${text}</a></div>`
    : '';

// CA-EN is the only Catalan dictionary carrying IPA; combined entries tag the
// source dictionary in `ref` ("CA-EN::1") and `dictionary` ("CA-EN"), while a
// plain CA-EN Word carries its tag in `word.dict`.
const isCaEnEntry = (entry) =>
    entry.dictionary === 'CA-EN' || (entry.ref || '').startsWith('CA-EN::');

// Word-page banner pronunciation: the CA-EN IPA from the loaded word (or from
// a CA-EN entry already present in a combined word), shown prominently above
// the dictionary nav/list. Other dictionaries keep their own header
// pronunciation in the entry template.
//
// On a homonym/combined page the banner only carries a CA-EN pronunciation
// all the CA-EN entries agree on (e.g. "taula", "manar"): homographs with
// separate CA-EN articles can differ ("sec¹" /sék/ vs "sec²" /sɛ́k/), and then
// each article keeps its own inline pronunciation instead of a misleading
// single banner. Other dictionaries' pronunciations (GDLC, WCA's differently
// formatted IPA) don't participate in the banner decision.
const pagePronunciation = (word, entries) => {
    const list = entries || [];
    const hasCaEn = word.dict === 'CA-EN' ||
        word.dictionary === 'CA-EN' ||
        list.some(isCaEnEntry);
    if (!hasCaEn) return '';
    if (list.length > 1) {
        const caEnEntries = list.filter(isCaEnEntry);
        const candidates = caEnEntries.length > 0 ? caEnEntries : list;
        const distinct = [...new Set(
            candidates.map(entry => (entry.pronunciation || '').trim()).filter(Boolean)
        )];
        if (distinct.length === 1) return distinct[0];
        if (distinct.length > 1) return '';
        return (word.pronunciation || '').trim();
    }
    const direct = (word.pronunciation || '').trim();
    if (direct) return direct;
    const caEnEntry = list.find(entry =>
        isCaEnEntry(entry) && (entry.pronunciation || '').trim());
    return caEnEntry ? caEnEntry.pronunciation.trim() : '';
};

const renderHomonymPage = (entries, topPron = '') => {
    const labels = homonymLabels(entries);
    const top = pronunciationBlock(topPron, 'page-pronunciation');
    return top + entries.map((entry, i) => {
        const content = topPron && (entry.pronunciation || '').trim() === topPron
            ? { ...entry, pronunciation: '' }
            : entry;
        return `
        <section id="hom-${i + 1}" class="homonym-entry">
            ${renderHomonymNav(entries, labels, i)}
            ${template(content)}
        </section>
    `;
    }).join('');
};

function renderWord(word) {
    const entries = (word.mHomonymEntries && word.mHomonymEntries.length > 1)
        ? word.mHomonymEntries
        : null;
    const topPron = pagePronunciation(word, word.mHomonymEntries);

    if (entries) {
        document.getElementById('content').innerHTML = renderHomonymPage(entries, topPron);
        return;
    }
    const content = topPron && (word.pronunciation || '').trim() === topPron
        ? { ...word, pronunciation: '' }
        : word;
    document.getElementById('content').innerHTML =
        pronunciationBlock(topPron, 'page-pronunciation') + template(content);
}

// ---- Card back ----
//
// Anki cards render a synthetic word carrying only the selected definitions
// and idioms (see Cards.buildCardWord): a single dictionary's selection
// renders as one article via template(), a merge spanning dictionaries
// renders one section per dictionary. There are no homonym nav rows —
// in-page #hom-N anchors are meaningless in Anki — and word.js auto-linking
// is never run on card content.
const renderCardEntry = (entry) => `
    <section class="homonym-entry">
        ${template(entry)}
    </section>
`;

function renderCardWord(word) {
    const entries = (word.mHomonymEntries && word.mHomonymEntries.length > 1)
        ? word.mHomonymEntries
        : null;

    if (!entries) {
        document.getElementById('content').innerHTML = template(word);
        return;
    }

    // A cross-dictionary card keeps the word-level pronunciation (e.g. the
    // CA-EN IPA carried onto a Catalan card) at the very top, above the
    // per-dictionary sections, and drops the identical line from its own
    // section so it appears only once.
    const topPron = (word.pronunciation || '').trim();
    const top = pronunciationBlock(topPron, 'card-pronunciation');
    const sections = entries.map(entry => renderCardEntry(
        topPron && (entry.pronunciation || '').trim() === topPron
            ? { ...entry, pronunciation: '' }
            : entry
    )).join('');
    document.getElementById('content').innerHTML = top + sections;
}

// For Node.js testing
if (typeof module !== 'undefined' && module.exports) {
    module.exports = { renderWord, renderCardWord, GENDERS };
}
