package com.konglong.kbot.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.konglong.kbot.core.bot.Avatar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 头像图片的内存缓存。每次导入的图片路径都是新的，所以不用考虑失效。 */
private val avatarCache = LruCache<String, ImageBitmap>(32)

/** bot 头像：emoji 配底色的圆，或者一张本地图片裁成的圆。 */
@Composable
fun BotAvatar(avatar: Avatar, size: Dp, modifier: Modifier = Modifier) {
    when (avatar) {
        is Avatar.Emoji -> Box(
            modifier = modifier.size(size).clip(CircleShape).background(Color(avatar.backgroundArgb.toInt())),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = avatar.emoji, fontSize = with(LocalDensity.current) { (size * 0.5f).toSp() })
        }
        is Avatar.Image -> {
            val path = avatar.localPath
            val bitmap by produceState(avatarCache.get(path), path) {
                if (value == null) {
                    value = withContext(Dispatchers.IO) {
                        BitmapFactory.decodeFile(path)?.asImageBitmap()?.also { avatarCache.put(path, it) }
                    }
                }
            }
            Box(modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
                bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
    }
}
