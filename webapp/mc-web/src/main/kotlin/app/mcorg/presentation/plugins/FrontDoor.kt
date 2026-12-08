package app.mcorg.presentation.plugins

import io.ktor.server.application.Application

/**
 * The response headers and the two gates that can refuse a request before routing, in the order
 * that makes both hold.
 *
 * All three intercept `ApplicationCallPipeline.Plugins`, which runs interceptors in the order they
 * were added, and a gate's refusal calls `finish()`. So the headers go first: a gate installed
 * ahead of them would send its 401, 403 or 503 with no CSP, no nosniff and no X-Frame-Options
 * (MCO-430). Their interceptor only appends headers and serves nothing, so it being first does not
 * let anything through to a caller who went around the edge.
 *
 * Then the edge gate ahead of the preview gate: a request that skipped Cloudflare is refused
 * before it is asked for the preview password (MCO-274).
 */
internal fun Application.configureFrontDoor() {
    configureHTTP()
    configureEdgeOriginGate()
    configurePreviewGate()
}
