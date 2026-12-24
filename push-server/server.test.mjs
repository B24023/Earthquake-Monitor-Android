import assert from "node:assert/strict";
import { test } from "node:test";
import { createWorker } from "./server.mjs";

const id = "20261224142000";
const issue = "2026/12/24 14:20:00";
const initial = Date.parse("2026-12-24T14:20:10+09:00");

test("警報と取消を配信対象にし、訓練と重複を除外する", async () => {
    const calls = [];
    const worker = createWorker(async (...args) => calls.push(args), [], { now: () => initial });
    const frame = (serial, cancelled, training = false) => JSON.stringify({
        code: 556, cancelled, training, issue: { eventId: id, serial, time: issue }, areas: [],
    });
    await worker.frame(frame(1, false, true));
    await worker.frame(frame(2, false));
    await worker.frame(frame(2, false));
    await worker.frame(frame(3, true));
    assert.equal(calls.length, 2);
    assert.match(calls[1][1].title, /取消/);
});

test("観測最大震度5弱以上の発表を選ぶ", async () => {
    const calls = [];
    const worker = createWorker(async (...args) => calls.push(args), [], { now: () => initial });
    await worker.frame(JSON.stringify({ code: 551, id: "test-id", issue: { time: issue, type: "ScalePrompt" },
        earthquake: { time: issue, maxScale: 40 } }));
    await worker.frame(JSON.stringify({ code: 551, id: "test-id2", issue: { time: issue, type: "DetailScale" },
        earthquake: { time: issue, maxScale: 45, hypocenter: { name: "試験用の震源" } } }));
    assert.equal(calls.length, 1);
    assert.match(calls[0][1].title, /5弱/);
});

test("更新版が1時間続く場合だけ配信候補にする", async () => {
    let now = initial;
    const calls = [];
    const read = async () => ({ tag_name: "v1.7.1", assets: [{ name: "earthquake-monitor.apk" }] });
    const worker = createWorker(async (...args) => calls.push(args), [], { now: () => now, read });
    await worker.checkUpdate();
    now += 3_599_999;
    await worker.checkUpdate();
    assert.equal(calls.length, 0);
    now++;
    await worker.checkUpdate();
    await worker.checkUpdate();
    assert.equal(calls.length, 1);
});

test("津波の対象予報区だけを選び、送信済みを記録する", async () => {
    const file = "20261224052000_20261224142000_VTSE41_0.json";
    const issued = "2026-12-24T14:20:00+09:00";
    const calls = [];
    const receipts = [];
    const read = async url => {
        if (url.endsWith("clearweb.json")) return { w: "2026-12-24T13:00:00" };
        if (url.endsWith("list.json")) return [{ eid: id, ift: "発表", rdt: issued, json: file }];
        return { Control: { Status: "通常" }, Head: { EventID: id, InfoType: "発表", ReportDateTime: issued },
            Body: { Tsunami: { Forecast: { Item: [{ Area: { Code: "510", Name: "大阪府" }, Category: { Kind: { Code: "51" } } }] } } } };
    };
    const worker = createWorker(async (...args) => calls.push(args), ["510", "520"],
        { read, now: () => initial, save: async value => receipts.push(value) });
    await worker.checkTsunami();
    await worker.checkTsunami();
    assert.equal(calls.length, 1);
    assert.match(calls[0][0], /_510$/);
    assert.equal(receipts.length, 1);
});
