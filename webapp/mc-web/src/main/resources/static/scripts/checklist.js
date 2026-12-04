/**
 * checklist.js - Interactions for the checklist page's edit mode (MCO-740)
 *
 * - Qty inline edit: every row's input is showing; Enter/blur triggers HTMX PATCH, Escape reverts
 * - Add resource form: posts the chosen item, and the answer redraws the checklist
 * - Item search keyboard navigation (selection itself is item-search.js's)
 */

(function () {
    'use strict';

    // -------------------------------------------------------------------------
    // Qty inline edit
    // -------------------------------------------------------------------------

    function initQtyEdit() {
        // The area, not #plan-resource-table: the folded single-item tail is a table of its own
        // beside it, and its quantities edit like any other. (Ignored rows have no input.)
        var table = document.getElementById('plan-resources-area');
        if (!table) return;
        if (table.dataset.qtyInitialized) return;
        table.dataset.qtyInitialized = 'true';

        table.addEventListener('click', function (e) {
            var td = e.target.closest('.plan-resource-table__qty');
            if (!td) return;
            // Don't open again if already editing
            if (td.classList.contains('plan-resource-table__qty--editing')) return;

            var input = td.querySelector('.plan-resource-table__qty-input');
            if (!input) return;

            td.classList.add('plan-resource-table__qty--editing');
            input.focus();
            input.select();
        });

        table.addEventListener('keydown', function (e) {
            var input = e.target;
            if (!input.classList.contains('plan-resource-table__qty-input')) return;
            var td = input.closest('.plan-resource-table__qty');
            if (!td) return;

            if (e.key === 'Enter') {
                e.preventDefault();
                submitQty(td, input);
            } else if (e.key === 'Escape') {
                revertQty(td, input);
            }
        });

        table.addEventListener('blur', function (e) {
            var input = e.target;
            if (!input.classList.contains('plan-resource-table__qty-input')) return;
            var td = input.closest('.plan-resource-table__qty');
            if (!td) return;
            submitQty(td, input);
        }, true);
    }

    function submitQty(td, input) {
        // Enter submits and leaves editing; the blur that follows must not submit again. In edit
        // mode every row's input is already showing (checklist--editing), so the guard is the
        // unchanged check below, which compares with what was last sent.
        var editMode = !!document.querySelector('.checklist--editing');
        if (!editMode && !td.classList.contains('plan-resource-table__qty--editing')) return;
        td.classList.remove('plan-resource-table__qty--editing');
        var val = parseInt(input.value, 10);
        // Unchanged is not an edit: each one re-derives the whole plan.
        if (isNaN(val) || val < 1 || String(val) === td.dataset.currentQty) {
            revertQty(td, input);
            return;
        }
        td.dataset.currentQty = String(val);
        htmx.trigger(input, 'qty-commit');
    }

    function revertQty(td, input) {
        td.classList.remove('plan-resource-table__qty--editing');
        var original = td.dataset.currentQty || '1';
        input.value = original;
        var display = td.querySelector('.plan-resource-table__qty-display');
        if (display) display.textContent = original;
    }

    // -------------------------------------------------------------------------
    // Add resource form
    // -------------------------------------------------------------------------

    function initAddResourceForm() {
        var submitBtn = document.getElementById('plan-add-resource-submit');
        var resourceForm = document.getElementById('plan-resource-form');
        if (!submitBtn || !resourceForm) return;
        if (submitBtn.dataset.initialized) return;
        submitBtn.dataset.initialized = 'true';

        if (submitBtn && resourceForm) {
            submitBtn.addEventListener('click', function () {
                var itemId = document.getElementById('plan-selected-item-id');
                var qty = document.getElementById('plan-item-amount');
                if (!itemId || !itemId.value.trim()) return;

                var worldId = getWorldIdFromUrl();
                var projectId = getProjectIdFromUrl();
                if (!worldId || !projectId) return;

                var url = '/worlds/' + worldId + '/projects/' + projectId + '/resources/gathering?context=plan';
                // The answer is the whole checklist, in the edit mode the page is in.
                htmx.ajax('POST', url, {
                    target: '#project-content',
                    swap: 'outerHTML',
                    values: {
                        requiredItemId: itemId.value.trim(),
                        requiredAmount: qty ? qty.value : '1'
                    }
                });

            });
        }
    }

    function resetAddResourceForm() {
        var searchInput = document.getElementById('plan-item-search');
        var itemId = document.getElementById('plan-selected-item-id');
        var results = document.getElementById('plan-item-search-results');
        var qty = document.getElementById('plan-item-amount');
        if (searchInput) searchInput.value = '';
        if (itemId) itemId.value = '';
        if (results) results.innerHTML = '';
        if (qty) qty.value = '1';
    }


    function resetAddResourceForm() {
        var searchInput = document.getElementById('plan-item-search');
        var itemId = document.getElementById('plan-selected-item-id');
        var results = document.getElementById('plan-item-search-results');
        var qty = document.getElementById('plan-item-amount');
        if (searchInput) searchInput.value = '';
        if (itemId) itemId.value = '';
        if (results) results.innerHTML = '';
        if (qty) qty.value = '1';
    }

    // -------------------------------------------------------------------------
    // URL parsing helpers
    // -------------------------------------------------------------------------

    function getWorldIdFromUrl() {
        var match = window.location.pathname.match(/\/worlds\/(\d+)/);
        return match ? match[1] : null;
    }

    function getProjectIdFromUrl() {
        var match = window.location.pathname.match(/\/projects\/(\d+)/);
        return match ? match[1] : null;
    }

    // -------------------------------------------------------------------------
    // Item search keyboard navigation
    // -------------------------------------------------------------------------

    function initItemSearchKeyNav() {
        var searchInput = document.getElementById('plan-item-search');
        if (!searchInput || searchInput.dataset.keyNavInitialized) return;
        searchInput.dataset.keyNavInitialized = 'true';

        searchInput.addEventListener('keydown', function (e) {
            var results = document.getElementById('plan-item-search-results');
            if (!results) return;
            var options = results.querySelectorAll('.item-search-option');
            if (!options.length) return;

            var current = results.querySelector('.item-search-option--focused');
            var idx = Array.prototype.indexOf.call(options, current);

            if (e.key === 'ArrowDown') {
                e.preventDefault();
                var next = idx < options.length - 1 ? options[idx + 1] : options[0];
                setFocused(results, next);
            } else if (e.key === 'ArrowUp') {
                e.preventDefault();
                var prev = idx > 0 ? options[idx - 1] : options[options.length - 1];
                setFocused(results, prev);
            } else if (e.key === 'Enter') {
                if (current) {
                    e.preventDefault();
                    window.selectSearchedItem(current);
                    searchInput.focus();
                }
            } else if (e.key === 'Escape') {
                results.innerHTML = '';
                searchInput.blur();
            }
        });
    }

    function setFocused(results, el) {
        results.querySelectorAll('.item-search-option--focused')
            .forEach(function (o) { o.classList.remove('item-search-option--focused'); });
        el.classList.add('item-search-option--focused');
        el.scrollIntoView({ block: 'nearest' });
    }

    function init() {
        initQtyEdit();
        initAddResourceForm();
        initItemSearchKeyNav();
    }

    document.addEventListener('DOMContentLoaded', init);
    document.addEventListener('htmx:after:settle', init);
})();
