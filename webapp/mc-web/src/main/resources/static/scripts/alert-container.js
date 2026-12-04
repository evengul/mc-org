// Keeps the toast list (#alert-container, Alert.kt) pressable while a modal <dialog> is open.
//
// showModal() puts the dialog in the top layer and makes everything outside it inert: a toast that
// lands in <body> meanwhile shows dimmed under the backdrop and cannot be clicked. That costs an
// undo toast its whole point (undoToast; a production's × answers with one while its panel stays
// open). A popover does not escape it either: one shown after the dialog is still blocked by it
// (measured in Chromium, MCO-615). So the list moves into the topmost open modal dialog when a toast
// arrives, and back when that dialog closes. htmx finds it by id wherever it sits.

const CONTAINER_ID = 'alert-container';

function topmostModal() {
  const open = Array.from(document.querySelectorAll('dialog[open]')).filter(function (d) {
    return d.matches(':modal');
  });
  return open.length ? open[open.length - 1] : null;
}

function place() {
  const container = document.getElementById(CONTAINER_ID);
  if (!container) return;
  const home = topmostModal() || document.body;
  if (container.parentElement !== home) home.appendChild(container);
}

function watch() {
  const container = document.getElementById(CONTAINER_ID);
  if (!container) return;
  new MutationObserver(function (records) {
    if (records.some(function (r) { return r.addedNodes.length > 0; })) place();
  }).observe(container, { childList: true });
}

// A dialog's 'close' does not bubble, hence the capture. place() then picks the next open modal,
// or <body>.
document.addEventListener('close', function (e) {
  if (e.target instanceof HTMLDialogElement) place();
}, true);

if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', watch);
else watch();
