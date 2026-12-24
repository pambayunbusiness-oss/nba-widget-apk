#!/usr/bin/env python3
"""Fetch NBA schedule, team stats, box scores, and play-by-play from ESPN public APIs.

Outputs:
  - schedule.json (max 3 prioritized games for the homescreen widget)
  - games/<eventId>.json (full match detail for active and nearest games)

Uses safe fallback to existing cached JSON files if ESPN requests fail or are rate-limited.
Pure Python 3 standard library (no extra pip dependencies required).
"""

from __future__ import annotations

import json
import os
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

ROOT_DIR = Path(__file__).resolve().parent.parent
SCHEDULE_PATH = ROOT_DIR / "schedule.json"
GAMES_DIR = ROOT_DIR / "games"

WIB = timezone(timedelta(hours=7))
SCOREBOARD_URL = "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/scoreboard?dates={date}"
SUMMARY_URL = "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/summary?event={event_id}"

USER_AGENT = "NBA-Widget-Feed/1.0 (+https://github.com/pambayunbusiness-oss/nba-widget-apk)"
DEFAULT_FAVORITES = ["OKC", "BOS"]
MAX_WIDGET_GAMES = int(os.getenv("MAX_WIDGET_GAMES", "3"))
MAX_DETAIL_GAMES = int(os.getenv("MAX_DETAIL_GAMES", "10"))
MAX_PLAYS = int(os.getenv("MAX_PLAYS", "80"))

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
            print(f"[WARN] HTTP {exc.code} for {url} (attempt {attempt}/{retries})", file=sys.stderr)
            if exc.code == 429 or 500 <= exc.code < 600:
                time.sleep(min(2 ** attempt, 8))
                continue
            return None
        except Exception as exc:  # noqa: BLE001
            print(f"[WARN] Request failed for {url} (attempt {attempt}/{retries}): {exc}", file=sys.stderr)
            time.sleep(min(2 ** attempt, 8))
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


def parse_iso(iso_str: str | None) -> datetime | None:
    if not iso_str:
        return None
    try:
        normalized = iso_str.replace("Z", "+00:00")
        return datetime.fromisoformat(normalized).astimezone(WIB)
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
        # Treat games within the next 48 hours as active window; boost favorites inside window
        hours_away = (epoch - now_epoch) / 3600.0 if epoch else 9999.0
        in_window = 0 if hours_away <= 48 else 1
        return (1, in_window, 0 if is_fav else 1, epoch)
    # FINAL games come last, most recent first
    return (2, 0 if is_fav else 1, -epoch)


def pct_display(value: str | None) -> str:
    if value is None or value == "":
        return "-"
    s = str(value).strip()
    if s.endswith("%"):
        return s
    return f"{s}%"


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
    teams = boxscore.get("teams") or []
    for team_entry in teams:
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
        period_label = f"Q{period_num}" if 1 <= period_num <= 4 else (f"OT{period_num - 4}" if period_num > 4 else str(period_obj.get("displayValue") or ""))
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

    # Refresh latest scores/status from summary header if available
    header = summary.get("header") or {}
    h_comps = header.get("competitions") or []
    status = base_game["status"]
    status_text = base_game["statusText"]
    if h_comps:
        hc = h_comps[0]
        h_status = (hc.get("status") or {}).get("type") or {}
        if h_status.get("state"):
            status = normalize_status(h_status.get("state"))
        if status == "LIVE" and h_status.get("shortDetail"):
            status_text = str(h_status["shortDetail"])
        elif status == "FINAL" and h_status.get("shortDetail"):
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


