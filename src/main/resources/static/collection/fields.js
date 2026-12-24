/** Edits field definitions independently of source-system mappings. */
const types = {
    STRING: "Text",
    INTEGER: "Whole number",
    DECIMAL: "Decimal",
    DATE: "Date",
    BOOLEAN: "Yes / no"
};

export function readFields(container) {
    return [...container.rows].map(row => {
        const get = name => row.querySelector(`[name="${name}"]`);
        const decimal = get("type").value === "DECIMAL";

        return {
            id: get("id").value,
            label: get("label").value,
            type: get("type").value,
            required: get("required").checked,
            key: get("key").checked,
            precision: decimal ? Number(get("precision").value) : null,
            scale: decimal ? Number(get("scale").value) : null
        };
    });
}

export function renderFields(container, fields, changed) {
    container.replaceChildren();

    for (const field of fields) {
        addField(container, field, changed);
    }
}

export function addField(container, field, changed) {
    const row = container.insertRow();

    function input(name, type, value) {
        const element = document.createElement("input");

        element.name = name;
        element.type = type;
        element.setAttribute("aria-label", name);

        if (type === "checkbox") {
            element.checked = Boolean(value);
        } else {
            element.value = value ?? "";
        }

        return element;
    }

    function cell(element) {
        row.insertCell().append(element);
    }

    const id = input("id", "text", field.id);
    id.required = true;
    id.maxLength = 63;
    id.pattern = "[a-z][a-z0-9_]{0,62}";

    const label = input("label", "text", field.label);
    label.required = true;
    label.maxLength = 120;

    const type = document.createElement("select");
    type.name = "type";
    type.setAttribute("aria-label", "Field type");

    for (const [value, label] of Object.entries(types)) {
        type.add(new Option(label, value));
    }

    type.value = field.type;

    const required = input("required", "checkbox", field.required);
    const key = input("key", "checkbox", field.key);

    const precision = input(
        "precision",
        "number",
        field.precision ?? 18
    );

    precision.min = "1";
    precision.max = "38";
    precision.step = "1";
    precision.required = true;

    const scale = input("scale", "number", field.scale ?? 2);
    scale.min = "0";
    scale.max = "38";
    scale.step = "1";
    scale.required = true;

    const decimal = document.createElement("div");
    decimal.className = "decimal";
    decimal.append(precision, scale);

    const remove = document.createElement("button");
    remove.type = "button";
    remove.textContent = "Remove";

    remove.addEventListener("click", () => {
        row.remove();
        changed();
    });

    function updateType() {
        const active = type.value === "DECIMAL";

        decimal.hidden = !active;
        precision.disabled = !active;
        scale.disabled = !active;
        scale.max = precision.value;

        if (key.checked) {
            required.checked = true;
        }

        required.disabled = key.checked;
    }

    row.addEventListener("input", () => {
        updateType();
        changed();
    });

    row.addEventListener("change", () => {
        updateType();
        changed();
    });

    cell(id);
    cell(label);
    cell(type);
    cell(required);
    cell(key);
    cell(decimal);
    cell(remove);

    updateType();
}