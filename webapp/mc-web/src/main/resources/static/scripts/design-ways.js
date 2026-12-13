// The design form's ways to run and build it, as rows (MCO-803, DraftProductionFields.kt).
//
// A way's closed row reads what it makes and how fast, and a way to build it how much its list
// holds. The lines are computed from the fields in the row, so they are recomputed when one of
// them changes: on `change`, after a click (an item added or removed, a way added or removed or
// moved), and after an upload swaps a way's materials in. Nothing is kept between: the fields are
// the state.
//
// Remove this way (`data-way-remove`) and Keep (`data-way-keep`), below.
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

// Experience's id, from the rate row template the server renders (MCO-834).
function experienceId() {
  const template = document.getElementById('production-rate-template');
  return template ? template.dataset.experienceId : null;
}

// "Ice 72,000 / hour", or "Experience 12,000 points / hour": the same line DraftProductionFields.kt writes.
function perHour(name, rate, id) {
  if (isNaN(rate)) return name;
  const unit = id && id === experienceId() ? ' points / hour' : ' / hour';
  return name + ' ' + rate.toLocaleString('en-US') + unit;
}

// A list's rows as the page shows them: item id, name, and per hour (NaN while not measured).
function readRows(list) {
  const rows = list ? Array.from(list.querySelectorAll('li')) : [];
  return rows.map(function (li) {
    const input = li.querySelector('input[type=number]');
    const name = li.querySelector('.production-rate__name');
    return {
      id: li.dataset.itemId || '',
      name: name ? name.textContent : li.dataset.itemId,
      rate: input ? parseInt(input.value, 10) : NaN,
    };
  });
}

function byRate(a, b) {
  const ra = isNaN(a.rate) ? -1 : a.rate;
  const rb = isNaN(b.rate) ? -1 : b.rate;
  return rb - ra;
}

function distinctIds(rows) {
  return rows.map(function (r) { return r.id; }).filter(function (id, i, all) { return all.indexOf(id) === i; });
}

// A way's outputs, fastest first.
function readRates(way) {
  return readRows(document.getElementById('production-rates-' + way.dataset.modeIndex)).sort(function (a, b) {
    return byRate(a, b) || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
  });
}

// Same words as DraftProductionFields.kt's wayMakesLine.
function makesLine(way) {
  const read = readRates(way);
  if (read.length === 0) return 'Nothing listed';
  const lead = perHour(read[0].name, read[0].rate, read[0].id);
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
  refreshRemoves();
  refreshSectionLine();
}

// Remove this way (MCO-805, board WR2). Nothing is gone until Save, so the way stays in the page: its
// row says what goes with it and offers it back, its Materials row and its files are struck, and
// every input of theirs is disabled, so Save does not send them. Keep enables them again, as they
// were. Only the inputs Remove disabled are enabled again, marked by REMOVED_OFF.
const REMOVED = 'production-mode--removed';
const REMOVED_OFF = 'data-way-off';

function typedName(way) {
  const name = way.querySelector('input[name$="][name]"]');
  return name ? name.value.trim() : '';
}

function materialRowOf(way) {
  return document.querySelector('#design-material-ways .matway[data-mode-index="' + way.dataset.modeIndex + '"]');
}

function filesOf(way) {
  return Array.from(document.querySelectorAll('#design-files-list input[name^="designFileVariant["]'))
    .filter(function (input) { return input.value === way.dataset.modeIndex; })
    .map(function (input) { return input.closest('.design-file'); })
    .filter(Boolean);
}

function switchOff(root, off) {
  if (!root) return;
  root.querySelectorAll('input, select, textarea, button').forEach(function (el) {
    if (el.closest('.production-mode__gone')) return;
    if (off) {
      if (!el.disabled) {
        el.disabled = true;
        el.setAttribute(REMOVED_OFF, '');
      }
    } else if (el.hasAttribute(REMOVED_OFF)) {
      el.disabled = false;
      el.removeAttribute(REMOVED_OFF);
    }
  });
}

