// Where a design's headpiece stays in view (MCO-782). The form shows the image whole with a line
// across it (`.design-images__focus`, DesignImageFields.kt); a tap or a drag moves the line, and
// letting go sends it. The response redraws the image fields, the line where it was stored.
//
// A finger only taps: a swipe that starts on the image scrolls the form (`touch-action: pan-y`),
// and the browser cancels the gesture, which puts the line back. A mouse or a pen can drag.
//
// The line is placed by `--focus-y`, the same value the design page's band reads, so what is drawn
// here and what is stored agree. Only the vertical is set; across, the middle is kept. A landscape
// image's card is cut at the sides, so there the point moves the phone's band alone.
//
// Up and down move the line up and down, though up lowers the value: the value is "how far down",
// and aria-valuetext says it in those words.
//
// Delegated from the document, so the fields an htmx swap draws need no wiring.

const FOCUS = '.design-images__focus';
const KEY_STEP = 5;
const KEY_DELAY_MS = 500;

let keyTimer = null;
// One request at a time, in order, so the last change made is the last one drawn.
let queue = Promise.resolve();

function frameOf(event) {
    return event.target.closest ? event.target.closest(FOCUS) : null;
}

function valueAt(frame, clientY) {
    const rect = frame.getBoundingClientRect();
    if (rect.height <= 0) return 50;
    const y = Math.round((clientY - rect.top) / rect.height * 100);
    return Math.min(100, Math.max(0, y));
}

function describe(y) {
    if (y === 50) return 'The middle';
    if (y === 0) return 'The top';
    if (y === 100) return 'The bottom';
    return y + '% down';
}

function show(frame, y) {
    frame.style.setProperty('--focus-y', y + '%');
    frame.setAttribute('aria-valuenow', String(y));
    frame.setAttribute('aria-valuetext', describe(y));
}

// The swap replaces the slider; focus moves to the one drawn in its place, so the arrow keys
// still work after a tap and after a run of key presses.
function send(frame, y) {
    const url = frame.dataset.focusUrl + '?y=' + y;
    queue = queue.catch(function () {}).then(function () {
        return htmx.ajax('POST', url, { target: '#design-images', swap: 'outerHTML' });
    }).then(function () {
        const drawn = document.querySelector(FOCUS);
        if (drawn) drawn.focus({ preventScroll: true });
    });
    return queue;
}

document.addEventListener('pointerdown', function (event) {
    const frame = frameOf(event);
    if (!frame || event.button !== 0) return;
    // No text selection, no image drag, no scroll: the gesture is the line's.
    event.preventDefault();
    // preventDefault also stops the click focusing it; the arrow keys should work next.
    frame.focus({ preventScroll: true });
    frame.setPointerCapture(event.pointerId);
    frame.__focusDragging = true;
    frame.__focusBefore = Number(frame.getAttribute('aria-valuenow'));
    show(frame, valueAt(frame, event.clientY));
});

document.addEventListener('pointermove', function (event) {
    const frame = frameOf(event);
    if (!frame || !frame.__focusDragging) return;
    show(frame, valueAt(frame, event.clientY));
});

document.addEventListener('pointerup', function (event) {
    const frame = frameOf(event);
    if (!frame || !frame.__focusDragging) return;
    frame.__focusDragging = false;
    const y = valueAt(frame, event.clientY);
    show(frame, y);
    send(frame, y);
});

document.addEventListener('pointercancel', function (event) {
    const frame = frameOf(event);
    if (!frame || !frame.__focusDragging) return;
    frame.__focusDragging = false;
    // Nothing was sent: the line goes back to what is stored.
    show(frame, frame.__focusBefore);
});

document.addEventListener('keydown', function (event) {
    const frame = frameOf(event);
    if (!frame) return;
    const now = Number(frame.getAttribute('aria-valuenow'));
    let y;
    if (event.key === 'ArrowUp' || event.key === 'ArrowLeft') y = now - KEY_STEP;
    else if (event.key === 'ArrowDown' || event.key === 'ArrowRight') y = now + KEY_STEP;
    else if (event.key === 'Home') y = 0;
    else if (event.key === 'End') y = 100;
    else return;
    event.preventDefault();
    y = Math.min(100, Math.max(0, y));
    show(frame, y);
    // A run of key presses is one change: sent once they stop.
    clearTimeout(keyTimer);
    keyTimer = setTimeout(function () { send(frame, y); }, KEY_DELAY_MS);
});
