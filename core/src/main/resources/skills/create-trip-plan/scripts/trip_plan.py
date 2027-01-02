#!/usr/bin/env python3
"""
trip_plan.py: a trip of several flights, compared in every allowed order. The model searches the prices; this script says which search is next,
builds every order, adds up the totals, checks the nights and writes the plan. Python 3 standard library only.

  days     --from LIS --first GIG --last GRU --to LIS --nights 20 --earliest D --latest D    the days the trip can leave, and the two calendars to ask
           ... --out "2027-05-06..2027-05-14 331, 2027-05-15 375" --back "2027-05-27 328, ..."   the best 3 days by both prices
  init     --stops "Buenos Aires EZE 3, Rio de Janeiro GIG 3" --start OPO,LIS --end OPO,LIS --depart 2027-05-10[,2027-05-17] [...]   the trip (prices already found are kept)
  next                                       the searches that are still missing
  add      --leg "GIG EZE 2027-05-14" --option "23, 0, 1h20m, Airline B, 06:55, 08:15" [--option ...]    what a search found
  add      --leg "GIG FLN 2027-05-17" --none nonstop      no nonstop flight: the next search allows one stop
  add      --leg "GIG FLN 2027-05-17" --none "why"        nothing found: a gap, and no plan uses this flight
  compare                                    every order with its total, best first (COMPARE_OK=yes)
  title    --plan 1                          a title that is not taken, and where its note will be (TITLE=, FOLDER=, NOTE_PATH=)
  write    --plan 1 --out NOTE.md            write the plan into the note, or update it: properties, ticked boxes and "## My notes" are kept
  check                                      every flight and the total are in the note (PLAN_VALID=yes)

The trip stays in its file, so a later change (fewer nights, another day) searches only the flights that changed.

An option is: price, stops, duration, airline, departure HH:MM, arrival HH:MM (+1 when it lands the next day) and, when Skiplagged names one, the type ("virtual interline").
"""

import argparse
import itertools
import json
import os
import re
import sys
from datetime import date, datetime, timedelta

DEFAULT_DATA = os.path.expanduser("~/.config/arcana/trip_plan.json")
CONNECTION = 180  # minutes wanted between two flights of one day: the tickets are separate
MAX_SEARCHES = 30
MAX_DAYS = 3  # departure days priced in full
APART = 3  # days between two of them: neighbours cost nearly the same
FOLDER = "Research/Travel/Plans"  # where the plans are in the vault
DAY = 1440


def vault():
    """The vault of Arcana's settings, or "" when there is none."""
    try:
        with open(os.environ.get("ARCANA_CONFIG") or os.path.expanduser("~/.config/arcana/config.json"), encoding="utf-8") as f:
            path = json.load(f).get("vaultPath") or ""
    except (OSError, ValueError):
        path = ""
    return os.path.expanduser(path or os.environ.get("ARCANA_VAULT") or "")


def today():
    return date.fromisoformat(os.environ["TRIP_PLAN_TODAY"]) if os.environ.get("TRIP_PLAN_TODAY") else datetime.now().date()


def fail(message):
    print(f"FIX: {message}")
    sys.exit(1)


def a_date(text, what):
    try:
        return datetime.strptime(text, "%Y-%m-%d").date()
    except (TypeError, ValueError):
        fail(f"{what} must be a date as YYYY-MM-DD, got {text!r}")


def codes(text, what):
    out = [c.strip().upper() for c in (text or "").split(",") if c.strip()]
    for c in out:
        if not re.fullmatch(r"[A-Z]{3}", c):
            fail(f"{what}: {c!r} is not an airport code of 3 letters")
    return list(dict.fromkeys(out))


def load(path):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        fail(f"cannot read the trip ({e}): run init first")


def save(path, trip):
    with open(path, "w", encoding="utf-8") as f:
        json.dump(trip, f, ensure_ascii=False, indent=1)


def key(a, b, day):
    return f"{a} {b} {day}"


def orders(trip):
    """Every order of the stops: the flexible ones swap among their own places, the others stay where they are."""
    stops = trip["stops"]
    places = [i for i, s in enumerate(stops) if s["code"] in trip["flexible"]]
    out = []
    for perm in itertools.permutations(places):
        row = list(stops)
        for where, which in zip(places, perm):
            row[where] = stops[which]
        out.append(row)
    return out


def route(p):
    return [s["code"] for s in p["order"]], p["start"], p["end"]


def plans(trip):
    """Every plan. The first departure day gets every order; the other days get only the route that won on it, once it is priced, so that they cost few searches."""
    first, others = trip["departs"][0], trip["departs"][1:]
    out = day_plans(trip, first)
    if others and not unsettled(trip, out):
        good, _ = rank(trip, out)
        for day in others if good else []:
            out = out + [p for p in day_plans(trip, day) if route(p) == route(good[0])]
    return out


