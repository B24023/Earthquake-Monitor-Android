import { readFile, writeFile, rename, mkdir } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { parseWarning, parseObservation, warningNotification, observationNotification } from "./warning.mjs";
import { startWarningStream } from "./stream.mjs";
import tsunami from "./tsunami-bulletins.cjs";

const quakes = "monitor_android_quakes_v1";
const updates = "monitor_android_updates_v1";
const regionTopic = "monitor_android_tsunami_v1_";
const hour = 3_600_000;

export function createWorker(send, regions, { now = Date.now, read = readJSON, tsunamiKeys = {}, save = async () => {} } = {}) {
    const events = new Map();
    let pending = Promise.resolve();
    let snapshot;
    let release = "";
    let firstSeen = 0;
    let lastUpdate = 0;

    function frame(message) {
        const report = parseWarning(message, now());
        const observation = report ? null : parseObservation(message, now());
        if (!report && !observation) return pending;
        pending = pending.then(async () => {
            for (const [key, item] of events) {
                if (item.expires <= now()) events.delete(key);
            }
            const occurred = observation?.occurred.milliseconds;
            const related = observation && [...events].find(([, event]) => event.occurred === occurred
                && (!event.name || !observation.name || event.name === observation.name));
            const id = report ? "warning:" + report.eventId : related?.[0] || "observation:" + observation.id;
            const previous = events.get(id);
            const revision = report ? report.serial : observation.scale;
            if (previous?.revision >= revision || (report?.cancelled && !previous)) return;
            const notification = report ? warningNotification(report, !previous)
                : observationNotification(observation, observation.id, !previous);
            const expires = notification.expiration * 1_000;
            if (expires <= now()) return;
            const { title, body } = notification.payload.aps.alert;
            const utf8 = Buffer.from(body);
            const summary = utf8.length > 1400 ? utf8.subarray(0, 1396).toString("utf8").replace(/\uFFFD$/, "") + "…" : body;
            await send(quakes, { kind: notification.payload.kind, title, body: summary, key: id, expires: String(expires) }, expires - now(), true);
            events.set(id, { revision, expires, occurred, name: observation?.name });
        }).catch(error => console.warn("Quake delivery failed:", error.code || error.name));
        return pending;
    }

    async function checkTsunami() {
        snapshot = await tsunami.refresh(snapshot, file => read("https://www.jma.go.jp/bosai/tsunami/data/" + file));
        const next = { ...tsunamiKeys };
        for (const code of regions) {
            const alert = tsunami.forRegion(snapshot, code);
            if (!alert) {
                delete next[code];
                continue;
            }
            if (next[code] === alert.key) continue;
            const action = alert.level === "advisory" ? "海から離れて！" : "すぐに避難！";
            try {
                await send(regionTopic + code, {
                    kind: "tsunami", title: tsunami.labels.get(alert.level) + " · " + action, body: alert.name,
                    key: "tsunami:" + code, region: code, expires: String(now() + 60_000),
                }, 60_000, true);
                next[code] = alert.key;
            } catch (error) {
                console.warn("Tsunami delivery failed:", error.code || error.name);
            }
        }
        if (JSON.stringify(next) !== JSON.stringify(tsunamiKeys)) {
            await save(next);
            tsunamiKeys = next;
        }
    }

    async function checkUpdate() {
        let current;
        try {
            current = await read("https://api.github.com/repos/B24023/Earthquake-Monitor-Android/releases/latest");
        } catch (error) {
            release = "";
            throw error;
        }
        const tag = current.tag_name;
        if (current.draft || current.prerelease || typeof tag !== "string" || !/^v\d{1,9}\.\d{1,9}\.\d{1,9}$/.test(tag)
            || !current.assets?.some(item => item.name === "earthquake-monitor.apk")) {
            release = "";
            return;
        }
        if (tag !== release) {
            release = tag;
            firstSeen = now();
            lastUpdate = 0;
            return;
        }
        if (now() - firstSeen < hour || (lastUpdate && now() - lastUpdate < hour)) return;
        await send(updates, { kind: "update", tag }, hour, false);
        lastUpdate = now();
    }

    return { frame, checkTsunami, checkUpdate };
}

async function readJSON(url) {
    const response = await fetch(url, { redirect: "error", signal: AbortSignal.timeout(10_000), cache: "no-store" });
    if (!response.ok) throw new Error("Provider HTTP " + response.status);
    return response.json();
}

async function main() {
    if (process.env.PUSH_DELIVERY !== "enabled") {
        console.info("Android push delivery disabled.");
        return;
    }
    const { applicationDefault, initializeApp } = await import("firebase-admin/app");
    const { getMessaging } = await import("firebase-admin/messaging");
    if (!process.env.FIREBASE_PROJECT_ID || !process.env.GOOGLE_APPLICATION_CREDENTIALS) {
        throw new Error("Set FIREBASE_PROJECT_ID and GOOGLE_APPLICATION_CREDENTIALS.");
    }
    const messaging = getMessaging(initializeApp({ projectId: process.env.FIREBASE_PROJECT_ID, credential: applicationDefault() }));
    const send = (topic, data, ttl, urgent) => messaging.send({
        topic, data, android: { restrictedPackageName: "jp.earthquakemonitor.app", ttl, priority: urgent ? "high" : "normal" },
    });
    const regionFile = new URL("../assets/tsunami-regions.json", import.meta.url);
    const regions = JSON.parse(await readFile(regionFile, "utf8")).map(region => region.code);
    const file = resolve(process.env.PUSH_STATE_FILE || "./data/android-tsunami.json");
    await mkdir(dirname(file), { recursive: true, mode: 0o700 });
    let keys = {};
    try {
        keys = JSON.parse(await readFile(file, "utf8"));
    } catch (error) {
        if (error.code !== "ENOENT") throw error;
    }
    const worker = createWorker(send, regions, { tsunamiKeys: keys, save: async value => {
        await writeFile(file + ".tmp", JSON.stringify(value), { mode: 0o600 });
        await rename(file + ".tmp", file);
    } });
    const stream = startWarningStream(worker.frame);
    function schedule(check, interval) {
        let busy = false;
        async function cycle() {
            if (busy) return;
            busy = true;
            try { await check(); }
            catch (error) { console.warn("Provider check failed:", error.code || error.message); }
            finally { busy = false; }
        }
        void cycle();
        return setInterval(cycle, interval);
    }
    const timers = [schedule(worker.checkTsunami, 25_000), schedule(worker.checkUpdate, 10 * 60_000)];
    for (const signal of ["SIGTERM", "SIGINT"]) process.once(signal, () => {
        stream.close();
        timers.forEach(clearInterval);
    });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    main().catch(error => { console.error(error.message); process.exitCode = 1; });
}
