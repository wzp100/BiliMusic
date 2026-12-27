package com.hanversion.bilimusic.android.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanversion.bilimusic.android.core.formatTimecode
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.ui.viewmodel.CommentsUiState
import com.hanversion.bilimusic.android.ui.viewmodel.LyricsController
import com.hanversion.bilimusic.android.ui.viewmodel.LyricsUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsMatchSheet(
    track: Track,
    lyrics: LyricsController,
    state: LyricsUiState,
    onDismiss: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable(track.playbackKey) { mutableStateOf(lyrics.initialQuery(track)) }
    val search = {
        keyboard?.hide()
        lyrics.search(query)
    }
    LaunchedEffect(track.playbackKey) {
        lyrics.openMatch(track)
        if (state.key != track.playbackKey || state.searchedFor != query.trim() || state.searchError != null) lyrics.search(query)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp).imePadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item {
                SectionHeader("歌词匹配", actionLabel = "关闭", onAction = onDismiss)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("曲名或歌手") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = search, enabled = query.isNotBlank()) { Text("搜索") }
                }
            }
            item {
                SectionHeader("B 站官方字幕")
                when {
                    state.loadingOptions -> SheetLoading()
                    state.subtitleOptions.isEmpty() -> SheetHint("当前视频没有可用的官方字幕")
                }
            }
            items(state.subtitleOptions, key = { "sub:${it.id}" }) { option ->
                Text(
                    option.label,
                    color = if (state.result?.sourceId?.endsWith(":${option.id}") == true) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().clickable {
                        lyrics.choose(option)
                        onDismiss()
                    }.padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
            item {
                SectionHeader("网络歌词")
                when {
                    state.searching -> SheetLoading()
                    state.searchError != null -> SheetHint(state.searchError)
                    state.candidates.isEmpty() && state.searchedFor != null -> SheetHint("没有找到匹配结果，试试更短的歌名")
                }
            }
            items(state.candidates, key = { "lyric:${it.id}" }) { candidate ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        lyrics.choose(candidate)
                        onDismiss()
                    }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Artwork(candidate.image, 42.dp)
                    Column(Modifier.weight(1f)) {
                        Text(
                            candidate.trackName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.result?.sourceId == "oiapi:${candidate.id}") MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            listOf(candidate.artistName, candidate.albumName).filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(formatTimecode(candidate.duration), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommentsSheet(state: CommentsUiState, onDismiss: () -> Unit, onRetry: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        SectionHeader(if (state.total > 0) "评论 ${state.total}" else "评论", actionLabel = "关闭", onAction = onDismiss)
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 490.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            when {
                state.loading -> item { SheetLoading() }
                state.error != null -> item {
                    SheetHint(state.error)
                    TextButton(onClick = onRetry) { Text("重试") }
                }
                state.items.isEmpty() -> item { SheetHint("还没有评论") }
                else -> items(state.items, key = { it.id }) { comment ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Artwork(comment.avatar, 34.dp, cornerRadius = 17.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(comment.author, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            SelectionContainer { Text(comment.message, style = MaterialTheme.typography.bodyMedium) }
                            if (comment.like > 0) {
                                Text(
                                    "${comment.like} 赞",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetLoading() {
    Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun SheetHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
