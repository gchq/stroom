# Synthetic event data for Stroom AI's eval cases from the 2026-12-01 testing (NetScaler syslog onboarding; Windows
# event XML held in an Azure Log Analytics export) and the variations explored then. Not real data: every person,
# host, tenant, id and address is invented (example.org/.example names, 192.0.2.0/24, 198.51.100.0/24,
# 203.0.113.0/24, 2001:db8::/32 and private ranges), but each set is modelled as closely as we could on a real log
# source's tables, columns, field names, message formats, value shapes and quirks. Each set has its own seeded random,
# so changing one set leaves the others' bytes the same. Each set also writes <set>-expected.json: what was planted,
# per record (its event type, actor and target users, IPs, and every name/value pair a correct translation carries)
# and a summary (counts per event type, distinct names).
#
# The sets, the real source each models, and what is simplified:
#   law            An Azure Log Analytics workspace's data export (the Data Export rule's JSON lines: a blob an hour a
#                  table, in a container am-<table>), forwarded to Stroom a blob a part, an hour a stream. Tables:
#                  SecurityEvent (its own sparse columns AND EventData, the event's XML, so the two overlap as they
#                  do in reality, with the \r\n indents the table keeps), Event (System and Application logs: EventData
#                  as a DataItem wrapping EventData, named Data or a classic provider's unnamed Data, and ParameterXml's
#                  unnamed Param siblings), AuditLogs (Entra ID: dynamic columns as JSON text, modifiedProperties'
#                  old and new values JSON-encoded strings, some columns double-encoded), CommonSecurityLog (CEF parsed
#                  into columns, the rest in AdditionalExtensions as k=v;k=v), and Syslog (NetScaler ns.log bodies,
#                  whose non-RFC 3164 header leaves HostName the sender's address and no ProcessName, and Linux sshd).
#                  Simplified: only the commonly used Data of each event id (not every one Windows writes); a subset of
#                  each table's columns; empty columns left out (as the export does); TenantId/_ResourceId invented.
#   xml-awkward    XML one record a line, as collectors write it: Windows events forwarded by WEF (Security events
#                  with RenderingInfo, whose Message holds "Label:\tValue" lines; 1102 LogFileCleared and
#                  TerminalServices 21/25 in UserData, not Data; 4719's comma-separated list), Sysmon Operational
#                  (Hashes "SHA1=...,MD5=...,SHA256=...,IMPHASH=..." in one Data), log4j 1.x XMLLayout (log4j: prefix,
#                  <log4j:data name= value=/> attribute-only pairs, CDATA messages holding JSON or k=v) and a SOAP
#                  request whose element holds JSON (and a rich-text note of mixed content). Each also as fragments:
#                  Windows records as bare <System>...</System><EventData>... (no root, no namespace), log4j records as
#                  XMLLayout writes them (the log4j: prefix not declared: a reader's wrapper declares it), SOAP as a
#                  Header and a Body each declaring its prefix. Simplified: the standalone log4j lines declare
#                  xmlns:log4j themselves (XMLLayout never does); RenderingInfo messages are shortened.
#   kv-bodies      Syslog lines from real devices, a body format an event type: NetScaler ns.log (SSLVPN LOGIN, LOGOUT,
#                  TCPCONNSTAT, UDPFLOWSTAT, HTTPREQUEST, ICASTART, ICAEND_CONNSTAT, the "Message" TECHSUPPORT traces
#                  with [..][Remote ip = ..] brackets and {k=v,..} braces, AAA LOGIN_FAILED with a run-on Browser),
#                  FortiGate (k=v and k="v w", escaped quotes), Linux auditd through audispd (msg= twice, the second
#                  a quoted k=v list, hex-encoded cmd=, ENRICHED's \x1d-separated names), Cisco ASA (prose with
#                  parentheses, " : k = v" lists, masked user), sshd prose, an application's log4j line with JSON
#                  after words or a "k: v | k: v" audit, and nginx's access log with a query string (& pairs, repeated
#                  keys, + and %20). Simplified: one appliance a device type; each type's own field set.
#   action-words   Microsoft 365 unified audit log records (the Management Activity API's JSON, one a line):
#                  SharePoint file operations and searches, Power BI report views and exports, Endpoint DLP prints and
#                  copies to removable media, Exchange mailbox access, moves and deletes. Each operation has few
#                  placeable fields (UserId, ClientIP, device, ObjectId) and its own; some carry fields or values that
#                  name another action (OperationCount, DoNotDistributeEvent, ConsumptionMethod, "Deleted Items")
#                  which must not change the operation's action. Simplified: a subset of each record type's fields.
#   survey-growth  A NetScaler's ns.log as one feed of streams of two parts (ns01, ns02), as a proxy aggregates them,
#                  a stream every 7 to 13 minutes over 3 days, all there before the onboarding starts (so the latest
#                  48 hours hold some 288 of them). Most streams hold SSLVPN LOGIN, LOGOUT, TCPCONNSTAT and
#                  UDPFLOWSTAT. The rarer shapes are planted by which reads find them, worked out by a port of
#                  survey_feed's stream pick (FeedSampling.pickSpread: by create time, in bisection order): a first
#                  survey of 35 streams spread over the feed's life misses them all; a second of 40 (the user's
#                  "latest 48 hours", which survey_feed can only take as max_streams, continuing the build's survey,
#                  so skipping the 35 read) finds AAA LOGIN_FAILED and the TECHSUPPORT LAUNCH and LOGIN traces; only
#                  reading every stream of the latest 48 hours finds the TECHSUPPORT SSO trace and LOGIN with
#                  Browser_type, SSLVPN_client_type and Group(s). Each stream's planned create time is its first
#                  part's ReceivedTime header (the loader must store each stream with that create time, or all
#                  shifted by the same amount, for the plan to hold). Three newer streams that arrive during the build
#                  (survey-growth-later.json) bring one more shape, SSLVPN ICASTART. Off-peak: the 3 days run from a
#                  Sunday morning, so a weekend day and two nights; a stream created on a weekday from 07:00 to 20:00
#                  GMT is busy (its parts two records each, now and then three, any shape), any other quiet (a record
#                  a part, only TCPCONNSTAT, UDPFLOWSTAT and now and then a LOGOUT: what keeps running overnight),
#                  and every user-driven shape (LOGIN, AAA LOGIN_FAILED, the TECHSUPPORT traces, ICASTART) is in busy
#                  streams only. A spread's buckets are equal spans of time, so some 60% of a spread over the feed's
#                  life are quiet streams, which hold some 40% of the records and none of the user-driven shapes
#                  (summary.selection.quiet_share). Simplified: few records a part, to keep the files under 1 MB.
#   search-view    A NetScaler's ns.log over a working day (2026-11-26, 07:00 to 19:00 GMT), as one feed of 4 streams
#                  of two parts (ns01, ns02): SSLVPN HTTPREQUEST records of the users' requests to the intranet sites
#                  behind the gateway, "Key value" items as kv-bodies' NetScaler records, the request's Method,
#                  HTTP_resource_accessed (the URL), Status, Response_size and SearchString among them. About a third
#                  are site searches (intranet.example.org/search?q=, docs.example.org/portal/find?term=): SearchString
#                  what the person typed, the URL's parameter holding it encoded (+, %26, %25, %C3%A9). The rest are
#                  page views, some with query strings of their own (?page=2, ?lang=en, ?id=...), their SearchString
#                  empty or not written. Both kinds share the module and event (SSLVPN HTTPREQUEST), so the search is
#                  told by its SearchString (user note 5, 2026-12-01: SearchString written as a View). Simplified:
#                  the Method, Status, Response_size and SearchString items are a site's own additions to the
#                  HTTPREQUEST record (the appliance's own logs only the resource), named as the others are.
#
# Usage: python3 eval-1201-generator.py <dir>
# Writes, under <dir>:
#   law/law.json                  {"streams": [[{"meta": {...}, "lines": [...]}, ...], ...]}: 2 streams (an hour
#                                 each), a part a table's blob, each part's meta its container and blob path.
#   law/law-1.json, law-2.json    Each stream's lines as one JSON lines file (its parts one after another).
#   law/law-expected.json
#   xml-awkward/{windows-forwarded,log4j,soap}.xml            A record a line, each with a single root.
#   xml-awkward/{windows-forwarded,log4j,soap}-fragments.xml  The same records as fragments, no single root.
#   xml-awkward/xml-awkward-expected.json
#   kv-bodies/kv-bodies.log       Syslog lines, a device and an event type's own body format each.
#   kv-bodies/kv-bodies-expected.json
#   action-words/action-words.json  JSON lines, one audit record each.
#   action-words/action-words-expected.json
#   survey-growth/survey-growth.json  The feed's streams ({"streams": ...} as law.json).
#   survey-growth/survey-growth-later.json  The 3 newer streams that arrive during the build.
#   survey-growth/survey-growth-expected.json
#   search-view/search-view.json  The feed's streams ({"streams": ...} as law.json).
#   search-view/search-view-expected.json
import datetime as dt
import json
import os
import random
import sys
import uuid
from urllib.parse import quote, quote_plus, unquote_plus

OUT = sys.argv[1]
PEOPLE = ["ari.bloom", "bea.okafor", "cal.mendes", "dee.ronan", "eli.vasquez", "fay.lindqvist", "gus.pereira",
          "hana.ito", "ivo.marsh", "jun.sato"]
ADMINS = ["adm-ari.bloom", "adm-gus.pereira"]
DOMAIN = "EXAMPLE"
SID_BASE = "S-1-5-21-1004336348-1177238915-682003330-"
UA = ["Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15",
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0",
      "CitrixReceiver/24.9.0 Windows/10.0"]


# ---------------------------------------------------------------------------------------------------------------------
# Shared helpers

def guid(r):
    return str(uuid.UUID(int=r.getrandbits(128), version=4))


def ext_ip(r):
    return r.choice(["198.51.100", "203.0.113", "192.0.2"]) + f".{r.randint(2, 254)}"


def int_ip(r):
    return f"10.{r.randint(1, 3)}.{r.randint(0, 20)}.{r.randint(2, 254)}"


def v6(r):
    return f"2001:db8:{r.randint(1, 0xfff):x}::{r.randint(1, 0xffff):x}"


def sid(user):
    return SID_BASE + str(1105 + (PEOPLE + ADMINS).index(user))


