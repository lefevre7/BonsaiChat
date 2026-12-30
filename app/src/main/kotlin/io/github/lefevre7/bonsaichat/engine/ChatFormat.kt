package io.github.lefevre7.bonsaichat.engine

/**
 * Bonsai 2's chat format (Qwen3.5 ChatML), matching the chat template inside PrismML's GGUF:
 *  - system:    <|im_start|>system\n…<|im_end|>\n
 *  - user:      <|im_start|>user\n…<|im_end|>\n   (images: one media marker each)
 *  - answering: <|im_start|>assistant\n<think>\n\n</think>\n\n   (thinking off)
 *               <|im_start|>assistant\n<think>\n                    (thinking on)
 *  - history:   <|im_start|>assistant\n<answer><|im_end|>\n       (past answers have no thinking)
 *
 * The app appends turns to the model's memory instead of re-reading the whole chat. After each
 * answer it restores the memory from before the answering prefix and appends the answer in its
 * history form, so the model's memory always matches what the template would render.
 */
object ChatFormat {
  /** New chats' system prompt (owner, 2026-12-30). Settings can change it; each chat keeps its own. */
  const val DEFAULT_SYSTEM = "You are Bonsai, a 1 bit derivative of Qwen3.5, developed by PrismML, and a helpful assistant."

  /** The default before 0.3.1: a saved prompt still equal to it becomes [DEFAULT_SYSTEM]. */
  const val OLD_DEFAULT_SYSTEM = "You are a helpful assistant."

  /** libmtmd's default media marker (mtmd_default_marker()): one per picture in a user turn. */
  const val MEDIA_MARKER = "<__media__>"

  fun userTurn(system: String?, first: Boolean, content: String): String = buildString {
    if (first && !system.isNullOrBlank()) append("<|im_start|>system\n").append(clean(system)).append("<|im_end|>\n")
    append("<|im_start|>user\n").append(content).append("<|im_end|>\n")
  }

  fun answerPrefix(think: Boolean): String =
    "<|im_start|>assistant\n" + if (think) "<think>\n" else "<think>\n\n</think>\n\n"

  fun historyTurn(answer: String): String = "<|im_start|>assistant\n${clean(answer)}<|im_end|>\n"

  /** Splits a written reply into (thinking, answer). With thinking on, the reply starts inside <think>. */
  fun split(raw: String, think: Boolean): Pair<String, String> {
    if (!think) return "" to stripThink(raw).trim()
    val end = raw.indexOf("</think>")
    return if (end < 0) raw.trim() to "" else raw.substring(0, end).trim() to raw.substring(end + 8).trim()
  }

  private fun stripThink(s: String): String {
    val end = s.indexOf("</think>")
    return if (s.trimStart().startsWith("<think>") && end >= 0) s.substring(end + 8) else s
  }

  /**
   * User text and file contents must not contain the format's control strings: llama.cpp reads
   * <|im_start|> and friends as special tokens, and the media marker as an image slot.
   */
  fun clean(text: String): String =
    text.replace("<|", "<​|").replace("|>", "|​>")
      .replace(MEDIA_MARKER, MEDIA_MARKER.replace("<", "<​"))
}
