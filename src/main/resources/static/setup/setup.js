/** Installs the first organisation and administrator when no account exists. */
const root = new URL("../", import.meta.url);
const byId = id => document.getElementById(id);

let state;
let busy = false;

function message(text, error = false) {
    byId("status").textContent = text;
    byId("status").classList.toggle("error", error);
}

async function initialise() {
    try {
        const response = await fetch(
            new URL("api/installation", root),
            { credentials: "same-origin" }
        );

        if (!response.ok) {
            throw new Error("Cannot read installation state.");
        }

        state = await response.json();

        if (state.configured) {
            location.replace(new URL("login", root));
            return;
        }

        byId("workspace").disabled = false;

        message(
            "No accounts exist yet. Complete the first installation."
        );
    } catch (error) {
        message(error.message, true);
    }
}

byId("installation").addEventListener("submit", async event => {
    event.preventDefault();

    if (busy || !state) {
        return;
    }

    if (byId("password").value !== byId("confirmation").value) {
        message("The passwords do not match.", true);
        return;
    }

    const body = {
        organisationId: byId("organisation-id").value || null,
        organisationName: byId("organisation-name").value,
        username: byId("username").value,
        password: byId("password").value
    };

    busy = true;
    byId("workspace").disabled = true;

    try {
        const response = await fetch(
            new URL("api/installation/setup", root),
            {
                method: "POST",
                credentials: "same-origin",
                headers: {
                    "Content-Type": "application/json",
                    [state.csrfHeader]: state.csrfToken
                },
                body: JSON.stringify(body)
            }
        );

        const result = await response.json().catch(() => ({}));

        if (!response.ok) {
            throw new Error(result.detail || "Installation failed.");
        }

        byId("password").value = "";
        byId("confirmation").value = "";

        location.replace(new URL("login", root));
    } catch (error) {
        message(error.message, true);
    } finally {
        busy = false;
        byId("workspace").disabled = false;
    }
});

initialise();