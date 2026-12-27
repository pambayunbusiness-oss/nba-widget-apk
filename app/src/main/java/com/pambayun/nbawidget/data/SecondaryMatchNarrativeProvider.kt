package com.pambayun.nbawidget.data

import com.pambayun.nbawidget.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.util.Locale

/**
 * Configured secondary sources: optional repo JSON, ESPN editorial recap, then BBC Sport RSS.
 * Parsing is defensive and bounded by a short timeout; mismatches fall through silently.
 */
class SecondaryMatchNarrativeProvider : MatchNarrativeProvider {
    override val id: String = "secondary"

    override suspend fun load(request: MatchNarrativeRequest): MatchNarrative? =
        withTimeoutOrNull(SECONDARY_TIMEOUT_MS) {
            loadRepoJson(request)
                ?: loadEspnEditorial(request)
                ?: loadBbcRss(request)
        }

    private suspend fun loadRepoJson(request: MatchNarrativeRequest): MatchNarrative? {
        val url = "${BuildConfig.FEED_BASE_URL}football_narratives/${request.eventId}.json"
        val body = MatchNarrativeHttp.getText(url) ?: return null
        request.session.secondaryJson = body
        return withContext(Dispatchers.Default) { parseRepoJson(body, request) }
    }

    private suspend fun loadEspnEditorial(request: MatchNarrativeRequest): MatchNarrative? {
        val json = request.session.espnSummaryJson ?: fetchEspnSummary(request)?.also {
            request.session.espnSummaryJson = it
        } ?: return null
        return withContext(Dispatchers.Default) { parseEspnEditorial(json, request) }
    }

    private suspend fun loadBbcRss(request: MatchNarrativeRequest): MatchNarrative? {
        val feedUrl = bbcFeedUrl(request.leagueKey) ?: return null
        val xml = request.session.rssXml ?: MatchNarrativeHttp.getText(feedUrl)?.also {
            request.session.rssXml = it
        } ?: return null
        return withContext(Dispatchers.Default) { parseBbcRss(xml, request) }
    }

    private suspend fun fetchEspnSummary(request: MatchNarrativeRequest): String? {
        val slug = espnSlug(request.leagueKey)
        val url = "https://site.api.espn.com/apis/site/v2/sports/soccer/$slug/summary?event=${request.eventId}"
        return MatchNarrativeHttp.getText(url)
    }

