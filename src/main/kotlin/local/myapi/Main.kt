package local.myapi

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ResolveRequest(val videoId: String)

@Serializable
data class ResolveResponse(
    val ok: Boolean,
    val videoId: String? = null,
    val audioUrl: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val expiresAt: Long? = null,
    val transport: String? = null,
    val client: String? = null,
    val itag: Int? = null,
    val mime: String? = null,
    val requireBoundedRange: Boolean? = null,
    val useRangeChunks: Boolean? = null,
    val rangeChunkSizeBytes: Long? = null,
    val reason: String? = null
)

val json = Json { ignoreUnknownKeys = true }

fun main() {
    embeddedServer(CIO, port = 8899, host = "127.0.0.1") {
        install(ContentNegotiation) {
            json(json)
        }

        routing {
            get("/health") {
                call.respondText("ok", ContentType.Text.Plain)
            }

            post("/resolve") {
                val req = call.receive<ResolveRequest>()
                val result = runCatching {
                    extractAudio(req.videoId)
                }.getOrElse {
                    ResolveResponse(
                        ok = false,
                        videoId = req.videoId,
                        reason = it::class.simpleName
                    )
                }

                call.respond(
                    if (result.ok) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable,
                    result
                )
            }

            post("/preload") {
                val req = call.receive<ResolveRequest>()
                val result = runCatching {
                    extractAudio(req.videoId)
                }.getOrElse {
                    ResolveResponse(
                        ok = false,
                        videoId = req.videoId,
                        reason = it::class.simpleName
                    )
                }

                call.respond(HttpStatusCode.OK, result)
            }
        }
    }.start(wait = true)
}

suspend fun extractAudio(videoId: String): ResolveResponse {
    val httpClient = HttpClient(OkHttp)
    val tube = InnerTube(httpClient = httpClient)

    return try {
        val configStore = RemotePlayerConfigStore(
            httpClient = tube.httpClient,
            repository = com.metrolist.innertubex.cipher.PlayerConfigRepository.disabled()
        )

        val cipher = YouTubeCipherService(tube.httpClient, configStore)

        val extractor = InnerTubeExtractor(
            configParser = YtConfigParserImpl(
                tube.httpClient,
                tube,
                configStore,
                cipherService = cipher
            ),
            cipherService = cipher,
            innerTube = tube
        )

        val hints = ContentHints(wantVideo = false).withStreamCapabilities(
            allowHls = true,
            allowSabr = true,
            allowBoundedRange = true,
            allowProgressive = true
        )

        val stream = extractor.extract(
            videoId = videoId,
            hints = hints,
            audioQuality = AudioQuality.MP4
        ) ?: return ResolveResponse(
            ok = false,
            videoId = videoId,
            reason = "NO_PLAYABLE_STREAM"
        )

        ResolveResponse(
            ok = true,
            videoId = stream.videoId,
            audioUrl = stream.audioUrl,
            headers = stream.headers,
            expiresAt = stream.expiresAt?.toEpochMilli()?.div(1000),
            transport = when {
                stream.sabrBootstrap != null -> "SABR"
                stream.mimeType == "application/x-mpegURL" -> "HLS"
                else -> "DIRECT"
            },
            client = stream.clientName,
            itag = stream.itag,
            mime = stream.mimeType,
            requireBoundedRange = stream.requireBoundedRange,
            useRangeChunks = stream.useRangeChunks,
            rangeChunkSizeBytes = stream.rangeChunkSizeBytes
        )
    } finally {
        tube.close()
        httpClient.close()
    }
}
