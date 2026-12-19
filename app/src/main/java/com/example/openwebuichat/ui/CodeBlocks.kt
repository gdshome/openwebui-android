package com.example.openwebuichat.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A piece of a reply: ordinary markdown, or a fenced ``` code block. */
sealed interface ReplySegment {
    data class Markdown(val text: String) : ReplySegment
    data class Code(val language: String, val code: String) : ReplySegment
}

private val fenceStart = Regex("^(\\s*)(`{3,}|~{3,})\\s*([^\\s`]*).*$")

/**
 * Splits markdown into text and fenced code blocks. A block still being streamed
 * (no closing fence yet) is shown as code straight away.
 */
fun splitCodeBlocks(markdown: String): List<ReplySegment> {
    val segments = ArrayList<ReplySegment>()
    val text = StringBuilder()
    val lines = markdown.lines()
    var i = 0
    while (i < lines.size) {
        val open = fenceStart.matchEntire(lines[i])
        if (open == null) {
            text.append(lines[i]).append('\n')
            i++
            continue
        }
        if (text.isNotBlank()) segments += ReplySegment.Markdown(text.toString().trimEnd())
        text.setLength(0)

        val indent = open.groupValues[1].length
        val fence = open.groupValues[2]
        val language = open.groupValues[3]
        val code = StringBuilder()
        i++
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.length >= fence.length && trimmed.all { it == fence[0] }) { i++; break }
            // Remove the fence's own indentation (code blocks inside list items).
            val strip = line.takeWhile { it == ' ' }.length.coerceAtMost(indent)
            code.append(line.substring(strip)).append('\n')
            i++
        }
        segments += ReplySegment.Code(language, code.toString().trimEnd('\n'))
    }
    if (text.isNotBlank()) segments += ReplySegment.Markdown(text.toString().trimEnd())
    return segments
}

/**
 * A reply: markdown text with code blocks drawn as separate panels. Once [complete] (not still
 * streaming), Mermaid blocks are drawn as diagrams and HTML/SVG blocks get a Preview button.
 */
@Composable
fun ReplyContent(markdown: String, modifier: Modifier = Modifier, complete: Boolean = true) {
    val segments = remember(markdown) { splitCodeBlocks(markdown) }
    Column(modifier) {
        segments.forEachIndexed { index, segment ->
            val spacing = if (index == 0) 0.dp else 8.dp
            when (segment) {
                is ReplySegment.Markdown -> MarkdownText(segment.text, Modifier.fillMaxWidth().padding(top = spacing))
                is ReplySegment.Code -> when {
                    complete && segment.language.equals("mermaid", ignoreCase = true) ->
                        MermaidBlock(segment.code, Modifier.padding(top = spacing))
                    else -> CodeBlock(
                        segment.language,
                        segment.code,
                        Modifier.padding(top = spacing),
                        canPreview = complete && isPreviewable(segment.language, segment.code),
                    )
                }
            }
        }
    }
}

@Composable
fun CodeBlock(language: String, code: String, modifier: Modifier = Modifier, canPreview: Boolean = false) {
    var previewOpen by remember { mutableStateOf(false) }
    if (previewOpen) HtmlPreviewDialog(language, code, onDismiss = { previewOpen = false })
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val highlighted = remember(code, language, dark) { highlight(code, language, dark) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    language.ifBlank { "code" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                if (canPreview) {
                    TextButton(onClick = { previewOpen = true }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(" Preview", style = MaterialTheme.typography.labelMedium)
                    }
                }
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(code))
                    // Android 13+ shows its own "copied" confirmation.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Icon(CopyIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  Copy", style = MaterialTheme.typography.labelMedium)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SelectionContainer {
                Text(
                    text = highlighted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    softWrap = false,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp),
                )
            }
        }
    }
}

// ---------- Syntax colouring ----------
// A small, language-agnostic highlighter: comments, strings, numbers and common keywords.

private val hashCommentLanguages = setOf(
    "python", "py", "bash", "sh", "shell", "zsh", "fish", "console", "yaml", "yml", "toml", "ruby", "rb",
    "r", "perl", "pl", "powershell", "ps1", "dockerfile", "docker", "makefile", "make", "nix", "ini",
    "conf", "properties", "elixir", "ex", "julia", "coffee", "nginx", "graphql", "gql",
)
private val dashCommentLanguages = setOf("sql", "mysql", "postgresql", "psql", "sqlite", "lua", "haskell", "hs", "ada", "elm")
private val caseInsensitiveLanguages = setOf("sql", "mysql", "postgresql", "psql", "sqlite", "vb", "vbnet", "pascal")

private val keywords = (
    "abstract and as assert async await break case catch class const continue crate def default defer del " +
        "delete do done elif else elsif end enum esac except export extends extern false fi final finally fn " +
        "for foreach from fun func function go goto if impl implements import in include instanceof interface " +
        "is lambda let loop match mod module mut namespace new nil none not null object of or override package " +
        "pass private protected pub public raise readonly record ref return sealed select self static struct " +
        "super switch then this throw throws trait true try type typeof union unless unsafe until use using val " +
        "var void when where while with yield int long float double bool boolean char string str byte short " +
        "uint usize i32 i64 u8 u32 u64 f32 f64 None True False NULL undefined echo local declare " +
        "from where join left right inner outer on group by order having limit insert into values update set " +
        "create table drop alter index primary key foreign references distinct union all"
    ).split(" ").toSet()

private fun tokenPattern(language: String): Regex {
    val lang = language.lowercase()
    val comments = buildList {
        when {
            lang in hashCommentLanguages -> add("#[^\\n]*")
            lang in dashCommentLanguages -> add("--[^\\n]*")
            else -> { add("//[^\\n]*"); add("/\\*[\\s\\S]*?\\*/") }
        }
        if (lang in setOf("html", "xml", "svg", "vue", "markdown", "md")) add("<!--[\\s\\S]*?-->")
    }.joinToString("|")
    val strings = "\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`(?:\\\\.|[^`\\\\])*`"
    val numbers = "\\b(?:0x[0-9a-fA-F]+|\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\b"
    val words = "\\b[A-Za-z_][A-Za-z0-9_]*\\b"
    return Regex("($comments)|($strings)|($numbers)|($words)")
}

private fun highlight(code: String, language: String, dark: Boolean): AnnotatedString {
    val keyword = SpanStyle(color = if (dark) Color(0xFFC4B5FD) else Color(0xFF7C3AED))
    val string = SpanStyle(color = if (dark) Color(0xFF86EFAC) else Color(0xFF15803D))
    val comment = SpanStyle(color = if (dark) Color(0xFF9CA3AF) else Color(0xFF6B7280), fontStyle = FontStyle.Italic)
    val number = SpanStyle(color = if (dark) Color(0xFFFCD34D) else Color(0xFFB45309))
    val ignoreCase = language.lowercase() in caseInsensitiveLanguages

    // Very long blocks are shown plain to keep scrolling smooth.
    if (code.length > 30_000) return AnnotatedString(code)

    return buildAnnotatedString {
        append(code)
        for (match in tokenPattern(language).findAll(code)) {
            val range = match.range
            val style = when {
                match.groups[1] != null -> comment
                match.groups[2] != null -> string
                match.groups[3] != null -> number
                else -> {
                    val word = if (ignoreCase) match.value.lowercase() else match.value
                    if (word in keywords) keyword else null
                }
            } ?: continue
            addStyle(style, range.first, range.last + 1)
        }
    }
}
