package io.github.lefevre7.bonsaichat

import android.Manifest
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import io.github.lefevre7.bonsaichat.ui.ChatListScreen
import io.github.lefevre7.bonsaichat.ui.ChatScreen
import io.github.lefevre7.bonsaichat.ui.LicensesScreen
import io.github.lefevre7.bonsaichat.ui.ModelsScreen
import io.github.lefevre7.bonsaichat.ui.SettingsScreen
import io.github.lefevre7.bonsaichat.util.Media
import io.github.lefevre7.bonsaichat.util.TextFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class Screen {
  data object Chats : Screen()
  data class Chat(val id: Long) : Screen()
  data object Models : Screen()
  data object Settings : Screen()
  data object Licenses : Screen()

  companion object {
    /** The screen as saved across a turn of the phone (or Android rebuilding the activity). */
    fun save(s: Screen, out: Bundle) {
      out.putString(KEY, when (s) { Chats -> "chats"; is Chat -> "chat"; Models -> "models"; Settings -> "settings"; Licenses -> "licenses" })
      if (s is Chat) out.putLong(KEY_CHAT, s.id)
    }

    fun restore(b: Bundle?): Screen = when (b?.getString(KEY)) {
      "chat" -> Chat(b.getLong(KEY_CHAT))
      "models" -> Models
      "settings" -> Settings
      "licenses" -> Licenses
      else -> Chats
    }

    private const val KEY = "screen"
    private const val KEY_CHAT = "screen_chat"
  }
}

class MainActivity : ComponentActivity() {
  private var screen by mutableStateOf<Screen>(Screen.Chats)

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()  // status-bar icons that suit the light or dark theme
    super.onCreate(savedInstanceState)
    val app = application as BonsaiApp
    if (Build.VERSION.SDK_INT >= 33 &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
    screen = Screen.restore(savedInstanceState)
    // A rebuilt activity gets its first intent again: a share is handled once, not at every turn of the phone.
    if (savedInstanceState == null) handleShare(intent)
    setContent {
      val dark = isSystemInDarkTheme()
      MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)) {
        Surface(Modifier.fillMaxSize()) {
          when (val s = screen) {
            Screen.Chats -> ChatListScreen(app, openChat = { screen = Screen.Chat(it) },
                                           openModels = { screen = Screen.Models }, openSettings = { screen = Screen.Settings })
            is Screen.Chat -> key(s.id) {  // fresh screen state for each chat
              BackHandler { screen = Screen.Chats }
              ChatScreen(app, s.id, back = { screen = Screen.Chats }, openChat = { screen = Screen.Chat(it) })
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

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    Screen.save(screen, outState)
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

  /**
   * "Share to Bonsai Chat": pictures, text or a PDF go into a new chat's composer. Only content
   * addresses are read (owner's answer 13A): a file:// address could point into this app's own
   * private files. Anything that can't be read is said, not dropped silently.
   */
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
    lifecycleScope.launch {
      val images = mutableListOf<File>()
      val files = mutableListOf<TextFile>()
      var unread = 0
      for (u in uris.take(4)) {
        if (u.scheme != ContentResolver.SCHEME_CONTENT) {
          unread++
          continue
        }
        if ((contentResolver.getType(u) ?: "").startsWith("image/")) {
          val f = withContext(Dispatchers.IO) { Media.importImage(this@MainActivity, u) }
          if (f != null) images += f else unread++
        } else {
          val t = withContext(Dispatchers.IO) { Media.readTextFile(this@MainActivity, u) }
          if (t != null) files += t else unread++
        }
      }
      if (!sharedText.isNullOrBlank()) files += Media.capped("shared text", sharedText)
      if (unread > 0) {
        val what = if (images.isEmpty() && files.isEmpty()) "Couldn't read what was shared." else "Couldn't read $unread of the shared items."
        Toast.makeText(this@MainActivity, what, Toast.LENGTH_LONG).show()
      }
      if (images.isEmpty() && files.isEmpty()) return@launch
      val s = app.settings.state.value
      val id = app.db.newChat(model, s.kv, s.systemPrompt)
      app.draft(id).let { d ->
        d.images += images
        d.files += files
      }
      screen = Screen.Chat(id)
    }
  }
}