def day_plans(trip, depart):
    """Every plan that leaves on one day, as a list of flights (from, to, day). A start or an end that is not home gets the flight between it and home, on a day that connects."""
    home, out = trip.get("home"), []
    for row in orders(trip):
        for start in trip["start"]:
            for end in trip["end"]:
                day, legs, here = date.fromisoformat(depart), [], start
                for i, s in enumerate(row):
                    legs.append((here, s["code"], day.isoformat()))
                    day += timedelta(days=s["nights"] + (trip["outbound_days"] if i == 0 else 0))
                    here = s["code"]
                legs.append((here, end, day.isoformat()))
                p = {"order": row, "start": start, "end": end, "legs": legs, "feeders": {}, "again": set()}
                if home and home != start:
                    legs.insert(0, feeder(trip, p, legs[0], home, start, "out"))
                if home and home != end:
                    legs.append(feeder(trip, p, legs[-1], end, home, "back"))
                out.append(p)
    return out


def leaves(leg, o):
    """Takeoff in minutes on one scale for all days. Two flights are only compared at the airport they share, so local time is right."""
    return date.fromisoformat(leg[2]).toordinal() * DAY + clock(o["depart"])


def lands(leg, o):
    return (date.fromisoformat(leg[2]).toordinal() + o["plus"]) * DAY + clock(o["arrive"])


def connects(leg, o, next_leg, next_o):
    return lands(leg, o) + CONNECTION <= leaves(next_leg, next_o)


def feeder(trip, p, main, a, b, way):
    """The flight between home and the long flight [main]: on the same day when one connects, else the day before (way out) or the day after (way back).
    Notes in the plan the time it must keep to, and whether a search made without that time has to be made again."""
    found, day = pick(trip, key(*main)), date.fromisoformat(main[2])
    if not found:
        return a, b, day.isoformat()
    long = found[0]
    if way == "back":
        edge, day = lands(main, long) + CONNECTION, day + timedelta(days=long["plus"])
    else:
        edge = leaves(main, long) - CONNECTION
    for other in (day, day + timedelta(days=1 if way == "back" else -1)):
        if other != day and (other < today() or way == "out" and trip.get("earliest", "") > other.isoformat() or way == "back" and "" < trip.get("latest", "") < other.isoformat()):
            continue
        bound, leg = edge - other.toordinal() * DAY, (a, b, other.isoformat())
        if bound >= DAY and way == "back" or bound <= 0 and way == "out":
            continue  # no time of that day is left
        flight, k = trip["flights"].get(key(*leg), {}), key(*leg)
        p["feeders"][k] = (way, max(bound, 0))
        if not priced(trip, k) or any(connects(main, long, leg, o) if way == "back" else connects(leg, o, main, long) for o in pick(trip, k)):
            return leg
        asked = flight.get("bound")
        if not flight.get("gap") and (asked is None or (asked > bound if way == "back" else asked < bound)):
            p["again"].add(k)
            return leg
    return a, b, day.isoformat()


def needed(trip, all_plans=None):
    """Every flight some plan uses, in the order of travel; the ones between home and a long flight last, because the long one says when they must leave."""
    seen = {}
    for p in all_plans or plans(trip):
        for a, b, d in p["legs"]:
            seen.setdefault(key(a, b, d), (trip.get("home") in (a, b) and {a, b} <= {trip["home"], *trip["start"], *trip["end"]}, d, a, b))
    return [k for k, _ in sorted(seen.items(), key=lambda kv: kv[1])]


def priced(trip, k):
    return bool(trip["flights"].get(k, {}).get("options") or trip["flights"].get(k, {}).get("gap"))


def unsettled(trip, all_plans):
    """The flights still to search: without a price, or priced before the time they must keep to was known."""
    again = set().union(*(p["again"] for p in all_plans))
    return [k for k in needed(trip, all_plans) if not priced(trip, k) or k in again]


def missing(trip):
    return unsettled(trip, plans(trip))


def time_of(trip, k):
    """(way, minutes) a flight between home and a long one must keep to: the widest of all plans, each plan checks its own. None for other flights."""
    bounds = [p["feeders"][k] for p in plans(trip) if k in p["feeders"]]
    if not bounds:
        return None
    return bounds[0][0], (min if bounds[0][0] == "back" else max)(m for _, m in bounds)


def search_args(trip, k):
    a, b, d = k.split(" ")
    args = {"origin": a, "destination": b, "departureDate": d, "sort": "price", "limit": 4, "currency": trip["currency"], "includeHiddenCity": False}
    if trip["adults"] != 1:
        args["adults"] = trip["adults"]
    if trip["nonstop"] != "any":
        args["maxStops"] = "one" if trip["flights"].get(k, {}).get("no_nonstop") else "none"
    time = time_of(trip, k)
    if time:
        args["limit"] = 10
        if time[0] == "back" and time[1] > 0:
            args["departureTimeEarliest"] = time[1]
        if time[0] == "out" and time[1] < DAY:
            args["arrivalTimeLatest"] = time[1]
    return json.dumps(args)


