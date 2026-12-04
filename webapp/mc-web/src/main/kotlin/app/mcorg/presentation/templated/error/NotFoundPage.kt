package app.mcorg.presentation.templated.error

import app.mcorg.domain.model.user.TokenProfile

fun notFoundPage(user: TokenProfile? = null): String = errorPageLayout(
    heading = "Page not found",
    body = "That page doesn't exist or has moved.",
    ctaText = "Back to worlds",
    ctaHref = "/worlds",
    user = user,
)
