package dev.entangle.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.entangle.app.domain.LibraryDocument
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun HistoryScreen(
    documents: List<LibraryDocument>,
    onOpen: (LibraryDocument) -> Unit,
    onLibrary: () -> Unit,
) {
    val books = remember(documents) { documents.filter { it.lastReadAt != null }.sortedByDescending { it.lastReadAt } }
    val dates = remember { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault()) }
    val bottomBarClearance = LocalEntangleBottomBarPadding.current
    LazyColumn(
        Modifier.fillMaxSize().testTag("readingHistory"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp + bottomBarClearance),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("Reading history", style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Serif)) }
        if (books.isEmpty()) {
            item {
                Text("Books you open will appear here with your last reading position.")
                TextButton(onClick = onLibrary) { Text("Open library") }
            }
        }
        items(books, key = { it.id }) { book ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onOpen(book) }
                        .testTag("history-${book.id}"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(56.dp)) { BookCover(book) }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            EntangleFormatting.readableBookTitle(book.title),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val position = if (book.mediaType == "application/pdf") "Page" else "Passage"
                        val whenRead = runCatching { dates.format(Instant.parse(book.lastReadAt)) }.getOrNull()
                        Text(
                            listOfNotNull("$position ${book.pageIndex + 1}", whenRead).joinToString(" · "),
                            style = EntangleMonoTextStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