def say_next(trip, first=""):
    left = sorted(missing(trip), key=lambda k: k != first)  # a flight just asked again with one stop comes first
    print(f"LEFT={len(left)}")
    if not left:
        print("LEGS_PRICED=yes")
        print("NEXT: run this script with compare")
        return
    print(f"NEXT: call mcp__skiplagged__sk_flights_search with {search_args(trip, left[0])}")
    print(f"LEG={left[0]}")
    time = time_of(trip, left[0])
    if time and (time[1] > 0 if time[0] == "back" else time[1] < DAY):
        what = "leave at {} or later" if time[0] == "back" else "land by {}"
        print(f"This flight must {what.format(f'{time[1] // 60:02d}:{time[1] % 60:02d}')} to connect: record every row. No such flight: --none \"no connection\", and the script tries the day {'after' if time[0] == 'back' else 'before'}")
    if len(left) > 1:
        print("After that: " + "; ".join(left[1:6]) + (f"; and {len(left) - 6} more" if len(left) > 6 else ""))


def day_prices(text, what):
    """{day: price} from "2027-05-06..2027-05-14 331, 2027-05-15 375"."""
    out = {}
    for part in text.split(","):
        m = re.fullmatch(r"\s*(\d{4}-\d\d-\d\d)(?:\s*\.\.\s*(\d{4}-\d\d-\d\d))?\s*[ =:]\s*\D{0,4}(\d+(?:\.\d+)?)\s*", part)
        if not m:
            fail(f'{what}: {part.strip()!r} must be a day, or first..last day, and its price. Example: "2027-05-06..2027-05-14 331, 2027-05-15 375"')
        day, last = a_date(m[1], what), a_date(m[2] or m[1], what)
        if not 0 <= (last - day).days <= 120:
            fail(f"{what}: {part.strip()!r} ends before it starts, or is too long")
        while day <= last:
            out[day] = float(m[3])
            day += timedelta(days=1)
    return out


def best_days(total):
    """Up to MAX_DAYS days, cheapest first, at least APART days from each other. Days within 3 % count as equal (the calendar is not live): of those the one farthest from the days already taken."""
    picks = []
    while len(picks) < MAX_DAYS:
        left = [d for d in sorted(total) if all(abs((d - p).days) >= APART for p in picks)]
        if not left:
            break
        low = min(total[d] for d in left)
        equal = [d for d in left if total[d] <= low * 1.03]
        picks.append(max(equal, key=lambda d: min(abs((d - p).days) for p in picks)) if picks else min(left, key=lambda d: total[d]))
    return picks


def cmd_days(a):
    (start,), (first,), (last,), (end,) = (codes(v, n)[:1] or fail(f"{n} is needed") for v, n in ((a.start, "--from"), (a.first, "--first"), (a.last, "--last"), (a.to, "--to")))
    away = a.nights + a.outbound_days
    early = max(a_date(a.earliest, "--earliest"), today())
    late = a_date(a.latest, "--latest") - timedelta(days=away)
    if late < early:
        fail(f"{a.nights} nights do not fit between {a.earliest} and {a.latest}: fewer nights or a longer period")
    print(f"WINDOW={early}..{late} (leave), {early + timedelta(days=away)}..{late + timedelta(days=away)} (fly home)")
    if not a.out or not a.back:
        middle = early + (late - early) / 2
        for what, origin, to, day in (("--out", start, first, middle), ("--back", last, end, middle + timedelta(days=away))):
            print(f"NEXT: call mcp__skiplagged__sk_flex_departure_calendar with {json.dumps({'origin': origin, 'destination': to, 'departureDate': day.isoformat(), 'sort': 'date', 'currency': a.currency.upper()})} for {what}")
        print("Then run this command again with --out and --back added: only the days of WINDOW, equal prices in a row as first..last day")
        return
    out, back = day_prices(a.out, "--out"), day_prices(a.back, "--back")
    window = [early + timedelta(days=i) for i in range((late - early).days + 1)]
    total = {d: out[d] + back[d + timedelta(days=away)] for d in window if d in out and d + timedelta(days=away) in back}
    if not total:
        fail("no day of WINDOW has both prices: --out needs the days to leave, --back the days to fly home")
    if len(total) < len(window):
        print(f"{len(window) - len(total)} of {len(window)} days have no price in both calendars and are not compared")
    picks = best_days(total)
    for d in picks:
        home = d + timedelta(days=away)
        print(f"DAY={d} fly home {home}: {a.currency.upper()} {out[d]:,.0f} + {back[home]:,.0f} = {total[d]:,.0f}")
    print(f"All days: {min(total.values()):,.0f} to {max(total.values()):,.0f}. These prices are recent, not live: only the searches decide.")
    print("DAYS_OK=yes")
    print(f"NEXT: run init with --depart {','.join(d.isoformat() for d in picks)}")


