/** Previews a CSV and submits the same File object for an atomic import. */
import {
    initialiseSession,
    request,
    upload,
    appUrl,
    entryUrl,
    templateUrl
} from "./api.js";

const byId = id => document.getElementById(id);
const parameters = new URL(location.href).searchParams;

const dataset = parameters.get("dataset");
const version = parameters.get("version");

const endpoint =
    `datasets/${dataset}/versions/${version}/csv`;

let ready = false;
let busy = false;
let checkedFile = null;
let valid = false;

function message(text, error = false) {
    byId("status").textContent = text;
    byId("status").classList.toggle("error", error);
}

function controls() {
    byId("file").disabled = busy || !ready;
    byId("preview").disabled = busy || !ready;
    byId("confirm").disabled = busy || !valid;

    byId("logout").querySelector("button").disabled = busy;
}

function showReport(report) {
    valid = report.valid;

    byId("report").hidden = false;

    byId("summary").textContent =
        `${report.rowCount} data row(s) read. `
        + (
            report.valid
                ? "The file is ready to import."
                : "Correct the issues and preview the file again."
        );

    byId("issues").replaceChildren();

    for (const issue of report.issues) {
        const row = byId("issues").insertRow();

        for (const value of [
            issue.row || "File",
            issue.field || "—",
            issue.message
        ]) {
            row.insertCell().textContent = value;
        }
    }

    if (!report.issues.length) {
        const cell = byId("issues").insertRow().insertCell();
        cell.colSpan = 3;
        cell.textContent = "No issues found.";
    }

    byId("columns").replaceChildren();

    const header = byId("columns").insertRow();

    for (const column of report.columns) {
        const th = document.createElement("th");
        th.textContent = column;
        header.append(th);
    }

    byId("sample").replaceChildren();

    for (const record of report.sample) {
        const row = byId("sample").insertRow();

        for (const column of report.columns) {
            row.insertCell().textContent = record[column] ?? "";
        }
    }
}

byId("file").addEventListener("change", () => {
    valid = false;
    checkedFile = null;

    byId("report").hidden = true;

    message("Preview this file before confirming the import.");
    controls();
});

async function run(action) {
    if (busy) {
        return;
    }

    busy = true;
    controls();

    try {
        await action();
    } catch (error) {
        if (error.report) {
            showReport(error.report);
        }

        message(error.message, true);
    } finally {
        busy = false;
        controls();
    }
}

byId("upload-form").addEventListener("submit", event => {
    event.preventDefault();

    const file = byId("file").files[0];

    if (!file || !ready) {
        return;
    }

    run(async () => {
        valid = false;
        checkedFile = null;

        if (file.size === 0 || file.size > 4 * 1024 * 1024) {
            throw new Error(
                "Choose a nonempty CSV file no larger than 4 MiB."
            );
        }

        const report = await upload(
            `${endpoint}/preview`,
            file
        );

        checkedFile = file;

        showReport(report);

        message(
            report.valid
                ? "Preview complete. No database changes were made. "
                + "Confirm to import."
                : "No database changes were made. "
                + "Correct the reported issues.",
            !report.valid
        );
    });
});

byId("confirm").addEventListener("click", () => {
    if (!ready
        || !valid
        || !checkedFile
        || byId("file").files[0] !== checkedFile) {
        return;
    }

    run(async () => {
        const result = await upload(
            `${endpoint}/import`,
            checkedFile
        );

        valid = false;

        byId("summary").textContent =
            `${result.importedRows} data row(s) imported successfully.`;

        message(
            `Imported ${result.importedRows} record(s) `
            + `as ${result.submittedBy} on `
            + `${new Date(result.submittedAt).toLocaleString()}.`
        );
    });
});

run(async () => {
    const session = await initialiseSession();

    byId("organisation").textContent = session.organisationName;
    byId("username").textContent = session.username;

    byId("logout").action = appUrl("logout");
    byId("logout-token").name = "_csrf";
    byId("logout-token").value = session.csrfToken;

    const validDataset =
        /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
            .test(dataset || "");

    const validVersion =
        /^[1-9][0-9]{0,9}$/.test(version || "")
        && Number(version) <= 2147483647;

    if (!validDataset || !validVersion) {
        throw new Error(
            "Open CSV import from a published entry form."
        );
    }

    const published = await request(
        `datasets/${dataset}/versions/${version}`
    );

    byId("title").textContent =
        `Import CSV · ${published.definition.name}`;

    byId("context").textContent =
        `Published version ${published.version.version}`
        + ` · Programme ${published.definition.programmeId}`;

    byId("back").href = entryUrl(dataset, version);
    byId("template").href = templateUrl(dataset, version);
    byId("template").hidden = false;

    ready = true;

    message("Choose a CSV file to preview.");
});