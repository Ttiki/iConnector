/** Previews the same fields used by the published entry form. */
import { renderFormFields } from "./form-fields.js";

export function renderPreview(container, definition) {
    renderFormFields(container, definition);
}