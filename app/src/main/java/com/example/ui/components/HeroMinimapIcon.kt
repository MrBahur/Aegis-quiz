package com.example.ui.components

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.dota.HeroMinimapIcons
import com.example.ui.theme.IvoryPrimary
import java.util.concurrent.ConcurrentHashMap

private val decodedIcons = ConcurrentHashMap<String, ImageBitmap>()

private fun loadHeroIcon(assets: AssetManager, heroId: String?): ImageBitmap? {
    if (heroId == null) return null
    decodedIcons[heroId]?.let { return it }
    val bytes = HeroMinimapIcons.readBytes(assets, heroId) ?: return null
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() ?: return null
    decodedIcons[heroId] = bitmap
    return bitmap
}

/**
 * A hero's Dota 2 minimap icon, centered in a rounded badge. Falls back to the hero's initials
 * when the hero is unknown or has no bundled icon. Decorative: callers show the hero name next to it.
 */
@Composable
fun HeroMinimapIcon(
    heroId: String?,
    heroName: String,
    modifier: Modifier = Modifier,
    badgeSize: Dp = 40.dp,
    iconSize: Dp = 32.dp,
    background: Color = Color.Black.copy(alpha = 0.28f)
) {
    val assets = LocalContext.current.assets
    val bitmap = remember(heroId) { loadHeroIcon(assets, heroId) }
    Box(
        modifier = modifier
            .size(badgeSize)
            .clip(RoundedCornerShape(badgeSize / 4))
            .background(background),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.size(iconSize)
            )
        } else {
            Text(
                text = HeroMinimapIcons.initials(heroName),
                color = IvoryPrimary,
                fontWeight = FontWeight.ExtraBold,
                fontSize = (iconSize.value * 0.42f).sp,
                maxLines = 1
            )
        }
    }
}
