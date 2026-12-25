package org.isoron.uhabits.mcp

import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.mcpStatelessStreamableHttp
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.isoron.platform.time.computeToday
import org.isoron.uhabits.core.sync.FileSyncFolder
import org.isoron.uhabits.core.sync.SyncEngine
import java.nio.file.Files
import java.nio.file.Paths
import java.time.ZoneId
import java.util.Base64
import java.util.TimeZone
import kotlin.system.exitProcess

/**
 * Serves the habits to Claude over MCP, in one of two ways, chosen by the environment.
 *
 * Hosted (`DATABASE_URL` is set): the database holds the sync files, the apps send theirs to
 * `/sync`, and everything asks for the password or for a token made with it.
 * - `DATABASE_URL`: a Postgres address, such as Neon's.
 * - `MYHABITS_PASSWORD`: at least 12 characters; typed into the apps and into the sign-in page.
 * - `SESSION_SECRET`: at least 32 random characters; signs Claude's tokens.
 * - `PUBLIC_URL`: the server's address, if the host does not pass it on correctly.
 * - `MYHABITS_HOST`: the network address to listen on; default every one.
 *
 * Local (otherwise): reads a sync folder and listens to this computer only, with no sign-in.
 * - `MYHABITS_SYNC_FOLDER`: the folder the apps sync to, the one containing `LoopSync`.
 *
 * Both:
 * - `MYHABITS_TZ`: time zone that decides what "today" is, such as `America/Mexico_City`.
 * - `MYHABITS_DAY_START_HOUR`: hour the day changes; default 3, as in the desktop app.
 * - `MYHABITS_SERVER_ID`: the name of the server's own sync file.
 * - `PORT` or `MYHABITS_PORT`: default 8765.
 */
fun main() {
    val env = System.getenv().filterValues { it.isNotBlank() }
    env["MYHABITS_TZ"]?.let { TimeZone.setDefault(TimeZone.getTimeZone(ZoneId.of(it))) }
    val dayStartHour = env["MYHABITS_DAY_START_HOUR"]?.toInt() ?: 3
    val today = { computeToday(dayStartHour, 0) }
    val serverId = env["MYHABITS_SERVER_ID"] ?: "mcpserver001"
    val port = (env["PORT"] ?: env["MYHABITS_PORT"])?.toInt() ?: 8765
    val databaseUrl = env["DATABASE_URL"]

    val hosted: Hosted?
    val store: HabitStore
    if (databaseUrl != null) {
        val password = env["MYHABITS_PASSWORD"].orEmpty()
        val secret = env["SESSION_SECRET"].orEmpty()
        if (password.length < 12) fail("Set MYHABITS_PASSWORD to at least 12 characters")
        if (secret.length < 32) fail("Set SESSION_SECRET to at least 32 random characters")
        val database = Database(databaseUrl)
        val folder = PostgresSyncFolder(database)
        hosted = Hosted(Auth(password, secret, database), folder, serverId, env["PUBLIC_URL"])
        store = HabitStore(folder, serverId, today) { block -> database.exclusive(block) }
    } else {
        val root = env["MYHABITS_SYNC_FOLDER"]?.let { Paths.get(it) }
            ?: fail("Set DATABASE_URL (hosted) or MYHABITS_SYNC_FOLDER (this computer only)")
        // FileSyncFolder creates the subfolder; a mistyped path must not start a second, empty one.
        if (!Files.isDirectory(root.resolve(FileSyncFolder.SUBFOLDER))) {
            fail("$root has no ${FileSyncFolder.SUBFOLDER} folder: give the folder the apps sync to")
        }
        hosted = null
        store = HabitStore(FileSyncFolder(root), serverId, today)
    }

    // Without a password it only ever listens to this computer.
    val host = if (hosted != null) env["MYHABITS_HOST"] ?: "0.0.0.0" else "127.0.0.1"
    println("My Habits server on port $port" + if (hosted == null) ", this computer only" else "")
    val tools = HabitTools(store)
    embeddedServer(CIO, host = host, port = port) { myHabits(tools, hosted) }.start(wait = true)
}

private fun fail(message: String): Nothing {
    System.err.println(message)
    exitProcess(1)
}

/** What only the hosted server has. */
class Hosted(val auth: Auth, val folder: PostgresSyncFolder, val serverId: String, val publicUrl: String?)

fun Application.myHabits(tools: HabitTools, hosted: Hosted?) {
    sendChunkedReplies()
    if (hosted != null) {
        requireSignIn(hosted)
        routing {
            oauthRoutes(hosted.auth, hosted.publicUrl)
            syncRoutes(hosted.folder, hosted.serverId + SyncEngine.FILE_SUFFIX)
        }
    }
    // The library's guard against web pages calling a server on this computer. It only allows
    // "localhost", and the hosted server asks for a token anyway.
    mcpStatelessStreamableHttp(enableDnsRebindingProtection = hosted == null) { buildServer(tools) }
}

