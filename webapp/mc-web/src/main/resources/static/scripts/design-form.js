// The design form's own behaviour (MCO-549, createwizard/): Materials, the ways to run and build it,
// Works in, the credit line, a .litematic review's count and a category's map rows. It used to be
// four Kotlin strings rendered into <script> tags and nineteen inline handlers, which a CSP without
// 'unsafe-inline' (MCO-415) does not run.
//
// Hooks, all on the design form:
//   data-material-add-open        "Add by hand": shows the add line and opens the list.
//   data-material-list-toggle     "Show materials" / "Hide materials".
//   data-material-add             the add line's Add: a row from [data-material-row-template].
//                                 (A way to build it's own Materials row is design-ways.js's.)
//   data-way-add="<kind>"         a way to run it (RUNTIME) or to build it (BUILD_TIME), cloned
//                                 from #production-mode-template-<kind>.
//   (Remove this way and Keep, data-way-remove and data-way-keep, are design-ways.js's.)
//   data-way-item-search="makes|uses"   unfolds a way's search for one more item.
//   data-version-range-add        a Works in row from #version-range-template.
//   data-credit-add               a Credits row from #design-credit-template (MCO-837).
//   data-review-count             on a .litematic review: keeps "Add 2 sections · …" true.
//   data-map-add-row="<id>"       a blank copy of the last row of that map field.
//   data-credited-to="<name>"     the "Credited to …" line under "I did", kept to what is typed.
//
// A Kotlin-rendered <template> names the placeholder it carries (data-mode-index-token,
// data-range-index-token, data-credit-index-token, data-item-token), so nothing here is interpolated by the server and the
// markup has one source. Every Remove is dom-actions.js's data-remove-closest; the listeners that
// follow a removal resolve what they refresh in the capture phase, before the row is gone.
//
// The ids below are DesignFormScriptTest's to keep equal to the Kotlin constants.

const MATERIALS_ID = 'design-materials';
const MATERIALS_SUMMARY_ID = 'draft-materials-summary';
const MATERIAL_LIST_ID = 'draft-item-list';

// The combo's readers are item-search.js's, shared with design-ways.js. Looked up when called: this
// file runs before item-search.js in the bundle.
function selectedItemIn(combo) { return window.selectedItemIn(combo); }
function selectedItemLabelIn(combo) { return window.selectedItemLabelIn(combo); }
function clearSelectedItem(combo) { window.clearSelectedItem(combo); }

/**
 * A row from a template whose attributes carry placeholders: each one is replaced in every
 * attribute of the copy. Attribute by attribute rather than through innerHTML, because an item id
 * is the catalog's, and markup built from it is not ours to trust.
 */
function rowFrom(template, replacements) {
  const copy = template.content.querySelector('li').cloneNode(true);
  [copy].concat(Array.from(copy.querySelectorAll('*'))).forEach(function (el) {
    Array.from(el.attributes).forEach(function (attr) {
      let value = attr.value;
      replacements.forEach(function (r) { value = value.split(r[0]).join(r[1]); });
      if (value !== attr.value) el.setAttribute(attr.name, value);
    });
  });
  return copy;
}

// --- Materials -----------------------------------------------------------------------------------

/** The summary over the list is the server's: ask it again (MaterialsSummaryHandler). */
function materialsChanged() {
  refreshMaterialsSummary(MATERIALS_SUMMARY_ID);
}

// A Materials summary (this list's, or a way's) replaces itself with its answer (outerHTML), so it
// asks one question at a time. htmx would queue a second one, but against the element the first
// answer removes, and that answer lands nowhere: the summary stayed one change behind (MCO-812).
// A change while a request is out marks the summary instead, and the list as it is then is asked
// for once the answer is in. By id, since the element asked is not the one that answers.
const summariesOut = new Map(); // id -> asked again while out

function refreshMaterialsSummary(id) {
  const summary = document.getElementById(id);
  if (!summary || !window.htmx) return;
  if (summariesOut.has(id)) {
    summariesOut.set(id, true);
    return;
  }
  summariesOut.set(id, false);
  htmx.trigger(summary, 'materials-changed');
}
window.refreshMaterialsSummary = refreshMaterialsSummary;

// After the swap, on an error and on a timeout alike. htmx 4 fires an event for an element that is
// no longer in the page on the document, so this listens there; by then the request's element is
// its replacement, which carries the same id.
document.addEventListener('htmx:finally:request', function (e) {
  const asked = e.detail && e.detail.ctx && e.detail.ctx.sourceElement;
  if (!asked || !asked.id || !summariesOut.has(asked.id)) return;
  const again = summariesOut.get(asked.id);
  summariesOut.delete(asked.id);
  if (again) refreshMaterialsSummary(asked.id);
});

