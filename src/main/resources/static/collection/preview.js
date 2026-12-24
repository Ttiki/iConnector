/** Renders a form preview from the fields that define the data table. */
export function renderPreview(container, definition) {
    container.replaceChildren();

    const legend = document.createElement("legend");
    legend.textContent = definition.name || "Entry fields";
    container.append(legend);

    for (const field of definition.fields) {
        const label = document.createElement("label");
        const text = document.createElement("span");

        text.textContent =
            `${field.label || field.id || "Unnamed field"}`
            + `${field.required ? " *" : ""}`;

        const input = document.createElement(
            field.type === "BOOLEAN" ? "select" : "input"
        );

        if (field.type === "BOOLEAN") {
            input.add(new Option("Choose a value", ""));
            input.add(new Option("Yes", "true"));
            input.add(new Option("No", "false"));
        } else {
            input.type = {
                STRING: "text",
                INTEGER: "number",
                DECIMAL: "number",
                DATE: "date"
            }[field.type];
        }

        input.required = field.required;

        if (field.type === "INTEGER") {
            input.step = "1";
        }

        if (field.type === "DECIMAL") {
            input.step = "any";
        }

        label.append(text, input);
        container.append(label);
    }
}