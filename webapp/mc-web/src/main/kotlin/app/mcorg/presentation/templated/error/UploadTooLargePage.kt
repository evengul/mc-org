package app.mcorg.presentation.templated.error

import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.presentation.plugins.UPLOAD_TOO_LARGE_MESSAGE

/**
 * The schematic import modal is a plain multipart POST that navigates to its review page, so a
 * refused upload lands here as a whole page rather than as a fragment.
 */
fun uploadTooLargePage(user: TokenProfile? = null): String = errorPageLayout(
    heading = "Upload too large",
    body = UPLOAD_TOO_LARGE_MESSAGE,
    ctaText = "Back to worlds",
    ctaHref = "/worlds",
    user = user,
)
