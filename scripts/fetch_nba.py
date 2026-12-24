#!/usr/bin/env python3
"""Fetch NBA schedule, 2026-27 completed season history, team stats, box scores, and play-by-play.

Outputs:
  - schedule.json (up to 10 prioritized LIVE/PRE games for the resizable widget)
  - season_results.json (lightweight index of all FINAL games in the 2026-27 season, newest first)
  - history/YYYY-MM.json (monthly chunks of completed games for lightweight inspection)
  - games/<eventId>.json (full match detail: teamStats, boxScore, playByPlay)

Features:
  - Incremental caching: skips re-fetching games/<eventId>.json that are already FINAL with boxScore.
  - Safe fallback: never overwrites valid JSON caches with empty data on transient errors/429s.
  - Pure Python 3 standard library (concurrent via ThreadPoolExecutor).
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from typing import Any

ROOT_DIR = Path(__file__).resolve().parent.parent
SCHEDULE_PATH = ROOT_DIR / "schedule.json"
SEASON_RESULTS_PATH = ROOT_DIR / "season_results.json"
HISTORY_DIR = ROOT_DIR / "history"
GAMES_DIR = ROOT_DIR / "games"

WIB = timezone(timedelta(hours=7))
SCOREBOARD_URL = "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/scoreboard?dates={date}"
SUMMARY_URL = "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/summary?event={event_id}"

USER_AGENT = "NBA-Widget-Feed/1.1 (+https://github.com/pambayunbusiness-oss/nba-widget-apk)"
DEFAULT_FAVORITES = ["OKC", "BOS"]
SEASON_LABEL = "2026-27"
SEASON_START_STR = os.getenv("SEASON_START", "2026-10-20")
MAX_WIDGET_GAMES = int(os.getenv("MAX_WIDGET_GAMES", "10"))
MAX_DETAIL_GAMES = int(os.getenv("MAX_DETAIL_GAMES", "15"))
MAX_PLAYS = int(os.getenv("MAX_PLAYS", "80"))
WORKERS = int(os.getenv("FETCH_WORKERS", "8"))

MONTHS_ID = {
    1: "Jan", 2: "Feb", 3: "Mar", 4: "Apr", 5: "Mei", 6: "Jun",
    7: "Jul", 8: "Agu", 9: "Sep", 10: "Okt", 11: "Nov", 12: "Des",
}


def get_favorites() -> list[str]:
    raw = os.getenv("FAVORITE_TEAMS", ",".join(DEFAULT_FAVORITES))
    favs = [t.strip().upper() for t in raw.split(",") if t.strip()]
    return favs or list(DEFAULT_FAVORITES)


def fetch_json(url: str, retries: int = 3, timeout: int = 15) -> dict[str, Any] | None:
    """Fetch JSON with retry and backoff on transient errors / HTTP 429."""
    for attempt in range(1, retries + 1):
        req = urllib.request.Request(
            url,
            headers={
                "User-Agent": USER_AGENT,
                "Accept": "application/json",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                if resp.status == 200:
                    return json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            if exc.code == 429 or 500 <= exc.code < 600:
                time.sleep(min(2 ** attempt, 8))
                continue
            print(f"[WARN] HTTP {exc.code} for {url}", file=sys.stderr)
            return None
        except Exception as exc:  # noqa: BLE001
            if attempt == retries:
                print(f"[WARN] Request failed for {url}: {exc}", file=sys.stderr)
            time.sleep(min(1.5 ** attempt, 6))
    return None


def load_json_safe(path: Path) -> dict[str, Any] | None:
    if not path.exists():
        return None
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(data, dict) and data:
            return data
    except Exception as exc:  # noqa: BLE001
        print(f"[WARN] Failed reading cache {path}: {exc}", file=sys.stderr)
    return None


def write_json(path: Path, payload: dict[str, Any], compact: bool = False) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    if compact:
        text = json.dumps(payload, separators=(",", ":"), ensure_ascii=False) + "\n"
    else:
        text = json.dumps(payload, indent=2, ensure_ascii=False) + "\n"
    path.write_text(text, encoding="utf-8")


def parse_iso(iso_str: str | None) -> datetime | None:
    if not iso_str:
        return None
    try:
        return datetime.fromisoformat(iso_str.replace("Z", "+00:00")).astimezone(WIB)
    except ValueError:
        return None


def format_tipoff_wib(dt: datetime | None) -> tuple[str, str, str]:
    if dt is None:
        return "TBD WIB", "TBD", ""
    mon = MONTHS_ID.get(dt.month, dt.strftime("%b"))
    time_part = f"{dt.strftime('%H:%M')} WIB"
    full = f"{dt.day} {mon} {time_part}"
    date_part = dt.strftime("%Y-%m-%d")
    return full, time_part, date_part


def normalize_status(state: str | None) -> str:
    s = (state or "").lower()
    if s == "in":
        return "LIVE"
    if s == "post":
        return "FINAL"
    return "PRE"


def extract_record(competitor: dict[str, Any]) -> str:
    records = competitor.get("records") or []
    for rec in records:
        if rec.get("type") == "total" and rec.get("summary"):
            return str(rec["summary"])
    if records and records[0].get("summary"):
        return str(records[0]["summary"])
    return ""


def parse_competitor(competitor: dict[str, Any]) -> dict[str, Any]:
    team = competitor.get("team") or {}
    code = str(team.get("abbreviation") or "").upper()
    logos = team.get("logos") or []
    logo_url = str(team.get("logo") or "")
    if not logo_url and logos:
        logo_url = str(logos[0].get("href") or "")
    return {
        "code": code,
        "name": str(team.get("displayName") or code),
        "shortName": str(team.get("shortDisplayName") or team.get("name") or code),
        "logo": logo_url,
        "score": str(competitor.get("score") or "0"),
        "record": extract_record(competitor),
    }


def parse_event(event: dict[str, Any], favorites: list[str]) -> dict[str, Any] | None:
    # Include regular season (2), play-in (5), and playoffs (3); skip preseason (1)
    season_type = (event.get("season") or {}).get("type")
    if season_type == 1:
        return None

    competitions = event.get("competitions") or []
    if not competitions:
        return None
    comp = competitions[0]
    competitors = comp.get("competitors") or []
    if len(competitors) < 2:
        return None

    away_raw = next((c for c in competitors if c.get("homeAway") == "away"), competitors[0])
    home_raw = next((c for c in competitors if c.get("homeAway") == "home"), competitors[-1])
    away = parse_competitor(away_raw)
    home = parse_competitor(home_raw)

    status_obj = comp.get("status") or event.get("status") or {}
    status_type = status_obj.get("type") or {}
    status = normalize_status(status_type.get("state"))
    period = int(status_obj.get("period") or 0)
    clock = str(status_obj.get("displayClock") or "")

    tip_dt = parse_iso(comp.get("date") or event.get("date"))
    tipoff_wib, tipoff_time_wib, tipoff_date_wib = format_tipoff_wib(tip_dt)

    if status == "LIVE":
        short_detail = str(status_type.get("shortDetail") or f"Q{period} {clock}").strip()
        status_text = short_detail if short_detail else f"LIVE Q{period}"
    elif status == "FINAL":
        detail = str(status_type.get("shortDetail") or "Final").strip()
        status_text = detail if detail else "Final"
    else:
        status_text = tipoff_wib

    fav_set = set(favorites)
    fav_teams = [code for code in (away["code"], home["code"]) if code in fav_set]

    venue_obj = comp.get("venue") or {}
    venue_name = str(venue_obj.get("fullName") or "")

    event_id = str(event.get("id") or "").strip()
    if not event_id:
        return None

    return {
        "eventId": event_id,
        "away": away,
        "home": home,
        "status": status,
        "statusText": status_text,
        "tipoffIso": str(comp.get("date") or event.get("date") or ""),
        "tipoffEpoch": int(tip_dt.timestamp()) if tip_dt else 0,
        "tipoffWib": tipoff_wib,
        "tipoffTimeWib": tipoff_time_wib,
        "tipoffDateWib": tipoff_date_wib,
        "clock": clock,
        "period": period,
        "venue": venue_name,
        "isFavorite": len(fav_teams) > 0,
        "favoriteTeams": fav_teams,
        "detailFile": f"games/{event_id}.json",
    }


def sort_key_for_widget(game: dict[str, Any], now_epoch: int) -> tuple[Any, ...]:
    """Prioritize LIVE games, then upcoming favorites/soonest games, then recent finals."""
    status = game.get("status", "PRE")
    is_fav = bool(game.get("isFavorite"))
    epoch = int(game.get("tipoffEpoch") or 0)

    if status == "LIVE":
        return (0, 0 if is_fav else 1, epoch)
    if status == "PRE":
        hours_away = (epoch - now_epoch) / 3600.0 if epoch else 9999.0
        in_window = 0 if hours_away <= 48 else 1
        return (1, in_window, 0 if is_fav else 1, epoch)
    return (2, 0 if is_fav else 1, -epoch)


def pct_display(value: str | None) -> str:
    if value is None or value == "":
        return "-"
    s = str(value).strip()
    return s if s.endswith("%") else f"{s}%"


def parse_team_stats(boxscore: dict[str, Any], away_code: str, home_code: str) -> dict[str, dict[str, str]]:
    default_stats = {
        "rebounds": "-",
        "assists": "-",
        "steals": "-",
        "blocks": "-",
        "turnovers": "-",
        "fgPct": "-",
        "threePct": "-",
        "ftPct": "-",
        "fgMadeAtt": "-",
        "threeMadeAtt": "-",
        "ftMadeAtt": "-",
    }
    result = {"away": dict(default_stats), "home": dict(default_stats)}
    for team_entry in boxscore.get("teams") or []:
        side = str(team_entry.get("homeAway") or "").lower()
        abbr = str((team_entry.get("team") or {}).get("abbreviation") or "").upper()
        if side not in ("away", "home"):
            if abbr == away_code:
                side = "away"
            elif abbr == home_code:
                side = "home"
            else:
                continue

        stats_map: dict[str, str] = {}
        for stat in team_entry.get("statistics") or []:
            name = str(stat.get("name") or "")
            if name:
                stats_map[name] = str(stat.get("displayValue") or "-")

        result[side] = {
            "rebounds": stats_map.get("totalRebounds", stats_map.get("rebounds", "-")),
            "assists": stats_map.get("assists", "-"),
            "steals": stats_map.get("steals", "-"),
            "blocks": stats_map.get("blocks", "-"),
            "turnovers": stats_map.get("totalTurnovers", stats_map.get("turnovers", "-")),
            "fgPct": pct_display(stats_map.get("fieldGoalPct")),
            "threePct": pct_display(stats_map.get("threePointFieldGoalPct")),
            "ftPct": pct_display(stats_map.get("freeThrowPct")),
            "fgMadeAtt": stats_map.get("fieldGoalsMade-fieldGoalsAttempted", "-"),
            "threeMadeAtt": stats_map.get("threePointFieldGoalsMade-threePointFieldGoalsAttempted", "-"),
            "ftMadeAtt": stats_map.get("freeThrowsMade-freeThrowsAttempted", "-"),
        }
    return result


def parse_box_score(boxscore: dict[str, Any], away_code: str, home_code: str) -> dict[str, list[dict[str, Any]]]:
    result: dict[str, list[dict[str, Any]]] = {"away": [], "home": []}
    for team_entry in boxscore.get("players") or []:
        abbr = str((team_entry.get("team") or {}).get("abbreviation") or "").upper()
        if abbr == away_code:
            side = "away"
        elif abbr == home_code:
            side = "home"
        else:
            continue

        stat_groups = team_entry.get("statistics") or []
        if not stat_groups:
            continue
        group = stat_groups[0]
        labels = [str(l).upper() for l in (group.get("labels") or [])]
        idx = {label: i for i, label in enumerate(labels)}

        def val(stats_list: list[str], key: str, default: str = "-") -> str:
            pos = idx.get(key)
            if pos is not None and pos < len(stats_list):
                return str(stats_list[pos])
            return default

        players_out: list[dict[str, Any]] = []
        for row in group.get("athletes") or []:
            athlete = row.get("athlete") or {}
            stats_list = [str(s) for s in (row.get("stats") or [])]
            dnp = bool(row.get("didNotPlay"))
            if dnp and not stats_list:
                players_out.append({
                    "name": str(athlete.get("shortName") or athlete.get("displayName") or "-"),
                    "position": str((athlete.get("position") or {}).get("abbreviation") or ""),
                    "starter": bool(row.get("starter")),
                    "dnp": True,
                    "min": "DNP",
                    "pts": "-",
                    "reb": "-",
                    "ast": "-",
                    "stl": "-",
                    "blk": "-",
                    "fg": "-",
                    "threePt": "-",
                    "ft": "-",
                })
                continue

            players_out.append({
                "name": str(athlete.get("shortName") or athlete.get("displayName") or "-"),
                "position": str((athlete.get("position") or {}).get("abbreviation") or ""),
                "starter": bool(row.get("starter")),
                "dnp": dnp,
                "min": val(stats_list, "MIN", "0"),
                "pts": val(stats_list, "PTS", "0"),
                "reb": val(stats_list, "REB", "0"),
                "ast": val(stats_list, "AST", "0"),
                "stl": val(stats_list, "STL", "0"),
                "blk": val(stats_list, "BLK", "0"),
                "fg": val(stats_list, "FG", "0-0"),
                "threePt": val(stats_list, "3PT", "0-0"),
                "ft": val(stats_list, "FT", "0-0"),
            })
        result[side] = players_out
    return result


def parse_play_by_play(summary: dict[str, Any]) -> list[dict[str, Any]]:
    raw_plays = summary.get("plays") or []
    plays_out: list[dict[str, Any]] = []
    for p in reversed(raw_plays):
        text = str(p.get("text") or "").strip()
        if not text:
            continue
        period_obj = p.get("period") or {}
        period_num = int(period_obj.get("number") or 0)
        period_label = (
            f"Q{period_num}" if 1 <= period_num <= 4
            else (f"OT{period_num - 4}" if period_num > 4 else str(period_obj.get("displayValue") or ""))
        )
        clock_val = str((p.get("clock") or {}).get("displayValue") or "")
        team_obj = p.get("team") or {}
        seq_raw = p.get("sequenceNumber")
        try:
            seq = int(seq_raw) if seq_raw is not None else 0
        except ValueError:
            seq = 0
        plays_out.append({
            "sequence": seq,
            "period": period_num,
            "periodLabel": period_label,
            "clock": clock_val,
            "text": text,
            "awayScore": int(p.get("awayScore") or 0),
            "homeScore": int(p.get("homeScore") or 0),
            "scoringPlay": bool(p.get("scoringPlay")),
            "team": str(team_obj.get("abbreviation") or "").upper(),
        })
        if len(plays_out) >= MAX_PLAYS:
            break
    return plays_out


def build_game_detail(base_game: dict[str, Any], summary: dict[str, Any], updated_at: str) -> dict[str, Any]:
    away = dict(base_game["away"])
    home = dict(base_game["home"])
    boxscore = summary.get("boxscore") or {}

    header = summary.get("header") or {}
    h_comps = header.get("competitions") or []
    status = base_game["status"]
    status_text = base_game["statusText"]
    if h_comps:
        hc = h_comps[0]
        h_status = (hc.get("status") or {}).get("type") or {}
        if h_status.get("state"):
            status = normalize_status(h_status.get("state"))
        if status in ("LIVE", "FINAL") and h_status.get("shortDetail"):
            status_text = str(h_status["shortDetail"])
        for c in hc.get("competitors") or []:
            if c.get("homeAway") == "away" and c.get("score") is not None:
                away["score"] = str(c["score"])
            elif c.get("homeAway") == "home" and c.get("score") is not None:
                home["score"] = str(c["score"])

    return {
        "eventId": base_game["eventId"],
        "updatedAt": updated_at,
        "timezone": "Asia/Jakarta",
        "status": status,
        "statusText": status_text,
        "tipoffWib": base_game["tipoffWib"],
        "tipoffIso": base_game["tipoffIso"],
        "venue": base_game["venue"],
        "isFavorite": base_game["isFavorite"],
        "favoriteTeams": base_game["favoriteTeams"],
        "away": away,
        "home": home,
        "teamStats": parse_team_stats(boxscore, away["code"], home["code"]),
        "boxScore": parse_box_score(boxscore, away["code"], home["code"]),
        "playByPlay": parse_play_by_play(summary),
    }


def detail_has_boxscore(detail: dict[str, Any] | None) -> bool:
    if not detail:
        return False
    box = detail.get("boxScore") or {}
    return bool(box.get("away") or box.get("home"))


def is_cached_final_complete(event_id: str) -> tuple[bool, bool]:
    """Returns (exists_and_final, has_box_score)."""
    path = GAMES_DIR / f"{event_id}.json"
    cached = load_json_safe(path)
    if not cached:
        return False, False
    if str(cached.get("status") or "").upper() != "FINAL":
        return False, False
    return True, detail_has_boxscore(cached)


def build_season_entry(game: dict[str, Any], has_box_score: bool) -> dict[str, Any]:
    return {
        "eventId": game["eventId"],
        "dateWib": game.get("tipoffDateWib", ""),
        "timeWib": game.get("tipoffTimeWib", ""),
        "tipoffWib": game.get("tipoffWib", ""),
        "tipoffEpoch": int(game.get("tipoffEpoch") or 0),
        "away": {
            "code": game["away"]["code"],
            "name": game["away"]["name"],
            "shortName": game["away"]["shortName"],
            "logo": game["away"]["logo"],
            "score": game["away"]["score"],
        },
        "home": {
            "code": game["home"]["code"],
            "name": game["home"]["name"],
            "shortName": game["home"]["shortName"],
            "logo": game["home"]["logo"],
            "score": game["home"]["score"],
        },
        "status": "FINAL",
        "statusText": game.get("statusText", "Final"),
        "venue": game.get("venue", ""),
        "hasBoxScore": bool(has_box_score),
        "detailFile": f"games/{game['eventId']}.json",
    }


def fetch_and_save_detail(game: dict[str, Any], updated_at: str) -> tuple[str, bool, dict[str, Any]]:
    eid = game["eventId"]
    detail_path = GAMES_DIR / f"{eid}.json"
    summary = fetch_json(SUMMARY_URL.format(event_id=eid))
    if summary:
        detail = build_game_detail(game, summary, updated_at)
        write_json(detail_path, detail, compact=True)
        return eid, detail_has_boxscore(detail), detail

    cached = load_json_safe(detail_path)
    if cached:
        return eid, detail_has_boxscore(cached), cached

    fallback = build_game_detail(game, {}, updated_at)
    write_json(detail_path, fallback, compact=True)
    return eid, False, fallback


def load_existing_season_map() -> dict[str, dict[str, Any]]:
    existing = load_json_safe(SEASON_RESULTS_PATH)
    result: dict[str, dict[str, Any]] = {}
    if not existing:
        return result
    for g in existing.get("games") or []:
        eid = str(g.get("eventId") or "").strip()
        if eid:
            result[eid] = g
    return result


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Fetch NBA schedule & 2026-27 season results")
    parser.add_argument(
        "--backfill",
        action="store_true",
        help="Scan all dates from SEASON_START (2026-10-20) to today WIB to backfill FINAL games",
    )
    parser.add_argument(
        "--max-backfill-details",
        type=int,
        default=int(os.getenv("MAX_BACKFILL_DETAILS", "80")),
        help="Maximum number of missing FINAL game details to fetch in a single non-full run (0 = unlimited)",
    )
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    now_wib = datetime.now(WIB)
    updated_at = now_wib.isoformat(timespec="seconds")
    now_epoch = int(now_wib.timestamp())
    favorites = get_favorites()
    GAMES_DIR.mkdir(parents=True, exist_ok=True)
    HISTORY_DIR.mkdir(parents=True, exist_ok=True)

    # 1. Load existing season history so incremental runs stay super fast
    season_map = load_existing_season_map()
    do_backfill = args.backfill or os.getenv("BACKFILL_SEASON", "0") == "1" or len(season_map) == 0

    # Active scoreboard window: yesterday (late US games still live in WIB morning), today, +1, +2, +3 days
    active_dates = {(now_wib + timedelta(days=offset)).date() for offset in (-1, 0, 1, 2, 3)}
    if do_backfill:
        start_date = date.fromisoformat(SEASON_START_STR)
        end_date = now_wib.date()
        cur = start_date
        scan_dates = set(active_dates)
        while cur <= end_date:
            scan_dates.add(cur)
            cur += timedelta(days=1)
        print(f"[INFO] Full/backfill scan: {len(scan_dates)} dates ({start_date} -> {end_date} + upcoming)")
    else:
        # Normal 30-min cron: also look back 3 days to catch any late-finalized games safely
        scan_dates = active_dates | {(now_wib - timedelta(days=d)).date() for d in (2, 3)}
        print(f"[INFO] Incremental scan: {len(scan_dates)} dates (WIB {updated_at})")

    events_by_id: dict[str, dict[str, Any]] = {}
    fetch_ok = 0
    sorted_dates = sorted(scan_dates)

    def fetch_day(d: date) -> tuple[date, dict[str, Any] | None]:
        return d, fetch_json(SCOREBOARD_URL.format(date=d.strftime("%Y%m%d")))

    with ThreadPoolExecutor(max_workers=WORKERS) as pool:
        futures = [pool.submit(fetch_day, d) for d in sorted_dates]
        for fut in as_completed(futures):
            _, data = fut.result()
            if not data:
                continue
            fetch_ok += 1
            for raw_event in data.get("events") or []:
                parsed = parse_event(raw_event, favorites)
                if parsed:
                    events_by_id[parsed["eventId"]] = parsed

    if not events_by_id:
        print("[WARN] No events fetched from ESPN; preserving cached JSON files", file=sys.stderr)
        return 0 if SCHEDULE_PATH.exists() else 1

    # 2. Build upcoming/LIVE schedule.json (up to MAX_WIDGET_GAMES = 10 for resizable widget)
    live_or_pre = [g for g in events_by_id.values() if g["status"] in ("LIVE", "PRE")]
    pool_games = live_or_pre if live_or_pre else list(events_by_id.values())
    sorted_pool = sorted(pool_games, key=lambda g: sort_key_for_widget(g, now_epoch))
    widget_games = sorted_pool[:MAX_WIDGET_GAMES]

    # Fetch live/upcoming details for top widget games
    detail_targets: dict[str, dict[str, Any]] = {}
    for g in sorted_pool[:MAX_DETAIL_GAMES]:
        detail_targets[g["eventId"]] = g

    if detail_targets:
        with ThreadPoolExecutor(max_workers=WORKERS) as pool:
            futs = [pool.submit(fetch_and_save_detail, g, updated_at) for g in detail_targets.values()]
            for fut in as_completed(futs):
                eid, _, detail = fut.result()
                if eid in events_by_id:
                    events_by_id[eid]["status"] = detail["status"]
                    events_by_id[eid]["statusText"] = detail["statusText"]
                    events_by_id[eid]["away"]["score"] = detail["away"]["score"]
                    events_by_id[eid]["home"]["score"] = detail["home"]["score"]

    # 3. Collect FINAL games for season_results.json and fetch missing boxScore details incrementally
    final_events = [g for g in events_by_id.values() if g["status"] == "FINAL"]
    missing_final_details: list[dict[str, Any]] = []

    for g in final_events:
        eid = g["eventId"]
        is_final_cached, has_box = is_cached_final_complete(eid)
        if is_final_cached and has_box:
            season_map[eid] = build_season_entry(g, True)
        else:
            missing_final_details.append(g)

    max_fetch = 0 if do_backfill else args.max_backfill_details
    if max_fetch > 0 and len(missing_final_details) > max_fetch:
        missing_final_details.sort(key=lambda g: -int(g.get("tipoffEpoch") or 0))
        to_fetch = missing_final_details[:max_fetch]
        remaining = missing_final_details[max_fetch:]
        for g in remaining:
            if g["eventId"] not in season_map:
                season_map[g["eventId"]] = build_season_entry(g, False)
    else:
        to_fetch = missing_final_details

    if to_fetch:
        print(f"[INFO] Fetching full detail/boxScore for {len(to_fetch)} FINAL games...")
        fetched_count = 0
        with ThreadPoolExecutor(max_workers=WORKERS) as pool:
            futs = [pool.submit(fetch_and_save_detail, g, updated_at) for g in to_fetch]
            for fut in as_completed(futs):
                eid, has_box, detail = fut.result()
                base = events_by_id[eid]
                base["away"]["score"] = detail["away"]["score"]
                base["home"]["score"] = detail["home"]["score"]
                base["statusText"] = detail["statusText"]
                season_map[eid] = build_season_entry(base, has_box)
                fetched_count += 1
        print(f"[OK] Fetched {fetched_count} FINAL game details.")

    # 4. Write schedule.json
    clean_widget_games = [{k: v for k, v in g.items() if k != "tipoffEpoch"} for g in widget_games]
    write_json(SCHEDULE_PATH, {
        "updatedAt": updated_at,
        "timezone": "Asia/Jakarta",
        "favorites": favorites,
        "stale": False,
        "source": "espn-public-api",
        "games": clean_widget_games,
        "allGameIds": [g["eventId"] for g in clean_widget_games],
    })

    # 5. Write season_results.json (newest first) and monthly chunks history/YYYY-MM.json
    all_final = sorted(
        season_map.values(),
        key=lambda g: (-int(g.get("tipoffEpoch") or 0), g.get("eventId", "")),
    )
    by_month: dict[str, list[dict[str, Any]]] = {}
    for entry in all_final:
        month_key = str(entry.get("dateWib") or "")[:7]
        if len(month_key) == 7:
            by_month.setdefault(month_key, []).append(entry)

    months_sorted = sorted(by_month.keys(), reverse=True)
    write_json(
        SEASON_RESULTS_PATH,
        {
            "season": SEASON_LABEL,
            "seasonStart": SEASON_START_STR,
            "updatedAt": updated_at,
            "timezone": "Asia/Jakarta",
            "totalGames": len(all_final),
            "months": months_sorted,
            "games": all_final,
        },
        compact=True,
    )

    for m_key, m_games in by_month.items():
        write_json(
            HISTORY_DIR / f"{m_key}.json",
            {
                "season": SEASON_LABEL,
                "month": m_key,
                "updatedAt": updated_at,
                "timezone": "Asia/Jakarta",
                "totalGames": len(m_games),
                "games": m_games,
            },
            compact=True,
        )

    print(
        f"[OK] Saved {len(clean_widget_games)} widget games, "
        f"{len(all_final)} FINAL season games across {len(months_sorted)} months "
        f"(scoreboards ok={fetch_ok}/{len(sorted_dates)})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
