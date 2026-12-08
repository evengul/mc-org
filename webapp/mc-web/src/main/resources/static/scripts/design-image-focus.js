// The part of a design's headpiece a phone shows (MCO-782). The form draws the image whole with the
// phone's band over it as a bright window (`.design-images__focus`, DesignImageFields.kt), and the
// card's square beside it. Dragging the window moves it; a tap or click elsewhere on the image puts
// its middle there; letting go saves. The response redraws the image fields where it was stored.
//
// The value is how far down the image the window sits, 0 at the top and 100 at the bottom, set on
// the setter as `--focus-y`: the same value, read the same way (`object-position: 50% <y>%`), as the
// page's band and the card, so what is drawn here is what they show.
//
// A finger drags the window itself (`touch-action: none` on it); a swipe anywhere else on the image
// scrolls the form (`pan-y`), and the browser cancels the gesture, which puts the window back.
//
// Up and down move the window up and down, though up lowers the value: the value is "how far down",
// and aria-valuetext says it in those words.
//
// Delegated from the document, so the fields an htmx swap draws need no wiring.

const FOCUS = '.design-images__focus';
const WINDOW = '.design-images__window';
const SETTER = '.design-images__setter';
const KEY_STEP = 5;
const KEY_DELAY_MS = 500;

let keyTimer = null;
// One request at a time, in order, so the last change made is the last one drawn.
let queue = Promise.resolve();

function frameOf(event) {
    return event.target.closest ? event.target.closest(FOCUS) : null;
}

// The value that puts the window's top at `top` px down the frame. The window can travel the
// frame's height less its own; the value is how far along that travel it is.
function valueAt(frame, top) {
    const frameHeight = frame.getBoundingClientRect().height;
    const windowHeight = frame.querySelector(WINDOW).getBoundingClientRect().height;
    const travel = frameHeight - windowHeight;
    if (travel <= 0) return 50;
    return Math.round(Math.min(1, Math.max(0, top / travel)) * 100);
}

function windowTopFor(frame, clientY) {
    return clientY - frame.getBoundingClientRect().top - frame.__focusGrab;
}

function describe(y) {
    if (y === 50) return 'The middle';
    if (y === 0) return 'The top';
    if (y === 100) return 'The bottom';
    return y + '% down';
}

function show(frame, y) {
    (frame.closest(SETTER) || frame).style.setProperty('--focus-y', y + '%');
    frame.setAttribute('aria-valuenow', String(y));
    frame.setAttribute('aria-valuetext', describe(y));
}

// The swap replaces the slider; focus moves to the one drawn in its place, so the arrow keys
// still work after a drag and after a run of key presses.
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

function stopDragging(frame) {
    frame.__focusDragging = false;
    frame.classList.remove('is-dragging');
}

document.addEventListener('pointerdown', function (event) {
    const frame = frameOf(event);
    if (!frame || event.button !== 0) return;
    // No text selection, no image drag: the gesture is the window's.
    event.preventDefault();
    // preventDefault also stops the click focusing it; the arrow keys should work next.
    frame.focus({ preventScroll: true });
    const band = frame.querySelector(WINDOW).getBoundingClientRect();
    // Grabbed: it moves with the pointer from where it was held. Anywhere else: its middle jumps
    // to the pointer.
    frame.__focusGrab = event.target.closest(WINDOW) ? event.clientY - band.top : band.height / 2;
    frame.__focusBefore = Number(frame.getAttribute('aria-valuenow'));
    frame.__focusDragging = true;
    frame.classList.add('is-dragging');
    frame.setPointerCapture(event.pointerId);
    show(frame, valueAt(frame, windowTopFor(frame, event.clientY)));
});

document.addEventListener('pointermove', function (event) {
    const frame = frameOf(event);
    if (!frame || !frame.__focusDragging) return;
    show(frame, valueAt(frame, windowTopFor(frame, event.clientY)));
});

document.addEventListener('pointerup', function (event) {
    const frame = frameOf(event);
    if (!frame || !frame.__focusDragging) return;
    stopDragging(frame);
    const y = valueAt(frame, windowTopFor(frame, event.clientY));
    show(frame, y);
    if (y !== frame.__focusBefore) send(frame, y);
});

document.addEventListener('pointercancel', function (event) {
    const frame = frameOf(event);
    if (!frame || !frame.__focusDragging) return;
    stopDragging(frame);
    // Nothing was sent: the window goes back to what is stored.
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
