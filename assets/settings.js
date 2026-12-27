// Private channel to the bundled page. Standalone browser previews keep preferences locally.
const monitorSettings = (() => {
    const native = location.hostname === "appassets.androidplatform.net";
    let sequence = 0;
    let connect;
    const pending = new Map();
    const ready = new Promise(resolve => { connect = resolve; });
    if (native) window.addEventListener("message", event => {
        if (event.data !== "monitor-settings" || event.ports.length !== 1) return;
        const port = event.ports[0];
        port.onmessage = reply => {
            const [id, result] = JSON.parse(reply.data);
            const finish = pending.get(id);
            if (finish) finish(result);
        };
        connect(port);
    });

    return (key, defaults) => ({
        async postMessage(values) {
            if (!native) {
                const name = "quake-monitor." + key;
                if (values !== null) localStorage.setItem(name, JSON.stringify(values));
                return JSON.parse(localStorage.getItem(name) ?? "null") ?? defaults;
            }
            return new Promise((resolve, reject) => {
                const id = ++sequence;
                const timer = setTimeout(() => finish(null), 10000);
                function finish(result) {
                    clearTimeout(timer);
                    pending.delete(id);
                    if (Array.isArray(result)) resolve(result);
                    else reject(new Error("Setting unavailable"));
                }
                pending.set(id, finish);
                ready.then(port => {
                    if (pending.has(id)) port.postMessage(JSON.stringify([id, key, values]));
                }).catch(() => finish(null));
            });
        },
    });
})();
