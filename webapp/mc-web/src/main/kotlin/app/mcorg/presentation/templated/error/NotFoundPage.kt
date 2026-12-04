package app.mcorg.presentation.templated.error

fun notFoundPage(): String = errorPageLayout(
    heading = "Page not found",
    body = "That page doesn't exist or has moved.",
    ctaText = "Back to worlds",
    ctaHref = "/worlds",
)
