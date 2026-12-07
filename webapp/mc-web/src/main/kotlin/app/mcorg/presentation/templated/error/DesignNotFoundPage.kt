package app.mcorg.presentation.templated.error

import app.mcorg.domain.model.user.TokenProfile

/**
 * A design that cannot be opened (MCO-743 S4): one that isn't shared, one that was deleted and one
 * that never existed all read the same, so the page tells no one which it was. Drawn in the
 * visitor's shell when no one is signed in, since a design link is what a visitor arrives by.
 */
fun designNotFoundPage(user: TokenProfile?, signInHref: String): String = errorPageLayout(
    heading = "Page not found",
    body = "There is nothing at this address. A design that isn't shared can only be opened by the player who made it.",
    ctaText = "Browse designs",
    ctaHref = "/designs",
    user = user,
    signInHref = signInHref,
)
