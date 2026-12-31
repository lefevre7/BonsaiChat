package io.github.lefevre7.bonsaichat.data

import android.content.Context
import androidx.core.content.edit
import io.github.lefevre7.bonsaichat.engine.ChatFormat
import io.github.lefevre7.bonsaichat.engine.SamplerSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** "Faster" rearranges the weights at load (about 2–3× faster on the phone's CPU, ~25% more weight memory). */
enum class SpeedMode(val label: String) {
  AUTO("Auto: Faster when there's room"),
  FASTER("Faster"),
  LESS_MEMORY("Less memory"),
}

/** KV cache choices (owner's answers 9, 10 and 25: 4-bit whenever possible). */
enum class KvChoice(val k: String, val v: String, val label: String, val note: String) {
  Q4("q4_0", "q4_0", "4-bit", "smallest; recalls facts at 100K"),
  Q8K_Q4V("q8_0", "q4_0", "8-bit keys, 4-bit values", "closer to full precision, 44% more memory"),
  Q8("q8_0", "q8_0", "8-bit", "nearly full precision, about twice the memory of 4-bit");

  companion object {
    fun of(k: String, v: String) = entries.firstOrNull { it.k == k && it.v == v } ?: Q4
  }
}

data class AppSettings(
  val speedMode: SpeedMode = SpeedMode.AUTO,
  val kv: KvChoice = KvChoice.Q4,
  val imageReader: Boolean = true,
  val imageTokens: Int = 512,
  val systemPrompt: String = ChatFormat.DEFAULT_SYSTEM,
  val plain: SamplerSettings = SamplerSettings.PRISM_PLAIN,
  val thinking: SamplerSettings = SamplerSettings.PRISM_THINKING,
  val maxAnswerTokens: Int = 4096,
  val maxThinkingTokens: Int = 8192,
  val wifiServer: String = "",
  val lastModel: String = "",
)

/** App settings in SharedPreferences, as a StateFlow the screens watch. */
class SettingsStore(context: Context) {
  private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
  private val _state = MutableStateFlow(read())
  val state: StateFlow<AppSettings> = _state

  private fun sampler(prefix: String, d: SamplerSettings) = SamplerSettings(
    temperature = prefs.getFloat("${prefix}temp", d.temperature),
    topP = prefs.getFloat("${prefix}top_p", d.topP),
    topK = prefs.getInt("${prefix}top_k", d.topK),
    minP = prefs.getFloat("${prefix}min_p", d.minP),
    presencePenalty = prefs.getFloat("${prefix}presence", d.presencePenalty),
    repetitionPenalty = prefs.getFloat("${prefix}repetition", d.repetitionPenalty),
    penaltyLastN = prefs.getInt("${prefix}last_n", d.penaltyLastN),
  )

  /**
   * The saved system prompt. One still equal to the old default ("You are a helpful assistant.",
   * saved by any settings change before 0.3.1) becomes the new default; a prompt someone wrote,
   * blank included, stays (owner's answer 2A, 2026-12-30). This happens once: someone who types
   * the old default in later keeps it.
   */
  private fun systemPrompt(): String {
    val saved = prefs.getString("system_prompt", ChatFormat.DEFAULT_SYSTEM)!!
    if (prefs.getBoolean(PROMPT_MOVED, false)) return saved
    val prompt = if (saved == ChatFormat.OLD_DEFAULT_SYSTEM) ChatFormat.DEFAULT_SYSTEM else saved
    prefs.edit {
      if (prompt != saved) putString("system_prompt", prompt)
      putBoolean(PROMPT_MOVED, true)
    }
    return prompt
  }

  private fun read() = AppSettings(
    speedMode = runCatching { SpeedMode.valueOf(prefs.getString("speed_mode", "AUTO")!!) }.getOrDefault(SpeedMode.AUTO),
    kv = runCatching { KvChoice.valueOf(prefs.getString("kv", "Q4")!!) }.getOrDefault(KvChoice.Q4),
    imageReader = prefs.getBoolean("image_reader", true),
    imageTokens = prefs.getInt("image_tokens", 512),
    systemPrompt = systemPrompt(),
    plain = sampler("plain_", SamplerSettings.PRISM_PLAIN),
    thinking = sampler("think_", SamplerSettings.PRISM_THINKING),
    maxAnswerTokens = prefs.getInt("max_answer", 4096),
    maxThinkingTokens = prefs.getInt("max_thinking", 8192),
    wifiServer = prefs.getString("wifi_server", "")!!,
    lastModel = prefs.getString("last_model", "")!!,
  )

  fun update(change: (AppSettings) -> AppSettings) {
    val s = change(_state.value)
    prefs.edit {
      putString("speed_mode", s.speedMode.name)
      putString("kv", s.kv.name)
      putBoolean("image_reader", s.imageReader)
      putInt("image_tokens", s.imageTokens)
      putString("system_prompt", s.systemPrompt)
      putInt("max_answer", s.maxAnswerTokens)
      putInt("max_thinking", s.maxThinkingTokens)
      putString("wifi_server", s.wifiServer)
      putString("last_model", s.lastModel)
      for ((prefix, v) in listOf("plain_" to s.plain, "think_" to s.thinking)) {
        putFloat("${prefix}temp", v.temperature).putFloat("${prefix}top_p", v.topP).putInt("${prefix}top_k", v.topK)
          .putFloat("${prefix}min_p", v.minP).putFloat("${prefix}presence", v.presencePenalty)
          .putFloat("${prefix}repetition", v.repetitionPenalty).putInt("${prefix}last_n", v.penaltyLastN)
      }
    }
    _state.value = s
  }

  private companion object {
    /** Set once the old default system prompt has been moved to 0.3.1's new one (a one-time step since 0.4.0). */
    const val PROMPT_MOVED = "system_prompt_moved_031"
  }
}
