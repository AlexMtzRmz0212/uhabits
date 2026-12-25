package org.isoron.uhabits.mcp

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray

private val SYNC_NAME = Regex("""[A-Za-z0-9 ._()-]{1,80}\.sync\.gz""")
private const val MAX_FILE_BYTES = 8 * 1024 * 1024

/**
 * Where the apps keep their sync files; the other end is HttpSyncFolder in the core module.
 * The server's own file, [ownFile], can be read but not replaced from outside.
 */
fun Route.syncRoutes(folder: PostgresSyncFolder, ownFile: String) {
    // One line per file: name, version, size. Plain text, so that the apps need no JSON library.
    get("/sync/files") {
        val listing = withContext(Dispatchers.IO) { folder.list() }
        call.respondText(listing.joinToString("") { "${it.name}\t${it.modified}\t${it.size}\n" })
    }

    get("/sync/files/{name}") {
        val name = call.parameters["name"].orEmpty()
        // The version is read first: if the file changes in between, the device fetches it again.
        val info = withContext(Dispatchers.IO) { folder.list().firstOrNull { it.name == name } }
        val bytes = info?.let { withContext(Dispatchers.IO) { folder.readBytes(name) } }
        if (bytes == null) {
            call.respond(HttpStatusCode.NotFound)
        } else {
            call.response.header("X-Modified", info.modified.toString())
            call.respondBytes(bytes, ContentType.Application.OctetStream)
        }
    }

    put("/sync/files/{name}") {
        val name = call.parameters["name"].orEmpty()
        if (!SYNC_NAME.matches(name) || name == ownFile) {
            call.respond(HttpStatusCode.Forbidden)
            return@put
        }
        val bytes = call.receiveChannel().readRemaining(MAX_FILE_BYTES + 1L).readByteArray()
        if (bytes.size > MAX_FILE_BYTES) {
            call.respond(HttpStatusCode.PayloadTooLarge)
        } else if (bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) {
            call.respond(HttpStatusCode.BadRequest)
        } else {
            val modified = withContext(Dispatchers.IO) { folder.writeBytes(name, bytes) }
            call.respondText(modified.toString())
        }
    }
}
