package io.github.lefevre7.bonsaichat.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One piece of software in the app, or used by it, and its license. [text] is a file in assets/licenses. */
data class Notice(val name: String, val what: String, val holders: String, val license: String, val text: String?)

/**
 * Everything the APK contains that someone else wrote, and its license. Checked 2026-12-29 against
 * the release build's libraries: the native ones (llama.cpp's, plus what its image reader compiles
 * in) and the Java/Kotlin ones (all Apache 2.0). Update this list and assets/licenses whenever
 * llama.cpp or a library changes (AGENTS.md).
 */
object OpenSourceNotices {
  const val SOURCE = "https://github.com/lefevre7/BonsaiChat"

  val all = listOf(
    Notice("Bonsai Chat", "This app. Its source code is at $SOURCE.", "", "Apache License 2.0", "licenses/apache-2.0.txt"),
    Notice("llama.cpp", "PrismML's fork, release prism-b12397-30256a2: the engine that runs the models on the phone, " +
             "with ggml and the image reader (libmtmd).", "Copyright (c) 2023-2026 The ggml authors", "MIT License", "licenses/llama.cpp-mit.txt"),
    Notice("stb_image", "Reads pictures; built into llama.cpp's image reader.", "Copyright (c) 2017 Sean Barrett",
           "MIT License, or public domain (Unlicense)", "licenses/stb_image.txt"),
    Notice("miniaudio", "Reads audio; built into llama.cpp's image reader (Bonsai Chat doesn't use audio).", "Copyright 2026 David Reid",
           "Public domain (Unlicense), or MIT No Attribution", "licenses/miniaudio.txt"),
    Notice("SHA-256", "Checksums; built into llama.cpp's image reader.", "Igor Pavlov", "Public domain", "licenses/sha256.txt"),
    Notice("rotate-bits", "Used by the SHA-256 code.", "Copyright (c) 2021 William Casarin", "MIT License", "licenses/rotate-bits-mit.txt"),
    Notice("Kotlin and kotlinx.coroutines", "The Kotlin standard library, coroutines and JetBrains annotations.", "JetBrains s.r.o. and Kotlin contributors",
           "Apache License 2.0", "licenses/apache-2.0.txt"),
    Notice("AndroidX and Jetpack Compose", "Core, Activity, Lifecycle, Compose UI, Material 3 and Material icons, and the AndroidX libraries they use.",
           "The Android Open Source Project", "Apache License 2.0", "licenses/apache-2.0.txt"),
    Notice("JSpecify and Guava's ListenableFuture", "Annotations and one interface the AndroidX libraries use.", "The JSpecify Authors; Google",
           "Apache License 2.0", "licenses/apache-2.0.txt"),
    Notice("Ternary Bonsai 2 models", "PrismML's 2B and 4B models. Not part of the app: it downloads them from PrismML's Hugging Face pages.", "PrismML",
           "See huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf and huggingface.co/prism-ml/Ternary-Bonsai-2-4B-gguf", null),
  )
}

/** The text of a file in the app's assets, or a note saying it's missing. */
fun readAsset(c: Context, path: String): String =
  runCatching { c.assets.open(path).bufferedReader().use { it.readText() } }.getOrDefault("(missing: $path)")

/** The app's version name, such as 0.2.0. */
fun appVersion(c: Context): String =
  runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: ""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(back: () -> Unit) {
  val c = LocalContext.current
  val version = remember { appVersion(c) }
  var open by remember { mutableStateOf<String?>(null) }  // the notice whose license text is showing
  Scaffold(topBar = {
    TopAppBar(title = { Text("Open-source licenses") },
              navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
  }) { pad ->
    LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      item {
        Text("Bonsai Chat $version is built from this software. Tap Show the license to read each one.",
             style = MaterialTheme.typography.bodyMedium)
      }
      items(OpenSourceNotices.all, key = { it.name }) { n ->
        Card(Modifier.fillMaxWidth()) {
          Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(n.name, style = MaterialTheme.typography.titleSmall)
            Text(n.what, style = MaterialTheme.typography.bodySmall)
            if (n.holders.isNotEmpty()) Text(n.holders, style = MaterialTheme.typography.bodySmall)
            Text(n.license, style = MaterialTheme.typography.labelLarge)
            if (n.text != null) {
              val showing = open == n.name
              TextButton(onClick = { open = if (showing) null else n.name }, modifier = Modifier.testTag("license:${n.name}")) {
                Text(if (showing) "Hide the license" else "Show the license")
              }
              if (showing) {
                val text = remember(n.text) { readAsset(c, n.text) }
                SelectionContainer { Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp) }
              }
            }
          }
        }
      }
    }
  }
}
