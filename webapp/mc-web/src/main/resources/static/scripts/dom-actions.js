// The app's shared vocabulary of small behaviours (MCO-789): a `data-` attribute on the element,
// and one delegated listener here per behaviour, instead of an inline on* handler per site. The
// CSP's 'unsafe-inline' (MCO-415) cannot go while any inline handler is left.
//
// One name per behaviour. The attribute is `data-<name>`; MCO-790's `data-on-success="reset
// close-dialog"` lists the same names as tokens, so a verb means one thing in both places.
//
//   data-open-dialog="<id>"       click: showModal() the dialog with that id, and close the
//                                 <details> menu the trigger sits in, if any.
//   data-close-dialog             click: close the dialog the trigger sits in.
//   data-close-on-backdrop        on a <dialog>: a click on the backdrop (the dialog itself, not
//                                 its content) closes it.
//   data-remove-closest="<sel>"   click: remove the trigger's closest ancestor matching <sel>.
//   data-submit-progress="<id>"   on a <form>: on submit, add `is-uploading` to the element with
//                                 that id. For a plain (non-htmx) post that takes a while.
//
// A behaviour that belongs to one feature keeps a namespaced hook in that feature's file
// (`data-task-add-toggle`, `data-farm-cancel`, …) rather than growing this list.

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
    const dialog = closer.closest('dialog');
    if (dialog && dialog.open) dialog.close();
    return;
  }

  const remover = target.closest('[data-remove-closest]');
  if (remover) {
    const victim = remover.closest(remover.getAttribute('data-remove-closest'));
    if (victim) victim.remove();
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
