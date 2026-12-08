// Forms that open in place rather than in a dialog (MCO-789 moved their inline handlers here).
//
//   data-task-add-toggle="<form id>"   TaskList.kt: shows or hides the add-task form, and focuses
//                                      its input when it shows. Escape in the form hides it again.
//   data-project-edit="open|cancel"    ProjectHeader.kt: swaps the project heading for its edit
//                                      form (`project-heading--editing`) and back.
//   data-rating-clear                  IdeaPage.kt: the comment form's "Clear" unticks the rating,
//                                      and shows only once a rating is picked (`.idea-rating-input`).
//
// A reset puts either form back as it first rendered: the task form hides, and the rating's Clear
// with it. The reset comes from `data-on-success="reset"` after a save (dom-actions.js), or Escape.

const TASK_FORM_VISIBLE = 'add-task-inline--visible';
const EDITING = 'project-heading--editing';
const RATING_CLEAR_HIDDEN = 'idea-comment-reset--hidden';

document.addEventListener('click', function (e) {
  const target = e.target;
  if (!(target instanceof Element)) return;

  const taskToggle = target.closest('[data-task-add-toggle]');
  if (taskToggle) {
    const form = document.getElementById(taskToggle.getAttribute('data-task-add-toggle'));
    if (!form) return;
    if (form.classList.toggle(TASK_FORM_VISIBLE)) {
      const input = form.querySelector('input');
      if (input) input.focus();
    }
    return;
  }

  const projectEdit = target.closest('[data-project-edit]');
  if (projectEdit) {
    const heading = projectEdit.closest('.project-heading');
    if (!heading) return;
    if (projectEdit.getAttribute('data-project-edit') === 'open') {
      heading.classList.add(EDITING);
      const input = heading.querySelector('.project-heading__form input');
      if (input) input.focus();
    } else {
      heading.classList.remove(EDITING);
    }
    return;
  }

  const ratingClear = target.closest('[data-rating-clear]');
  if (ratingClear) {
    const form = ratingClear.closest('form');
    if (form) form.querySelectorAll('.idea-rating-input').forEach(function (input) { input.checked = false; });
    ratingClear.classList.add(RATING_CLEAR_HIDDEN);
  }
});

document.addEventListener('change', function (e) {
  const input = e.target;
  if (!(input instanceof HTMLInputElement) || !input.classList.contains('idea-rating-input')) return;
  const form = input.closest('form');
  const clear = form && form.querySelector('[data-rating-clear]');
  if (clear) clear.classList.remove(RATING_CLEAR_HIDDEN);
});

document.addEventListener('keydown', function (e) {
  if (e.key !== 'Escape' || !(e.target instanceof Element)) return;
  const form = e.target.closest('form');
  if (!form || !form.classList.contains(TASK_FORM_VISIBLE)) return;
  form.reset();
});

document.addEventListener('reset', function (e) {
  const form = e.target;
  if (!(form instanceof HTMLFormElement)) return;
  form.classList.remove(TASK_FORM_VISIBLE);
  const clear = form.querySelector('[data-rating-clear]');
  if (clear) clear.classList.add(RATING_CLEAR_HIDDEN);
});
