package org.isoron.uhabits.desktop

import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

/**
 * Lets only one window use a database folder at a time. The window holds a lock on `app.lock`; a
 * second start leaves a `show.request` file, which the first window picks up to come to the front.
 * The system releases the lock when the process ends, even after a crash.
 */
class SingleInstance private constructor(private val channel: FileChannel, private val request: Path) : AutoCloseable {
    /** True once for each later start since the last call. */
    fun takeShowRequest(): Boolean = try {
        Files.deleteIfExists(request)
    } catch (_: Exception) {
        false
    }

    override fun close() = channel.close()

    companion object {
        /** Returns null when another window already has [dir], after asking it to show itself. */
        fun acquire(dir: Path): SingleInstance? {
            Files.createDirectories(dir)
            val request = dir.resolve("show.request")
            val channel = FileChannel.open(dir.resolve("app.lock"), CREATE, WRITE)
            val lock: FileLock? = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock == null) {
                channel.close()
                Files.write(request, ByteArray(0))
                return null
            }
            Files.deleteIfExists(request) // left over from an earlier run
            return SingleInstance(channel, request)
        }
    }
}
