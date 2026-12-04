// Marks the section in view in a settings page's index (SettingsIndex.kt, MCO-731). The index is
// plain jump links and works without this; the script only adds `aria-current` to the link of the
// last section whose top has passed just under the sticky header.

const OFFSET = 96;

function update() {
    const links = document.querySelectorAll('[data-settings-index-link]');
    if (!links.length) return;
    let current = null;
    links.forEach(function (link) {
        const section = document.getElementById(link.getAttribute('data-settings-index-link'));
        if (section && section.getBoundingClientRect().top <= OFFSET) current = link;
    });
    // At the very top nothing has passed yet: the first section is the one in view.
    if (!current) current = links[0];
    links.forEach(function (link) {
        if (link === current) link.setAttribute('aria-current', 'true');
        else link.removeAttribute('aria-current');
    });
}

let queued = false;
function schedule() {
    if (queued) return;
    queued = true;
    requestAnimationFrame(function () {
        queued = false;
        update();
    });
}

window.addEventListener('scroll', schedule, { passive: true });
window.addEventListener('resize', schedule);
window.addEventListener('hashchange', schedule);
document.addEventListener('DOMContentLoaded', update);
