/**
 * item-search.js — the one `selectSearchedItem` (MCO-547).
 *
 * `/items/search` renders every result as a `.item-search-option`, whichever page asked, and the
 * click listener below picks it. It was an inline `onclick="selectSearchedItem(this)"` until
 * MCO-789, which every host had to answer with a global of that name. There used to be three — one
 * per host, each addressing its own fields by id — and the draft form's two combos in one `<form>`
 * showed why that cannot scale: two globals of one name, the later definition wins (MCO-417).
 * It stays on `window` because checklist.js picks an option with it from the keyboard.
 *
 * This one resolves the fields from the clicked option's own combo instead. Every host renders
 * the same shape: a `.item-search-combo` holding a `.item-search-input`, a `.item-search-results`
 * the endpoint fills, a hidden `.item-search-selected-id`, and optionally a
 * `.item-search-selected-label`. Ids stay where other scripts address a field directly.
 *
 * The production and resource-detail panels (resource-panel.js) intercept the click in the
 * capture phase and stop it, so this never runs for their combos. The listener is on the bubble
 * phase for that reason, and so the design form's capture-phase reader still sees the option
 * before the pick empties the list.
 */
window.selectSearchedItem = function (option) {
    var combo = option.closest('.item-search-combo');
    if (!combo) return;
    var idField = combo.querySelector('.item-search-selected-id');
    var label = combo.querySelector('.item-search-selected-label');
    var input = combo.querySelector('.item-search-input');
    var results = option.closest('.item-search-results');
    if (idField) idField.value = option.dataset.itemId;
    if (label) label.textContent = option.dataset.itemName;
    if (input) input.value = option.dataset.itemName;
    if (results) results.innerHTML = '';
};

document.addEventListener('click', function (e) {
    var option = e.target instanceof Element && e.target.closest('.item-search-option');
    if (option) window.selectSearchedItem(option);
});

/**
 * The field's × (ItemSearchField.kt): empties the text and the results, and the pick when the field
 * sits in a combo, then hands focus back to the input so the next search can be typed straight away
 * (on a phone the keyboard stays up). Null-safe throughout: the production and resource panels'
 * fields have no combo, and the checklist's combo has no label.
 *
 *
 * Two htmx steps after that. `htmx:abort` stops a search already in flight, which otherwise
 * repainted the old results under the emptied input. An `input` event then runs htmx's own search
 * once more with the empty value: it resets the `changed` filter, which still held the old text
 * and so sent nothing when the same text was searched again. A blank `q` is answered with an
 * empty list before any database read (SearchItemsPipeline).
 */
document.addEventListener('click', function (e) {
    var clear = e.target instanceof Element && e.target.closest('.item-search-clear');
    if (!clear) return;
    var field = clear.closest('.item-search-field');
    if (!field) return;
    var input = field.querySelector('input');
    var results = field.querySelector('.item-search-results');
    if (input) input.value = '';
    if (results) results.innerHTML = '';
    var combo = field.closest('.item-search-combo');
    if (combo) {
        var idField = combo.querySelector('.item-search-selected-id');
        var label = combo.querySelector('.item-search-selected-label');
        if (idField) idField.value = '';
        if (label) label.textContent = '';
    }
    if (input) {
        input.focus();
        if (window.htmx) window.htmx.trigger(input, 'htmx:abort');
        input.dispatchEvent(new Event('input', { bubbles: true }));
    }
});

/**
 * The combo's readers, for the design form's two scripts (design-form.js, design-ways.js), which
 * both read a combo once its pick has filled it.
 */

/** The id the combo currently holds, or '': the only way anything should read a picked item. */
window.selectedItemIn = function (combo) {
    var field = combo && combo.querySelector('.item-search-selected-id');
    return field ? field.value.trim() : '';
};

/**
 * The picked item's name for a row, without the catalog's " (Item)" / " (Block)", or the id when no
 * label was set. Kotlin's `itemDisplayName` is the server-side twin, and the two must agree or a row
 * reads differently after a reload (MCO-445).
 */
window.selectedItemLabelIn = function (combo) {
    var label = combo && combo.querySelector('.item-search-selected-label');
    var name = label ? label.textContent.trim() : '';
    return name.replace(/ \((Block|Item)\)$/, '') || window.selectedItemIn(combo);
};

window.clearSelectedItem = function (combo) {
    if (!combo) return;
    combo.querySelector('.item-search-selected-id').value = '';
    combo.querySelector('.item-search-selected-label').textContent = '';
    combo.querySelector('.item-search-input').value = '';
};
