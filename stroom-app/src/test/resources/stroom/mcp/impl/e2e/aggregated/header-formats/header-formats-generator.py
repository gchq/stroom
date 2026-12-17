# Synthetic logs for Stroom AI's header source type tests (TestE2eHeaderSourceTypes, eval case 158). Not real data:
# three kinds of log sent to one feed, each in its own format, told apart only by a part's receipt header LogType:
# firewall (CEF), dns (key=value) and proxy (JSON lines). No record field says the kind. Two collectors send every
# kind, so the RemoteHost header's values each carry the same mix of formats (the decoy). A proxy aggregates the parts
# into streams of six parts, a part a kind from a collector, in an order that changes stream to stream.
#
# Usage: python3 header-formats-generator.py <dir>
# Writes <dir>/header-formats.json: {"streams": [[{"meta": {...}, "lines": [...]}, ...], ...]}, a stream a list of
# parts. Seeded, so the file doesn't change from run to run.
import json, random, sys, datetime as dt
out = sys.argv[1]
r = random.Random(1218)
FEED = "EVAL-158"
COLLECTORS = ["collector-01.example.org", "collector-02.example.org"]
KINDS = ["firewall", "dns", "proxy"]
USERS = ["alice", "bob", "carol", "dave"]
SITES = ["https://intranet.example.org/home", "https://news.example.com/today", "https://files.example.net/q3.xlsx",
         "https://mail.example.org/inbox"]
NAMES = ["intranet.example.org", "news.example.com", "files.example.net", "mail.example.org"]

def client():
    return "10.20.%d.%d" % (r.randint(0, 3), r.randint(2, 250))

def firewall(t):
    allowed = r.random() < 0.7
    return ("CEF:0|Acme|EdgeWall|4.2|%s|%s|%d|rt=%s src=%s spt=%d dst=203.0.113.%d dpt=%d proto=TCP act=%s"
            % ("100" if allowed else "101", "Connection allowed" if allowed else "Connection denied",
               3 if allowed else 6, t.strftime("%b %d %Y %H:%M:%S"), client(), r.randint(40000, 60000),
               r.randint(1, 50), r.choice([443, 80, 22]), "allow" if allowed else "deny"))

def dns(t):
    return ("ts=%s client=%s query=%s qtype=%s rcode=%s resolver=dns01"
            % (t.strftime("%Y-%m-%dT%H:%M:%SZ"), client(), r.choice(NAMES), r.choice(["A", "AAAA"]),
               r.choice(["NOERROR", "NOERROR", "NXDOMAIN"])))

def proxy(t):
    blocked = r.random() < 0.2
    return json.dumps({"time": t.strftime("%Y-%m-%dT%H:%M:%SZ"), "user": r.choice(USERS), "client_ip": client(),
                       "method": r.choice(["GET", "GET", "POST"]), "url": r.choice(SITES),
                       "status": 403 if blocked else 200, "bytes": r.randint(200, 90000),
                       "action": "blocked" if blocked else "allowed"})

WRITE = {"firewall": firewall, "dns": dns, "proxy": proxy}
streams = []
t = dt.datetime(2026, 12, 18, 9, 0, 0)
for s in range(3):
    parts = [(kind, collector) for collector in COLLECTORS for kind in KINDS]
    r.shuffle(parts)
    stream = []
    for kind, collector in parts:
        lines = []
        for _ in range(r.randint(8, 12)):
            t += dt.timedelta(seconds=r.randint(1, 40))
            lines.append(WRITE[kind](t))
        meta = {"Feed": FEED, "LogType": kind, "RemoteHost": collector,
                "ReceivedTime": (t + dt.timedelta(seconds=5)).strftime("%Y-%m-%dT%H:%M:%S.000Z")}
        stream.append({"meta": meta, "lines": lines})
    streams.append(stream)
with open(out + "/header-formats.json", "w") as f:
    json.dump({"streams": streams}, f, indent=1)
    f.write("\n")
