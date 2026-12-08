// The app's shared vocabulary of small behaviours (MCO-789): a `data-` attribute on the element,
// and one delegated listener here per behaviour, instead of an inline on* handler per site. The
// CSP's 'unsafe-inline' (MCO-415) cannot go while any inline handler is left.
//
// One name per behaviour. The attribute is `data-<name>`; `data-on-success` (below) lists the
// same names as tokens, so a verb means one thing in both places: both call the same function.
//
//   data-open-dialog="<id>"       click: showModal() the dialog with that id, and close the
//                                 <details> menu the trigger sits in, if any.
//   data-close-dialog             click: close the dialog the trigger sits in.
//   data-close-on-backdrop        on a <dialog>: a click on the backdrop (the dialog itself, not
//                                 its content) closes it.
//   data-remove-closest="<sel>"   click: remove the trigger's closest ancestor matching <sel>.
//   data-submit-progress="<id>"   on a <form>: on submit, add `is-uploading` to the element with
//                                 that id. For a plain (non-htmx) post that takes a while.
//   data-on-success="<tokens>"    on an htmx element: once its own request answers below 400, run
//                                 each token in ON_SUCCESS, in order (MCO-790; hx.kt's OnSuccess).
//
// A behaviour that belongs to one feature keeps a namespaced hook in that feature's file
// (`data-task-add-toggle`, `data-farm-cancel`, …) rather than growing this list.

function closeDialog(el) {
  const dialog = el.closest('dialog');
  if (dialog && dialog.open) dialog.close();
}

function removeClosest(el, selector) {
  const victim = selector && el.closest(selector);
  if (victim) victim.remove();
}

document.addEventListener('click', function (e) {
  const target = e.target;
  if (!(target instanceof Element)) return;

  const opener = target.closest('[data-open-dialog]');
  if (opener) {
    const dialog = document.getElementById(opener.getAttribute('data-open-dialog'));
    const menu = opener.closest('details[open]');
    if (menu) menu.removeAttribute('open');
    if (dialog instanceof HTMLDialogElement && !dialog.open) dialog.showModal();
    return;
  }

  const closer = target.closest('[data-close-dialog]');
  if (closer) {
    closeDialog(closer);
    return;
  }

  const remover = target.closest('[data-remove-closest]');
  if (remover) {
    removeClosest(remover, remover.getAttribute('data-remove-closest'));
    return;
  }

  if (target instanceof HTMLDialogElement && target.hasAttribute('data-close-on-backdrop') && target.open) {
    target.close();
  }
});

document.addEventListener('submit', function (e) {
  const form = e.target;
  if (!(form instanceof HTMLFormElement) || !form.hasAttribute('data-submit-progress')) return;
  const progress = document.getElementById(form.getAttribute('data-submit-progress'));
  if (progress) progress.classList.add('is-uploading');
});

// What `data-on-success` can ask for. A new action is one line here and one in hx.kt's OnSuccess;
// ScriptBundleTest fails when a token Kotlin can emit has no entry. An argument, where a token
// needs one, is in `data-on-success-<token>`.
const ON_SUCCESS = {
  'reset': function (el) { if (typeof el.reset === 'function') el.reset(); },
  'close-dialog': closeDialog,
  'remove-closest': function (el) { removeClosest(el, el.getAttribute('data-on-success-remove-closest')); },
  'clear-value': function (el) { el.value = ''; },
};

// htmx events bubble, so a form hears the requests of the htmx elements inside it too (an item
// search in the farm modal, say). Only the element the request came from acts: its own attribute,
// never a closest() ancestor's. htmx 4 has no `detail.successful`; the status is on `ctx`.
document.addEventListener('htmx:after:request', function (e) {
  const el = e.target;
  if (!(el instanceof Element) || !el.hasAttribute('data-on-success')) return;
  const ctx = e.detail && e.detail.ctx;
  if (!ctx || !ctx.response || ctx.response.status >= 400) return;
  el.getAttribute('data-on-success').split(/\s+/).filter(Boolean).forEach(function (token) {
    const action = ON_SUCCESS[token];
    if (action) action(el);
    else console.error('data-on-success: no action named "' + token + '"', el);
  });
});
