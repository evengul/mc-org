// The page's one confirm dialog (Modal.kt confirmModal, opened by hxConfirm in hx.kt): tier 1
// (type the name) and tier 2 (a button that names the verb) of the destructive-action rule.

const MODAL_ID = 'confirm-modal';
let currentConfig = null;

// htmx waits on a prevented confirm until issueRequest() or dropRequest() is called, and the
// element's request queue waits with it: a dialog closed without either leaves that button dead
// until reload. So every way the dialog closes settles the request (see the 'close' listener).
window.addEventListener('htmx:confirm', function(event) {
  const { ctx, issueRequest, dropRequest } = event.detail;
  const trigger = ctx.sourceElement;

  if (trigger && trigger.hasAttribute('data-confirm')) {
    event.preventDefault();

    showConfirmModal({
      title: trigger.getAttribute('data-confirm-title'),
      confirmLabel: trigger.getAttribute('data-confirm-label'),
      cancelLabel: trigger.getAttribute('data-confirm-cancel-label') || 'Cancel',
      description: trigger.getAttribute('data-confirm-description'),
      warning: trigger.getAttribute('data-confirm-warning'),
      confirmText: trigger.getAttribute('data-confirm-text'),
      issueRequest,
      dropRequest
    });
  }
})

/**
 * Show the confirm dialog
 * @param {Object} config - Configuration object
 * @param {string} config.title - Modal title
 * @param {string} config.confirmLabel - The confirm button's text: the verb
 * @param {string} config.cancelLabel - The back-out button's text
 * @param {string} config.description - Modal description
 * @param {string} config.warning - Warning message
 * @param {string} [config.confirmText] - Text user must type to confirm (optional, enables type-to-confirm mode)
 * @param {function} config.issueRequest - Sends the request
 * @param {function} config.dropRequest - Abandons it
 */
showConfirmModal = function(config) {
    currentConfig = config;

    const modal = document.getElementById(MODAL_ID);
    const title = document.getElementById(`${MODAL_ID}-title`);
    const description = document.getElementById(`${MODAL_ID}-description`);
    const warning = document.getElementById(`${MODAL_ID}-warning`);
    const inputContainer = document.getElementById(`${MODAL_ID}-input-container`);
    const inputLabel = document.getElementById(`${MODAL_ID}-input-label`);
    const input = document.getElementById(`${MODAL_ID}-input`);
    const confirmBtn = document.getElementById(`${MODAL_ID}-confirm-btn`);
    const cancelBtn = document.getElementById(`${MODAL_ID}-cancel-btn`);
    const validationError = document.getElementById(`${MODAL_ID}-validation-error`);

    // Populate modal content
    title.textContent = config.title;
    confirmBtn.textContent = config.confirmLabel;
    cancelBtn.textContent = config.cancelLabel;
    if (config.description) {
      description.textContent = config.description;
      description.style.display = 'block';
    } else {
      description.style.display = 'none';
    }
    if (config.warning) {
      warning.textContent = config.warning;
      warning.style.display = 'block';
    } else {
      warning.style.display = 'none';
    }

    // Reset input
    input.value = '';
    validationError.style.display = 'none';

    // Check if type-to-confirm mode
    if (config.confirmText) {
        // Type-to-confirm mode
        inputContainer.style.display = 'block';
        inputLabel.textContent = `Type "${config.confirmText}" to confirm`;
        confirmBtn.disabled = true;
        input.focus();
    } else {
        // Simple confirm mode
        inputContainer.style.display = 'none';
        confirmBtn.disabled = false;
    }

    modal.showModal();
};

/**
 * Close the confirmation modal
 */
window.closeConfirmModal = function() {
    const modal = document.getElementById(MODAL_ID);
    const input = document.getElementById(`${MODAL_ID}-input`);

    input.value = '';

    // The 'close' listener below drops a request still waiting on this dialog.
    modal.close();
};

/**
 * Validate type-to-confirm input
 */
window.validateConfirmation = function() {
    if (!currentConfig || !currentConfig.confirmText) {
        return;
    }

    const input = document.getElementById(`${MODAL_ID}-input`);
    const confirmBtn = document.getElementById(`${MODAL_ID}-confirm-btn`);
    const validationError = document.getElementById(`${MODAL_ID}-validation-error`);

    const isMatch = input.value === currentConfig.confirmText;

    confirmBtn.disabled = !isMatch;

    // Show validation error if user has typed something but it doesn't match
    if (input.value.length > 0 && !isMatch) {
        validationError.style.display = 'block';
    } else {
        validationError.style.display = 'none';
    }
};

/**
 * Send the request the dialog was holding
 */
window.executeConfirmation = function() {
    if (!currentConfig) {
        return;
    }

    // Cleared before closing, so the 'close' listener does not drop what was just issued.
    const config = currentConfig;
    currentConfig = null;
    config.issueRequest();

    window.closeConfirmModal();
};

// Close modal on Escape key
document.addEventListener('keydown', function(e) {
    if (e.key === 'Escape') {
        const modal = document.getElementById(MODAL_ID);
        if (modal && (modal.hasAttribute('open') || modal.open)) {
            window.closeConfirmModal();
        }
    }
});

// Cancel, Escape, the × and a backdrop click all close the dialog, the last two without going
// through closeConfirmModal. A dialog's 'close' event does not bubble, hence the capture.
document.addEventListener('close', function(e) {
    if (e.target.id !== MODAL_ID || !currentConfig) return;
    const config = currentConfig;
    currentConfig = null;
    config.dropRequest();
}, true);

