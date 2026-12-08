// The navigation progress bar (MCO-820). Every page change is a full document load, and the first
// page after a quiet spell waits about a second for the database to wake. Without this, nothing on
// screen answers the click until the next page arrives.
//
// A same-origin link click or a full-page form submit starts a 200 ms timer. If the page is still
// here when it fires, the bar in the shell (`[data-nav-progress]`, pageShell) gets `is-active`. A
// warm page arrives first and the bar never shows. `pageshow` takes it away again, which matters
// for a back/forward restore from the bfcache: that page comes back exactly as it was left, bar
// included. Esc, and a 10 s cap, take it away from a load that was abandoned.
//
// Not a navigation, so no bar:
//   - anything another handler took over. htmx calls preventDefault on the clicks and submits it
//     sends itself, and so does any script that opens a dialog from a link. The check runs when
//     the timer fires, after every listener has had its turn, so the order the bundle's files
//     register in does not matter.
//   - a click with a modifier key or a button other than the main one (new tab, new window).
//   - a link with `download`, a `target` naming another window, another origin, or only a different
//     #fragment of this page.
//   - a form whose method is dialog, or that posts into another window.

const DELAY_MS = 200;
// A navigation that has not replaced the page by now was abandoned without an event to say so: the
// browser's Stop button, or a response that keeps the page (a 204, a download). The cold first
// page takes about a second, so this is far past any real wait.
const GIVE_UP_MS = 10000;
// One timer per click or submit, each checking its own event: a later click that a script takes
// over must not cancel the bar for an earlier one that is still loading.
const timers = new Set();

function bar() {
  return document.querySelector('[data-nav-progress]');
}

function stop() {
  timers.forEach(clearTimeout);
  timers.clear();
  const el = bar();
  if (el) el.classList.remove('is-active');
}

function later(ms, fn) {
  const id = setTimeout(function () {
    timers.delete(id);
    fn();
  }, ms);
  timers.add(id);
}

function start(event) {
  later(DELAY_MS, function () {
    if (event.defaultPrevented) return;
    const el = bar();
    if (!el) return;
    el.classList.add('is-active');
    later(GIVE_UP_MS, stop);
  });
}

// The app is never framed, so _top and _parent are this window too.
function opensHere(target) {
  return !target || ['_self', '_top', '_parent'].includes(target.toLowerCase());
}

function isHtmx(el) {
  return el.matches('[hx-get],[hx-post],[hx-put],[hx-patch],[hx-delete],[hx-action]');
}

function navigatesAway(link) {
  if (link.hasAttribute('download') || !opensHere(link.getAttribute('target')) || isHtmx(link)) return false;
  let url;
  try {
    // The attribute, not `link.href`: on an SVG <a> that is an SVGAnimatedString.
    url = new URL(link.getAttribute('href'), document.baseURI);
  } catch (e) {
    return false;
  }
  if (url.origin !== location.origin) return false;
  // A jump to an anchor on this same page loads nothing.
  return !(url.hash && url.pathname === location.pathname && url.search === location.search);
}

document.addEventListener('click', function (event) {
  if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
  if (!(event.target instanceof Element)) return;
  const link = event.target.closest('a[href]');
  if (link && navigatesAway(link)) start(event);
});

document.addEventListener('submit', function (event) {
  const form = event.target;
  if (!(form instanceof HTMLFormElement) || isHtmx(form)) return;
  const submitter = event.submitter;
  const method = (submitter && submitter.getAttribute('formmethod')) || form.getAttribute('method') || 'get';
  if (method.toLowerCase() === 'dialog') return;
  const target = (submitter && submitter.getAttribute('formtarget')) || form.getAttribute('target');
  if (!opensHere(target)) return;
  start(event);
});

window.addEventListener('pageshow', stop);
// Esc stops a page load in the major browsers, and leaves this page where it was.
document.addEventListener('keydown', function (event) {
  if (event.key === 'Escape') stop();
});
// Leaving with the timer still pending would freeze it into the bfcache copy of this page.
window.addEventListener('pagehide', stop);
