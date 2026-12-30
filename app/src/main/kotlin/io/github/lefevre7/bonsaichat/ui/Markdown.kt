package io.github.lefevre7.bonsaichat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

fun copyText(c: Context, text: String) {
  c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Bonsai Chat", text))
}

/**
 * A small Markdown renderer: headings, lists, code blocks with a copy button, **bold**, *italic*,
 * `code`. [style] and [color] apply to the plain text (notes use a small, quieter style).
 */
@Composable
fun Markdown(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified) {
  val blocks = remember(text) { parse(text) }
  val c = LocalContext.current
  Column(modifier) {
    for (b in blocks) when (b) {
      is Block.Code -> Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
          .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).padding(8.dp)
      ) {
        Row(Modifier.fillMaxWidth()) {
          Text(b.lang, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
          TextButton(onClick = { copyText(c, b.code) }) { Text("Copy") }
        }
        SelectionContainer {
          Text(b.code, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.horizontalScroll(rememberScrollState()))
        }
      }
      is Block.Heading -> Text(inline(b.text), style = when (b.level) {
        1 -> MaterialTheme.typography.titleLarge
        2 -> MaterialTheme.typography.titleMedium
        else -> MaterialTheme.typography.titleSmall
      }, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
      is Block.Item -> Row(Modifier.padding(start = (b.indent * 12).dp, top = 1.dp, bottom = 1.dp)) {
        Text(b.bullet, modifier = Modifier.width(22.dp), style = style, color = color)
        SelectionContainer { Text(inline(b.text), style = style, color = color) }
      }
      is Block.Para -> SelectionContainer { Text(inline(b.text), modifier = Modifier.padding(vertical = 3.dp), style = style, color = color) }
      Block.Space -> Spacer(Modifier.padding(2.dp))
    }
  }
}

internal sealed class Block {
  data class Code(val lang: String, val code: String) : Block()
  data class Heading(val level: Int, val text: String) : Block()
  data class Item(val bullet: String, val text: String, val indent: Int) : Block()
  data class Para(val text: String) : Block()
  data object Space : Block()
}

private val heading = Regex("^(#{1,6})\\s+(.*)$")
private val numbered = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
private val bulleted = Regex("^(\\s*)[-*•]\\s+(.*)$")

internal fun parse(text: String): List<Block> {
  val out = mutableListOf<Block>()
  val lines = text.lines()
  var i = 0
  val para = StringBuilder()
  fun flush() {
    if (para.isNotEmpty()) out += Block.Para(para.toString().trim())
    para.clear()
  }
  while (i < lines.size) {
    val line = lines[i]
    val t = line.trim()
    when {
      t.startsWith("```") -> {
        flush()
        val lang = t.removePrefix("```").trim()
        val code = StringBuilder()
        i++
        while (i < lines.size && !lines[i].trim().startsWith("```")) {
          code.append(lines[i]).append('\n')
          i++
        }
        out += Block.Code(lang, code.toString().trimEnd())
      }
      heading.matches(t) -> {  // "# Title"; "#hashtag" or "#include" stays text
        flush()
        val m = heading.find(t)!!
        out += Block.Heading(m.groupValues[1].length, m.groupValues[2].trim())
      }
      numbered.matches(line) -> {
        flush()
        val m = numbered.find(line)!!
        out += Block.Item("${m.groupValues[2]}.", m.groupValues[3], m.groupValues[1].length / 2)
      }
      bulleted.matches(line) -> {
        flush()
        val m = bulleted.find(line)!!
        out += Block.Item("•", m.groupValues[2], m.groupValues[1].length / 2)
      }
      t.isEmpty() -> {
        flush()
        if (out.isNotEmpty() && out.last() != Block.Space) out += Block.Space
      }
      else -> {
        if (para.isNotEmpty()) para.append('\n')
        para.append(line)
      }
    }
    i++
  }
  flush()
  return out
}

/** **bold**, *italic*, `code`. */
internal fun inline(s: String): AnnotatedString = buildAnnotatedString {
  var i = 0
  while (i < s.length) {
    when {
      s.startsWith("**", i) && s.indexOf("**", i + 2) > i + 2 -> {
        val end = s.indexOf("**", i + 2)
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.substring(i + 2, end)) }
        i = end + 2
      }
      s[i] == '`' && s.indexOf('`', i + 1) > i -> {
        val end = s.indexOf('`', i + 1)
        withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0x22888888))) {
          append(s.substring(i + 1, end))
        }
        i = end + 1
      }
      s[i] == '*' && i + 1 < s.length && s[i + 1] != ' ' && s.indexOf('*', i + 1) > i + 1 -> {
        val end = s.indexOf('*', i + 1)
        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(s.substring(i + 1, end)) }
        i = end + 1
      }
      else -> {
        append(s[i])
        i++
      }
    }
  }
}
