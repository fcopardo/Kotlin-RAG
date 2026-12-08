package rag.android

import android.content.Context
import rag.embed.OnnxModel
import rag.embed.OnnxModels

/**
 * The model the user chose at first run (SPEC §20.1), kept in the app's private preferences: a build's stored name,
 * keyword search only, or nothing yet (the first-run screen shows). Only the choice is kept; the files are the
 * provider's (`models/<repository name>/`).
 */
object ModelChoice {
    private const val PREFS = "rag.models"
    private const val KEY = "chosen"
    private const val KEYWORDS = ""

    sealed interface Choice {
        data class Model(val build: OnnxModel) : Choice
        data object KeywordsOnly : Choice
    }

    /** The choice, or null when none was made (or the stored build is no longer known). */
    fun get(context: Context): Choice? {
        val stored = prefs(context).getString(KEY, null) ?: return null
        if (stored == KEYWORDS) return Choice.KeywordsOnly
        return OnnxModels.ALL.firstOrNull { it.storedName == stored }?.let { Choice.Model(it) }
    }

    fun choose(context: Context, build: OnnxModel) = prefs(context).edit().putString(KEY, build.storedName).apply()

    fun chooseKeywordsOnly(context: Context) = prefs(context).edit().putString(KEY, KEYWORDS).apply()

    /** Back to no choice: the first-run screen shows again. */
    fun clear(context: Context) = prefs(context).edit().remove(KEY).apply()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
