package rag.sample.ui

import android.content.Context
import android.content.Intent

/**
 * Which implementation of the screens to show (Phase 15 step 3): Android views or Compose. Scripts choose with
 * `--es ui views|compose` on any start; the choice is kept, so the viewers opened later use the same one.
 */
object UiChoice {
    private const val PREFS = "ui"
    private const val KEY = "ui"
    const val VIEWS = "views"
    const val COMPOSE = "compose"

    /** Keeps the choice an intent carries (`ui` extra), if any. */
    fun take(context: Context, intent: Intent) {
        val ui = intent.getStringExtra(KEY)?.takeIf { it == VIEWS || it == COMPOSE } ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, ui).apply()
    }

    /** Whether to show Compose; views until a script chooses otherwise. */
    fun compose(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, VIEWS) == COMPOSE
}
