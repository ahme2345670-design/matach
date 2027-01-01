#!/usr/bin/env python3
"""Publish today's Egyptian lineups from yallakora.com to data/lineups-eg.json.

The app only trusts an Egyptian lineup that comes from here; 365scores stays the
source for everything else (scores, stats, events, non-Egyptian lineups).

Yallakora prints a club's published XI inside the match commentary as prose:

    تشكيل الأهلي : حراسة المرمى: محمد الشناوي . خط الدفاع: احمد عيد وهادي رياض
    ... خط الوسط: ... خط الهجوم: ...
    ويجلس على دكة البدلاء: ...

This script walks today's Egyptian fixtures, reads that text for each side, and
writes a small JSON keyed by kickoff time + team names so the app can match a
fixture. Anything it cannot read confidently is left out: no guess, ever.
"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone

UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
MATCH_CENTER = "https://www.yallakora.com/matches-center"
EGYPT_COMPETITIONS = {"3031", "3066", "3067"}  # الدوري المصري, كأس مصر, السوبر المصري
CAIRO = timezone(timedelta(hours=2))
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "lineups-eg.json")
MAX_MATCHES = 14

AR_MONTHS = {
    "يناير": 1, "فبراير": 2, "مارس": 3, "أبريل": 4, "ابريل": 4, "مايو": 5, "يونيو": 6,
    "يوليو": 7, "أغسطس": 8, "اغسطس": 8, "سبتمبر": 9, "أكتوبر": 10, "اكتوبر": 10,
    "نوفمبر": 11, "ديسمبر": 12,
}
LABELS = [("gk", "حراسة المرمى"), ("def", "خط الدفاع"), ("mid", "خط الوسط"), ("att", "خط الهجوم")]
LABEL_RE = "|".join(lab for _, lab in LABELS)


def get(url, timeout=25):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "ar,en;q=0.8"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        raw = r.read()
    return raw.decode("utf-8", "replace")


def text_of(html):
    html = re.sub(r"<script.*?</script>", " ", html, flags=re.S | re.I)
    html = re.sub(r"<style.*?</style>", " ", html, flags=re.S | re.I)
    html = re.sub(r"<[^>]+>", " ", html)
    return re.sub(r"\s+", " ", html.replace("&nbsp;", " ")).strip()


def split_names(seg):
    seg = seg.replace("،", " - ").replace("؛", " - ")
    parts = re.split(r"\s*[-–]\s*|\s+و(?=\S)", seg)
    out = []
    for p in parts:
        p = re.sub(r"[\s.٫]+$", "", re.sub(r"^[\s.]+", "", p)).strip()
        p = re.sub(r"\s+", " ", p)
        if len(p) >= 3 and not re.fullmatch(r"[\d\s.]+", p):
            out.append(p)
    return out


def parse_lineup(text):
    """Pull one club's XI out of the commentary prose. None when the shape is off."""
    t = re.sub(r"\s+", " ", text)
    m = re.search(r"تشكيل\s+(.{2,40}?)\s*[:：]?\s*حراسة\s*المرمى\s*[:：]?", t)
    if not m:
        return None
    team = m.group(1).strip(" :：.-")
    start = t.find("حراسة المرمى", m.start())
    if start < 0:
        return None
    rest = re.split(r"ويجلس|دكة\s*بدلاء|بدلاء", t[start:])[0]
    out = {"gk": [], "def": [], "mid": [], "att": [], "bench": []}
    for key, lab in LABELS:
        mm = re.search(lab + r"\s*[:：]?\s*(.*?)(?=(?:" + LABEL_RE + r")\s*[:：]?|$)", rest)
        if mm:
            out[key] = split_names(mm.group(1))
    bm = re.search(r"(?:ويجلس على دكة البدلاء|دكة\s*بدلاء[^:：]*)\s*[:：]?\s*(.+)", t)
    if bm:
        out["bench"] = split_names(bm.group(1))
    xi = out["gk"] + out["def"] + out["mid"] + out["att"]
    if not (1 <= len(out["gk"]) <= 2) or len(xi) < 9:
        return None
    out["xi_count"] = len(xi)
    return {"team": team, "lineup": out}


