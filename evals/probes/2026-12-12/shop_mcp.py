#!/usr/bin/env python3
"""A tiny stdio MCP server for eval probes: a shop with paged orders and customers.
Usage: shop_mcp.py <seed>   (seed 2 adds a merged customer the model must follow)"""
import json, random, sys

def data(seed):
    R = random.Random(seed)
    names = ["Ada Novak", "Bo Lind", "Chen Wu", "Dara Ilic", "Eli Moss", "Fay Orr", "Gus Pike", "Hana Sato"]
    customers = {f"C{i+1}": n for i, n in enumerate(names)}
    orders = []
    for k in range(1, 39 if seed == 2 else 31):
        m = R.choice(["2026-02", "2026-03", "2026-03", "2026-03", "2026-04"])
        orders.append(dict(id=f"O{k:03d}", month=m, day=R.randint(1, 28), customer=R.choice(list(customers) + (["C9"] if seed == 2 else [])),
                           amount=round(R.uniform(20, 380), 2), status=R.choice(["paid"] * 6 + ["refunded", "cancelled"])))
    return customers, orders

def expected(seed):
    customers, orders = data(seed)
    tot = {}
    for o in orders:
        if o["month"] == "2026-03" and o["status"] == "paid":
            c = "C3" if o["customer"] == "C9" else o["customer"]
            tot[c] = tot.get(c, 0) + round(o["amount"] * 100)
    rows = sorted(((customers[c], v) for c, v in tot.items() if v > 50000), key=lambda x: -x[1])
    return rows

def main():
    seed = int(sys.argv[1]) if len(sys.argv) > 1 else 1
    customers, orders = data(seed)
    tools = [
        dict(name="list_orders", description="Orders of one month, 8 per page, newest page last. Returns the orders and next_page (null on the last page).",
             inputSchema=dict(type="object", properties=dict(month=dict(type="string", description="YYYY-MM"), page=dict(type="integer", description="1-based page")), required=["month"])),
        dict(name="get_customer", description="A customer's name by customer id.",
             inputSchema=dict(type="object", properties=dict(id=dict(type="string")), required=["id"])),
    ]
    def call(name, a):
        if name == "list_orders":
            m = str(a.get("month", "")); p = int(a.get("page", 1) or 1)
            rows = [dict(id=o["id"], date=f'{o["month"]}-{o["day"]:02d}', customer_id=o["customer"], amount_eur=o["amount"], status=o["status"]) for o in orders if o["month"] == m]
            page = rows[(p - 1) * 8:p * 8]
            return json.dumps(dict(month=m, page=p, orders=page, next_page=p + 1 if p * 8 < len(rows) else None)), False
        if name == "get_customer":
            i = str(a.get("id", ""))
            if i == "C9" and seed == 2:
                return "Error: customer C9 was merged into customer C3. Treat C9's orders as C3's.", True
            if i in customers: return json.dumps(dict(id=i, name=customers[i])), False
            return f"Error: no customer {i}", True
        return f"Error: unknown tool {name}", True
    for line in sys.stdin:
        line = line.strip()
        if not line: continue
        try: msg = json.loads(line)
        except Exception: continue
        if "id" not in msg: continue
        meth = msg.get("method"); prm = msg.get("params") or {}
        if meth == "initialize":
            res = dict(protocolVersion=prm.get("protocolVersion", "2025-06-18"), capabilities=dict(tools={}), serverInfo=dict(name="shop", version="1"))
        elif meth == "tools/list": res = dict(tools=tools)
        elif meth == "tools/call":
            text, err = call(prm.get("name"), prm.get("arguments") or {})
            res = dict(content=[dict(type="text", text=text)], isError=err)
        elif meth == "ping": res = {}
        else:
            sys.stdout.write(json.dumps(dict(jsonrpc="2.0", id=msg["id"], error=dict(code=-32601, message="no method"))) + "\n"); sys.stdout.flush(); continue
        sys.stdout.write(json.dumps(dict(jsonrpc="2.0", id=msg["id"], result=res)) + "\n"); sys.stdout.flush()

if __name__ == "__main__":
    main()