def cmd_init(a):
    stops = []
    for part in a.stops.split(","):
        m = re.fullmatch(r"\s*(.+?)\s+([A-Za-z]{3})\s+(\d+)\s*", part)
        if not m:
            fail(f'--stops: {part.strip()!r} must be: place, airport code, nights. Example: "Buenos Aires EZE 3, Rio de Janeiro GIG 3"')
        stops.append({"name": m[1], "code": m[2].upper(), "nights": int(m[3])})
    if len({s["code"] for s in stops}) != len(stops):
        fail("--stops: every airport may be there once")
    if any(not 1 <= s["nights"] <= 90 for s in stops):
        fail("--stops: every stop needs 1 to 90 nights")
    flexible = codes(a.flexible, "--flexible")
    for c in flexible:
        if c not in {s["code"] for s in stops}:
            fail(f"--flexible: {c} is not one of the stops")
    if len(flexible) == 1:
        fail("--flexible needs two or more stops that may swap places (leave it out when the order is fixed)")
    if len(flexible) > 3:
        fail("--flexible: at most 3 stops, or there are too many searches")
    start, end, home = codes(a.start, "--start"), codes(a.end, "--end"), codes(a.home, "--home")
    if not start or not end:
        fail("--start and --end need at least one airport code")
    if len(home) > 1:
        fail("--home is one airport code")
    departs = list(dict.fromkeys(a_date(d.strip(), "--depart") for d in a.depart.split(",") if d.strip()))
    if not 1 <= len(departs) <= MAX_DAYS:
        fail(f"--depart takes 1 to {MAX_DAYS} days, separated by commas")
    nights = sum(s["nights"] for s in stops)
    if a.earliest and a.latest and len(departs) == 1 and not a.exact_day:
        room = (a_date(a.latest, "--latest") - max(a_date(a.earliest, "--earliest"), today())).days - nights - a.outbound_days
        if room >= APART:
            fail(f"the trip can leave on {room + 1} different days, and only one is given: run the days command (step 2) and use the days it prints. Add --exact-day only when the user named the day, or wants to change a plan and keep its day")
    for depart in departs:
        back = depart + timedelta(days=nights + a.outbound_days)
        if depart < today():
            fail(f"--depart {depart} is in the past")
        if a.earliest and depart < a_date(a.earliest, "--earliest"):
            fail(f"the trip leaves on {depart}, before the earliest day {a.earliest}")
        if a.latest and back > a_date(a.latest, "--latest"):
            fail(f"the trip flies home on {back}, after the latest day {a.latest}: leave earlier or take nights off a stop")
    old, note = {}, ""
    if os.path.exists(a.data):
        try:
            with open(a.data, encoding="utf-8") as f:
                before = json.load(f)
            # the same cities are the same trip: its note is updated, not written a second time
            if {s["code"] for s in before.get("stops", [])} == {s["code"] for s in stops} and os.path.exists(before.get("note", "")):
                note = before["note"]
            # prices of an earlier init of today stay, so a change of plan repeats no search
            if before.get("generated") == today().isoformat() and before.get("currency") == a.currency.upper() and before.get("adults") == a.adults:
                old = before.get("flights", {})
                if before.get("nonstop") != a.nonstop:
                    old = {k: v for k, v in old.items() if a.nonstop != "any" and any(o["stops"] == 0 for o in v.get("options", []))}
        except (OSError, ValueError):
            pass
    trip = {"generated": today().isoformat(), "request": a.request, "currency": a.currency.upper(), "adults": a.adults, "nonstop": a.nonstop, "start": start, "end": end,
            "home": home[0] if home else "", "departs": [d.isoformat() for d in departs], "earliest": a.earliest, "latest": a.latest, "outbound_days": a.outbound_days, "stops": stops, "flexible": flexible, "flights": old, "note": note}
    count = len(needed({**trip, "departs": trip["departs"][:1]})) + (len(departs) - 1) * max(len(p["legs"]) for p in day_plans(trip, trip["departs"][0]))
    if count > MAX_SEARCHES:
        fail(f"this needs {count} searches (at most {MAX_SEARCHES}): use fewer start or end airports, fewer flexible stops, or fewer days in --depart")
    save(a.data, trip)
    print("INIT_OK=yes")
    for d in departs:
        print(f"{nights} nights, leaves {d}, flies home {d + timedelta(days=nights + a.outbound_days)}")
    for row in orders(trip):
        print("ORDER=" + " > ".join(s["name"] for s in row))
    print(f"SEARCHES={count}" + (" at most: every order for the first day, then only the best route for the other days" if len(departs) > 1 else ""))
    if note:
        print(f"NOTE={note} (the plan of this trip so far: step 6 updates it)")
    say_next(trip)


