package com.hanversion.bilimusic.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hanversion.bilimusic.android.ui.theme.BiliPink

internal val BoxWithConstraintsScope.isWideLayout: Boolean
    get() = maxWidth >= 780.dp || (maxWidth >= 540.dp && maxWidth > maxHeight)

internal enum class HeroTone(val colors: List<Color>) {
    Pink(listOf(BiliPink, Color(0xFFFF9EC1), Color(0xFF7C5CFC))),
    Blue(listOf(Color(0xFF00AEEC), Color(0xFF6FD3FF), Color(0xFF3B6BFF))),
    Purple(listOf(Color(0xFF7C5CFC), Color(0xFFB08CFF), BiliPink)),
    Red(listOf(Color(0xFFF53F3F), Color(0xFFFF8A6B), BiliPink)),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MusicHero(
    eyebrow: String,
    title: String,
    subtitle: String,
    tone: HeroTone,
    image: String? = null,
    action: String? = null,
    actionIcon: ImageVector = Icons.Rounded.PlayArrow,
    onAction: (() -> Unit)? = null,
    secondaryAction: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(24.dp)
    val compact = LocalWindowInfo.current.containerSize.height < with(LocalDensity.current) { 620.dp.roundToPx() }
    val shadow = tone.colors.first().copy(alpha = 0.38f)
    Box(
        Modifier.padding(horizontal = 16.dp, vertical = if (compact) 8.dp else 14.dp)
            .fillMaxWidth().heightIn(min = if (compact) 142.dp else 218.dp)
            .shadow(16.dp, shape, ambientColor = shadow, spotColor = shadow)
            .background(Brush.linearGradient(tone.colors))
            .border(0.6.dp, Color.White.copy(alpha = 0.24f), shape),
        contentAlignment = Alignment.BottomStart,
    ) {
        if (!image.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(image).size(80).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize().blur(26.dp).alpha(0.18f),
            )
        }
        Box(
            Modifier.matchParentSize()
                .background(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent), center = Offset.Zero))
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.18f)))),
        )
        Column(
            Modifier.padding(horizontal = if (compact) 16.dp else 24.dp, vertical = if (compact) 12.dp else 23.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
        ) {
            Text(
                eyebrow.uppercase(),
                color = Color.White.copy(alpha = 0.9f),
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                letterSpacing = 1.6.sp,
                lineHeight = 15.sp,
            )
            Text(
                title,
                modifier = Modifier.semantics { heading() },
                color = Color.White,
                fontWeight = FontWeight.ExtraBold,
                fontSize = if (compact) 26.sp else 34.sp,
                lineHeight = if (compact) 32.sp else 41.sp,
            )
            Text(
                subtitle,
                modifier = Modifier.widthIn(max = 560.dp),
                style = TextStyle(lineBreak = LineBreak.Heading),
                color = Color.White.copy(alpha = 0.96f),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (action != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onAction?.invoke() },
                        enabled = onAction != null,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BiliPink,
                            contentColor = Color.White,
                            disabledContainerColor = Color.White.copy(alpha = 0.18f),
                            disabledContentColor = Color.White.copy(alpha = 0.75f),
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                    ) {
                        Icon(actionIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(action, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                    secondaryAction?.invoke()
                }
            }
        }
    }
}

@Composable
internal fun PageHeading(
    title: String,
    eyebrow: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (eyebrow != null) Text(
                eyebrow.uppercase(),
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                letterSpacing = 1.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                title,
                modifier = Modifier.semantics { heading() },
                fontSize = 32.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        actions()
    }
}

@Composable
internal fun SegmentedPicker(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .selectableGroup().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().height(36.dp).background(colors.surfaceVariant, CircleShape))
            Row(Modifier.padding(horizontal = 2.dp)) {
                labels.forEachIndexed { index, label ->
                    val active = index == selected
                    Box(
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            .clip(CircleShape).selectable(
                                selected = active,
                                role = Role.Tab,
                                onClick = { onSelect(index) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (active) Box(
                            Modifier.fillMaxWidth().height(32.dp).shadow(1.dp, CircleShape).background(colors.surface),
                        )
                        Text(
                            label,
                            color = colors.onSurface,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