    private fun parseRepoJson(body: String, request: MatchNarrativeRequest): MatchNarrative? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val eventId = root.optString("eventId").ifBlank { root.optString("event_id") }
        if (eventId.isNotBlank() && eventId != request.eventId) return null
        val blocks = parseBlocks(root.optJSONArray("blocks")).ifEmpty {
            blocksFromNamedFields(root)
        }
        if (blocks.isEmpty()) {
            val summary = firstClean(root, "summary", "narrative", "recap", "description")
            if (summary.isBlank() || !mentionsMatch(summary, request)) return null
            return narrativeFromPlainText(summary, request, source = id, corpus = body)
        }
        return MatchNarrative(
            eventId = request.eventId,
            source = id,
            signature = request.signature(),
            verified = true,
            blocks = blocks,
            evidenceCorpus = body
        )
    }

    private fun parseEspnEditorial(json: String, request: MatchNarrativeRequest): MatchNarrative? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val headerId = root.optJSONObject("header")?.optString("id").orEmpty()
        if (headerId.isNotBlank() && headerId != request.eventId) return null
        val article = root.optJSONObject("article") ?: return null
        val headline = article.optString("headline").trim()
        val description = article.optString("description").trim()
        val story = stripHtml(article.optString("story"))
        val corpus = listOf(headline, description, story).filter { it.isNotBlank() }.joinToString(" ")
        if (corpus.isBlank() || !mentionsMatch(corpus, request)) return null

        val paragraphs = story.split(Regex("""\n+"""))
            .map { it.trim() }
            .filter { it.length >= 40 }
        val opening = description.ifBlank { paragraphs.firstOrNull().orEmpty() }.ifBlank { headline }
        val turning = paragraphs.firstOrNull { para ->
            para != opening && mentionsTurningPoint(para)
        } ?: paragraphs.getOrNull(1)
        val pressure = paragraphs.firstOrNull { mentionsPressure(it) }
        val outcome = paragraphs.lastOrNull { mentionsOutcome(it) }
            ?: description.takeIf { mentionsOutcome(it) }

        val blocks = mutableListOf<MatchNarrativeBlock>()
        addBlock(blocks, MatchNarrativeBlockId.OPENING, opening)
        addBlock(blocks, MatchNarrativeBlockId.TURNING_POINT, turning)
        addBlock(blocks, MatchNarrativeBlockId.PRESSURE, pressure)
        addBlock(blocks, MatchNarrativeBlockId.OUTCOME, outcome)
        if (blocks.isEmpty()) return null
        return MatchNarrative(
            eventId = request.eventId,
            source = "espn-editorial",
            signature = request.signature(),
            verified = true,
            blocks = blocks,
            evidenceCorpus = corpus
        )
    }

    private fun parseBbcRss(xml: String, request: MatchNarrativeRequest): MatchNarrative? {
        val items = parseRssItems(xml)
        val match = items.firstOrNull { item ->
            val blob = "${item.title} ${item.description}"
            mentionsMatch(blob, request) && looksLikeMatchReport(blob, request)
        } ?: return null
        val corpus = "${match.title}. ${match.description}"
        return narrativeFromPlainText(corpus, request, source = "bbc-rss", corpus = corpus)
    }

    private fun narrativeFromPlainText(
        text: String,
        request: MatchNarrativeRequest,
        source: String,
        corpus: String
    ): MatchNarrative? {
        val sentences = text.replace('\n', ' ')
            .split(Regex("""(?<=[.!?])\s+"""))
            .map { it.trim() }
            .filter { it.length >= 24 }
        if (sentences.isEmpty()) return null
        val blocks = mutableListOf<MatchNarrativeBlock>()
        addBlock(blocks, MatchNarrativeBlockId.OPENING, sentences.first())
        addBlock(
            blocks,
            MatchNarrativeBlockId.TURNING_POINT,
            sentences.firstOrNull { mentionsTurningPoint(it) && it != sentences.first() }
        )
        addBlock(blocks, MatchNarrativeBlockId.PRESSURE, sentences.firstOrNull { mentionsPressure(it) })
        addBlock(
            blocks,
            MatchNarrativeBlockId.OUTCOME,
            sentences.lastOrNull { mentionsOutcome(it) } ?: sentences.lastOrNull()
        )
        if (blocks.isEmpty()) return null
        return MatchNarrative(
            eventId = request.eventId,
            source = source,
            signature = request.signature(),
            verified = true,
            blocks = blocks.distinctBy { it.text },
            evidenceCorpus = corpus
        )
    }

    private fun parseBlocks(arr: JSONArray?): List<MatchNarrativeBlock> {
        if (arr == null) return emptyList()
        val out = mutableListOf<MatchNarrativeBlock>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = parseBlockId(firstClean(obj, "id", "type", "title")) ?: continue
            val text = firstClean(obj, "text", "body", "summary")
            if (text.isNotBlank()) out.add(MatchNarrativeBlock(id, text))
        }
        return out
    }

    private fun blocksFromNamedFields(root: JSONObject): List<MatchNarrativeBlock> {
        val mapping = listOf(
            MatchNarrativeBlockId.OPENING to arrayOf("opening", "pembuka", "babakPertama", "babak_pertama", "firstHalf"),
            MatchNarrativeBlockId.TURNING_POINT to arrayOf("turningPoint", "turning_point", "respons", "tactical", "duel"),
            MatchNarrativeBlockId.PRESSURE to arrayOf("pressure", "crucial", "tekanan", "momen", "decisive"),
            MatchNarrativeBlockId.OUTCOME to arrayOf("outcome", "result", "hasil", "standings", "dampak", "konteks")
        )
        return mapping.mapNotNull { (id, keys) ->
            val text = firstClean(root, *keys)
            if (text.isBlank()) null else MatchNarrativeBlock(id, text)
        }
    }

    private fun parseBlockId(raw: String): MatchNarrativeBlockId? {
        val key = raw.trim().lowercase(Locale.US)
        return when {
            key.contains("open") || key.contains("pembuka") || key.contains("babak") ||
                key.contains("first") -> MatchNarrativeBlockId.OPENING
            key.contains("press") || key.contains("crucial") || key.contains("tekanan") ||
                key.contains("krusial") || key.contains("penentu") ||
                (key.contains("momen") && !key.contains("pertandingan")) -> MatchNarrativeBlockId.PRESSURE
            key.contains("turn") || key.contains("respons") || key.contains("balik") ||
                key.contains("taktis") || key.contains("duel") || key.contains("saling") ->
                MatchNarrativeBlockId.TURNING_POINT
            key.contains("out") || key.contains("hasil") || key.contains("klasemen") ||
                key.contains("dampak") || key.contains("konteks") -> MatchNarrativeBlockId.OUTCOME
            else -> runCatching { MatchNarrativeBlockId.valueOf(raw.trim().uppercase(Locale.US)) }.getOrNull()
        }
    }

    private fun parseRssItems(xml: String): List<RssItem> {
        return runCatching {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = false
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))
            val items = mutableListOf<RssItem>()
            var event = parser.eventType
            var inItem = false
            var currentTag = ""
            var title = ""
            var description = ""
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        currentTag = parser.name.orEmpty()
                        if (currentTag.equals("item", ignoreCase = true)) {
                            inItem = true
                            title = ""
                            description = ""
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        if (inItem) {
                            val value = parser.text.orEmpty().trim()
                            if (value.isNotBlank()) {
                                when {
                                    currentTag.equals("title", true) -> title = value
                                    currentTag.equals("description", true) -> description = value
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name.equals("item", ignoreCase = true) && inItem) {
                            if (title.isNotBlank() || description.isNotBlank()) {
                                items.add(RssItem(stripHtml(title), stripHtml(description)))
                            }
                            inItem = false
                        }
                        currentTag = ""
                    }
                }
                event = parser.next()
            }
            items
        }.getOrDefault(emptyList())
    }

    private fun mentionsMatch(text: String, request: MatchNarrativeRequest): Boolean {
        val hay = FootballMatchEvents.normalizePlayerToken(text)
        return teamMentioned(hay, request.homeName, request.homeCode, request.resolvedDetail?.home) &&
            teamMentioned(hay, request.awayName, request.awayCode, request.resolvedDetail?.away)
    }

    private fun teamMentioned(
        hay: String,
        name: String,
        code: String,
        team: FootballTeamInfo?
    ): Boolean {
        val aliases = linkedSetOf(
            name,
            code,
            team?.name.orEmpty(),
            team?.shortName.orEmpty(),
            team?.code.orEmpty()
        )
        aliases += extraAliases(name, team?.shortName.orEmpty(), code)
        return aliases
            .map { FootballMatchEvents.normalizePlayerToken(it) }
            .filter { it.length >= 3 }
            .any { hay.contains(it) }
    }

    private fun extraAliases(name: String, shortName: String, code: String): Set<String> {
        val key = FootballMatchEvents.normalizePlayerToken("$name $shortName $code")
        return when {
            key.contains("manchester united") || code.equals("MAN", true) ->
                setOf("man utd", "man united", "manchester united")
            key.contains("manchester city") || code.equals("MCI", true) || code.equals("MNC", true) ->
                setOf("man city", "manchester city")
            key.contains("tottenham") -> setOf("spurs", "tottenham")
            key.contains("wolverhampton") || key.contains("wolves") -> setOf("wolves", "wolverhampton")
            else -> emptySet()
        }
    }

    private fun looksLikeMatchReport(text: String, request: MatchNarrativeRequest): Boolean {
        val hay = text.lowercase(Locale.US)
        val score = "${request.homeScore}-${request.awayScore}"
        val altScore = "${request.homeScore} ${request.awayScore}"
        if (hay.contains(score) || hay.contains(altScore)) return true
        return listOf("beat", "defeat", "draw", "win", "won", "lost", "held").any { hay.contains(it) }
    }

    private fun mentionsTurningPoint(text: String): Boolean {
        val hay = text.lowercase(Locale.US)
        return listOf(
            "equalis", "comeback", "penalty", "penalti", "red card", "kartu merah",
            "lead", "ungg", "response", "respond", "fight back", "fightback"
        ).any { hay.contains(it) }
    }

    private fun mentionsPressure(text: String): Boolean {
        val hay = text.lowercase(Locale.US)
        return listOf(
            "post", "crossbar", "woodwork", "saved", "save", "pressure", "late",
            "tiang", "mistar", "var", "missed", "wood work"
        ).any { hay.contains(it) }
    }

    private fun mentionsOutcome(text: String): Boolean {
        val hay = text.lowercase(Locale.US)
        return listOf(
            "win", "won", "defeat", "draw", "bottom", "top", "place", "rank",
            "klasemen", "peringkat", "victory", "beat"
        ).any { hay.contains(it) }
    }

    private fun addBlock(
        blocks: MutableList<MatchNarrativeBlock>,
        id: MatchNarrativeBlockId,
        text: String?
    ) {
        val clean = text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (clean.isBlank()) return
        if (blocks.any { it.id == id }) return
        blocks.add(MatchNarrativeBlock(id, clean))
    }

    private fun firstClean(obj: JSONObject, vararg keys: String): String {
        keys.forEach { key ->
            val value = obj.optString(key).trim()
            if (value.isNotBlank() && !value.equals("null", true)) return value
        }
        return ""
    }

    private fun stripHtml(raw: String): String {
        return raw.replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun bbcFeedUrl(leagueKey: String): String? {
        val key = leagueKey.trim().lowercase()
        if (key == "uel" || key.contains("europa")) {
            return "https://feeds.bbci.co.uk/sport/football/europa-league/rss.xml"
        }
        return when (FootballLeague.fromKey(leagueKey)) {
            FootballLeague.EPL -> "https://feeds.bbci.co.uk/sport/football/premier-league/rss.xml"
            FootballLeague.SERIE_A -> "https://feeds.bbci.co.uk/sport/football/italian-serie-a/rss.xml"
            FootballLeague.UCL -> "https://feeds.bbci.co.uk/sport/football/champions-league/rss.xml"
        }
    }

    private data class RssItem(val title: String, val description: String)

    companion object {
        const val SECONDARY_TIMEOUT_MS = 2800L
        private fun espnSlug(leagueKey: String): String {
            val key = leagueKey.trim().lowercase()
            if (key == "uel" || key.contains("europa")) return "uefa.europa"
            return FootballLeague.fromKey(leagueKey).slug
        }
    }
}
