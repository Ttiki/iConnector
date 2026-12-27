/** Submits records against a published form and retains input after errors. */
import {
    initialiseSession,
    request,
    appUrl,
    csvUrl
} from "./api.js";

import { renderFormFields } from "./form-fields.js";

const byId = id => document.getElementById(id);
const parameters = new URL(location.href).searchParams;

const dataset = parameters.get("dataset");
const version = parameters.get("version");

let fields;
let busy = false;
let dirty = false;
let saved = false;

function message(text, error = false) {
    byId("status").textContent = text;
    byId("status").classList.toggle("error", error);
}

function controls() {
    byId("record-fields").disabled = busy || !fields;
    byId("save-record").disabled = busy || !fields || saved;
    byId("new-record").disabled = busy || !fields;
    byId("logout").querySelector("button").disabled = busy;
}

function changed() {
    dirty = true;
    saved = false;
    controls();
}

byId("record-fields").addEventListener("input", changed);
byId("record-fields").addEventListener("change", changed);

byId("entry-form").addEventListener("submit", async event => {
    event.preventDefault();

    if (busy
        || saved
        || !fields
        || !byId("entry-form").reportValidity()) {
        return;
    }

    const values = fields.values();

    busy = true;
    fields.clearErrors();
    controls();

    try {
        const result = await request(
            `datasets/${dataset}/versions/${version}/records`,
            "POST",
            { values }
        );

        dirty = false;
        saved = true;

        message(
            `Record saved by ${result.submittedBy} on `
            + `${new Date(result.submittedAt).toLocaleString()}. `
            + "Select New record to enter another."
        );
    } catch (error) {
        fields.showIssues(error.issues || []);
        message(error.message, true);
    } finally {
        busy = false;
        controls();
    }
});

byId("new-record").addEventListener("click", () => {
    if (busy || !fields) {
        return;
    }

    if (dirty && !confirm("Clear this unsaved record?")) {
        return;
    }

    byId("entry-form").reset();
    fields.clearErrors();

    dirty = false;
    saved = false;

    controls();
    message("Ready for a new record.");

    byId("record-fields").querySelector("input, select")?.focus();
});

window.addEventListener("beforeunload", event => {
    if (dirty) {
        event.preventDefault();
        event.returnValue = "";
    }
});

async function initialise() {
    try {
        const session = await initialiseSession();

        byId("organisation").textContent = session.organisationName;
        byId("username").textContent = session.username;

        byId("logout").action = appUrl("logout");
        byId("logout-token").name = "_csrf";
        byId("logout-token").value = session.csrfToken;

        byId("open-csv").href = csvUrl(dataset, version);
        byId("open-csv").hidden = false;

        const validDataset =
            /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
                .test(dataset || "");

        const validVersion =
            /^[1-9][0-9]{0,9}$/.test(version || "")
            && Number(version) <= 2147483647;

        if (!validDataset || !validVersion) {
            throw new Error(
                "Open a published form using Enter data in the form designer."
            );
        }

        const published = await request(
            `datasets/${dataset}/versions/${version}`
        );

        byId("title").textContent = published.definition.name;

        byId("context").textContent =
            `Published version ${published.version.version}`
            + ` · Programme ${published.definition.programmeId}`;

        fields = renderFormFields(
            byId("record-fields"),
            published.definition
        );

        controls();
        message("Complete the form, then save the record.");
    } catch (error) {
        message(error.message, true);
    }
}

initialise();