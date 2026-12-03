package myapi.innertube

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.cio.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class PreloadRequest(val videoId: String)

@Serializable
data class ResolveRequest(val videoId: String)

@Serializable
data class ResolveResponse(
    val ok: Boolean,
    val videoId: String,
    val audioUrl: String? = null,
    val expiresAt: Long? = null,
    val cached: Boolean = false,
    val error: String? = null
)

private data class CachedStream(
    val audioUrl: String,
    val expiresAt: Long
)

private val streamCache = ConcurrentHashMap<String, CachedStream>()
private val extracting = ConcurrentHashMap.newKeySet<String>()

private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

private fun extractWithYtDlp(videoId: String): String {
    val process = ProcessBuilder(
        "yt-dlp",
        "--no-playlist",
        "--no-warnings",
        "-f", "bestaudio[ext=m4a]/bestaudio",
        "-g",
        "https://www.youtube.com/watch?v=$videoId"
    ).redirectErrorStream(true).start()

    val output = process.inputStream.bufferedReader().readText()
    val exited = process.waitFor()
    if (exited != 0) {
        throw IllegalStateException("yt-dlp failed: ${output.take(300)}")
    }

    val url = output.line().orEmpty()
    if (url.isBlank()) {
        throw IllegalStateException("yt-dlp returned no url")
    }
    return url
}

private suspend fun extractAndCache(videoId: String): CachedStream {
    if (extracting.contains(videoId)) {
        repeat(120) {
            delay(500)
            streamCache[videoId]?.let { return it }
        }
        throw IllegalStateException("extraction still in progress")
    }

    extracting.add(videoId)
    try {
        val url = withContext(Dispatchers.IO) {
            extractWithYtDlp(videoId)
        }
        val cached = CachedStream(
            audioUrl = url,
            expiresAt = System.currentTimeMillis() / 1000 + 6 * 60 * 60
        )
        streamCache[videoId] = cached
        return cached
    } finally {
        extracting.remove(videoId)
    }
}

fun main() {
    val port = System.getenv("INNERTUBE_PORT")?.toIntOrNull() ?: 8787

    embeddedServer(CIO, port = port, host = "127.0.0.1") {
        install(ContentNegotiation) {
            json(json)
        }

        routing {
            get("/health") {
                call.respond(mapOf("ok" to true))
            }

            post("/preload") {
                val req = call.receive<PreloadRequest>()
                val videoId = req.videoId.trim()

                if (videoId.isBlank()) {
                    call.respond(HttpStatusCode.BadRequest, ResolveResponse(
                        ok = false,
                        videoId = videoId,
                        error = "missing videoId"
                    ))
                    return@post
                }

                val cached = streamCache[videoId]
                if (cached != null && cached.expiresAt > System.currentTimeMillis() / 1000) {
                    call.respond(HttpStatusCode.OK, ResolveResponse(
                        ok = true,
                        videoId = videoId,
                        audioUrl = cached.audioUrl,
                        expiresAt = cached.expiresAt,
                        cached = true
                    ))
                    return@post
                }

                if (extracting.contains(videoId)) {
                    call.respond(HttpStatusCode.Accepted, ResolveResponse(
                        ok = true,
                        videoId = videoId,
                        cached = false
                    ))
                    return@post
                }

                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        extractAndCache(videoId)
                    } catch (_: Exception) {
                    }
                }

                call.respond(HttpStatusCode.Accepted, ResolveResponse(
                    ok = true,
                    videoId = videoId,
                    cached = false
                ))
            }

            post("/resolve") {
                val req = call.receive<ResolveRequest>()
                val videoId = req.videoId.trim()

                if (videoId.isBlank()) {
                    call.respond(HttpStatusCode.BadRequest, ResolveResponse(
                        ok = false,
                        videoId = videoId,
                        error = "missing videoId"
                    ))
                    return@post
                }

                val cached = streamCache[videoId]
                if (cached != null && cached.expiresAt > System.currentTimeMillis() / 1000) {
                    call.respond(ResolveResponse(
                        ok = true,
                        videoId = videoId,
                        audioUrl = cached.audioUrl,
                        expiresAt = cached.expiresAt,
                        cached = true
                    ))
                    return@post
                }

                try {
                    val result = withTimeout(60_000L) {
                        extractAndCache(videoId)
                    }
                    call.respond(ResolveResponse(
                        ok = true,
                        videoId = videoId,
                        audioUrl = result.audioUrl,
                        expiresAt = result.expiresAt,
                        cached = false
                    ))
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.InternalServerError, ResolveResponse(
                        ok = false,
                        videoId = videoId,
                        error = e.message?.take(300) ?: e::class.simpleName
                    ))
                }
            }

            get("/extract") {
                val videoId = call.request.queryParameters["v"]

                if (videoId.isNullOrBlank()) {
                    call.respond(HttpStatusCode.BadRequest, ResolveResponse(
                        ok = false,
                        videoId = "",
                        error = "missing video id"
                    ))
                    return@get
                }

                try {
                    val result = extractAndCache(videoId)
                    call.respond(ResolveResponse(
                        ok = true,
                        videoId = videoId,
                        audioUrl = result.audioUrl,
                        expiresAt = result.expiresAt
                    ))
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.InternalServerError, ResolveResponse(
                        ok = false,
                        videoId = videoId,
                        error = e.message?.take(300) ?: e::class.simpleName
                    ))
                }
            }
        }
    }.start(wait = true)
}
