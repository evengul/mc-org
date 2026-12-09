// An image's caption in the design form (MCO-843, DesignImageFields.kt) saves on its own, through
// its image's details route, when it changes. The field sits inside the design's form, where Enter
// would submit the whole design: here it saves the caption instead, as leaving the field does.
//
// Delegated from the document, so the fields an htmx swap draws need no wiring.

document.addEventListener('keydown', function (event) {
    if (event.key !== 'Enter' || event.isComposing) return;
    const field = event.target.closest ? event.target.closest('[data-image-caption]') : null;
    if (!field) return;
    event.preventDefault();
    field.dispatchEvent(new Event('change', { bubbles: true }));
});
