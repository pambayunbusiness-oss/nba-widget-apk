package com.pambayun.nbawidget.data

import android.content.Context
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Memory + per-eventId JSON cache of verified Share Match Card narratives.
 * Disk writes go through [AtomicFiles] so a crash cannot leave a truncated file.
 */
internal object MatchNarrativeCache {

    private val memory = LruCache<String, MatchNarrative>(32)

    fun read(context: Context, eventId: String, signature: String): MatchNarrative? {
        if (eventId.isBlank()) return null
        memory.get(eventId)?.let { cached ->
            if (cached.signature == signature && cached.isUsable()) return cached
        }
        val json = AtomicFiles.readText(file(context, eventId)) ?: return null
        val parsed = parse(json) ?: return null
        if (parsed.eventId != eventId || parsed.signature != signature || !parsed.isUsable()) return null
        memory.put(eventId, parsed)
        return parsed
    }

    fun write(context: Context, narrative: MatchNarrative) {
        if (!narrative.isUsable() || narrative.eventId.isBlank()) return
        memory.put(narrative.eventId, narrative)
        AtomicFiles.writeText(file(context, narrative.eventId), toJson(narrative))
    }

    private fun file(context: Context, eventId: String): File {
        val dir = File(context.filesDir, "football_cache/narratives").apply { mkdirs() }
        val safeId = eventId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64)
        return File(dir, "$safeId.json")
    }

    private fun toJson(narrative: MatchNarrative): String {
        val blocks = JSONArray()
        narrative.blocks.forEach { block ->
            blocks.put(
                JSONObject()
                    .put("id", block.id.name)
                    .put("text", block.text)
            )
        }
        return JSONObject()
            .put("eventId", narrative.eventId)
            .put("source", narrative.source)
            .put("signature", narrative.signature)
            .put("verified", narrative.verified)
            .put("evidenceCorpus", narrative.evidenceCorpus)
            .put("blocks", blocks)
            .toString()
    }

    private fun parse(json: String): MatchNarrative? {
        return runCatching {
            val root = JSONObject(json)
            val blocksArr = root.optJSONArray("blocks") ?: JSONArray()
            val blocks = mutableListOf<MatchNarrativeBlock>()
            for (i in 0 until blocksArr.length()) {
                val obj = blocksArr.optJSONObject(i) ?: continue
                val id = runCatching {
                    MatchNarrativeBlockId.valueOf(obj.optString("id"))
                }.getOrNull() ?: continue
                val text = obj.optString("text").trim()
                if (text.isNotBlank()) blocks.add(MatchNarrativeBlock(id, text))
            }
            MatchNarrative(
                eventId = root.optString("eventId").trim(),
                source = root.optString("source").trim().ifBlank { "cache" },
                signature = root.optString("signature").trim(),
                verified = root.optBoolean("verified", false),
                blocks = blocks,
                evidenceCorpus = root.optString("evidenceCorpus")
            )
        }.getOrNull()
    }
}
