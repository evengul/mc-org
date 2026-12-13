/*
 * The keyboard for "Start from a design on RedenMC" (MCO-845), as the plan's item search has it
 * (checklist.js): from the search box, ArrowDown and ArrowUp move through the results, Enter picks
 * the one marked ("Use this"), and Escape clears them. Tab still walks each result's link and
 * button, which is what a screen reader uses.
 *
 * Delegated from the document, so it holds across the form being swapped in again.
 */
document.addEventListener('keydown', function (e) {
  const input = e.target;
  if (!(input instanceof HTMLInputElement) || !input.hasAttribute('data-source-search')) return;
  const results = document.getElementById(input.getAttribute('aria-controls') || '');
  if (!results) return;
  const hits = Array.prototype.slice.call(results.querySelectorAll('.design-source-hit'));
  const current = results.querySelector('.design-source-hit--active');
  const at = hits.indexOf(current);

  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
    if (!hits.length) return;
    e.preventDefault();
    const next = e.key === 'ArrowDown'
      ? hits[at < hits.length - 1 ? at + 1 : 0]
      : hits[at > 0 ? at - 1 : hits.length - 1];
    hits.forEach(function (hit) { hit.classList.remove('design-source-hit--active'); });
    next.classList.add('design-source-hit--active');
    next.scrollIntoView({ block: 'nearest' });
  } else if (e.key === 'Enter') {
    // Enter with nothing marked does nothing: the box is outside the form, so it never saves.
    const use = current && current.querySelector('[data-source-use]');
    if (use) {
      e.preventDefault();
      use.click();
    }
  } else if (e.key === 'Escape') {
    results.innerHTML = '';
  }
});

// A new answer replaces the list, and with it the mark: the first result is marked again only once
// the player presses ArrowDown.
