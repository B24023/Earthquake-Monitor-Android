import asyncio
import logging
import re
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from pathlib import Path
from time import monotonic

import httpx
from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, RedirectResponse, Response
from fastapi.staticfiles import StaticFiles


ROOT = Path(__file__).resolve().parent
JMA_FEED = "https://www.jma.go.jp/bosai/quake/data/"
JMA_TSUNAMI_FEED = "https://www.jma.go.jp/bosai/tsunami/data/"
JMA_NEWS_HOST = "https://www.data.jma.go.jp"
NEWS_PATHS = {
    "latest.xml": "/developer/xml/feed/eqvol.xml",
    "history.xml": "/developer/xml/feed/eqvol_l.xml",
    "forecasts.html": "/eew/data/nc/fc_hist/index.html",
}
NEWS_REPORT = re.compile(r"[0-9]{14}_[0-9]+_(?:VXSE5[123]|VXSE6[12]|VYSE5[012])_[A-Za-z0-9]+\.xml")
NEWS_MAX_BYTES = 2 * 1024 * 1024
TSUNAMI_REPORT = re.compile(r"[0-9]{14}_[0-9]{14}_VTSE41_[0-9]+\.json")
ADVISORY_FOLLOWUP = re.compile(r"[0-9]{14}_[0-9]{14}_VYSE51_[0-9]+\.json")
HOKKAIDO_FILE = re.compile(r"[0-9]{14}_[0-9]{14}_VYSE60_[0-9]+\.json")
HOKKAIDO_ADVISORY = "北海道・三陸沖後発地震注意情報"
NANKAI_ADVISORY = "南海トラフ地震臨時情報"
NANKAI_FOLLOWUP = "南海トラフ地震関連解説情報"
NANKAI_STATUSES = ("調査中", "巨大地震注意", "巨大地震警戒", "調査終了")
LIST_REFRESH_SECONDS = 20
EVENT_LIMIT = 24
INTENSITIES = ("1", "2", "3", "4", "5-", "5+", "6-", "6+", "7")
REPORT_TITLES = {"震度速報", "震源・震度情報", "震源・震度に関する情報", "各地の震度に関する情報"}
EVENT_ID = re.compile(r"[0-9]{14}")
REPORT_NAME = re.compile(r"[0-9]{14}_[0-9]{14}_[A-Za-z0-9]+_[0-9]+\.json")
COORDINATE = re.compile(r"([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)([+-]\d+)?/")
logger = logging.getLogger(__name__)


def epicenter(value):
    match = COORDINATE.fullmatch(value or "")
    if match is None:
        return None, None
    lat, lon, depth = match.groups()
    return {"lat": float(lat), "lon": float(lon)}, -int(depth) / 1000 if depth else None


def catalog_entries(rows):
    if not isinstance(rows, list):
        raise ValueError("Expected an earthquake catalog")
    entries = {}
    for row in sorted(rows, key=lambda item: item.get("rdt", ""), reverse=True):
        event_id = row.get("eid")
        if row.get("ttl") not in REPORT_TITLES or not EVENT_ID.fullmatch(event_id or ""):
            continue
        if event_id in entries:
            continue
        if row.get("ift") == "取消":
            entries[event_id] = None
            continue
        name = row.get("json")
        if not REPORT_NAME.fullmatch(name or "") or row.get("maxi") not in INTENSITIES:
            continue
        point, depth = epicenter(row.get("cod"))
        entries[event_id] = {
            "id": event_id, "name": row.get("anm") or "震源情報の発表待ち",
            "occurredAt": row.get("at") or None, "reportedAt": row["rdt"],
            "magnitude": row.get("mag") or None, "depth": depth, "epicenter": point,
            "maximum": row["maxi"], "kind": row["ttl"], "revision": name,
        }
    events = [entry for entry in entries.values() if entry is not None]
    return sorted(events, key=lambda entry: entry["occurredAt"] or entry["reportedAt"], reverse=True)[:EVENT_LIMIT]


def advisory_entries(rows):
    reports = []
    for row in rows:
        title = row.get("ttl") or ""
        if row.get("ift") not in ("発表", "訂正", "取消") or not (
            title == HOKKAIDO_ADVISORY or title.startswith((NANKAI_ADVISORY, NANKAI_FOLLOWUP))
        ):
            continue
        try:
            issued = datetime.fromisoformat(row.get("rdt"))
        except (TypeError, ValueError):
            continue
        if issued.tzinfo is not None:
            reports.append((issued, row.get("ctt") or "", row))
    reports.sort(key=lambda entry: entry[:2], reverse=True)

    results = {}
    for issued, _, row in reports:
        title = row["ttl"]
        if title == HOKKAIDO_ADVISORY:
            kind, name, status = "hokkaido", HOKKAIDO_ADVISORY, "発表あり"
        elif title.startswith(NANKAI_ADVISORY):
            kind, name = "nankai", NANKAI_ADVISORY
            normalized = title.replace("（", "(").replace("）", ")")
            status = next((item for item in NANKAI_STATUSES if normalized == f"{name}({item})"), "発表あり")
        else:
            continue
        if kind in results:
            continue
        if row["ift"] == "取消":
            status = "取消"
        advisory = {"kind": kind, "title": name, "status": status, "reportedAt": row["rdt"]}
        if kind == "hokkaido":
            first = next((entry for _, _, entry in reports
                          if entry.get("ttl") == HOKKAIDO_ADVISORY and entry.get("ift") == "発表"
                          and entry.get("eid") == row.get("eid")), row)
            advisory["issuedAt"] = first["rdt"]
            if status != "取消" and HOKKAIDO_FILE.fullmatch(row.get("json") or ""):
                advisory["followupRevision"] = row["json"]
        if status in ("巨大地震注意", "巨大地震警戒"):
            for followup_time, _, followup in reports:
                if followup_time <= issued:
                    break
                if followup["ttl"].startswith(NANKAI_FOLLOWUP) and ADVISORY_FOLLOWUP.fullmatch(followup.get("json") or ""):
                    if followup["ift"] != "取消":
                        advisory.update(followupRevision=followup["json"], followupAt=followup["rdt"])
                    break
        results[kind] = advisory
    return list(results.values())


