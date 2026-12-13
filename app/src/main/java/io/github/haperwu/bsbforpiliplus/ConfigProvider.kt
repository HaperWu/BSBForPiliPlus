package io.github.haperwu.bsbforpiliplus

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Exposes the module settings to the hooked PiliPlus process.
 *
 * SELinux forbids one app reading another app's `shared_prefs`, and broadcasts only work while the
 * module UI happens to be alive, so the host asks this provider instead: it answers synchronously,
 * works from a cold start, and needs no extra permissions from the user.
 */
class ConfigProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = MatrixCursor(arrayOf("key", "value"))
        val context = context ?: return cursor
        val prefs = context.getSharedPreferences(SettingsFile.NAME, android.content.Context.MODE_PRIVATE)
        for ((key, value) in prefs.all) {
            cursor.addRow(arrayOf(key, value?.toString() ?: ""))
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/vnd.bsb.config"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}

/** Must match the `name` the module UI writes with. */
internal object SettingsFile {
    const val NAME = "config"
    const val AUTHORITY = "io.github.haperwu.bsbforpiliplus.config"
}
