package com.odeeby.app.ui.database

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * The frame every browser uses: a search box, an optional back row, the list,
 * and a footer that says what is on screen and offers the next page.
 *
 * Keeping it in one place is what makes the four browsers behave the same, and
 * it is where the "bounded page" rule is visible to the user.
 */
@Composable
fun BrowserFrame(
    header: BrowserHeader,
    page: PagedList<*>,
    onLoadMore: (() -> Unit)?,
    emptyText: String,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            header.onBack?.let { TextButton(onClick = it) { Text("Back") } }
            Text(header.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (header.loading) {
                CircularProgressIndicator(modifier = Modifier.padding(4.dp), strokeWidth = 2.dp)
            }
        }
        OutlinedTextField(
            value = header.query,
            onValueChange = header.onQueryChange,
            label = { Text(header.queryLabel) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        header.problem?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (page.items.isEmpty() && !header.loading) {
                item { Text(emptyText, style = MaterialTheme.typography.bodySmall) }
            }
            content()
            if (page.hasMore && onLoadMore != null) {
                item {
                    TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) {
                        Text("Load 100 more (${page.items.size} of ${page.total} shown)")
                    }
                }
            }
        }
    }
}

/**
 * The title bar, search box and problem line of a browser.
 *
 * Grouped into one object so [BrowserFrame] stays within the parameter limit
 * that the project's detekt configuration enforces.
 */
data class BrowserHeader(
    val title: String,
    val onBack: (() -> Unit)?,
    val query: String,
    val onQueryChange: (String) -> Unit,
    val queryLabel: String,
    val loading: Boolean,
    val problem: String?,
)

/** A card with a title, a monospace detail line and an optional action row. */
@Composable
fun ReferenceCard(
    title: String,
    subtitle: String,
    monospace: String? = null,
    onClick: (() -> Unit)? = null,
    actions: @Composable (() -> Unit)? = null,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth())
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall)
            monospace?.let {
                Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                onClick?.let { TextButton(onClick = it) { Text("Open") } }
                actions?.invoke()
            }
        }
    }
}

/** A row of single-choice chips, used for the DTC source and language filters. */
@Composable
fun <T> FilterChipRow(
    label: String,
    options: List<T>,
    selected: T?,
    text: (T) -> String,
    onSelect: (T?) -> Unit,
) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text("Any") })
            options.take(MAX_CHIPS).forEach { option ->
                FilterChip(
                    selected = selected == option,
                    onClick = { onSelect(if (selected == option) null else option) },
                    label = { Text(text(option)) },
                )
            }
        }
    }
}

/** Longest chip row worth drawing; the search box covers the rest. */
private const val MAX_CHIPS = 8
