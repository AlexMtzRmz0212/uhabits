package org.isoron.uhabits.mcp

import kotlinx.coroutines.runBlocking
import org.isoron.platform.io.Database
import org.isoron.platform.io.JavaDatabaseOpener
import org.isoron.platform.io.migrateTo
import org.isoron.platform.io.setVersion
import org.isoron.platform.time.LocalDate
import org.isoron.platform.time.computeToday
import org.isoron.platform.time.setToday
import org.isoron.uhabits.core.DATABASE_VERSION
import org.isoron.uhabits.core.models.sqlite.SQLModelFactory
import org.isoron.uhabits.core.models.sqlite.SQLiteHabitList
import org.isoron.uhabits.core.sync.SyncEngine
import org.isoron.uhabits.core.sync.SyncFolder
import org.isoron.uhabits.core.sync.SyncRepository

/** A problem with what was asked, found before anything was changed. */
class ToolException(message: String) : Exception(message)

/**
 * The habits as the sync files currently describe them. The server is one more device among them: it
 * merges every device's file into a database kept in memory, and after a change writes only its own
 * file. Nothing else is stored, so the server can be restarted at any time.
 *
 * [exclusive] keeps other copies of the server from writing between the reading and the writing.
 */
class HabitStore(
    private val folder: SyncFolder,
    private val serverId: String,
    private val today: () -> LocalDate = { computeToday(3, 0) },
    private val exclusive: (() -> Unit) -> Unit = { it() }
) {
    class Session(
        val db: Database,
        val factory: SQLModelFactory,
        val habits: SQLiteHabitList,
        val today: LocalDate,
        /** Things that make the data possibly out of date. */
        val warnings: List<String>,
        /** Why nothing may be written, or null. */
        val readOnlyReason: String?
    )

    private class Loaded(val fingerprint: String, val session: Session)

    private val ownFile = serverId + SyncEngine.FILE_SUFFIX
    private var loaded: Loaded? = null

    @Synchronized
    fun <T> read(block: (Session) -> T): T = block(session())

    /** Runs [block], which changes habits, then writes the server's file. */
    @Synchronized
    fun <T> write(block: (Session) -> T): T {
        var result: Result<T>? = null
        exclusive { result = runCatching { change(block) } }
        return result!!.getOrThrow()
    }

    private fun <T> change(block: (Session) -> T): T {
        val session = session()
        session.readOnlyReason?.let { throw ToolException(it) }
        try {
            val result = block(session)
            val sync = session.factory.syncRepository!!
            val report = SyncEngine(session.db, sync, folder).upload()
            check(report.ownVerified != false) { "The change was written but could not be read back" }
            loaded = Loaded(fingerprint(), session)
            return result
        } catch (e: ToolException) {
            throw e
        } catch (e: Throwable) {
            // The database in memory may hold a change that never reached the folder.
            discard()
            throw e
        }
    }

    private fun session(): Session {
        val now = today()
        setToday(now)
        val fingerprint = fingerprint()
        loaded?.let {
            if (it.fingerprint == fingerprint && it.session.today == now) return it.session
        }
        discard()
        return load(now).also { loaded = Loaded(fingerprint, it) }
    }

    private fun discard() {
        loaded?.session?.db?.close()
        loaded = null
    }

    private fun load(now: LocalDate): Session {
        val db = JavaDatabaseOpener().open(":memory:")
        db.setVersion(8)
        runBlocking { db.migrateTo(DATABASE_VERSION) { loadMigration(it) } }

        // Merge under a throwaway identity, so that the server's own file is read like any other.
        val loader = SyncRepository(db)
        val report = SyncEngine(db, loader, folder).download()
        loader.setState(SyncRepository.DEVICE_ID, serverId)

        val warnings = report.errors.map { "Skipped a sync file: $it" }.toMutableList()
        if (report.unreadable > 0) {
            warnings.add("${report.unreadable} sync file(s) could not be read and may still be uploading")
        }

        // Rewriting our file without having read it would drop the changes only it holds.
        val ownLost = ownFile in folder.listFiles() &&
            (folder.read(ownFile) == null || report.errors.any { it.startsWith("$ownFile:") })
        val readOnlyReason =
            if (ownLost) "The server's own sync file cannot be read, so nothing can be changed" else null

        val factory = SQLModelFactory(db)
        val habits = factory.buildHabitList() as SQLiteHabitList
        return Session(db, factory, habits, now, warnings, readOnlyReason)
    }

    /** Changes whenever any device's file does. */
    private fun fingerprint(): String =
        folder.listFiles()
            .filter { it.endsWith(SyncEngine.FILE_SUFFIX) }
            .sorted()
            .joinToString { "$it ${folder.lastModified(it)} ${folder.describe(it)}" }

    private fun loadMigration(version: Int): String {
        val name = "/migrations/%02d.sql".format(version)
        val stream = HabitStore::class.java.getResourceAsStream(name)
            ?: throw IllegalStateException("Missing migration $name")
        return stream.bufferedReader().use { it.readText() }
    }
}