def minutes(text):
    m = re.fullmatch(r"(?:(\d+)\s*h)?\s*(?:(\d+)\s*m(?:in)?)?", text.strip())
    return int(m[1] or 0) * 60 + int(m[2] or 0) if m and (m[1] or m[2]) else None


def option(text):
    f = [x.strip() for x in text.split(",")]
    example = '"23, 0, 1h20m, Airline B, 06:55, 08:15"'
    if len(f) < 6:
        fail(f"--option {text!r} needs 6 values: price, stops, duration, airline, departure, arrival. Example: {example}")
    # two airlines may be written with a comma: what is between the duration and the first time is the airline
    at = next((i for i in range(3, len(f)) if re.fullmatch(r"\d{1,2}:\d{2}", f[i])), None)
    if at is None or at < 4 or at + 1 >= len(f):
        fail(f"--option {text!r}: times are HH:MM, and the arrival may end with +1. Example: {example}")
    price = re.sub(r"[^\d.]", "", f[0])
    stops = 0 if f[1].lower().startswith("non") else int(re.sub(r"\D", "", f[1]) or -1)
    length, arrive = minutes(f[2]), re.fullmatch(r"(\d{1,2}:\d{2})\s*(?:\+(\d))?", f[at + 1])
    if not price or float(price) <= 0 or stops < 0 or length is None or not arrive:
        fail(f"--option {text!r} cannot be read. Example: {example}")
    note = ", ".join(f[at + 2:])
    if "hidden" in note.lower():
        fail("a hidden-city ticket is not used in a plan: search again with includeHiddenCity false")
    return {"price": float(price), "stops": stops, "minutes": length, "airline": " + ".join(f[3:at]), "depart": f[at].zfill(5), "arrive": arrive[1].zfill(5), "plus": int(arrive[2] or 0), "note": note}


def cmd_add(a):
    trip = load(a.data)
    parts = a.leg.upper().replace(">", " ").split()
    k = " ".join(parts)
    if k not in needed(trip) and k not in trip["flights"]:
        fail(f"no plan has the flight {a.leg!r}. Flights of this trip: {'; '.join(needed(trip))}")
    if bool(a.option) == bool(a.none):
        fail("give --option (once per flight found) or --none")
    time = time_of(trip, k)
    flight = trip["flights"].setdefault(k, {})
    if a.none:
        if a.none.strip().lower() == "nonstop" and trip["nonstop"] == "prefer":
            flight["no_nonstop"] = True
        else:
            flight["gap"] = "no nonstop flight" if a.none.strip().lower() == "nonstop" else a.none.strip()
    else:
        found = [option(o) for o in a.option]
        if trip["nonstop"] == "only" and any(o["stops"] for o in found):
            fail("this trip takes nonstop flights only: leave out the ones with stops, or --none nonstop")
        flight["options"] = found
        flight.pop("gap", None)
    if time:
        flight["bound"] = time[1]
    save(a.data, trip)
    print(f"ADDED={k}")
    say_next(trip, k)


def cmd_next(a):
    say_next(load(a.data))


def clock(text):
    h, m = text.split(":")
    return int(h) * 60 + int(m)


def pick(trip, k):
    """The flight a plan takes: a nonstop one when that is wanted and there is one, then the cheapest, then the shortest."""
    options = trip["flights"].get(k, {}).get("options") or []
    if trip["nonstop"] != "any" and any(o["stops"] == 0 for o in options):
        options = [o for o in options if o["stops"] == 0]
    return sorted(options, key=lambda o: (o["price"], o["minutes"]))


def build(trip):
    return rank(trip, plans(trip))


