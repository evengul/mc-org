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
//
// Once a design is built more than one way, Materials holds a row per way to build it (MCO-804,
// DesignWayMaterials.kt), tied to its way by `data-mode-index`. The rows follow the ways: a rename
// renames the row, Move up moves it, a removed way's row goes with it. Each row's Show materials,
// Add by hand and summary are here too.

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

// Same words as DesignWayMaterials.kt's dropTitle and wayPossessive.
function possessive(name) {
  if (!name) return "this way's";
  return /s$/.test(name) ? name + "'" : name + "'s";
}

function dropTitle(name) {
  return 'Drop ' + possessive(name) + ' .litematic files';
}

// Show/Hide materials says what the row is doing.
function syncToggle(row) {
  const toggle = row.querySelector('[data-way-materials-toggle]');
  if (!toggle) return;
  const open = row.classList.contains('matway--open');
  toggle.setAttribute('aria-expanded', open ? 'true' : 'false');
  toggle.textContent = open ? 'Hide materials' : 'Show materials';
}

// The Materials rows in the ways' order, named as they are, and none for a way that is gone.
function refreshMaterialRows(names) {
  const box = document.getElementById('design-material-ways');
  if (!box) return;
  const order = [];
  ways().forEach(function (way) { order.push(way.dataset.modeIndex); });
  box.querySelectorAll('.matway').forEach(function (row) {
    if (order.indexOf(row.dataset.modeIndex) < 0) row.remove();
  });
  // Moved only when out of order, so a row being typed in keeps its focus.
  const rows = order.map(function (i) { return box.querySelector('.matway[data-mode-index="' + i + '"]'); })
    .filter(Boolean);
  const current = Array.from(box.querySelectorAll('.matway'));
  if (rows.some(function (row, at) { return current[at] !== row; })) {
    rows.forEach(function (row) { box.appendChild(row); });
  }
  rows.forEach(function (row) {
    const name = names[row.dataset.modeIndex];
    const title = row.querySelector('.matway__name');
    if (title && name) {
      title.textContent = name.shown;
      title.classList.toggle('matway__name--unset', !name.typed);
    }
    const drop = row.querySelector('.material-drop__title');
    if (drop && name) drop.textContent = dropTitle(name.typed);
    const input = row.querySelector('.material-drop__input');
    if (input && name) input.setAttribute('aria-label', 'Choose .litematic files for ' + (name.typed || 'this way'));
  });
}

function refreshWays() {
  const names = {};
  ways().forEach(function (way, position) {
    const at = way.querySelector('.production-mode__position');
    if (at) at.value = String(position);

    const title = way.querySelector('.production-mode__title');
    const name = way.querySelector('input[name$="][name]"]');
    const typed = name ? name.value.trim() : '';
    const shown = typed || 'Way ' + (position + 1) + ', not named yet';
    names[way.dataset.modeIndex] = { typed: typed, shown: shown };
    if (title) {
      title.textContent = shown;
      title.classList.toggle(UNSET, !typed);
    }
    const makes = way.querySelector('.production-mode__makes-line');
    if (makes) makes.textContent = makesLine(way);
    const materials = way.querySelector('.production-mode__materials-line');
    if (materials) materials.textContent = materialsLine(way);
  });
  refreshMaterialRows(names);
}

// A way's Materials summary, re-rendered by the server from the rows its list holds now. Asked a
// moment later, once: an upload swaps the list and then appends its files, and the summary names
// the files ("From x.litematic."), but a second request while the first is out is dropped.
const pendingSummaries = new Set();

function refreshSummary(summary) {
  if (!summary || !window.htmx || pendingSummaries.has(summary.id)) return;
  pendingSummaries.add(summary.id);
  setTimeout(function () {
    pendingSummaries.delete(summary.id);
    const current = document.getElementById(summary.id);
    if (current) htmx.trigger(current, 'materials-changed');
  }, 50);
}

function refreshWaySummary(row) {
  if (row) refreshSummary(document.getElementById('draft-materials-summary-' + row.dataset.modeIndex));
}

