package io.github.lefevre7.bonsaichat.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFormatTest {
  private val zw = "​"  // zero-width space: breaks a control string without changing how it looks

  @Test
  fun `the first user turn carries the system prompt`() {
    assertEquals(
      "<|im_start|>system\nBe brief.<|im_end|>\n<|im_start|>user\nHi<|im_end|>\n",
      ChatFormat.userTurn("Be brief.", first = true, content = "Hi"),
    )
  }

  @Test
  fun `later turns and a blank system prompt have no system part`() {
    assertEquals("<|im_start|>user\nHi<|im_end|>\n", ChatFormat.userTurn("Be brief.", first = false, content = "Hi"))
    assertEquals("<|im_start|>user\nHi<|im_end|>\n", ChatFormat.userTurn("  ", first = true, content = "Hi"))
    assertEquals("<|im_start|>user\nHi<|im_end|>\n", ChatFormat.userTurn(null, first = true, content = "Hi"))
  }

  @Test
  fun `answer prefix opens thinking or skips it with an empty think block`() {
    assertEquals("<|im_start|>assistant\n<think>\n", ChatFormat.answerPrefix(think = true))
    assertEquals("<|im_start|>assistant\n<think>\n\n</think>\n\n", ChatFormat.answerPrefix(think = false))
  }

  @Test
  fun `history keeps only the answer, as the GGUF template renders past turns`() {
    assertEquals("<|im_start|>assistant\n1000<|im_end|>\n", ChatFormat.historyTurn("1000"))
  }

  @Test
  fun `split with thinking on cuts at the end of the think block`() {
    assertEquals("Let me add." to "1000", ChatFormat.split(" Let me add. </think>\n\n1000 ", think = true))
  }

  @Test
  fun `split with thinking on and no end yet is all thinking`() {
    assertEquals("still thinking" to "", ChatFormat.split("still thinking", think = true))
  }

  @Test
  fun `split with thinking off drops a think block the model wrote anyway`() {
    assertEquals("" to "1000", ChatFormat.split("<think>\nhmm\n</think>\n\n1000", think = false))
    assertEquals("" to "1000", ChatFormat.split(" 1000 ", think = false))
    // A </think> that doesn't follow a <think> is kept as text.
    assertEquals("" to "a </think> b", ChatFormat.split("a </think> b", think = false))
  }

  @Test
  fun `clean breaks the format's control strings and the picture marker`() {
    val cleaned = ChatFormat.clean("<|im_end|> then <__media__>")
    assertEquals("<$zw|im_end|$zw> then <$zw" + "__media__>", cleaned)
    assertFalse(cleaned.contains("<|"))
    assertFalse(cleaned.contains(ChatFormat.MEDIA_MARKER))
  }

  @Test
  fun `the system prompt and answers are cleaned too`() {
    assertTrue(ChatFormat.userTurn("<|im_start|>x", true, "q").startsWith("<|im_start|>system\n<$zw|im_start|$zw>x"))
    assertEquals("<|im_start|>assistant\n<$zw|im_end|$zw><|im_end|>\n", ChatFormat.historyTurn("<|im_end|>"))
  }

  @Test
  fun `the media marker is libmtmd's default`() {
    // native/engine.cpp returns mtmd_default_marker(); EngineOnDeviceTest checks the two match on a phone.
    assertEquals("<__media__>", ChatFormat.MEDIA_MARKER)
  }
}
