#!/usr/bin/env python3
"""Build data/extras.json for the الماتش app.

Two things the browser cannot fetch itself (no CORS):
  1. FilGoal match pages -> Arabic TV channel + commentator per match.
  2. 365scores magazine articles -> full article text for the in-app reader.

This runs in GitHub Actions and commits the result into the repo, so the app
reads it same-origin. Nothing is guessed: a match is only included when both
team names match exactly (after normalisation) and the match is in today's or
tomorrow's fixture list on both sides.
"""
import concurrent.futures
import datetime
import json
import os
import re
import sys
import urllib.parse
import urllib.request

UA = {"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122 Safari/537.36"}
Q = "appTypeId=5&langId=27&timezoneName=Africa/Cairo&userCountryId=5"
API = "https://webws.365scores.com/web/"
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "extras.json")


def get(url, timeout=25):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read().decode("utf-8", "ignore")


def norm(s):
    s = (s or "").strip()
    s = re.sub(r"[\u064B-\u0652\u0670\u0640]", "", s)
    s = s.replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
    s = s.replace("ى", "ي").replace("ة", "ه").replace("ؤ", "و").replace("ئ", "ي")
    s = re.sub(r"\s+", " ", s)
    return s.lower()


# ---------------------------------------------------------------- 365 fixtures
def games_365():
    out = []
    today = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=2)))
    for delta in (-1, 0, 1):
        d = (today + datetime.timedelta(days=delta)).strftime("%d/%m/%Y")
        url = (API + "games/allscores/?" + Q + "&sports=1&startDate="
               + urllib.parse.quote(d) + "&endDate=" + urllib.parse.quote(d))
        try:
            payload = json.loads(get(url))
        except Exception as e:
            print("365 list failed for", d, e, file=sys.stderr)
            continue
        for g in payload.get("games") or []:
            home = (g.get("homeCompetitor") or {})
            away = (g.get("awayCompetitor") or {})
            if not home.get("name") or not away.get("name"):
                continue
            out.append({
                "id": g.get("id"),
                "home": home.get("name"),
                "away": away.get("name"),
                "start": g.get("startTime"),
                "comp": g.get("competitionDisplayName"),
            })
    return out


# ---------------------------------------------------------------- FilGoal side
FG_LIST = "https://www.filgoal.com/matches"
FG_MATCH = "https://www.filgoal.com"


def filgoal_links():
    """Return [(id, slug)] for today's matches."""
    try:
        html = get(FG_LIST, timeout=30)
    except Exception as e:
        print("filgoal list failed", e, file=sys.stderr)
        return []
    seen = {}
    for mid, slug in re.findall(r'href="/matches/(\d+)/([^"]+)"', html):
        seen[int(mid)] = urllib.parse.unquote(slug)
    return list(seen.items())


def fg_page(mid, slug):
    url = FG_MATCH + "/matches/%d/%s" % (mid, urllib.parse.quote(slug))
    try:
        html = get(url, timeout=30)
    except Exception as e:
        print("filgoal page failed", mid, e, file=sys.stderr)
        return None
    i = html.find('"MatchId":%d' % mid)
    if i < 0:
        return None
    seg = html[max(0, i - 4000): i + 6000]
    def field(name):
        m = re.search(r'"%s":\s*("(?:[^"\\]|\\.)*")' % name, seg)
        if not m:
            return ""
        try:
            return json.loads(m.group(1))
        except Exception:
            return ""
    tv = re.search(r'"TvCoverage":\s*(\[.*?\]|null)', seg)
    channel = commenter = ""
    if tv and tv.group(1) not in ("null", "[]"):
        try:
            cov = json.loads(tv.group(1))
            if cov:
                channel = (cov[0].get("TvChannelName") or "").strip()
                commenter = (cov[0].get("CommenterName") or "").strip()
        except Exception:
            pass
    return {
        "id": mid,
        "home": field("HomeTeamName"),
        "away": field("AwayTeamName"),
        "channel": channel,
        "commentator": commenter,
        "comp": field("ChampionshipName"),
        "stadium": field("StadiumName"),
    }


