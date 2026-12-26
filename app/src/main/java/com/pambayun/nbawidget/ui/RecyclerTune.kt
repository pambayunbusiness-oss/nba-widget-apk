package com.pambayun.nbawidget.ui

import androidx.recyclerview.widget.RecyclerView

internal object RecyclerTune {
    fun apply(recyclerView: RecyclerView, cacheSize: Int = 18) {
        recyclerView.setHasFixedSize(true)
        recyclerView.setItemViewCacheSize(cacheSize)
    }

    fun stableId(raw: String): Long {
        var hash = 1125899906842597L
        raw.forEach { ch ->
            hash = 31L * hash + ch.code
        }
        return hash
    }
}