/**
 * Refuses every request that does not carry what its address needs. Anything not listed as public
 * is refused by default, so a new address cannot be left open by accident.
 */
private fun Application.requireSignIn(hosted: Hosted) {
    intercept(ApplicationCallPipeline.Plugins) {
        val path = call.request.path()
        if (path in PUBLIC_PATHS) return@intercept
        val header = call.request.header(HttpHeaders.Authorization).orEmpty()
        val scheme = header.substringBefore(' ').lowercase()
        val value = header.substringAfter(' ', "").trim()
        if (path.startsWith("/sync/")) {
            val given = if (scheme == "basic") {
                runCatching { Base64.getDecoder().decode(value).toString(Charsets.UTF_8).substringAfter(':') }
                    .getOrNull()
            } else {
                null
            }
            if (given == null || !hosted.auth.isPassword(given)) {
                if (given != null) delay(FAILED_PASSWORD_DELAY)
                call.respond(HttpStatusCode.Unauthorized)
                finish()
            }
        } else if (scheme != "bearer" || !runCatching { hosted.auth.isAccessToken(value) }.getOrDefault(false)) {
            val base = baseUrl(call, hosted.publicUrl)
            call.response.header(HttpHeaders.WWWAuthenticate, unauthorizedChallenge(base, value.isNotEmpty()))
            call.respond(HttpStatusCode.Unauthorized)
            finish()
        }
    }
}

/**
 * Some antivirus web scanners (seen with Avast) rewrite replies from this computer that state their
 * length, empty ones included, and hand the client a broken one. Chunked replies arrive as they are.
 */
private fun Application.sendChunkedReplies() {
    sendPipeline.intercept(ApplicationSendPipeline.After) { content ->
        when (content) {
            is OutgoingContent.ByteArrayContent -> proceedWith(Chunked(content, content.bytes()))
            is OutgoingContent.NoContent -> proceedWith(Chunked(content, ByteArray(0)))
        }
    }
}

private class Chunked(private val content: OutgoingContent, private val bytes: ByteArray) :
    OutgoingContent.WriteChannelContent() {
    override val contentType get() = content.contentType
    override val status get() = content.status
    override val headers
        get() = Headers.build {
            appendAll(content.headers)
            remove(HttpHeaders.ContentLength)
        }

    override suspend fun writeTo(channel: ByteWriteChannel) = channel.writeFully(bytes)
}

fun buildServer(tools: HabitTools): Server {
    val server = Server(
        Implementation(name = "myhabits", version = "0.1.0"),
        ServerOptions(ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false)))
    )

    server.tool(
        "get_overview",
        "Lists the user's habits with today's entry and score. Start here to find habit ids.",
        readOnly = true,
        properties = { flag("include_archived", "Also list archived habits") }
    ) { args -> tools.overview(args.boolean("include_archived") ?: false) }

    server.tool(
        "get_habit",
        "One habit in detail: recent entries and notes, score, streaks and reminder.",
        readOnly = true,
        required = listOf("id"),
        properties = {
            text("id", "Habit id from get_overview")
            integer("days", "How many days of entries to return, default 30")
        }
    ) { args -> tools.habit(args.requiredString("id"), args.int("days") ?: 30) }

    server.tool(
        "log_entry",
        "Writes down one day of a habit: give status (yes/no habits, or skip and unknown for any), " +
            "number (measurable habits) or time (time-of-day habits), and optionally a note. " +
            "A note alone keeps the value. Leaving the note out keeps the note.",
        required = listOf("id"),
        properties = {
            text("id", "Habit id from get_overview")
            text("date", "YYYY-MM-DD, default today")
            choice("status", listOf("yes", "no", "skip", "unknown"), "unknown clears the day")
            number("number", "Amount, in the habit's unit")
            text("time", "HH:MM, 24 hour clock")
            text("note", "Note for that day; an empty text removes it")
        }
    ) { args ->
        tools.logEntry(
            id = args.requiredString("id"),
            date = args.string("date"),
            status = args.string("status"),
            number = args.number("number"),
            time = args.string("time"),
            note = args.string("note")
        )
    }

    server.tool(
        "create_habit",
        "Creates a habit. There can be only one wake_up and one bedtime habit.",
        required = listOf("type"),
        properties = {
            choice("type", HabitTools.TYPES.keys.toList(), "Cannot be changed later")
            habitFields()
        }
    ) { args -> tools.createHabit(args.requiredString("type"), args.habitFields()) }

    server.tool(
        "update_habit",
        "Changes a habit's settings. Only the fields given change. The type cannot change.",
        required = listOf("id"),
        properties = {
            text("id", "Habit id from get_overview")
            habitFields()
        }
    ) { args -> tools.updateHabit(args.requiredString("id"), args.habitFields()) }

    server.tool(
        "set_archived",
        "Archives a habit, which hides it and keeps its history, or brings it back.",
        required = listOf("id", "archived"),
        properties = {
            text("id", "Habit id from get_overview")
            flag("archived", "true to archive, false to bring back")
        }
    ) { args ->
        val archived = args.boolean("archived") ?: throw ToolException("Give archived: true or false")
        tools.setArchived(args.requiredString("id"), archived)
    }

    return server
}