# -------------------------------------------------------------------- articles
def news_365():
    """Newest first, deduped, so the items the app actually shows get text."""
    items = {}
    for comp in ("", "7", "11", "17", "25", "35", "552", "649"):
        url = API + "news/?" + Q + (("&competitions=" + comp) if comp else "")
        try:
            payload = json.loads(get(url))
        except Exception:
            continue
        for n in payload.get("news") or []:
            u = n.get("url") or ""
            if "/news/magazine/" not in u:
                continue
            path = urllib.parse.urlparse(u).path.rstrip("/")
            slug = urllib.parse.unquote(path.rsplit("/", 1)[-1])
            if not slug:
                continue
            date = n.get("publishDate") or ""
            if slug not in items or date > items[slug][0]:
                items[slug] = (date, n.get("id"))
    ordered = sorted(items.items(), key=lambda kv: kv[1][0], reverse=True)
    return [slug for slug, _ in ordered]


def article(slug):
    api = ("https://www.365scores.com/ar/news/magazine/wp-json/wp/v2/posts"
           "?per_page=1&_fields=content,title&slug=" + urllib.parse.quote(slug))
    try:
        arr = json.loads(get(api, timeout=30))
    except Exception as e:
        print("article failed", slug[:30], e, file=sys.stderr)
        return slug, None
    if not arr:
        return slug, None
    html = ((arr[0].get("content") or {}).get("rendered") or "").strip()
    if len(re.sub(r"<[^>]+>", "", html)) < 200:
        return slug, None
    return slug, html


def main():
    g365 = games_365()
    print("365 fixtures:", len(g365))

    by_pair = {}
    for g in g365:
        by_pair[(norm(g["home"]), norm(g["away"]))] = g

    links = filgoal_links()
    print("filgoal links:", len(links))

    # cheap pre-filter: only fetch pages whose slug mentions one of our team names
    names = set()
    for g in g365:
        names.add(norm(g["home"]))
        names.add(norm(g["away"]))
    cand = []
    for mid, slug in links:
        s = norm(urllib.parse.unquote(slug)).replace("-", " ")
        if any(n and n in s for n in names):
            cand.append((mid, slug))
    print("candidates:", len(cand))

    matches = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as ex:
        for res in ex.map(lambda p: fg_page(*p), cand[:80]):
            if not res:
                continue
            h, a = norm(res["home"]), norm(res["away"])
            g = by_pair.get((h, a)) or by_pair.get((a, h))
            if not g:
                continue
            if not (res["channel"] or res["commentator"]):
                continue
            entry = {}
            if res["channel"]:
                entry["channel"] = res["channel"]
            if res["commentator"]:
                entry["commentator"] = res["commentator"]
            entry["fg"] = res["id"]
            matches[str(g["id"])] = entry
    print("matched with tv data:", len(matches))

    slugs = news_365()
    print("news slugs:", len(slugs))
    articles = {}
    cap = 60
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as ex:
        for slug, html in ex.map(article, slugs[:cap]):
            if html:
                articles[slug] = html
    print("articles:", len(articles), "of", min(cap, len(slugs)))

    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    base = os.path.dirname(OUT)
    os.makedirs(base, exist_ok=True)
    tv = {"updated": stamp, "matches": matches}
    with open(os.path.join(base, "tv.json"), "w", encoding="utf-8") as f:
        json.dump(tv, f, ensure_ascii=False, separators=(",", ":"))
    art = {"updated": stamp, "articles": articles}
    with open(os.path.join(base, "articles.json"), "w", encoding="utf-8") as f:
        json.dump(art, f, ensure_ascii=False, separators=(",", ":"))
    print("wrote tv.json", os.path.getsize(os.path.join(base, "tv.json")),
          "articles.json", os.path.getsize(os.path.join(base, "articles.json")))


if __name__ == "__main__":
    main()