function toggleMaterialList(button) {
  const block = document.getElementById(MATERIALS_ID);
  const open = block.classList.toggle('design-materials--open');
  button.setAttribute('aria-expanded', open ? 'true' : 'false');
  button.textContent = open ? 'Hide materials' : 'Show materials';
}

function openMaterialAddLine(button) {
  const block = button.closest('.design-materials');
  const line = document.getElementById('material-add-line');
  if (!block || !line) return;
  line.hidden = false;
  block.classList.add('design-materials--open');
  // The list is open now, so Show materials says what a click on it would do.
  const toggle = block.querySelector('[data-material-list-toggle]');
  if (toggle) {
    toggle.setAttribute('aria-expanded', 'true');
    toggle.textContent = 'Hide materials';
  }
  const search = line.querySelector('.item-search-input');
  if (search) search.focus();
}

/** Adds the picked item at the typed quantity; an item already listed is replaced, not doubled. */
function addMaterial(button) {
  const line = button.closest('.item-add-line');
  const block = button.closest('.design-materials');
  const template = block && block.querySelector('template[data-material-row-template]');
  const list = document.getElementById(MATERIAL_LIST_ID);
  if (!line || !template || !list) return;
  const combo = line.querySelector('.item-search-combo');
  const quantity = line.querySelector('.item-add-line__qty input');
  const itemId = selectedItemIn(combo);
  if (!itemId) return;
  const label = selectedItemLabelIn(combo);
  const amount = parseInt(quantity.value, 10) || 1;

  const row = rowFrom(template, [[template.getAttribute('data-item-token'), itemId]]);
  const existing = document.getElementById(row.id);
  if (existing) existing.remove();
  row.querySelector('input[type=hidden]').value = String(amount);
  // The name as text, ahead of the input: the shape the server renders a saved row in.
  row.insertBefore(document.createTextNode(label + ' × ' + amount), row.firstChild);
  list.appendChild(row);

  clearSelectedItem(combo);
  quantity.value = '1';
  materialsChanged();
}

// An upload or an accepted review swaps the whole list in; htmx 4 fires after:settle on the target.
document.addEventListener('htmx:after:settle', function (e) {
  if (e.target instanceof Element && e.target.id === MATERIAL_LIST_ID) materialsChanged();
});

// --- The ways to run and build it ----------------------------------------------------------------

/**
 * Makes the picked item's row in its way and puts the cursor in its rate (MCO-442). [uses] adds to
 * what the way uses rather than what it makes (MCO-452): the same row under another field.
 */
function addProductionRate(block, uses) {
  const index = block.dataset.modeIndex;
  const combo = block.querySelector((uses ? '.production-uses__add' : '.production-mode__add') + ' .item-search-combo');
  const itemId = selectedItemIn(combo);
  const template = document.getElementById(uses ? 'production-use-template' : 'production-rate-template');
  const list = document.getElementById((uses ? 'production-uses-' : 'production-rates-') + index);
  if (!itemId || !template || !list) return;
  const label = selectedItemLabelIn(combo);

  let row = Array.from(list.children).find(function (li) { return li.dataset.itemId === itemId; });
  if (!row) {
    row = rowFrom(template, [
      [template.getAttribute('data-mode-index-token'), index],
      [template.getAttribute('data-item-token'), itemId],
    ]);
    // Text, as everywhere a catalog name lands.
    row.querySelector('.production-rate__name').textContent = label;
    row.querySelector('button').setAttribute('aria-label', 'Remove ' + label);
    // Experience is counted in points, not items (MCO-834), as the server labels its own rows.
    if (itemId === template.dataset.experienceId) {
      row.querySelector('.production-rate__label').textContent = template.dataset.experienceRateLabel;
    }
    list.appendChild(row);
  }
  clearSelectedItem(combo);
  block.classList.remove('production-mode--adding');
  const usesPart = block.querySelector('.production-uses');
  if (usesPart) usesPart.classList.remove('production-uses--adding');
  row.querySelector('input[type=number]').focus();
  refreshProductionRecommendation();
}

function showItemSearch(button, part) {
  const holder = part === 'uses' ? button.closest('.production-uses') : button.closest('.production-mode');
  if (!holder) return;
  holder.classList.add(part === 'uses' ? 'production-uses--adding' : 'production-mode--adding');
  const input = holder.querySelector((part === 'uses' ? '.production-uses__add' : '.production-mode__add') + ' .item-search-input');
  if (input) input.focus();
}