def write_json(path: Path, payload: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def main() -> int:
    now_wib = datetime.now(WIB)
    updated_at = now_wib.isoformat(timespec="seconds")
    now_epoch = int(now_wib.timestamp())
    favorites = get_favorites()

    # Fetch today + next 2 days in WIB. Include yesterday in case a late US game is still LIVE this WIB morning.
    date_strings = [(now_wib + timedelta(days=offset)).strftime("%Y%m%d") for offset in (-1, 0, 1, 2)]
    print(f"[INFO] Fetching NBA scoreboards (WIB {updated_at}) for dates: {date_strings}")

    events_by_id: dict[str, dict[str, Any]] = {}
    fetch_ok = 0

    for d_str in date_strings:
        data = fetch_json(SCOREBOARD_URL.format(date=d_str))
        if not data:
            continue
        fetch_ok += 1
        for raw_event in data.get("events") or []:
            parsed = parse_event(raw_event, favorites)
            if parsed:
                events_by_id[parsed["eventId"]] = parsed
        time.sleep(0.2)

    existing_schedule = load_json_safe(SCHEDULE_PATH)

    if not events_by_id:
        print("[WARN] No events fetched from ESPN scoreboards; preserving cached schedule.json", file=sys.stderr)
        if existing_schedule:
            return 0
        # Write a minimal safe placeholder only if nothing exists yet
        write_json(SCHEDULE_PATH, {
            "updatedAt": updated_at,
            "timezone": "Asia/Jakarta",
            "favorites": favorites,
            "stale": True,
            "games": [],
            "allGameIds": [],
        })
        return 1

    # Filter out old FINISHED games from yesterday unless there are no LIVE/PRE games
    live_or_pre = [g for g in events_by_id.values() if g["status"] in ("LIVE", "PRE")]
    pool = live_or_pre if live_or_pre else list(events_by_id.values())

    sorted_pool = sorted(pool, key=lambda g: sort_key_for_widget(g, now_epoch))
    widget_games = sorted_pool[:MAX_WIDGET_GAMES]

    # Detail candidates: top widget games + any extra LIVE/favorite games + recent finals as rich examples
    detail_candidates: list[dict[str, Any]] = []
    seen_ids: set[str] = set()
    for g in sorted_pool:
        if len(detail_candidates) >= MAX_DETAIL_GAMES:
            break
        if g["eventId"] not in seen_ids:
            detail_candidates.append(g)
            seen_ids.add(g["eventId"])

    if len(detail_candidates) < MAX_DETAIL_GAMES:
        finals = sorted(
            [g for g in events_by_id.values() if g["status"] == "FINAL"],
            key=lambda g: -int(g.get("tipoffEpoch") or 0),
        )
        for g in finals:
            if len(detail_candidates) >= MAX_DETAIL_GAMES:
                break
            if g["eventId"] not in seen_ids:
                detail_candidates.append(g)
                seen_ids.add(g["eventId"])

    GAMES_DIR.mkdir(parents=True, exist_ok=True)
    saved_ids: list[str] = []

    for g in detail_candidates:
        eid = g["eventId"]
        detail_path = GAMES_DIR / f"{eid}.json"
        summary = fetch_json(SUMMARY_URL.format(event_id=eid))
        if summary:
            detail = build_game_detail(g, summary, updated_at)
            write_json(detail_path, detail)
            # Keep widget scores/status aligned with latest summary if available
            g["status"] = detail["status"]
            g["statusText"] = detail["statusText"]
            g["away"]["score"] = detail["away"]["score"]
            g["home"]["score"] = detail["home"]["score"]
            saved_ids.append(eid)
        else:
            cached = load_json_safe(detail_path)
            if cached:
                print(f"[WARN] Using cached detail for event {eid}", file=sys.stderr)
                saved_ids.append(eid)
            else:
                # Fallback stub built from scoreboard event so app never hits 404
                write_json(detail_path, build_game_detail(g, {}, updated_at))
                saved_ids.append(eid)
        time.sleep(0.15)

    # Remove internal sort key before writing schedule.json
    clean_widget_games = []
    for g in widget_games:
        item = {k: v for k, v in g.items() if k != "tipoffEpoch"}
        clean_widget_games.append(item)

    schedule_payload = {
        "updatedAt": updated_at,
        "timezone": "Asia/Jakarta",
        "favorites": favorites,
        "stale": False,
        "source": "espn-public-api",
        "games": clean_widget_games,
        "allGameIds": saved_ids,
    }
    write_json(SCHEDULE_PATH, schedule_payload)

    # Prune old detail files not in saved_ids (keep max 20 most recent files)
    keep_set = set(saved_ids) | {g["eventId"] for g in widget_games}
    extra_files = sorted(
        [p for p in GAMES_DIR.glob("*.json") if p.stem not in keep_set],
        key=lambda p: p.stat().st_mtime,
        reverse=True,
    )
    for stale_path in extra_files[10:]:
        try:
            stale_path.unlink()
        except OSError:
            pass

    print(f"[OK] Saved {len(clean_widget_games)} widget games and {len(saved_ids)} detail files (fetch_ok={fetch_ok}/4)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