function andList(parts) {
  if (parts.length < 2) return parts.join('');
  return parts.slice(0, -1).join(', ') + ' and ' + parts[parts.length - 1];
}

// "1 module comes out when you save, with Cobblestone 231,000 / hour, its 14 materials and its file."
function goneLine(way) {
  const parts = [];
  const rates = readRates(way);
  if (rates.length > 0) {
    const lead = perHour(rates[0].name, rates[0].rate, rates[0].id);
    parts.push(rates.length > 1 ? lead + ' and ' + (rates.length - 1) + ' more' : lead);
  }
  const uses = document.getElementById('production-uses-' + way.dataset.modeIndex);
  if (uses && uses.querySelector('li')) parts.push('what it uses');
  const row = materialRowOf(way);
  const lines = row ? row.querySelectorAll('input[type=hidden][name^="modeRequirements["]').length : 0;
  if (lines > 0) parts.push('its ' + (lines === 1 ? '1 material' : lines + ' materials'));
  const files = filesOf(way).length;
  if (files > 0) parts.push(files === 1 ? 'its file' : 'its ' + files + ' files');
  const name = typedName(way) || 'This way';
  return name + ' comes out when you save' + (parts.length ? ', with ' + andList(parts) : '') + '.';
}

// The section's summary, counting only the ways that stay (MCO-805, board WR2). Same words as
// DraftProductionFields.kt's whatItMakesSummary and waysSummary.
function sectionLine(live) {
  const uses = [];
  live.forEach(function (way) {
    readRows(document.getElementById('production-uses-' + way.dataset.modeIndex)).forEach(function (r) { uses.push(r); });
  });
  const used = distinctIds(uses);
  const usedName = function (id) { return uses.filter(function (r) { return r.id === id; })[0].name; };
  const rateRows = live.map(readRates);

  if (live.length > 1) {
    const kinds = live.map(function (way) {
      const kind = way.querySelector('input[name$="][kind]"]');
      return kind ? kind.value : '';
    }).filter(function (k, i, all) { return all.indexOf(k) === i; });
    const ways = kinds.length !== 1 ? live.length + ' ways'
      : kinds[0] === 'BUILD_TIME' ? live.length + ' ways to build it' : live.length + ' ways to run it';
    const all = [].concat.apply([], rateRows).sort(function (a, b) {
      return byRate(a, b) || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
    });
    const listing = rateRows.filter(function (rows) { return rows.length > 0; }).length;
    let makes = '';
    if (all.length > 0) {
      const lead = perHour(all[0].name, all[0].rate, all[0].id);
      makes = listing > 1 ? ': ' + lead + ', and ' + (listing - 1) + ' more' : ': ' + lead;
    }
    let usesPart = '';
    if (used.length > 0) {
      usesPart = ' · uses ' + usedName(used[0]) + (used.length > 1 ? ', and ' + (used.length - 1) + ' more' : '');
    }
    return ways + makes + usesPart;
  }

  const rates = [].concat.apply([], rateRows);
  if (used.length > 0) {
    const made = distinctIds(rates).length;
    const makes = made === 0 ? 'Makes nothing listed' : made === 1 ? 'Makes 1 item' : 'Makes ' + made + ' items';
    return makes + ' · uses ' + usedName(used[0]) + (used.length > 1 ? ', and ' + (used.length - 1) + ' more' : '');
  }
  if (rates.length === 0) return 'Nothing listed';
  const top = rates.slice().sort(byRate)[0];
  const lead = perHour(top.name, top.rate, top.id);
  const more = distinctIds(rates).length - 1;
  return more > 0 ? lead + ', and ' + more + ' more' : lead;
}

function refreshSectionLine() {
  const section = document.getElementById('draft-productions');
  const details = section && section.closest('details.idea-form__section');
  const hint = details && details.querySelector('.idea-form__section-hint');
  if (!hint) return;
  const live = Array.from(ways()).filter(function (way) { return !way.classList.contains(REMOVED); });
  hint.textContent = sectionLine(live);
}