def parse_kickoff(text):
    m = re.search(r"(\d{1,2})\s+([^\s\d]{3,12})\s+(\d{4})\s+(\d{1,2}):(\d{2})", text)
    if not m:
        return None
    day, mon, year, hh, mm = m.groups()
    month = AR_MONTHS.get(mon)
    if not month:
        return None
    try:
        return datetime(int(year), month, int(day), int(hh), int(mm), tzinfo=CAIRO)
    except ValueError:
        return None


def page_teams(html):
    out = []
    for side in ("teamA", "teamB"):
        m = re.search(r'class="team ' + side + r'[^"]*".*?<p[^>]*>(.*?)</p>', html, re.S)
        out.append(re.sub(r"\s+", " ", re.sub("<[^>]+>", "", m.group(1))).strip() if m else "")
    return out


def normalise(name):
    s = name.replace("أ", "ا").replace("إ", "ا").replace("آ", "ا").replace("ى", "ي").replace("ة", "ه")
    s = re.sub(r"[^\w\s]", " ", s)
    tokens = [t for t in s.split() if len(t) > 1 and t not in ("نادي", "فريق", "منتخب", "club", "sc")]
    return tokens


def same_team(a, b):
    ta, tb = set(normalise(a)), set(normalise(b))
    if not ta or not tb:
        return False
    inter = ta & tb
    return len(inter) / min(len(ta), len(tb)) >= 0.5


def match_links(html):
    ids, seen = [], set()
    for m in re.finditer(r'href="(?:https://www\.yallakora\.com)?/([a-z\-]+)/(\d+)/match/(\d+)/[^"]*"', html):
        slug, comp, mid = m.groups()
        if comp in EGYPT_COMPETITIONS and mid not in seen:
            seen.add(mid)
            ids.append((mid, comp, slug))
    return ids


def main():
    errors = []
    try:
        listing = get(MATCH_CENTER)
    except Exception as exc:  # noqa: BLE001
        print("match center failed: %s" % exc, file=sys.stderr)
        return 1
    links = match_links(listing)[:MAX_MATCHES]
    matches = []
    for mid, comp, slug in links:
        url = "https://www.yallakora.com/%s/%s/match/%s/x" % (slug, comp, mid)
        try:
            html = get(url)
        except Exception as exc:  # noqa: BLE001
            errors.append({"match": mid, "error": str(exc)[:120]})
            continue
        text = text_of(html)
        kickoff = parse_kickoff(text)
        home, away = page_teams(html)
        if not kickoff or not home or not away:
            errors.append({"match": mid, "error": "no kickoff/teams"})
            continue
        sides = {}
        for para in re.findall(r"<p class=\"description\">(.*?)</p>", html, re.S):
            parsed = parse_lineup(text_of(para))
            if not parsed:
                continue
            team = parsed["team"]
            if same_team(team, home) and "home" not in sides:
                sides["home"] = parsed["lineup"]
            elif same_team(team, away) and "away" not in sides:
                sides["away"] = parsed["lineup"]
        if not sides:
            continue
        matches.append({
            "yk_id": mid,
            "competition_id": comp,
            "url": url,
            "kickoff": kickoff.isoformat(),
            "home": home,
            "away": away,
            "lineups": sides,
        })
        time.sleep(1)
    doc = {
        "source": "yallakora.com",
        "generated_at": datetime.now(CAIRO).replace(microsecond=0).isoformat(),
        "count": len(matches),
        "matches": matches,
    }
    if errors:
        doc["errors"] = errors[:10]
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, indent=1)
    print("wrote %s: %d matches with a lineup (%d links seen)" % (OUT, len(matches), len(links)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
