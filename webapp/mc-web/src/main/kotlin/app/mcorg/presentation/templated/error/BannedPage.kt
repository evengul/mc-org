package app.mcorg.presentation.templated.error

import app.mcorg.domain.model.user.TokenProfile

const val BANNED_TITLE = "Account suspended"
const val BANNED_MESSAGE =
    "Your account has been suspended from Seam. If you believe this is in error, contact support."

fun bannedPage(user: TokenProfile? = null): String = errorPageLayout(
    heading = BANNED_TITLE,
    body = BANNED_MESSAGE,
    user = user,
)
