package io.github.lefevre7.bonsaichat

import android.app.Application
import io.github.lefevre7.bonsaichat.data.Db
import io.github.lefevre7.bonsaichat.data.ModelStore
import io.github.lefevre7.bonsaichat.data.SettingsStore
import io.github.lefevre7.bonsaichat.engine.EngineManager

/** Holds the app's single database, settings, model store and engine. */
class BonsaiApp : Application() {
  lateinit var db: Db
  lateinit var settings: SettingsStore
  lateinit var models: ModelStore
  lateinit var engine: EngineManager

  /** True while a screen of the app is on top (MainActivity onStart/onStop). */
  @Volatile var visible = false

  override fun onCreate() {
    super.onCreate()
    instance = this
    db = Db(this)
    settings = SettingsStore(this)
    models = ModelStore(this)
    engine = EngineManager(this, db, models, settings, onBusy = { busy, title ->
      if (busy) ChatService.start(this, title) else ChatService.idle(this, "engine")
    })
  }

  companion object {
    lateinit var instance: BonsaiApp
      private set
  }
}
