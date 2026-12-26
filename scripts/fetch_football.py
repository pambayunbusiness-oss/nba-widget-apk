#!/usr/bin/env python3
"""Fetch Football (EPL, Serie A, UCL) schedules, recent results, standings, and match details in WIB.

Outputs:
  - football_epl_schedule.json / football_epl_standings.json
  - football_seriea_schedule.json / football_seriea_standings.json
  - football_ucl_schedule.json / football_ucl_standings.json / ucl_knockout.json
  - football_games/<eventId>.json (lineups, formation + pitch coords, rating, manager,
    decimal odds, H2H history, team stats, key events, knockout metadata)

Uses only Python 3 standard library. Safe fallbacks (null / empty lists) when data is unavailable.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
import unicodedata
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

ROOT_DIR = Path(__file__).resolve().parent.parent
FOOTBALL_GAMES_DIR = ROOT_DIR / "football_games"
UCL_KNOCKOUT_FILE = ROOT_DIR / "ucl_knockout.json"

WIB = timezone(timedelta(hours=7))
USER_AGENT = "NBA-Football-Widget-Feed/1.0 (+https://github.com/pambayunbusiness-oss/nba-widget-apk)"

SCOREBOARD_URL = "https://site.api.espn.com/apis/site/v2/sports/soccer/{slug}/scoreboard"
STANDINGS_URL = "https://site.api.espn.com/apis/v2/sports/soccer/{slug}/standings"
SUMMARY_URL = "https://site.api.espn.com/apis/site/v2/sports/soccer/{slug}/summary?event={event_id}"

LEAGUES: dict[str, dict[str, Any]] = {
    "epl": {
        "slug": "eng.1",
        "name": "Premier League",
        "logo": "https://a.espncdn.com/i/leaguelogos/soccer/500/23.png",
        "logo_dark": "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/23.png",
    },
    "seriea": {
        "slug": "ita.1",
        "name": "Serie A",
        "logo": "https://a.espncdn.com/i/leaguelogos/soccer/500/12.png",
        "logo_dark": "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/12.png",
    },
    "ucl": {
        "slug": "uefa.champions",
        "name": "UEFA Champions League",
        "logo": "https://a.espncdn.com/i/leaguelogos/soccer/500/2.png",
        "logo_dark": "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/2.png",
    },
}

SEASON_LABEL = os.getenv("FOOTBALL_SEASON", "2026-27")
LOOKBACK_DAYS = int(os.getenv("FOOTBALL_LOOKBACK_DAYS", "10"))
LOOKAHEAD_DAYS = int(os.getenv("FOOTBALL_LOOKAHEAD_DAYS", "180"))
MAX_RECENT_RESULTS = int(os.getenv("FOOTBALL_MAX_RECENT", "40"))
MAX_UPCOMING_GAMES = int(os.getenv("FOOTBALL_MAX_UPCOMING", "250"))
MAX_DETAIL_PER_LEAGUE = int(os.getenv("FOOTBALL_MAX_DETAIL_PER_LEAGUE", "16"))
MAX_KEY_EVENTS = int(os.getenv("FOOTBALL_MAX_KEY_EVENTS", "60"))
WORKERS = int(os.getenv("FETCH_WORKERS", "8"))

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


def fetch_json(url: str, retries: int = 3, timeout: int = 15) -> dict[str, Any] | None:
    """Fetch JSON with retry/backoff for transient errors and HTTP 429."""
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


def format_kickoff_wib(dt: datetime | None) -> tuple[str, str, str, str, str, str]:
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


def extract_league_logos(
    league_obj: dict[str, Any] | None,
    fallback_logo: str,
    fallback_dark: str,
) -> tuple[str, str]:
    logo_light = ""
    logo_dark = ""
    if isinstance(league_obj, dict):
        for item in league_obj.get("logos") or []:
            if not isinstance(item, dict):
                continue
            href = str(item.get("href") or "").strip()
            if not href:
                continue
            rels = [str(r).lower() for r in (item.get("rel") or [])]
            if "dark" in rels and not logo_dark:
                logo_dark = href
            elif not logo_light:
                logo_light = href
    return (logo_light or fallback_logo, logo_dark or logo_light or fallback_dark)


def american_to_decimal_str(val: Any) -> str | None:
    """Convert American odds (e.g. -135, +260) to Decimal string with 2 decimals (e.g. 1.74, 3.60).

    Preserves values already in decimal range (1.01..99.99 without explicit +/- sign).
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

    if not has_sign and 1.0 < num < 100.0:
        dec = num
    elif num > 0:
        dec = num if (num < 100.0 and not has_sign) else (num / 100.0) + 1.0
    else:
        dec = (100.0 / abs(num)) + 1.0

    if dec <= 1.0:
        return None
    return f"{dec:.2f}"


def _clean_line_str(val: Any) -> str | None:
    if val is None or isinstance(val, bool):
        return None
    if isinstance(val, (int, float)):
        f = float(val)
        return str(int(f)) if f.is_integer() else f"{f:g}"
    s = str(val).strip()
    if not s or s.upper() in ("OFF", "N/A", "NONE", "NULL", "-"):
        return None
    return s


def _pick_odds_value(node: Any, field: str) -> str | None:
    if not isinstance(node, dict):
        return None
    for bucket in ("close", "current", "open"):
        sub = node.get(bucket)
        if isinstance(sub, dict):
            converted = american_to_decimal_str(sub.get(field))
            if converted is not None:
                return converted
    return american_to_decimal_str(node.get(field))


def parse_football_odds(entry: dict[str, Any] | None) -> dict[str, Any] | None:
    """Parse ESPN soccer odds entry into clean Decimal-format (2 dp) structure."""
    if not isinstance(entry, dict) or not entry:
        return None

    provider_obj = entry.get("provider") or {}
    if isinstance(provider_obj, dict):
        provider_name = str(provider_obj.get("displayName") or provider_obj.get("name") or "").strip() or None
    else:
        provider_name = str(provider_obj).strip() or None

    details = str(entry.get("details") or "").strip() or None
    home_odds_obj = entry.get("homeTeamOdds") or {}
    away_odds_obj = entry.get("awayTeamOdds") or {}
    draw_odds_obj = entry.get("drawOdds") or {}

    # Fallback to nested moneyline/pointSpread/total if ESPN uses newer structure
    ml_node = entry.get("moneyline") or {}
    ps_node = entry.get("pointSpread") or {}
    total_node = entry.get("total") or {}

    home_dec = (
        american_to_decimal_str(home_odds_obj.get("moneyLine"))
        or _pick_odds_value(ml_node.get("home"), "odds")
    )
    away_dec = (
        american_to_decimal_str(away_odds_obj.get("moneyLine"))
        or _pick_odds_value(ml_node.get("away"), "odds")
    )
    draw_dec = (
        american_to_decimal_str(draw_odds_obj.get("moneyLine"))
        or _pick_odds_value(ml_node.get("draw"), "odds")
    )

    spread_line = _clean_line_str(entry.get("spread"))
    if spread_line is None and isinstance(ps_node.get("home"), dict):
        spread_line = _clean_line_str((ps_node["home"].get("close") or ps_node["home"].get("current") or {}).get("line"))
    spread_home = (
        american_to_decimal_str(home_odds_obj.get("spreadOdds"))
        or _pick_odds_value(ps_node.get("home"), "odds")
    )
    spread_away = (
        american_to_decimal_str(away_odds_obj.get("spreadOdds"))
        or _pick_odds_value(ps_node.get("away"), "odds")
    )

    ou_total = _clean_line_str(entry.get("overUnder"))
    if ou_total is None and isinstance(total_node.get("over"), dict):
        raw_line = (total_node["over"].get("close") or total_node["over"].get("current") or {}).get("line")
        ou_total = _clean_line_str(str(raw_line).lstrip("oOuU")) if raw_line is not None else None
    over_dec = (
        american_to_decimal_str(entry.get("overOdds"))
        or _pick_odds_value(total_node.get("over"), "odds")
    )
    under_dec = (
        american_to_decimal_str(entry.get("underOdds"))
        or _pick_odds_value(total_node.get("under"), "odds")
    )

    if not any([home_dec, draw_dec, away_dec, spread_line, ou_total, over_dec, under_dec, details]):
        return None

    return {
        "provider": provider_name,
        "format": "decimal",
        "details": details,
        "home": home_dec,
        "draw": draw_dec,
        "away": away_dec,
        "homeFavorite": bool(home_odds_obj.get("favorite", False)),
        "awayFavorite": bool(away_odds_obj.get("favorite", False)),
        "spread": {
            "line": spread_line,
            "homeOdds": spread_home,
            "awayOdds": spread_away,
        },
        "overUnder": {
            "total": ou_total,
            "overOdds": over_dec,
            "underOdds": under_dec,
        },
    }


