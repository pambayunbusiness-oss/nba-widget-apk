package com.pambayun.nbawidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Fallback chain for Share Match Card narratives:
 * cache -> secondary JSON/RSS/editorial -> ESPN facts -> deterministic local builder.
 * Always runs off the UI thread and never throws to the caller.
 */
object MatchNarrativeResolver {

    const val TOTAL_TIMEOUT_MS = 5200L

    private val cacheProvider = CachedMatchNarrativeProvider()
    private val secondaryProvider = SecondaryMatchNarrativeProvider()
    private val espnProvider = EspnMatchNarrativeProvider()
    private val deterministicBuilder = DeterministicMatchNarrativeBuilder()

    suspend fun resolve(request: MatchNarrativeRequest): MatchNarrative = withContext(Dispatchers.IO) {
        val cached = runCatching { cacheProvider.load(request) }.getOrNull()
        if (cached != null && cached.isUsable()) {
            val completedCache = completeFourBlocks(cached, request)
            if (isShareReady(completedCache)) return@withContext completedCache
        }

        val resolved = withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
            firstUsable(request, secondaryProvider)
                ?: firstUsable(request, espnProvider)
        } ?: deterministicBuilder.build(request)

        val sanitized = MatchNarrativeGuardrails.sanitize(resolved, request)
            ?: MatchNarrativeGuardrails.sanitize(deterministicBuilder.build(request), request)
            ?: deterministicBuilder.build(request)
        val completed = completeFourBlocks(sanitized, request)

        if (completed.source != cacheProvider.id) {
            runCatching {
                MatchNarrativeCache.write(request.context.applicationContext, completed)
            }
        }
        completed
    }

    private suspend fun firstUsable(
        request: MatchNarrativeRequest,
        provider: MatchNarrativeProvider
    ): MatchNarrative? {
        val loaded = runCatching { provider.load(request) }.getOrNull() ?: return null
        val sanitized = MatchNarrativeGuardrails.sanitize(loaded, request) ?: return null
        return sanitized.takeIf { it.isUsable() }
    }

    private fun completeFourBlocks(
        narrative: MatchNarrative,
        request: MatchNarrativeRequest
    ): MatchNarrative {
        val fallback = deterministicBuilder.build(request)
        val indonesianBlocks = narrative.blocks.filter {
            it.text.isNotBlank() && MatchNarrativeGuardrails.looksIndonesian(it.text)
        }
        val merged = MatchNarrativeBlockId.values().map { id ->
            indonesianBlocks.firstOrNull { it.id == id }
                ?: fallback.blocks.first { it.id == id }
        }
        return narrative.copy(
            blocks = merged,
            verified = true,
            evidenceCorpus = listOf(narrative.evidenceCorpus, fallback.evidenceCorpus)
                .filter { it.isNotBlank() }
                .joinToString(" ")
        )
    }

    private fun isShareReady(narrative: MatchNarrative): Boolean {
        return narrative.verified &&
            narrative.orderedBlocks().size == 4 &&
            narrative.blocks.all { MatchNarrativeGuardrails.looksIndonesian(it.text) }
    }
}
