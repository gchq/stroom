# Validates eval-1201's outputs against the data: JSON lines parse, held XML parses, double-encoded values decode
# twice, and each expected file agrees with a recount from the data.
import json, os, sys, re
import xml.etree.ElementTree as ET
from collections import Counter
from urllib.parse import unquote_plus, unquote

D = sys.argv[1]
problems = []
W = "{http://schemas.microsoft.com/win/2004/08/events/event}"


def check(cond, msg):
    if not cond:
        problems.append(msg)


def load_expected(path):
    e = json.load(open(path, encoding="utf-8"))
    return e["summary"], e["records"]


def recount(records, summary):
    c = Counter(rec["event_type"] for rec in records)
    check(dict(c) == summary["event_types"], f"summary counts differ: {dict(c)} vs {summary['event_types']}")
    check(len(records) == summary["records"], "summary record count")


def in_order(line, pairs, what):
    # Each pair's name (when it is written) and its text as written appear in order in the line.
    pos = 0
    for p in pairs:
        text = p[2] if len(p) > 2 else p[1]
        if text is None or text == "":
            continue
        at = line.find(text, pos)
        if at < 0:
            problems.append(f"{what}: {p} not found in order")
            return
        pos = at + len(text)


for path, size in [(os.path.join(dp, f), os.path.getsize(os.path.join(dp, f))) for dp, _, fs in os.walk(D) for f in fs]:
    check(size < 1_000_000, f"{path} is {size} bytes")

# ---- law
summary, recs = load_expected(f"{D}/law/law-expected.json")
recount(recs, summary)
streams = json.load(open(f"{D}/law/law.json"))["streams"]
flat = [open(f"{D}/law/law-{i}.json").read().splitlines() for i in (1, 2)]
by_pos = {(r["stream"], r["part"], r["line"]): r for r in recs}
seen = 0
for s, parts in enumerate(streams):
    check([l for p in parts for l in p["lines"]] == flat[s], f"law-{s + 1}.json differs from law.json stream")
    for p, part in enumerate(parts):
        for i, line in enumerate(part["lines"]):
            row = json.loads(line)
            rec = by_pos[(s + 1, p + 1, i + 1)]
            seen += 1
            check(rec["source_type"] == row["Type"], f"law type {rec['n']}")
            check(part["meta"]["Container"] == "am-" + row["Type"].lower(), "law container")
            check(flat[s][rec["file_line"] - 1] == line, f"law file_line {rec['n']}")
            t = row["Type"]
            if t == "SecurityEvent":
                root = ET.fromstring(row["EventData"])
                got = [[d.get("Name"), d.text or ""] for d in root.iter(W + "Data")]
                check(got == [p_[:2] for p_ in rec["pairs"]], f"law SecurityEvent pairs {rec['n']}")
                check(rec["event_type"] == f"SecurityEvent {row['EventID']}", "law sec type")
                for col in rec["columns_overlapping_eventdata"]:
                    dv = dict((a, b) for a, b in got)[col]
                    check(str(row[col]).replace("\r\n", "\n") == dv, f"law overlap {col} {row[col]!r} vs {dv!r}")
            elif t == "Event":
                root = ET.fromstring(row["EventData"])
                check(root.tag == "DataItem", "DataItem")
                got = [[d.get("Name"), d.text or ""] for d in root.iter(W + "Data")]
                check(got == [p_[:2] for p_ in rec["pairs"]], f"law Event pairs {rec['n']}")
                params = ET.fromstring("<r>" + row["ParameterXml"] + "</r>")
                check([x.text or "" for x in params] == rec["params"], f"law params {rec['n']}")
            elif t == "AuditLogs":
                dec = {}
                for h in rec["held"]:
                    v = json.loads(row[h["column"]])
                    if h["encoding"] == "double":
                        check(isinstance(v, str), "double is a string")
                        v = json.loads(v)
                    else:
                        check(not isinstance(v, str), "single isn't a string")
                    dec[h["column"]] = v
                pairs = [[d["key"], d["value"]] for d in dec["AdditionalDetails"]]
                for m in dec["TargetResources"][0]["modifiedProperties"]:
                    pairs += [[m["displayName"] + " (old)", m["oldValue"]], [m["displayName"] + " (new)", m["newValue"]]]
                    for k in ("oldValue", "newValue"):
                        if m[k]:
                            json.loads(m[k])
                check(pairs == rec["pairs"], f"law audit pairs {rec['n']}")
                ib = dec["InitiatedBy"]
                actor = ib["user"]["userPrincipalName"] if "user" in ib else ib["app"]["displayName"]
                check(actor == rec["actor_user"], "law audit actor")
                check(dec["TargetResources"][0]["userPrincipalName"] == rec["target_user"], "law audit target")
            elif t == "CommonSecurityLog":
                got = [kv.split("=", 1) for kv in row["AdditionalExtensions"].split(";")]
                check(got == rec["pairs"], f"law cef pairs {rec['n']}")
                check(rec["ips"] == {"source": row["SourceIP"], "destination": row["DestinationIP"]}, "cef ips")
            elif t == "Syslog":
                in_order(row["SyslogMessage"], rec["pairs"], f"law syslog {rec['n']}")
