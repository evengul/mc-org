// The phone header's drawer (Navigation.kt navDrawer) is a modal <dialog>: the browser gives it
// Escape, focus containment and an inert page behind it. All that is left for script is opening
// it from the menu button and closing it on a tap on the scrim, which a dialog reports as a click
// on the dialog element itself (its panel fills the content, so a click inside never targets it).
document.addEventListener('click', (event) => {
    const opener = event.target.closest('[data-nav-drawer-open]');
    if (opener) {
        const drawer = document.getElementById(opener.getAttribute('data-nav-drawer-open'));
        if (drawer && !drawer.open) drawer.showModal();
        return;
    }
    if (event.target.closest('[data-nav-drawer-close]')) {
        event.target.closest('dialog')?.close();
        return;
    }
    if (event.target.classList && event.target.classList.contains('nav-drawer')) {
        event.target.close();
    }
});

// Widening past the phone breakpoint with the drawer open would leave an inert page behind a
// hidden dialog.
window.matchMedia('(min-width: 768px)').addEventListener('change', (event) => {
    if (!event.matches) return;
    document.querySelectorAll('dialog.nav-drawer[open]').forEach((d) => d.close());
});