def extract_team_record(competitor: dict[str, Any]) -> str:
    records = competitor.get("records") or competitor.get("record") or []
    if isinstance(records, list):
        for rec in records:
            if isinstance(rec, dict) and rec.get("type") == "total" and rec.get("summary"):
                return str(rec["summary"])
        if records and isinstance(records[0], dict) and records[0].get("summary"):
            return str(records[0]["summary"])
    return ""


def parse_team(competitor: dict[str, Any]) -> dict[str, Any]:
    team = competitor.get("team") or {}
    code = str(team.get("abbreviation") or "").upper()
    logos = team.get("logos") or []
    logo_url = str(team.get("logo") or "")
    if not logo_url and logos and isinstance(logos[0], dict):
        logo_url = str(logos[0].get("href") or "")
    return {
        "code": code,
        "name": str(team.get("displayName") or team.get("name") or code),
        "shortName": str(team.get("shortDisplayName") or team.get("name") or code),
        "logo": logo_url,
        "score": str(competitor.get("score") if competitor.get("score") is not None else "0"),
        "record": extract_team_record(competitor),
        "form": str(competitor.get("form") or ""),
    }


def _opt_int_score(val: Any) -> int | None:
    if val is None or isinstance(val, bool):
        return None
    try:
        return int(round(float(val)))
    except (TypeError, ValueError):
        return None


def _normalize_knockout_stage(raw: str | None) -> str:
    s = (raw or "").strip().lower()
    if not s:
        return ""
    if "league-phase" in s or "league phase" in s:
        return "league-phase"
    if "playoff" in s:
        return "knockout-round-playoffs"
    if "round-of-16" in s or "round of 16" in s or "rd of 16" in s or "r16" == s:
        return "round-of-16"
    if "quarterfinal" in s or "quarter-final" in s or "qf" == s:
        return "quarterfinals"
    if "semifinal" in s or "semi-final" in s or "sf" == s:
        return "semifinals"
    if s == "final" or s.endswith("-final") or "championship" in s:
        return "final"
    return s


def _extract_event_note(comp: dict[str, Any]) -> str:
    notes = comp.get("notes") or []
    for n in notes:
        if isinstance(n, dict):
            txt = str(n.get("headline") or n.get("text") or "").strip()
            if txt:
                return txt
    alt = str(comp.get("altGameNote") or "").strip()
    return alt


def format_knockout_display_score(
    home_score: str | None,
    away_score: str | None,
    agg_home: int | None,
    agg_away: int | None,
    pen_home: int | None,
    pen_away: int | None,
    is_two_leg: bool,
) -> str:
    if pen_home is not None and pen_away is not None:
        hs = home_score if (home_score is not None and str(home_score) != "") else str(agg_home or 0)
        as_ = away_score if (away_score is not None and str(away_score) != "") else str(agg_away or 0)
        return f"{hs} ({pen_home}) : {as_} ({pen_away})"
    if is_two_leg and agg_home is not None and agg_away is not None:
        return f"{agg_home} : {agg_away}"
    if home_score is not None and away_score is not None and str(home_score) != "" and str(away_score) != "":
        return f"{home_score} : {away_score}"
    return "VS"


def parse_event_to_summary(
    event: dict[str, Any],
    league_key: str,
    league_slug: str,
    league_name: str,
    league_logo_url: str,
) -> dict[str, Any] | None:
    event_id = str(event.get("id") or "").strip()
    if not event_id:
        return None
    comps = event.get("competitions") or []
    if not comps:
        return None
    comp = comps[0]
    competitors = comp.get("competitors") or []
    home_comp = next((c for c in competitors if c.get("homeAway") == "home"), None)
    away_comp = next((c for c in competitors if c.get("homeAway") == "away"), None)
    if not home_comp or not away_comp:
        return None

    status_obj = comp.get("status") or event.get("status") or {}
    status_type = status_obj.get("type") or {}
    status = normalize_status(status_type.get("state"))
    status_text = str(status_type.get("shortDetail") or status_type.get("detail") or status)
    match_clock = str(status_obj.get("displayClock") or "")

    dt = parse_iso(comp.get("date") or event.get("date"))
    epoch = int(dt.timestamp()) if dt is not None else 0
    full, time_wib, date_iso, date_short, day_id, time_hhmm = format_kickoff_wib(dt)

    venue_obj = comp.get("venue") or {}
    venue = str(venue_obj.get("fullName") or venue_obj.get("displayName") or "").strip()

    season_obj = event.get("season") or {}
    series_obj = comp.get("series") if isinstance(comp.get("series"), dict) else None
    raw_round = str(
        (comp.get("round") or {}).get("name")
        or (series_obj or {}).get("title")
        or season_obj.get("slug")
        or ""
    ).strip()
    knockout_stage = _normalize_knockout_stage(season_obj.get("slug") or raw_round)
    note_text = _extract_event_note(comp)

    leg_obj = comp.get("leg") if isinstance(comp.get("leg"), dict) else {}
    leg_num = _opt_int_score(leg_obj.get("value"))

    home_info = parse_team(home_comp)
    away_info = parse_team(away_comp)
    home_id = str((home_comp.get("team") or {}).get("id") or "")
    away_id = str((away_comp.get("team") or {}).get("id") or "")

    agg_home = _opt_int_score(home_comp.get("aggregateScore"))
    agg_away = _opt_int_score(away_comp.get("aggregateScore"))
    pen_home = _opt_int_score(home_comp.get("shootoutScore"))
    pen_away = _opt_int_score(away_comp.get("shootoutScore"))
    winner_code = ""
    if bool(home_comp.get("winner")):
        winner_code = home_info["code"]
    elif bool(away_comp.get("winner")):
        winner_code = away_info["code"]

    if series_obj:
        for sc in series_obj.get("competitors") or []:
            if not isinstance(sc, dict):
                continue
            sc_id = str(sc.get("id") or "")
            if sc_id and sc_id == home_id:
                if agg_home is None:
                    agg_home = _opt_int_score(sc.get("aggregateScore"))
                if not winner_code and bool(sc.get("winner")):
                    winner_code = home_info["code"]
            elif sc_id and sc_id == away_id:
                if agg_away is None:
                    agg_away = _opt_int_score(sc.get("aggregateScore"))
                if not winner_code and bool(sc.get("winner")):
                    winner_code = away_info["code"]

    odds_list = comp.get("odds") or []
    has_odds = bool(odds_list and any(isinstance(o, dict) and o for o in odds_list))

    summary_obj: dict[str, Any] = {
        "eventId": event_id,
        "league": league_slug,
        "league_key": league_key,
        "league_name": league_name,
        "league_logo_url": league_logo_url,
        "home": home_info,
        "away": away_info,
        "status": status,
        "statusText": status_text,
        "matchClock": match_clock,
        "kickoffWib": full,
        "kickoffTimeWib": time_wib,
        "kickoffTimeShortWib": time_hhmm,
        "kickoffDateWib": date_iso,
        "kickoffDateShortWib": date_short,
        "kickoffDayWib": day_id,
        "kickoffIso": str(comp.get("date") or event.get("date") or ""),
        "kickoffEpoch": epoch,
        "venue": venue,
        "round": raw_round,
        "detailFile": f"football_games/{event_id}.json",
        "hasOdds": has_odds,
        "hasLineup": False,
    }
    if knockout_stage and knockout_stage != "league-phase":
        is_two_leg = bool(leg_num is not None or (series_obj and int(series_obj.get("totalCompetitions") or 0) >= 2))
        summary_obj.update({
            "knockoutStage": knockout_stage,
            "leg": leg_num,
            "aggHome": agg_home,
            "aggAway": agg_away,
            "penHome": pen_home,
            "penAway": pen_away,
            "winnerCode": winner_code or None,
            "note": note_text or None,
            "displayScore": format_knockout_display_score(
                home_info["score"] if status != "PRE" else None,
                away_info["score"] if status != "PRE" else None,
                agg_home,
                agg_away,
                pen_home,
                pen_away,
                is_two_leg,
            ),
        })
    return summary_obj


def _parse_formation_lines(formation: str) -> list[int]:
    if not formation:
        return []
    nums = [int(x) for x in re.findall(r"\d+", formation)]
    if nums and sum(nums) == 10:
        return [1] + nums
    if nums and sum(nums) == 11:
        return nums
    return []


_CORE_DEFENDERS = {"CB", "CD", "CD-L", "CD-R", "LCB", "RCB", "CB-L", "CB-R", "D", "DF"}
_FULLBACKS = {"RB", "LB", "LWB", "RWB", "WB"}
_HOLDING = {"DM", "CDM", "RDM", "LDM", "SW"}
_MIDFIELD = {"CM", "LM", "RM", "M", "MF", "CM-L", "CM-R", "LCM", "RCM"}
_ATTACKING_MID = {"AM", "AM-L", "AM-R", "CAM", "LAM", "RAM"}
_SECOND_STRIKERS = {"CF-L", "CF-R", "LF", "RF", "LW", "RW", "SS", "RCF", "LCF", "LS", "RS"}
_STRIKERS = {"F", "ST", "CF", "FW"}


