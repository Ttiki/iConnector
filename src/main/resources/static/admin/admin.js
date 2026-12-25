/** Manages organisations and database-backed accounts. */
import {
    initialiseSession,
    request,
    appUrl
} from "../collection/js/api.js";

const byId = id => document.getElementById(id);

const admin = (path, method, body) =>
    request(appUrl(`api/admin/${path}`), method, body);

let busy = false;

function message(text, error = false) {
    byId("status").textContent = text;
    byId("status").classList.toggle("error", error);
}

function row(container, values) {
    const tr = container.insertRow();

    for (const value of values) {
        tr.insertCell().textContent = value;
    }
}

async function refresh() {
    const [organisations, accounts] = await Promise.all([
        admin("organisations"),
        admin("accounts")
    ]);

    const selected = byId("account-organisation").value;

    byId("organisations").replaceChildren();
    byId("account-organisation").replaceChildren();

    for (const organisation of organisations) {
        row(byId("organisations"), [
            organisation.name,
            organisation.administrative
                ? "Administrative organisation"
                : "Member organisation"
        ]);

        byId("account-organisation").add(
            new Option(organisation.name, organisation.id)
        );
    }

    if (organisations.some(item => item.id === selected)) {
        byId("account-organisation").value = selected;
    }

    byId("accounts").replaceChildren();

    for (const account of accounts) {
        row(byId("accounts"), [
            account.username,
            account.organisationName,
            account.administrator
                ? "Administrator"
                : "Form designer"
        ]);
    }
}

async function run(action) {
    if (busy) {
        return;
    }

    busy = true;

    for (const button of document.querySelectorAll("button")) {
        button.disabled = true;
    }

    try {
        await action();
    } catch (error) {
        message(error.message, true);
    } finally {
        busy = false;

        for (const button of document.querySelectorAll("button")) {
            button.disabled = false;
        }
    }
}

byId("organisation-form").addEventListener("submit", event => {
    event.preventDefault();

    run(async () => {
        const organisation = await admin(
            "organisations",
            "POST",
            { name: byId("organisation-name").value }
        );

        byId("organisation-form").reset();

        await refresh();

        byId("account-organisation").value = organisation.id;

        message(
            "Organisation created. You can now add its accounts."
        );
    });
});

byId("account-form").addEventListener("submit", event => {
    event.preventDefault();

    run(async () => {
        await admin("accounts", "POST", {
            username: byId("account-username").value,
            password: byId("account-password").value,
            organisationId: byId("account-organisation").value,
            administrator: byId("account-administrator").checked
        });

        byId("account-form").reset();

        await refresh();

        message("Account created.");
    });
});

byId("refresh").addEventListener("click", () => run(async () => {
    await refresh();
    message("Dashboard refreshed.");
}));

run(async () => {
    const session = await initialiseSession();

    byId("identity").textContent =
        `${session.username} · ${session.organisationName}`;

    byId("logout").action = appUrl("logout");
    byId("logout-token").name = "_csrf";
    byId("logout-token").value = session.csrfToken;

    await refresh();

    message("Manage your organisations and their accounts.");
});