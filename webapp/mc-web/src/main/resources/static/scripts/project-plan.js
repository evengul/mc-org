/**
 * project-plan.js - Interactions for the project page's plan
 *
 * - Next up, the logged-amount field, drill scroll restoration, fold state across re-renders
 *
 * The resource editing (quantity, add form, item search keys) is checklist.js's (MCO-740).
 */

(function () {
    'use strict';

    // -------------------------------------------------------------------------

    // -------------------------------------------------------------------------
    // Drill scroll restoration (MCO-244): drilling into a target's source chain
    // (DrillView.kt) and "< Back to plan" both outerHTML-swap #project-content, which
    // otherwise leaves the page scrolled wherever the new (usually shorter) content
    // happens to land. Remember the scroll position on the way in — via the
    // `data-drill-nav="in"` marker on every drill trigger (ProjectDetailPage.kt) — and
    // restore it once #project-content settles back on a non-drill view (no
    // `.drill-header`, see DrillView.kt). Scoped per-project via sessionStorage so it
    // survives the swap and multiple drill round-trips.
    // -------------------------------------------------------------------------

    function drillScrollKey() {
        var projectId = getProjectIdFromUrl();
        return projectId ? 'drillScroll:' + projectId : null;
    }

    function initDrillScrollRestore() {
        if (document.body.dataset.drillScrollInit) return;
        document.body.dataset.drillScrollInit = 'true';

        document.body.addEventListener('click', function (e) {
            var trigger = e.target.closest('[data-drill-nav="in"]');
            if (!trigger) return;
            var key = drillScrollKey();
            if (!key) return;
            try {
                window.sessionStorage.setItem(key, String(window.scrollY));
            } catch (err) { /* storage unavailable — non-fatal, scroll just won't restore */ }
        });

        document.body.addEventListener('htmx:after:settle', function (e) {
            if (!e.target || e.target.id !== 'project-content') return;
            if (e.target.querySelector('.drill-header')) return; // still in the drill chain
            var key = drillScrollKey();
            if (!key) return;
            try {
                var saved = window.sessionStorage.getItem(key);
                if (saved === null) return;
                window.sessionStorage.removeItem(key);
                window.scrollTo(0, parseInt(saved, 10));
            } catch (err) { /* storage unavailable */ }
        });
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
    // Next up (MCO-481)
    // -------------------------------------------------------------------------

    // Every candidate is already in the DOM with all but one hidden, so cycling is a class
    // swap. No round trip, no server state, and nothing to restore after an HTMX re-render.
    function initNextUp() {
        var widget = document.getElementById('next-up');
        if (!widget || widget.dataset.nextUpBound === 'true') return;
        var button = document.getElementById('next-up-shuffle');
        if (!button) return;

        var cards = widget.querySelectorAll('.next-up__card');
        if (cards.length < 2) return;

        widget.dataset.nextUpBound = 'true';
        var shown = 0;
        button.addEventListener('click', function () {
            cards[shown].classList.add('next-up__card--hidden');
            shown = (shown + 1) % cards.length;
            cards[shown].classList.remove('next-up__card--hidden');
        });
    }


    // -------------------------------------------------------------------------
    // Work strip: the logged-amount field
    //
    // The steppers post a delta; this field posts an absolute amount, so it sends
    // the difference between what you typed and what is stored. Committing on
    // Enter or blur rather than on every keystroke — a plan re-derives on each
    // write, and doing that per character would be absurd.
    // -------------------------------------------------------------------------

    function initLoggedInputs() {
        document.querySelectorAll('.work-strip__logged-input').forEach(function (input) {
            if (input.dataset.bound === 'true') return;
            input.dataset.bound = 'true';

            function commit() {
                var required = parseInt(input.dataset.required, 10) || 0;
                var have = parseInt(input.dataset.have, 10) || 0;
                // Strip anything that is not a digit, then clamp. An unparseable
                // value reverts rather than being guessed at.
                var digits = String(input.value).replace(/[^0-9]/g, '');
                if (digits === '') {
                    input.value = String(have);
                    return;
                }
                var next = Math.max(0, Math.min(required, parseInt(digits, 10)));
                input.value = String(next);
                var delta = next - have;
                if (delta === 0) return;

                if (window.htmx) {
                    window.htmx.ajax('PATCH', input.dataset.post, {
                        target: '#' + input.dataset.row,
                        swap: 'outerHTML',
                        values: {
                            itemId: input.dataset.itemId,
                            amount: delta,
                            required: required,
                            working: true
                        }
                    });
                }
            }

            input.addEventListener('keydown', function (event) {
                if (event.key === 'Enter') {
                    event.preventDefault();
                    input.blur();
                }
            });
            input.addEventListener('blur', commit);
        });
    }

    // -------------------------------------------------------------------------
    // Fold state across re-renders (MCO-585): a change to a target, its quantity
    // or its source answers with the whole #project-content, which arrives with
    // every <details> in its server default. A fold the reader opened — say the
    // table's single-item tail, where the row they are editing lives — would shut
    // on every edit. Remember what the reader toggled, keyed by the fold's class
    // and its position among folds of that class, and put it back after each swap.
    // Only folds the reader touched are restored; the rest keep the server's say.
    // -------------------------------------------------------------------------

    var foldState = {};

    function foldKey(details) {
        var content = document.getElementById('project-content');
        var cls = details.classList[0];
        if (!content || !cls || !content.contains(details)) return null;
        var siblings = content.querySelectorAll('details.' + cls);
        return cls + ':' + Array.prototype.indexOf.call(siblings, details);
    }

    function initFoldStateKeep() {
        if (document.body.dataset.foldStateInit) return;
        document.body.dataset.foldStateInit = 'true';

        // 'toggle' does not bubble; capture sees it on the way down.
        document.addEventListener('toggle', function (e) {
            if (!e.target || e.target.tagName !== 'DETAILS') return;
            var key = foldKey(e.target);
            if (key) foldState[key] = e.target.open;
        }, true);

        document.body.addEventListener('htmx:after:settle', function () {
            var content = document.getElementById('project-content');
            if (!content) return;
            content.querySelectorAll('details').forEach(function (d) {
                var key = foldKey(d);
                if (key && key in foldState && d.open !== foldState[key]) d.open = foldState[key];
            });
        });
    }

    // -------------------------------------------------------------------------
    // Init
    // -------------------------------------------------------------------------

    function init() {
        initNextUp();
        initLoggedInputs();
        initDrillScrollRestore();
        initFoldStateKeep();
    }

    document.addEventListener('DOMContentLoaded', init);
    document.addEventListener('htmx:after:settle', init);
})();
