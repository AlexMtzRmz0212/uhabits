package org.isoron.uhabits.mcp

import org.isoron.uhabits.core.sync.SyncFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The devices' sync files, kept in the database instead of a shared folder. Files are stored
 * compressed, exactly as the apps send them.
 */
class PostgresSyncFolder(private val database: Database) : SyncFolder {
    class Info(val name: String, val modified: Long, val size: Long)

    fun list(): List<Info> = database.use { connection ->
        connection.prepareStatement("select name, modified, octet_length(content) from sync_files order by name")
            .use { statement ->
                statement.executeQuery().use { rows ->
                    buildList { while (rows.next()) add(Info(rows.getString(1), rows.getLong(2), rows.getLong(3))) }
                }
            }
    }

    fun readBytes(name: String): ByteArray? = database.use { connection ->
        connection.prepareStatement("select content from sync_files where name = ?").use { statement ->
            statement.setString(1, name)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getBytes(1) else null }
        }
    }

    /**
     * Stores a file and returns its new [Info.modified]. That number grows with every write, so it
     * also tells a device whether the copy it has is still current.
     */
    fun writeBytes(name: String, content: ByteArray): Long = database.use { connection ->
        connection.prepareStatement(
            """
            insert into sync_files (name, content, modified) values (?, ?, ?)
            on conflict (name) do update set
                content = excluded.content,
                modified = greatest(excluded.modified, sync_files.modified + 1)
            returning modified
            """
        ).use { statement ->
            statement.setString(1, name)
            statement.setBytes(2, content)
            statement.setLong(3, System.currentTimeMillis())
            statement.executeQuery().use { rows ->
                rows.next()
                rows.getLong(1)
            }
        }
    }

    override fun listFiles(): List<String> = list().map { it.name }

    override fun lastModified(name: String): Long? = list().firstOrNull { it.name == name }?.modified

    override fun read(name: String): String? = try {
        readBytes(name)?.let { bytes ->
            GZIPInputStream(bytes.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
        }
    } catch (e: IOException) {
        null
    }

    override fun write(name: String, text: String) {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        writeBytes(name, bytes.toByteArray())
    }
}
