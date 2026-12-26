/** Coordinates the dataset list, draft editor and published versions. */
import {
    initialiseSession,
    request,
    templateUrl,
    appUrl,
    entryUrl
} from "./api.js";

import {
    renderFields,
    readFields,
    addField
} from "./fields.js";

import { renderPreview } from "./preview.js";

const byId = id => document.getElementById(id);

const state = {
    detail: null,
    dirty: false,
    busy: false,
    version: ""
};

const fields = byId("fields");

function definition() {
    return {
        name: byId("name").value,
        programmeId: byId("programme").value,
        fields: readFields(fields)
    };
}

function message(text, error = false) {
    byId("status").textContent = text;
    byId("status").classList.toggle("error", error);
}

function controls() {
    const readonly = Boolean(state.version);

    byId("workspace").disabled = state.busy || readonly;
    byId("save").disabled = state.busy || readonly;
    byId("publish").disabled = state.busy || readonly;

    byId("new").disabled = state.busy;
    byId("refresh").disabled = state.busy;
    byId("version").disabled = state.busy || !state.detail;

    for (const button of byId("datasets").querySelectorAll("button")) {
        button.disabled = state.busy;
    }

    const version =
        state.version || state.detail?.versions[0]?.version;

    byId("template").hidden =
        !version || !state.detail || state.busy;

    if (version && state.detail) {
        byId("template").href = templateUrl(
            state.detail.dataset.id,
            version
        );
    }
    byId("enter-data").hidden =
        !version || !state.detail || state.busy;

    if (version && state.detail) {
        byId("enter-data").href = entryUrl(
            state.detail.dataset.id,
            version
        );

        byId("enter-data").textContent =
            `Enter data (published v${version})`;
    }
}

function changed() {
    state.dirty = true;

    renderPreview(byId("preview"), definition());
    message("Unsaved draft changes.");
}

function showDefinition(value) {
    byId("name").value = value.name;
    byId("programme").value = value.programmeId;

    renderFields(fields, value.fields, changed);
    renderPreview(byId("preview"), value);
}

function showDetail(detail) {
    state.detail = detail;
    state.version = "";
    state.dirty = false;

    showDefinition(detail.draft);

    byId("version").replaceChildren(
        new Option(
            `Draft · revision ${detail.dataset.revision}`,
            ""
        )
    );

    for (const item of detail.versions) {
        byId("version").add(
            new Option(
                `Published version ${item.version}`,
                String(item.version)
            )
        );
    }

    controls();
}

async function list() {
    const items = await request("datasets");

    byId("datasets").replaceChildren();

    for (const item of items) {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "dataset";

        button.setAttribute(
            "aria-current",
            String(item.id === state.detail?.dataset.id)
        );

        const title = document.createElement("span");
        title.textContent = item.name;

        const status = document.createElement("small");
        status.textContent = item.publishedVersion
            ? `Published v${item.publishedVersion}`
            : "Draft";

        button.append(title, status);

        button.addEventListener("click", () => run(async () => {
            if (!discard()) {
                return;
            }

            showDetail(await request(`datasets/${item.id}`));
            await list();

            message("Dataset loaded.");
        }));

        byId("datasets").append(button);
    }

    if (!items.length) {
        byId("datasets").textContent = "No datasets yet.";
    }
}

function discard() {
    return !state.dirty
        || confirm("Discard your unsaved changes?");
}

async function save() {
    // Disabled controls bypass browser validation.
    byId("workspace").disabled = false;

    const valid = byId("designer").reportValidity();

    byId("workspace").disabled = state.busy;

    if (!valid) {
        throw new Error("Complete the highlighted fields.");
    }

    const body = definition();

    const detail = state.detail
        ? await request(
            `datasets/${state.detail.dataset.id}`,
            "PUT",
            {
                revision: state.detail.dataset.revision,
                definition: body
            }
        )
        : await request("datasets", "POST", body);

    showDetail(detail);
    await list();
}

async function run(action) {
    if (state.busy) {
        return;
    }

    state.busy = true;
    controls();

    try {
        await action();
    } catch (error) {
        message(error.message, true);
    } finally {
        state.busy = false;
        controls();
    }
}

byId("designer").addEventListener("submit", event => {
    event.preventDefault();

    run(async () => {
        await save();
        message("Draft saved.");
    });
});

byId("publish").addEventListener("click", () => run(async () => {
    if (state.dirty || !state.detail) {
        await save();
    }

    const id = state.detail.dataset.id;

    const result = await request(
        `datasets/${id}/publish`,
        "POST",
        {
            revision: state.detail.dataset.revision
        }
    );

    showDetail(await request(`datasets/${id}`));
    await list();

    message(
        `Published version ${result.version.version}. `
        + "Its PostgreSQL table is ready."
    );
}));

byId("add-field").addEventListener("click", () => {
    addField(
        fields,
        {
            id: "",
            label: "",
            type: "STRING",
            required: false,
            key: false
        },
        changed
    );

    changed();
});

for (const id of ["name", "programme"]) {
    byId(id).addEventListener("input", changed);
}

function newDataset() {
    if (!discard()) {
        return;
    }

    state.detail = null;
    state.version = "";
    state.dirty = false;

    showDefinition({
        name: "BIP attendance",
        programmeId: "bip-demo",
        fields: [
            {
                id: "participant_id",
                label: "Participant identifier",
                type: "STRING",
                required: true,
                key: true
            },
            {
                id: "session_date",
                label: "Session date",
                type: "DATE",
                required: true,
                key: true
            },
            {
                id: "present",
                label: "Present",
                type: "BOOLEAN",
                required: true,
                key: false
            }
        ]
    });

    byId("version").replaceChildren(
        new Option("New draft", "")
    );

    controls();

    message(
        "New dataset. Edit its fields and save your draft."
    );
}

byId("new").addEventListener("click", newDataset);

byId("refresh").addEventListener("click", () => run(async () => {
    if (!discard()) {
        return;
    }

    if (state.detail) {
        showDetail(
            await request(`datasets/${state.detail.dataset.id}`)
        );
    }

    await list();
    message("Workspace refreshed.");
}));

byId("version").addEventListener("change", event => {
    const value = event.target.value;

    run(async () => {
        if (!discard()) {
            event.target.value = state.version;
            return;
        }

        if (value) {
            const published = await request(
                `datasets/${state.detail.dataset.id}/versions/${value}`
            );

            showDefinition(published.definition);

            state.version = value;
            state.dirty = false;

            message(
                `Published version ${value}. `
                + "Select Draft to edit the next version."
            );
        } else {
            showDetail(
                await request(`datasets/${state.detail.dataset.id}`)
            );

            message("Draft loaded.");
        }
    });
});

window.addEventListener("beforeunload", event => {
    if (state.dirty) {
        event.preventDefault();
        event.returnValue = "";
    }
});

run(async () => {
    const session = await initialiseSession();

    byId("organisation").textContent = session.organisationName;
    byId("administration").hidden = !session.administrator;
    byId("username").textContent = session.username;

    byId("logout").action = appUrl("logout");
    byId("logout-token").name = "_csrf";
    byId("logout-token").value = session.csrfToken;

    await list();
    newDataset();

    message("Choose a dataset or create a new form.");
});