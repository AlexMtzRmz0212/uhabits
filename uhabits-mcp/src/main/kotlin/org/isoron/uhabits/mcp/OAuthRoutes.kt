package org.isoron.uhabits.mcp

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receiveParameters
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URI
import java.security.SecureRandom

/*
 * Connecting Claude: it registers itself, sends the browser to the page below, the password is typed
 * and Allow pressed, and it gets tokens. Only Claude can be connected: a code is sent to claude.ai
 * or claude.com, or to an app on the user's own computer (Claude Code), and nowhere else.
 */

private const val RESOURCE_METADATA = "/.well-known/oauth-protected-resource"
private const val SERVER_METADATA = "/.well-known/oauth-authorization-server"
private const val REGISTER = "/oauth/register"
private const val AUTHORIZE = "/oauth/authorize"
private const val TOKEN = "/oauth/token"

/** The only addresses that answer without a password or a token. */
val PUBLIC_PATHS = setOf(RESOURCE_METADATA, "$RESOURCE_METADATA/mcp", SERVER_METADATA, REGISTER, AUTHORIZE, TOKEN)

private val CLAUDE_CALLBACKS =
    setOf("https://claude.ai/api/mcp/auth_callback", "https://claude.com/api/mcp/auth_callback")

/** The server's public address. [configured] overrides what the request says. */
fun baseUrl(call: ApplicationCall, configured: String?): String {
    configured?.let { return it.trimEnd('/') }
    val host = call.request.header("Host").orEmpty()
    // Hosts end https in front of the container, so only a server on this computer is plain http.
    val local = host.substringBefore(':') in setOf("localhost", "127.0.0.1")
    return "${call.request.header("X-Forwarded-Proto") ?: if (local) "http" else "https"}://$host"
}

fun unauthorizedChallenge(base: String, hadToken: Boolean): String =
    "Bearer resource_metadata=\"$base$RESOURCE_METADATA/mcp\"" + if (hadToken) ", error=\"invalid_token\"" else ""

fun Route.oauthRoutes(auth: Auth, publicUrl: String?) {
    listOf(RESOURCE_METADATA, "$RESOURCE_METADATA/mcp").forEach { path ->
        get(path) {
            val base = baseUrl(call, publicUrl)
            call.respondJson(
                buildJsonObject {
                    put("resource", "$base/mcp")
                    putJsonArray("authorization_servers") { add(JsonPrimitive(base)) }
                    putJsonArray("bearer_methods_supported") { add(JsonPrimitive("header")) }
                }
            )
        }
    }

    get(SERVER_METADATA) {
        val base = baseUrl(call, publicUrl)
        fun list(vararg values: String) = JsonArray(values.map { JsonPrimitive(it) })
        call.respondJson(
            buildJsonObject {
                put("issuer", base)
                put("authorization_endpoint", base + AUTHORIZE)
                put("token_endpoint", base + TOKEN)
                put("registration_endpoint", base + REGISTER)
                put("response_types_supported", list("code"))
                put("grant_types_supported", list("authorization_code", "refresh_token"))
                put("code_challenge_methods_supported", list("S256"))
                put("token_endpoint_auth_methods_supported", list("none"))
            }
        )
    }

    // Nothing is stored for a client: its id is its own signed record.
    post(REGISTER) {
        val uris = runCatching {
            Json.parseToJsonElement(call.receiveText()).jsonObject["redirect_uris"]!!.jsonArray
                .map { it.jsonPrimitive.content }
        }.getOrNull()
        if (uris == null || uris.size !in 1..5 || !uris.all { it.length <= 300 && isAllowedRedirect(it) }) {
            call.respondOAuthError("invalid_redirect_uri", "Only Claude can connect to this server")
            return@post
        }
        val registered = JsonArray(uris.map { JsonPrimitive(it) })
        call.respondJson(
            buildJsonObject {
                put("client_id", auth.seal("client", JsonObject(mapOf("uris" to registered))))
                put("redirect_uris", registered)
                put("token_endpoint_auth_method", "none")
            },
            HttpStatusCode.Created
        )
    }

    get(AUTHORIZE) {
        val query = call.request.queryParameters
        val clientId = query["client_id"].orEmpty()
        val redirectUri = query["redirect_uri"].orEmpty()
        val state = query["state"].orEmpty()
        val challenge = query["code_challenge"].orEmpty()
        when {
            !auth.isRegistered(clientId, redirectUri) -> call.respondBadRequestPage()
            query["response_type"] != "code" || challenge.isEmpty() || query["code_challenge_method"] != "S256" ->
                call.redirect(redirectUri, "error" to "invalid_request", "state" to state)
            else -> call.respondForm(clientId, redirectUri, state, challenge)
        }
    }

    post(AUTHORIZE) {
        val form = call.receiveParameters()
        val clientId = form["client_id"].orEmpty()
        val redirectUri = form["redirect_uri"].orEmpty()
        val state = form["state"].orEmpty()
        val challenge = form["code_challenge"].orEmpty()
        if (!auth.isRegistered(clientId, redirectUri) || challenge.isEmpty()) {
            call.respondBadRequestPage()
        } else if (form["action"] != "allow") {
            call.redirect(redirectUri, "error" to "access_denied", "state" to state)
        } else if (!auth.isPassword(form["password"].orEmpty())) {
            delay(FAILED_PASSWORD_DELAY)
            call.respondForm(clientId, redirectUri, state, challenge, "Wrong password")
        } else {
            val code = auth.issue("code", clientId, Auth.CODE_SECONDS, redirectUri, challenge)
            call.redirect(redirectUri, "code" to code, "state" to state)
        }
    }

    post(TOKEN) {
        val form = call.receiveParameters()
        val clientId = form["client_id"].orEmpty()
        if (auth.unseal("client", clientId) == null) {
            call.respondOAuthError("invalid_client", "Unknown client")
            return@post
        }
        val accepted = when (form["grant_type"]) {
            "authorization_code" -> {
                val grant = auth.take("code", form["code"].orEmpty(), clientId)
                grant != null && grant.redirectUri == form["redirect_uri"] &&
                    grant.challenge == Auth.sha256(form["code_verifier"].orEmpty())
            }
            "refresh_token" -> auth.take("refresh", form["refresh_token"].orEmpty(), clientId) != null
            else -> {
                call.respondOAuthError("unsupported_grant_type", "Use authorization_code or refresh_token")
                return@post
            }
        }
        if (!accepted) {
            call.respondOAuthError("invalid_grant", "Connect again")
            return@post
        }
        val claims = auth.accessClaims().mapValues { (_, value) ->
            if (value is Number) JsonPrimitive(value) else JsonPrimitive(value.toString())
        }
        call.response.header("Cache-Control", "no-store")
        call.respondJson(
            buildJsonObject {
                put("access_token", auth.seal("access", JsonObject(claims)))
                put("token_type", "Bearer")
                put("expires_in", Auth.ACCESS_SECONDS)
                put("refresh_token", auth.issue("refresh", clientId, Auth.REFRESH_SECONDS))
            }
        )
    }
}

