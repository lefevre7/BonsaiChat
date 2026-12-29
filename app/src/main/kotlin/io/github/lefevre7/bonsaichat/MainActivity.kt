package io.github.lefevre7.bonsaichat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.lifecycle.lifecycleScope
import io.github.lefevre7.bonsaichat.ui.Attachments
import io.github.lefevre7.bonsaichat.ui.ChatListScreen
import io.github.lefevre7.bonsaichat.ui.ChatScreen
import io.github.lefevre7.bonsaichat.ui.LicensesScreen
import io.github.lefevre7.bonsaichat.ui.ModelsScreen
import io.github.lefevre7.bonsaichat.ui.SettingsScreen
import io.github.lefevre7.bonsaichat.util.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class Screen {
  data object Chats : Screen()
  data class Chat(val id: Long) : Screen()
  data object Models : Screen()
  data object Settings : Screen()
  data object Licenses : Screen()
}

class MainActivity : ComponentActivity() {
  private var screen by mutableStateOf<Screen>(Screen.Chats)
  private var shared by mutableStateOf<Pair<Long, Attachments>?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val app = application as BonsaiApp
    if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
    handleShare(intent)
    setContent {
      val dark = isSystemInDarkTheme()
      MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)) {
        Surface(Modifier.fillMaxSize()) {
          when (val s = screen) {
            Screen.Chats -> ChatListScreen(app, openChat = { screen = Screen.Chat(it) },
                                           openModels = { screen = Screen.Models }, openSettings = { screen = Screen.Settings })
            is Screen.Chat -> key(s.id) {  // fresh screen state for each chat
              BackHandler { screen = Screen.Chats }
              val att = shared?.takeIf { it.first == s.id }?.second
              ChatScreen(app, s.id, att, back = { screen = Screen.Chats; shared = null }, openChat = { screen = Screen.Chat(it) })
            }
            Screen.Models -> {
              BackHandler { screen = Screen.Chats }
              ModelsScreen(app) { screen = Screen.Chats }
            }
            Screen.Settings -> {
              BackHandler { screen = Screen.Chats }
              SettingsScreen(app, openLicenses = { screen = Screen.Licenses }) { screen = Screen.Chats }
            }
            Screen.Licenses -> {
              BackHandler { screen = Screen.Settings }
              LicensesScreen { screen = Screen.Settings }
            }
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    handleShare(intent)
  }

  override fun onStart() {
    super.onStart()
    (application as BonsaiApp).visible = true
  }

  override fun onStop() {
    (application as BonsaiApp).visible = false
    super.onStop()
  }

  /** "Share to Bonsai Chat": pictures, text or a PDF go into a new chat's composer. */
  private fun handleShare(intent: Intent?) {
    if (intent == null || (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE)) return
    val app = application as BonsaiApp
    val model = app.models.downloaded().map { it.id }.let { ids ->
      app.settings.state.value.lastModel.takeIf { it in ids } ?: ids.lastOrNull()
    }
    if (model == null) {
      screen = Screen.Models
      return
    }
    @Suppress("DEPRECATION")
    val uris: List<Uri> = when (intent.action) {
      Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM) ?: emptyList()
      else -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM))
    }
    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
    val att = Attachments()
    lifecycleScope.launch {
      for (u in uris.take(4)) {
        val type = contentResolver.getType(u) ?: ""
        if (type.startsWith("image/")) withContext(Dispatchers.IO) { Media.importImage(this@MainActivity, u) }?.let { att.images += it }
        else withContext(Dispatchers.IO) { Media.readTextFile(this@MainActivity, u) }?.let { att.files += it }
      }
      if (!sharedText.isNullOrBlank()) att.files += io.github.lefevre7.bonsaichat.util.TextFile("shared text", sharedText)
      val id = app.db.newChat(model, app.settings.state.value.kv, app.settings.state.value.systemPrompt)
      shared = id to att
      screen = Screen.Chat(id)
    }
  }
}