def rank(trip, all_plans):
    """(complete plans best first, why each other plan was left out). Every flight leaves at least CONNECTION minutes after the one before it lands: a plan that cannot do that is no plan."""
    good, left_out = [], []
    for p in all_plans:
        legs, warnings = p["legs"], []
        ranked = [pick(trip, key(*leg)) for leg in legs]
        if not all(ranked):
            left_out.append("not found: " + ", ".join(key(*leg) for leg, r in zip(legs, ranked) if not r))
            continue
        first = 1 if trip.get("home") and trip["home"] != p["start"] else 0
        chosen = [None] * first + [ranked[first][0]]
        for i in range(first + 1, len(legs)):
            chosen.append(next((o for o in ranked[i] if connects(legs[i - 1], chosen[i - 1], legs[i], o)), None))
            if not chosen[i]:
                break
        if first and chosen[-1]:
            chosen[0] = next((o for o in ranked[0] if connects(legs[0], o, legs[1], chosen[1])), None)
        if None in chosen:
            i = chosen.index(None)
            left_out.append(f"no connection: {key(*legs[i])} has no flight " + (f"that lands {CONNECTION // 60} hours before the next one leaves" if first and i == 0 else f"{CONNECTION // 60} hours after the one before it lands"))
            continue
        for i in ([0] if first else []) + ([len(legs) - 2] if trip.get("home") and trip["home"] != p["end"] else []):
            there, on = lands(legs[i], chosen[i]) // DAY, legs[i + 1][2]
            if there < date.fromisoformat(on).toordinal():
                warnings.append(f"A night at {legs[i][1]}: you land on {when(date.fromordinal(there).isoformat())} at {chosen[i]['arrive']} and fly on {when(on)} at {chosen[i + 1]['depart']}. The room is not in the total")
        flights = [{"leg": leg, **o} for leg, o in zip(legs, chosen)]
        good.append({**p, "flights": flights, "warnings": warnings, "total": sum(o["price"] for o in chosen), "stops": sum(1 for o in chosen if o["stops"]), "minutes": sum(o["minutes"] for o in chosen)})
    good.sort(key=lambda p: ((p["stops"] if trip["nonstop"] != "any" else 0), p["total"], len(p["flights"]), p["minutes"]))
    return good, left_out


def money(trip, value):
    return f"{trip['currency']} {value:,.0f}"


def length(m):
    return f"{m // 60}h{m % 60:02d}"


def path_of(plan):
    return " > ".join([plan["legs"][0][0]] + [b for _, b, _ in plan["legs"]])


def stops_word(plan):
    return "all nonstop" if plan["stops"] == 0 else f"{plan['stops']} with a stop"


def complete(trip):
    left = missing(trip)
    if left:
        fail(f"{len(left)} flights have no price yet: {'; '.join(left[:6])}. Search them, or add --none \"why\" for one that cannot be found")
    good, left_out = build(trip)
    if not good:
        fail("no plan is complete. " + "; ".join(dict.fromkeys(left_out)))
    return good, left_out


def shown(good, count):
    """[(number, plan)]: the best plan of every departure day, then the next best ones, in the order of their numbers."""
    numbered, days, first = list(enumerate(good, 1)), set(), []
    for n, p in numbered:
        if p["legs"][0][2] not in days:
            days.add(p["legs"][0][2])
            first.append(n)
    rest = [n for n, _ in numbered if n not in first]
    keep = set((first + rest)[:count])
    return [(n, p) for n, p in numbered if n in keep]


def cmd_compare(a):
    trip = load(a.data)
    good, left_out = complete(trip)
    for i, p in shown(good, 6):
        print(f"PLAN {i}: {path_of(p)} | {money(trip, p['total'])} | {len(p['flights'])} flights, {stops_word(p)} | {length(p['minutes'])} in the air and at stops | {when(p['legs'][0][2])} to {when(p['legs'][-1][2])}")
        for w in p["warnings"]:
            print(f"   watch out: {w}")
    if left_out:
        print(f"{len(left_out)} plans are left out. " + "; ".join(dict.fromkeys(left_out)))
    print("COMPARE_OK=yes")
    print("NEXT: call ask_user with the question \"Which plan do you want?\" and these options:")
    for i, p in shown(good, 4):
        print(f"OPTION=Plan {i}: {when(p['legs'][0][2])} to {when(p['legs'][-1][2])}, {path_of(p)}, {money(trip, p['total'])}, {stops_word(p)}")


def cmd_title(a):
    trip = load(a.data)
    plan, _, _ = the_plan(trip, a.plan)
    names = ", ".join(s["name"] for s in trip["stops"])
    if len(names) > 42:
        names = f"{trip['stops'][0]['name']} to {trip['stops'][-1]['name']}"
    base = re.sub(r'[\\/:*?"<>|#^\[\]]', "", f"Trip Plan - {names} - {date.fromisoformat(plan['legs'][0][2]).strftime('%b %Y')}") + f" {trip['generated']}"
    root = vault() or fail("Arcana's settings name no vault: choose one in Settings first")
    title = next(t for t in [base] + [f"{base} {n}" for n in range(2, 100)] if not os.path.exists(os.path.join(root, FOLDER, t + ".md")))
    print(f"TITLE={title}")
    print(f"FOLDER={FOLDER}")
    print(f"NOTE_PATH={os.path.join(root, FOLDER, title + '.md')}")
    print("NEXT: create_note with this title and folder, then run this script with write --out and the NOTE_PATH")


def link(leg):
    return f"https://skiplagged.com/flights/{leg[0]}/{leg[1]}/{leg[2]}"