const val FAILED_PASSWORD_DELAY = 1500L

private fun isLoopback(uri: String): Boolean {
    val parsed = runCatching { URI(uri) }.getOrNull() ?: return false
    return parsed.scheme == "http" && parsed.host in setOf("localhost", "127.0.0.1", "[::1]") &&
        parsed.rawUserInfo == null && parsed.rawFragment == null
}

private fun isAllowedRedirect(uri: String) = uri in CLAUDE_CALLBACKS || isLoopback(uri)

/** Exactly a registered address; an app on this computer may come back on another port. */
private fun Auth.isRegistered(clientId: String, redirectUri: String): Boolean {
    val known = unseal("client", clientId)?.get("uris")?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
        ?: return false
    if (redirectUri in known) return true
    if (!isLoopback(redirectUri)) return false
    val wanted = URI(redirectUri)
    return known.any { isLoopback(it) && URI(it).host == wanted.host && URI(it).path == wanted.path }
}

private suspend fun ApplicationCall.respondJson(json: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(json.toString(), ContentType.Application.Json, status)

private suspend fun ApplicationCall.respondOAuthError(error: String, description: String) = respondJson(
    buildJsonObject {
        put("error", error)
        put("error_description", description)
    },
    HttpStatusCode.BadRequest
)

private suspend fun ApplicationCall.redirect(uri: String, vararg parameters: Pair<String, String>) {
    val target = URLBuilder(uri).apply {
        parameters.filter { it.second.isNotEmpty() }.forEach { this.parameters.append(it.first, it.second) }
    }.buildString()
    response.header("Location", target)
    respondText("", status = HttpStatusCode.SeeOther)
}

private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("'", "&#x27;")

private suspend fun ApplicationCall.respondPage(body: String, status: HttpStatusCode) {
    val nonce = Auth.base64(ByteArray(12).also { SecureRandom().nextBytes(it) })
    response.header(
        "Content-Security-Policy",
        "default-src 'none'; style-src 'nonce-$nonce'; base-uri 'none'; frame-ancestors 'none'"
    )
    response.header("X-Frame-Options", "DENY")
    response.header("Cache-Control", "no-store")
    response.header("Referrer-Policy", "no-referrer")
    respondText(
        """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Connect to My Habits</title>
<style nonce="$nonce">
  :root { color-scheme: light dark; }
  body { font: 16px/1.5 system-ui, sans-serif; max-width: 22rem; margin: 10vh auto; padding: 0 1rem; }
  h1 { font-size: 1.25rem; }
  input { box-sizing: border-box; width: 100%; font: inherit; padding: .5rem; margin: .25rem 0 .75rem; }
  button { font: inherit; padding: .5rem 1rem; margin-right: .5rem; }
  .error { color: #c0392b; }
</style>
</head>
<body>
$body
</body>
</html>""",
        ContentType.Text.Html,
        status
    )
}

private suspend fun ApplicationCall.respondBadRequestPage() = respondPage(
    "<h1>Can't connect</h1><p>That request didn't come from Claude, or it is out of date. " +
        "Start again from Claude.</p>",
    HttpStatusCode.BadRequest
)

private suspend fun ApplicationCall.respondForm(
    clientId: String,
    redirectUri: String,
    state: String,
    challenge: String,
    error: String? = null
) {
    val who = if (isLoopback(redirectUri)) "An app on this computer" else "Claude (${URI(redirectUri).host})"
    val hidden = listOf(
        "client_id" to clientId,
        "redirect_uri" to redirectUri,
        "state" to state,
        "code_challenge" to challenge
    ).joinToString("") { (name, value) -> "<input type=\"hidden\" name=\"$name\" value=\"${escape(value)}\">" }
    val alert = error?.let { "<p class=\"error\" role=\"alert\">${escape(it)}</p>" }.orEmpty()
    respondPage(
        """<h1>Connect to My Habits</h1>
<p><b>$who</b> wants to read your habits and notes, check them off, and add, change or archive habits.</p>
$alert
<form method="post" action="$AUTHORIZE">
$hidden
<label>Password<input type="password" name="password" autocomplete="current-password" required></label>
<button type="submit" name="action" value="allow">Sign in and allow</button>
<button type="submit" name="action" value="deny" formnovalidate>Cancel</button>
</form>""",
        if (error == null) HttpStatusCode.OK else HttpStatusCode.Unauthorized
    )
}