function refreshProductionRecommendation() {
  const note = document.getElementById('production-recommendation');
  if (!note) return;
  const farm = document.querySelector('.category-radio[value="FARM"]');
  const isFarm = farm && farm.checked;
  // A removed way's rates are disabled until Save, and count no more than Save sends them (MCO-805).
  const hasRates = document.querySelectorAll('#production-modes input[name^="productionRate["]:not(:disabled)').length > 0;
  note.classList.toggle('production-recommendation--hidden', !isFarm || hasRates);
}

function addProductionMode(kind) {
  const groups = document.getElementById('production-modes');
  const container = document.getElementById('production-ways-' + kind);
  const section = document.getElementById('draft-productions');
  // One template per kind: the build-time one brings its own materials upload. Cloned from the
  // server's markup so the new way's search is the same as the others', version range included.
  const template = document.getElementById('production-mode-template-' + kind);
  if (!groups || !container || !section || !template) return;
  const index = parseInt(section.dataset.modeCount, 10);
  section.dataset.modeCount = String(index + 1);

  // The first way grows a name field, and becomes a row, once there is a second to tell it apart
  // from (MCO-803).
  groups.classList.remove('production-ways-groups--alone');
  groups.querySelectorAll('.production-mode').forEach(function (way) {
    way.classList.remove('production-mode--alone');
    const hidden = way.querySelector('input[type=hidden][name$="][name]"]');
    if (!hidden) return;
    const kindInput = way.querySelector('input[type=hidden][name$="][kind]"]');
    const field = document.createElement('label');
    field.className = 'production-mode__name-field';
    const caption = document.createElement('span');
    caption.className = 'form-label';
    caption.textContent = 'Name';
    const named = document.createElement('input');
    named.type = 'text';
    named.className = 'form-control production-mode__name';
    named.name = hidden.name;
    // A way that already has a name keeps it when it grows a visible field.
    named.value = hidden.value;
    named.placeholder = kindInput && kindInput.value === 'BUILD_TIME'
      ? '4 modules, or With storage'
      : 'Max speed, or Skeletons only';
    field.appendChild(caption);
    field.appendChild(named);
    hidden.replaceWith(field);
  });

  const holder = document.createElement('div');
  holder.innerHTML = template.innerHTML.split(template.getAttribute('data-mode-index-token')).join(String(index));
  const way = holder.querySelector('.production-mode');
  if (!way) return;
  // Opened after it is inserted, so it closes whichever row was open and is there to be named
  // (board WA4). Inserted open, the browser closes the newcomer instead: a `details` joining a
  // name group with an open member gives way to it.
  container.appendChild(way);
  way.open = true;

  // The way's search and upload are inert until htmx is told about the new nodes.
  if (window.htmx) htmx.process(way);
  const name = way.querySelector('.production-mode__name');
  if (name) name.focus();
}

// A pick in a way's search is the add. Read in the capture phase: selectSearchedItem
// (item-search.js) empties the result list as it runs, so by the bubble phase the option is out of
// the document and no longer knows its way. The add waits until the pick has filled the combo.
document.addEventListener('click', function (e) {
  const target = e.target;
  if (!(target instanceof Element)) return;

  const option = target.closest('.item-search-option');
  const add = option && option.closest('.production-mode__add, .production-uses__add');
  if (add) {
    const way = add.closest('.production-mode');
    const uses = add.classList.contains('production-uses__add');
    setTimeout(function () { addProductionRate(way, uses); }, 0);
  }

  // A button can remove the row it sits in (data-remove-closest), so what it refreshes is found now
  // and refreshed once the click is done.
  const button = target.closest('button');
  if (!button) return;
  const inMaterials = !!button.closest('#' + MATERIAL_LIST_ID);
  setTimeout(function () {
    refreshProductionRecommendation();
    if (inMaterials) materialsChanged();
  }, 0);
}, true);

document.addEventListener('change', function (e) {
  if (e.target instanceof Element && e.target.classList.contains('category-radio')) refreshProductionRecommendation();
});

// --- Works in ------------------------------------------------------------------------------------

/** A row from the template at the next free index. A row's Remove is data-remove-closest. */
function addVersionRange() {
  const rows = document.getElementById('version-range-rows');
  const template = document.getElementById('version-range-template');
  if (!rows || !template) return;
  const used = Array.from(rows.querySelectorAll('[data-range-index]')).map(function (r) {
    return parseInt(r.dataset.rangeIndex, 10) || 0;
  });
  const next = used.length ? Math.max.apply(null, used) + 1 : 0;
  const holder = document.createElement('div');
  holder.innerHTML = template.innerHTML.split(template.getAttribute('data-range-index-token')).join(String(next));
  const row = holder.querySelector('.version-range');
  if (row) rows.appendChild(row);
}

