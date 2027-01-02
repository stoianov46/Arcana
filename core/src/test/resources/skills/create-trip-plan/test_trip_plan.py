"""Offline tests of trip_plan.py of an invented trip: python3 test_trip_plan.py (TripPlanScriptTest.kt runs it with the build)"""
import json, os, re, subprocess, sys, tempfile, unittest
HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.environ.get("TRIP_PLAN_SCRIPT") or os.path.join(HERE, "../../../../main/resources/skills/create-trip-plan/scripts/trip_plan.py")
STOPS = "Buenos Aires EZE 3, Rio de Janeiro GIG 3, Florianopolis FLN 13, Sao Paulo GRU 2"
FOUND = [("LIS EZE 2027-05-10", "368, 0, 10h30m, Airline A, 17:15, 08:45 +1"), ("LIS GIG 2027-05-10", "344, 0, 10h15m, Airline A, 15:20, 06:35+1"),
         ("EZE GIG 2027-05-14", "60, 0, 1h, Airline C, 08:55, 09:55"), ("GIG EZE 2027-05-14", "$23, Nonstop, 1h 20m, Airline B, 06:55, 08:15"), ("EZE FLN 2027-05-17", "154, 0, 1h50m, Airline B, 18:05, 18:55"),
         ("FLN GRU 2027-05-30", "156, 0, 1h15m, Airline D, 07:55, 09:10"), ("GRU LIS 2027-06-01", "357, 0, 10h25m, Airline A, 10:20, 16:45")]


class TripPlanTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(); self.data = os.path.join(self.dir, "t.json")

    def put(self, path, text):
        with open(path, "w", encoding="utf-8") as f: f.write(text)

    def text(self, path):
        with open(path, encoding="utf-8") as f: return f.read()

    def run_it(self, *args, ok=True):
        r = subprocess.run([sys.executable, SCRIPT, args[0], "--data", self.data, *args[1:]], capture_output=True, text=True, env={**os.environ, "TRIP_PLAN_TODAY": "2027-01-02", "ARCANA_CONFIG": os.path.join(self.dir, "config.json")})
        self.assertEqual(r.returncode, 0 if ok else 1, r.stdout + r.stderr); return r.stdout

    def init(self, *more, ok=True, start="LIS", end="LIS", stops=STOPS, flexible="EZE,GIG", depart="2027-05-10"):
        return self.run_it("init", "--stops", stops, "--flexible", flexible, "--start", start, "--end", end, "--depart", depart, "--outbound-days", "1", *more, ok=ok)

    def price_all(self):
        for leg, o in FOUND: self.run_it("add", "--leg", leg, "--option", o)
        out = self.run_it("add", "--leg", "GIG FLN 2027-05-17", "--none", "nonstop")
        self.assertIn('"maxStops": "one"', out)
        return self.run_it("add", "--leg", "GIG FLN 2027-05-17", "--option", "178, 1, 7h10m, Airline B, 11:15, 17:25")

    def test_the_order_the_chat_missed_wins(self):
        out = self.init(); self.assertIn("SEARCHES=8", out); self.assertIn('"maxStops": "none"', out); self.assertIn('"includeHiddenCity": false', out)
        self.assertIn("LEGS_PRICED=yes", self.price_all())
        out = self.run_it("compare")
        self.assertIn("PLAN 1: LIS > GIG > EZE > FLN > GRU > LIS | USD 1,034 | 5 flights, all nonstop", out)
        self.assertIn("PLAN 2: LIS > EZE > GIG > FLN > GRU > LIS | USD 1,119 | 5 flights, 1 with a stop", out)
        self.assertIn("COMPARE_OK=yes", out)

    def test_the_note_is_written_checked_and_updated(self):
        self.init(); self.price_all(); note = os.path.join(self.dir, "n.md")
        self.assertIn("create_note first", self.run_it("write", "--out", note, ok=False)); self.assertIn("--out is needed", self.run_it("write", ok=False))
        self.put(note, "---\ncreated: 2027-01-02\nstatus: draft\n---\n# x\n")
        self.run_it("write", "--plan", "1", "--out", note); text = self.text(note)
        for want in ("type: plan", "created: 2027-01-02", "**Total:** USD 1,034 for 5 flights, all nonstop", "| Rio de Janeiro | Tue 11 May | Fri 14 May | 3 |", "https://skiplagged.com/flights/GIG/EZE/2027-05-14", "| 2 | Mon 10 May | Tue 01 Jun | LIS > EZE > GIG", "## My notes"): self.assertIn(want, text)
        self.put(note, text.replace("USD 1,034 for", "USD 1,081 for")); self.assertNotIn("PLAN_VALID", self.run_it("check", ok=False))
        # the user ticks a box, writes a line, and then wants 2 nights in Rio de Janeiro and Buenos Aires
        self.put(note, text.replace("- [ ] Travel insurance", "- [x] Travel insurance") + "hotel: ask Anna\n"); self.assertIn("PLAN_VALID=yes", self.run_it("check"))
        out = self.init("--nonstop", "only", stops="Buenos Aires EZE 2, Rio de Janeiro GIG 2, Florianopolis FLN 15, Sao Paulo GRU 2", flexible="")
        self.assertIn(f"NOTE={note}", out); self.assertIn("LEFT=2", out)
        out = self.init(stops="Rio de Janeiro GIG 2, Buenos Aires EZE 2, Florianopolis FLN 15, Sao Paulo GRU 2", flexible=""); self.assertIn("LEFT=2", out)
        self.run_it("add", "--leg", "GIG EZE 2027-05-13", "--option", "27, 0, 1h, Airline E, 10:30, 11:30"); self.run_it("add", "--leg", "EZE FLN 2027-05-15", "--option", "179, 0, 1h50m, Airline B, 18:05, 18:55")
        self.run_it("write"); text = self.text(note); self.assertIn("PLAN_VALID=yes", self.run_it("check"))
        for want in ("USD 1,063 for 5 flights", "| Rio de Janeiro | Tue 11 May | Thu 13 May | 2 |", "| Florianopolis | Sat 15 May | Sun 30 May | 15 |", "- [x] Travel insurance", "hotel: ask Anna"): self.assertIn(want, text)
        self.assertEqual(1, text.count("summary:")); self.assertEqual(1, text.count("## My notes"))
        self.put(note, text.replace("status: draft", "status: done")); self.assertIn("marked done", self.run_it("write", ok=False))

    DAYS = ("days", "--from", "LIS", "--first", "GIG", "--last", "GRU", "--to", "LIS", "--nights", "20", "--outbound-days", "1", "--earliest", "2027-05-06", "--latest", "2027-06-14")
    # two price calendars
    OUT = "2027-05-06..2027-05-14 331, 2027-05-15..2027-05-16 375, 2027-05-17..2027-05-19 351, 2027-05-20..2027-05-21 364, 2027-05-22 375, 2027-05-23 336, 2027-05-24 $351"
    BACK = "2027-05-27..2027-06-05 328, 2027-06-06 354, 2027-06-07..2027-06-09 351, 2027-06-10..2027-06-11 328, 2027-06-12 354, 2027-06-13..2027-06-14 328"

    def test_days_look_at_the_way_out_and_the_way_home(self):
        out = self.run_it(*self.DAYS)
        self.assertIn("WINDOW=2027-05-06..2027-05-24 (leave), 2027-05-27..2027-06-14 (fly home)", out)
        self.assertIn('{"origin": "LIS", "destination": "GIG", "departureDate": "2027-05-15"', out); self.assertIn('{"origin": "GRU", "destination": "LIS", "departureDate": "2027-06-05"', out)
        out = self.run_it(*self.DAYS, "--out", self.OUT, "--back", self.BACK)
        self.assertIn("DAY=2027-05-06 fly home 2027-05-27: USD 331 + 328 = 659", out); self.assertIn("DAYS_OK=yes", out); self.assertNotIn("have no price", out)
        self.assertIn("--depart 2027-05-06,2027-05-23,2027-05-14", out)
        # a cheap way out with a dear way home loses
        out = self.run_it(*self.DAYS, "--out", "2027-05-06 100, 2027-05-10 200, 2027-05-17 300", "--back", "2027-05-27 900, 2027-05-31 300, 2027-06-07 300")
        self.assertIn("--depart 2027-05-10,2027-05-17,2027-05-06", out); self.assertIn("16 of 19 days have no price", out)
        self.assertIn("do not fit", self.run_it(*self.DAYS[:-1], "2027-05-19", ok=False)); self.assertIn("must be a day", self.run_it(*self.DAYS, "--out", "cheap", "--back", self.BACK, ok=False))

    def test_other_days_price_only_the_best_route_and_are_shown_side_by_side(self):
        out = self.init(depart="2027-05-10,2027-05-17"); self.assertIn("SEARCHES=13 at most", out); self.assertIn("LEFT=8", out)
        out = self.price_all(); self.assertIn("LEFT=5", out); self.assertIn("LEG=LIS GIG 2027-05-17", out); self.assertNotIn("EZE GIG", out)
        self.assertIn("have no price yet", self.run_it("compare", ok=False))
        for leg, price in (("LIS GIG 2027-05-17", 320), ("GIG EZE 2027-05-21", 25), ("EZE FLN 2027-05-24", 150), ("FLN GRU 2027-06-06", 150), ("GRU LIS 2027-06-08", 340)):
            out = self.run_it("add", "--leg", leg, "--option", f"{price}, 0, 2h, X, 10:00, 12:00" + ("+1" if leg.startswith("LIS") else ""))
        self.assertIn("LEGS_PRICED=yes", out); out = self.run_it("compare")
        self.assertIn("PLAN 1: LIS > GIG > EZE > FLN > GRU > LIS | USD 985", out); self.assertIn("OPTION=Plan 2: Mon 10 May to Tue 01 Jun, LIS > GIG > EZE > FLN > GRU > LIS, USD 1,034", out)
        note = os.path.join(self.dir, "n.md"); self.put(note, "---\nstatus: draft\n---\n"); self.run_it("write", "--plan", "2", "--out", note); text = self.text(note)
        self.assertIn("| 1 | Mon 17 May | Tue 08 Jun | LIS > GIG > EZE > FLN > GRU > LIS | USD 985 | -49 |", text); self.assertIn("PLAN_VALID=yes", self.run_it("check"))
        self.assertIn("1 to 3 days", self.init(depart="2027-05-10,2027-05-13,2027-05-17,2027-05-20", ok=False))

    def test_every_day_has_an_option(self):
        self.init(start="OPO,LIS", end="OPO,LIS", depart="2027-05-10,2027-05-17")
        for _ in range(40):
            m = re.search(r"LEG=(.+)", self.run_it("next"))
            if not m: break
            self.run_it("add", "--leg", m[1], "--option", f"{500 if m[1] >= '' and m[1].endswith(('05-17', '05-21', '05-24', '06-06', '06-08')) else 100}, 0, 2h, X, 10:00, 12:00")
        options = [l for l in self.run_it("compare").splitlines() if l.startswith("OPTION=")]
        self.assertEqual(4, len(options)); self.assertTrue(any("Mon 17 May to" in o for o in options), options)

    def test_home_is_counted_and_always_connects(self):
        self.assertIn("SEARCHES=12", self.init("--home", "OPO", start="OPO,LIS", end="LIS"))
        self.price_all()
        for leg in ("OPO EZE 2027-05-10", "OPO GIG 2027-05-10"): self.run_it("add", "--leg", leg, "--none", "nothing found")
        # the long flights leave at 15:20 (GIG) and 17:15 (EZE): land by 14:15, and each plan checks its own
        out = self.run_it("next"); self.assertIn("LEG=OPO LIS 2027-05-10", out); self.assertIn('"arrivalTimeLatest": 855', out); self.assertIn("land by 14:15", out)
        out = self.run_it("add", "--leg", "OPO LIS 2027-05-10", "--option", "40, 0, 1h20m, Airline F, 13:30, 14:50", "--option", "55, 0, 1h20m, Airline F, 08:00, 09:20")
        self.assertIn("LEG=LIS OPO 2027-06-01", out); self.assertIn('"departureTimeEarliest": 1185', out); self.assertIn("leave at 19:45 or later", out)
        out = self.run_it("add", "--leg", "LIS OPO 2027-06-01", "--option", "30, 0, 1h20m, Airline F, 18:00, 19:20"); self.assertIn("LEG=LIS OPO 2027-06-02", out); self.assertNotIn("TimeEarliest", out)
        self.assertIn("LEGS_PRICED=yes", self.run_it("add", "--leg", "LIS OPO 2027-06-02", "--option", "30, 0, 1h20m, Airline F, 08:00, 09:20"))
        out = self.run_it("compare"); self.assertIn("PLAN 1: OPO > LIS > GIG > EZE > FLN > GRU > LIS > OPO | USD 1,119", out)
        self.assertIn("A night at LIS: you land on Tue 01 Jun at 16:45 and fly on Wed 02 Jun at 08:00", out); self.assertIn("2 plans are left out", out)

    def test_an_impossible_way_home_is_searched_again(self):
        """The plan that recommended Lisbon to Porto at 07:35 after landing at 16:45: its data had no time in the search."""
        args = {"stops": "Rio de Janeiro GIG 2, Buenos Aires EZE 2, Florianopolis FLN 14, Sao Paulo GRU 2", "flexible": "", "depart": "2027-05-06", "start": "LIS", "end": "LIS"}
        more = ("--home", "OPO", "--earliest", "2027-05-06", "--exact-day"); self.init(*more, "--latest", "2027-06-14", **args)
        for leg, o in (("OPO LIS 2027-05-06", "40, 0, 1h30m, XA2556, 04:25, 05:55"), ("LIS GIG 2027-05-06", "319, 0, 10h15m, XA173, 15:20, 06:35+1"), ("GIG EZE 2027-05-09", "42, 0, 1h10m, XC812, 06:05, 07:15"), ("EZE FLN 2027-05-11", "146, 0, 1h50m, XB759, 18:05, 18:55"),
                       ("FLN GRU 2027-05-25", "81, 0, 1h15m, XD213, 07:00, 08:15"), ("GRU LIS 2027-05-27", "425, 0, 10h25m, XA176, 10:20, 16:45"), ("LIS OPO 2027-05-27", "40, 0, 1h20m, XA2519, 07:35, 08:55")): self.run_it("add", "--leg", leg, "--option", o)
        trip = json.loads(self.text(self.data)); trip["flights"]["LIS OPO 2027-05-27"].pop("bound"); self.put(self.data, json.dumps(trip))
        out = self.run_it("next"); self.assertIn("LEG=LIS OPO 2027-05-27", out); self.assertIn('"departureTimeEarliest": 1185', out); self.assertIn("have no price yet", self.run_it("compare", ok=False))
        evening = json.loads(self.text(self.data)); self.assertIn("LEGS_PRICED=yes", self.run_it("add", "--leg", "LIS OPO 2027-05-27", "--option", "55, 0, 1h20m, XA2549, 21:00, 22:20")); self.assertNotIn("A night", self.run_it("compare"))
        self.put(self.data, json.dumps(evening)); self.assertIn("LEG=LIS OPO 2027-05-28", self.run_it("add", "--leg", "LIS OPO 2027-05-27", "--none", "no connection"))
        # the day after is outside the user's period: then there is no such plan, instead of an impossible one
        self.init(*more, "--latest", "2027-05-27", **args); self.assertIn("no plan is complete", self.run_it("compare", ok=False))

    def test_the_night_before_when_no_flight_reaches_the_long_one(self):
        self.init("--home", "OPO", flexible="", start="LIS", end="OPO", stops="Sao Paulo GRU 5")
        self.run_it("add", "--leg", "LIS GRU 2027-05-10", "--option", "300, 0, 9h, Airline A, 01:50, 15:00"); out = self.run_it("add", "--leg", "GRU OPO 2027-05-16", "--option", "300, 1, 14h, Airline A, 10:00, 20:00")
        self.assertIn("LEG=OPO LIS 2027-05-09", out); self.assertIn('"arrivalTimeLatest": 1370', out)
        self.run_it("add", "--leg", "OPO LIS 2027-05-09", "--option", "40, 0, 1h20m, Airline A, 20:00, 21:20"); self.assertIn("A night at LIS: you land on Sun 09 May", self.run_it("compare"))

    def test_a_period_needs_its_days_compared(self):
        period = ("--earliest", "2027-05-06", "--latest", "2027-06-14")
        self.assertIn("run the days command", self.init(*period, ok=False)); self.init(*period, "--exact-day"); self.init(*period, depart="2027-05-10,2027-05-17")

    def test_the_title_is_free_and_says_where_the_note_goes(self):
        self.init(); self.price_all(); self.assertIn("name no vault", self.run_it("title", ok=False))
        self.put(os.path.join(self.dir, "config.json"), json.dumps({"vaultPath": self.dir})); folder = os.path.join(self.dir, "Research/Travel/Plans"); os.makedirs(folder)
        name = "Trip Plan - Buenos Aires to Sao Paulo - May 2027 2027-01-02"; self.assertIn(f"NOTE_PATH={os.path.join(folder, name + '.md')}", self.run_it("title"))
        self.put(os.path.join(folder, name + ".md"), "x"); self.assertIn(f"TITLE={name} 2\n", self.run_it("title"))

    def test_a_change_of_plan_keeps_the_prices(self):
        self.init(); self.price_all()
        self.assertIn("LEFT=0", self.init()); self.assertIn("LEFT=1", self.init("--nonstop", "only"))

    def test_nothing_is_guessed(self):
        self.assertIn("flies home on 2027-06-01, after", self.init("--latest", "2027-05-29", ok=False))
        self.init(); self.assertIn("have no price yet", self.run_it("compare", ok=False))
        self.assertIn("no plan has the flight", self.run_it("add", "--leg", "GIG EZE 2027-05-18", "--option", "1, 0, 1h, X, 01:00, 02:00", ok=False))
        self.assertIn("hidden-city", self.run_it("add", "--leg", "GIG EZE 2027-05-14", "--option", "9, 0, 1h, X, 01:00, 02:00, Hidden city", ok=False))
        self.assertIn("needs 6 values", self.run_it("add", "--leg", "GIG EZE 2027-05-14", "--option", "9, 0", ok=False))
        self.assertIn("in the past", self.run_it("init", "--stops", STOPS, "--start", "LIS", "--end", "LIS", "--depart", "2026-01-01", ok=False))


if __name__ == "__main__":
    unittest.main()
