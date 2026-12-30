package io.github.lefevre7.bonsaichat.ui

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParseTest {
  @Test
  fun `headings, paragraphs, lists and code blocks`() {
    val text = "# Title\n\nSome *text* here.\nNext line.\n\n- one\n  - two\n1. first\n2) second\n```kotlin\nval x = 1\n```"
    assertEquals(
      listOf(
        Block.Heading(1, "Title"),
        Block.Space,
        Block.Para("Some *text* here.\nNext line."),
        Block.Space,
        Block.Item("•", "one", 0),
        Block.Item("•", "two", 1),
        Block.Item("1.", "first", 0),
        Block.Item("2.", "second", 0),
        Block.Code("kotlin", "val x = 1"),
      ),
      parse(text),
    )
  }

  @Test
  fun `heading levels and an unclosed code block`() {
    assertEquals(
      listOf(Block.Heading(3, "Small"), Block.Code("", "a\nb")),
      parse("### Small\n```\na\nb"),
    )
  }

  @Test
  fun `blank lines collapse into one space and a star word is not a bullet`() {
    assertEquals(listOf(Block.Para("*Note* this")), parse("\n\n*Note* this"))
    assertEquals(listOf(Block.Para("a"), Block.Space, Block.Para("b")), parse("a\n\n\n\nb"))
  }

  @Test
  fun `bold, italic and code inside a line`() {
    val s = inline("**bold** and *it* and `code`")
    assertEquals("bold and it and code", s.text)
    val spans = s.spanStyles.map { Triple(it.start, it.end, it.item) }
    assertEquals(3, spans.size)
    assertEquals(0 to 4, spans[0].first to spans[0].second)
    assertEquals(FontWeight.Bold, spans[0].third.fontWeight)
    assertEquals(9 to 11, spans[1].first to spans[1].second)
    assertEquals(FontStyle.Italic, spans[1].third.fontStyle)
    assertEquals(16 to 20, spans[2].first to spans[2].second)
    assertEquals(FontFamily.Monospace, spans[2].third.fontFamily)
  }

  @Test
  fun `stars and backticks that don't pair stay as written`() {
    for (s in listOf("2 * 3 * 4", "**unclosed", "`a", "a*")) {
      val out = inline(s)
      assertEquals(s, out.text)
      assertTrue(s, out.spanStyles.isEmpty())
    }
  }

  @Test
  fun `only a hash with a space makes a heading`() {
    assertEquals(listOf(Block.Para("#hashtag and #include <stdio.h>")), parse("#hashtag and #include <stdio.h>"))
    assertEquals(listOf(Block.Heading(6, "Six")), parse("###### Six"))
    assertEquals(listOf(Block.Para("####### seven")), parse("####### seven"))
  }
}