def followup_headline(report):
    head = report["Head"]
    if (report["Control"]["Status"] != "通常" or not (head["Title"].startswith(NANKAI_FOLLOWUP)
            or head["Title"] == HOKKAIDO_ADVISORY)
            or head["InfoType"] == "取消"):
        raise ValueError("Unexpected advisory bulletin")
    headline = head["Headline"]["Text"]
    if not isinstance(headline, str):
        raise ValueError("Invalid advisory headline")
    return {"headline": headline}


def observations(report, event_id):
    head = report["Head"]
    if head["EventID"] != event_id or head.get("InfoType") == "取消":
        raise ValueError("The report does not match the selected earthquake")
    observation = report["Body"]["Intensity"]["Observation"]
    stations = {}
    areas = []
    for prefecture in observation.get("Pref", []):
        for area in prefecture.get("Area", []):
            areas.append({"name": area["Name"], "intensity": area.get("MaxInt")})
            for city in area.get("City", []):
                for station in city.get("IntensityStation", []):
                    point = station.get("latlon") or {}
                    lat, lon = point.get("lat"), point.get("lon")
                    if not (isinstance(lat, (int, float)) and isinstance(lon, (int, float))
                            and -90 <= lat <= 90 and -180 <= lon <= 180):
                        lat, lon = None, None
                    code = station["Code"]
                    intensity = station.get("Int")
                    stations[code] = {
                        "id": code, "name": station["Name"], "intensity": intensity if intensity in INTENSITIES else None,
                        "lat": lat, "lon": lon,
                    }
    return {"stations": list(stations.values()), "areas": areas}


class QuakeFeed:
    def __init__(self, client):
        self.client = client
        self.catalog_lock = asyncio.Lock()
        self.detail_lock = asyncio.Lock()
        self.events = []
        self.advisories = []
        self.details = {}
        self.checked_at = None
        self.next_check = 0
        self.stale = True

    async def read(self, filename):
        response = await self.client.get(filename)
        response.raise_for_status()
        return response.json()

    async def catalog(self):
        async with self.catalog_lock:
            started_at = monotonic()
            if started_at >= self.next_check:
                try:
                    rows = await self.read("list.json")
                    events = catalog_entries(rows)
                    advisories = advisory_entries(rows)
                    revisions = {event["revision"] for event in events}
                    revisions.update(entry["followupRevision"] for entry in advisories if "followupRevision" in entry)
                    self.events = events
                    self.advisories = advisories
                    self.details = {key: value for key, value in self.details.items() if key in revisions}
                    self.checked_at = datetime.now(timezone.utc).isoformat()
                    self.stale = False
                except (httpx.HTTPError, AttributeError, KeyError, TypeError, ValueError) as error:
                    logger.warning("JMA earthquake catalog unavailable: %s", error)
                    self.stale = True
                self.next_check = started_at + LIST_REFRESH_SECONDS
            if self.checked_at is None:
                raise HTTPException(503, "気象庁の地震情報を取得できません。")
            return {
                "events": self.events,
                "advisories": self.advisories,
                "checkedAt": self.checked_at,
                "stale": self.stale,
                "refreshAfterMs": max(0, int((self.next_check - monotonic()) * 1000)),
            }

    async def detail(self, event):
        revision = event["revision"]
        async with self.detail_lock:
            if revision not in self.details:
                try:
                    self.details[revision] = observations(await self.read(revision), event["id"])
                except (httpx.HTTPError, AttributeError, KeyError, TypeError, ValueError) as error:
                    logger.warning("JMA earthquake report unavailable: %s", error)
                    raise HTTPException(502, "この地震の観測情報を取得できません。") from error
            return self.details[revision]

    async def advisory_followup(self, revision):
        async with self.detail_lock:
            if not any(item.get("followupRevision") == revision for item in self.advisories):
                raise HTTPException(404)
            if revision in self.details:
                return self.details[revision]
            try:
                result = followup_headline(await self.read(revision))
            except (httpx.HTTPError, AttributeError, KeyError, TypeError, ValueError) as error:
                logger.warning("JMA advisory follow-up unavailable: %s", error)
                raise HTTPException(502, "気象庁の続報を取得できません。") from error
            if any(item.get("followupRevision") == revision for item in self.advisories):
                self.details[revision] = result
            return result

    async def tsunami(self, filename):
        try:
            response = await self.client.get(JMA_TSUNAMI_FEED + filename, headers={"Cache-Control": "no-cache"})
            response.raise_for_status()
            return response.json()
        except (httpx.HTTPError, ValueError) as error:
            logger.warning("JMA tsunami report unavailable: %s", error)
            raise HTTPException(502, "気象庁の津波情報を取得できません。") from error


