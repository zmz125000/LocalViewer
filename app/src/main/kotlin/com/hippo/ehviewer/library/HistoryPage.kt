package com.hippo.ehviewer.library

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

internal data class HistoryPage<T>(val rows: List<T>, val limit: Int, val hasMore: Boolean)

// Restart collection on database changes so inserts and deletions reset the offset.
internal fun <T> historyPages(
    limits: Flow<Int>,
    load: suspend (limit: Int, offset: Int) -> List<T>,
): Flow<HistoryPage<T>> = flow {
    val rows = ArrayList<T>()
    limits.collect { limit ->
        if (limit <= rows.size) return@collect
        val count = limit - rows.size
        val page = load(count + 1, rows.size)
        rows.addAll(page.take(count))
        emit(HistoryPage(rows.toList(), limit, page.size > count))
    }
}
