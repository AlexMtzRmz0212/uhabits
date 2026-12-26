package org.isoron.uhabits.core.sync

import org.isoron.platform.io.Database

/**
 * The shared folder that holds one `<device name> <deviceId>.sync.gz` file per device. [read] and [write] deal in
 * the uncompressed text; implementations gzip it on disk.
 */
interface SyncFolder {
    fun listFiles(): List<String>
    fun read(name: String): String?
    fun write(name: String, text: String)

    /** Renames a file. Returns false where the folder cannot, and the old name stays. */
    fun rename(from: String, to: String): Boolean = false

    /** Short text about the file on disk (size, date), for diagnosing sync problems. */
    fun describe(name: String): String? = null

    /** When the file was last changed on disk, in epoch milliseconds, or null if unknown. */
    fun lastModified(name: String): Long? = null
}

data class SyncReport(
    val peersMerged: Int,
    val applied: Int,
    val wroteOwnFile: Boolean,
    val errors: List<String>,
    /** How many other devices' files were in the folder. */
    val peersSeen: Int = 0,
    /** How many of those could not be read (for example, still being uploaded). */
    val unreadable: Int = 0,
    /** One line per other device's file: what is on disk and how much of it was read. */
    val peerInfo: List<String> = emptyList(),
    /** When the newest other-device file was last changed on disk (epoch ms), if the folder can tell. */
    val peerModified: Long? = null,
    /** When this device's own file was last changed on disk (epoch ms), if the folder can tell. */
    val ownModified: Long? = null,
    /** After writing this device's own file: whether reading it back gave the same content. Null if nothing was written. */
    val ownVerified: Boolean? = null,
    /** What this round changed here. */
    val received: List<SyncChange> = emptyList(),
    /** What this round sent that the file did not say before. */
    val sent: List<SyncChange> = emptyList()
) {
    val changed: Boolean get() = applied > 0
}

/**
 * Runs sync rounds. [download] merges the other devices' files into this device, [upload] writes
 * this device's own file, and [syncOnce] does both. Safe to run at any time and any number of times.
 */
class SyncEngine(
    private val db: Database,
    private val sync: SyncRepository,
    private val folder: SyncFolder,
    /** A name for this device, put in its file name so that people can tell the files apart. */
    private val label: String = ""
) {
    private val merger = SyncMerger(db, sync)
    private val exporter = SyncExporter(db, sync)
    private val log = SyncChangeLog(sync)

    /** This device's file. The id at the end is what tells it apart; the name is for people. */
    val ownFileName: String
        get() {
            val name = label.replace(NOT_IN_NAMES, "").trim().take(MAX_LABEL).trim()
            val id = sync.deviceId + FILE_SUFFIX
            return if (name.isEmpty()) id else "$name $id"
        }

    /** Whether a file is this device's, under its current name or an earlier one. */
    private fun isOwn(name: String) = name.endsWith(sync.deviceId + FILE_SUFFIX)

    /** Merges every peer file that changed since the last round. Never writes to the folder. */
    fun download(): SyncReport {
        var peers = 0
        var applied = 0
        var seen = 0
        var unreadable = 0
        val peerInfo = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val received = mutableListOf<SyncChange>()
        var peerModified: Long? = null

        val listing = folder.listFiles()
        peerInfo.add("folder lists ${listing.size}: " + listing.joinToString(",") { it.removeSuffix(FILE_SUFFIX) })
        for (name in listing.filter { it.endsWith(FILE_SUFFIX) && !isOwn(it) }) {
            seen++
            folder.lastModified(name)?.let { m -> peerModified = maxOf(peerModified ?: m, m) }
            val text = folder.read(name)
            peerInfo.add("${name.removeSuffix(FILE_SUFFIX)}: ${folder.describe(name) ?: "?"}, read ${text?.length ?: 0} chars")
            if (text == null) {
                unreadable++
                continue
            }
            val hash = hash(text)
            if (sync.getState(PEER_HASH + name) == hash) continue
            try {
                val result = merger.merge(SyncFile.decode(text))
                applied += result.applied
                received.addAll(result.changes)
                log.add(SyncChangeLog.RECEIVED, result.changes)
                sync.setState(PEER_HASH + name, hash)
                peers++
            } catch (e: UnsupportedSyncFileException) {
                errors.add("$name: ${e.message}")
            }
        }
        return SyncReport(peers, applied, false, errors, seen, unreadable, peerInfo, peerModified, received = received)
    }

    /**
     * Writes this device's own file if its content changed, or always when [force] is true, then
     * reads it back to check it really is in the folder.
     */
    fun upload(force: Boolean = false): SyncReport {
        val snapshot = exporter.snapshot()
        val text = SyncFile.encode(snapshot)
        val hash = hash(text)
        val listing = folder.listFiles()
        var missing = ownFileName !in listing
        val earlierName = listing.firstOrNull { isOwn(it) }
        if (missing && earlierName != null) missing = !folder.rename(earlierName, ownFileName)
        val wrote = force || missing || sync.getState(OWN_HASH) != hash
        var verified: Boolean? = null
        var sent = emptyList<SyncChange>()
        if (wrote) {
            sent = if (missing) emptyList() else changesSinceLastUpload(snapshot)
            folder.write(ownFileName, text)
            log.add(SyncChangeLog.SENT, sent)
            sync.setState(OWN_HASH, hash)
            verified = folder.read(ownFileName)?.let { hash(it) == hash } ?: false
        }
        return SyncReport(
            0,
            0,
            wrote,
            emptyList(),
            ownModified = folder.lastModified(ownFileName),
            ownVerified = verified,
            sent = sent
        )
    }

    private fun changesSinceLastUpload(snapshot: SyncSnapshot): List<SyncChange> {
        val previous = folder.read(ownFileName) ?: return emptyList()
        return try {
            SyncDiff.between(SyncFile.decode(previous), snapshot, sync.deviceId)
        } catch (e: UnsupportedSyncFileException) {
            // A damaged file is about to be replaced; there is just nothing to compare with.
            emptyList()
        }
    }

    /**
     * Everything syncing has moved since this was last asked, including by syncs nobody saw. Each
     * half is only forgotten once it has been asked for.
     */
    fun takeChanges(received: Boolean = true, sent: Boolean = true) = SyncChanges(
        if (received) log.take(SyncChangeLog.RECEIVED) else emptyList(),
        if (sent) log.take(SyncChangeLog.SENT) else emptyList()
    )

    fun syncOnce(): SyncReport {
        val down = download()
        val up = upload()
        return down.copy(
            wroteOwnFile = up.wroteOwnFile,
            ownModified = up.ownModified,
            ownVerified = up.ownVerified,
            sent = up.sent
        )
    }

    companion object {
        const val FILE_SUFFIX = ".sync.gz"
        private const val MAX_LABEL = 40

        /** Anything the server, Drive or a file system might not accept in a name. */
        private val NOT_IN_NAMES = Regex("[^A-Za-z0-9 _()-]")
        private const val PEER_HASH = "peer_hash:"
        private const val OWN_HASH = "own_hash"

        /** 64-bit FNV-1a, enough to tell whether a file changed. */
        fun hash(text: String): String {
            var h = -0x340d631b7bdddcdbL
            for (c in text) {
                h = (h xor c.code.toLong()) * 0x100000001b3L
            }
            return h.toULong().toString(16)
        }
    }
}