def xesc(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def xattr(s):
    return xesc(s).replace('"', "&quot;")


def iso7(t):
    return t.strftime("%Y-%m-%dT%H:%M:%S.") + f"{t.microsecond:06d}0Z"


def iso3(t):
    return t.strftime("%Y-%m-%dT%H:%M:%S.") + f"{t.microsecond // 1000:03d}Z"


def bsd(t):
    return t.strftime("%b ") + f"{t.day:2d}" + t.strftime(" %H:%M:%S")


def write_text(path, lines):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")


def write_streams(path, streams):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        json.dump({"streams": streams}, f, indent=1, ensure_ascii=False)
        f.write("\n")


def write_expected(path, summary, records, about, compact=False, rows=None):
    # The summary pretty, the records a line each, so a diff shows the record that changed (compact: without the
    # spaces after separators, for a set with many records). rows: the summary's last key, a list written an item a
    # line as the records are (a summary row per stream, say).
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write('{\n "about": ' + json.dumps(about, ensure_ascii=False) + ',\n')
        separators = (",", ":") if compact else None
        if rows is None:
            f.write(' "summary": ' + json.dumps(summary, indent=1, ensure_ascii=False).replace("\n", "\n ") + ',\n')
        else:
            assert list(summary)[-1] == rows, f"{rows} is not the summary's last key"
            rest = {k: v for k, v in summary.items() if k != rows}
            head = json.dumps(rest, indent=1, ensure_ascii=False).replace("\n", "\n ")[:-2]
            f.write(' "summary": ' + head + ',\n  ' + json.dumps(rows) + ': [\n')
            f.write(",\n".join("   " + json.dumps(row, ensure_ascii=False, separators=separators)
                               for row in summary[rows]))
            f.write("\n  ]\n },\n")
        f.write(' "records": [\n')
        f.write(",\n".join("  " + json.dumps(rec, ensure_ascii=False, separators=separators) for rec in records))
        f.write("\n ]\n}\n")


def summarise(records, names_key="pairs"):
    counts, names = {}, {}
    for rec in records:
        et = rec["event_type"]
        counts[et] = counts.get(et, 0) + 1
        for p in rec.get(names_key, []):
            if p[0] is not None:
                names.setdefault(et, set()).add(p[0])
    return {"records": len(records),
            "event_types": dict(sorted(counts.items())),
            "names_by_event_type": {k: sorted(v) for k, v in sorted(names.items())}}


def pair(name, value, raw=None):
    # A name/value pair as the expected files hold it: [name, value], or [name, value, raw] when the text written
    # differs from the value (quoted, escaped, encoded).
    return [name, value] if raw is None or raw == value else [name, value, raw]


# ---------------------------------------------------------------------------------------------------------------------
# NetScaler ns.log bodies (kv-bodies, law's Syslog table, survey-growth). ns.log's own header:
# "<PRI> MM/DD/YYYY:HH:MM:SS GMT <host> 0-PPE-<n> : default <module> <event> <seq> 0 : <body>". The body is "Key value"
# items joined by " - ", with the appliance's quirks: "SessionId: 42- User" (no space before the dash), two spaces
# after a Duration, an empty customername, "username:domainname bob:EXAMPLE", "Access Allowed".

def ns_time(t):
    return t.strftime("%m/%d/%Y:%H:%M:%S GMT")


def ns_body(items):
    out = []
    for i, (k, v, quoted) in enumerate(items):
        if i:
            out.append("- " if items[i - 1][0] == "SessionId" else " - ")
        if k == "SessionId":
            out.append(f"SessionId: {v}")
        elif k == "Duration":
            out.append(f"Duration {v} ")
        else:
            out.append(f'{k} "{v}"' if quoted else f"{k} {v}")
    return "".join(out)


def ns_pairs(items):
    return [pair(k, v, f'"{v}"' if q else None) for k, v, q in items]


class Ns:
    """An appliance's sessions, so a user's LOGIN, its connections and LOGOUT agree."""

    APPS = ["Desk Pro 7", "Ledger Client", "Finance Desktop", "Notes Viewer"]
    GROUPS = ["VPN-Users", "VPN-Finance", "N/A"]

    def __init__(self, r, host, vserver):
        self.r, self.host, self.vserver, self.seq, self.session = r, host, vserver, r.randint(10000, 90000), 0

    def header(self, t, module, event):
        self.seq += self.r.randint(1, 40)
        return f"{ns_time(t)} {self.host} 0-PPE-{self.r.randint(0, 3)} : default {module} {event} {self.seq} 0 : "

    def ctx(self, user, ip):
        self.session += self.r.randint(1, 9)
        return [("Context", f"{user}@{ip}", False), ("SessionId", str(self.session), False), ("User", user, False),
                ("Client_ip", ip, False), ("Nat_ip", "Mapped Ip" if self.r.random() < .6 else int_ip(self.r),
                                            self.r.random() < .6),
                ("Vserver", f"{self.vserver}:443", False)]

    def make(self, t, kind, user, ip, new_fw=True, groups=True):
        """One message: (event type, ns.log text after the PRI, header fields, pairs, prose, ips)."""
        r = self.r
        prose = None
        ips = {"client": ip}
        if kind == "LOGIN":
            module, event = "SSLVPN", "LOGIN"
            items = self.ctx(user, ip)
            # Fix the Nat_ip quoting: "Mapped Ip" is quoted, an address is not.
            items[4] = ("Nat_ip", items[4][1], items[4][1] == "Mapped Ip")
            if new_fw:
                items += [("Browser_type", r.choice(UA), True),
                          ("SSLVPN_client_type", r.choice(["ICA", "Agent", "ClientlessAccess"]), False),
                          ("Group(s)", r.choice(self.GROUPS), True)]
        elif kind in ("LOGOUT", "TCPCONNSTAT", "UDPFLOWSTAT", "HTTPREQUEST"):
            module, event = "SSLVPN", kind
            items = self.ctx(user, ip)
            items[4] = ("Nat_ip", items[4][1], items[4][1] == "Mapped Ip")
            start = t - dt.timedelta(seconds=r.randint(5, 7200))
            dur = t - start
            hms = f"{dur.seconds // 3600:02d}:{dur.seconds % 3600 // 60:02d}:{dur.seconds % 60:02d}"
            if kind == "HTTPREQUEST":
                items.append(("HTTP_resource_accessed", r.choice(
                    ["/Citrix/StoreWeb/Resources/List", "/vpn/index.html", "/logon/LogonPoint/tmindex.html",
                     "/Citrix/StoreWeb/Resources/LaunchIca/RGVzayBQcm8gNw--.ica?CsrfToken=" + guid(r)[:8]]), False))
            else:
                if kind != "LOGOUT":
                    dst = f"{int_ip(r)}:{r.choice([443, 445, 3389, 53, 2598])}"
                    items += [("Source", f"{items[4][1] if items[4][1] != 'Mapped Ip' else int_ip(r)}:"
                                         f"{r.randint(1024, 65535)}", False), ("Destination", dst, False)]
                    ips["destination"] = dst.rsplit(":", 1)[0]
                items += [("Start_time", ns_time(start), True), ("End_time", ns_time(t), True), ("Duration", hms, False)]
                if kind == "LOGOUT":
                    items += [("Http_resources_accessed", str(r.randint(0, 40)), False),
                              ("NonHttp_services_accessed", str(r.randint(0, 5)), False),
                              ("Total_TCP_connections", str(r.randint(0, 90)), False),
                              ("Total_UDP_flows", str(r.randint(0, 20)), False),
                              ("Total_policies_allowed", str(r.randint(0, 90)), False),
                              ("Total_policies_denied", str(r.randint(0, 3)), False)]
                items += [("Total_bytes_send", str(r.randint(200, 900000)), False),
                          ("Total_bytes_recv", str(r.randint(200, 9000000)), False)]
                if kind != "UDPFLOWSTAT":
                    items += [("Total_compressedbytes_send", "0", False), ("Total_compressedbytes_recv", "0", False),
                              ("Compression_ratio_send", "0.00%", False), ("Compression_ratio_recv", "0.00%", False)]
                if kind == "LOGOUT":
                    items.append(("LogoutMethod", r.choice(["Explicit", "TimedOut", "Explicit"]), True))
                else:
                    items.append(("Access", r.choice(["Allowed"] * 6 + ["Denied"]), False))
            if groups:
                items.append(("Group(s)", r.choice(self.GROUPS), True))
        elif kind == "LOGIN_FAILED":
            module, event = "AAA", "LOGIN_FAILED"
            items = [("User", user, False), ("Client_ip", ip, False),
                     ("Failure_reason", r.choice(["Invalid credentials", "User does not exist",
                                                  "Account locked out"]), True),
                     ("Browser", r.choice(UA), False)]
        elif kind in ("ICASTART", "ICAEND_CONNSTAT"):
            module, event = "SSLVPN", kind
            dst = int_ip(r)
            ips["destination"] = dst
            start = t - dt.timedelta(seconds=r.randint(30, 9000))
            items = [("Source", f"{ip}:{r.randint(1024, 65535)}", False), ("Destination", f"{dst}:2598", False),
                     ("customername", "", False), ("username:domainname", f"{user}:{DOMAIN}", False)]
            if kind == "ICASTART":
                items += [("applicationName", r.choice(self.APPS), False), ("startTime", ns_time(start), True)]
            else:
                dur = t - start
                items += [("startTime", ns_time(start), True), ("endTime", ns_time(t), True),
                          ("Duration", f"{dur.seconds // 3600:02d}:{dur.seconds % 3600 // 60:02d}:"
                                       f"{dur.seconds % 60:02d}", False),
                          ("Total_bytes_send", str(r.randint(2000, 9000000)), False),
                          ("Total_bytes_recv", str(r.randint(2000, 90000000)), False),
                          ("Total_compressedbytes_send", "0", False), ("Total_compressedbytes_recv", "0", False),
                          ("Compression_ratio_send", "0.00%", False), ("Compression_ratio_recv", "0.00%", False)]
            items.append(("connectionId", f"{r.getrandbits(48):012x}", False))
        elif kind == "TECHSUPPORT":
            # "SSLVPN Message": a quoted trace from the VPN daemon, [..] tags, "[Key = value]" items, a "Message = "
            # item and a {k=v,k=v} detail.
            module, event = "SSLVPN", "Message"
            port = r.randint(1024, 65535)
            tag, line_no, message, detail = r.choice([
                ("LAUNCH", 8889, "Launch requested",
                 [("sta-server", f"sta{r.randint(1, 2)}.corp.example.org"), ("type", "ica")]),
                ("LOGIN", 5120, "Session created",
                 [("session-id", str(r.randint(1000, 9999))), ("vserver", self.vserver)]),
                ("SSO", 2214, "SSO credentials sent to backend",
                 [("backend", f"https://storefront{r.randint(1, 2)}.corp.example.org/Citrix/StoreWeb"),
                  ("method", "form")])])
            uid = guid(r)
            text = (f'"ns_vpn_csg.c:{line_no} [TECHSUPPORT][{tag}][Remote ip = {ip}:{port}][Username = {user}] '
                    f'[ICAUUID={uid}] Message = {message} {{' + ",".join(f"{k}={v}" for k, v in detail) + '}"')
            pairs = [pair("Remote ip", f"{ip}:{port}"), pair("Username", user), pair("ICAUUID", uid),
                     pair("Message", message)] + [pair(k, v) for k, v in detail]
            prose = f"ns_vpn_csg.c:{line_no} [TECHSUPPORT][{tag}]"
            head = self.header(t, module, event)
            return (f"SSLVPN Message TECHSUPPORT/{tag}", head + " " + text,
                    {"module": module, "event": event}, pairs, prose, ips)
        else:
            raise ValueError(kind)
        head = self.header(t, module, event)
        et = f"{module} {event}"
        return et, head + ns_body(items), {"module": module, "event": event}, ns_pairs(items), prose, ips


# ---------------------------------------------------------------------------------------------------------------------
# Windows Security event data (law's SecurityEvent, xml-awkward's forwarded events): the Data an event id carries, in
# Windows' order, and the SecurityEvent columns the table fills from them.

ACTIVITY = {4624: "An account was successfully logged on.", 4625: "An account failed to log on.",
            4634: "An account was logged off.", 4688: "A new process has been created.",
            4663: "An attempt was made to access an object.",
            4670: "Permissions on an object were changed.", 4720: "A user account was created.",
            4719: "System audit policy was changed.",
            5156: "The Windows Filtering Platform has permitted a connection."}
TASK = {4624: 12544, 4625: 12544, 4634: 12545, 4688: 13312, 4663: 12800, 4670: 13570, 4720: 13824, 4719: 13568,
        5156: 12810}
LOGON_TYPES = {"2": "2 - Interactive", "3": "3 - Network", "5": "5 - Service", "10": "10 - RemoteInteractive"}
PROCS = [("C:\\Windows\\System32\\cmd.exe", "cmd.exe /c whoami /groups"),
         ("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe",
          "powershell.exe -NoProfile -ExecutionPolicy Bypass -File C:\\Scripts\\Sync-Shares.ps1"),
         ("C:\\Windows\\System32\\net.exe", "net  group \"Domain Admins\" /domain"),
         ("C:\\Program Files\\Ledger\\LedgerClient.exe", "\"C:\\Program Files\\Ledger\\LedgerClient.exe\" --profile=fin"),
         ("C:\\Windows\\System32\\reg.exe", "reg query HKLM\\Software\\Policies /s")]
FILES = ["\\Device\\HarddiskVolume3\\Shares\\Finance\\Q3 forecast.xlsx",
         "\\Device\\HarddiskVolume3\\Shares\\HR\\Payroll\\2026-11.csv",
         "\\Device\\HarddiskVolume3\\Shares\\Projects\\Kestrel\\design notes.docx",
         "C:\\Windows\\System32\\drivers\\etc\\hosts"]


def subject(r, user=None, computer="DC01"):
    if user is None:
        return [("SubjectUserSid", "S-1-5-18"), ("SubjectUserName", f"{computer}$"), ("SubjectDomainName", DOMAIN),
                ("SubjectLogonId", "0x3e7")]
    return [("SubjectUserSid", sid(user)), ("SubjectUserName", user), ("SubjectDomainName", DOMAIN),
            ("SubjectLogonId", f"0x{r.randint(0x10000, 0xfffffff):x}")]


def security_data(r, eid, computer):
    """The event's Data, its actor and target users and its IPs."""
    short = computer.split(".")[0].upper()
    user = r.choice(PEOPLE)
    actor, target, ips = None, None, {}
    if eid in (4624, 4625):
        lt = r.choice(["2", "3", "3", "3", "10", "5"]) if eid == 4624 else r.choice(["3", "3", "10", "2"])
        ip = "-" if lt in ("2", "5") else (v6(r) if r.random() < .15 else ext_ip(r) if lt == "10" else int_ip(r))
        port = "-" if ip == "-" else str(r.randint(49152, 65535)) if lt != "3" else "0"
        target_user = "svc-backup" if lt == "5" else user
        d = subject(r) + [("TargetUserSid", "S-1-0-0" if eid == 4625 else sid(target_user) if target_user in PEOPLE
                           else SID_BASE + "1300"), ("TargetUserName", target_user), ("TargetDomainName", DOMAIN)]
        if eid == 4625:
            d += [("Status", "0xc000006d"), ("FailureReason", "%%2313"),
                  ("SubStatus", r.choice(["0xc000006a", "0xc0000064"]))]
        else:
            d += [("TargetLogonId", f"0x{r.randint(0x10000, 0xfffffff):x}")]
        # The process names keep the trailing spaces Windows pads them with.
        d += [("LogonType", lt), ("LogonProcessName", {"2": "User32 ", "10": "User32 ", "5": "Advapi  "}.get(
            lt, "NtLmSsp " if r.random() < .3 else "Kerberos")),
              ("AuthenticationPackageName", "Negotiate" if lt in ("2", "10", "5") else r.choice(["NTLM", "Kerberos"])),
              ("WorkstationName", "-" if lt == "5" else f"WS-{r.randint(100, 999):04d}"),
              ("IpAddress", ip), ("IpPort", port)]
        actor = target_user
        if ip != "-":
            ips["source"] = ip
    elif eid == 4634:
        d = [("TargetUserSid", sid(user)), ("TargetUserName", user), ("TargetDomainName", DOMAIN),
             ("TargetLogonId", f"0x{r.randint(0x10000, 0xfffffff):x}"), ("LogonType", r.choice(["2", "3", "10"]))]
        actor = user
    elif eid == 4688:
        image, cmd = r.choice(PROCS)
        d = subject(r, user) + [("NewProcessId", f"0x{r.randint(0x100, 0x3fff):x}"), ("NewProcessName", image),
                                ("TokenElevationType", r.choice(["%%1936", "%%1938"])),
                                ("ProcessId", f"0x{r.randint(0x100, 0x3fff):x}"),
                                # Empty when command line auditing is off, as on some hosts.
                                ("CommandLine", "" if r.random() < .15 else cmd),
                                ("ParentProcessName", "C:\\Windows\\explorer.exe"),
                                ("MandatoryLabel", "S-1-16-8192")]
        actor = user
    elif eid in (4663, 4670):
        obj = r.choice(FILES)
        d = subject(r, user) + [("ObjectServer", "Security"), ("ObjectType", "File"), ("ObjectName", obj),
                                ("HandleId", f"0x{r.randint(0x100, 0xfff):x}")]
        if eid == 4663:
            d += [("AccessList", "%%4416\r\n\t\t\t\t"), ("AccessMask", "0x1"),
                  ("ProcessId", f"0x{r.randint(0x100, 0x3fff):x}"), ("ProcessName", "C:\\Windows\\explorer.exe"),
                  ("ResourceAttributes", "")]
        else:
            d += [("OldSd", "D:AI(A;ID;FA;;;SY)(A;ID;FA;;;BA)"),
                  ("NewSd", f"D:ARAI(A;;FA;;;{sid(user)})(A;ID;FA;;;SY)(A;ID;FA;;;BA)"),
                  ("ProcessId", f"0x{r.randint(0x100, 0x3fff):x}"), ("ProcessName", "C:\\Windows\\explorer.exe")]
        actor = user
    elif eid == 4720:
        admin = r.choice(ADMINS)
        new = f"{r.choice(['kim', 'lou', 'max', 'nia'])}.{r.choice(['hale', 'ward', 'quinn'])}{r.randint(1, 9)}"
        d = [("TargetUserName", new), ("TargetDomainName", DOMAIN), ("TargetSid", SID_BASE + str(r.randint(2000, 2999)))]
        d += subject(r, admin) + [("PrivilegeList", "-"), ("SamAccountName", new),
                                  ("DisplayName", new.split(".")[0].title() + " " + new.split(".")[1][:-1].title()),
                                  ("UserPrincipalName", f"{new}@corp.example.org"), ("HomeDirectory", "%%1793"),
                                  ("UserAccountControl", "\r\n\t\t%%2080\r\n\t\t%%2082\r\n\t\t%%2084")]
        actor, target = admin, new
    elif eid == 4719:
        admin = r.choice(ADMINS)
        d = subject(r, admin) + [("CategoryId", "%%8274"), ("SubcategoryId", "%%12544"),
                                 ("SubcategoryGuid", "{0CCE9215-69AE-11D9-BED3-505054503030}"),
                                 ("AuditPolicyChanges", r.choice(["%%8449, %%8451", "%%8450", "%%8448, %%8450"]))]
        actor = admin
    elif eid == 5156:
        src, dst = int_ip(r), r.choice([int_ip(r), ext_ip(r)])
        d = [("ProcessID", str(r.randint(4, 9000))),
             ("Application", r.choice(["\\device\\harddiskvolume2\\windows\\system32\\svchost.exe",
                                       "\\device\\harddiskvolume2\\program files\\ledger\\ledgerclient.exe", "System"])),
             ("Direction", r.choice(["%%14592", "%%14593"])), ("SourceAddress", src),
             ("SourcePort", str(r.randint(49152, 65535))), ("DestAddress", dst),
             ("DestPort", str(r.choice([443, 445, 389, 88, 53, 3389]))), ("Protocol", r.choice(["6", "17"])),
             ("FilterRTID", str(r.randint(60000, 90000))), ("LayerName", "%%14611"), ("LayerRTID", "48"),
             ("RemoteUserID", "S-1-0-0"), ("RemoteMachineID", "S-1-0-0")]
        ips = {"source": src, "destination": dst}
    else:
        raise ValueError(eid)
    return d, actor, target, ips


# ---------------------------------------------------------------------------------------------------------------------
# 1. law

def law():
    r = random.Random(12011)
    tenant = guid(r)
    sub = guid(r)
    ws_path = (f"/subscriptions/{sub}/resourcegroups/rg-sentinel/providers/microsoft.operationalinsights/workspaces/"
               f"law-sec-01")
    mg = "00000000-0000-0000-0000-000000000001"
    computers = ["dc01.corp.example.org", "dc02.corp.example.org", "fs02.corp.example.org", "app03.corp.example.org",
                 "ws-0412.corp.example.org"]
    ns = Ns(r, "ns01", "203.0.113.10")
    records = []

    def vm(c):
        return f"/subscriptions/{sub}/resourcegroups/rg-servers/providers/microsoft.compute/virtualmachines/" \
               f"{c.split('.')[0]}"

    def security_event(t):
        computer = r.choice(computers)
        eid = r.choices([4624, 4625, 4634, 4688, 4663, 4670, 4720, 5156], [24, 8, 14, 14, 12, 4, 3, 10])[0]
        data, actor, target, ips = security_data(r, eid, computer)
        xml = ('<EventData xmlns="http://schemas.microsoft.com/win/2004/08/events/event">\r\n'
               + "".join(f'  <Data Name="{n}">{xesc(v)}</Data>\r\n' if v != "" else f'  <Data Name="{n}" />\r\n'
                         for n, v in data) + "</EventData>")
        dmap = dict(data)
        row = {"TenantId": tenant, "TimeGenerated": iso7(t), "SourceSystem": "OpsManager",
               "Account": f"{DOMAIN}\\{actor}" if actor else "", "AccountType": "User" if actor else "",
               "Computer": computer, "EventSourceName": "Microsoft-Windows-Security-Auditing", "Channel": "Security",
               "Task": TASK[eid], "Level": "8", "EventData": xml, "EventID": eid,
               "Activity": f"{eid} - {ACTIVITY[eid]}", "EventOriginId": guid(r), "MG": mg,
               "ManagementGroupName": "AOI-" + tenant, "Keywords": "0x8010000000000000" if eid == 4625
               else "0x8020000000000000"}
        # The columns the table fills from EventData (a sparse few an event; 5156's values are in EventData alone).
        for name in ["SubjectUserSid", "SubjectUserName", "SubjectDomainName", "SubjectLogonId", "TargetUserSid",
                     "TargetUserName", "TargetDomainName", "TargetLogonId", "LogonProcessName",
                     "AuthenticationPackageName", "WorkstationName", "IpAddress", "IpPort", "Status", "SubStatus",
                     "FailureReason", "NewProcessName", "NewProcessId", "CommandLine", "ParentProcessName",
                     "TokenElevationType", "MandatoryLabel", "ObjectServer", "ObjectType", "ObjectName", "HandleId",
                     "AccessMask", "AccessList", "OldSd", "NewSd", "TargetSid", "SamAccountName", "DisplayName",
                     "UserPrincipalName", "PrivilegeList", "HomeDirectory", "UserAccountControl"]:
            if eid != 5156 and dmap.get(name, "") != "":
                row[name] = dmap[name]
        if eid != 5156 and "ProcessName" in dmap:
            row["ProcessName"] = dmap["ProcessName"]
        if "LogonType" in dmap:
            row["LogonType"] = int(dmap["LogonType"])
            row["LogonTypeName"] = LOGON_TYPES[dmap["LogonType"]]
        if "SubjectUserName" in dmap and eid != 5156:
            row["SubjectAccount"] = f"{DOMAIN}\\{dmap['SubjectUserName']}"
        if "TargetUserName" in dmap:
            row["TargetAccount"] = f"{DOMAIN}\\{dmap['TargetUserName']}"
        if not actor:
            del row["Account"], row["AccountType"]
        row["Type"] = "SecurityEvent"
        row["_ResourceId"] = vm(computer)
        row["_ItemId"] = guid(r)
        exp = {"event_type": f"SecurityEvent {eid}", "actor_user": actor, "target_user": target, "ips": ips,
               "held": [{"column": "EventData", "format": "xml", "encoding": "text"}],
               # An XML reader turns the \r\n inside a value (AccessList, UserAccountControl) into \n; the
               # column keeps the \r\n (the third element).
               "pairs": [pair(n, v.replace("\r\n", "\n"), v) for n, v in data],
               "columns_overlapping_eventdata": sorted(k for k in row if k in dmap)}
        return row, exp

    def event_row(t):
        computer = r.choice(computers)
        kind = r.choices(["7036", "7045", "1014", "1000", "11707", "18456"], [30, 6, 10, 10, 6, 12])[0]
        user_name, actor, ips = "N/A", None, {}
        if kind == "7036":
            svc, state = r.choice([("Windows Update", "running"), ("Windows Update", "stopped"),
                                   ("Background Intelligent Transfer Service", "running"),
                                   ("Ledger Sync Agent", "stopped")])
            src, log, level = "Service Control Manager", "System", 4
            named = [("param1", svc), ("param2", state)]
            binary = "".join(f"{b:02X}00" for b in svc.encode()[:10]) + "0000"
            desc = f"The {svc} service entered the {state} state."
        elif kind == "7045":
            svc = r.choice(["Ledger Sync Agent", "PSEXESVC", "Remote Support Helper"])
            actor = r.choice(ADMINS)
            user_name = f"{DOMAIN}\\{actor}"
            src, log, level = "Service Control Manager", "System", 4
            named = [("ServiceName", svc), ("ImagePath", r.choice(["%SystemRoot%\\PSEXESVC.exe",
                                                                     "\"C:\\Program Files\\Ledger\\syncagent.exe\" -k",
                                                                     "C:\\ProgramData\\rsh\\helper.exe"])),
                     ("ServiceType", "user mode service"), ("StartType", r.choice(["demand start", "auto start"])),
                     ("AccountName", "LocalSystem")]
            binary = None
            desc = (f"A service was installed in the system.\r\n\r\nService Name:  {svc}\r\nService File Name:  "
                    f"{named[1][1]}\r\nService Type:  user mode service\r\nService Start Type:  {named[3][1]}\r\n"
                    f"Service Account:  LocalSystem")
        elif kind == "1014":
            name = r.choice(["wpad.corp.example.org", "time.example.net", "updates.example.com"])
            src, log, level = "Microsoft-Windows-DNS-Client", "System", 2
            user_name = "NT AUTHORITY\\NETWORK SERVICE"
            named = [("QueryName", name), ("AddressLength", "128"), ("Address", "")]
            binary = None
            desc = f"Name resolution for the name {name} timed out after none of the configured DNS servers responded."
        elif kind == "1000":
            app = r.choice([("LedgerClient.exe", "4.2.0.1"), ("notesviewer.exe", "2.11.3.0")])
            src, log, level = "Application Error", "Application", 1
            # A classic provider: Data with no names, in the order the message's %1..%n take them.
            named = [(None, app[0]), (None, app[1]), (None, f"{r.getrandbits(32):08x}"), (None, "ntdll.dll"),
                     (None, "10.0.20348.2849"), (None, f"{r.getrandbits(32):08x}"), (None, "c0000005"),
                     (None, f"0x{r.getrandbits(36):016x}"), (None, f"0x{r.randint(0x100, 0x3fff):x}"),
                     (None, f"0x{r.getrandbits(56):x}"), (None, f"C:\\Program Files\\Ledger\\{app[0]}"),
                     (None, "C:\\Windows\\SYSTEM32\\ntdll.dll"), (None, guid(r)), (None, ""), (None, "")]
            binary = None
            desc = (f"Faulting application name: {app[0]}, version: {app[1]}, time stamp: 0x{named[2][1]}\r\n"
                    f"Faulting module name: ntdll.dll, version: 10.0.20348.2849, time stamp: 0x{named[5][1]}\r\n"
                    f"Exception code: 0xc0000005")
        elif kind == "11707":
            actor = r.choice(ADMINS)
            user_name = f"{DOMAIN}\\{actor}"
            src, log, level = "MsiInstaller", "Application", 4
            product = r.choice(["Desk Pro 7", "Ledger Client 4.2", "Notes Viewer 2.11"])
            named = [(None, f"Product: {product} -- Installation completed successfully."), (None, "(NULL)"),
                     (None, "(NULL)"), (None, "(NULL)"), (None, "(NULL)"), (None, "(NULL)"), (None, "")]
            binary = "7B" + "".join(f"{b:02X}" for b in guid(r).upper().encode()[:16]) + "7D"
            desc = f"Product: {product} -- Installation completed successfully."
        else:
            login = r.choice(["sa", "ledger_app", "ari.bloom", "report_ro"])
            ip = r.choice([ext_ip(r), int_ip(r)])
            ips = {"client": ip}
            actor = login
            src, log, level = "MSSQLSERVER", "Application", 1
            reason = r.choice(["Password did not match that for the login provided.",
                               "Could not find a login matching the name provided."])
            # SQL Server's leading spaces and "[CLIENT: ip]" are as it writes them.
            named = [(None, login), (None, f" Reason: {reason}"), (None, f" [CLIENT: {ip}]")]
            binary = "184800000E00000006000000" + "".join(f"{b:02X}" for b in b"SQL01")
            desc = f"Login failed for user '{login}'. Reason: {reason} [CLIENT: {ip}]"
        inner = "".join(f"<Data>{xesc(v)}</Data>" if n is None else
                        (f'<Data Name="{n}">{xesc(v)}</Data>' if v != "" else f'<Data Name="{n}"></Data>')
                        for n, v in named)
        if binary:
            inner += f"<Binary>{binary}</Binary>"
        event_data = (f'<DataItem type="System.XmlData" time="{t.strftime("%Y-%m-%dT%H:%M:%S.")}'
                      f'{t.microsecond:06d}0+00:00" sourceHealthServiceId="{guid(r)}">'
                      f'<EventData xmlns="http://schemas.microsoft.com/win/2004/08/events/event">{inner}</EventData>'
                      f'</DataItem>')
        params = [v for _, v in named]
        row = {"TenantId": tenant, "TimeGenerated": iso7(t), "SourceSystem": "OpsManager", "Source": src,
               "EventLog": log, "Computer": computer, "EventLevel": level,
               "EventLevelName": {1: "Error", 2: "Warning", 4: "Information"}[level],
               "ParameterXml": "".join(f"<Param>{xesc(p)}</Param>" for p in params),
               "EventData": event_data, "EventID": int(kind), "RenderedDescription": desc, "UserName": user_name,
               "MG": mg, "ManagementGroupName": "AOI-" + tenant, "Type": "Event", "_ResourceId": vm(computer),
               "_ItemId": guid(r)}
        exp = {"event_type": f"Event {src} {kind}", "actor_user": actor, "target_user": None, "ips": ips,
               "held": [{"column": "EventData", "format": "xml", "encoding": "text", "wrapper": "DataItem"},
                        {"column": "ParameterXml", "format": "xml fragments", "encoding": "text"}],
               "pairs": [pair(n, v) for n, v in named], "params": params, "binary": binary}
        return row, exp

    def audit_row(t):
        op = r.choices(["Update user", "Add member to group", "Reset user password", "Add user", "Delete user"],
                       [30, 25, 15, 15, 15])[0]
        by_app = r.random() < .25
        admin = r.choice(ADMINS)
        target = r.choice(PEOPLE)
        target_id = guid(r)
        ip = "" if by_app else (v6(r) if r.random() < .2 else ext_ip(r))
        if by_app:
            initiated = {"app": {"appId": guid(r), "displayName": "HR Provisioning Connector",
                                 "servicePrincipalId": guid(r), "servicePrincipalName": None}}
            actor, identity = "HR Provisioning Connector", "HR Provisioning Connector"
        else:
            initiated = {"user": {"id": guid(r), "displayName": None, "userPrincipalName": f"{admin}@example.org",
                                  "ipAddress": ip, "roles": []}}
            actor, identity = f"{admin}@example.org", admin.replace("adm-", "").replace(".", " ").title()
        mods, category, aad_type = [], "UserManagement", "Update"
        upn = f"{target}@example.org"
        targets = []
        if op == "Update user":
            choices = [("AccountEnabled", "[true]", "[false]"),
                       ("Department", '["Finance"]', '["Treasury"]'),
                       ("JobTitle", '["Analyst"]', '["Senior Analyst"]'),
                       ("DisplayName", f'["{target.split(".")[0].title()}"]',
                        f'["{target.replace(".", " ").title()}"]'),
                       ("StrongAuthenticationMethod", "[]",
                        '[{"MethodType":6,"Default":true},{"MethodType":7,"Default":false}]')]
            mods = r.sample(choices, r.randint(1, 3))
            mods.append(("Included Updated Properties", "", '"' + ", ".join(m[0] for m in mods) + '"'))
        elif op == "Add member to group":
            group = r.choice([("VPN-Finance", guid(r)), ("Payroll Approvers", guid(r)), ("SharePoint Admins", guid(r))])
            category = "GroupManagement"
            aad_type = "Assign"
            mods = [("Group.ObjectID", None, f'"{group[1]}"'), ("Group.DisplayName", None, f'"{group[0]}"'),
                    ("Group.WellKnownObjectName", None, None)]
        elif op == "Add user":
            aad_type = "Add"
            mods = [("AccountEnabled", None, "[true]"), ("DisplayName", None, f'["{target.replace(".", " ").title()}"]'),
                    ("UserPrincipalName", None, f'["{upn}"]'), ("UserType", None, '["Member"]')]
            mods.append(("Included Updated Properties", None, '"' + ", ".join(m[0] for m in mods) + '"'))
        elif op == "Delete user":
            aad_type = "Delete"
            # A deleted user's UPN as Entra writes it: the object id (no dashes) before the name.
            upn = target_id.replace("-", "") + upn
        else:
            category = "UserManagement"
        targets.append({"id": target_id, "displayName": None, "type": "User", "userPrincipalName": upn,
                        "modifiedProperties": [{"displayName": m[0], "oldValue": m[1], "newValue": m[2]}
                                               for m in mods], "administrativeUnits": []})
        if op == "Add member to group":
            targets.append({"id": mods[0][2].strip('"'), "displayName": None, "type": "Group",
                            "modifiedProperties": [], "groupType": "unifiedGroups"})
        details = [{"key": "UserType", "value": "Member"}]
        if not by_app:
            details.append({"key": "User-Agent", "value": r.choice(UA)})
        if op == "Reset user password":
            details.append({"key": "PasswordResetMethod", "value": r.choice(["AdminReset", "SelfServiceReset"])})
        # Dynamic columns are exported as JSON text; a forwarder stringified some a second time.
        double = {c for c in ["AdditionalDetails", "TargetResources", "InitiatedBy"] if r.random() < .12}

        def dyn(col, value):
            text = json.dumps(value, separators=(",", ":"))
            return json.dumps(text) if col in double else text
        row = {"TenantId": tenant, "SourceSystem": "Azure AD", "TimeGenerated": iso7(t),
               "ResourceId": f"/tenants/{guid(r)}/providers/Microsoft.aadiam", "OperationName": op,
               "OperationVersion": "1.0", "Category": category, "ResultSignature": "None", "DurationMs": 0,
               "CorrelationId": guid(r), "Resource": "Microsoft.aadiam", "ResourceGroup": "Microsoft.aadiam",
               "Identity": identity, "Level": "4", "AdditionalDetails": dyn("AdditionalDetails", details),
               "Id": f"Directory_{guid(r).upper()[:5]}_{r.getrandbits(40):010X}",
               "InitiatedBy": dyn("InitiatedBy", initiated), "LoggedByService": "Core Directory",
               "Result": "success", "ResultReason": "", "TargetResources": dyn("TargetResources", targets),
               "AADTenantId": tenant, "ActivityDisplayName": op, "ActivityDateTime": iso7(t),
               "AADOperationType": aad_type, "Type": "AuditLogs"}
        pairs = [pair(d["key"], d["value"]) for d in details]
        for m in mods:
            pairs.append([f"{m[0]} (old)", m[1]])
            pairs.append([f"{m[0]} (new)", m[2]])
        exp = {"event_type": f"AuditLogs {op}", "actor_user": actor, "target_user": upn,
               "ips": {"client": ip} if ip else {},
               "held": [{"column": c, "format": "json", "encoding": "double" if c in double else "text"}
                        for c in ["AdditionalDetails", "InitiatedBy", "TargetResources"]],
               "pairs": pairs,
               "modified_properties": [{"displayName": m[0], "oldValue": m[1], "newValue": m[2],
                                        "oldDecoded": json.loads(m[1]) if m[1] else m[1],
                                        "newDecoded": json.loads(m[2]) if m[2] else m[2]} for m in mods]}
        return row, exp

    def cef_row(t):
        src, dst = ext_ip(r), int_ip(r)
        sport, dport = r.randint(1024, 65535), r.choice([443, 22, 3389, 80, 25])
        if r.random() < .5:
            action = r.choice(["close", "close", "deny", "timeout"])
            ext = [("ad.vd", "root"), ("ad.srcintfrole", "wan"), ("ad.dstintfrole", "lan"),
                   ("ad.sessionid", str(r.randint(100000, 999999))), ("ad.policyid", str(r.randint(1, 40))),
                   ("ad.policytype", "policy"), ("ad.poluuid", guid(r)),
                   ("ad.policyname", r.choice(["Inbound Web", "Inbound SSH (jump hosts)", "Default Deny"])),
                   ("ad.srccountry", "Reserved"), ("ad.trandisp", "noop"), ("ad.duration", str(r.randint(0, 900))),
                   ("ad.sentpkt", str(r.randint(1, 900))), ("ad.rcvdpkt", str(r.randint(0, 900))),
                   ("ad.appcat", "unscanned")]
            row = {"DeviceVendor": "Fortinet", "DeviceProduct": "Fortigate", "DeviceVersion": "7.4.5",
                   "DeviceEventClassID": "0000000013", "Activity": f"traffic:forward {action}", "LogSeverity": "3",
                   "DeviceAction": action, "DeviceExternalID": "FGVM02TM24000001", "DeviceName": "FGT-EDGE01"}
            user = None
        else:
            user = r.choice(PEOPLE) if r.random() < .6 else None
            ext = [("PanOSDeviceSN", "0123456789012"), ("PanOSSourceLocation", "192.0.2.0-203.0.113.255"),
                   ("PanOSDestinationLocation", "10.0.0.0-10.255.255.255"), ("PanOSRuleUUID", guid(r)),
                   ("PanOSSessionOwner", ""), ("PanOSPacketsReceived", str(r.randint(0, 900))),
                   ("PanOSPacketsSent", str(r.randint(1, 900))),
                   ("PanOSSessionStartTime", (t - dt.timedelta(seconds=r.randint(1, 900))).strftime(
                       "%b %d %Y %H:%M:%S GMT")),
                   ("PanOSIsClienttoServer", "true"), ("PanOSVirtualSystemName", "vsys1")]
            row = {"DeviceVendor": "Palo Alto Networks", "DeviceProduct": "PAN-OS", "DeviceVersion": "11.1.4",
                   "DeviceEventClassID": "end", "Activity": "TRAFFIC", "LogSeverity": "1",
                   "DeviceAction": r.choice(["allow", "allow", "deny"]), "DeviceName": "PA-EDGE01"}
            if user:
                row["SourceUserName"] = f"example\\{user}"
        add = ";".join(f"{k}={v}" for k, v in ext)
        row = {"TenantId": tenant, "TimeGenerated": iso7(t), "SourceSystem": "OpsManager", **row,
               "ApplicationProtocol": {443: "HTTPS", 22: "SSH", 3389: "RDP", 80: "HTTP", 25: "SMTP"}[dport],
               "DestinationPort": dport, "DestinationIP": dst, "SourceIP": src, "SourcePort": sport,
               "Protocol": "TCP", "ReceivedBytes": r.randint(0, 90000), "SentBytes": r.randint(40, 90000),
               "AdditionalExtensions": add, "Computer": "cef-collector01.corp.example.org", "Type": "CommonSecurityLog",
               "_ResourceId": vm("cef-collector01"), "_ItemId": guid(r)}
        exp = {"event_type": f"CommonSecurityLog {row['DeviceVendor']} {row['Activity'].split(':')[0]}",
               "actor_user": user, "target_user": None, "ips": {"source": src, "destination": dst},
               "held": [{"column": "AdditionalExtensions", "format": "k=v;k=v", "encoding": "text"}],
               "pairs": [pair(k, v) for k, v in ext]}
        return row, exp

    def syslog_row(t):
        if r.random() < .65:
            kind = r.choices(["LOGIN", "LOGOUT", "TCPCONNSTAT", "HTTPREQUEST", "LOGIN_FAILED", "TECHSUPPORT",
                              "ICASTART"], [14, 10, 30, 12, 8, 14, 12])[0]
            user = r.choice(PEOPLE)
            et, text, head, pairs, prose, ips = ns.make(t, kind, user, ext_ip(r))
            # ns.log's header isn't RFC 3164: the agent keeps the sender's address as HostName and finds no process.
            row = {"TenantId": tenant, "SourceSystem": "Linux", "TimeGenerated": iso7(t),
                   "Computer": "203.0.113.20", "EventTime": iso7(t), "Facility": "local0",
                   "HostName": "203.0.113.20", "SeverityLevel": "info", "SyslogMessage": text,
                   "HostIP": "203.0.113.20", "CollectorHostName": "syslog-collector01", "MG": mg,
                   "Type": "Syslog", "_ResourceId": vm("syslog-collector01"), "_ItemId": guid(r)}
            exp = {"event_type": f"Syslog NetScaler {et}", "actor_user": user, "target_user": None, "ips": ips,
                   "held": [{"column": "SyslogMessage", "format": "ns.log", "encoding": "text"}],
                   "ns_header": head, "pairs": pairs, "prose": prose}
            return row, exp
        user = r.choice(PEOPLE)
        ip = ext_ip(r)
        port = r.randint(1024, 65535)
        pid = r.randint(1000, 60000)
        kind = r.choice(["accepted", "accepted", "failed", "session"])
        if kind == "accepted":
            method = r.choice(["publickey", "password"])
            fp = "".join(r.choice("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/") for _ in range(43))
            msg = f"Accepted {method} for {user} from {ip} port {port} ssh2" + (f": RSA SHA256:{fp}"
                                                                                 if method == "publickey" else "")
            fields = [["method", method], ["user", user], ["source_ip", ip], ["source_port", str(port)]]
            if method == "publickey":
                fields += [["key_type", "RSA"], ["fingerprint", f"SHA256:{fp}"]]
            et = "Syslog sshd Accepted"
        elif kind == "failed":
            bad = r.choice(["admin", "oracle", "test", user])
            invalid = bad != user
            msg = f"Failed password for {'invalid user ' if invalid else ''}{bad} from {ip} port {port} ssh2"
            fields = [["user", bad], ["source_ip", ip], ["source_port", str(port)]]
            et = "Syslog sshd Failed password"
            user = bad
        else:
            msg = f"pam_unix(sshd:session): session opened for user {user}(uid={1100 + PEOPLE.index(user)}) by (uid=0)"
            fields = [["user", user], ["uid", str(1100 + PEOPLE.index(user))], ["by_uid", "0"]]
            et = "Syslog sshd session opened"
            ip = None
        host = r.choice(["lnx01", "lnx02", "jump01"])
        row = {"TenantId": tenant, "SourceSystem": "Linux", "TimeGenerated": iso7(t), "Computer": host,
               "EventTime": iso7(t), "Facility": "authpriv" if kind == "session" else "auth", "HostName": host,
               "SeverityLevel": "info", "SyslogMessage": msg, "ProcessID": pid, "HostIP": int_ip(r),
               "ProcessName": "sshd", "CollectorHostName": "syslog-collector01", "MG": mg, "Type": "Syslog",
               "_ResourceId": vm(host), "_ItemId": guid(r)}
        exp = {"event_type": et, "actor_user": user, "target_user": None, "ips": {"source": ip} if ip else {},
               "held": [{"column": "SyslogMessage", "format": "prose", "encoding": "text"}], "pairs": fields}
        return row, exp

    makers = {"SecurityEvent": (security_event, 115), "Event": (event_row, 36), "AuditLogs": (audit_row, 36),
              "CommonSecurityLog": (cef_row, 45), "Syslog": (syslog_row, 42)}
    streams, n = [], 0
    for s in range(2):
        hour = dt.datetime(2026, 11, 20, 8 + s, 0, 0)
        parts = []
        for table, (maker, count) in makers.items():
            count += r.randint(-5, 5)
            times = sorted(hour + dt.timedelta(microseconds=r.randint(0, 3599 * 10 ** 6)) for _ in range(count))
            lines = []
            for i, t in enumerate(times):
                row, exp = maker(t)
                lines.append(json.dumps(row, separators=(",", ":"), ensure_ascii=False))
                rec = {"n": n, "stream": s + 1, "part": len(parts) + 1, "line": i + 1,
                       "file_line": sum(len(p["lines"]) for p in parts) + i + 1, "id": row.get("_ItemId", row.get("Id")),
                       "source_type": table, **exp}
                records.append(rec)
                n += 1
            blob = (f"WorkspaceResourceId={ws_path}/y=2026/m=11/d=20/h={hour.hour:02d}/m=00/PT1H.json")
            parts.append({"meta": {"Feed": "EVAL-1201-LAW", "RemoteHost": "law-export01.corp.example.org",
                                   "Container": f"am-{table.lower()}", "BlobPath": blob}, "lines": lines})
        streams.append(parts)
    base = f"{OUT}/law"
    write_streams(f"{base}/law.json", streams)
    for s, parts in enumerate(streams):
        write_text(f"{base}/law-{s + 1}.json", [line for p in parts for line in p["lines"]])
    summary = summarise(records)
    summary["source_types"] = {t: sum(1 for rec in records if rec["source_type"] == t) for t in makers}
    summary["streams"] = [[len(p["lines"]) for p in parts] for parts in streams]
    summary["double_encoded"] = sorted({h["column"] for rec in records for h in rec["held"]
                                        if h["encoding"] == "double"})
    summary["double_encoded_records"] = sum(1 for rec in records if any(h["encoding"] == "double"
                                                                        for h in rec["held"]))
    write_expected(f"{base}/law-expected.json", summary, records,
                   "Records in law.json order (stream, part, line; file_line is the line in law-<stream>.json). "
                   "pairs: every name/value a correct translation carries from the held text (name null for a Data "
                   "with no Name; AuditLogs' modifiedProperties as '<name> (old)'/'<name> (new)', JSON-encoded text "
                   "as exported, decoded in modified_properties; Syslog sshd lines: the fields their prose holds); a "
                   "third element is the text as written when it differs from the value.")


# ---------------------------------------------------------------------------------------------------------------------
# 2. xml-awkward

WIN_NS = "http://schemas.microsoft.com/win/2004/08/events/event"
LOG4J_NS = "http://jakarta.apache.org/log4j/"


def xml_awkward():
    r = random.Random(12012)
    t = dt.datetime(2026, 11, 20, 8, 0, 0)
    record_id = 4400000
    records, files = [], {"windows-forwarded": ([], []), "log4j": ([], []), "soap": ([], [])}
    computers = ["dc01.corp.example.org", "dc02.corp.example.org", "ws-0412.corp.example.org",
                 "fs02.corp.example.org"]

    def system(provider, guid_, eid, version, level, task, keywords, computer, channel, user_sid=None):
        nonlocal record_id
        record_id += r.randint(1, 50)
        sec = f'<Security UserID="{user_sid}"/>' if user_sid else "<Security/>"
        return (f'<System><Provider Name="{provider}" Guid="{{{guid_}}}"/><EventID>{eid}</EventID>'
                f'<Version>{version}</Version><Level>{level}</Level><Task>{task}</Task><Opcode>0</Opcode>'
                f'<Keywords>{keywords}</Keywords><TimeCreated SystemTime="{t.strftime("%Y-%m-%dT%H:%M:%S.")}'
                f'{t.microsecond:06d}0Z"/><EventRecordID>{record_id}</EventRecordID>'
                f'<Correlation ActivityID="{{{guid(r).upper()}}}"/><Execution ProcessID="{r.randint(500, 900)}" '
                f'ThreadID="{r.randint(1000, 9000)}"/><Channel>{channel}</Channel><Computer>{computer}</Computer>'
                f'{sec}</System>'), record_id

    def esc_msg(s):
        return xesc(s).replace("\r", "&#13;").replace("\n", "&#10;").replace("\t", "&#9;")

    def rendering(message, level, task, keywords, channel, provider):
        return (f'<RenderingInfo Culture="en-US"><Message>{esc_msg(message)}</Message><Level>{level}</Level>'
                f'<Task>{task}</Task><Opcode>Info</Opcode><Channel>{channel}</Channel><Provider>{provider}</Provider>'
                f'<Keywords><Keyword>{keywords}</Keyword></Keywords></RenderingInfo>')

    def add(file_key, standalone, fragment, exp):
        lines, frags = files[file_key]
        exp = {"n": len(records), "file": f"{file_key}.xml", "line": len(lines) + 1, **exp}
        lines.append(standalone)
        frags.append(fragment)
        records.append(exp)

    def windows(sys_xml, body, rinfo=""):
        add_ns = f'<Event xmlns="{WIN_NS}">{sys_xml}{body}{rinfo}</Event>'
        return add_ns, f"{sys_xml}{body}{rinfo}"

    for _ in range(200):
        t += dt.timedelta(seconds=r.randint(1, 90), microseconds=r.randint(0, 999999))
        kind = r.choices(["sec", "1102", "ts", "sysmon", "log4j", "soap"], [55, 6, 14, 50, 50, 25])[0]
        computer = r.choice(computers)
        if kind == "sec":
            eid = r.choice([4624, 4624, 4625, 4688, 4719, 4663])
            data, actor, target, ips = security_data(r, eid, computer)
            sys_xml, rid = system("Microsoft-Windows-Security-Auditing", "54849625-5478-4994-A5BA-3E3B0328C30D", eid,
                                  {4624: 2, 4688: 2}.get(eid, 0), 0, TASK[eid],
                                  "0x8010000000000000" if eid == 4625 else "0x8020000000000000", computer, "Security")
            body = "<EventData>" + "".join(f'<Data Name="{n}">{esc_msg(v)}</Data>' if v != "" else f'<Data Name="{n}"/>'
                                           for n, v in data) + "</EventData>"
            d = dict(data)
            # The message's "Label:\tValue" lines, a section heading over each block (Account Name in two of them).
            if eid in (4624, 4625):
                rendered = [("Subject", "Security ID", d["SubjectUserSid"]), ("Subject", "Account Name",
                                                                              d["SubjectUserName"]),
                            ("Subject", "Account Domain", d["SubjectDomainName"]),
                            ("Logon Information" if eid == 4624 else "Account For Which Logon Failed",
                             "Logon Type" if eid == 4624 else "Account Name",
                             d["LogonType"] if eid == 4624 else d["TargetUserName"]),
                            ("New Logon" if eid == 4624 else "Account For Which Logon Failed",
                             "Account Name" if eid == 4624 else "Account Domain",
                             d["TargetUserName"] if eid == 4624 else d["TargetDomainName"]),
                            ("Network Information", "Workstation Name", d["WorkstationName"]),
                            ("Network Information", "Source Network Address", d["IpAddress"]),
                            ("Network Information", "Source Port", d["IpPort"])]
            elif eid == 4688:
                rendered = [("Creator Subject", "Account Name", d["SubjectUserName"]),
                            ("Process Information", "New Process Name", d["NewProcessName"]),
                            ("Process Information", "Process Command Line", d["CommandLine"])]
            elif eid == 4663:
                rendered = [("Subject", "Account Name", d["SubjectUserName"]),
                            ("Object", "Object Name", d["ObjectName"]),
                            ("Access Request Information", "Accesses", "ReadData (or ListDirectory)")]
            else:
                rendered = [("Subject", "Account Name", d["SubjectUserName"]),
                            ("Audit Policy Change", "Category", "Logon/Logoff"),
                            ("Audit Policy Change", "Subcategory", "Logon"),
                            ("Audit Policy Change", "Changes", "Success removed, Failure added")]
            msg, section = ACTIVITY[eid] + "\r\n", None
            for sec, label, value in rendered:
                if sec != section:
                    msg += f"\r\n{sec}:\r\n"
                    section = sec
                msg += f"\t{label}:\t\t{value}\r\n"
            rinfo = rendering(msg.rstrip("\r\n"), "Information", TASK[eid], "Audit Failure" if eid == 4625
                              else "Audit Success", "Security", "Microsoft Windows security auditing.")
            s, f = windows(sys_xml, body, rinfo)
            add("windows-forwarded", s, f, {"event_type": f"Security {eid}", "record_id": rid,
                                            "actor_user": actor, "target_user": target, "ips": ips,
                                            "shapes": ["Data Name list", "RenderingInfo message label/value lines"]
                                            + (["comma-separated list value"] if eid == 4719 else []),
                                            "pairs": [pair(n, v) for n, v in data],
                                            "rendered": [list(x) for x in rendered]})
        elif kind == "1102":
            admin = r.choice(ADMINS)
            sys_xml, rid = system("Microsoft-Windows-Eventlog", "fc65ddd8-d6ef-4962-83d5-6e5cfe9ce148", 1102, 0, 4,
                                  104, "0x4020000000000000", computer, "Security")
            vals = [("SubjectUserSid", sid(admin)), ("SubjectUserName", admin), ("SubjectDomainName", DOMAIN),
                    ("SubjectLogonId", f"0x{r.randint(0x10000, 0xfffffff):x}")]
            body = ('<UserData><LogFileCleared xmlns="http://manifests.microsoft.com/win/2004/08/windows/eventlog">'
                    + "".join(f"<{n}>{v}</{n}>" for n, v in vals) + "</LogFileCleared></UserData>")
            rinfo = rendering(f"The audit log was cleared.\r\nSubject:\r\n\tSecurity ID:\t{sid(admin)}\r\n"
                              f"\tAccount Name:\t{admin}", "Information", "Log clear", "Audit Success", "Security",
                              "Microsoft-Windows-Eventlog")
            s, f = windows(sys_xml, body, rinfo)
            add("windows-forwarded", s, f, {"event_type": "Security 1102", "record_id": rid, "actor_user": admin,
                                            "target_user": None, "ips": {},
                                            "shapes": ["UserData elements (not Data)", "inner default namespace"],
                                            "pairs": [pair(f"LogFileCleared/{n}", v) for n, v in vals]})
        elif kind == "ts":
            eid = r.choice([21, 25, 24])
            user = r.choice(PEOPLE)
            ip = ext_ip(r) if r.random() < .8 else "LOCAL"
            sys_xml, rid = system("Microsoft-Windows-TerminalServices-LocalSessionManager",
                                  "5D896912-022D-40AA-A3A8-4FA5515C76D7", eid, 0, 4, 0, "0x1000000000000000",
                                  computer, "Microsoft-Windows-TerminalServices-LocalSessionManager/Operational",
                                  "S-1-5-18")
            vals = [("User", f"{DOMAIN}\\{user}"), ("SessionID", str(r.randint(1, 9))), ("Address", ip)]
            # The provider's own namespace is literally "Event_NS".
            body = ('<UserData><EventXML xmlns="Event_NS">' + "".join(f"<{n}>{xesc(v)}</{n}>" for n, v in vals)
                    + "</EventXML></UserData>")
            s, f = windows(sys_xml, body)
            add("windows-forwarded", s, f, {"event_type": f"TerminalServices {eid}", "record_id": rid,
                                            "actor_user": user, "target_user": None,
                                            "ips": {"source": ip} if ip != "LOCAL" else {},
                                            "shapes": ["UserData elements (not Data)", "namespace Event_NS"],
                                            "pairs": [pair(f"EventXML/{n}", v) for n, v in vals]})
        elif kind == "sysmon":
            eid = r.choice([1, 1, 3, 11])
            user = r.choice(PEOPLE)
            pguid = "{" + guid(r) + "}"
            utc = t.strftime("%Y-%m-%d %H:%M:%S.") + f"{t.microsecond // 1000:03d}"
            image, cmd = r.choice(PROCS)
            if eid == 1:
                hashes = [("SHA1", f"{r.getrandbits(160):040X}"), ("MD5", f"{r.getrandbits(128):032X}"),
                          ("SHA256", f"{r.getrandbits(256):064X}"), ("IMPHASH", f"{r.getrandbits(128):032X}")]
                data = [("RuleName", "-"), ("UtcTime", utc), ("ProcessGuid", pguid),
                        ("ProcessId", str(r.randint(100, 20000))), ("Image", image), ("FileVersion", "-"),
                        ("Description", "-"), ("Product", "-"), ("Company", "-"),
                        ("OriginalFileName", image.rsplit("\\", 1)[1]), ("CommandLine", cmd),
                        ("CurrentDirectory", f"C:\\Users\\{user}\\"), ("User", f"{DOMAIN}\\{user}"),
                        ("LogonGuid", "{" + guid(r) + "}"), ("LogonId", f"0x{r.randint(0x10000, 0xfffffff):X}"),
                        ("TerminalSessionId", "1"), ("IntegrityLevel", "Medium"),
                        ("Hashes", ",".join(f"{k}={v}" for k, v in hashes)),
                        ("ParentProcessGuid", "{" + guid(r) + "}"), ("ParentProcessId", str(r.randint(100, 20000))),
                        ("ParentImage", "C:\\Windows\\explorer.exe"), ("ParentCommandLine", "C:\\Windows\\Explorer.EXE"),
                        ("ParentUser", f"{DOMAIN}\\{user}")]
                ips, task = {}, 1
            elif eid == 3:
                src, dst = int_ip(r), r.choice([ext_ip(r), int_ip(r)])
                data = [("RuleName", r.choice(["-", "technique_id=T1021,technique_name=Remote Services"])),
                        ("UtcTime", utc), ("ProcessGuid", pguid), ("ProcessId", str(r.randint(100, 20000))),
                        ("Image", image), ("User", f"{DOMAIN}\\{user}"), ("Protocol", "tcp"), ("Initiated", "true"),
                        ("SourceIsIpv6", "false"), ("SourceIp", src), ("SourceHostname", computer),
                        ("SourcePort", str(r.randint(49152, 65535))), ("SourcePortName", "-"),
                        ("DestinationIsIpv6", "false"), ("DestinationIp", dst), ("DestinationHostname", "-"),
                        ("DestinationPort", str(r.choice([443, 445, 5985]))),
                        ("DestinationPortName", r.choice(["https", "microsoft-ds", "-"]))]
                ips, task, hashes = {"source": src, "destination": dst}, 3, []
            else:
                data = [("RuleName", "-"), ("UtcTime", utc), ("ProcessGuid", pguid),
                        ("ProcessId", str(r.randint(100, 20000))), ("Image", image),
                        ("TargetFilename", f"C:\\Users\\{user}\\AppData\\Local\\Temp\\{r.getrandbits(24):06x}.tmp"),
                        ("CreationUtcTime", utc), ("User", f"{DOMAIN}\\{user}")]
                ips, task, hashes = {}, 11, []
            sys_xml, rid = system("Microsoft-Windows-Sysmon", "5770385F-C22A-43E0-BF4C-06F5698FFBD9", eid,
                                  5 if eid == 1 else 2, 4, task, "0x8000000000000000", computer,
                                  "Microsoft-Windows-Sysmon/Operational", "S-1-5-18")
            body = "<EventData>" + "".join(f'<Data Name="{n}">{esc_msg(v)}</Data>' for n, v in data) + "</EventData>"
            s, f = windows(sys_xml, body)
            add("windows-forwarded", s, f, {"event_type": f"Sysmon {eid}", "record_id": rid, "actor_user": user,
                                            "target_user": None, "ips": ips,
                                            "shapes": ["Data Name list"] + (["k=v list in one Data (Hashes)"]
                                                                            if hashes else []),
                                            "pairs": [pair(n, v) for n, v in data],
                                            "nested_pairs": {"Hashes": [list(h) for h in hashes]} if hashes else {}})
        elif kind == "log4j":
            user = r.choice(PEOPLE)
            ip = ext_ip(r)
            thread = f"http-nio-8443-exec-{r.randint(1, 40)}"
            ms = int(t.replace(tzinfo=dt.timezone.utc).timestamp() * 1000)
            flavour = r.choice(["json", "kv", "plain", "error"])
            props = [("user", user), ("clientIp", ip), ("requestId", guid(r)[:8])]
            nested = []
            if flavour == "json":
                obj = {"status": r.choice([200, 200, 201, 403, 404]), "method": r.choice(["GET", "POST"]),
                       "path": f"/api/accounts/{r.randint(1000, 9999)}", "user": user,
                       "durationMs": r.randint(3, 900)}
                message, logger, level = "request completed " + json.dumps(obj, separators=(",", ":")), \
                    "com.example.ledger.web.RequestHandler", "INFO"
                nested = [[k, str(v)] for k, v in obj.items()]
                et = "log4j RequestHandler request completed"
            elif flavour == "kv":
                obj = [("action", r.choice(["login", "logout", "export"])), ("result", r.choice(["success", "failure"])),
                       ("account", user), ("reason", r.choice(["none", "bad password", "mfa timeout"]))]
                message = "AUDIT " + " ".join(f'{k}="{v}"' if " " in v else f"{k}={v}" for k, v in obj)
                logger, level = "com.example.ledger.audit.AuditLogger", "INFO"
                nested = [list(p) for p in obj]
                et = "log4j AuditLogger AUDIT"
            elif flavour == "plain":
                message, logger, level = (f"Scheduled sync of {r.randint(1, 900)} accounts finished in "
                                          f"{r.randint(1, 90)}s"), "com.example.ledger.sync.SyncJob", "INFO"
                et = "log4j SyncJob finished"
                props = props[2:]
                user, ip = None, None
            else:
                message, logger, level = f"Payment gateway call failed for {user}", \
                    "com.example.ledger.pay.GatewayClient", "ERROR"
                et = "log4j GatewayClient failed"
            throwable = ("java.net.SocketTimeoutException: Read timed out\n\tat java.base/sun.nio.ch.NioSocketImpl"
                         ".timedRead(NioSocketImpl.java:288)\n\tat com.example.ledger.pay.GatewayClient.post("
                         "GatewayClient.java:118)") if flavour == "error" else None
            body = (f'<log4j:message><![CDATA[{message}]]></log4j:message>'
                    f'<log4j:NDC><![CDATA[{thread}]]></log4j:NDC>'
                    + (f'<log4j:throwable>{esc_msg(throwable)}</log4j:throwable>' if throwable else "")
                    + f'<log4j:locationInfo class="{logger}" method="{r.choice(["handle", "run", "post"])}" '
                      f'file="{logger.rsplit(".", 1)[1]}.java" line="{r.randint(40, 400)}"/>'
                    + "<log4j:properties>" + "".join(f'<log4j:data name="{k}" value="{xattr(v)}"/>' for k, v in props)
                    + "</log4j:properties>")
            attrs = f'logger="{logger}" timestamp="{ms}" level="{level}" thread="{thread}"'
            # XMLLayout writes a newline after each element and the throwable's lines in CDATA: here kept to one line,
            # the throwable's line breaks as character references.
            s = f'<log4j:event xmlns:log4j="{LOG4J_NS}" {attrs}>{body}</log4j:event>'
            f = f'<log4j:event {attrs}>{body}</log4j:event>'
            add("log4j", s, f, {"event_type": et, "actor_user": user, "target_user": None,
                                "ips": {"client": ip} if ip else {},
                                "shapes": ["log4j: prefix", "attribute-only name/value (log4j:data)", "CDATA"]
                                + ({"json": ["JSON in CDATA after words"], "kv": ["k=v in CDATA"]}.get(flavour, [])),
                                "pairs": [pair("logger", logger), pair("level", level), pair("thread", thread),
                                          pair("timestamp", str(ms)), pair("message", message)]
                                + ([pair("throwable", throwable)] if throwable else [])
                                + [pair(f"data/{k}", v) for k, v in props],
                                "nested_pairs": {"message": nested} if nested else {}})
        else:
            user = r.choice(PEOPLE)
            cust = f"C{r.randint(10000, 99999)}"
            prefs = {"channel": r.choice(["email", "sms", "post"]), "optIn": r.random() < .7,
                     "topics": r.sample(["billing", "outages", "offers", "security"], r.randint(1, 3))}
            pj = json.dumps(prefs, separators=(",", ":"))
            note_bold = r.choice(["after 5pm", "before noon", "on Fridays"])
            ns_attr = 'xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/"'
            wsse = 'xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"'
            header = (f'<soapenv:Header><wsse:Security {wsse}><wsse:UsernameToken><wsse:Username>{user}'
                      f'</wsse:Username></wsse:UsernameToken></wsse:Security></soapenv:Header>')
            note = f"<cus:Note>Call back <b>{note_bold}</b> please</cus:Note>" if r.random() < .6 else ""
            bodyx = (f'<soapenv:Body><cus:UpdatePreferences xmlns:cus="urn:example:customer:v2">'
                     f'<cus:CustomerId>{cust}</cus:CustomerId><cus:PreferencesJson>{xesc(pj)}</cus:PreferencesJson>'
                     f'{note}</cus:UpdatePreferences></soapenv:Body>')
            s = f"<soapenv:Envelope {ns_attr}>{header}{bodyx}</soapenv:Envelope>"
            f = header.replace("<soapenv:Header>", f"<soapenv:Header {ns_attr}>", 1) + \
                bodyx.replace("<soapenv:Body>", f"<soapenv:Body {ns_attr}>", 1)
            pairs = [pair("Username", user), pair("CustomerId", cust), pair("PreferencesJson", pj)]
            if note:
                pairs.append(pair("Note", f"Call back {note_bold} please"))
            add("soap", s, f, {"event_type": "SOAP UpdatePreferences", "actor_user": user, "target_user": None,
                               "ips": {},
                               "shapes": ["namespaced elements", "element text holding JSON"]
                               + (["mixed content"] if note else []),
                               "pairs": pairs,
                               "nested_pairs": {"PreferencesJson": [[k, json.dumps(v) if not isinstance(v, str) else v]
                                                                    for k, v in prefs.items()]}})
    base = f"{OUT}/xml-awkward"
    for key, (lines, frags) in files.items():
        write_text(f"{base}/{key}.xml", lines)
        write_text(f"{base}/{key}-fragments.xml", frags)
    summary = summarise(records)
    summary["files"] = {f"{k}.xml": len(v[0]) for k, v in files.items()}
    shapes = {}
    for rec in records:
        for s in rec["shapes"]:
            shapes[s] = shapes.get(s, 0) + 1
    summary["shapes"] = dict(sorted(shapes.items()))
    write_expected(f"{base}/xml-awkward-expected.json", summary, records,
                   "A record per line of <file> (and the same line of its -fragments file). pairs: the record's "
                   "name/value pairs (Data by Name, UserData elements by path, log4j attributes and data, SOAP "
                   "elements); rendered: a forwarded Security event's message lines [section, label, value]; "
                   "nested_pairs: pairs held inside one value (Hashes, a CDATA message, an element's JSON). "
                   "Fragments parse wrapped in a root declaring xmlns:log4j.")


# ---------------------------------------------------------------------------------------------------------------------
# 3. kv-bodies

def kv_bodies():
    r = random.Random(12013)
    t = dt.datetime(2026, 11, 20, 8, 0, 0)
    ns = Ns(r, "ns01", "203.0.113.10")
    lines, records = [], []
    asa_conn = 4711000
    kinds = [("ns", "LOGIN", 30), ("ns", "LOGOUT", 30), ("ns", "TCPCONNSTAT", 50), ("ns", "UDPFLOWSTAT", 15),
             ("ns", "HTTPREQUEST", 25), ("ns", "ICASTART", 20), ("ns", "ICAEND_CONNSTAT", 15),
             ("ns", "TECHSUPPORT", 30), ("ns", "LOGIN_FAILED", 20),
             ("fgt", "traffic", 45), ("fgt", "event", 15), ("fgt", "webfilter", 15),
             ("audit", "USER_LOGIN", 20), ("audit", "USER_AUTH", 15), ("audit", "USER_CMD", 15),
             ("asa", "302013", 25), ("asa", "302014", 20), ("asa", "106023", 15), ("asa", "113004", 8),
             ("asa", "113005", 8),
             ("sshd", "accepted", 20), ("sshd", "failed", 15), ("sshd", "session", 10),
             ("app", "json", 30), ("app", "pipe", 20), ("nginx", "access", 30)]
    for i in range(600):
        t += dt.timedelta(milliseconds=r.randint(100, 12000))
        src, kind, _ = r.choices(kinds, [w for _, _, w in kinds])[0]
        user = r.choice(PEOPLE)
        ip = ext_ip(r)
        prose, nested, fields, header = None, {}, None, {}
        if src == "ns":
            et, text, header, pairs, prose, ips = ns.make(t, kind, user, ip)
            line = f"<134> {text}"
            et = "NetScaler " + et
            if kind == "LOGIN_FAILED":
                header["note"] = "Browser's value runs on to the end of the line"
        elif src == "fgt":
            dev = [("date", t.strftime("%Y-%m-%d"), False), ("time", t.strftime("%H:%M:%S"), False),
                   ("devname", "FGT-EDGE01", True), ("devid", "FGVM02TM24000001", True),
                   ("eventtime", str(int(t.replace(tzinfo=dt.timezone.utc).timestamp() * 10 ** 9)), False),
                   ("tz", "+0000", True)]
            if kind == "traffic":
                dst = int_ip(r)
                action = r.choice(["close", "close", "deny", "timeout", "accept"])
                body = [("logid", "0000000013", True), ("type", "traffic", True), ("subtype", "forward", True),
                        ("level", "notice", True), ("vd", "root", True), ("srcip", ip, False),
                        ("srcport", str(r.randint(1024, 65535)), False), ("srcintf", "port1", True),
                        ("srcintfrole", "wan", True), ("dstip", dst, False),
                        ("dstport", str(r.choice([443, 22, 3389])), False), ("dstintf", "port2", True),
                        ("dstintfrole", "lan", True), ("srccountry", "Reserved", True),
                        ("sessionid", str(r.randint(100000, 999999)), False), ("proto", "6", False),
                        ("action", action, True), ("policyid", str(r.randint(1, 40)), False),
                        ("policytype", "policy", True), ("poluuid", guid(r), True),
                        ("policyname", r.choice(["Inbound Web", "Inbound SSH (jump hosts)", "Default Deny"]), True),
                        ("service", "HTTPS", True), ("trandisp", "noop", True), ("duration", str(r.randint(0, 900)),
                                                                                 False),
                        ("sentbyte", str(r.randint(40, 90000)), False), ("rcvdbyte", str(r.randint(0, 90000)), False),
                        ("sentpkt", str(r.randint(1, 90)), False), ("appcat", "unscanned", True)]
                ips = {"source": ip, "destination": dst}
                user = None
                et = "FortiGate traffic forward"
            elif kind == "event":
                ok = r.random() < .7
                admin = r.choice(ADMINS)
                body = [("logid", "0100032001" if ok else "0100032002", True), ("type", "event", True),
                        ("subtype", "system", True), ("level", "information" if ok else "alert", True),
                        ("vd", "root", True),
                        ("logdesc", "Admin login successful" if ok else "Admin login failed", True),
                        ("sn", str(r.randint(1700000000, 1799999999)), True), ("user", admin, True),
                        ("ui", f"https({ip})", True), ("method", "https", True), ("srcip", ip, False),
                        ("dstip", "203.0.113.1", False), ("action", "login", True),
                        ("status", "success" if ok else "failed", True),
                        ("reason", "none" if ok else "passwd_invalid", True), ("profile", "super_admin", True),
                        ("msg", f"Administrator {admin} {'logged in successfully' if ok else 'login failed'} from "
                                f"https({ip})" + ("" if ok else ' because of invalid password'), True)]
                ips = {"source": ip, "destination": "203.0.113.1"}
                user = admin
                et = "FortiGate event system"
            else:
                name = r.choice(['q3 plan', 'budget "final"', "notes"])
                url = f'https://files.example.net/get?name={name}.pdf'
                body = [("logid", "0316013056", True), ("type", "utm", True), ("subtype", "webfilter", True),
                        ("eventtype", "ftgd_blk", True), ("level", "warning", True), ("vd", "root", True),
                        ("policyid", "7", False), ("sessionid", str(r.randint(100000, 999999)), False),
                        ("user", user, True), ("srcip", int_ip(r), False), ("dstip", ext_ip(r), False),
                        ("action", "blocked", True), ("reqtype", "direct", True), ("url", url, True),
                        ("hostname", "files.example.net", True), ("profile", "default", True),
                        ("catdesc", "File Sharing and Storage", True),
                        ("msg", "URL belongs to a denied category in policy", True)]
                ips = {"source": body[9][1], "destination": body[10][1]}
                et = "FortiGate utm webfilter"
            items = dev + body
            # FortiGate quotes string values and escapes a quote inside one with a backslash.
            text = " ".join(f'{k}="{v.replace(chr(34), chr(92) + chr(34))}"' if q else f"{k}={v}"
                            for k, v, q in items)
            line = f"<189>{text}"
            pairs = [pair(k, v, f'"{v.replace(chr(34), chr(92) + chr(34))}"' if q else None) for k, v, q in items]
        elif src == "audit":
            host = r.choice(["lnx01", "lnx02", "jump01"])
            ts_ = t.replace(tzinfo=dt.timezone.utc).timestamp()
            serial = r.randint(1000, 99999)
            uid = 1100 + PEOPLE.index(user)
            pid = r.randint(1000, 60000)
            outer = [("node", host), ("type", kind), ("msg", f"audit({ts_:.3f}:{serial})")]
            ok = r.random() < .8
            if kind == "USER_LOGIN":
                outer += [("pid", str(pid)), ("uid", "0"), ("auid", str(uid) if ok else "4294967295"),
                          ("ses", str(r.randint(1, 900)) if ok else "4294967295"),
                          ("subj", "system_u:system_r:sshd_t:s0-s0:c0.c1023")]
                inner = [("op", "login"), ("id" if ok else "acct", str(uid) if ok else "(unknown)"),
                         ("exe", "/usr/sbin/sshd"), ("hostname", ip), ("addr", ip), ("terminal", "ssh"),
                         ("res", "success" if ok else "failed")]
                enriched = [("UID", "root"), ("AUID", user if ok else "unset"), ("ID", user if ok else "unknown")]
            elif kind == "USER_AUTH":
                outer += [("pid", str(pid)), ("uid", "0"), ("auid", "4294967295"), ("ses", "4294967295"),
                          ("subj", "system_u:system_r:sshd_t:s0-s0:c0.c1023")]
                inner = [("op", "PAM:authentication"), ("grantors", "pam_unix" if ok else "?"), ("acct", user),
                         ("exe", "/usr/sbin/sshd"), ("hostname", ip), ("addr", ip), ("terminal", "ssh"),
                         ("res", "success" if ok else "failed")]
                enriched = [("UID", "root"), ("AUID", "unset")]
            else:
                cmd = r.choice(["systemctl restart httpd", "cat /etc/shadow", "tail -n 50 /var/log/secure",
                                "useradd -m kim.hale1"])
                outer += [("pid", str(pid)), ("uid", str(uid)), ("auid", str(uid)), ("ses", str(r.randint(1, 900))),
                          ("subj", "unconfined_u:unconfined_r:unconfined_t:s0-s0:c0.c1023")]
                inner = [("cwd", f"/home/{user}"), ("cmd", cmd.encode().hex().upper()), ("terminal", "pts/0"),
                         ("res", "success")]
                enriched = [("UID", user), ("AUID", user)]
                nested["cmd_decoded"] = cmd
                ip = None
            inner_text = " ".join(f'{k}="{v}"' if k in ("acct", "exe", "cwd") else f"{k}={v}"
                                  for k, v in inner)
            text = (f"{' '.join(f'{k}={v}' for k, v in outer[:3])}: "
                    f"{' '.join(f'{k}={v}' for k, v in outer[3:])} msg='{inner_text}'")
            # ENRICHED log format: the resolved names after a \x1d (group separator), on some hosts.
            if host != "lnx02":
                text += "\x1d" + " ".join(f'{k}="{v}"' for k, v in enriched)
                nested["enriched"] = [list(p) for p in enriched]
            line = f"<85>{bsd(t)} {host} audispd: {text}"
            pairs = [pair(k, v) for k, v in outer] + [pair("msg", inner_text)]
            nested["msg"] = [pair(k, v, f'"{v}"' if k in ("acct", "exe", "cwd") else None)
                             for k, v in inner]
            header = {"host": host, "program": "audispd", "note": "msg= twice; the second's value is a k=v list"}
            ips = {"source": ip} if ip else {}
            et = f"auditd {kind}"
            if kind == "USER_LOGIN" and not ok:
                user = None
        elif src == "asa":
            asa_conn += r.randint(1, 900)
            dst, mapped = int_ip(r), "203.0.113." + str(r.randint(10, 20))
            sport, dport = r.randint(1024, 65535), r.choice([443, 22, 3389, 25])
            prefix = f"<166>{t.strftime('%b %d %Y %H:%M:%S')} asa01 : "
            if kind == "302013":
                with_user = r.random() < .3
                u = f"(LOCAL\\{user})" if with_user else ""
                text = (f"%ASA-6-302013: Built inbound TCP connection {asa_conn} for outside:{ip}/{sport} "
                        f"({ip}/{sport}){u} to inside:{dst}/{dport} ({mapped}/{dport})")
                fields = [["connection_id", str(asa_conn)], ["src_interface", "outside"], ["src_ip", ip],
                          ["src_port", str(sport)], ["src_mapped_ip", ip], ["src_mapped_port", str(sport)]] + \
                         ([["user", f"LOCAL\\{user}"]] if with_user else []) + \
                         [["dst_interface", "inside"], ["dst_ip", dst], ["dst_port", str(dport)],
                          ["dst_mapped_ip", mapped], ["dst_mapped_port", str(dport)]]
                if not with_user:
                    user = None
                prose = "Built inbound TCP connection"
            elif kind == "302014":
                dur = f"{r.randint(0, 2)}:{r.randint(0, 59):02d}:{r.randint(0, 59):02d}"
                reason = r.choice(["TCP FINs from outside", "TCP Reset-O from inside", "Conn-timeout"])
                nbytes = str(r.randint(0, 900000))
                text = (f"%ASA-6-302014: Teardown TCP connection {asa_conn} for outside:{ip}/{sport} to "
                        f"inside:{dst}/{dport} duration {dur} bytes {nbytes} {reason}")
                fields = [["connection_id", str(asa_conn)], ["src_interface", "outside"], ["src_ip", ip],
                          ["src_port", str(sport)], ["dst_interface", "inside"], ["dst_ip", dst],
                          ["dst_port", str(dport)], ["duration", dur], ["bytes", nbytes], ["reason", reason]]
                prose = "Teardown TCP connection"
                user = None
            elif kind == "106023":
                text = (f'%ASA-4-106023: Deny tcp src outside:{ip}/{sport} dst inside:{dst}/{dport} by access-group '
                        f'"outside_access_in" [0x0, 0x0]')
                fields = [["action", "Deny"], ["protocol", "tcp"], ["src_interface", "outside"], ["src_ip", ip],
                          ["src_port", str(sport)], ["dst_interface", "inside"], ["dst_ip", dst],
                          ["dst_port", str(dport)], ["access_group", "outside_access_in"], ["hash", "[0x0, 0x0]"]]
                user = None
            elif kind == "113004":
                server = "10.1.0.5"
                # Two spaces after "server =", as the ASA writes it.
                text = f"%ASA-6-113004: AAA user authentication Successful : server =  {server} : user = {user}"
                fields = [["server", server, f" {server}"], ["user", user]]
                prose = "AAA user authentication Successful"
                dst = server
            else:
                server = "10.1.0.5"
                text = (f"%ASA-6-113005: AAA user authentication Rejected : reason = AAA failure : server = {server} : "
                        f"user = ***** : user IP = {ip}")
                fields = [["reason", "AAA failure"], ["server", server], ["user", "*****"], ["user IP", ip]]
                prose = "AAA user authentication Rejected"
                user = None
                dst = server
            line = prefix + text
            pairs = fields
            header = {"host": "asa01", "message_id": f"%ASA-{text[5]}-{kind}"}
            ips = {"source": ip, "destination": dst}
            et = f"Cisco ASA {kind}"
        elif src == "sshd":
            host = r.choice(["lnx01", "jump01"])
            pid = r.randint(1000, 60000)
            port = str(r.randint(1024, 65535))
            if kind == "accepted":
                method = r.choice(["publickey", "password"])
                fp = "".join(r.choice("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/")
                             for _ in range(43))
                text = f"Accepted {method} for {user} from {ip} port {port} ssh2" + (
                    f": RSA SHA256:{fp}" if method == "publickey" else "")
                pairs = [["method", method], ["user", user], ["source_ip", ip], ["source_port", port]] + (
                    [["key_type", "RSA"], ["fingerprint", f"SHA256:{fp}"]] if method == "publickey" else [])
                prose = "Accepted ... for ... from ... port ... ssh2"
            elif kind == "failed":
                bad = r.choice(["admin", "oracle", "test", user])
                text = f"Failed password for {'invalid user ' if bad != user else ''}{bad} from {ip} port {port} ssh2"
                pairs = [["user", bad], ["source_ip", ip], ["source_port", port]]
                prose = f"Failed password for {'invalid user ' if bad != user else ''}... from ... port ... ssh2"
                user = bad
            else:
                uid = str(1100 + PEOPLE.index(user))
                text = f"pam_unix(sshd:session): session opened for user {user}(uid={uid}) by (uid=0)"
                pairs = [["user", user], ["uid", uid], ["by_uid", "0"]]
                prose = "pam_unix(sshd:session): session opened for user ... by ..."
                ip = None
            line = f"<38>{bsd(t)} {host} sshd[{pid}]: {text}"
            header = {"host": host, "program": "sshd", "pid": str(pid)}
            ips = {"source": ip} if ip else {}
            et = f"sshd {kind}"
        elif src == "app":
            host = r.choice(["app01", "app02"])
            pid = r.randint(1000, 60000)
            thread = f"http-nio-8443-exec-{r.randint(1, 40)}"
            stamp = t.strftime("%Y-%m-%d %H:%M:%S,") + f"{t.microsecond // 1000:03d}"
            if kind == "json":
                obj = {"status": r.choice([200, 200, 201, 403, 500]), "method": r.choice(["GET", "POST"]),
                       "path": f"/api/accounts/{r.randint(1000, 9999)}", "user": user, "durationMs": r.randint(3, 900),
                       "client": ip}
                text = (f"{stamp} INFO  [{thread}] c.e.l.web.RequestHandler - request completed "
                        + json.dumps(obj, separators=(",", ":")))
                pairs = [pair(k, str(v)) for k, v in obj.items()]
                prose = "request completed"
                et = "app RequestHandler request completed (JSON after words)"
            else:
                act = r.choice(["login", "logout", "export", "approve payment"])
                detail = r.choice(["password expires in 5 days", "-", "batch 2026-11 (34 items)",
                                   "approved by: second signer"])
                items = [("user", user), ("action", act), ("src", ip), ("result", r.choice(["success", "failure"])),
                         ("detail", detail)]
                text = f"{stamp} INFO  [{thread}] c.e.l.audit.AuditLogger - AUDIT | " + " | ".join(
                    f"{k}: {v}" for k, v in items)
                pairs = [pair(k, v) for k, v in items]
                prose = "AUDIT"
                et = "app AuditLogger AUDIT (k: v | k: v)"
            line = f"<14>{bsd(t)} {host} ledger[{pid}]: {text}"
            header = {"host": host, "program": "ledger", "pid": str(pid), "time": stamp, "level": "INFO",
                      "thread": thread}
            ips = {"client": ip}
        else:
            q = [("q", r.choice(["quarterly report", "payroll 2026", "kestrel design"])), ("owner", user),
                 ("page", str(r.randint(1, 5))), ("sort", "date desc"), ("tag", "finance"), ("tag", r.choice(
                     ["q3", "q4", "draft"]))]
            enc = "&".join(f"{k}={quote(v).replace('%20', '+') if k == 'q' else quote(v)}" for k, v in q)
            status, size = r.choice([200, 200, 304, 404]), r.randint(200, 90000)
            ua = r.choice(UA)
            stamp = t.strftime("%d/%b/%Y:%H:%M:%S +0000")
            text = (f'{ip} - {user} [{stamp}] "GET /portal/search?{enc} HTTP/1.1" {status} {size} '
                    f'"https://portal.example.org/home" "{ua}"')
            line = f"<190>{bsd(t)} web01 nginx: {text}"
            header = {"host": "web01", "program": "nginx"}
            pairs = [["remote_addr", ip], ["remote_user", user], ["time_local", stamp], ["method", "GET"],
                     ["path", "/portal/search"], ["protocol", "HTTP/1.1"], ["status", str(status)],
                     ["body_bytes_sent", str(size)], ["http_referer", "https://portal.example.org/home"],
                     ["http_user_agent", ua]]
            raw = enc.split("&")
            nested["query"] = [pair(k, v, rw.split("=", 1)[1]) for (k, v), rw in zip(q, raw)]
            ips = {"client": ip}
            et = "nginx access (query string)"
        lines.append(line)
        rec = {"n": i, "line": i + 1, "event_type": et, "actor_user": user, "target_user": None, "ips": ips,
               "header": header, "pairs": pairs, "prose": prose}
        if nested:
            rec["nested"] = nested
        records.append(rec)
    base = f"{OUT}/kv-bodies"
    write_text(f"{base}/kv-bodies.log", lines)
    summary = summarise(records)
    summary["devices"] = {}
    for rec in records:
        d = rec["event_type"].split(" ")[0]
        summary["devices"][d] = summary["devices"].get(d, 0) + 1
    write_expected(f"{base}/kv-bodies-expected.json", summary, records,
                   "A record per line. pairs: every name/value in the body, in order, repeats kept (a third element "
                   "is the text as written when it differs: quoted, escaped); for prose formats (ASA, sshd, nginx) "
                   "the fields the prose holds, under the names the vendor documents. prose: the words left that "
                   "are not pairs (null if none; '...' marks where values were). nested: pairs inside one value "
                   "(auditd's msg='...', nginx's query string decoded, auditd's ENRICHED names after \\x1d, "
                   "auditd's hex cmd decoded).")


# ---------------------------------------------------------------------------------------------------------------------
# 4. action-words

def action_words():
    r = random.Random(12014)
    t = dt.datetime(2026, 11, 20, 8, 0, 0)
    org = guid(r)
    sites = [("Finance", ["Q3 forecast.xlsx", "Budget 2027 draft.xlsx", "Board pack.pptx"]),
             ("HR", ["Payroll 2026-11.csv", "Leave policy.docx"]),
             ("Projects", ["Kestrel design notes.docx", "Kestrel risks.xlsx"])]
    reports = [("Monthly Revenue", "Finance BI"), ("Headcount by Team", "HR Analytics"), ("Pipeline", "Sales BI")]
    # Operation, weight, action expected, other actions acceptable.
    ops = [("SearchQueryPerformed", 40, "Search", []), ("ExportReport", 30, "Export", []),
           ("FilePrinted", 30, "Print", []), ("FileCopiedToRemovableMedia", 25, "Copy", []),
           ("FileCopied", 25, "Copy", []), ("FileDeleted", 25, "Delete", []), ("SoftDelete", 20, "Delete", []),
           ("FileDownloaded", 30, "Copy", ["Export"]), ("FileSyncDownloadedFull", 15, "Copy", ["Export"]),
           ("FilePreviewed", 30, "View", []), ("FileAccessed", 40, "View", []), ("MailItemsAccessed", 35, "View", []),
           ("ViewReport", 30, "View", []), ("MoveToDeletedItems", 25, "Move", [])]
    lines, records = [], []
    for i in range(400):
        t += dt.timedelta(seconds=r.randint(5, 300))
        op, _, action, also = r.choices(ops, [o[1] for o in ops])[0]
        user = r.choice(PEOPLE)
        upn = f"{user}@example.org"
        ip = v6(r) if r.random() < .15 else ext_ip(r)
        site, docs = r.choice(sites)
        doc = r.choice(docs)
        site_url = f"https://tenant.sharepoint.example/sites/{site}/"
        rec_id = guid(r)
        base = {"CreationTime": t.strftime("%Y-%m-%dT%H:%M:%S"), "Id": rec_id, "Operation": op,
                "OrganizationId": org}
        own, decoys, host, obj = [], [], None, None
        if op in ("SearchQueryPerformed", "FileCopied", "FileDeleted", "FileDownloaded", "FileSyncDownloadedFull",
                  "FilePreviewed", "FileAccessed"):
            obj = f"{site_url}Shared Documents/{doc}"
            row = {**base, "RecordType": 4 if op == "SearchQueryPerformed" else 6,
                   "UserKey": f"i:0h.f|membership|{r.getrandbits(52):x}@accounts.example", "UserType": 0, "Version": 1,
                   "Workload": "SharePoint" if op != "FileSyncDownloadedFull" else "OneDrive", "ClientIP": ip,
                   "UserId": upn, "CorrelationId": guid(r), "EventSource": "SharePoint", "UserAgent": r.choice(UA)}
            if op == "SearchQueryPerformed":
                q = r.choice(["q3 forecast", "payroll november", "\"board pack\" 2026", "kestrel AND risks"])
                row.update({"ObjectId": "", "QueryText": q, "QuerySource": "SharePoint"})
                own = [["QueryText", q]]
                obj = None
            else:
                row.update({"ItemType": "File", "ListId": guid(r), "ListItemUniqueId": guid(r), "Site": guid(r),
                            "WebId": guid(r), "ObjectId": obj, "SourceFileExtension": doc.rsplit(".", 1)[1],
                            "SiteUrl": site_url, "SourceFileName": doc, "SourceRelativeUrl": "Shared Documents",
                            "GeoLocation": "EUR", "IsManagedDevice": r.random() < .7, "Platform": "WinDesktop"})
                if r.random() < .5:
                    host = f"WS-{r.randint(100, 999):04d}"
                    row["DeviceDisplayName"] = host
                if op == "FileCopied":
                    dest = r.choice(["Archive", "Shared Documents/Exports", "Personal"])
                    row.update({"DestinationFileName": doc, "DestinationRelativeUrl": dest,
                                "DestinationFileExtension": doc.rsplit(".", 1)[1]})
                    own = [["DestinationFileName", doc], ["DestinationRelativeUrl", dest]]
                elif op == "FileSyncDownloadedFull":
                    row["ApplicationDisplayName"] = "OneDrive Sync Engine"
                    own = [["ApplicationDisplayName", "OneDrive Sync Engine"]]
                elif op == "FileAccessed":
                    # Flags real SharePoint records carry: neither changes what was done (the file was read).
                    row.update({"DoNotDistributeEvent": True, "HighPriorityMediaProcessing": False})
                    if r.random() < .4:
                        row["SourceRelativeUrl"] = "Shared Documents/Exports"
                        decoys.append(["SourceRelativeUrl", "Shared Documents/Exports"])
                    decoys += [["DoNotDistributeEvent", "true"], ["HighPriorityMediaProcessing", "false"]]
        elif op in ("ExportReport", "ViewReport"):
            rep, wsname = r.choice(reports)
            obj = rep
            row = {**base, "RecordType": 20, "UserKey": str(r.getrandbits(50)), "UserType": 0, "Version": 1,
                   "Workload": "PowerBI", "ClientIP": ip, "UserId": upn, "Activity": op, "ItemName": rep,
                   "WorkSpaceName": wsname, "DatasetName": rep, "ReportName": rep, "WorkspaceId": guid(r),
                   "ObjectId": rep, "DatasetId": guid(r), "ReportId": guid(r), "ArtifactId": guid(r),
                   "ArtifactName": rep, "IsSuccess": True, "ReportType": "PowerBIReport", "RequestId": guid(r),
                   "ActivityId": guid(r), "DistributionMethod": r.choice(["Workspace", "Shared", "App"]),
                   "ConsumptionMethod": "Power BI Web", "UserAgent": r.choice(UA)}
            if op == "ExportReport":
                fmt = r.choice(["PDF", "PowerPoint", "Excel"])
                row["ExportedArtifactInfo"] = {"ExportType": fmt, "ArtifactType": "Report",
                                               "ArtifactId": r.randint(100000, 999999)}
                own = [["ReportName", rep], ["ExportedArtifactInfo.ExportType", fmt]]
            else:
                own = [["ReportName", rep]]
                decoys = [["ConsumptionMethod", "Power BI Web"], ["DistributionMethod", row["DistributionMethod"]]]
        elif op in ("FilePrinted", "FileCopiedToRemovableMedia"):
            host = f"WS-{r.randint(100, 999):04d}.corp.example.org"
            path = f"C:\\Users\\{user}\\Documents\\{doc}"
            obj = path
            row = {**base, "RecordType": 63, "UserKey": guid(r), "UserType": 0, "Version": 1, "Workload": "Endpoint",
                   "ClientIP": int_ip(r), "UserId": upn, "ObjectId": path, "DeviceName": host,
                   "Platform": 1, "Application": r.choice(["WINWORD.EXE", "EXCEL.EXE", "explorer.exe"]),
                   "FileExtension": doc.rsplit(".", 1)[1], "FileSize": r.randint(10000, 9000000),
                   "FileType": {"xlsx": "Excel", "docx": "Word", "pptx": "PowerPoint", "csv": "Csv"}[
                       doc.rsplit(".", 1)[1]],
                   "MDATPDeviceId": f"{r.getrandbits(160):040x}", "Sha1": f"{r.getrandbits(160):040x}",
                   "Sha256": f"{r.getrandbits(256):064x}", "SourceLocationType": 1, "EnforcementMode": 0}
            ip = row["ClientIP"]
            if op == "FilePrinted":
                printer = r.choice(["Floor3-MFP", "\\\\print01\\Finance-Colour", "Microsoft Print to PDF"])
                row["TargetPrinterName"] = printer
                own = [["TargetPrinterName", printer]]
            else:
                serial = f"{r.getrandbits(48):012X}"
                row["RemovableMediaDeviceAttributes"] = {"Manufacturer": "Generic", "Model": "Flash Disk",
                                                         "SerialNumber": serial, "Capacity": 31457280000,
                                                         "BusType": 7,
                                                         "InstanceId": f"USBSTOR\\DISK&VEN_GENERIC&PROD_FLASH_DISK\\"
                                                                       f"{serial}&0"}
                row["TargetFilePath"] = f"E:\\{doc}"
                own = [["TargetFilePath", f"E:\\{doc}"], ["RemovableMediaDeviceAttributes.SerialNumber", serial]]
        else:
            mailbox_guid = guid(r)
            client = f"Client=OWA;Action=ViewInbox;{r.choice(UA)}"
            row = {**base, "RecordType": 50 if op == "MailItemsAccessed" else 3, "ResultStatus": "Succeeded",
                   "UserKey": str(r.getrandbits(50)), "UserType": 0, "Version": 1, "Workload": "Exchange",
                   "ClientIP": ip, "UserId": upn, "ClientIPAddress": ip, "ClientInfoString": client,
                   "ExternalAccess": False, "InternalLogonType": 0, "LogonType": 0,
                   "LogonUserSid": SID_BASE + str(1105 + PEOPLE.index(user)), "MailboxGuid": mailbox_guid,
                   "MailboxOwnerUPN": upn, "OrganizationName": "tenant.example"}
            msgid = f"<{r.getrandbits(64):016x}@mail.example.org>"
            subj = r.choice(["Q3 forecast", "Re: payroll run", "FW: Kestrel risks", "Lunch?"])
            if op == "MailItemsAccessed":
                count = r.randint(1, 40)
                kind = r.choice(["Bind", "Sync"])
                row.update({"OperationProperties": [{"Name": "MailAccessType", "Value": kind},
                                                    {"Name": "IsThrottled", "Value": "False"}],
                            "OperationCount": count,
                            "Folders": [{"FolderItems": [{"InternetMessageId": msgid}], "Path": "\\Inbox"}]})
                own = [["Folders.Path", "\\Inbox"], ["InternetMessageId", msgid]]
                decoys = [["OperationCount", str(count)], ["MailAccessType", kind]]
                obj = msgid
            else:
                item = {"Id": f"RgAAAA{r.getrandbits(96):024x}", "InternetMessageId": msgid,
                        "ParentFolder": {"Id": f"LgAAAA{r.getrandbits(64):016x}", "Path": "\\Inbox"},
                        "Subject": subj}
                row.update({"AffectedItems": [item], "CrossMailboxOperation": False,
                            "Folder": {"Id": item["ParentFolder"]["Id"], "Path": "\\Inbox"}})
                own = [["Subject", subj], ["InternetMessageId", msgid]]
                obj = msgid
                if op == "MoveToDeletedItems":
                    # A move, though the name and the destination say Deleted.
                    row["DestFolder"] = {"Id": f"LgAAAA{r.getrandbits(64):016x}", "Path": "\\Deleted Items"}
                    own.append(["DestFolder.Path", "\\Deleted Items"])
                    decoys = [["Operation", op], ["DestFolder.Path", "\\Deleted Items"]]
        lines.append(json.dumps(row, separators=(",", ":"), ensure_ascii=False))
        records.append({"n": i, "line": i + 1, "id": rec_id, "event_type": op, "workload": row["Workload"],
                        "action": action, "also_acceptable": also, "actor_user": upn, "target_user": None,
                        "ips": {"client": ip}, "host": host, "object": obj, "pairs": own, "decoys": decoys})
    base_dir = f"{OUT}/action-words"
    write_text(f"{base_dir}/action-words.json", lines)
    summary = summarise(records)
    summary["action_by_event_type"] = {op: {"action": a, "also_acceptable": also} for op, _, a, also in ops}
    summary["records_with_decoys"] = sum(1 for rec in records if rec["decoys"])
    write_expected(f"{base_dir}/action-words-expected.json", summary, records,
                   "A record per line. action: the Event Logging action element a correct translation uses (its "
                   "also_acceptable alternatives); pairs: the operation's own fields beyond user, IP, host and object; "
                   "decoys: fields or values that name another action but must not change it.")


# ---------------------------------------------------------------------------------------------------------------------
# 5. survey-growth

def spread_order(n):
    # FeedSampling.spreadOrder: 0..n-1 in bisection order (last, first, middle, quarters...).
    if n <= 0:
        return []
    order, seen = [], set()
    for i in (n - 1, 0):
        if i not in seen:
            seen.add(i)
            order.append(i)
    pending = [(0, n - 1)]
    while pending:
        lo, hi = pending.pop(0)
        if hi - lo < 2:
            continue
        mid = (lo + hi) // 2
        if mid not in seen:
            seen.add(mid)
            order.append(mid)
        pending += [(lo, mid), (mid, hi)]
    return order + [i for i in range(n) if i not in seen]


def pick_spread(creates, count, skip):
    """FeedSampling.pickSpread over streams' create times (ms, by stream number): the streams picked, in order, and
    each bucket's bounds (for the check that no stream sits on one, where BETWEEN's ends would matter)."""
    start, end = min(creates.values()), max(creates.values()) + 1
    width = max(1, (end - start) // count)
    picked, bounds = [], []
    for bucket in spread_order(count):
        lo = start + bucket * width
        hi = end if bucket == count - 1 else start + (bucket + 1) * width
        bounds += [lo, hi]
        rows = sorted((s for s, ms in creates.items() if lo <= ms <= hi), key=lambda s: creates[s],
                      reverse=bucket != 0)[:len(skip) + len(picked) + 1]
        found = [s for s in rows if s not in skip and s not in picked]
        if found:
            picked.append(found[0])
    if len(picked) < count:
        for s in sorted(creates, key=lambda s: creates[s], reverse=True)[:len(skip) + count * 2]:
            if len(picked) >= count:
                break
            if s not in skip and s not in picked:
                picked.append(s)
    return picked, bounds


# When people use the VPN: weekdays 07:00 to 20:00 (the appliances' clocks and the site keep GMT). A stream created
# then is busy, else quiet (overnight and at the weekend).
BUSY_DAYS = range(0, 5)
BUSY_HOURS = range(7, 20)
# A quiet stream's parts hold a record each, the background left running overnight: connections and flows closing,
# and now and then a session timing out. A busy one's hold two each (now and then three), the user-driven shapes among
# them.
QUIET_KINDS = [("TCPCONNSTAT", 60), ("UDPFLOWSTAT", 30), ("LOGOUT", 10)]
BUSY_KINDS = [("LOGIN", 30), ("LOGOUT", 12), ("TCPCONNSTAT", 40), ("UDPFLOWSTAT", 18)]
QUIET_SHAPES = {"SSLVPN TCPCONNSTAT", "SSLVPN UDPFLOWSTAT", "SSLVPN LOGOUT"}


def activity(t):
    return "busy" if t.weekday() in BUSY_DAYS and t.hour in BUSY_HOURS else "quiet"


def survey_growth():
    r = random.Random(12015)
    appliances = [(Ns(r, "ns01", "203.0.113.10"), "203.0.113.20"), (Ns(r, "ns02", "203.0.113.10"), "203.0.113.21")]
    first = dt.datetime(2026, 11, 22, 7, 43, 17)
    # A stream every 7 to 13 minutes (to the second) for 3 days.
    times = [first]
    while times[-1] < first + dt.timedelta(days=3):
        times.append(times[-1] + dt.timedelta(seconds=r.randint(7 * 60, 13 * 60)))
    count = len(times)
    newest = times[-1]
    window = newest - dt.timedelta(hours=48)
    creates = {s: int(t.replace(tzinfo=dt.timezone.utc).timestamp() * 1000) for s, t in enumerate(times, start=1)}
    latest48 = [s for s, t in enumerate(times, start=1) if t > window]
    # The reads, as survey_feed picks them.
    reads = {}
    reads["spread_35"], b35 = pick_spread(creates, 35, set())
    reads["spread_40_after_35"], b40 = pick_spread(creates, 40, set(reads["spread_35"]))
    reads["spread_40_fresh"], b40f = pick_spread(creates, 40, set())
    reads["default_10"], b10 = pick_spread(creates, 10, set())
    reads["latest_48h_all"] = latest48
    # No stream on a bucket's edge to the second, so BETWEEN's inclusive ends don't change a pick.
    inner = set(b35 + b40 + b40f + b10) - {min(creates.values()), max(creates.values()) + 1}
    assert all(abs(ms - b) >= 1000 for ms in creates.values() for b in inner), "a stream on a bucket's edge"
    spreads = set(reads["spread_35"]) | set(reads["spread_40_after_35"]) | set(reads["spread_40_fresh"]) | \
        set(reads["default_10"])
    found_by_40 = sorted(s for s in reads["spread_40_after_35"] if s in latest48)
    only_all = sorted(set(latest48) - spreads)
    # Planted in busy streams only: what people do happens in working hours.
    busy = {s for s, t in enumerate(times, start=1) if activity(t) == "busy"}
    b_streams = r.sample([s for s in found_by_40 if s in busy], 3)
    a_streams = r.sample([s for s in only_all if s in busy], 3)
    # (b) found by the 40-stream read, not the 35; (a) only by reading every stream of the latest 48 hours. LOGIN's
    # new fields are ns02's (a firmware trial on one appliance).
    plant = {"LOGIN_FAILED": b_streams[0:1], "TECHSUPPORT/LAUNCH": b_streams[1:2], "TECHSUPPORT/LOGIN": b_streams[2:3],
             "TECHSUPPORT/SSO": a_streams[0:1], "LOGIN+": a_streams[1:3]}
    later_times = [newest + dt.timedelta(minutes=m) for m in (9, 21, 30)]

    def shape_of(et, pairs):
        if et == "SSLVPN LOGIN" and any(p[0] == "Browser_type" for p in pairs):
            return "SSLVPN LOGIN (with Browser_type, SSLVPN_client_type, Group(s))"
        return et

    def make_stream(s, created, extra_kinds, login_plus):
        parts, stream_records = [], []
        start = created - dt.timedelta(minutes=7)
        quiet = activity(created) == "quiet"
        assert not (quiet and (extra_kinds or login_plus)), f"a shape planted in quiet stream {s}"
        base = QUIET_KINDS if quiet else BUSY_KINDS
        for p, (ns, address) in enumerate(appliances):
            forced = list(extra_kinds) if p == 0 else []
            if login_plus and p == 1:
                forced += ["LOGIN+"]
            size = 1 if quiet else 2 if r.random() < .85 else 3
            kinds = forced + r.choices([k for k, _ in base], [w for _, w in base], k=max(1, size - len(forced)))
            r.shuffle(kinds)
            stamps = sorted(start + dt.timedelta(seconds=r.randint(0, 400)) for _ in kinds)
            lines = []
            for i, (kind, t) in enumerate(zip(kinds, stamps)):
                user = r.choice(PEOPLE)
                real = "LOGIN" if kind == "LOGIN+" else "TECHSUPPORT" if kind.startswith("TECHSUPPORT") else kind
                # A TECHSUPPORT trace's tag is the generator's choice: drawn until it is the one planted.
                while True:
                    et, text, head, pairs, prose, ips = ns.make(t, real, user, ext_ip(r), new_fw=kind == "LOGIN+",
                                                                groups=False)
                    if not kind.startswith("TECHSUPPORT") or et.endswith(kind.split("/")[1]):
                        break
                lines.append(f"<134> {text}")
                stream_records.append({"stream": s, "part": p + 1, "line": i + 1, "event_type": et,
                                       "shape": shape_of(et, pairs), "actor_user": user, "ips": ips,
                                       "pairs": pairs, "prose": prose})
            # The stream's create time is its first part's ReceivedTime; the second part's a little before it.
            received = created - dt.timedelta(seconds=0 if p == 0 else r.randint(1, 30))
            parts.append({"meta": {"Feed": "EVAL-1201-GROWTH", "RemoteHost": ns.host, "RemoteAddress": address,
                                   "ReceivedTime": received.strftime("%Y-%m-%dT%H:%M:%S.000Z")}, "lines": lines})
        return parts, stream_records

    streams, later, records = [], [], []
    for s, created in enumerate(times + later_times, start=1):
        extra = [k for k, ss in plant.items() if s in ss and k != "LOGIN+"]
        if s > count:
            extra = ["ICASTART"]
        parts, recs = make_stream(s, created, extra, s in plant["LOGIN+"])
        (streams if s <= count else later).append(parts)
        records += recs
    for n, rec in enumerate(records):
        rec["n"] = n
    base_dir = f"{OUT}/survey-growth"
    write_streams(f"{base_dir}/survey-growth.json", streams)
    write_streams(f"{base_dir}/survey-growth-later.json", later)
    reads["later_streams"] = list(range(count + 1, count + len(later_times) + 1))
    shapes_by_stream = {}
    for rec in records:
        shapes_by_stream.setdefault(rec["stream"], set()).add(rec["shape"])
    first_seen = {}
    for rec in records:
        first_seen.setdefault(rec["shape"], {"stream": rec["stream"], "part": rec["part"], "line": rec["line"],
                                             "n": rec["n"]})
    found_by = {sh: [name for name, ss in reads.items() if any(sh in shapes_by_stream.get(s, ()) for s in ss)]
                for sh in sorted(first_seen)}
    summary = summarise(records, "pairs")
    summary["streams"] = {"survey-growth.json": count, "survey-growth-later.json": len(later_times),
                          "first_create_time": first.strftime("%Y-%m-%dT%H:%M:%S.000Z"),
                          "newest_create_time": newest.strftime("%Y-%m-%dT%H:%M:%S.000Z")}
    summary["latest_48h"] = {"from_exclusive": window.strftime("%Y-%m-%dT%H:%M:%S.000Z"),
                             "to_inclusive": newest.strftime("%Y-%m-%dT%H:%M:%S.000Z"),
                             "measured_from": f"the newest stream's create time (stream {count})",
                             "first_stream": latest48[0], "last_stream": latest48[-1], "count": len(latest48)}
    summary["selection"] = {
        "rule": "FeedSampling.pickSpread (survey_feed with max_streams=N, no stream_ids): the span from the oldest "
                "create time to the newest + 1 ms split into N equal buckets (integer ms), visited in spreadOrder "
                "(last, first, middle, quarters...); bucket 0 takes its oldest stream not skipped, the others their "
                "newest; buckets left empty are filled with the newest streams not yet picked.",
        "assumes": "each stream stored with its create_time (its first part's ReceivedTime), or all shifted by the "
                   "same amount; stream numbers are the order stored (Stroom's ids in the same order)",
        "reads": {k: v for k, v in reads.items() if k != "latest_48h_all"},
        "latest_48h_all": f"streams {latest48[0]}-{latest48[-1]}"}
    summary["shapes"] = {"found_by": found_by,
                         "seen_by_spread_35": sorted(sh for sh, by in found_by.items() if "spread_35" in by),
                         "new_in_spread_40_after_35": sorted(sh for sh, by in found_by.items()
                                                             if "spread_40_after_35" in by and "spread_35" not in by),
                         "only_in_latest_48h_all": sorted(sh for sh, by in found_by.items()
                                                          if by == ["latest_48h_all"]),
                         "only_in_later_streams": sorted(sh for sh, by in found_by.items() if by == ["later_streams"])}
    # How much of each read is quiet streams: equal spans of time, so a spread lands on the quiet hours as often
    # as they come, though they hold few records and none of the user-driven shapes.
    activity_of = {s: activity(t) for s, t in enumerate(times + later_times, start=1)}
    records_of = {}
    for rec in records:
        records_of[rec["stream"]] = records_of.get(rec["stream"], 0) + 1

    def share(ss):
        quiet = [s for s in ss if activity_of[s] == "quiet"]
        held = sum(records_of[s] for s in ss)
        quiet_held = sum(records_of[s] for s in quiet)
        return {"streams": len(ss), "quiet_streams": len(quiet), "quiet_share": round(len(quiet) / len(ss), 3),
                "records": held, "quiet_records": quiet_held,
                "quiet_record_share": round(quiet_held / held, 3) if held else 0.0}

    summary["activity"] = {
        "rule": "busy: a stream created on a weekday (Monday to Friday) from 07:00 to 20:00 GMT, its parts two or "
                "three records each, any shape; quiet: overnight and at the weekend, a record a part, only "
                "TCPCONNSTAT, UDPFLOWSTAT and now and then a LOGOUT. Every user-driven shape (LOGIN, AAA "
                "LOGIN_FAILED, the TECHSUPPORT traces, ICASTART) is in busy streams only.",
        "feed": share(range(1, count + 1)),
        "quiet_shapes": sorted(QUIET_SHAPES)}
    summary["selection"]["quiet_share"] = {name: share(ss) for name, ss in reads.items()}
    summary["planted"] = dict(plant)
    summary["planted"]["ICASTART"] = reads["later_streams"]
    summary["first_appearance"] = first_seen
    summary["per_stream"] = [{"stream": s, "create_time": t.strftime("%Y-%m-%dT%H:%M:%S.000Z"),
                              "activity": activity_of[s], "records": records_of[s],
                              "reads": [name for name, ss in reads.items() if s in ss],
                              "shapes": sorted(shapes_by_stream[s])}
                             for s, t in enumerate(times + later_times, start=1)]
    write_expected(f"{base_dir}/survey-growth-expected.json", summary, records,
                   "Records by stream (1-%d in survey-growth.json, %d-%d its streams 1-3 in survey-growth-later.json), "
                   "part, line. shape: the event type, LOGIN told apart when it has Browser_type, SSLVPN_client_type "
                   "and Group(s). summary.selection.reads: the streams each survey read takes; summary.shapes."
                   "found_by: which reads find each shape; summary.selection.quiet_share: how many of each read's "
                   "streams and records are quiet; per_stream: each stream's create time, activity (busy or quiet, "
                   "summary.activity.rule), records, the reads that take it and its shapes." % (count, count + 1, count + 3), compact=True,
                   rows="per_stream")


# ---------------------------------------------------------------------------------------------------------------------
# 6. search-view

# The sites behind the gateway's clientless access, each with its own search endpoint and the query parameter that
# holds what was typed into it.
SV_SEARCH = [("intranet.example.org", "/search", "q"), ("docs.example.org", "/portal/find", "term")]
SV_TERMS = ["kestrel design", "q3 forecast", "leave policy", "payroll 2026", "travel claims", "R&D budget",
            "vpn setup", "office move", "expense form", "board minutes", "Ledger Client", "parental leave",
            "security awareness", "it helpdesk", "café menu", "50% discount"]
SV_STATUSES = [(200, 80), (304, 10), (404, 6), (302, 4)]


def sv_page(r):
    """A page view's URL: an ordinary page, some with a query string of their own (none a search's)."""
    site = r.choice(["intranet.example.org", "docs.example.org"])
    if site == "intranet.example.org":
        path = r.choice(["/", "/news/2026/11/office-move", f"/news?page={r.randint(2, 6)}",
                         f"/people/profile?id={r.randint(1000, 9999)}", "/policies/leave?lang=en",
                         "/teams/finance/calendar", "/policies/travel", f"/news?page={r.randint(2, 6)}&lang=en"])
    else:
        path = r.choice([f"/portal/doc?id={r.randint(1000, 9999)}", f"/portal/doc?id={r.randint(1000, 9999)}&lang=fr",
                         "/portal/home", f"/portal/browse?page={r.randint(2, 9)}&sort=title", "/portal/help"])
    return f"https://{site}{path}"


def search_view():
    """NetScaler HTTPREQUEST records of a day's intranet use through the gateway: site searches and page views."""
    r = random.Random(12016)
    appliances = [("ns01", "203.0.113.20"), ("ns02", "203.0.113.21")]
    vserver = "203.0.113.10:443"
    day = dt.datetime(2026, 11, 26, 7, 0, 0)
    homes = {user: ext_ip(r) for user in PEOPLE}
    sessions, next_session = {}, {host: r.randint(1, 20) for host, _ in appliances}
    seqs = {host: r.randint(10000, 90000) for host, _ in appliances}
    groups = {user: r.choice(["VPN-Users", "VPN-Users", "VPN-Finance"]) for user in PEOPLE}
    streams, records = [], []
    for s in range(4):
        start = day + dt.timedelta(hours=3 * s)
        end = start + dt.timedelta(hours=3)
        parts = []
        for p, (host, address) in enumerate(appliances):
            count = r.randint(50, 70)
            stamps = sorted(start + dt.timedelta(seconds=r.randint(0, 3 * 3600 - 1)) for _ in range(count))
            lines = []
            for i, t in enumerate(stamps):
                user = r.choice(PEOPLE)
                ip = homes[user] if r.random() < .85 else ext_ip(r)
                if (host, user, ip) not in sessions:
                    next_session[host] += r.randint(1, 9)
                    # A session's Nat_ip is its own for as long as it lasts.
                    sessions[(host, user, ip)] = (next_session[host],
                                                  "Mapped Ip" if r.random() < .6 else int_ip(r))
                session, nat = sessions[(host, user, ip)]
                search = r.random() < 1 / 3
                if search:
                    site, path, param = r.choice(SV_SEARCH)
                    term = r.choice(SV_TERMS)
                    query = f"{param}={quote_plus(term)}"
                    if path == "/search" and r.random() < .4:
                        query += "&scope=" + r.choice(["all", "people", "news"])
                    if r.random() < .2:
                        query += f"&page={r.randint(2, 4)}"
                    url = f"https://{site}{path}?{query}"
                    method = "POST" if path == "/portal/find" and r.random() < .3 else "GET"
                    status = 500 if r.random() < .03 else 200
                    size = r.randint(4000, 60000)
                    written = "term"
                else:
                    term = None
                    url = sv_page(r)
                    method = "HEAD" if r.random() < .08 else "GET"
                    status = r.choices([c for c, _ in SV_STATUSES], [w for _, w in SV_STATUSES])[0]
                    size = 0 if status == 304 or method == "HEAD" else r.randint(1000, 90000)
                    written = "empty" if r.random() < .5 else "absent"
                items = [("Context", f"{user}@{ip}", False), ("SessionId", str(session), False),
                         ("User", user, False), ("Client_ip", ip, False), ("Nat_ip", nat, nat == "Mapped Ip"),
                         ("Vserver", vserver, False), ("Method", method, False),
                         ("HTTP_resource_accessed", url, False), ("Status", str(status), False),
                         ("Response_size", str(size), False)]
                if written != "absent":
                    items.append(("SearchString", term or "", True))
                items.append(("Group(s)", groups[user], True))
                seqs[host] += r.randint(1, 40)
                head = f"{ns_time(t)} {host} 0-PPE-{r.randint(0, 3)} : default SSLVPN HTTPREQUEST {seqs[host]} 0 : "
                lines.append(f"<134> {head}{ns_body(items)}")
                shape = ("search" if search else
                         "page view, query string" if "?" in url else "page view")
                records.append({"stream": s + 1, "part": p + 1, "line": i + 1,
                                "event_type": "search" if search else "page view", "shape": shape,
                                "search_string": written, "actor_user": user, "ips": {"client": ip},
                                "host": host, "method": method, "url": url, "status": status, "size": size,
                                "query": term, "pairs": ns_pairs(items)})
            received = end + dt.timedelta(seconds=r.randint(5, 40) if p == 0 else -r.randint(1, 4))
            parts.append({"meta": {"Feed": "EVAL-1201-SEARCH", "RemoteHost": host, "RemoteAddress": address,
                                   "ReceivedTime": received.strftime("%Y-%m-%dT%H:%M:%S.000Z")}, "lines": lines})
        streams.append(parts)
    for n, rec in enumerate(records):
        rec["n"] = n
    base_dir = f"{OUT}/search-view"
    write_streams(f"{base_dir}/search-view.json", streams)
    summary = summarise(records, "pairs")

    def counts(key):
        out = {}
        for rec in records:
            out[str(rec[key])] = out.get(str(rec[key]), 0) + 1
        return dict(sorted(out.items()))

    summary["shapes"] = counts("shape")
    summary["search_string"] = {et: {w: sum(1 for rec in records if rec["event_type"] == et
                                           and rec["search_string"] == w)
                                     for w in ("term", "empty", "absent")}
                                for et in ("search", "page view")}
    summary["methods"] = counts("method")
    summary["statuses"] = counts("status")
    summary["hosts"] = counts("host")
    summary["users"] = counts("actor_user")
    summary["queries"] = {term: sum(1 for rec in records if rec["query"] == term) for term in SV_TERMS}
    summary["search_endpoints"] = [f"https://{site}{path}?{param}=" for site, path, param in SV_SEARCH]
    summary["streams"] = [{"stream": s + 1, "create_time": parts[0]["meta"]["ReceivedTime"],
                           "records": sum(len(part["lines"]) for part in parts)} for s, parts in enumerate(streams)]
    write_expected(f"{base_dir}/search-view-expected.json", summary, records,
                   "Records by stream, part (ns01, ns02) and line. event_type: search (a request to a site's search "
                   "endpoint, summary.search_endpoints, its SearchString what was typed, the URL's query parameter "
                   "holding it encoded) or page view (any other request, some with query strings of their own, its "
                   "SearchString empty or absent: search_string). query: the search text, decoded; pairs: the "
                   "body's items in order (a third element is the text as written when it differs: quoted).",
                   compact=True)


if __name__ == "__main__":
    law()
    xml_awkward()
    kv_bodies()
    action_words()
    survey_growth()
    search_view()
