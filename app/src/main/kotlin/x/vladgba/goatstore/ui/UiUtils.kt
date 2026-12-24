package x.vladgba.goatstore.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.Html
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import x.vladgba.goatstore.core.Http

private val htmlTagRegex = Regex(
    "<(/?)(p|br|div|span|a|b|strong|i|em|u|ul|ol|li|h[1-6]|code|pre|blockquote)\\b[^>]*>",
    RegexOption.IGNORE_CASE,
)

fun cleanHtmlText(raw: String): String {
    if (raw.isBlank()) return ""
    return Html.fromHtml(raw, Html.FROM_HTML_MODE_COMPACT)
        .toString()
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val marker: String, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class CodeBlock(val code: String) : MdBlock
    data object Divider : MdBlock
}

private fun parseMarkdownBlocks(text: String): List<MdBlock> {
    val lines = text.replace("\r\n", "\n").lines()
    val blocks = mutableListOf<MdBlock>()
    val para = mutableListOf<String>()
    var inCode = false
    val codeBuf = mutableListOf<String>()

    fun flushPara() {
        if (para.isNotEmpty()) {
            blocks.add(MdBlock.Paragraph(para.joinToString("\n").trim()))
            para.clear()
        }
    }

    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            flushPara()
            if (inCode) {
                blocks.add(MdBlock.CodeBlock(codeBuf.joinToString("\n").trimEnd()))
                codeBuf.clear()
                inCode = false
            } else {
                inCode = true
            }
            continue
        }
        if (inCode) {
            codeBuf.add(line)
            continue
        }
        if (trimmed.isEmpty()) {
            flushPara()
            continue
        }
        if (trimmed.matches(Regex("^(-{3,}|\\*{3,}|_{3,})$"))) {
            flushPara()
            blocks.add(MdBlock.Divider)
            continue
        }
        val headingMatch = Regex("^(#{1,6})\\s+(.+)$").matchEntire(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks.add(MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim()))
            continue
        }
        if (trimmed.startsWith(">")) {
            flushPara()
            blocks.add(MdBlock.Quote(trimmed.removePrefix(">").trim()))
            continue
        }
        val bulletMatch = Regex("^[-*+]\\s+(.+)$").matchEntire(trimmed)
        if (bulletMatch != null) {
            flushPara()
            blocks.add(MdBlock.Bullet("•", bulletMatch.groupValues[1].trim()))
            continue
        }
        val orderedMatch = Regex("^(\\d+\\.)\\s+(.+)$").matchEntire(trimmed)
        if (orderedMatch != null) {
            flushPara()
            blocks.add(MdBlock.Bullet(orderedMatch.groupValues[1], orderedMatch.groupValues[2].trim()))
            continue
        }
        para.add(trimmed)
    }
    if (inCode && codeBuf.isNotEmpty()) {
        blocks.add(MdBlock.CodeBlock(codeBuf.joinToString("\n").trimEnd()))
    }
    flushPara()
    return blocks
}

private val inlineTokenRegex = Regex(
    "(\\[([^\\]]+)\\]\\((https?://[^\\s)]+)\\))" +
        "|(`([^`]+)`)" +
        "|(\\*\\*\\*([^*]+)\\*\\*\\*|___([^_]+)___)" +
        "|(\\*\\*([^*]+)\\*\\*|__([^_]+)__)" +
        "|(\\*([^*\\n]+)\\*|_([^_\\n]+)_)" +
        "|(~~([^~]+)~~)" +
        "|(https?://[^\\s<>()]+)",
)

private fun buildMarkdownAnnotatedString(
    text: String,
    linkColor: Color,
    codeBgColor: Color,
): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    for (m in inlineTokenRegex.findAll(text)) {
        if (m.range.first > cursor) {
            append(text.substring(cursor, m.range.first))
        }
        when {
            m.groups[1] != null -> {
                val label = m.groupValues[2]
                val url = m.groupValues[3]
                val link = LinkAnnotation.Url(
                    url = url,
                    styles = TextLinkStyles(
                        style = SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                        ),
                    ),
                )
                pushLink(link)
                append(label)
                pop()
            }
            m.groups[4] != null -> {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBgColor,
                        fontSize = 11.sp,
                    ),
                )
                append(m.groupValues[5])
                pop()
            }
            m.groups[6] != null -> {
                val content = m.groupValues[7].ifEmpty { m.groupValues[8] }
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic))
                append(content)
                pop()
            }
            m.groups[9] != null -> {
                val content = m.groupValues[10].ifEmpty { m.groupValues[11] }
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(content)
                pop()
            }
            m.groups[12] != null -> {
                val content = m.groupValues[13].ifEmpty { m.groupValues[14] }
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(content)
                pop()
            }
            m.groups[15] != null -> {
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                append(m.groupValues[16])
                pop()
            }
            m.groups[17] != null -> {
                val url = m.groupValues[17]
                val link = LinkAnnotation.Url(
                    url = url,
                    styles = TextLinkStyles(
                        style = SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                        ),
                    ),
                )
                pushLink(link)
                append(url)
                pop()
            }
        }
        cursor = m.range.last + 1
    }
    if (cursor < text.length) {
        append(text.substring(cursor))
    }
}

@Composable
fun RichDescriptionText(
    raw: String,
    modifier: Modifier = Modifier,
) {
    val prepared = remember(raw) {
        val clipped = raw.take(4000).trim()
        if (clipped.isEmpty()) {
            ""
        } else if (htmlTagRegex.containsMatchIn(clipped)) {
            cleanHtmlText(clipped)
        } else {
            clipped
        }
    }
    if (prepared.isEmpty()) return

    val blocks = remember(prepared) { parseMarkdownBlocks(prepared) }
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val bodyStyle = MaterialTheme.typography.bodySmall

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleMedium
                        2 -> MaterialTheme.typography.titleSmall
                        else -> MaterialTheme.typography.labelLarge
                    }.copy(fontWeight = FontWeight.SemiBold)
                    Text(
                        text = buildMarkdownAnnotatedString(block.text, linkColor, codeBg),
                        style = style,
                    )
                }
                is MdBlock.Paragraph -> {
                    Text(
                        text = buildMarkdownAnnotatedString(block.text, linkColor, codeBg),
                        style = bodyStyle,
                    )
                }
                is MdBlock.Bullet -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = block.marker,
                            style = bodyStyle,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = buildMarkdownAnnotatedString(block.text, linkColor, codeBg),
                            style = bodyStyle,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MdBlock.Quote -> {
                    Text(
                        text = buildMarkdownAnnotatedString(block.text, linkColor, codeBg),
                        style = bodyStyle.copy(fontStyle = FontStyle.Italic),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                is MdBlock.CodeBlock -> {
                    Text(
                        text = block.code,
                        style = bodyStyle.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(codeBg)
                            .padding(8.dp),
                    )
                }
                MdBlock.Divider -> {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return ""
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format("%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format("%.2f GB", gb)
}

private val iconCache = LruCache<String, ImageBitmap>(120)

@Composable
fun RemoteAppIcon(
    url: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember(url) { mutableStateOf(if (url.isNotBlank()) iconCache.get(url) else null) }

    LaunchedEffect(url) {
        if (url.isBlank() || bitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = runCatching { Http.withStream(url) { s, _ -> s.readBytes() } }.getOrNull() ?: return@runCatching null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
        if (loaded != null) {
            iconCache.put(url, loaded)
            bitmap = loaded
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier.background(MaterialTheme.colorScheme.secondaryContainer),
        ) {
            Text(
                text = label.trim().firstOrNull()?.uppercase() ?: "?",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

fun openSiteUrl(context: Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
