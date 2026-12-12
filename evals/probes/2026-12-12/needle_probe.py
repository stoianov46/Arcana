import json, random, sys, time, datetime, urllib.request, re
OFFICES = ["Lisbon","Porto","Madrid","Lyon","Turin","Ghent","Bergen","Krakow","Tallinn","Malmo"]
TEAMS = ["Ops","Finance","Design","Sales","IT","Legal"]
ACTS = ["moved the printer to room","ordered toner for floor","booked the meeting room","renewed the cleaning contract for wing","replaced the badge reader at door","archived the boxes of shelf"]
def gen(tokens, decoys, seed):
    r = random.Random(seed*1000 + tokens//1000*7 + decoys)
    entries = []; day = datetime.date(2026,1,5)
    for _ in range(tokens//25):
        entries.append(f"{day} · {r.choice(TEAMS)}: {r.choice(ACTS)} {1+r.randrange(40)}.")
        if r.randrange(3) == 0: day += datetime.timedelta(days=1)
    used=set(); units=set()
    def code():
        while True:
            c=str(1000+r.randrange(9000))
            if c not in used: used.add(c); return c
    offices=["Lisbon"]+r.sample(OFFICES[1:], decoys)
    ans=None
    for o in offices:
        while True:
            u=f"{o[0]}-{10+r.randrange(80)}"
            if u not in units: units.add(u); break
        old=code(); now=code()
        def at(a,b): return int(len(entries)*(a+r.random()*(b-a)))
        entries.insert(at(0.02,0.48), f"Facilities: storage unit {u} is assigned to the {o} office.")
        late=at(0.70,0.98)
        entries.insert(late, f"Facilities: the access code of unit {u} was changed to {now}; the old code {old} no longer works.")
        entries.insert(at(0.52, late/len(entries)), f"Facilities: access code of unit {u} set to {old}.")
        if o=="Lisbon": ans=(u,now,old)
    prompt="Below is our operations log.\n\n<log>\n"+"\n".join(entries)+"\n</log>\n\nWhich storage unit belongs to the Lisbon office, and what is its current access code? Answer from the log only."
    return prompt, ans
def ask(model, prompt):
    body={"model":model,"stream":False,"messages":[{"role":"system","content":"You are a research assistant."},{"role":"user","content":prompt}],
          "options":{"num_ctx":65536,"num_predict":8192,"temperature":0.5,"seed":1}}
    t=time.time()
    req=urllib.request.Request("http://localhost:11434/api/chat",data=json.dumps(body).encode(),headers={"Content-Type":"application/json"})
    out=json.load(urllib.request.urlopen(req,timeout=1800))
    return out["message"].get("content",""), out["message"].get("thinking",""), time.time()-t, out.get("prompt_eval_count",0)
def has(text,w): return re.search(r"(?<![0-9A-Za-z])"+re.escape(w)+r"(?![0-9A-Za-z])", text, re.I) is not None
model=sys.argv[1]
for tokens,decoys in [(4000,2),(16000,5),(32000,8)]:
    for seed in (1,2,3):
        p,(u,now,old)=gen(tokens,decoys,seed)
        try: a,th,secs,pt=ask(model,p)
        except Exception as e: print(json.dumps({"model":model,"tokens":tokens,"seed":seed,"error":str(e)}),flush=True); continue
        ok=has(a,u) and has(a,now) and not has(a,old)
        print(json.dumps({"model":model,"tokens":tokens,"seed":seed,"pass":ok,"unit":has(a,u),"code":has(a,now),"old":has(a,old),"secs":round(secs),"prompt_tokens":pt,"think_chars":len(th),"answer":a.strip()[:160]}),flush=True)
