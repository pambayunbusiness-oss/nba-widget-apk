package com.pambayun.nbawidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * First fallback: verified narrative already stored for this eventId + score signature.
 */
class CachedMatchNarrativeProvider : MatchNarrativeProvider {
    override val id: String = "cache"

    override suspend fun load(request: MatchNarrativeRequest): MatchNarrative? =
        withContext(Dispatchers.IO) {
            MatchNarrativeCache.read(
                request.context.applicationContext,
                request.eventId,
                request.signature()
            )
        }
}