private fun Server.tool(
    name: String,
    description: String,
    readOnly: Boolean = false,
    required: List<String> = emptyList(),
    properties: JsonObjectBuilder.() -> Unit,
    run: (JsonObject) -> JsonObject
) {
    addTool(
        name = name,
        description = description,
        inputSchema = ToolSchema(properties = buildJsonObject(properties), required = required),
        toolAnnotations = ToolAnnotations(readOnlyHint = readOnly, destructiveHint = false, openWorldHint = false)
    ) { request: CallToolRequest ->
        withContext(Dispatchers.IO) {
            try {
                val result = run(request.arguments ?: JsonObject(emptyMap()))
                CallToolResult(content = listOf(TextContent(result.toString())))
            } catch (e: Exception) {
                val message = if (e is ToolException) e.message else "Failed: ${e.message ?: e.javaClass.simpleName}"
                CallToolResult(content = listOf(TextContent(message ?: "Failed")), isError = true)
            }
        }
    }
}

// --- input schemas ----------------------------------------------------------------------------

private fun JsonObjectBuilder.property(name: String, type: String, description: String) =
    putJsonObject(name) {
        put("type", type)
        put("description", description)
    }

private fun JsonObjectBuilder.text(name: String, description: String) = property(name, "string", description)
private fun JsonObjectBuilder.number(name: String, description: String) = property(name, "number", description)
private fun JsonObjectBuilder.integer(name: String, description: String) = property(name, "integer", description)
private fun JsonObjectBuilder.flag(name: String, description: String) = property(name, "boolean", description)

private fun JsonObjectBuilder.choice(name: String, values: List<String>, description: String) =
    putJsonObject(name) {
        put("type", "string")
        put("description", description)
        put("enum", JsonArray(values.map { JsonPrimitive(it) }))
    }

private fun JsonObjectBuilder.habitFields() {
    text("name", "Name of the habit")
    text("question", "Question asked by the reminder")
    text("description", "Longer description")
    text("category", "Group in the list; empty for none")
    integer("color", "Palette color, 0 to 19")
    integer("times", "Frequency: this many times ...")
    integer("days", "... in this many days (1 daily, 7 weekly, 30 monthly)")
    text("unit", "Measurable habits: unit, such as km")
    number("target_number", "Measurable habits: target amount")
    text("target_time", "Time-of-day habits: HH:MM, or none")
    choice("target_type", listOf("at_least", "at_most"), "For times, at_most means before")
    choice("pin", listOf("none", "top", "bottom"), "Wake-up and bedtime habits only")
    text("reminder_time", "HH:MM, or off")
    putJsonObject("reminder_days") {
        put("type", "array")
        put("description", "Days the reminder rings")
        putJsonObject("items") { put("type", "string") }
    }
}

// --- arguments --------------------------------------------------------------------------------

private fun JsonObject.primitive(name: String): JsonPrimitive? {
    val value = this[name] ?: return null
    if (value is JsonNull) return null
    return value as? JsonPrimitive ?: throw ToolException("$name has the wrong type")
}

private fun JsonObject.string(name: String): String? = primitive(name)?.contentOrNull

private fun JsonObject.requiredString(name: String): String =
    string(name) ?: throw ToolException("Give $name")

private fun <T : Any> JsonObject.typed(name: String, read: (JsonPrimitive) -> T?): T? {
    val value = primitive(name) ?: return null
    return read(value) ?: throw ToolException("$name has the wrong type")
}

private fun JsonObject.boolean(name: String): Boolean? = typed(name) { it.booleanOrNull }
private fun JsonObject.int(name: String): Int? = typed(name) { it.intOrNull }
private fun JsonObject.number(name: String): Double? = typed(name) { it.doubleOrNull }

private fun JsonObject.strings(name: String): List<String>? {
    val value = this[name] ?: return null
    if (value is JsonNull) return null
    val array = value as? JsonArray ?: throw ToolException("$name must be a list")
    return array.map { (it as? JsonPrimitive)?.contentOrNull ?: throw ToolException("$name must be a list of text") }
}

private fun JsonObject.habitFields() = HabitFields(
    name = string("name"),
    question = string("question"),
    description = string("description"),
    category = string("category"),
    color = int("color"),
    times = int("times"),
    days = int("days"),
    unit = string("unit"),
    targetNumber = number("target_number"),
    targetTime = string("target_time"),
    targetType = string("target_type"),
    pin = string("pin"),
    reminderTime = string("reminder_time"),
    reminderDays = strings("reminder_days")
)
