package com.hippo.ehviewer.ui.main

import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.Composable

// SMB servers can return the same mangled name for distinct files. Keep each row
// and its original path, while giving Compose a unique key for every occurrence.
internal fun <T> browseItemKeys(rows: List<T>, key: (T) -> String): List<String> {
    val occurrences = HashMap<String, Int>()
    return rows.map { row ->
        val base = key(row)
        val occurrence = occurrences.getOrDefault(base, 0)
        occurrences[base] = occurrence + 1
        if (occurrence == 0) base else "$base\u0000$occurrence"
    }
}

internal fun <T> LazyGridScope.browseItemsIndexed(
    rows: List<T>,
    key: (T) -> String,
    content: @Composable LazyGridItemScope.(Int, T) -> Unit,
) {
    val keys = browseItemKeys(rows, key)
    items(rows.size, key = keys::get) { index -> content(index, rows[index]) }
}

internal fun <T> LazyGridScope.browseItems(
    rows: List<T>,
    key: (T) -> String,
    content: @Composable LazyGridItemScope.(T) -> Unit,
) {
    browseItemsIndexed(rows, key) { _, row -> content(row) }
}