// Add by hand on a way's row: the picked item, with its quantity, as a row of that way's list. The
// same markup DraftMaterialList.kt renders, so Save reads it the same way.
function addWayMaterial(button) {
  const row = button.closest('.matway');
  const index = row.dataset.modeIndex;
  const line = button.closest('.item-add-line');
  const combo = line.querySelector('.item-search-combo');
  const itemId = typeof window.selectedItemIn === 'function' ? window.selectedItemIn(combo) : '';
  if (!itemId) return;
  const label = typeof window.selectedItemLabelIn === 'function' ? window.selectedItemLabelIn(combo) : itemId;
  const amountInput = line.querySelector('.way-material-amount');
  const amount = parseInt(amountInput.value, 10) || 1;
  const list = document.getElementById('mode-materials-' + index);
  const id = 'item-req-' + index + '-' + itemId;
  const existing = document.getElementById(id);
  if (existing) existing.remove();

  const li = document.createElement('li');
  li.id = id;
  li.className = 'item-req';
  li.dataset.itemId = itemId;
  li.appendChild(document.createTextNode(label + ' \u00d7 ' + amount));
  const field = document.createElement('input');
  field.type = 'hidden';
  field.name = 'modeRequirements[' + index + '][' + itemId + ']';
  field.value = String(amount);
  li.appendChild(field);
  const remove = document.createElement('button');
  remove.type = 'button';
  remove.className = button.getAttribute('data-remove-class') || '';
  remove.setAttribute('data-remove-closest', 'li');
  remove.textContent = 'Remove';
  li.appendChild(remove);
  list.appendChild(li);

  if (typeof window.clearSelectedItem === 'function') window.clearSelectedItem(combo);
  amountInput.value = '1';
  refreshWaySummary(row);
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

  const row = target.closest('#design-materials .matway');
  if (row) {
    if (target.closest('[data-way-materials-toggle]')) {
      row.classList.toggle('matway--open');
      syncToggle(row);
    }
    if (target.closest('[data-way-materials-by-hand]')) {
      const line = row.querySelector('.item-add-line');
      line.hidden = false;
      row.classList.add('matway--open');
      syncToggle(row);
      const input = line.querySelector('.item-search-input');
      if (input) input.focus();
    }
    if (target.closest('[data-way-materials-add]')) addWayMaterial(target.closest('[data-way-materials-add]'));
    // A row's Remove takes it out (its own handler); the summary follows once it is gone.
    if (target.closest('.wizard-item-list button')) setTimeout(function () { refreshWaySummary(row); }, 0);
  }

  // After the click has done its work: a rate added (whose own listener waits a tick too), a
  // row or a way removed, a way added, a material added or removed.
  if (target.closest('#draft-productions, #design-materials')) setTimeout(refreshWays, 0);
}, true);

document.addEventListener('change', function (e) {
  if (e.target instanceof Element && e.target.closest('#production-modes')) refreshWays();
});

// An upload swaps a way's materials in (htmx 4 fires after:settle on the swap target). Adding a way
// to build it answers with partials, whose settle fires on the document rather than on what they
// replaced, so the way it added is found by its mark.
document.addEventListener('htmx:after:settle', function (e) {
  const added = document.querySelector('.production-mode[data-way-open]');
  if (added) {
    // Swapped in while the old rows were still there, it joined a name group with an open member
    // and the browser closed it. Open, to be named (board WA4).
    added.removeAttribute('data-way-open');
    added.open = true;
    const name = added.querySelector('.production-mode__name');
    if (name) name.focus();
  }
  const el = e.target;
  if (!(el instanceof Element)) {
    if (document.getElementById('draft-productions')) refreshWays();
    return;
  }
  if (el.closest('#draft-productions, #design-materials')) refreshWays();
  if (el.id && el.id.indexOf('mode-materials-') === 0) refreshWaySummary(el.closest('.matway'));
  // A summary comes back with its toggle reading "Show materials"; say what the row is doing.
  if (el.matches('.materials-summary') && el.closest('.matway')) syncToggle(el.closest('.matway'));
  // An upload's files join the list after its materials do, and the summaries name them ("From
  // x.litematic."), so they are asked again once the files are in.
  if (el.id === 'design-files-list' && window.htmx) {
    document.querySelectorAll('.matway .materials-summary[id^="draft-materials-summary"]').forEach(refreshSummary);
  }
});

// A file input that posts by htmx is emptied once its request answers (CLEAR_AFTER_REQUEST in
// DraftItemRequirementFields.kt): an unchanged selection fires no change event, so after a Cancel
// the same files could not be picked again.
document.addEventListener('htmx:after:request', function (e) {
  const el = e.target;
  if (el instanceof HTMLInputElement && el.hasAttribute('data-clear-after-request')) el.value = '';
});