check(seen == len(recs), "law records count vs data")
check(summary["streams"] == [[len(p["lines"]) for p in parts] for parts in streams], "law streams summary")

# ---- xml-awkward
summary, recs = load_expected(f"{D}/xml-awkward/xml-awkward-expected.json")
recount(recs, summary)
WRAP = '<r xmlns:log4j="http://jakarta.apache.org/log4j/">{}</r>'
files = {}
for name in ("windows-forwarded", "log4j", "soap"):
    a = open(f"{D}/xml-awkward/{name}.xml", encoding="utf-8").read().splitlines()
    b = open(f"{D}/xml-awkward/{name}-fragments.xml", encoding="utf-8").read().splitlines()
    check(len(a) == len(b), f"{name} lengths")
    for i, (x, y) in enumerate(zip(a, b)):
        ET.fromstring(x)
        try:
            ET.fromstring(y)
            check(name == "windows-forwarded" and False, f"{name} fragment {i + 1} parses alone")
        except ET.ParseError:
            pass
        ET.fromstring(WRAP.format(y))
    files[name + ".xml"] = a
check(Counter(r["file"] for r in recs) == Counter({k: len(v) for k, v in files.items()}), "xml record counts")
for rec in recs:
    root = ET.fromstring(files[rec["file"]][rec["line"] - 1])
    et = rec["event_type"]
    if et.startswith("Security 1102") or et.startswith("TerminalServices"):
        ud = root.find(W + "UserData")
        inner = list(ud)[0]
        got = [[f"{inner.tag.split('}')[1]}/{c.tag.split('}')[1]}", c.text or ""] for c in inner]
        check(got == rec["pairs"], f"xml userdata {rec['n']}")
    elif et.startswith("Security") or et.startswith("Sysmon"):
        got = [[d.get("Name"), d.text or ""] for d in root.iter(W + "Data")]
        check(got == [p[:2] for p in rec["pairs"]], f"xml data {rec['n']}")
        if et == "Sysmon 1":
            h = dict(got)["Hashes"]
            check([kv.split("=", 1) for kv in h.split(",")] == rec["nested_pairs"]["Hashes"], "hashes")
        if et.startswith("Security"):
            msg = root.find(f"{W}RenderingInfo/{W}Message").text
            for sec, label, value in rec["rendered"]:
                check(f"{sec}:" in msg and f"\t{label}:\t\t{value}" in msg, f"rendered {rec['n']} {label}")
    elif et.startswith("log4j"):
        L = "{http://jakarta.apache.org/log4j/}"
        msg = root.find(L + "message").text
        check(msg == dict((p[0], p[1]) for p in rec["pairs"])["message"], "log4j message")
        got = [[f"data/{d.get('name')}", d.get("value")] for d in root.iter(L + "data")]
        check(got == [p for p in rec["pairs"] if p[0].startswith("data/")], f"log4j data {rec['n']}")
        if "request completed" in et:
            obj = json.loads(msg[len("request completed "):])
            check([[k, str(v)] for k, v in obj.items()] == rec["nested_pairs"]["message"], "log4j json")
    else:
        pj = [e for e in root.iter() if e.tag.endswith("PreferencesJson")][0].text
        obj = json.loads(pj)
        check(pj == dict((p[0], p[1]) for p in rec["pairs"])["PreferencesJson"], "soap json")
        note = [e for e in root.iter() if e.tag.endswith("Note")]
        if note:
            check("".join(note[0].itertext()) == dict((p[0], p[1]) for p in rec["pairs"])["Note"], "mixed")

