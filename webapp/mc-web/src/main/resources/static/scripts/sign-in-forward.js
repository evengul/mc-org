// The "Signing you in…" page (SigningInPage.kt, MCO-772) answers Microsoft's redirect at once and
// hands the same query to the sign-in chain. `replace`, not `assign`, so the back button never
// lands on a page that would forward again and spend the single-use code a second time.
//
// Only a same-origin path to the chain is followed: the value is built by the server, and this
// refuses anything else rather than trusting that it always will be.
const page = document.querySelector('[data-sign-in-forward]');
if (!page) return;
const target = page.getAttribute('data-sign-in-forward');
if (!target || !target.startsWith('/auth/oidc/microsoft-complete')) return;
window.location.replace(target);