def _lateral_rank(position: str) -> int:
    pos = (position or "").upper()
    if pos in {"RB", "RWB"}:
        return 0
    if pos in {"RM", "RW", "RF", "RCF", "RS"}:
        return 1
    if pos in {"CD-R", "CB-R", "RCB"}:
        return 2
    if pos in {"CM-R", "AM-R", "CF-R", "RCM", "RDM", "RAM"}:
        return 3
    if pos in {"G", "GK", "CD", "CB", "SW", "CM", "AM", "DM", "CDM", "F", "ST", "CF", "SS", "M", "MF", "CAM"}:
        return 4
    if pos in {"CM-L", "AM-L", "CF-L", "LCF", "LCM", "LDM", "LAM"}:
        return 5
    if pos in {"CD-L", "CB-L", "LCB"}:
        return 6
    if pos in {"LM", "LW", "LF", "LS"}:
        return 7
    if pos in {"LB", "LWB"}:
        return 8
    if pos.endswith("-R"):
        return 3
    if pos.endswith("-L"):
        return 5
    return 4


def _position_depth(position: str) -> int:
    pos = (position or "").upper()
    if pos in {"G", "GK"}:
        return 0
    if pos in _CORE_DEFENDERS or pos in _FULLBACKS or pos in {"SW", "D", "DF", "WB"}:
        return 1
    if pos in _HOLDING:
        return 2
    if pos in _MIDFIELD:
        return 3
    if pos in _ATTACKING_MID:
        return 4
    if pos in _SECOND_STRIKERS:
        return 5
    if pos in _STRIKERS:
        return 6
    return 3


def _row_xs(count: int) -> list[float]:
    if count <= 1:
        return [0.50]
    if count >= 5:
        margin = 0.10
    elif count == 4:
        margin = 0.14
    elif count == 3:
        margin = 0.22
    else:
        margin = 0.34
    span = 1.0 - 2.0 * margin
    return [round(margin + slot * span / (count - 1), 3) for slot in range(count)]


def _row_y(row_index: int, row_count: int) -> float:
    if row_count <= 1:
        return 0.48
    t = row_index / (row_count - 1)
    return round(0.72 - t * 0.56, 3)


def assign_pitch_coords(formation: str | None, starters: list[dict[str, Any]]) -> None:
    """Place the XI by formation and position. ESPN formationPlace is not row order."""
    if not starters:
        return
    lines = _parse_formation_lines(formation or "")
    if lines and lines[0] == 1 and sum(lines) == 11:
        lines = lines[1:]
    if not lines:
        lines = [4, 4, 2]

    gk_index = next(
        (
            i
            for i, p in enumerate(starters)
            if p.get("formationPlace") == 1 or str(p.get("position") or "").upper() in {"G", "GK"}
        ),
        0,
    )
    starters[gk_index]["coordX"] = 0.50
    starters[gk_index]["coordY"] = 0.90
    outfield = [i for i in range(len(starters)) if i != gk_index]
    back_count = lines[0]

    def is_defender(i: int) -> bool:
        pos = str(starters[i].get("position") or "").upper()
        if pos in _CORE_DEFENDERS:
            return True
        if back_count >= 4 and pos in _FULLBACKS:
            return True
        if pos == "SW":
            core = sum(1 for j in outfield if str(starters[j].get("position") or "").upper() in _CORE_DEFENDERS)
            return core < back_count
        return False

    defenders = [i for i in outfield if is_defender(i)]
    rows: list[list[int]] = []
    if len(defenders) == back_count:
        rows.append(defenders)
        remaining = [i for i in outfield if i not in defenders]
    else:
        ordered = sorted(
            outfield,
            key=lambda i: (
                _position_depth(str(starters[i].get("position") or "")),
                _lateral_rank(str(starters[i].get("position") or "")),
                starters[i].get("formationPlace") or 99,
            ),
        )
        rows.append(ordered[:back_count])
        remaining = ordered[back_count:]

    remaining.sort(
        key=lambda i: (
            _position_depth(str(starters[i].get("position") or "")),
            _lateral_rank(str(starters[i].get("position") or "")),
            starters[i].get("formationPlace") or 99,
        )
    )
    cursor = 0
    for count in lines[1:]:
        rows.append(remaining[cursor:cursor + count])
        cursor += count
    if cursor < len(remaining) and rows:
        rows[-1].extend(remaining[cursor:])

    row_count = max(len(rows), 1)
    for row_index, row in enumerate(rows):
        ordered = sorted(
            row,
            key=lambda i: (
                _lateral_rank(str(starters[i].get("position") or "")),
                starters[i].get("formationPlace") or 99,
                str(starters[i].get("shortName") or ""),
            ),
        )
        xs = _row_xs(len(ordered))
        y = _row_y(row_index, row_count)
        for slot, player_index in enumerate(ordered):
            starters[player_index]["coordX"] = xs[slot]
            starters[player_index]["coordY"] = y


def compute_pitch_coords(
    formation: str,
    formation_place: int | None,
    position_abbr: str,
) -> tuple[float | None, float | None]:
    """Fallback single-player coordinate when the full XI is not available yet."""
    if formation_place == 1 or position_abbr.upper() in ("G", "GK"):
        return (0.50, 0.90)
    pos = position_abbr.upper()
    if pos in _CORE_DEFENDERS or pos in _FULLBACKS:
        return (0.50, 0.72)
    if pos in _HOLDING or pos in _MIDFIELD or pos in _ATTACKING_MID:
        return (0.50, 0.48)
    if pos in _SECOND_STRIKERS or pos in _STRIKERS:
        return (0.50, 0.22)
    return (None, None)


def _extract_player_rating(stats_map: dict[str, Any]) -> float | None:
    for key in ("rating", "playerRating", "whoscoredRating"):
        val = stats_map.get(key)
        if val is not None and str(val).strip() not in ("", "-", "0", "0.0"):
            try:
                f = float(val)
                if 0.0 < f <= 10.0:
                    return round(f, 2)
            except ValueError:
                pass
    return None


def _to_int_stat(stats_map: dict[str, Any], *keys: str) -> int:
    for k in keys:
        if k in stats_map:
            try:
                return int(float(stats_map[k]))
            except (TypeError, ValueError):
                continue
    return 0


# Active 2026-27 season managers (as of Dec 2026) used as fallback when ESPN omits coach/manager
MANAGER_FALLBACK_BY_CODE: dict[str, str] = {
    # Premier League (20)
    "ARS": "Mikel Arteta",
    "AVL": "Unai Emery",
    "BHA": "Fabian Hürzeler",
    "BOU": "Marco Rose",
    "BRE": "Keith Andrews",
    "CHE": "Xabi Alonso",
    "COV": "Frank Lampard",
    "CRY": "Thomas Frank",
    "EVE": "David Moyes",
    "FUL": "Álvaro Arbeloa",
    "HUL": "Sergej Jakirović",
    "IPS": "Gary O'Neil",
    "LEE": "Daniel Farke",
    "LIV": "Andoni Iraola",
    "MAN": "Mauricio Pochettino",
    "MNC": "Enzo Maresca",
    "MCI": "Enzo Maresca",
    "NEW": "Matthias Jaissle",
    "NFO": "Oliver Glasner",
    "SUN": "Régis Le Bris",
    "TOT": "Roberto De Zerbi",
    # Serie A (20)
    "ATA": "Maurizio Sarri",
    "BOL": "Raffaele Palladino",
    "CAG": "Fabio Pisacane",
    "COMO": "Cesc Fàbregas",
    "FIO": "Paolo Vanoli",
    "FRO": "Massimiliano Alvini",
    "GEN": "Daniele De Rossi",
    "INT": "Cristian Chivu",
    "JUV": "Luciano Spalletti",
    "LAZ": "Gennaro Gattuso",
    "LEC": "Eusebio Di Francesco",
    "MIL": "Rúben Amorim",
    "MON": "Ivan Jurić",
    "NAP": "Massimiliano Allegri",
    "PAR": "Alberto Gilardino",
    "ROMA": "Gian Piero Gasperini",
    "SAS": "Roberto D'Aversa",
    "TOR": "Ignazio Abate",
    "UDI": "Paolo Zanetti",
    "VEN": "Davide Nicola",
    # UEFA Champions League additional clubs (27)
    "AEK": "Marko Nikolić",
    "ATM": "Diego Simeone",
    "BAR": "Hansi Flick",
    "BET": "Manuel Pellegrini",
    "BODO": "Kjetil Knutsen",
    "BRU": "Ivan Leko",
    "DOR": "Niko Kovač",
    "FCP": "Francesco Farioli",
    "FEN": "Emre Belözoğlu",
    "FEY": "Sipke Hulshoff",
    "GAL": "Okan Buruk",
    "LAS": "Dietmar Kühbauer",
    "LILL": "Davide Ancelotti",
    "MUN": "Vincent Kompany",
    "PSG": "Luis Enrique",
    "PSV": "Peter Bosz",
    "RBL": "Martín Demichelis",
    "RCL": "Didier Digard",
    "RMA": "José Mourinho",
    "SAB": "Valdas Dambrauskas",
    "SCP": "Paulo Fonseca",
    "SHK": "Arda Turan",
    "SLB": "Yaya Touré",
    "SLP": "Jindřich Trpišovský",
    "VFB": "Sebastian Hoeneß",
    "VFK": "Morten Jensen & Bjarte Lunde Aarsheim",
    "VIL": "Íñigo Pérez",
}