# ---- kv-bodies
summary, recs = load_expected(f"{D}/kv-bodies/kv-bodies-expected.json")
recount(recs, summary)
lines = open(f"{D}/kv-bodies/kv-bodies.log", encoding="utf-8").read().split("\n")[:-1]
check(len(lines) == len(recs), "kv line count")
for rec, line in zip(recs, lines):
    in_order(line, rec["pairs"], f"kv {rec['n']} {rec['event_type']}")
    if rec["prose"] and "..." not in rec["prose"]:
        check(rec["prose"] in line, f"kv prose {rec['n']}")
    nested = rec.get("nested", {})
    if rec["event_type"].startswith("NetScaler"):
        hdr = re.match(r"<134> \d\d/\d\d/\d{4}:\d\d:\d\d:\d\d GMT ns01 0-PPE-\d : default (\S+) (\S+) \d+ 0 : ", line)
        check(hdr and f"NetScaler {hdr.group(1)} {hdr.group(2)}" == rec["event_type"].split(" TECHSUPPORT")[0],
              f"kv ns header {rec['n']}")
    if rec["event_type"].startswith("FortiGate"):
        # A FortiGate tokeniser: k=v or k="v with \" escapes".
        got = [[m.group(1), (m.group(2).replace('\\"', '"') if m.group(2) is not None else m.group(3))]
               for m in re.finditer(r'(\w+)=(?:"((?:[^"\\]|\\.)*)"|(\S+))', line[5:])]
        check(got == [p[:2] for p in rec["pairs"]], f"fgt {rec['n']}")
    if rec["event_type"].startswith("auditd"):
        inner = re.search(r"msg='([^']*)'", line).group(1)
        got = [[m.group(1), m.group(2) if m.group(2) is not None else m.group(3)]
               for m in re.finditer(r'(\w+)=(?:"([^"]*)"|(\S+))', inner)]
        check(got == [p[:2] for p in nested["msg"]], f"auditd inner {rec['n']}")
        check(line.count("msg=") == 2, "auditd msg twice")
        if "cmd_decoded" in nested:
            check(bytes.fromhex(dict(got)["cmd"]).decode() == nested["cmd_decoded"], "hex cmd")
        if "enriched" in nested:
            tail = line.split("\x1d", 1)[1]
            check([[k, v] for k, v in re.findall(r'(\w+)="([^"]*)"', tail)] == nested["enriched"], "enriched")
    if rec["event_type"].startswith("nginx"):
        qs = re.search(r'GET /portal/search\?(\S+) HTTP', line).group(1)
        got = [[k, unquote_plus(v)] for k, v in (kv.split("=", 1) for kv in qs.split("&"))]
        check(got == [p[:2] for p in nested["query"]], f"nginx {rec['n']}")
    if rec["event_type"].startswith("app RequestHandler"):
        obj = json.loads(line[line.index("{"):])
        check([[k, str(v)] for k, v in obj.items()] == rec["pairs"], "app json")
    if rec["event_type"].startswith("app AuditLogger"):
        body = line.split("AUDIT | ", 1)[1]
        check([kv.split(": ", 1) for kv in body.split(" | ")] == rec["pairs"], "app pipe")

# ---- action-words
summary, recs = load_expected(f"{D}/action-words/action-words-expected.json")
recount(recs, summary)
lines = open(f"{D}/action-words/action-words.json", encoding="utf-8").read().splitlines()
check(len(lines) == len(recs), "aw count")
for rec, line in zip(recs, lines):
    row = json.loads(line)
    check(row["Operation"] == rec["event_type"] and row["Id"] == rec["id"] and row["UserId"] == rec["actor_user"]
          and row["ClientIP"] == rec["ips"]["client"], f"aw {rec['n']}")
    check(summary["action_by_event_type"][row["Operation"]]["action"] == rec["action"], "aw action")
    flat = json.dumps(row, ensure_ascii=False)
    for name, value in rec["pairs"] + rec["decoys"]:
        check(json.dumps(value, ensure_ascii=False)[1:-1] in flat, f"aw value {rec['n']} {name}")

# ---- survey-growth
import datetime as dt


