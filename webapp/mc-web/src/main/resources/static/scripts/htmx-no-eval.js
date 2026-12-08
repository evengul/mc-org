// htmx evaluates nothing (MCO-790). Its `hx-on:*` handlers, `js:` hx-vals, `js:` hx-confirm and
// trigger filters are compiled with the Function constructor, which a CSP without 'unsafe-eval'
// refuses (MCO-415). htmx 4 has no setting that turns this off (`allowEval` is gone), but an
// extension may swap the constructors it compiles with (`initSecurity`, the hook its `hx-csp`
// extension uses). This swaps in ones that refuse, so a stray `hx-on` fails on every page, with
// every CSP, instead of only once the header is tightened. A behaviour is a `data-` hook and a
// listener in this bundle instead; one that runs after a request is `data-on-success`
// (dom-actions.js).
//
// Nothing is exempt. The design form was, until MCO-549 moved its `js:` values and `hx-on`s into
// design-form.js and dom-actions.js's `clear-value`.
//
// It has to register before htmx initialises. htmx loads synchronously ahead of this deferred
// bundle and initialises on DOMContentLoaded, which deferred scripts run before.

function refusing() {
  // htmx calls this with `new`; a constructor that returns a function hands back that function.
  return function () {
    const args = Array.prototype.slice.call(arguments);
    return function () {
      const message = 'htmx was asked to evaluate a string, and Seam does not (MCO-790). ' +
        'Use a data- hook instead (dom-actions.js): ' + args[args.length - 1];
      console.error(message, this);
      throw new EvalError(message);
    };
  };
}

if (window.htmx) {
  htmx.registerExtension('seam-no-eval', {
    init: function (api) {
      api.initSecurity(null, refusing(), refusing());
    },
  });
}
