/** Calls the collection API using the signed-in session and its CSRF token. */
const root = new URL("../", import.meta.url);
const api = new URL("api/collection/", root);

let session;

export async function initialiseSession() {
    session = await request("session");
    return session;
}

export function appUrl(path) {
    return new URL(path, root).href;
}

export function templateUrl(id, version) {
    return new URL(
        `datasets/${id}/versions/${version}/template.csv`,
        api
    ).href;
}

export function entryUrl(id, version) {
    const url = new URL("collection/entry.html", root);

    url.search = new URLSearchParams({
        dataset: id,
        version: String(version)
    });

    return url.href;
}

export function csvUrl(id, version) {
    const url = new URL("collection/csv.html", root);

    url.search = new URLSearchParams({
        dataset: id,
        version: String(version)
    });

    return url.href;
}

export async function upload(path, file) {
    const body = new FormData();
    body.set("file", file, file.name);

    const headers = {
        Accept: "application/json"
    };

    if (session) {
        headers[session.csrfHeader] = session.csrfToken;
    }

    return readResponse(await fetch(new URL(path, api), {
        method: "POST",
        headers,
        body,
        credentials: "same-origin"
    }));
}

export async function request(path, method = "GET", body) {
    const headers = {
        Accept: "application/json"
    };

    if (body !== undefined) {
        headers["Content-Type"] = "application/json";
    }

    if (session && method !== "GET") {
        headers[session.csrfHeader] = session.csrfToken;
    }

    const response = await fetch(new URL(path, api), {
        method,
        headers,
        credentials: "same-origin",
        body: body === undefined ? undefined : JSON.stringify(body)
    });

    return readResponse(response);
}

async function readResponse(response) {
    if (response.status === 401) {
        location.assign(appUrl("login"));
        throw new Error("Please sign in again.");
    }

    const result = await response.json().catch(() => ({}));

    if (!response.ok) {
        const error = new Error(
            result.detail || `Request failed (${response.status}).`
        );

        error.issues = result.issues || [];
        error.report = result.report;
        error.status = response.status;

        throw error;
    }

    return result;
}