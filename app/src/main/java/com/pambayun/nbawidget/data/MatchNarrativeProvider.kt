package com.pambayun.nbawidget.data

/**
 * Read-only source of a verified match narrative for one eventId.
 * Implementations must fail silently (return null) when they have no usable data.
 */
interface MatchNarrativeProvider {
    val id: String
    suspend fun load(request: MatchNarrativeRequest): MatchNarrative?
}
