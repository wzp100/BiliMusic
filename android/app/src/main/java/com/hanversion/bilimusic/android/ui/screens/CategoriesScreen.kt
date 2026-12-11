package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 分类入口：点击后直接进入对应搜索。 */
private val Categories = listOf(
    "经典", "流行", "Jpop", "Kpop", "摇滚", "说唱", "英文", "日文",
    "二次元", "纯音乐", "古风", "民谣", "爵士",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(onSearch: (String) -> Unit) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("分类") }) },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 150.dp),
            modifier = Modifier.padding(padding),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(Categories) { category ->
                ListItem(
                    headlineContent = { Text(category, style = MaterialTheme.typography.titleMedium) },
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.GridView,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    modifier = Modifier.clickable { onSearch(category) },
                    tonalElevation = 2.dp,
                )
            }
        }
    }
}
