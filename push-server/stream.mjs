const warningURL = "wss://api.p2pquake.net/v2/ws";
const firstRetryMs = 2_000;

export function startWarningStream(receive, makeSocket = url => new WebSocket(url)) {
    let connected = false;
    let stopped = false;
    let socket;
    let retry;
    let connectionTimeout;
    let retryMs = firstRetryMs;

    function reconnect() {
        if (stopped) return;
        retry = setTimeout(connect, retryMs);
        retryMs = Math.min(retryMs * 2, 30_000);
    }

    function connect() {
        let connection;
        try {
            connection = makeSocket(warningURL);
        } catch {
            reconnect();
            return;
        }
        socket = connection;
        connectionTimeout = setTimeout(() => connection.close(), 10_000);
        connection.addEventListener("open", () => {
            if (stopped || socket !== connection) return;
            clearTimeout(connectionTimeout);
            connected = true;
            retryMs = firstRetryMs;
            console.info("P2P earthquake warning stream connected.");
        });
        connection.addEventListener("message", event => {
            if (!stopped && socket === connection) receive(event.data);
        });
        connection.addEventListener("error", () => connection.close());
        connection.addEventListener("close", () => {
            if (socket !== connection) return;
            clearTimeout(connectionTimeout);
            socket = undefined;
            if (connected) console.warn("P2P earthquake warning stream disconnected.");
            connected = false;
            reconnect();
        });
    }

    connect();
    return {
        get connected() { return connected; },
        close() {
            stopped = true;
            clearTimeout(retry);
            clearTimeout(connectionTimeout);
            socket?.close();
        },
    };
}
