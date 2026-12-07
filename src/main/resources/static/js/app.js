const panel = document.querySelector("dialog.detail");
if (panel && typeof panel.showModal === "function") {
    panel.close();
    panel.showModal();
    panel.addEventListener("cancel", event => {
        event.preventDefault();
        panel.querySelector(".close").click();
    });
}

for (const row of document.querySelectorAll("tbody tr")) {
    row.addEventListener("click", event => {
        if (!event.target.closest("a") && !window.getSelection().toString()) row.querySelector("a").click();
    });
}

document.querySelector("#upload")?.addEventListener("submit", event => {
    const button = event.currentTarget.querySelector("button");
    button.disabled = true;
    button.textContent = "Идёт сверка…";
});
window.addEventListener("pageshow", () => {
    const button = document.querySelector("#upload button:disabled");
    if (button) {
        button.disabled = false;
        button.textContent = "Сверить платежи →";
    }
});
