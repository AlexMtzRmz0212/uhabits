package org.isoron.uhabits.database

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.preference.PreferenceManager
import org.isoron.uhabits.sync.SyncManager
import java.io.File

/**
 * The one folder the user picks for both backups and sync. Backup copies go in its `Backups`
 * subfolder and sync files in its `LoopSync` subfolder.
 */
object BackupFolder {
    const val SUBFOLDER = "Backups"

    /** Where the backup folder was kept when it was picked separately from the sync folder. */
    const val PREF_OLD_BACKUP_FOLDER = "publicBackupFolder"

    fun habitsFolder(prefs: SharedPreferences): Uri? =
        (prefs.getString(SyncManager.PREF_FOLDER, null) ?: prefs.getString(PREF_OLD_BACKUP_FOLDER, null))
            ?.let { Uri.parse(it) }

    /** The `Backups` folder, or null when no folder is picked or it cannot be written to. */
    fun open(context: Context): DocumentFile? {
        val uri = habitsFolder(PreferenceManager.getDefaultSharedPreferences(context)) ?: return null
        val root = if (uri.scheme == "content") {
            DocumentFile.fromTreeUri(context, uri)
        } else {
            DocumentFile.fromFile(File(uri.path!!))
        } ?: return null
        return root.findFile(SUBFOLDER)?.takeIf { it.isDirectory } ?: root.createDirectory(SUBFOLDER)
    }
}
