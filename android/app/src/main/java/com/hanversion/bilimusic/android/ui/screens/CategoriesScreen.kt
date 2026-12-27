package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanversion.bilimusic.android.data.musicCategories
import com.hanversion.bilimusic.android.ui.components.PageHeading
import com.hanversion.bilimusic.android.ui.components.SectionHeader

private fun categoryIcon(symbol: String) = when (symbol) {
    "opticaldisc.fill" -> Icons.Rounded.Album
    "sparkles" -> Icons.Rounded.AutoAwesome
    "headphones" -> Icons.Rounded.Headphones
    "guitars.fill", "guitars" -> Icons.Rounded.MusicNote
    "mic.fill" -> Icons.Rounded.Mic
    "radio.fill" -> Icons.Rounded.Radio
    "wand.and.stars" -> Icons.Rounded.AutoFixHigh
    "pianokeys" -> Icons.Rounded.Piano
    "waveform.path" -> Icons.Rounded.GraphicEq
    "leaf.fill" -> Icons.Rounded.Eco
    "waveform" -> Icons.Rounded.Equalizer
    else -> Icons.Rounded.LibraryMusic
}

@Composable
fun CategoriesScreen(onSearch: (String) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(142.dp),
        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                PageHeading("分类", eyebrow = "音乐分类")
                Text(
                    "选择分类，直接搜索相关音乐视频。",
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SectionHeader("常见分类", icon = Icons.Rounded.GridView)
            }
        }
        items(musicCategories, key = { it.label }) { category ->
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier.fillMaxWidth().padding(7.dp).clip(shape)
                    .background(Brush.linearGradient(category.palette.map { Color(0xFF000000 or it.toLong(16)) }))
                    .border(0.6.dp, Color.White.copy(alpha = 0.2f), shape)
                    .clickable { onSearch(category.keyword) }
                    .heightIn(min = 108.dp).padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Icon(categoryIcon(category.symbol), contentDescription = null, modifier = Modifier.size(24.dp), tint = Color.White)
                Text(category.label, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
