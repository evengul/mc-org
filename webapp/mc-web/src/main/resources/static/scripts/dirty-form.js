// "Unsaved changes" on a settings form (MCO-731). A form marked `data-dirty-form` remembers what its
// fields held when the page (or the htmx swap that drew it) arrived, and shows its
// `[data-dirty-flag]` while any field differs from that. Nothing is sent from here: the Save
// button sends the form, and the response redraws it, which starts the comparison over.
//
// Delegated from the document, so a form drawn by a swap needs no wiring.

function snapshot(form) {
    const values = {};
    for (const el of form.elements) {
        if (!el.name) continue;
        values[el.name] = el.type === 'checkbox' ? String(el.checked) : el.value;
    }
    return values;
}

function isDirty(form) {
    const initial = form.__dirtyInitial;
    if (!initial) return false;
    const now = snapshot(form);
    return Object.keys(now).some(function (name) { return now[name] !== initial[name]; });
}

function refresh(form) {
    if (!form.__dirtyInitial) form.__dirtyInitial = snapshot(form);
    const dirty = isDirty(form);
    form.querySelectorAll('[data-dirty-flag]').forEach(function (flag) {
        flag.classList.toggle('is-hidden', !dirty);
    });
    // Saved is true of the stored state, not of what is being typed now.
    if (dirty) form.querySelectorAll('.settings-form__saved').forEach(function (note) { note.remove(); });
}

function onEdit(event) {
    const form = event.target.closest && event.target.closest('form[data-dirty-form]');
    if (form) refresh(form);
}

document.addEventListener('input', onEdit);
document.addEventListener('change', onEdit);

function prime(root) {
    root.querySelectorAll('form[data-dirty-form]').forEach(function (form) {
        if (!form.__dirtyInitial) form.__dirtyInitial = snapshot(form);
    });
}

document.addEventListener('DOMContentLoaded', function () { prime(document); });
// A form drawn by a swap is primed when it arrives.
document.addEventListener('htmx:after:swap', function () { prime(document); });