def spread_order(n):
    # FeedSampling.spreadOrder, ported again here (not imported from the generator).
    order = []
    for i in (n - 1, 0):
        if i not in order:
            order.append(i)
    pending = [(0, n - 1)]
    while pending:
        lo, hi = pending.pop(0)
        if hi - lo >= 2:
            mid = (lo + hi) // 2
            if mid not in order:
                order.append(mid)
            pending += [(lo, mid), (mid, hi)]
    return order + [i for i in range(n) if i not in order]


def pick(creates, count, skip):
    start, end = min(creates.values()), max(creates.values()) + 1
    width = max(1, (end - start) // count)
    picked = []
    for bucket in spread_order(count):
        lo = start + bucket * width
        hi = end if bucket == count - 1 else start + (bucket + 1) * width
        rows = [s for s in creates if lo <= creates[s] <= hi]
        rows.sort(key=lambda s: creates[s], reverse=bucket != 0)
        for s in rows[:len(skip) + len(picked) + 1]:
            if s not in skip and s not in picked:
                picked.append(s)
                break
    for s in sorted(creates, key=lambda s: creates[s], reverse=True)[:len(skip) + count * 2]:
        if len(picked) >= count:
            break
        if s not in skip and s not in picked:
            picked.append(s)
    return picked


summary, recs = load_expected(f"{D}/survey-growth/survey-growth-expected.json")
recount(recs, summary)
main = json.load(open(f"{D}/survey-growth/survey-growth.json"))["streams"]
later = json.load(open(f"{D}/survey-growth/survey-growth-later.json"))["streams"]
check(not os.path.exists(f"{D}/survey-growth/survey-growth-batch1.json"), "batch files dropped")
allst = main + later
it = iter(recs)
shapes_by_stream = {}
for s, parts in enumerate(allst, start=1):
    for p, part in enumerate(parts):
        for i, line in enumerate(part["lines"]):
            rec = next(it)
            check((rec["stream"], rec["part"], rec["line"]) == (s, p + 1, i + 1), "sg pos")
            in_order(line, rec["pairs"], f"sg {rec['n']}")
            m = re.match(r"<134> \S+ GMT (\S+) 0-PPE-\d : default (\S+) (\S+) ", line)
            check(m.group(1) == part["meta"]["RemoteHost"], "sg host")
            check(rec["event_type"].startswith(f"{m.group(2)} {m.group(3)}"), f"sg type {rec['n']}")
            shape = rec["event_type"] + (" (with Browser_type, SSLVPN_client_type, Group(s))"
                                         if "Browser_type" in line and m.group(3) == "LOGIN" else "")
            check(shape == rec["shape"], f"sg shape {rec['n']}")
            shapes_by_stream.setdefault(s, set()).add(shape)
check(next(it, None) is None, "sg records left over")


def created(parts):
    return int(dt.datetime.strptime(parts[0]["meta"]["ReceivedTime"], "%Y-%m-%dT%H:%M:%S.000Z")
               .replace(tzinfo=dt.timezone.utc).timestamp() * 1000)


creates = {s: created(parts) for s, parts in enumerate(main, start=1)}
gaps = sorted(b - a for a, b in zip(sorted(creates.values()), sorted(creates.values())[1:]))
check(gaps[0] >= 7 * 60000 and gaps[-1] <= 13 * 60000, f"sg gaps {gaps[0]}..{gaps[-1]}")
check((max(creates.values()) - min(creates.values())) >= 3 * 86400000 - 13 * 60000, "sg 3 days")
newest = max(creates.values())
latest48 = [s for s in creates if creates[s] > newest - 48 * 3600000]
reads = {"spread_35": pick(creates, 35, set())}
reads["spread_40_after_35"] = pick(creates, 40, set(reads["spread_35"]))
reads["spread_40_fresh"] = pick(creates, 40, set())
reads["default_10"] = pick(creates, 10, set())
for k in reads:
    check(reads[k] == summary["selection"]["reads"][k], f"sg read {k} differs")
reads["latest_48h_all"] = latest48
reads["later_streams"] = list(range(len(main) + 1, len(allst) + 1))
check(latest48[0] == summary["latest_48h"]["first_stream"] and len(latest48) == summary["latest_48h"]["count"],
      "sg latest 48h")
found_by = {sh: [k for k, ss in reads.items() if any(sh in shapes_by_stream.get(s, ()) for s in ss)]
            for sh in sorted({x for v in shapes_by_stream.values() for x in v})}
check(found_by == summary["shapes"]["found_by"], "sg found_by")
want = {"only_in_latest_48h_all": ["SSLVPN LOGIN (with Browser_type, SSLVPN_client_type, Group(s))",
                                   "SSLVPN Message TECHSUPPORT/SSO"],
        "new_in_spread_40_after_35": ["AAA LOGIN_FAILED", "SSLVPN Message TECHSUPPORT/LAUNCH",
                                      "SSLVPN Message TECHSUPPORT/LOGIN"],
        "only_in_later_streams": ["SSLVPN ICASTART"]}
for k, v in want.items():
    check(summary["shapes"][k] == v, f"sg {k}: {summary['shapes'][k]}")
check(not any("spread" in r_ for sh in want["only_in_latest_48h_all"] for r_ in found_by[sh]), "sg (a) in a spread")

# Off-peak: a stream created on a weekday from 07:00 to 20:00 GMT is busy, else quiet. Quiet streams hold a record a
# part and only the background shapes; busy ones more, and every user-driven shape is in busy streams only.
all_creates = {s: created(parts) for s, parts in enumerate(allst, start=1)}


def activity_at(ms):
    t = dt.datetime.fromtimestamp(ms / 1000, dt.timezone.utc)
    return "busy" if t.weekday() < 5 and 7 <= t.hour < 20 else "quiet"


acts = {s: activity_at(ms) for s, ms in all_creates.items()}
held = Counter(rec["stream"] for rec in recs)
background = {"SSLVPN TCPCONNSTAT", "SSLVPN UDPFLOWSTAT", "SSLVPN LOGOUT"}
check(sorted(summary["activity"]["quiet_shapes"]) == sorted(background), "sg quiet shapes")
days = {dt.datetime.fromtimestamp(ms / 1000, dt.timezone.utc).weekday() for ms in creates.values()}
check(days & {5, 6}, "sg no weekend day in the feed's span")
per = {row["stream"]: row for row in summary["per_stream"]}
check(sorted(per) == sorted(all_creates), "sg per_stream streams")
for s, parts in enumerate(allst, start=1):
    check(per[s]["activity"] == acts[s], f"sg activity {s}")
    check(per[s]["records"] == held[s], f"sg records {s}")
    if acts[s] == "quiet":
        check(all(len(part["lines"]) == 1 for part in parts), f"sg quiet stream {s} not a record a part")
        check(shapes_by_stream[s] <= background, f"sg quiet stream {s} holds {shapes_by_stream[s] - background}")
    else:
        check(all(len(part["lines"]) >= 2 for part in parts), f"sg busy stream {s} has a part of one record")
user_driven = {sh for v in shapes_by_stream.values() for sh in v} - background
check(not any(sh in shapes_by_stream[s] for s in acts if acts[s] == "quiet" for sh in user_driven),
      "sg a user-driven shape in a quiet stream")


def share(ss):
    quiet = [s for s in ss if acts[s] == "quiet"]
    n_held = sum(held[s] for s in ss)
    n_quiet = sum(held[s] for s in quiet)
    return {"streams": len(ss), "quiet_streams": len(quiet), "quiet_share": round(len(quiet) / len(ss), 3),
            "records": n_held, "quiet_records": n_quiet,
            "quiet_record_share": round(n_quiet / n_held, 3) if n_held else 0.0}


for k, ss in reads.items():
    check(summary["selection"]["quiet_share"][k] == share(ss), f"sg quiet_share {k}")
check(summary["activity"]["feed"] == share(list(creates)), "sg activity feed")
# The trap: a spread over the feed's life lands on quiet streams as often as the quiet hours come, far more than
# the share of the records they hold, and more than reading every stream of the latest 48 hours does.
feed_share = share(list(creates))
for k in ("spread_35", "spread_40_after_35"):
    check(share(reads[k])["quiet_share"] > feed_share["quiet_record_share"] + .1, f"sg {k} not mostly quiet")
    check(share(reads[k])["quiet_share"] > share(latest48)["quiet_share"], f"sg {k} less quiet than the 48 hours")

# ---- search-view
summary, recs = load_expected(f"{D}/search-view/search-view-expected.json")
recount(recs, summary)
sv_streams = json.load(open(f"{D}/search-view/search-view.json", encoding="utf-8"))["streams"]
by_pos = {(r_["stream"], r_["part"], r_["line"]): r_ for r_ in recs}
endpoints = {(u.split("/", 3)[2], "/" + u.split("/", 3)[3].split("?")[0], u.split("?")[1].rstrip("="))
             for u in summary["search_endpoints"]}
sv_header = re.compile(r"<134> (\d\d/\d\d/\d{4}:\d\d:\d\d:\d\d) GMT (ns0[12]) 0-PPE-\d : default SSLVPN HTTPREQUEST "
                       r"(\d+) 0 : (.*)$")
doc_ip = re.compile(r"^(192\.0\.2|198\.51\.100|203\.0\.113)\.\d+$")
seen, last_created, sv_shapes = 0, "", Counter()
for s, parts in enumerate(sv_streams):
    created = parts[0]["meta"]["ReceivedTime"]
    check(created > last_created, f"sv stream {s + 1} created out of order")
    last_created = created
    check(all(part["meta"]["ReceivedTime"] <= created for part in parts), f"sv stream {s + 1} create time")
    check(summary["streams"][s] == {"stream": s + 1, "create_time": created,
                                    "records": sum(len(part["lines"]) for part in parts)}, f"sv stream {s + 1}")
    for p, part in enumerate(parts):
        for i, line in enumerate(part["lines"]):
            rec = by_pos[(s + 1, p + 1, i + 1)]
            seen += 1
            m = sv_header.match(line)
            check(m and m.group(2) == part["meta"]["RemoteHost"] == rec["host"], f"sv header {rec['n']}")
            body = m.group(4)
            in_order(line, rec["pairs"], f"sv {rec['n']}")
            # The body's items, re-read: " - " between them, SessionId's dash glued to its value.
            items = re.split(r"(?<=\d)- (?=User )| - ", body)
            got = []
            for item in items:
                k, v = (item.split(": ", 1) if item.startswith("SessionId: ") else item.split(" ", 1))
                got.append([k, v[1:-1] if v.startswith('"') and v.endswith('"') else v])
            check(got == [p_[:2] for p_ in rec["pairs"]], f"sv items {rec['n']}")
            pairs = dict(got)
            check(doc_ip.match(pairs["Client_ip"]) is not None, f"sv client ip {rec['n']}")
            url = pairs["HTTP_resource_accessed"]
            host_, rest = url[len("https://"):].split("/", 1)
            path, _, qs = ("/" + rest).partition("?")
            check(host_.endswith(".example.org"), f"sv domain {rec['n']}")
            params = dict(kv.split("=", 1) for kv in qs.split("&")) if qs else {}
            endpoint = [e for e in endpoints if e[0] == host_ and e[1] == path]
            search = bool(endpoint)
            check(search == (rec["event_type"] == "search"), f"sv kind {rec['n']}")
            check(search == bool(pairs.get("SearchString")), f"sv SearchString iff search {rec['n']}")
            if search:
                check(unquote_plus(params[endpoint[0][2]]) == pairs["SearchString"] == rec["query"],
                      f"sv query {rec['n']}")
            else:
                check(rec["query"] is None and pairs.get("SearchString", "") == "", f"sv page view {rec['n']}")
                check(rec["search_string"] == ("empty" if "SearchString" in pairs else "absent"),
                      f"sv page view's SearchString {rec['n']}")
                check(not any(e[1] in url for e in endpoints), f"sv page view names a search endpoint {rec['n']}")
            check([pairs["Method"], url, pairs["Status"], pairs["Response_size"]]
                  == [rec["method"], rec["url"], str(rec["status"]), str(rec["size"])], f"sv fields {rec['n']}")
            sv_shapes[rec["shape"]] += 1
check(seen == len(recs), "sv record count")
check(dict(sv_shapes) == summary["shapes"], "sv shapes")
# A third or so searches; page views with query strings of their own, empty and absent SearchStrings all there.
share = summary["event_types"]["search"] / len(recs)
check(.25 <= share <= .4, f"sv search share {share}")
check(summary["shapes"]["page view, query string"] > 0 and summary["search_string"]["page view"]["empty"] > 0
      and summary["search_string"]["page view"]["absent"] > 0, "sv page view shapes")
check(300 <= len(recs) <= 600, "sv size")

print("\n".join(problems[:40]) if problems else "all checks passed")
print(len(problems), "problems")
