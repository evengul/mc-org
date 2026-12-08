// The design form's ways to run and build it, as rows (MCO-803, DraftProductionFields.kt).
//
// A way's closed row reads what it makes and how fast, and a way to build it how much its list
// holds. The lines are computed from the fields in the row, so they are recomputed when one of
// them changes: on `change`, after a click (an item added or removed, a way added or removed or
// moved), and after an upload swaps a way's materials in. Nothing is kept between: the fields are
// the state.
//
// Move up (`data-way-up`) swaps a row with the one above it and rewrites every way's
// `productionMode[i][position]` in page order, which is the order that is saved. The index `i`
// stays: a way's fields, item search and upload hang off it.

const UNSET = 'production-mode__title--unset';

function ways() {
  return document.querySelectorAll('#production-modes .production-mode');
}

function perHour(name, rate) {
  return isNaN(rate) ? name : name + ' ' + rate.toLocaleString('en-US') + ' / hour';
}

// Same words as DraftProductionFields.kt's wayMakesLine.
function makesLine(way) {
  const list = document.getElementById('production-rates-' + way.dataset.modeIndex);
  const rows = list ? Array.from(list.querySelectorAll('li')) : [];
  if (rows.length === 0) return 'Nothing listed';
  const read = rows.map(function (li) {
    const input = li.querySelector('input[type=number]');
    const name = li.querySelector('.production-rate__name');
    return {
      id: li.dataset.itemId || '',
      name: name ? name.textContent : li.dataset.itemId,
      rate: input ? parseInt(input.value, 10) : NaN,
    };
  });
  read.sort(function (a, b) {
    const ra = isNaN(a.rate) ? -1 : a.rate;
    const rb = isNaN(b.rate) ? -1 : b.rate;
    return rb - ra || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
  });
  const lead = perHour(read[0].name, read[0].rate);
  return read.length > 1 ? lead + ', and ' + (read.length - 1) + ' more' : lead;
}

// Same words as wayMaterialsLine.
function materialsLine(way) {
  const list = document.getElementById('mode-materials-' + way.dataset.modeIndex);
  const rows = list ? list.querySelectorAll('input[type=hidden][name^="modeRequirements["]') : [];
  let lines = 0;
  let items = 0;
  rows.forEach(function (input) {
    const qty = parseInt(input.value, 10);
    if (isNaN(qty) || qty <= 0) return;
    lines += 1;
    items += qty;
  });
  if (lines === 0) return 'No materials yet';
  return (lines === 1 ? '1 material' : lines + ' materials') + ', ' +
    (items === 1 ? '1 item' : items.toLocaleString('en-US') + ' items');
}

function refreshWays() {
  ways().forEach(function (way, position) {
    const at = way.querySelector('.production-mode__position');
    if (at) at.value = String(position);

    const title = way.querySelector('.production-mode__title');
    const name = way.querySelector('input[name$="][name]"]');
    if (title) {
      const typed = name ? name.value.trim() : '';
      title.textContent = typed || 'Way ' + (position + 1) + ', not named yet';
      title.classList.toggle(UNSET, !typed);
    }
    const makes = way.querySelector('.production-mode__makes-line');
    if (makes) makes.textContent = makesLine(way);
    const materials = way.querySelector('.production-mode__materials-line');
    if (materials) materials.textContent = materialsLine(way);
  });
}

document.addEventListener('click', function (e) {
  const target = e.target;
  if (!(target instanceof Element)) return;

  const up = target.closest('[data-way-up]');
  if (up) {
    const way = up.closest('.production-mode');
    const above = way && way.previousElementSibling;
    if (above && above.classList.contains('production-mode')) {
      way.parentNode.insertBefore(way, above);
      // The first row has no Move up; keep the keyboard somewhere useful when that is this one.
      if (way.previousElementSibling) up.focus();
      else way.querySelector('summary').focus();
    }
  }

  // After the click has done its work: a rate added (whose own listener waits a tick too), a
  // row or a way removed, a way added.
  if (target.closest('#draft-productions')) setTimeout(refreshWays, 0);
}, true);

document.addEventListener('change', function (e) {
  if (e.target instanceof Element && e.target.closest('#production-modes')) refreshWays();
});

// An upload swaps a way's materials in (htmx 4 fires after:settle on the swap target).
document.addEventListener('htmx:after:settle', function (e) {
  if (e.target instanceof Element && e.target.closest('#production-modes')) refreshWays();
});
