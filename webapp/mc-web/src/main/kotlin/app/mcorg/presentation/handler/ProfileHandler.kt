package app.mcorg.presentation.handler

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.head.PlayerHeads
import app.mcorg.pipeline.profile.handleGetProfile
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.cacheControl
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.html.img
import kotlinx.html.stream.createHTML

class ProfileHandler {
    fun Route.profileRoutes() {
        route("/profile") {
            get {
                call.handleGetProfile()
            }
            get("/head") {
                call.handleGetHeadSlot(PlayerHeads.default)
            }
            get("/head.png") {
                call.handleGetHeadImage(PlayerHeads.default)
            }
        }
    }
}

/** Longer than the browser cache of the slot: the image URL changes with every refresh (`?v=`). */
private const val HEAD_IMAGE_MAX_AGE_SECONDS = 86_400

private const val HEAD_SLOT_MAX_AGE_SECONDS = 3_600

/**
 * What goes inside the header's and the drawer's head slot (MCO-722): an `<img>` when the player
 * has a head, nothing (204, so htmx leaves the empty slot alone) when not. The slot asks on load,
 * so this is where a first view fetches from Mojang, and a page render never waits on it. An image
 * is emitted only once one is stored, which is why a failed fetch can never show a broken image.
 */
suspend fun ApplicationCall.handleGetHeadSlot(heads: PlayerHeads) {
    val user = getUser()
    val head = (heads.headFor(user.uuid) as? Result.Success)?.value
    if (head?.png == null) {
        // Not cached: a first view or a new skin makes a head a moment later, and a cached "none"
        // would hide it for an hour.
        response.headers.append(HttpHeaders.CacheControl, "no-cache")
        respond(HttpStatusCode.NoContent)
        return
    }
    response.cacheControl(CacheControl.MaxAge(maxAgeSeconds = HEAD_SLOT_MAX_AGE_SECONDS, visibility = CacheControl.Visibility.Private))
    val html = createHTML().img(alt = "", src = "/profile/head.png?v=${head.version}", classes = "player-head__img")
    respondHtml(html)
}

/** The stored image, from our own origin: 404 when there is none. Goes through the same once-a-day cache as the slot. */
suspend fun ApplicationCall.handleGetHeadImage(heads: PlayerHeads) {
    val user = getUser()
    val head = (heads.headFor(user.uuid) as? Result.Success)?.value
    val png = head?.png
    if (png == null) {
        respond(HttpStatusCode.NotFound)
        return
    }
    response.cacheControl(CacheControl.MaxAge(maxAgeSeconds = HEAD_IMAGE_MAX_AGE_SECONDS, visibility = CacheControl.Visibility.Private))
    respondBytes(png, ContentType.Image.PNG)
}
