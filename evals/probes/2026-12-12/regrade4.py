import json, re, glob, base64, os, sys
sys.path.insert(0, '.')
cases = {c['id']: c for f in ['probe4.json', 'probe4old.json'] for c in json.load(open(f))['cases']}
def expected(c):
    ch = c['expect'].get('check', '')
    m = re.findall(r"b64decode\('([^']+)'\)", ch)
    return base64.b64decode(m[0]).decode().lower().splitlines() if m else None
def last_write(text, path):
    out = None
    for m in re.finditer(r"→ `(create_note|write_file|edit_file|append_to_note)` `(\{.*\})`", text):
        try: a = json.loads(m.group(2))
        except Exception: continue
        p = a.get('path') or ((a.get('folder', '') + '/' + a.get('title', '')) if a.get('title') else '')
        if os.path.splitext(os.path.basename(p))[0].lower() == os.path.splitext(os.path.basename(path))[0].lower() and 'content' in a:
            out = a['content']
    return out
def norm(t):
    t = re.sub(r'^---\n.*?\n---\n', '', t, flags=re.S)
    return [re.sub(r'[*`|]', '', l).strip().lstrip('- ').lower() for l in t.splitlines() if l.strip() and not l.strip().startswith('#')]
for d in sorted(glob.glob('vault/.arcana/evals/traces/*probe4*')):
    model = d.split('-', 5)[-1]
    for f in sorted(glob.glob(d + '/*.md')):
        cid = re.sub(r'-\d+\.md$', '', os.path.basename(f)); c = cases[cid]; t = open(f).read()
        if '**Failed:**' not in t[:3000]: continue
        exp = expected(c); target = {'triage': 'Reports/Triage.md', 'mcp-shop': 'Reports/Top.md', 'lh-rollup': 'Reports/Red.md'}
        tp = next((v for k, v in target.items() if cid.startswith(k)), None)
        why = re.search(r'\*\*Failed:\*\* (.{0,110})', t).group(1)
        if exp and tp:
            got = last_write(t, tp)
            if got is None: print(f"{model:28} {os.path.basename(f):22} no write found | {why}"); continue
            g = norm(got); ok = sum(1 for e in exp if any(re.sub(r'[^a-z0-9.:]', '', e) == re.sub(r'[^a-z0-9.:]', '', x) for x in g))
            wrong = [e for e in exp if not any(re.sub(r'[^a-z0-9.:]', '', e) == re.sub(r'[^a-z0-9.:]', '', x) for x in g)]
            order = 'order ok' if [re.sub(r'[^a-z0-9.:]', '', x) for x in g] == [re.sub(r'[^a-z0-9.:]', '', e) for e in exp] else 'order/extra differs'
            print(f"{model:28} {os.path.basename(f):22} items {ok}/{len(exp)} {order} missing/wrong={wrong[:4]}")
        else:
            print(f"{model:28} {os.path.basename(f):22} {why}")