// --- Credits (MCO-837) ---------------------------------------------------------------------------

/** A Credits row from the template at the next free index, its Role focused. */
function addCredit() {
  const rows = document.getElementById('design-credit-rows');
  const template = document.getElementById('design-credit-template');
  if (!rows || !template) return;
  const used = Array.from(rows.querySelectorAll('[data-credit-index]')).map(function (r) {
    return parseInt(r.dataset.creditIndex, 10) || 0;
  });
  const next = used.length ? Math.max.apply(null, used) + 1 : 0;
  const holder = document.createElement('div');
  holder.innerHTML = template.innerHTML.split(template.getAttribute('data-credit-index-token')).join(String(next));
  const row = holder.querySelector('.design-credit');
  if (!row) return;
  rows.appendChild(row);
  const role = row.querySelector('input');
  if (role) role.focus();
}

// --- A category's map field ----------------------------------------------------------------------

/**
 * A blank copy of the field's last row. Cloned rather than drawn from a <template>, which would
 * render every option of a dynamic select a second time on every page load.
 */
function addMapRow(containerId) {
  const container = document.getElementById(containerId);
  const last = container && container.lastElementChild;
  if (!last) return;
  const row = last.cloneNode(true);
  row.querySelectorAll('[id]').forEach(function (el) { el.removeAttribute('id'); });
  row.querySelectorAll('input, textarea').forEach(function (el) {
    if (el.type === 'checkbox' || el.type === 'radio') el.checked = false;
    else el.value = '';
  });
  row.querySelectorAll('select').forEach(function (el) { el.selectedIndex = 0; });
  container.appendChild(row);
}

// --- The hooks -----------------------------------------------------------------------------------

document.addEventListener('click', function (e) {
  const target = e.target;
  if (!(target instanceof Element)) return;
  let hook;

  if ((hook = target.closest('[data-material-add-open]'))) openMaterialAddLine(hook);
  else if ((hook = target.closest('[data-material-list-toggle]'))) toggleMaterialList(hook);
  else if ((hook = target.closest('[data-material-add]'))) addMaterial(hook);
  else if ((hook = target.closest('[data-way-add]'))) addProductionMode(hook.getAttribute('data-way-add'));
  else if ((hook = target.closest('[data-way-item-search]'))) showItemSearch(hook, hook.getAttribute('data-way-item-search'));
  else if ((hook = target.closest('[data-version-range-add]'))) addVersionRange();
  else if ((hook = target.closest('[data-credit-add]'))) addCredit();
  else if ((hook = target.closest('[data-map-add-row]'))) addMapRow(hook.getAttribute('data-map-add-row'));
});

/**
 * Keeps "Add 2 sections · 2,778 items" true as boxes are ticked. A section counts when it is ticked
 * and has a ticked row left, the rule `acceptedReviewItems` applies.
 */
document.addEventListener('change', function (e) {
  const review = e.target instanceof Element && e.target.closest('[data-review-count]');
  if (!review) return;
  let sections = 0;
  let items = 0;
  review.querySelectorAll('.litematic-review__section').forEach(function (s) {
    if (!s.querySelector('.litematic-review__section-include').checked) return;
    const rows = s.querySelectorAll('.litematic-review__row-include:checked');
    if (!rows.length) return;
    sections++;
    rows.forEach(function (r) { items += parseInt(r.value, 10) || 0; });
  });
  // LitematicReview.kt's sectionsLabel and count, in the same words.
  review.querySelector('.litematic-review__add-sections').textContent = sections + (sections === 1 ? ' section' : ' sections');
  review.querySelector('.litematic-review__add-items').textContent = items.toLocaleString('en-US') + ' items';
});

// The line under "I did" is exactly what will be printed, so it follows what is typed, including in
// a name "+ Add another name" swapped in.
document.addEventListener('input', function (e) {
  const credit = e.target instanceof Element && e.target.closest('fieldset.credit');
  const line = credit && credit.querySelector('[data-credited-to]');
  if (!line) return;
  const others = Array.from(credit.querySelectorAll('.credit__with input'))
    .map(function (i) { return i.value.trim(); })
    .filter(Boolean);
  line.textContent = 'Credited to ' + [line.dataset.creditedTo].concat(others).join(', ');
});
