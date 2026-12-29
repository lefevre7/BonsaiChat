package io.github.lefevre7.bonsaichat.engine

/** One sampler set. PrismML's recommendations are the defaults; the penalty window is 64 tokens. */
data class SamplerSettings(
  val temperature: Float,
  val topP: Float,
  val topK: Int,
  val minP: Float,
  val presencePenalty: Float,
  val repetitionPenalty: Float,
  val penaltyLastN: Int,
) {
  companion object {
    /** Thinking off: temperature 0.7, top-p 0.8, top-k 20, min-p 0, presence 1.5, repetition 1.0. */
    val PRISM_PLAIN = SamplerSettings(0.7f, 0.8f, 20, 0.0f, 1.5f, 1.0f, 64)
    /** Thinking on: temperature 1.0, top-p 0.95, top-k 20, min-p 0, presence 1.0, repetition 1.0. */
    val PRISM_THINKING = SamplerSettings(1.0f, 0.95f, 20, 0.0f, 1.0f, 1.0f, 64)
  }
}
