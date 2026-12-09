package app.mcorg.domain.model.idea

import kotlinx.serialization.Serializable

/**
 * Credit for one part of a design, beside its designer ([Author]): "Shulker box crafter:
 * AcaciaMeow, Mangelious", "Inspiration: Ilmango" (MCO-837). Archive posts credit people per part
 * of a farm, and the designer alone could not say that.
 *
 * Empty [names] is the answer "nobody knows who did this part", the same state [Author.Unknown] is
 * for the designer. The word "Unknown" is never stored as a name (MCO-453).
 *
 * Not an [Author]: a credit says nothing about who made the design, so the sharing check
 * (`SharingNeeds`) and the cards never read it.
 */
@Serializable
data class DesignCredit(val role: String, val names: List<String> = emptyList()) {
    val namesUnknown: Boolean get() = names.isEmpty()
}