def when(day, plus=0):
    return (date.fromisoformat(day) + timedelta(days=plus)).strftime("%a %d %b")


def flight_row(trip, i, f):
    a, b, d = f["leg"]
    plus = f" +{f['plus']}" if f["plus"] else ""
    kind = "nonstop" if f["stops"] == 0 else f"{f['stops']} stop" + ("s" if f["stops"] > 1 else "")
    return f"| {i} | {a} → {b} | {when(d)} | {f['airline']} | {f['depart']} → {f['arrive']}{plus} | {length(f['minutes'])} | {kind} | {money(trip, f['price'])} | [search]({link(f['leg'])}) |"


def real_nights(trip, plan):
    """The nights at each stop, from the day the chosen flight really lands."""
    main = [f for f in plan["flights"] if f["leg"][1] in {s["code"] for s in trip["stops"]}]
    rows = []
    for f, s in zip(main, plan["order"]):
        arrive = date.fromisoformat(f["leg"][2]) + timedelta(days=f["plus"])
        leave = next(date.fromisoformat(g["leg"][2]) for g in plan["flights"] if g["leg"][0] == s["code"])
        rows.append((s, arrive, leave, (leave - arrive).days))
    return rows


def body(trip, plan, good, left_out):
    want = {"prefer": "nonstop when there is one", "only": "nonstop only", "any": "any number of stops"}[trip["nonstop"]]
    nights = sum(n for *_, n in real_nights(trip, plan))
    who = f"{trip['adults']} adult" + ("s" if trip["adults"] != 1 else "")
    out = [f"# Trip Plan: {', '.join(s['name'] for s in plan['order'])}", "", "## Recommended plan", "",
           f"**Route:** {path_of(plan)}", f"**Total:** {money(trip, plan['total'])} for {len(plan['flights'])} flights, {stops_word(plan)}", f"**Time away:** {when(plan['legs'][0][2])} to {when(plan['legs'][-1][2])}, {nights} nights at the stops",
           f"**Searched for:** {who}, {want}", "", "| # | Flight | Day | Airline | Local times | Duration | Stops | Price | Link |", "|---|---|---|---|---|---|---|---|---|"]
    out += [flight_row(trip, i, f) for i, f in enumerate(plan["flights"], 1)]
    out += ["", "## Stays", "", "| Place | Arrive | Leave | Nights |", "|---|---|---|---|"]
    for s, arrive, leave, n in real_nights(trip, plan):
        out.append(f"| {s['name']} | {arrive.strftime('%a %d %b')} | {leave.strftime('%a %d %b')} | {n}{'' if n == s['nights'] else ' (planned ' + str(s['nights']) + ')'} |")
    out += ["", "## Plans compared", "", "| Plan | Leave | Home | Route | Total | Against the chosen | Flights | Stops |", "|---|---|---|---|---|---|---|---|"]
    for i, p in shown(good, 8):
        diff = "chosen" if p["legs"] == plan["legs"] else f"{p['total'] - plan['total']:+,.0f}"
        out.append(f"| {i} | {when(p['legs'][0][2])} | {when(p['legs'][-1][2])} | {path_of(p)} | {money(trip, p['total'])} | {diff} | {len(p['flights'])} | {stops_word(p)} |")
    out += ["", "## Watch out", ""] + [f"- {w}." for w in plan["warnings"]]
    out += [f"- {f['leg'][0]} to {f['leg'][1]}: {f['note']}; you change between separate tickets and carry your bags yourself." for f in plan["flights"] if f["note"]]
    out += ["- These are separate tickets: when one flight is late or cancelled, the next airline does not have to help you.", "- The price of a checked bag is not included; low-cost airlines charge for it on every flight.",
            f"- Prices were seen on {trip['generated']} and change; the link shows the price now. Hidden-city tickets are left out.",
            "", "## Before you book", "", "- [ ] Open every link and compare the price with the airline's own site", "- [ ] Entry rules, visa and passport validity for every country, for your passport", "- [ ] Bags: the allowance of each ticket", "- [ ] Book the long flights first, then the short ones", "- [ ] Travel insurance that covers missed connections", "- [ ] A place to stay for the nights above"]
    gaps = [f"- {k}: {v['gap']}" for k, v in trip["flights"].items() if v.get("gap") and k in needed(trip)]
    if gaps:
        out += ["", "## Gaps", ""] + gaps + ([f"- {len(left_out)} plans were left out."] if left_out else [])
    return "\n".join(out) + "\n"


def the_plan(trip, number):
    good, left_out = complete(trip)
    if not 1 <= number <= len(good):
        fail(f"--plan must be 1 to {len(good)}")
    return good[number - 1], good, left_out


