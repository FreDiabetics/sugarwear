package app.sugarwear

import android.annotation.SuppressLint
import android.content.SharedPreferences

/** Exposes the disk-write result that SharedPreferences.edit(commit = true) discards. */
@SuppressLint("UseKtx")
internal fun SharedPreferences.commitSynchronously(update: SharedPreferences.Editor.() -> Unit): Boolean =
    edit().apply(update).commit()

/** Acknowledges destructive cleanup only after Android confirms the disk write. */
internal fun SharedPreferences.clearSynchronously(failureMessage: String) {
    check(commitSynchronously { clear() }) { failureMessage }
}
