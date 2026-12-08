// Tabs.kt's tab strip: the clicked tab becomes the active one at once, before htmx has fetched its
// panel. `data-tab-group` is the strip's query name; every tab of that group on the page is
// deactivated, as the inline handler this replaced (MCO-789) did.

document.addEventListener('click', function (e) {
  if (!(e.target instanceof Element)) return;
  const tab = e.target.closest('[data-tab-group]');
  if (!tab) return;
  const group = tab.getAttribute('data-tab-group');
  document.querySelectorAll('[data-tab-group]').forEach(function (other) {
    if (other.getAttribute('data-tab-group') !== group) return;
    other.classList.remove('tabs__tab--active');
    other.setAttribute('aria-selected', 'false');
  });
  tab.classList.add('tabs__tab--active');
  tab.setAttribute('aria-selected', 'true');
});