def cmd_write(a):
    trip = load(a.data)
    plan, good, left_out = the_plan(trip, a.plan)
    a.out = a.out or trip.get("note") or fail("--out is needed: the path of the note")
    try:
        with open(a.out, encoding="utf-8") as f:
            text = f.read()
    except OSError:
        fail(f"there is no note {a.out}: create_note first, then use the NOTE_PATH that title printed")
    end = text.find("\n---\n", 3) if text.startswith("---\n") else -1
    head = text[:end + 5] if end >= 0 else "---\nstatus: draft\n---\n"
    if "\nstatus: done\n" in head:
        fail("this plan is marked done, so it is never overwritten: get a new title with the title command, create_note it, and write there")
    summary = f"{path_of(plan)}, {money(trip, plan['total'])}, {stops_word(plan)}"
    for k, v in (("type", "plan"), ("prices_seen", trip["generated"]), ("summary", f'"{summary}"')):
        line = f"{k}: {v}"
        if re.search(rf"(?m)^{k}:", head):
            head = re.sub(rf"(?m)^{k}:.*$", lambda _: line, head, count=1)
        else:
            head = head.replace("---\n", f"---\n{line}\n", 1)
    new = body(trip, plan, good, left_out)
    # what the user did in the note stays: the boxes they ticked and everything under "## My notes"
    for done in re.findall(r"(?m)^- \[[xX]\] (.+)$", text):
        new = new.replace(f"- [ ] {done}", f"- [x] {done}")
    mine = text.partition("\n## My notes\n")[2]
    with open(a.out, "w", encoding="utf-8") as f:
        f.write(head + new + "\n## My notes\n" + (mine or "\nWhat you write here stays when the plan is updated.\n"))
    trip["plan"], trip["note"] = a.plan, a.out
    save(a.data, trip)
    print(f"PLAN_WRITTEN={a.out}")


def cmd_check(a):
    trip = load(a.data)
    if not trip.get("plan"):
        fail("run write first")
    plan, _, _ = the_plan(trip, trip["plan"])
    try:
        with open(trip["note"], encoding="utf-8") as f:
            text = f.read()
    except OSError as e:
        fail(f"cannot read the note: {e}")
    for i, f in enumerate(plan["flights"], 1):
        if flight_row(trip, i, f) not in text:
            fail(f"flight {i} ({' '.join(f['leg'])}) is not in the note as it was found: run the write command again")
    if f"**Total:** {money(trip, sum(f['price'] for f in plan['flights']))} " not in text:
        fail("the total in the note is not the sum of its flights: run the write command again")
    print("PLAN_VALID=yes")


def main():
    parser = argparse.ArgumentParser(description="Trip planner: every order of the stops, with real totals")
    sub = parser.add_subparsers(dest="command", required=True)
    runs = {"days": cmd_days, "init": cmd_init, "next": cmd_next, "add": cmd_add, "compare": cmd_compare, "title": cmd_title, "write": cmd_write, "check": cmd_check}
    for name, run in runs.items():
        p = sub.add_parser(name)
        p.add_argument("--data", default=DEFAULT_DATA, help="the trip as JSON")
        p.set_defaults(run=run)
        if name == "days":
            for o, d in (("--from", "start"), ("--first", "first"), ("--last", "last"), ("--to", "to"), ("--earliest", "earliest"), ("--latest", "latest")):
                p.add_argument(o, dest=d, required=True)
            p.add_argument("--nights", type=int, required=True); p.add_argument("--outbound-days", type=int, default=0, choices=(0, 1, 2)); p.add_argument("--currency", default="USD")
            p.add_argument("--out", default="", help="prices of the first flight by day"); p.add_argument("--back", default="", help="prices of the flight home by day")
        if name == "init":
            p.add_argument("--stops", required=True); p.add_argument("--flexible", default=""); p.add_argument("--start", required=True); p.add_argument("--end", required=True)
            p.add_argument("--home", default=""); p.add_argument("--depart", required=True); p.add_argument("--earliest", default=""); p.add_argument("--latest", default="")
            p.add_argument("--outbound-days", type=int, default=0, choices=(0, 1, 2)); p.add_argument("--nonstop", default="prefer", choices=("prefer", "only", "any"))
            p.add_argument("--currency", default="USD"); p.add_argument("--adults", type=int, default=1, choices=range(1, 10)); p.add_argument("--request", default="")
            p.add_argument("--exact-day", action="store_true", help="the user named the departure day")
        if name == "add":
            p.add_argument("--leg", required=True); p.add_argument("--option", action="append"); p.add_argument("--none")
        if name in ("write", "title"):
            p.add_argument("--plan", type=int, default=1)
        if name == "write":
            p.add_argument("--out", default="")
    a = parser.parse_args()
    a.run(a)


if __name__ == "__main__":
    main()