@asynccontextmanager
async def lifespan(app: FastAPI):
    async with httpx.AsyncClient(base_url=JMA_FEED, timeout=7.0) as client:
        app.state.feed = QuakeFeed(client)
        yield


app = FastAPI(title="地震観測モニタ", version="0.6.0", lifespan=lifespan)
app.mount("/assets", StaticFiles(directory=ROOT / "assets"), name="assets")


@app.get("/", response_class=FileResponse)
async def monitor():
    return FileResponse(ROOT / "index.html", media_type="text/html")


@app.get("/earthquake", include_in_schema=False)
async def earthquake():
    return RedirectResponse("/")


@app.get("/api/earthquakes")
async def earthquakes(request: Request):
    return await request.app.state.feed.catalog()


@app.get("/api/earthquakes/{event_id}")
async def earthquake_observations(event_id: str, request: Request):
    feed = request.app.state.feed
    if not EVENT_ID.fullmatch(event_id):
        raise HTTPException(404)
    catalog = await feed.catalog()
    event = next((entry for entry in catalog["events"] if entry["id"] == event_id), None)
    if event is None:
        raise HTTPException(404)
    return {"event": event, **await feed.detail(event)}

@app.get("/api/advisory-followup/{revision}")
async def get_advisory_followup(revision: str, request: Request):
    if not (ADVISORY_FOLLOWUP.fullmatch(revision) or HOKKAIDO_FILE.fullmatch(revision)):
        raise HTTPException(404)
    feed = request.app.state.feed
    await feed.catalog()
    return await feed.advisory_followup(revision)


@app.get("/api/tsunami/{filename}")
async def get_tsunami(filename: str, request: Request):
    if request.url.query or (filename not in ("list.json", "clearweb.json") and not TSUNAMI_REPORT.fullmatch(filename)):
        raise HTTPException(404)
    return await request.app.state.feed.tsunami(filename)

@app.get("/api/earthquake-news/{filename}", response_class=Response)
async def earthquake_news(filename: str, request: Request):
    path = NEWS_PATHS.get(filename)
    if request.url.query or (path is None and not NEWS_REPORT.fullmatch(filename)):
        raise HTTPException(404)
    path = path or "/developer/xml/data/" + filename
    try:
        async with request.app.state.feed.client.stream("GET", JMA_NEWS_HOST + path) as upstream:
            if upstream.status_code == 404:
                raise HTTPException(404)
            upstream.raise_for_status()
            data = bytearray()
            async for chunk in upstream.aiter_bytes():
                if len(data) + len(chunk) > NEWS_MAX_BYTES:
                    raise HTTPException(502, "気象庁の公開データが大きすぎます。")
                data.extend(chunk)
    except httpx.HTTPError as error:
        logger.warning("JMA earthquake news unavailable: %s", error)
        raise HTTPException(502, "気象庁の公開データを取得できません。") from error
    return Response(bytes(data), media_type="text/plain", headers={"Cache-Control": "no-store"})

HAZARD_FILES = {
    "warnings": "warning/data/r8/map.json",
    "areas": "common/const/area.json",
    "volcano": "volcano/data/warning.json",
}


@app.get("/api/hazards/{name}", response_class=Response)
async def hazard(name: str, request: Request):
    if request.url.query or name not in HAZARD_FILES:
        raise HTTPException(404)
    url = "https://www.jma.go.jp/bosai/" + HAZARD_FILES[name]
    try:
        async with request.app.state.feed.client.stream("GET", url) as upstream:
            upstream.raise_for_status()
            data = bytearray()
            async for chunk in upstream.aiter_bytes():
                if len(data) + len(chunk) > 12 * 1024 * 1024:
                    raise HTTPException(502, "気象庁の公開データが大きすぎます。")
                data.extend(chunk)
    except httpx.HTTPError as error:
        raise HTTPException(502, "気象庁の発表を取得できません。") from error
    return Response(bytes(data), media_type="application/json", headers={"Cache-Control": "no-store"})


@app.get("/api/weather", response_class=Response)
async def weather(request: Request):
    if request.url.query:
        raise HTTPException(404)
    try:
        upstream = await request.app.state.feed.client.get("https://217.142.233.105/api/weather")
        upstream.raise_for_status()
        return Response(upstream.content, media_type="application/json", headers={"Cache-Control": "no-store"})
    except httpx.HTTPError as error:
        raise HTTPException(502, "気象・水害情報を取得できません。") from error
