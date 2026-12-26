/** Generates fields for the designer preview and the published entry form. */
export function renderFormFields(container, definition) {
    container.replaceChildren();

    const legend = document.createElement("legend");
    legend.textContent = definition.name || "Entry fields";
    container.append(legend);

    const inputs = new Map();
    const errors = new Map();

    for (const field of definition.fields) {
        const label = document.createElement("label");
        const caption = document.createElement("span");

        caption.textContent =
            `${field.label || field.id || "Unnamed field"}`
            + `${field.required ? " *" : ""}`;

        const input = document.createElement(
            field.type === "BOOLEAN" ? "select" : "input"
        );

        input.name = field.id;
        input.id = `field_${field.id}`;
        input.required = field.required;

        if (field.type === "BOOLEAN") {
            input.add(new Option("Choose a value", ""));
            input.add(new Option("Yes", "true"));
            input.add(new Option("No", "false"));
        } else {
            input.type = field.type === "DATE" ? "date" : "text";
            input.maxLength = 10_000;

            if (field.type === "INTEGER") {
                input.inputMode = "numeric";
                input.pattern = "(?:\\+|-)?[0-9]+";
                input.title = "Enter a whole number.";
            }

            if (field.type === "DECIMAL") {
                input.inputMode = "decimal";
                input.pattern =
                    "(?:\\+|-)?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)";

                input.title = "Use a dot as the decimal separator.";
            }
        }

        const error = document.createElement("span");
        error.className = "field-error";
        error.id = `error_${field.id}`;
        error.setAttribute("role", "alert");

        input.setAttribute("aria-describedby", error.id);

        input.addEventListener("input", () => {
            error.textContent = "";
            input.removeAttribute("aria-invalid");
        });

        label.append(caption, input);

        if (field.type === "DECIMAL") {
            const hint = document.createElement("small");
            hint.textContent =
                `Use a dot for decimals; up to ${field.scale} decimal places.`;

            label.append(hint);
        }

        if (field.key) {
            const hint = document.createElement("small");
            hint.textContent = "Part of the record identifier.";
            label.append(hint);
        }

        label.append(error);
        container.append(label);

        inputs.set(field.id, input);
        errors.set(field.id, error);
    }

    function clearErrors() {
        for (const [id, input] of inputs) {
            input.removeAttribute("aria-invalid");
            errors.get(id).textContent = "";
        }
    }

    return {
        values() {
            return Object.fromEntries(
                [...inputs].map(([id, input]) => [id, input.value])
            );
        },

        clearErrors,

        showIssues(issues) {
            clearErrors();

            for (const issue of issues) {
                if (!inputs.has(issue.field)) {
                    continue;
                }

                inputs.get(issue.field)
                    .setAttribute("aria-invalid", "true");

                errors.get(issue.field).textContent = issue.message;
            }
        }
    };
}