package io.github.lefevre7.bonsaichat

import android.app.Application
import io.github.lefevre7.bonsaichat.data.Db
import io.github.lefevre7.bonsaichat.data.ModelStore
import io.github.lefevre7.bonsaichat.data.SettingsStore
import io.github.lefevre7.bonsaichat.engine.EngineManager
import io.github.lefevre7.bonsaichat.ui.Draft
import io.github.lefevre7.bonsaichat.util.Cleanup

/** Holds the app's single database, settings, model store and engine, and the chats' drafts. */
class BonsaiApp : Application() {
  lateinit var db: Db
  lateinit var settings: SettingsStore
  lateinit var models: ModelStore
  lateinit var engine: EngineManager

  /** The startup cleanup of leftover files (tests wait for it before making files of their own). */
  lateinit var startupCleanup: Thread
    private set

  /** True while a screen of the app is on top (MainActivity onStart/onStop). */
  @Volatile var visible = false

  /**
   * What each chat's composer holds until it's sent. Kept here, not in the screen, so turning
   * the phone or leaving the chat doesn't lose it (the screen's state goes when Android
   * rebuilds it). Used from the main thread only.
   */
  private val drafts = HashMap<Long, Draft>()

  fun draft(chatId: Long): Draft = drafts.getOrPut(chatId) { Draft() }

  /** Forgets a chat's draft and deletes its pictures (the chat was deleted). */
  fun dropDraft(chatId: Long) {
    drafts.remove(chatId)?.allImages()?.forEach { it.delete() }
  }

  override fun onCreate() {
    super.onCreate()
    instance = this
    db = Db(this)
    settings = SettingsStore(this)
    models = ModelStore(this)
    engine = EngineManager(
      this, db, models, settings,
      onBusy = { busy, title -> if (busy) ChatService.start(this, title) else ChatService.idle(this) },
      isAppVisible = { visible },
      onAnswerReady = { title -> ChatService.answerReady(this, title) },
    )
    // Leftovers of a turn or a composer the app was closed in the middle of (nothing runs yet).
    startupCleanup = Thread({ runCatching { Cleanup.leftovers(db, filesDir, cacheDir) } }, "bonsai-cleanup").apply { start() }
  }

  companion object {
    lateinit var instance: BonsaiApp
      private set
  }
}
