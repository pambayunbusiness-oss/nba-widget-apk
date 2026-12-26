#!/usr/bin/env python3
"""Fetch NBA full upcoming schedule, Playoffs, 2026-27 completed history, odds, and match details.

Outputs:
  - schedule.json (ALL upcoming/LIVE games sorted ascending by UTC epoch in WIB, plus playoffs array)
  - season_results.json (lightweight index of all FINAL games in the 2026-27 season, newest first)
  - history/YYYY-MM.json (monthly chunks of completed games)
  - games/<eventId>.json (full match detail: teamStats, boxScore, playByPlay, odds)

Features:
  - Reads ESPN leagues[0].calendar to fetch ALL remaining regular-season games without truncation.
  - Checks Play-In (seasontype=5) and Playoffs (seasontype=3) automatically.
  - Extracts odds (provider, spread/handicap, moneyline AWAY/HOME, over/under) from pickcenter/odds.
  - Safe fallback: stores null when odds are unavailable and never wipes valid JSON caches.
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
SCOREBOARD_BASE_URL = "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/scoreboard"
SCOREBOARD_URL = f"{SCOREBOARD_BASE_URL}?dates={{date}}"
SCOREBOARD_TYPE_URL = f"{SCOREBOARD_BASE_URL}?seasontype={{stype}}&limit=200"
SUMMARY_URL = "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/summary?event={event_id}"

USER_AGENT = "NBA-Widget-Feed/2.0 (+https://github.com/pambayunbusiness-oss/nba-widget-apk)"
DEFAULT_FAVORITES: list[str] = []
SEASON_LABEL = "2026-27"
SEASON_START_STR = os.getenv("SEASON_START", "2026-10-20")
MAX_DETAIL_GAMES = int(os.getenv("MAX_DETAIL_GAMES", "20"))
MAX_PLAYS = int(os.getenv("MAX_PLAYS", "80"))
FULL_SCHEDULE_REFRESH_HOURS = float(os.getenv("FULL_SCHEDULE_REFRESH_HOURS", "6"))
WORKERS = int(os.getenv("FETCH_WORKERS", "10"))

MONTHS_ID = {
    1: "Jan", 2: "Feb", 3: "Mar", 4: "Apr", 5: "Mei", 6: "Jun",
    7: "Jul", 8: "Agu", 9: "Sep", 10: "Okt", 11: "Nov", 12: "Des",
}

DAYS_ID = {
    0: "Senin",
    1: "Selasa",
    2: "Rabu",
    3: "Kamis",
    4: "Jumat",
    5: "Sabtu",
    6: "Minggu",
}

SEASON_TYPE_LABELS = {
    2: "Regular Season",
    3: "Playoffs",
    5: "Play-In",
}


def get_favorites() -> list[str]:
    raw = os.getenv("FAVORITE_TEAMS", "").strip()
    if not raw:
        return list(DEFAULT_FAVORITES)
    return [t.strip().upper() for t in raw.split(",") if t.strip()]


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


def format_tipoff_wib(dt: datetime | None) -> tuple[str, str, str, str, str, str]:
    """Return (full, time_with_wib, date_iso, date_short_ddmmyy, day_id, time_hhmm)."""
    if dt is None:
        return "TBD WIB", "TBD", "", "", "", "TBD"
    mon = MONTHS_ID.get(dt.month, dt.strftime("%b"))
    hhmm = dt.strftime("%H:%M")
    time_part = f"{hhmm} WIB"
    full = f"{dt.day} {mon} {time_part}"
    date_iso = dt.strftime("%Y-%m-%d")
    date_short = dt.strftime("%d/%m/%y")
    day_id = DAYS_ID.get(dt.weekday(), dt.strftime("%A"))
    return full, time_part, date_iso, date_short, day_id, hhmm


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


def _clean_odds_token(val: Any) -> str | None:
    if val is None:
        return None
    if isinstance(val, bool):
        return None
    if isinstance(val, (int, float)):
        f = float(val)
        if f.is_integer():
            iv = int(f)
            return f"+{iv}" if iv > 0 else str(iv)
        return f"+{f:g}" if f > 0 else f"{f:g}"
    s = str(val).strip()
    if not s or s.upper() in ("OFF", "N/A", "NONE", "NULL", "-"):
        return None
    return s


def _to_float_safe(val: Any) -> float | None:
    if val is None or isinstance(val, bool):
        return None
    if isinstance(val, (int, float)):
        return float(val)
    s = str(val).strip().lstrip("ouOU+").strip()
    if not s or s.upper() in ("OFF", "PK", "EVEN", "N/A", "NONE", "-"):
        return None
    try:
        return float(s)
    except ValueError:
        return None


def _pick_line_value(node: Any, field: str) -> str | None:
    if not isinstance(node, dict):
        return None
    for bucket in ("close", "current", "open"):
        sub = node.get(bucket)
        if isinstance(sub, dict):
            cleaned = _clean_odds_token(sub.get(field))
            if cleaned is not None:
                return cleaned
    return _clean_odds_token(node.get(field))


def _format_signed_spread(value: float | None) -> str | None:
    if value is None:
        return None
    if value == 0:
        return "PK"
    if value.is_integer():
        iv = int(value)
        return f"+{iv}" if iv > 0 else str(iv)
    return f"+{value:g}" if value > 0 else f"{value:g}"


def _american_to_decimal_str(val: Any) -> str | None:
    """Convert American odds (e.g. -110, +180) to Decimal format (e.g. 1.91, 2.80).

    If already in decimal range (1.01..50.0 without leading sign and < 100), preserves it
    formatted to 2 decimal places. Returns None for missing/invalid values.
    """
    if val is None or isinstance(val, bool):
        return None

    has_sign = False
    if isinstance(val, (int, float)):
        num = float(val)
    else:
        s = str(val).strip()
        if not s or s.upper() in ("OFF", "N/A", "NONE", "NULL", "-", "PK"):
            return None
        if s.upper() in ("EVEN", "EV"):
            return "2.00"
        has_sign = s.startswith(("+", "-"))
        try:
            num = float(s.replace(",", ""))
        except ValueError:
            return None

    if num == 0:
        return None

    # Already decimal odds (e.g. 1.85, 2.40, 1.05): positive, no explicit +/- sign, and < 100
    if not has_sign and 1.0 < num < 100.0:
        dec = num
    elif num > 0:
        # American positive (e.g. +180 -> 2.80, +100 -> 2.00)
        if num < 100.0 and not has_sign:
            dec = num
        else:
            dec = (num / 100.0) + 1.0
    else:
        # American negative (e.g. -110 -> 1.91, -216 -> 1.46)
        dec = (100.0 / abs(num)) + 1.0

    if dec <= 1.0:
        return None
    return f"{dec:.2f}"


def _pick_decimal_odds_value(node: Any, field: str) -> str | None:
    if not isinstance(node, dict):
        return None
    for bucket in ("close", "current", "open"):
        sub = node.get(bucket)
        if isinstance(sub, dict):
            converted = _american_to_decimal_str(sub.get(field))
            if converted is not None:
                return converted
    return _american_to_decimal_str(node.get(field))


def parse_odds_entry(entry: dict[str, Any] | None) -> dict[str, Any] | None:
    if not isinstance(entry, dict) or not entry:
        return None

    provider_obj = entry.get("provider") or {}
    if isinstance(provider_obj, dict):
        provider_name = str(provider_obj.get("displayName") or provider_obj.get("name") or "").strip() or None
    else:
        provider_name = str(provider_obj).strip() or None

    details = str(entry.get("details") or "").strip() or None
    away_team_odds = entry.get("awayTeamOdds") if isinstance(entry.get("awayTeamOdds"), dict) else {}
    home_team_odds = entry.get("homeTeamOdds") if isinstance(entry.get("homeTeamOdds"), dict) else {}
    point_spread = entry.get("pointSpread") if isinstance(entry.get("pointSpread"), dict) else {}
    moneyline_obj = entry.get("moneyline") if isinstance(entry.get("moneyline"), dict) else {}
    total_obj = entry.get("total") if isinstance(entry.get("total"), dict) else {}

    # Spread / handicap (point line stays signed, e.g. -5.5/+5.5; price odds converted to Decimal)
    spread_num = _to_float_safe(entry.get("spread"))
    home_spread_str = _pick_line_value(point_spread.get("home"), "line")
    away_spread_str = _pick_line_value(point_spread.get("away"), "line")
    home_spread_odds = _pick_decimal_odds_value(point_spread.get("home"), "odds") or _american_to_decimal_str(
        home_team_odds.get("spreadOdds")
    )
    away_spread_odds = _pick_decimal_odds_value(point_spread.get("away"), "odds") or _american_to_decimal_str(
        away_team_odds.get("spreadOdds")
    )

    if (away_spread_str is None or home_spread_str is None) and spread_num is not None:
        away_fav = bool(away_team_odds.get("favorite"))
        home_fav = bool(home_team_odds.get("favorite"))
        abs_spread = abs(spread_num)
        if away_fav and not home_fav:
            away_spread_str = away_spread_str or _format_signed_spread(-abs_spread)
            home_spread_str = home_spread_str or _format_signed_spread(abs_spread)
        elif home_fav and not away_fav:
            home_spread_str = home_spread_str or _format_signed_spread(-abs_spread)
            away_spread_str = away_spread_str or _format_signed_spread(abs_spread)
        else:
            # ESPN summary pickcenter spread is typically from home perspective
            home_spread_str = home_spread_str or _format_signed_spread(spread_num)
            away_spread_str = away_spread_str or _format_signed_spread(-spread_num)

    # Moneyline (Decimal format, 2 decimal places)
    ml_away = _american_to_decimal_str(away_team_odds.get("moneyLine")) or _pick_decimal_odds_value(
        moneyline_obj.get("away"), "odds"
    )
    ml_home = _american_to_decimal_str(home_team_odds.get("moneyLine")) or _pick_decimal_odds_value(
        moneyline_obj.get("home"), "odds"
    )
    away_fav_flag = bool(away_team_odds.get("favorite"))
    home_fav_flag = bool(home_team_odds.get("favorite"))

    # Over / Under total (price odds converted to Decimal)
    ou_total = _to_float_safe(entry.get("overUnder"))
    if ou_total is None:
        ou_total = _to_float_safe(_pick_line_value(total_obj.get("over"), "line"))
    over_odds = _american_to_decimal_str(entry.get("overOdds")) or _pick_decimal_odds_value(
        total_obj.get("over"), "odds"
    )
    under_odds = _american_to_decimal_str(entry.get("underOdds")) or _pick_decimal_odds_value(
        total_obj.get("under"), "odds"
    )

    has_any = any(
        x is not None
        for x in (
            details,
            spread_num,
            away_spread_str,
            home_spread_str,
            ml_away,
            ml_home,
            ou_total,
            over_odds,
            under_odds,
        )
    )
    if not has_any:
        return None

    return {
        "provider": provider_name,
        "format": "decimal",
        "details": details,
        "spread": {
            "line": spread_num,
            "away": away_spread_str,
            "home": home_spread_str,
            "awayOdds": away_spread_odds,
            "homeOdds": home_spread_odds,
        },
        "moneyline": {
            "away": ml_away,
            "home": ml_home,
            "awayFavorite": away_fav_flag,
            "homeFavorite": home_fav_flag,
        },
        "overUnder": {
            "total": ou_total,
            "overOdds": over_odds,
            "underOdds": under_odds,
        },
    }


def extract_odds_from_summary(summary: dict[str, Any]) -> dict[str, Any] | None:
    for key in ("pickcenter", "odds"):
        items = summary.get(key) or []
        if isinstance(items, list):
            for entry in items:
                parsed = parse_odds_entry(entry)
                if parsed:
                    return parsed
    return None


def extract_odds_from_competition(comp: dict[str, Any]) -> dict[str, Any] | None:
    items = comp.get("odds") or []
    if isinstance(items, list):
        for entry in items:
            parsed = parse_odds_entry(entry)
            if parsed:
                return parsed
    return None


def extract_series_note(comp: dict[str, Any]) -> str:
    series = comp.get("series") or {}
    if isinstance(series, dict):
        summary = str(series.get("summary") or "").strip()
        if summary:
            return summary
    for note in comp.get("notes") or []:
        headline = str(note.get("headline") or "").strip()
        if headline:
            return headline
    return ""


def parse_event(event: dict[str, Any], favorites: list[str]) -> dict[str, Any] | None:
    # Include regular season (2), playoffs (3), and play-in (5); skip preseason (1)
    season_type_raw = (event.get("season") or {}).get("type")
    try:
        season_type = int(season_type_raw) if season_type_raw is not None else 2
    except (TypeError, ValueError):
        season_type = 2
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

    tip_iso = str(comp.get("date") or event.get("date") or "")
    tip_dt = parse_iso(tip_iso)
    tipoff_wib, tipoff_time_wib, tipoff_date_wib, tipoff_date_short, tipoff_day_wib, tipoff_time_short = format_tipoff_wib(tip_dt)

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

    odds = extract_odds_from_competition(comp)
    series_note = extract_series_note(comp)

    return {
        "eventId": event_id,
        "seasonType": season_type,
        "seasonTypeLabel": SEASON_TYPE_LABELS.get(season_type, "Regular Season"),
        "seriesNote": series_note,
        "away": away,
        "home": home,
        "status": status,
        "statusText": status_text,
        "tipoffIso": tip_iso,
        "tipoffEpoch": int(tip_dt.timestamp()) if tip_dt else 0,
        "tipoffWib": tipoff_wib,
        "tipoffTimeWib": tipoff_time_wib,
        "tipoffTimeShortWib": tipoff_time_short,
        "tipoffDateWib": tipoff_date_wib,
        "tipoffDateShortWib": tipoff_date_short,
        "tipoffDayWib": tipoff_day_wib,
        "clock": clock,
        "period": period,
        "venue": venue_name,
        "isFavorite": len(fav_teams) > 0,
        "favoriteTeams": fav_teams,
        "hasOdds": odds is not None,
        "odds": odds,
        "detailFile": f"games/{event_id}.json",
    }


def sort_key_chronological(game: dict[str, Any]) -> tuple[Any, ...]:
    """LIVE games first, then upcoming PRE games strictly ascending by UTC tipoffEpoch."""
    status = str(game.get("status") or "PRE").upper()
    epoch = int(game.get("tipoffEpoch") or 0)
    rank = 0 if status == "LIVE" else (1 if status == "PRE" else 2)
    return (rank, epoch if epoch > 0 else 9_999_999_999, str(game.get("eventId") or ""))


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
            athlete_id = str(athlete.get("id") or "").strip()
            jersey = str(athlete.get("jersey") or "").strip()
            headshot_obj = athlete.get("headshot")
            headshot_url = ""
            if isinstance(headshot_obj, dict):
                headshot_url = str(headshot_obj.get("href") or "").strip()
            elif isinstance(headshot_obj, str):
                headshot_url = headshot_obj.strip()
            if not headshot_url and athlete_id.isdigit():
                headshot_url = f"https://a.espncdn.com/i/headshots/nba/players/full/{athlete_id}.png"

            stats_list = [str(s) for s in (row.get("stats") or [])]
            dnp = bool(row.get("didNotPlay"))
            if dnp and not stats_list:
                players_out.append({
                    "athleteId": athlete_id,
                    "headshotUrl": headshot_url,
                    "jersey": jersey,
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
                    "pf": "-",
                    "tov": "-",
                    "oreb": "-",
                    "dreb": "-",
                    "plusMinus": "-",
                })
                continue

            players_out.append({
                "athleteId": athlete_id,
                "headshotUrl": headshot_url,
                "jersey": jersey,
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
                "pf": val(stats_list, "PF", "-"),
                "tov": val(stats_list, "TO", val(stats_list, "TOV", "-")),
                "oreb": val(stats_list, "OREB", "-"),
                "dreb": val(stats_list, "DREB", "-"),
                "plusMinus": val(stats_list, "+/-", "-"),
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

    odds = extract_odds_from_summary(summary) or base_game.get("odds")

    return {
        "eventId": base_game["eventId"],
        "updatedAt": updated_at,
        "timezone": "Asia/Jakarta",
        "seasonType": base_game.get("seasonType", 2),
        "seasonTypeLabel": base_game.get("seasonTypeLabel", "Regular Season"),
        "seriesNote": base_game.get("seriesNote", ""),
        "status": status,
        "statusText": status_text,
        "tipoffWib": base_game["tipoffWib"],
        "tipoffIso": base_game["tipoffIso"],
        "tipoffEpoch": int(base_game.get("tipoffEpoch") or 0),
        "venue": base_game["venue"],
        "isFavorite": base_game["isFavorite"],
        "favoriteTeams": base_game["favoriteTeams"],
        "away": away,
        "home": home,
        "odds": odds,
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
        "seasonType": int(game.get("seasonType") or 2),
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
        # Preserve cached detail safely, backfilling odds key if absent
        if "odds" not in cached:
            cached["odds"] = game.get("odds")
            write_json(detail_path, cached, compact=True)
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


def should_refresh_full_schedule(existing_schedule: dict[str, Any] | None, now_wib: datetime, force_full: bool) -> bool:
    if force_full or not existing_schedule:
        return True
    games = existing_schedule.get("games") or []
    if len(games) < 20:
        return True
    last_full_str = str(existing_schedule.get("fullScheduleUpdatedAt") or "")
    last_full = parse_iso(last_full_str)
    if last_full is None:
        return True
    age_hours = (now_wib - last_full).total_seconds() / 3600.0
    return age_hours >= FULL_SCHEDULE_REFRESH_HOURS


def extract_calendar_dates(scoreboard_data: dict[str, Any] | None) -> list[date]:
    if not scoreboard_data:
        return []
    leagues = scoreboard_data.get("leagues") or []
    if not leagues:
        return []
    raw_cal = leagues[0].get("calendar") or []
    dates: list[date] = []
    for item in raw_cal:
        if isinstance(item, str) and len(item) >= 10:
            try:
                dates.append(date.fromisoformat(item[:10]))
            except ValueError:
                continue
    return sorted(set(dates))


def compact_schedule_game(game: dict[str, Any]) -> dict[str, Any]:
    """Serialize schedule entry cleanly while keeping odds null-safe in games/<eventId>.json."""
    out = dict(game)
    # Keep odds in schedule only as lightweight summary flag; full odds live in games/<eventId>.json
    out.pop("odds", None)
    return out


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Fetch NBA full schedule, playoffs, odds & 2026-27 season results")
    parser.add_argument(
        "--backfill",
        action="store_true",
        help="Scan all dates from SEASON_START (2026-10-20) to today WIB to backfill FINAL games",
    )
    parser.add_argument(
        "--full-schedule",
        action="store_true",
        help="Force full scan of all remaining regular-season calendar dates from ESPN",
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
    favorites = get_favorites()
    GAMES_DIR.mkdir(parents=True, exist_ok=True)
    HISTORY_DIR.mkdir(parents=True, exist_ok=True)

    existing_schedule = load_json_safe(SCHEDULE_PATH)
    season_map = load_existing_season_map()
    do_backfill = args.backfill or os.getenv("BACKFILL_SEASON", "0") == "1" or len(season_map) == 0
    do_full_schedule = should_refresh_full_schedule(
        existing_schedule, now_wib, args.full_schedule or os.getenv("FULL_SCHEDULE", "0") == "1"
    )

    # Fetch default scoreboard once to read official ESPN season calendar
    default_board = fetch_json(SCOREBOARD_BASE_URL)
    calendar_dates = extract_calendar_dates(default_board)

    # Active scoreboard window: recent 3 days through +3 days ahead (catches live/late US games & odds)
    active_dates = {(now_wib + timedelta(days=offset)).date() for offset in (-3, -2, -1, 0, 1, 2, 3)}
    scan_dates = set(active_dates)

    if do_backfill:
        start_date = date.fromisoformat(SEASON_START_STR)
        cur = start_date
        while cur <= now_wib.date():
            scan_dates.add(cur)
            cur += timedelta(days=1)

    if do_full_schedule:
        today_utc_margin = (now_wib - timedelta(days=1)).date()
        future_cal = [d for d in calendar_dates if d >= today_utc_margin]
        if future_cal:
            scan_dates.update(future_cal)
        else:
            # Fallback: scan next 120 days if ESPN calendar was unavailable
            for offset in range(4, 121):
                scan_dates.add((now_wib + timedelta(days=offset)).date())
        print(f"[INFO] Full schedule scan: {len(scan_dates)} dates (WIB {updated_at})")
    else:
        print(f"[INFO] Incremental scan: {len(scan_dates)} dates (WIB {updated_at})")

    events_by_id: dict[str, dict[str, Any]] = {}
    if default_board:
        for raw_event in default_board.get("events") or []:
            parsed = parse_event(raw_event, favorites)
            if parsed:
                events_by_id[parsed["eventId"]] = parsed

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

    # Also check Play-In (5) and Playoffs (3) scoreboards so playoff games appear automatically
    for stype in (5, 3):
        p_board = fetch_json(SCOREBOARD_TYPE_URL.format(stype=stype))
        if p_board:
            for raw_event in p_board.get("events") or []:
                parsed = parse_event(raw_event, favorites)
                if parsed:
                    events_by_id[parsed["eventId"]] = parsed

    if not events_by_id:
        print("[WARN] No events fetched from ESPN; preserving cached JSON files", file=sys.stderr)
        return 0 if SCHEDULE_PATH.exists() else 1

    # Merge cached future games if this was an incremental run
    full_schedule_updated_at = updated_at if do_full_schedule else str(
        (existing_schedule or {}).get("fullScheduleUpdatedAt") or updated_at
    )
    if not do_full_schedule and existing_schedule:
        for cached_game in existing_schedule.get("games") or []:
            eid = str(cached_game.get("eventId") or "").strip()
            if eid and eid not in events_by_id:
                epoch = int(cached_game.get("tipoffEpoch") or 0)
                if epoch >= int((now_wib - timedelta(hours=6)).timestamp()):
                    # Re-normalize favorite flags cleanly (no hardcoded defaults)
                    fav_set = set(favorites)
                    away_code = str((cached_game.get("away") or {}).get("code") or "").upper()
                    home_code = str((cached_game.get("home") or {}).get("code") or "").upper()
                    fav_teams = [c for c in (away_code, home_code) if c in fav_set]
                    cached_game["isFavorite"] = len(fav_teams) > 0
                    cached_game["favoriteTeams"] = fav_teams
                    events_by_id[eid] = cached_game

    # Build ALL upcoming / LIVE games sorted strictly ascending by UTC tipoffEpoch
    upcoming_games = sorted(
        [g for g in events_by_id.values() if str(g.get("status") or "").upper() in ("LIVE", "PRE")],
        key=sort_key_chronological,
    )

    # Fetch rich detail (teamStats, boxScore, playByPlay, odds) for top active/upcoming games
    detail_targets = {g["eventId"]: g for g in upcoming_games[:MAX_DETAIL_GAMES]}
    if detail_targets:
        print(f"[INFO] Refreshing detail/odds for {len(detail_targets)} active/upcoming games...")
        with ThreadPoolExecutor(max_workers=WORKERS) as pool:
            futs = [pool.submit(fetch_and_save_detail, g, updated_at) for g in detail_targets.values()]
            for fut in as_completed(futs):
                eid, _, detail = fut.result()
                if eid in events_by_id:
                    events_by_id[eid]["status"] = detail["status"]
                    events_by_id[eid]["statusText"] = detail["statusText"]
                    events_by_id[eid]["away"]["score"] = detail["away"]["score"]
                    events_by_id[eid]["home"]["score"] = detail["home"]["score"]
                    events_by_id[eid]["hasOdds"] = detail.get("odds") is not None

    # Re-filter upcoming after detail status updates (in case a game just became FINAL)
    upcoming_games = sorted(
        [g for g in events_by_id.values() if str(g.get("status") or "").upper() in ("LIVE", "PRE")],
        key=sort_key_chronological,
    )

    # Separate Playoff / Play-In games (seasonType 3 or 5)
    playoff_games = sorted(
        [
            g for g in events_by_id.values()
            if int(g.get("seasonType") or 2) in (3, 5)
        ],
        key=sort_key_chronological,
    )

    # Collect FINAL games for season_results.json and fetch missing boxScore details incrementally
    final_events = [g for g in events_by_id.values() if str(g.get("status") or "").upper() == "FINAL"]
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
        print(f"[INFO] Fetching full detail/boxScore/odds for {len(to_fetch)} FINAL games...")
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

    # Write schedule.json (compact for fast download, ALL upcoming games without truncation)
    clean_upcoming = [compact_schedule_game(g) for g in upcoming_games]
    clean_playoffs = [compact_schedule_game(g) for g in playoff_games]
    write_json(
        SCHEDULE_PATH,
        {
            "updatedAt": updated_at,
            "fullScheduleUpdatedAt": full_schedule_updated_at,
            "timezone": "Asia/Jakarta",
            "season": SEASON_LABEL,
            "favorites": favorites,
            "stale": False,
            "source": "espn-public-api",
            "totalUpcoming": len(clean_upcoming),
            "totalPlayoffs": len(clean_playoffs),
            "games": clean_upcoming,
            "playoffs": clean_playoffs,
            "allGameIds": [g["eventId"] for g in clean_upcoming],
        },
        compact=True,
    )

    # Write season_results.json (newest first) and monthly chunks history/YYYY-MM.json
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
        f"[OK] Saved {len(clean_upcoming)} upcoming games, {len(clean_playoffs)} playoff/play-in games, "
        f"{len(all_final)} FINAL season games across {len(months_sorted)} months "
        f"(scoreboards ok={fetch_ok}/{len(sorted_dates)})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
