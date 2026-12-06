package com.orqen.harness.aipass

import com.orqen.harness.model.parseCustomProviderHeaders
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** Where a discovered model really came from. */
enum class AiPassModelSource(val storageId: String) {
    /** `/models` catalog of the configured OpenAI/Anthropic-compatible gateway. */
    GATEWAY_CATALOG("gateway_catalog"),

    /** Model picker of the signed-in AiPASS page inside Orqen's WebView. */
    WEB_SESSION("web_session"),
}

data class AiPassDiscoveredModel(
    val id: String,
    val displayName: String,
    val source: AiPassModelSource,
)

/**
 * Result of a discovery attempt. [errorMessage] is populated when the provider did not report a
 * catalog, so the UI can say "not supported" instead of showing invented models.
 */
data class AiPassModelCatalog(
    val models: List<AiPassDiscoveredModel> = emptyList(),
    val source: AiPassModelSource? = null,
    val errorMessage: String? = null,
    val httpStatus: Int? = null,
) {
    val isEmpty: Boolean get() = models.isEmpty()
    val isVerified: Boolean get() = models.isNotEmpty()
}

data class AiPassDiscoveryRequest(
    val url: String,
    val headers: Map<String, String>,
)

data class AiPassFetchResult(
    val httpStatus: Int,
    val body: String,
    val errorMessage: String? = null,
) {
    val isSuccess: Boolean get() = errorMessage == null && httpStatus in 200..299
}

fun interface AiPassCatalogFetcher {
    suspend fun fetch(request: AiPassDiscoveryRequest): AiPassFetchResult
}

/** Parses OpenAI-style and Anthropic-style model catalogs without inventing entries. */
object AiPassModelCatalogParser {
    fun parse(body: String): List<AiPassDiscoveredModel> {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return emptyList()
        val root = runCatching { JSONObject(trimmed) }.getOrNull()
        val array = root?.optJSONArray("data")
            ?: root?.optJSONArray("models")
            ?: runCatching { JSONArray(trimmed) }.getOrNull()
            ?: return emptyList()
        val seen = LinkedHashSet<String>()
        val models = mutableListOf<AiPassDiscoveredModel>()
        for (index in 0 until array.length()) {
            val element = array.opt(index)
            val id: String
            val display: String
            when (element) {
                is JSONObject -> {
                    id = element.optString("id")
                        .ifBlank { element.optString("model") }
                        .ifBlank { element.optString("name") }
                        .trim()
                    display = element.optString("display_name")
                        .ifBlank { element.optString("displayName") }
                        .ifBlank { element.optString("name") }
                        .ifBlank { id }
                        .trim()
                }
                is String -> {
                    id = element.trim()
                    display = id
                }
                else -> continue
            }
            if (id.isBlank()) continue
            if (!seen.add(id.lowercase())) continue
            models += AiPassDiscoveredModel(id = id, displayName = display.ifBlank { id }, source = AiPassModelSource.GATEWAY_CATALOG)
        }
        return models
    }
}

/** URL + header derivation for the models endpoint, kept pure for unit tests. */
object AiPassModelDiscoveryUrls {

    fun modelsUrl(endpointUrl: String): String {
        var base = endpointUrl.trim().trimEnd('/')
        base = base.removeSuffix("/chat/completions")
        base = base.removeSuffix("/messages")
        base = base.trimEnd('/')
        if (base.isBlank()) return ""
        return if (base.endsWith("/models")) base else "$base/models"
    }

    fun headers(config: AiPassProviderConfig, secret: String): Map<String, String> {
        val headers = linkedMapOf("Accept" to "application/json")
        val trimmedSecret = secret.trim()
        if (trimmedSecret.isNotBlank()) {
            when (config.authType) {
                AiPassAuthType.BEARER_TOKEN, AiPassAuthType.SESSION_TOKEN ->
                    headers["Authorization"] = "Bearer $trimmedSecret"
                AiPassAuthType.API_KEY ->
                    if (config.wireProtocol == AiPassWireProtocol.ANTHROPIC_MESSAGES) {
                        headers["x-api-key"] = trimmedSecret
                        headers["anthropic-version"] = "2023-06-01"
                    } else {
                        headers["Authorization"] = "Bearer $trimmedSecret"
                    }
            }
        }
        parseCustomProviderHeaders(config.customHeaders)?.forEach { (key, value) ->
            headers[key] = value
        }
        return headers
    }
}