MANAGER_FALLBACK_BY_NAME: dict[str, str] = {
    "sunderland": "Régis Le Bris",
    "crystal palace": "Thomas Frank",
    "manchester united": "Mauricio Pochettino",
    "manchester city": "Enzo Maresca",
    "arsenal": "Mikel Arteta",
    "liverpool": "Andoni Iraola",
    "chelsea": "Xabi Alonso",
    "tottenham": "Roberto De Zerbi",
    "aston villa": "Unai Emery",
    "newcastle": "Matthias Jaissle",
    "brighton": "Fabian Hürzeler",
    "bournemouth": "Marco Rose",
    "brentford": "Keith Andrews",
    "coventry": "Frank Lampard",
    "everton": "David Moyes",
    "fulham": "Álvaro Arbeloa",
    "hull city": "Sergej Jakirović",
    "ipswich": "Gary O'Neil",
    "leeds": "Daniel Farke",
    "nottingham forest": "Oliver Glasner",
    "internazionale": "Cristian Chivu",
    "inter milan": "Cristian Chivu",
    "ac milan": "Rúben Amorim",
    "juventus": "Luciano Spalletti",
    "napoli": "Massimiliano Allegri",
    "as roma": "Gian Piero Gasperini",
    "lazio": "Gennaro Gattuso",
    "atalanta": "Maurizio Sarri",
    "bologna": "Raffaele Palladino",
    "fiorentina": "Paolo Vanoli",
    "como": "Cesc Fàbregas",
    "torino": "Ignazio Abate",
    "monza": "Ivan Jurić",
    "cagliari": "Fabio Pisacane",
    "genoa": "Daniele De Rossi",
    "frosinone": "Massimiliano Alvini",
    "lecce": "Eusebio Di Francesco",
    "parma": "Alberto Gilardino",
    "sassuolo": "Roberto D'Aversa",
    "udinese": "Paolo Zanetti",
    "venezia": "Davide Nicola",
    "real madrid": "José Mourinho",
    "barcelona": "Hansi Flick",
    "paris saint-germain": "Luis Enrique",
    "bayern munich": "Vincent Kompany",
    "borussia dortmund": "Niko Kovač",
    "atletico madrid": "Diego Simeone",
    "sporting cp": "Paulo Fonseca",
    "fc porto": "Francesco Farioli",
    "real betis": "Manuel Pellegrini",
    "villarreal": "Íñigo Pérez",
    "rb leipzig": "Martín Demichelis",
    "vfb stuttgart": "Sebastian Hoeneß",
    "galatasaray": "Okan Buruk",
    "fenerbahce": "Emre Belözoğlu",
    "feyenoord": "Sipke Hulshoff",
    "psv eindhoven": "Peter Bosz",
    "club brugge": "Ivan Leko",
    "lille": "Davide Ancelotti",
    "lens": "Didier Digard",
    "shakhtar": "Arda Turan",
    "slavia prague": "Jindřich Trpišovský",
    "slovan bratislava": "Yaya Touré",
    "bodo/glimt": "Kjetil Knutsen",
    "lask": "Dietmar Kühbauer",
    "viking": "Morten Jensen & Bjarte Lunde Aarsheim",
    "aek athens": "Marko Nikolić",
    "sabah": "Valdas Dambrauskas",
}


def _normalize_player_token(raw: str | None) -> str:
    if not raw:
        return ""
    decomposed = unicodedata.normalize("NFD", str(raw).strip().lower())
    stripped = "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")
    cleaned = re.sub(r"[^a-z0-9\s]", " ", stripped)
    return re.sub(r"\s+", " ", cleaned).strip()


def _normalize_clock(raw: Any) -> str | None:
    if raw is None or isinstance(raw, bool):
        return None
    if isinstance(raw, dict):
        raw = raw.get("displayValue")
    s = str(raw or "").strip()
    if not s or s.lower() == "null":
        return None
    return f"{s}'" if s.isdigit() else s


def resolve_manager_fallback(team_code: str, team_name: str) -> str | None:
    code = (team_code or "").strip().upper()
    if code in MANAGER_FALLBACK_BY_CODE:
        return MANAGER_FALLBACK_BY_CODE[code]
    norm_name = _normalize_player_token(team_name)
    for k, mgr in MANAGER_FALLBACK_BY_NAME.items():
        nk = _normalize_player_token(k)
        if nk and (norm_name == nk or nk in norm_name):
            return mgr
    return None


def _build_sub_clock_lookup(
    key_events_raw: list[dict[str, Any]] | None,
) -> tuple[dict[str, str], dict[str, str], dict[str, str]]:
    """Build (by_athlete_in_id, by_athlete_out_id, by_norm_name_in) clock maps from ESPN keyEvents."""
    by_in_id: dict[str, str] = {}
    by_out_id: dict[str, str] = {}
    by_name_in: dict[str, str] = {}
    sub_text_re = re.compile(r"substitution[^.]*\.\s*(.+?)\s+replaces\s+", re.IGNORECASE)

    for ev in key_events_raw or []:
        if not isinstance(ev, dict):
            continue
        type_obj = ev.get("type") or {}
        raw_type = str(type_obj.get("type") or type_obj.get("text") or "").lower()
        text = str(ev.get("text") or ev.get("shortText") or "").strip()
        if "sub" not in raw_type and "substitution" not in text.lower():
            continue
        clock = _normalize_clock(ev.get("clock"))
        if not clock:
            continue
        participants = ev.get("participants") or []
        if isinstance(participants, list) and participants:
            p_in = participants[0] if isinstance(participants[0], dict) else {}
            a_in = p_in.get("athlete") if isinstance(p_in.get("athlete"), dict) else {}
            a_in_id = str(a_in.get("id") or "").strip()
            if a_in_id:
                by_in_id.setdefault(a_in_id, clock)
            a_in_name = _normalize_player_token(a_in.get("displayName") or a_in.get("fullName"))
            if a_in_name:
                by_name_in.setdefault(a_in_name, clock)
            if len(participants) >= 2 and isinstance(participants[1], dict):
                a_out = participants[1].get("athlete") if isinstance(participants[1].get("athlete"), dict) else {}
                a_out_id = str(a_out.get("id") or "").strip()
                if a_out_id:
                    by_out_id.setdefault(a_out_id, clock)
        m = sub_text_re.search(text)
        if m:
            norm_in = _normalize_player_token(m.group(1))
            if norm_in:
                by_name_in.setdefault(norm_in, clock)
    return by_in_id, by_out_id, by_name_in


def _extract_sub_minute(
    entry: dict[str, Any],
    athlete_id: str | None,
    name: str,
    short_name: str,
    is_subbed_in: bool,
    is_subbed_out: bool,
    by_in_id: dict[str, str],
    by_out_id: dict[str, str],
    by_name_in: dict[str, str],
) -> str | None:
    """Extract substitution clock from roster.plays, direct fields, or keyEvents fallback."""
    for pl in entry.get("plays") or []:
        if not isinstance(pl, dict):
            continue
        if pl.get("substitution"):
            clk = _normalize_clock(pl.get("clock"))
            if clk:
                return clk
    for key in ("subMinute", "subClock", "subbedInMinute", "substitutionMinute", "substitutionClock"):
        clk = _normalize_clock(entry.get(key))
        if clk:
            return clk
    if is_subbed_in:
        if athlete_id and athlete_id in by_in_id:
            return by_in_id[athlete_id]
        for candidate in (name, short_name):
            norm = _normalize_player_token(candidate)
            if norm and norm in by_name_in:
                return by_name_in[norm]
    if is_subbed_out and athlete_id and athlete_id in by_out_id:
        return by_out_id[athlete_id]
    return None