// The last way left offers no Remove, as the server draws it: one way has no ways to speak of.
function refreshRemoves() {
  const left = Array.from(ways()).filter(function (way) { return !way.classList.contains(REMOVED); });
  left.forEach(function (way) {
    const remove = way.querySelector('[data-way-remove]');
    if (remove) remove.hidden = left.length < 2;
  });
}

function removeWay(way) {
  way.querySelector('.production-mode__gone-line').textContent = goneLine(way);
  const name = typedName(way);
  way.querySelector('[data-way-keep]').textContent = name ? 'Keep ' + name : 'Keep this way';
  // Out of the one-open-at-a-time group while it is removed: opening another way would close it,
  // and its sentence with it.
  way.dataset.wayGroup = way.getAttribute('name') || '';
  way.removeAttribute('name');
  way.open = true;
  way.classList.add(REMOVED);
  switchOff(way.querySelector('.production-mode__body'), true);
  const row = materialRowOf(way);
  if (row) {
    row.classList.add('matway--removed');
    switchOff(row, true);
  }
  filesOf(way).forEach(function (file) {
    file.classList.add('design-file--removed');
    switchOff(file, true);
  });
  refreshRemoves();
  way.querySelector('[data-way-keep]').focus();
}

function keepWay(way) {
  way.classList.remove(REMOVED);
  switchOff(way.querySelector('.production-mode__body'), false);
  const row = materialRowOf(way);
  if (row) {
    row.classList.remove('matway--removed');
    switchOff(row, false);
    refreshWaySummary(row);
  }
  filesOf(way).forEach(function (file) {
    file.classList.remove('design-file--removed');
    switchOff(file, false);
  });
  if (way.dataset.wayGroup) way.setAttribute('name', way.dataset.wayGroup);
  delete way.dataset.wayGroup;
  refreshRemoves();
  const remove = way.querySelector('[data-way-remove]');
  if (remove && !remove.hidden) remove.focus();
  else way.querySelector('summary').focus();
}

// A way's Materials summary, re-rendered by the server from the rows its list holds now. Asked a
// moment later, once: an upload swaps the list and then appends its files, and the summary names
// the files ("From x.litematic."). A change while a request is out is design-form.js's to hold.
const pendingSummaries = new Set();

function refreshSummary(summary) {
  if (!summary || pendingSummaries.has(summary.id)) return;
  pendingSummaries.add(summary.id);
  setTimeout(function () {
    pendingSummaries.delete(summary.id);
    window.refreshMaterialsSummary(summary.id);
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
  const itemId = window.selectedItemIn(combo);
  if (!itemId) return;
  const label = window.selectedItemLabelIn(combo);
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

  window.clearSelectedItem(combo);
  amountInput.value = '1';
  refreshWaySummary(row);
}

document.addEventListener('click', function (e) {
  const target = e.target;
  if (!(target instanceof Element)) return;

  const remove = target.closest('[data-way-remove]');
  if (remove) removeWay(remove.closest('.production-mode'));
  const keep = target.closest('[data-way-keep]');
  if (keep) keepWay(keep.closest('.production-mode'));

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
  // A lone way has no summary to open it by, so it is always open. A whole form swapped in (a
  // refused save, a form filled from a design library) joins the old form's name group while that
  // is still in the page, and the browser closes it: Makes and Uses vanished until a second way
  // was added. Open again; nothing is focused, since nothing was added.
  document.querySelectorAll('.production-mode--alone:not([open])').forEach(function (way) { way.open = true; });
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
  // Not a removed way's: its list is disabled, so its summary would come back empty.
  if (el.id === 'design-files-list' && window.htmx) {
    document.querySelectorAll('.matway:not(.matway--removed) .materials-summary[id^="draft-materials-summary"]').forEach(refreshSummary);
  }
});