/** Real HTTP GET against the configured gateway's `/models` endpoint. */
class HttpAiPassCatalogFetcher : AiPassCatalogFetcher {
    override suspend fun fetch(request: AiPassDiscoveryRequest): AiPassFetchResult {
        val connection = runCatching { URL(request.url).openConnection() as HttpURLConnection }
            .getOrElse { error ->
                return AiPassFetchResult(
                    httpStatus = 0,
                    body = "",
                    errorMessage = "Invalid AiPASS models URL: ${error.message}",
                )
            }
        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            request.headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
            AiPassFetchResult(httpStatus = status, body = body)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AiPassFetchResult(
                httpStatus = 0,
                body = "",
                errorMessage = error.message ?: error.javaClass.simpleName,
            )
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * Native AiPASS model discovery.
 *
 * Order of preference is the configured gateway catalog, then the signed-in AiPASS page's own
 * model picker. Nothing is cached as verified unless a provider surface actually reported it.
 */
class NativeAiPassModelDiscovery(
    private val fetcher: AiPassCatalogFetcher = HttpAiPassCatalogFetcher(),
    private val webModels: suspend () -> List<String> = { AiPassWebBridge.discoverModels() },
    private val isWebSessionAttached: () -> Boolean = { AiPassWebBridge.isAttached() },
) {

    suspend fun discover(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassModelCatalog {
        val safe = config.sanitized()
        var gatewayFailure: AiPassModelCatalog? = null

        if (safe.endpointUrl.isNotBlank()) {
            if (AiPassBridgeAdapter.isUnsupportedWebPortalEndpoint(safe.endpointUrl)) {
                gatewayFailure = AiPassModelCatalog(
                    errorMessage = AiPassBridgeAdapter.UNSUPPORTED_PORTAL_REASON,
                )
            } else if (secret.isBlank()) {
                gatewayFailure = AiPassModelCatalog(
                    errorMessage = "An AiPASS credential is required before models can be listed.",
                )
            } else {
                val url = AiPassModelDiscoveryUrls.modelsUrl(safe.endpointUrl)
                val result = try {
                    fetcher.fetch(
                        AiPassDiscoveryRequest(
                            url = url,
                            headers = AiPassModelDiscoveryUrls.headers(safe, secret),
                        ),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    AiPassFetchResult(0, "", error.message ?: error.javaClass.simpleName)
                }
                if (result.isSuccess) {
                    val models = AiPassModelCatalogParser.parse(result.body)
                    if (models.isNotEmpty()) {
                        return AiPassModelCatalog(
                            models = models,
                            source = AiPassModelSource.GATEWAY_CATALOG,
                            httpStatus = result.httpStatus,
                        )
                    }
                    gatewayFailure = AiPassModelCatalog(
                        errorMessage = "The AiPASS gateway answered but reported no models.",
                        httpStatus = result.httpStatus,
                    )
                } else {
                    val reason = result.errorMessage
                        ?: when (result.httpStatus) {
                            404, 405 -> "This AiPASS endpoint does not expose a model catalog (HTTP ${result.httpStatus})."
                            401, 403 -> "AiPASS rejected the credential while listing models (HTTP ${result.httpStatus}). Sign in again."
                            else -> "AiPASS model discovery failed (HTTP ${result.httpStatus})."
                        }
                    gatewayFailure = AiPassModelCatalog(
                        errorMessage = reason,
                        httpStatus = result.httpStatus,
                    )
                }
            }
        }

        val web = discoverFromWebSession()
        if (web.isNotEmpty()) {
            return AiPassModelCatalog(
                models = web.map {
                    AiPassDiscoveredModel(
                        id = it,
                        displayName = it,
                        source = AiPassModelSource.WEB_SESSION,
                    )
                },
                source = AiPassModelSource.WEB_SESSION,
            )
        }

        return gatewayFailure ?: AiPassModelCatalog(
            errorMessage = "No AiPASS model catalog is available. Sign in at AiPASS in the AiPASS tab " +
                "or configure an authorized gateway endpoint.",
        )
    }

    private suspend fun discoverFromWebSession(): List<String> {
        val attached = runCatching { isWebSessionAttached() }.getOrDefault(false)
        if (!attached) return emptyList()
        return runCatching { webModels() }.getOrDefault(emptyList())
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
    }
}
