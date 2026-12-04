package app.mcorg.test

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * The request an undo toast's button sends (`undoToast`, MCO-615), read off a response body, so a
 * test can press Undo the way htmx would: same verb, same url, `hx-vals` as form parameters.
 */
data class UndoRequest(
    val toastId: String,
    val method: HttpMethod,
    val url: String,
    val params: List<Pair<String, String>>,
    val target: String?,
)

private val TOAST = Regex("""<li id="(undo-[^"]+)"[^>]*>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL)
private val UNDO_BUTTON = Regex("""<button[^>]*class="[^"]*alert-dialog__undo[^"]*"[^>]*>""")
private val VERB = Regex("""hx-(get|post|put|patch|delete)="([^"]*)"""")
private fun attr(tag: String, name: String) = Regex("""$name="([^"]*)"""").find(tag)?.groupValues?.get(1)?.unescapeHtml()

private fun String.unescapeHtml() =
    replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

/** Every undo toast in [body], in order. */
fun undoRequests(body: String): List<UndoRequest> = TOAST.findAll(body).map { toast ->
    val button = UNDO_BUTTON.find(toast.groupValues[2])?.value
        ?: error("undo toast ${toast.groupValues[1]} has no undo button")
    val (verb, url) = VERB.find(button)?.destructured ?: error("undo button sends no request: $button")
    val vals = attr(button, "hx-vals")?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
    UndoRequest(
        toastId = toast.groupValues[1],
        method = HttpMethod.parse(verb.uppercase()),
        url = url.unescapeHtml(),
        params = vals.map { (k, v) -> k to ((v as? JsonPrimitive)?.contentOrNull ?: v.toString()) },
        target = attr(button, "hx-target"),
    )
}.toList()

/** The one undo toast in [body]; fails when there is none or several. */
fun undoRequest(body: String): UndoRequest =
    undoRequests(body).singleOrNull() ?: error("expected exactly one undo toast, found ${undoRequests(body).size}")

/** Presses Undo: sends [undo] as htmx would. */
suspend fun HttpClient.sendUndo(undo: UndoRequest, block: HttpRequestBuilder.() -> Unit = {}): HttpResponse =
    request(undo.url) {
        method = undo.method
        if (undo.params.isNotEmpty()) {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(undo.params.formUrlEncode())
        }
        block()
    }
