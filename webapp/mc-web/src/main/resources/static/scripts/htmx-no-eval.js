// htmx evaluates nothing (MCO-790). Its `hx-on:*` handlers, `js:` hx-vals, `js:` hx-confirm and
// trigger filters are compiled with the Function constructor, which a CSP without 'unsafe-eval'
// refuses (MCO-415). htmx 4 has no setting that turns this off (`allowEval` is gone), but an
// extension may swap the constructors it compiles with (`initSecurity`, the hook its `hx-csp`
// extension uses). This swaps in ones that refuse, so a stray `hx-on` fails on every page, with
// every CSP, instead of only once the header is tightened. A behaviour is a `data-` hook and a
// listener in this bundle instead; one that runs after a request is `data-on-success`
// (dom-actions.js).
//
// The design form (`form.idea-form`) is still exempt: its `js:` values and `hx-on`s are MCO-549's,
// and this exemption goes with them.
//
// It has to register before htmx initialises. htmx loads synchronously ahead of this deferred
// bundle and initialises on DOMContentLoaded, which deferred scripts run before.

const EVAL_EXEMPT = 'form.idea-form';
const AsyncFunction = Object.getPrototypeOf(async function () {}).constructor;

function refusing(Real) {
  // htmx calls this with `new`; a constructor that returns a function hands back that function.
  return function () {
    const args = Array.prototype.slice.call(arguments);
    return function () {
      if (this instanceof Element && this.closest(EVAL_EXEMPT)) {
        return Real.apply(null, args).apply(this, arguments);
      }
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
      api.initSecurity(null, refusing(Function), refusing(AsyncFunction));
    },
  });
}
