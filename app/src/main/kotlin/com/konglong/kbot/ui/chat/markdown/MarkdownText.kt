package com.konglong.kbot.ui.chat.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 把一段 Markdown 画成 Compose。解析结果按文本缓存，流式输出时每次只重新解析当前这条。 */
@Composable
fun MarkdownText(source: String, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val blocks = remember(source) { MarkdownParser.parse(source) }
    val styles = InlineStyles(
        link = MaterialTheme.colorScheme.primary,
        codeBackground = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { BlockView(it, styles, color) }
    }
}

@Composable
private fun BlockView(block: MdBlock, styles: InlineStyles, color: Color) {
    val typography = MaterialTheme.typography
    when (block) {
        is MdBlock.Heading -> Text(
            block.content.toAnnotatedString(styles),
            color = color,
            style = when (block.level) {
                1 -> typography.titleLarge
                2 -> typography.titleMedium
                else -> typography.titleSmall
            }.copy(fontWeight = FontWeight.Bold),
        )

        is MdBlock.Paragraph -> Text(block.content.toAnnotatedString(styles), color = color, style = typography.bodyLarge)

        is MdBlock.CodeBlock -> Box(
            Modifier.background(styles.codeBackground, RoundedCornerShape(8.dp)).padding(10.dp).horizontalScroll(rememberScrollState()),
        ) {
            Text(block.code, color = color, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp))
        }

        is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(color.copy(alpha = 0.35f), RoundedCornerShape(2.dp)))
            Column(Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                block.blocks.forEach { BlockView(it, styles, color.copy(alpha = 0.8f)) }
            }
        }

        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            block.items.forEach { item ->
                Row(Modifier.padding(start = (item.depth * 16).dp)) {
                    Text(item.marker, color = color, style = typography.bodyLarge, modifier = Modifier.widthIn(min = 20.dp))
                    Text(item.content.toAnnotatedString(styles), color = color, style = typography.bodyLarge)
                }
            }
        }

        is MdBlock.Table -> TableView(block, styles, color)

        MdBlock.Rule -> HorizontalDivider(color = color.copy(alpha = 0.3f))
    }
}

@Composable
private fun TableView(table: MdBlock.Table, styles: InlineStyles, color: Color) {
    val border = color.copy(alpha = 0.25f)
    Column(Modifier.horizontalScroll(rememberScrollState()).border(1.dp, border, RoundedCornerShape(6.dp))) {
        (listOf(table.header) + table.rows).forEachIndexed { rowIndex, row ->
            Row(if (rowIndex == 0) Modifier.background(styles.codeBackground) else Modifier) {
                row.forEachIndexed { col, cell ->
                    Text(
                        cell.toAnnotatedString(styles),
                        modifier = Modifier.width(120.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                        color = color,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (rowIndex == 0) FontWeight.Bold else FontWeight.Normal),
                        textAlign = when (table.aligns.getOrNull(col)) {
                            MdAlign.CENTER -> TextAlign.Center
                            MdAlign.END -> TextAlign.End
                            else -> TextAlign.Start
                        },
                    )
                }
            }
            if (rowIndex < table.rows.size) HorizontalDivider(color = border)
        }
    }
}

class InlineStyles(val link: Color, val codeBackground: Color)

fun List<MdInline>.toAnnotatedString(styles: InlineStyles): AnnotatedString = buildAnnotatedString { append(this@toAnnotatedString, styles) }

private fun AnnotatedString.Builder.append(inlines: List<MdInline>, styles: InlineStyles) {
    inlines.forEach { node ->
        when (node) {
            is MdInline.Text -> append(node.text)
            is MdInline.Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = styles.codeBackground, fontSize = 13.sp)) { append(node.text) }
            is MdInline.Strong -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(node.children, styles) }
            is MdInline.Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(node.children, styles) }
            is MdInline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(node.children, styles) }
            is MdInline.Link -> withLink(
                LinkAnnotation.Url(node.url, TextLinkStyles(SpanStyle(color = styles.link, textDecoration = TextDecoration.Underline))),
            ) { append(node.children, styles) }
        }
    }
}
