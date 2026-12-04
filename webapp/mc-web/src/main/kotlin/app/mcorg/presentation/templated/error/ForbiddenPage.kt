package app.mcorg.presentation.templated.error

import app.mcorg.domain.model.user.TokenProfile

/** @param reason why this person was refused, in the words the refusing plugin chose. */
fun forbiddenPage(reason: String, user: TokenProfile? = null): String = errorPageLayout(
    heading = "No access",
    body = reason,
    ctaText = "Back to worlds",
    ctaHref = "/worlds",
    user = user,
)
