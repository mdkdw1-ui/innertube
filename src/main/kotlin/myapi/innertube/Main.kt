package myapi.innertube

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ExtractResponse(
    val ok: Boolean,
    val url: String? = null,
    val ua: String? = null,
    val client: String? = null,
    val expires_in: Int? = null,
    val error: String? = null
)

fun main() {
    val port = System.getenv("INNERTUBE_PORT")?.toIntOrNull() ?: 8787

    embeddedServer(Netty, port = port, host = "127.0.0.1") {
        install(ContentNegotiation) {
            json(Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            })
        }

        routing {
            get("/health") {
                call.respond(mapOf("ok" to true))
            }

            get("/extract") {
                val videoId = call.request.queryParameters["v"]
                if (videoId.isNullOrBlank()) {
                    call.respond(HttpStatusCode.BadRequest, ExtractResponse(ok = false, error = "missing video id"))
                    return@get
                }

                try {
                    // TODO: InnerTubeX extractor 연결
                    call.respond(ExtractResponse(ok = false, error = "extractor not wired yet"))
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.InternalServerError, ExtractResponse(ok = false, error = e::class.simpleName))
                }
            }
        }
    }.start(wait = true)
}
