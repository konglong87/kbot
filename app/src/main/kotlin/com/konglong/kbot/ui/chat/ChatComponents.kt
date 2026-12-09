package com.konglong.kbot.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.konglong.kbot.R
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.confirm.ConfirmationRequest
import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.model.ContentBlock
import com.konglong.kbot.ui.chat.markdown.MarkdownText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.Base64

// ---------- 头像 ----------

@Composable
fun ChatAvatar(avatar: Avatar?, name: String, size: androidx.compose.ui.unit.Dp = 36.dp) {
    when (avatar) {
        is Avatar.Emoji -> Box(
            Modifier.size(size).clip(CircleShape).background(Color(avatar.backgroundArgb.toInt())),
            contentAlignment = Alignment.Center,
        ) { Text(avatar.emoji, fontSize = (size.value * 0.5f).sp) }

        is Avatar.Image -> {
            val bitmap by produceState<ImageBitmap?>(null, avatar.localPath) {
                value = withContext(Dispatchers.IO) {
                    runCatching { BitmapFactory.decodeFile(File(avatar.localPath).path)?.asImageBitmap() }.getOrNull()
                }
            }
            bitmap?.let {
                androidx.compose.foundation.Image(it, name, Modifier.size(size).clip(CircleShape), contentScale = ContentScale.Crop)
            } ?: InitialAvatar(name, size)
        }

        null -> InitialAvatar(name, size)
    }
}

@Composable
private fun InitialAvatar(name: String, size: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) { Text(name.take(1), color = MaterialTheme.colorScheme.onSecondaryContainer, fontWeight = FontWeight.Bold) }
}

// ---------- 图片 ----------

/** 解码 Base64 图片，最长边按需降采样，避免截图撑爆内存。 */
@Composable
fun Base64Image(image: ContentBlock.Image, modifier: Modifier = Modifier, maxEdge: Int = 1024, contentScale: ContentScale = ContentScale.Fit) {
    val bitmap by produceState<ImageBitmap?>(null, image.base64) {
        value = withContext(Dispatchers.Default) { decodeBase64Image(image.base64, maxEdge) }
    }
    val bmp = bitmap
    if (bmp == null) Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant))
    else androidx.compose.foundation.Image(bmp, stringResource(R.string.chat_image_alt), modifier, contentScale = contentScale)
}

private fun decodeBase64Image(base64: String, maxEdge: Int): ImageBitmap? = try {
    val bytes = Base64.getMimeDecoder().decode(base64)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
} catch (_: Exception) {
    null
}

/** 点开看大图。 */
@Composable
fun ImageViewerDialog(image: ContentBlock.Image, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Base64Image(image, Modifier.fillMaxWidth().clickable(onClick = onDismiss), maxEdge = 2048)
    }
}

@Composable
fun ClickableImage(image: ContentBlock.Image, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Base64Image(image, modifier.clip(RoundedCornerShape(8.dp)).clickable { open = true })
    if (open) ImageViewerDialog(image) { open = false }
}

// ---------- 消息气泡 ----------

@Composable
fun UserBubble(item: ChatItem.User) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item.images.forEach { ClickableImage(it, Modifier.heightIn(max = 220.dp)) }
                if (item.text.isNotEmpty()) SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodyLarge) }
            }
        }
    }
}

@Composable
fun AssistantBubble(text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
            modifier = Modifier.widthIn(max = 340.dp),
        ) {
            SelectionContainer { MarkdownText(text, Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) }
        }
    }
}

@Composable
fun ThinkingRow() {
    Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.chat_thinking), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------- 工具卡片 ----------

private val prettyJson = Json { prettyPrint = true }
private const val MAX_RESULT_CHARS = 2000

/** [live] 为 true 表示 session 还在运行，没有结果的步骤是正在执行；否则是被中断了。 */
@Composable
fun ToolGroupCard(group: ChatItem.ToolGroup, live: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val running = live && group.steps.any { it.result == null }
    val failed = group.steps.any { it.result?.isError == true }
    val last = group.steps.last()

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Filled.Build, null, Modifier.size(18.dp), tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (running) R.string.chat_tool_group_running else R.string.chat_tool_group_title, group.steps.size) +
                            if (failed) stringResource(R.string.chat_tool_group_failed_suffix) else "",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    if (!expanded) {
                        Text(
                            last.result?.preview?.takeIf { it.isNotBlank() } ?: last.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    stringResource(if (expanded) R.string.chat_collapse else R.string.chat_expand),
                    Modifier.size(20.dp),
                )
            }
            AnimatedVisibility(expanded) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    group.steps.forEach { ToolStepRow(it, live) }
                }
            }
        }
    }
}

@Composable
private fun ToolStepRow(step: ToolStep, live: Boolean) {
    var open by remember { mutableStateOf(false) }
    val result = step.result
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                result == null && live -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                result == null -> Icon(Icons.Filled.Error, stringResource(R.string.chat_tool_interrupted), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
                result.isError -> Icon(Icons.Filled.Error, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                else -> Icon(Icons.Filled.CheckCircle, null, Modifier.size(16.dp), tint = Color(0xFF2E7D32))
            }
            Text(step.summary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            Text(
                step.result?.preview.orEmpty(),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AnimatedVisibility(open) {
            SelectionContainer {
                Column(Modifier.padding(start = 24.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (step.input.isNotEmpty()) {
                        DetailLabel(R.string.chat_tool_params)
                        MonoText(remember(step.input) { prettyJson.encodeToString(JsonObject.serializer(), step.input) })
                    }
                    DetailLabel(R.string.chat_tool_result)
                    when {
                        result == null -> if (!live) Text(stringResource(R.string.chat_tool_interrupted), style = MaterialTheme.typography.bodySmall)
                        result.text.isBlank() && result.images.isEmpty() -> Text(stringResource(R.string.chat_tool_no_result), style = MaterialTheme.typography.bodySmall)
                        else -> {
                            if (result.text.isNotBlank()) {
                                MonoText(
                                    if (result.text.length > MAX_RESULT_CHARS) result.text.take(MAX_RESULT_CHARS) + "\n" + stringResource(R.string.chat_tool_truncated)
                                    else result.text,
                                    color = if (result.isError) MaterialTheme.colorScheme.error else Color.Unspecified,
                                )
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                result.images.forEach { ClickableImage(it, Modifier.heightIn(max = 240.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailLabel(res: Int) {
    Text(stringResource(res), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
}

@Composable
private fun MonoText(text: String, color: Color = Color.Unspecified) {
    Text(text, color = color, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp))
}

// ---------- 确认卡片 ----------

@Composable
fun ConfirmationCard(request: ConfirmationRequest, onApprove: () -> Unit, onDeny: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(
                    when (request.kind) {
                        SensitiveKind.PAYMENT -> R.string.chat_confirm_title_payment
                        SensitiveKind.SEND_MESSAGE -> R.string.chat_confirm_title_send_message
                        SensitiveKind.DELETE -> R.string.chat_confirm_title_delete
                        SensitiveKind.PERMISSION -> R.string.chat_confirm_title_permission
                        SensitiveKind.ACCOUNT -> R.string.chat_confirm_title_account
                        SensitiveKind.OTHER -> R.string.chat_confirm_title_other
                    },
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(request.summary, style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinedButton(onClick = onDeny) { Text(stringResource(R.string.chat_confirm_deny)) }
                Button(onClick = onApprove) { Text(stringResource(R.string.chat_confirm_approve)) }
            }
        }
    }
}
