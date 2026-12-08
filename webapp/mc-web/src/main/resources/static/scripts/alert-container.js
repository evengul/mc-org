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

// Alert.kt's auto-close: an alert carries `data-close-after="<ms>"` and is removed that long after
// it arrives. Alerts arrive three ways: in the page, appended out of band into the list, and inside
// other swapped content. So arm() runs at load, from the list's observer, and after every htmx
// swap. It is idempotent: an alert is armed once, however many of those see it.
const armed = new WeakSet();

function arm() {
  document.querySelectorAll('[data-close-after]').forEach(function (alert) {
    if (armed.has(alert)) return;
    armed.add(alert);
    const ms = parseInt(alert.getAttribute('data-close-after'), 10);
    if (isNaN(ms)) return;
    setTimeout(function () {
      // Already gone when its × or its undo was pressed.
      if (alert.isConnected) alert.remove();
    }, ms);
  });
}

function watch() {
  arm();
  const container = document.getElementById(CONTAINER_ID);
  if (!container) return;
  new MutationObserver(function (records) {
    if (records.some(function (r) { return r.addedNodes.length > 0; })) {
      place();
      arm();
    }
  }).observe(container, { childList: true });
}

document.addEventListener('htmx:after:swap', arm);

// A dialog's 'close' does not bubble, hence the capture. place() then picks the next open modal,
// or <body>.
document.addEventListener('close', function (e) {
  if (e.target instanceof HTMLDialogElement) place();
}, true);

if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', watch);
else watch();