def _extract_manager_name(roster_obj: dict[str, Any]) -> str | None:
    """Safely extract coach/manager display name if present in ESPN roster/team payload."""
    for key in ("manager", "coach", "headCoach"):
        val = roster_obj.get(key)
        if isinstance(val, str) and val.strip():
            return val.strip()
        if isinstance(val, dict):
            name = str(val.get("displayName") or val.get("fullName") or val.get("name") or "").strip()
            if name:
                return name
    for container in (roster_obj, roster_obj.get("team") or {}):
        if not isinstance(container, dict):
            continue
        coaches = container.get("coaches") or []
        if isinstance(coaches, list) and coaches:
            first = coaches[0]
            if isinstance(first, str) and first.strip():
                return first.strip()
            if isinstance(first, dict):
                name = str(
                    first.get("displayName")
                    or first.get("fullName")
                    or first.get("name")
                    or f"{first.get('firstName', '')} {first.get('lastName', '')}".strip()
                ).strip()
                if name:
                    return name
    return None


def parse_lineups(
    rosters: list[dict[str, Any]] | None,
    key_events_raw: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    """Extract home/away lineups with formation, coords, rating, manager, subMinute, and player metadata."""
    result: dict[str, Any] = {"available": False, "home": None, "away": None}
    if not isinstance(rosters, list) or not rosters:
        return result

    by_in_id, by_out_id, by_name_in = _build_sub_clock_lookup(key_events_raw)
    any_players = False
    for r in rosters:
        if not isinstance(r, dict):
            continue
        side = str(r.get("homeAway") or "").lower()
        if side not in ("home", "away"):
            continue
        team = r.get("team") or {}
        team_code = str(team.get("abbreviation") or "").upper()
        team_name = str(team.get("displayName") or "")
        formation = str(r.get("formation") or "").strip() or None
        manager_name = _extract_manager_name(r) or resolve_manager_fallback(team_code, team_name)
        starters: list[dict[str, Any]] = []
        substitutes: list[dict[str, Any]] = []

        for entry in r.get("roster") or []:
            if not isinstance(entry, dict):
                continue
            athlete = entry.get("athlete") or {}
            athlete_id = str(athlete.get("id") or "").strip() or None
            name = str(athlete.get("displayName") or athlete.get("fullName") or "").strip()
            short_name = str(athlete.get("shortName") or name).strip()
            jersey = str(entry.get("jersey") or athlete.get("jersey") or "").strip()

            pos_obj = entry.get("position") or {}
            pos_abbr = str(pos_obj.get("abbreviation") or "").strip()
            pos_name = str(pos_obj.get("displayName") or pos_obj.get("name") or pos_abbr).strip()

            is_starter = bool(entry.get("starter", False))
            is_subbed_in = bool(entry.get("subbedIn", False))
            is_subbed_out = bool(entry.get("subbedOut", False))
            sub_minute = _extract_sub_minute(
                entry=entry,
                athlete_id=athlete_id,
                name=name,
                short_name=short_name,
                is_subbed_in=is_subbed_in,
                is_subbed_out=is_subbed_out,
                by_in_id=by_in_id,
                by_out_id=by_out_id,
                by_name_in=by_name_in,
            )

            raw_fp = entry.get("formationPlace")
            fp_int: int | None = None
            if raw_fp is not None and str(raw_fp).strip().isdigit():
                fp_int = int(str(raw_fp).strip())

            coord_x, coord_y = (None, None)

            # Headshot URL (only if ESPN provides it) + jersey image fallback
            headshot_url: str | None = None
            hs_obj = athlete.get("headshot")
            if isinstance(hs_obj, dict) and hs_obj.get("href"):
                headshot_url = str(hs_obj["href"]).strip() or None
            elif isinstance(hs_obj, str) and hs_obj.strip():
                headshot_url = hs_obj.strip()

            jersey_img_url: str | None = None
            jersey_images = athlete.get("jerseyImages") or []
            if isinstance(jersey_images, list) and jersey_images:
                for ji in jersey_images:
                    if isinstance(ji, dict) and ji.get("href"):
                        jersey_img_url = str(ji["href"]).strip()
                        break

            # Player stats map
            stats_map: dict[str, Any] = {}
            for st in entry.get("stats") or []:
                if isinstance(st, dict) and st.get("name"):
                    stats_map[str(st["name"])] = st.get("value", st.get("displayValue"))

            rating = _extract_player_rating(stats_map)
            player_obj = {
                "athlete_id": athlete_id,
                "name": name,
                "shortName": short_name,
                "jersey": jersey,
                "position": pos_abbr,
                "positionName": pos_name,
                "starter": is_starter,
                "active": bool(entry.get("active", False)),
                "subbedIn": is_subbed_in,
                "subbedOut": is_subbed_out,
                "subMinute": sub_minute,
                "formationPlace": fp_int,
                "coordX": coord_x,
                "coordY": coord_y,
                "rating": rating,
                "headshot_url": headshot_url,
                "jersey_image_url": jersey_img_url,
                "stats": {
                    "goals": _to_int_stat(stats_map, "totalGoals", "goals"),
                    "assists": _to_int_stat(stats_map, "goalAssists", "assists"),
                    "yellowCards": _to_int_stat(stats_map, "yellowCards"),
                    "redCards": _to_int_stat(stats_map, "redCards"),
                    "shots": _to_int_stat(stats_map, "totalShots", "shots"),
                    "shotsOnTarget": _to_int_stat(stats_map, "shotsOnTarget"),
                    "saves": _to_int_stat(stats_map, "saves"),
                    "foulsCommitted": _to_int_stat(stats_map, "foulsCommitted"),
                    "foulsSuffered": _to_int_stat(stats_map, "foulsSuffered"),
                },
            }
            if is_starter:
                starters.append(player_obj)
            else:
                substitutes.append(player_obj)

        starters.sort(key=lambda p: (p["formationPlace"] if p["formationPlace"] is not None else 99, p["name"]))
        assign_pitch_coords(formation, starters)
        if starters or substitutes:
            any_players = True
        result[side] = {
            "teamCode": team_code,
            "teamName": team_name,
            "formation": formation,
            "manager": manager_name,
            "starters": starters,
            "substitutes": substitutes,
        }

    result["available"] = any_players
    return result


def parse_team_stats(summary: dict[str, Any]) -> dict[str, dict[str, str]]:
    out = {"home": {}, "away": {}}
    teams = (summary.get("boxscore") or {}).get("teams") or []
    key_map = {
        "possessionPct": "possession",
        "totalShots": "shots",
        "shotsOnTarget": "shotsOnTarget",
        "wonCorners": "corners",
        "foulsCommitted": "fouls",
        "yellowCards": "yellowCards",
        "redCards": "redCards",
        "offsides": "offsides",
        "saves": "saves",
        "totalPasses": "passes",
        "passPct": "passAccuracy",
        "accuratePasses": "accuratePasses",
    }
    for t in teams:
        if not isinstance(t, dict):
            continue
        side = str(t.get("homeAway") or "").lower()
        if side not in ("home", "away"):
            continue
        stats_dict: dict[str, str] = {}
        for st in t.get("statistics") or []:
            if not isinstance(st, dict):
                continue
            raw_name = str(st.get("name") or "")
            mapped = key_map.get(raw_name)
            if mapped:
                val = str(st.get("displayValue") or "-").strip()
                stats_dict[mapped] = val
        out[side] = stats_dict
    return out


def parse_h2h(
    summary: dict[str, Any],
    home_code: str,
    away_code: str,
) -> dict[str, Any] | None:
    """Extract Head-to-Head series & recent meetings from seasonseries or headToHeadGames."""
    series_list = summary.get("seasonseries") or []
    h2h_obj = None
    for s in series_list:
        if isinstance(s, dict) and s.get("events"):
            h2h_obj = s
            break
    if not h2h_obj and isinstance(summary.get("headToHeadGames"), list) and summary["headToHeadGames"]:
        h2h_obj = {"title": f"{home_code} vs {away_code}", "events": summary["headToHeadGames"]}
    if not h2h_obj:
        return None

    meetings: list[dict[str, Any]] = []
    home_wins = 0
    away_wins = 0
    draws = 0

    for ev in (h2h_obj.get("events") or [])[:8]:
        if not isinstance(ev, dict):
            continue
        comps = ev.get("competitors") or []
        if not comps:
            continue
        h_comp = next((c for c in comps if c.get("homeAway") == "home"), comps[0])
        a_comp = next((c for c in comps if c.get("homeAway") == "away"), comps[1] if len(comps) > 1 else comps[0])

        h_team = h_comp.get("team") or {}
        a_team = a_comp.get("team") or {}
        h_c = str(h_team.get("abbreviation") or "").upper()
        a_c = str(a_team.get("abbreviation") or "").upper()
        h_score = str(h_comp.get("score") if h_comp.get("score") is not None else "-")
        a_score = str(a_comp.get("score") if a_comp.get("score") is not None else "-")

        if h_score.isdigit() and a_score.isdigit():
            hs, as_ = int(h_score), int(a_score)
            if hs == as_:
                draws += 1
            elif hs > as_:
                if h_c == home_code:
                    home_wins += 1
                elif h_c == away_code:
                    away_wins += 1
            else:
                if a_c == home_code:
                    home_wins += 1
                elif a_c == away_code:
                    away_wins += 1

        dt = parse_iso(ev.get("date"))
        _, _, date_iso, date_short, _, _ = format_kickoff_wib(dt)
        meetings.append({
            "eventId": str(ev.get("id") or ""),
            "dateIso": date_iso,
            "dateWib": date_short or date_iso,
            "competition": str(ev.get("leagueName") or ev.get("note") or ""),
            "home": {
                "code": h_c,
                "name": str(h_team.get("displayName") or h_team.get("shortDisplayName") or h_c),
                "score": h_score,
            },
            "away": {
                "code": a_c,
                "name": str(a_team.get("displayName") or a_team.get("shortDisplayName") or a_c),
                "score": a_score,
            },
        })

    if not meetings:
        return None

    return {
        "title": str(h2h_obj.get("title") or f"{home_code} vs {away_code}"),
        "summary": str(h2h_obj.get("summary") or "").strip() or None,
        "seriesScore": str(h2h_obj.get("seriesScore") or "").strip() or None,
        "totalMeetings": int(h2h_obj.get("totalCompetitions") or len(meetings)),
        "homeWins": home_wins,
        "draws": draws,
        "awayWins": away_wins,
        "meetings": meetings,
    }


def parse_key_events(
    summary: dict[str, Any],
    team_id_to_code: dict[str, str] | None = None,
) -> list[dict[str, Any]]:
    raw_events = summary.get("keyEvents") or []
    id_map = team_id_to_code or {}
    out: list[dict[str, Any]] = []
    for idx, ev in enumerate(raw_events[:MAX_KEY_EVENTS], start=1):
        if not isinstance(ev, dict):
            continue
        type_obj = ev.get("type") or {}
        clock_obj = ev.get("clock") or {}
        period_obj = ev.get("period") or {}
        team_obj = ev.get("team") or {}
        team_code = str(team_obj.get("abbreviation") or "").upper()
        if not team_code:
            team_id = str(team_obj.get("id") or "").strip()
            if team_id and team_id in id_map:
                team_code = id_map[team_id]
        out.append({
            "sequence": idx,
            "period": int(period_obj.get("number") or 0),
            "clock": str(clock_obj.get("displayValue") or "").strip(),
            "type": str(type_obj.get("type") or type_obj.get("text") or "").strip().lower(),
            "text": str(ev.get("text") or ev.get("shortText") or "").strip(),
            "scoringPlay": bool(ev.get("scoringPlay", False)),
            "team": team_code,
        })
    return out


def _extract_calendar_dates(
    league_obj: dict[str, Any] | None,
    league_key: str,
    now_wib: datetime,
) -> list[str]:
    """Return YYYYMMDD date list to fetch for recent results + full remaining season schedule."""
    start_dt = (now_wib - timedelta(days=LOOKBACK_DAYS)).date()
    end_dt = (now_wib + timedelta(days=LOOKAHEAD_DAYS)).date()
    dates: set[str] = set()

    calendar = (league_obj or {}).get("calendar") or []
    iso_dates = [c for c in calendar if isinstance(c, str)]
    if iso_dates:
        for raw in iso_dates:
            dt = parse_iso(raw)
            if dt is not None:
                d = dt.date()
                if start_dt <= d <= end_dt:
                    dates.add(d.strftime("%Y%m%d"))
        dates.add(now_wib.strftime("%Y%m%d"))
        dates.add((now_wib + timedelta(days=1)).strftime("%Y%m%d"))
        return sorted(dates)

    # Tournament calendar (e.g. UCL): nested dict with stage entries (League Phase .. Final)
    dict_entries: list[dict[str, Any]] = []
    for item in calendar:
        if isinstance(item, dict):
            nested = item.get("entries")
            if isinstance(nested, list):
                dict_entries.extend([e for e in nested if isinstance(e, dict)])
            elif item.get("startDate") and item.get("endDate"):
                dict_entries.append(item)

    if league_key == "ucl" and dict_entries:
        lookback = max(LOOKBACK_DAYS, 18)
        win_start = (now_wib - timedelta(days=lookback)).date()
        # Allow scanning through the UCL Final even if LOOKAHEAD_DAYS is slightly shorter
        for entry in dict_entries:
            label = str(entry.get("label") or "").lower()
            s_dt = parse_iso(entry.get("startDate"))
            e_dt = parse_iso(entry.get("endDate"))
            if s_dt is None or e_dt is None:
                continue
            cur = max(s_dt.date(), win_start)
            stop = min(e_dt.date(), end_dt)
            is_final = "final" in label and "quarter" not in label and "semi" not in label
            while cur <= stop:
                if is_final or cur.weekday() in (1, 2, 3, 5, 6):
                    if is_final and cur.weekday() in (4, 5, 6):
                        dates.add(cur.strftime("%Y%m%d"))
                    elif not is_final and cur.weekday() in (1, 2, 3):
                        dates.add(cur.strftime("%Y%m%d"))
                cur += timedelta(days=1)
        dates.add(now_wib.strftime("%Y%m%d"))
        dates.add((now_wib + timedelta(days=1)).strftime("%Y%m%d"))
        return sorted(dates)

    # Fallback scan for any tournament/league without explicit date list
    lookback = max(LOOKBACK_DAYS, 18) if league_key == "ucl" else LOOKBACK_DAYS
    cur = (now_wib - timedelta(days=lookback)).date()
    while cur <= end_dt:
        if league_key != "ucl" or cur.weekday() in (1, 2, 3) or abs((cur - now_wib.date()).days) <= 2:
            dates.add(cur.strftime("%Y%m%d"))
        cur += timedelta(days=1)
    return sorted(dates)


def fetch_scoreboard_window(league_key: str, cfg: dict[str, Any]) -> tuple[str, str, list[dict[str, Any]]]:
    slug = cfg["slug"]
    base_url = SCOREBOARD_URL.format(slug=slug)
    now_wib = datetime.now(WIB)

    today_data = fetch_json(base_url)
    league_obj = (today_data.get("leagues") or [None])[0] if isinstance(today_data, dict) else None
    logo_light, logo_dark = extract_league_logos(league_obj, cfg["logo"], cfg["logo_dark"])

    events_map: dict[str, dict[str, Any]] = {}
    if isinstance(today_data, dict):
        for ev in today_data.get("events") or []:
            parsed = parse_event_to_summary(ev, league_key, slug, cfg["name"], logo_light)
            if parsed:
                events_map[parsed["eventId"]] = parsed

    target_dates = _extract_calendar_dates(league_obj, league_key, now_wib)
    if target_dates:
        def _fetch_day(d_str: str) -> dict[str, Any] | None:
            return fetch_json(f"{base_url}?dates={d_str}")

        with ThreadPoolExecutor(max_workers=min(WORKERS, len(target_dates))) as pool:
            futures = [pool.submit(_fetch_day, d_str) for d_str in target_dates]
            for fut in as_completed(futures):
                day_data = fut.result()
                if not isinstance(day_data, dict):
                    continue
                for ev in day_data.get("events") or []:
                    parsed = parse_event_to_summary(ev, league_key, slug, cfg["name"], logo_light)
                    if parsed:
                        events_map[parsed["eventId"]] = parsed

    return logo_light, logo_dark, list(events_map.values())


def fetch_standings(
    league_key: str,
    cfg: dict[str, Any],
    logo_light: str,
    logo_dark: str,
    updated_at: str,
) -> dict[str, Any] | None:
    slug = cfg["slug"]
    data = fetch_json(STANDINGS_URL.format(slug=slug))
    if not data:
        return None

    groups: list[dict[str, Any]] = []
    children = data.get("children") or []
    if not children and isinstance(data.get("standings"), dict):
        children = [data]

    for child in children:
        if not isinstance(child, dict):
            continue
        group_name = str(child.get("name") or cfg["name"])
        entries_raw = (child.get("standings") or {}).get("entries") or []
        entries: list[dict[str, Any]] = []
        for idx, entry in enumerate(entries_raw, start=1):
            if not isinstance(entry, dict):
                continue
            team = entry.get("team") or {}
            logos = team.get("logos") or []
            logo_url = str(logos[0].get("href") or "") if logos and isinstance(logos[0], dict) else ""
            stats_map = {
                str(s.get("name")): s.get("displayValue", s.get("value"))
                for s in (entry.get("stats") or [])
                if isinstance(s, dict) and s.get("name")
            }
            note_obj = entry.get("note") or {}
            rank_val = _to_int_stat(stats_map, "rank") or idx
            entries.append({
                "rank": rank_val,
                "rankChange": _to_int_stat(stats_map, "rankChange"),
                "team": {
                    "code": str(team.get("abbreviation") or "").upper(),
                    "name": str(team.get("displayName") or ""),
                    "shortName": str(team.get("shortDisplayName") or team.get("name") or ""),
                    "logo": logo_url,
                },
                "played": _to_int_stat(stats_map, "gamesPlayed"),
                "wins": _to_int_stat(stats_map, "wins"),
                "draws": _to_int_stat(stats_map, "ties", "draws"),
                "losses": _to_int_stat(stats_map, "losses"),
                "goalsFor": _to_int_stat(stats_map, "pointsFor"),
                "goalsAgainst": _to_int_stat(stats_map, "pointsAgainst"),
                "goalDiff": str(stats_map.get("pointDifferential") or "0"),
                "points": _to_int_stat(stats_map, "points"),
                "note": str(note_obj.get("description") or "").strip() or None,
                "noteColor": str(note_obj.get("color") or "").strip() or None,
            })
        entries.sort(key=lambda x: x["rank"])
        if entries:
            groups.append({"name": group_name, "entries": entries})

    return {
        "league": slug,
        "league_key": league_key,
        "league_name": cfg["name"],
        "league_logo_url": logo_light,
        "league_logo_dark_url": logo_dark,
        "updatedAt": updated_at,
        "season": SEASON_LABEL,
        "groups": groups,
    }


def build_game_detail(
    game_summary: dict[str, Any],
    summary: dict[str, Any],
    logo_light: str,
    logo_dark: str,
    updated_at: str,
) -> dict[str, Any]:
    header = summary.get("header") or {}
    comp = (header.get("competitions") or [{}])[0]
    competitors = comp.get("competitors") or []
    home_comp = next((c for c in competitors if c.get("homeAway") == "home"), None)
    away_comp = next((c for c in competitors if c.get("homeAway") == "away"), None)

    home_info = parse_team(home_comp) if home_comp else game_summary["home"]
    away_info = parse_team(away_comp) if away_comp else game_summary["away"]

    # Pick odds from summary.odds first, then summary.pickcenter
    odds_parsed = None
    for src in (summary.get("odds") or [], summary.get("pickcenter") or []):
        if isinstance(src, list):
            for entry in src:
                candidate = parse_football_odds(entry)
                if candidate is not None:
                    odds_parsed = candidate
                    break
        if odds_parsed is not None:
            break

    team_id_to_code: dict[str, str] = {}
    for c in competitors:
        if isinstance(c, dict):
            t = c.get("team") or {}
            tid = str(t.get("id") or "").strip()
            tcode = str(t.get("abbreviation") or "").strip().upper()
            if tid and tcode:
                team_id_to_code[tid] = tcode
    for r in summary.get("rosters") or []:
        if isinstance(r, dict):
            t = r.get("team") or {}
            tid = str(t.get("id") or "").strip()
            tcode = str(t.get("abbreviation") or "").strip().upper()
            if tid and tcode:
                team_id_to_code.setdefault(tid, tcode)

    lineups = parse_lineups(summary.get("rosters"), summary.get("keyEvents"))
    team_stats = parse_team_stats(summary)
    h2h = parse_h2h(summary, home_info["code"], away_info["code"])
    key_events = parse_key_events(summary, team_id_to_code)

    game_info = summary.get("gameInfo") or {}
    venue_obj = game_info.get("venue") or {}
    venue = str(venue_obj.get("fullName") or game_summary.get("venue") or "").strip()
    attendance = game_info.get("attendance")

    detail_obj: dict[str, Any] = {
        "eventId": game_summary["eventId"],
        "league": game_summary["league"],
        "league_key": game_summary["league_key"],
        "league_name": game_summary["league_name"],
        "league_logo_url": logo_light,
        "league_logo_dark_url": logo_dark,
        "updatedAt": updated_at,
        "timezone": "Asia/Jakarta",
        "status": game_summary["status"],
        "statusText": game_summary["statusText"],
        "matchClock": game_summary.get("matchClock", ""),
        "kickoffWib": game_summary["kickoffWib"],
        "kickoffIso": game_summary["kickoffIso"],
        "kickoffEpoch": game_summary["kickoffEpoch"],
        "venue": venue,
        "attendance": attendance if isinstance(attendance, int) else None,
        "round": game_summary.get("round", ""),
        "home": home_info,
        "away": away_info,
        "teamStats": team_stats,
        "lineups": lineups,
        "odds": odds_parsed,
        "h2h": h2h,
        "keyEvents": key_events,
    }
    for k in ("knockoutStage", "leg", "aggHome", "aggAway", "penHome", "penAway", "winnerCode", "note", "displayScore"):
        if k in game_summary:
            detail_obj[k] = game_summary[k]
    return detail_obj


def fetch_detail_task(
    game_summary: dict[str, Any],
    slug: str,
    logo_light: str,
    logo_dark: str,
    updated_at: str,
) -> tuple[str, dict[str, Any] | None]:
    event_id = game_summary["eventId"]
    data = fetch_json(SUMMARY_URL.format(slug=slug, event_id=event_id))
    if not data:
        return event_id, None
    detail = build_game_detail(game_summary, data, logo_light, logo_dark, updated_at)
    return event_id, detail


def sort_upcoming_games(games: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """LIVE first, then PRE sorted chronologically ascending by kickoffEpoch (WIB)."""
    return sorted(
        games,
        key=lambda g: (
            0 if g["status"] == "LIVE" else 1,
            g["kickoffEpoch"] if g["kickoffEpoch"] > 0 else 10**12,
            g["eventId"],
        ),
    )


def sort_recent_results(games: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """FINAL games sorted newest first."""
    return sorted(
        games,
        key=lambda g: (-g["kickoffEpoch"], g["eventId"]),
    )


def _build_knockout_ties(stage_key: str, events: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Group leg-1 and leg-2 events between the same club pair into a single bracket tie."""
    grouped: dict[tuple[str, ...], list[dict[str, Any]]] = {}
    for ev in events:
        h_code = (ev.get("home") or {}).get("code") or ""
        a_code = (ev.get("away") or {}).get("code") or ""
        pair_key = tuple(sorted([h_code, a_code])) if (h_code and a_code) else (ev["eventId"],)
        grouped.setdefault(pair_key, []).append(ev)

    ties: list[dict[str, Any]] = []
    for idx, (pair_key, leg_events) in enumerate(
        sorted(grouped.items(), key=lambda kv: min(e.get("kickoffEpoch") or 0 for e in kv[1])),
        start=1,
    ):
        leg_events.sort(key=lambda e: (e.get("leg") or 9, e.get("kickoffEpoch") or 0, e["eventId"]))
        # Anchor team order on the latest leg (or first leg if only one)
        anchor = leg_events[-1]
        home_team = dict(anchor["home"])
        away_team = dict(anchor["away"])
        h_code = home_team["code"]
        a_code = away_team["code"]

        is_final = stage_key == "final"
        is_two_leg = not is_final and (len(leg_events) > 1 or any(e.get("leg") is not None for e in leg_events))

        agg_home = anchor.get("aggHome")
        agg_away = anchor.get("aggAway")
        pen_home = anchor.get("penHome")
        pen_away = anchor.get("penAway")
        winner_code = anchor.get("winnerCode") or ""
        note_text = anchor.get("note") or ""

        legs_out: list[dict[str, Any]] = []
        calc_h = 0
        calc_a = 0
        played_legs = 0
        for leg_ev in leg_events:
            lh = leg_ev["home"]
            la = leg_ev["away"]
            if leg_ev["status"] in ("LIVE", "FINAL"):
                played_legs += 1
                hs_i = _opt_int_score(lh.get("score"))
                as_i = _opt_int_score(la.get("score"))
                if hs_i is not None and as_i is not None:
                    if lh["code"] == h_code:
                        calc_h += hs_i
                        calc_a += as_i
                    else:
                        calc_h += as_i
                        calc_a += hs_i
            if pen_home is None and leg_ev.get("penHome") is not None:
                if lh["code"] == h_code:
                    pen_home = leg_ev.get("penHome")
                    pen_away = leg_ev.get("penAway")
                else:
                    pen_home = leg_ev.get("penAway")
                    pen_away = leg_ev.get("penHome")
            if not winner_code and leg_ev.get("winnerCode"):
                winner_code = leg_ev["winnerCode"]
            if not note_text and leg_ev.get("note"):
                note_text = leg_ev["note"]
            legs_out.append({
                "eventId": leg_ev["eventId"],
                "leg": leg_ev.get("leg"),
                "homeCode": lh["code"],
                "awayCode": la["code"],
                "homeScore": lh["score"],
                "awayScore": la["score"],
                "status": leg_ev["status"],
                "statusText": leg_ev["statusText"],
                "kickoffWib": leg_ev["kickoffWib"],
            })

        if is_two_leg and played_legs > 0 and (agg_home is None or agg_away is None):
            agg_home = calc_h
            agg_away = calc_a

        statuses = {e["status"] for e in leg_events}
        if "LIVE" in statuses:
            tie_status = "LIVE"
        elif winner_code or (statuses == {"FINAL"} and (not is_two_leg or len(leg_events) >= 2)):
            tie_status = "FINAL"
        elif "FINAL" in statuses:
            tie_status = "IN_PROGRESS"
        else:
            tie_status = "PRE"

        display_score = format_knockout_display_score(
            home_team["score"] if tie_status != "PRE" else None,
            away_team["score"] if tie_status != "PRE" else None,
            agg_home,
            agg_away,
            pen_home,
            pen_away,
            is_two_leg,
        )

        ties.append({
            "tieId": f"{stage_key}_{idx}_{h_code}_{a_code}",
            "eventId": anchor["eventId"],
            "round": stage_key,
            "slot": idx,
            "home": home_team,
            "away": away_team,
            "isTwoLeg": is_two_leg,
            "aggHome": agg_home,
            "aggAway": agg_away,
            "penHome": pen_home,
            "penAway": pen_away,
            "displayScore": display_score,
            "status": tie_status,
            "statusText": anchor.get("statusText", ""),
            "winnerCode": winner_code or None,
            "note": note_text or None,
            "kickoffWib": anchor.get("kickoffWib", ""),
            "legs": legs_out,
        })
    return ties


def build_ucl_knockout_payload(
    all_events: list[dict[str, Any]],
    logo_light: str,
    logo_dark: str,
    updated_at: str,
) -> dict[str, Any]:
    buckets: dict[str, list[dict[str, Any]]] = {
        "knockout-round-playoffs": [],
        "round-of-16": [],
        "quarterfinals": [],
        "semifinals": [],
        "final": [],
    }
    for ev in all_events:
        st = ev.get("knockoutStage") or ""
        if st in buckets:
            buckets[st].append(ev)

    playoffs = _build_knockout_ties("knockout-round-playoffs", buckets["knockout-round-playoffs"])
    r16 = _build_knockout_ties("round-of-16", buckets["round-of-16"])
    qf = _build_knockout_ties("quarterfinals", buckets["quarterfinals"])
    sf = _build_knockout_ties("semifinals", buckets["semifinals"])
    final = _build_knockout_ties("final", buckets["final"])

    has_r16_plus = bool(r16 or qf or sf or final)
    if final:
        stage = "final"
    elif sf:
        stage = "semifinals"
    elif qf:
        stage = "quarterfinals"
    elif r16:
        stage = "round-of-16"
    elif playoffs:
        stage = "knockout-round-playoffs"
    else:
        stage = "league-phase"

    if has_r16_plus:
        msg = "Bracket fase gugur UEFA Champions League aktif."
    elif playoffs:
        msg = "Playoff fase gugur berlangsung. Bracket utama 16 Besar aktif setelah drawing R16."
    else:
        msg = "Masih League Phase. Bracket fase gugur aktif mulai babak 16 Besar (Round of 16)."

    return {
        "league": "uefa.champions",
        "league_key": "ucl",
        "league_name": "UEFA Champions League",
        "league_logo_url": logo_light,
        "league_logo_dark_url": logo_dark,
        "updatedAt": updated_at,
        "season": SEASON_LABEL,
        "stage": stage,
        "active": has_r16_plus,
        "hasPlayoffs": bool(playoffs),
        "message": msg,
        "rounds": {
            "playoffs": playoffs,
            "roundOf16": r16,
            "quarterFinals": qf,
            "semiFinals": sf,
            "final": final,
        },
    }


def process_league(league_key: str, cfg: dict[str, Any], updated_at: str, skip_details: bool) -> dict[str, Any]:
    slug = cfg["slug"]
    schedule_path = ROOT_DIR / f"football_{league_key}_schedule.json"
    standings_path = ROOT_DIR / f"football_{league_key}_standings.json"

    logo_light, logo_dark, all_events = fetch_scoreboard_window(league_key, cfg)
    if not all_events:
        cached = load_json_safe(schedule_path)
        if cached:
            print(f"[WARN] No events fetched for {league_key}; keeping cached {schedule_path.name}")
            if league_key == "ucl" and not UCL_KNOCKOUT_FILE.exists():
                write_json(UCL_KNOCKOUT_FILE, build_ucl_knockout_payload([], logo_light, logo_dark, updated_at))
            return {"league": league_key, "games": len(cached.get("games", [])), "recent": len(cached.get("recentResults", [])), "details": 0}

    upcoming = sort_upcoming_games([e for e in all_events if e["status"] in ("LIVE", "PRE")])[:MAX_UPCOMING_GAMES]
    recent = sort_recent_results([e for e in all_events if e["status"] == "FINAL"])[:MAX_RECENT_RESULTS]

    # Pick games for detail fetch: LIVE + nearest upcoming + newest recent
    detail_candidates: list[dict[str, Any]] = []
    seen_ids: set[str] = set()
    half = max(4, MAX_DETAIL_PER_LEAGUE // 2)
    for g in upcoming[:half] + recent[:half]:
        if g["eventId"] not in seen_ids:
            seen_ids.add(g["eventId"])
            detail_candidates.append(g)
    detail_candidates = detail_candidates[:MAX_DETAIL_PER_LEAGUE]

    details_written = 0
    if not skip_details and detail_candidates:
        FOOTBALL_GAMES_DIR.mkdir(parents=True, exist_ok=True)
        with ThreadPoolExecutor(max_workers=min(WORKERS, len(detail_candidates))) as pool:
            futures = {
                pool.submit(fetch_detail_task, g, slug, logo_light, logo_dark, updated_at): g
                for g in detail_candidates
            }
            for fut in as_completed(futures):
                g = futures[fut]
                event_id, detail = fut.result()
                if detail is not None:
                    g["hasOdds"] = g["hasOdds"] or (detail.get("odds") is not None)
                    g["hasLineup"] = bool((detail.get("lineups") or {}).get("available"))
                    write_json(FOOTBALL_GAMES_DIR / f"{event_id}.json", detail, compact=True)
                    details_written += 1

    schedule_payload = {
        "league": slug,
        "league_key": league_key,
        "league_name": cfg["name"],
        "league_logo_url": logo_light,
        "league_logo_dark_url": logo_dark,
        "updatedAt": updated_at,
        "timezone": "Asia/Jakarta",
        "season": SEASON_LABEL,
        "totalUpcoming": len(upcoming),
        "totalRecent": len(recent),
        "games": upcoming,
        "recentResults": recent,
    }
    write_json(schedule_path, schedule_payload)

    if league_key == "ucl":
        knockout_payload = build_ucl_knockout_payload(all_events, logo_light, logo_dark, updated_at)
        write_json(UCL_KNOCKOUT_FILE, knockout_payload)

    standings_payload = fetch_standings(league_key, cfg, logo_light, logo_dark, updated_at)
    if standings_payload and standings_payload.get("groups"):
        write_json(standings_path, standings_payload)
    elif not standings_path.exists():
        # Create empty safe structure if no cache exists yet
        write_json(
            standings_path,
            {
                "league": slug,
                "league_key": league_key,
                "league_name": cfg["name"],
                "league_logo_url": logo_light,
                "league_logo_dark_url": logo_dark,
                "updatedAt": updated_at,
                "season": SEASON_LABEL,
                "groups": [],
            },
        )

    return {
        "league": league_key,
        "upcoming": len(upcoming),
        "recent": len(recent),
        "details": details_written,
        "standings_groups": len(standings_payload["groups"]) if standings_payload else 0,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Fetch Football (EPL, Serie A, UCL) feeds in WIB.")
    parser.add_argument("--leagues", default="epl,seriea,ucl", help="Comma-separated league keys")
    parser.add_argument("--skip-details", action="store_true", help="Skip fetching match detail summaries")
    args = parser.parse_args()

    now_wib = datetime.now(WIB)
    updated_at = now_wib.strftime("%Y-%m-%d %H:%M WIB")
    selected = [k.strip().lower() for k in args.leagues.split(",") if k.strip().lower() in LEAGUES]

    for key in selected:
        stats = process_league(key, LEAGUES[key], updated_at, skip_details=args.skip_details)
        print(f"[OK] {key}: {json.dumps(stats)}")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
