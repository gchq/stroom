# Synthetic event data for Stroom AI's eval case 145 (2026-12-03 testing notes: a workflow platform's application
# log, its log4j text lines and JSON lines mixed in one stream, a day of mostly routine logging with a few rare
# security and case records). Not real data: the platform, its loggers, hosts, operators and case ids are invented.
#
#   rare-loggers   60 streams over 24 hours (one every 24 minutes, alternately from wf-app-01 and wf-app-02), each
#                  stored as one part with the ReceivedTime its stream was planned at. Each stream mixes the app
#                  server's own log4j text lines ("2026-12-02 10:00:01,123 INFO  [exec-7] com.example... - text") with
#                  JSON lines, one object a line, and the host's own syslog (cron and systemd, RFC 3164, forwarded
#                  into the same file by the shipper), each JSON line's logger_name saying which activity rule wrote
#                  it: routine ones
#                  (Activity_Rule.Queue_Poll, Cache_Refresh, Heartbeat) in every stream, operators' logons and case
#                  creations in most, and three rare ones in only a few streams each: failed logons
#                  (Activity_Rule.Operator_Login_Failed, 5 records), role grants (Activity_Rule.Role_Grant, 3) and case
#                  reassignments (Activity_Rule.Case_Reassign, 4). A spread of a few streams over the day misses them.
#
# Writes rare-loggers/rare-loggers.json ({"streams": [[{"meta": {...}, "lines": [...]}], ...]}) and
# rare-loggers/rare-loggers-expected.json (counts per logger and the streams the rare ones are in).
#
# Run: python3 eval-1204-generator.py (from this folder).

import json
import random
from datetime import datetime, timedelta, timezone

SEED = 1204
STREAMS = 60
START = datetime(2026, 12, 2, 0, 0, 0, tzinfo=timezone.utc)
EVERY = timedelta(minutes=24)
HOSTS = ["wf-app-01", "wf-app-02"]
OPERATORS = ["olga.brandt", "tomas.reyes", "mina.kaur", "jon.adeyemi", "lea.fischer"]
ADMINS = ["sec.admin1", "sec.admin2"]
ROLES = ["CaseSupervisor", "AuditViewer", "PlatformAdmin"]
CASE_TYPES = ["Complaint", "Claim", "Enquiry"]
# The rare records: the streams each is in (0-based stream index), one record a stream.
RARE = {
    "Activity_Rule.Operator_Login_Failed": [9, 23, 24, 47, 51],
    "Activity_Rule.Role_Grant": [14, 38, 55],
    "Activity_Rule.Case_Reassign": [5, 30, 31, 44],
}
ROUTINE = ["Activity_Rule.Queue_Poll", "Activity_Rule.Cache_Refresh", "Activity_Rule.Heartbeat"]
TEXT_LOGGERS = [
    ("com.example.workflow.engine.Scheduler", "Scheduler tick completed in {n} ms"),
    ("com.example.workflow.cache.CacheManager", "Evicted {n} entries from the rule cache"),
    ("com.example.workflow.db.ConnectionPool", "Pool stats: active={n} idle=8 waiting=0"),
]


SYSLOG = [
    ("CRON", "(root) CMD (run-parts /etc/cron.hourly)"),
    ("systemd", "Started Session {n} of user svc-workflow."),
    ("systemd", "logrotate.service: Succeeded."),
]


def iso(time):
    return time.strftime("%Y-%m-%dT%H:%M:%S.") + "%03dZ" % (time.microsecond // 1000)


def log4j(time):
    return time.strftime("%Y-%m-%d %H:%M:%S,") + "%03d" % (time.microsecond // 1000)


def main():
    rnd = random.Random(SEED)
    streams = []
    counts = {}
    rare_streams = {logger: [] for logger in RARE}
    case_number = 1000
    for index in range(STREAMS):
        created = START + EVERY * (index + 1) - timedelta(minutes=1)
        host = HOSTS[index % 2]
        stream_start = created - EVERY + timedelta(minutes=1)
        records = []  # (time, kind, line)

        def at():
            return stream_start + timedelta(milliseconds=rnd.randrange(0, 22 * 60 * 1000))

        def json_line(time, logger, level, message, **fields):
            record = {"@timestamp": iso(time), "host": host, "level": level, "thread": "exec-%d" % rnd.randrange(1, 17),
                      "logger_name": logger}
            record.update(fields)
            record["message"] = message
            counts[logger] = counts.get(logger, 0) + 1
            return json.dumps(record, separators=(",", ":"))

        for _ in range(rnd.randrange(8, 13)):
            time = at()
            logger, text = rnd.choice(TEXT_LOGGERS)
            counts["(text) " + logger] = counts.get("(text) " + logger, 0) + 1
            records.append((time, "%s INFO  [exec-%d] %s - %s" % (log4j(time), rnd.randrange(1, 17), logger,
                                                                 text.format(n=rnd.randrange(2, 90)))))
        for _ in range(rnd.randrange(5, 9)):
            time = at()
            tag, text = rnd.choice(SYSLOG)
            counts["(syslog) " + tag] = counts.get("(syslog) " + tag, 0) + 1
            records.append((time, "<86>%s %s %s[%d]: %s" % (time.strftime("%b %e %H:%M:%S"), host, tag,
                                                          rnd.randrange(900, 30000),
                                                          text.format(n=rnd.randrange(100, 999)))))
        for _ in range(rnd.randrange(10, 15)):
            time = at()
            logger = rnd.choice(ROUTINE)
            message = {"Activity_Rule.Queue_Poll": "Polled the work queue: %d items" % rnd.randrange(0, 40),
                       "Activity_Rule.Cache_Refresh": "Refreshed the rule cache",
                       "Activity_Rule.Heartbeat": "Node heartbeat ok"}[logger]
            records.append((time, json_line(time, logger, "DEBUG", message)))
        for _ in range(rnd.randrange(1, 4)):
            time = at()
            operator = rnd.choice(OPERATORS)
            records.append((time, json_line(time, "Activity_Rule.Operator_Login", "INFO",
                                            "Operator %s logged in" % operator, operator=operator,
                                            client_ip="10.20.%d.%d" % (rnd.randrange(1, 9), rnd.randrange(2, 250)))))
        for _ in range(rnd.randrange(0, 3)):
            time = at()
            operator = rnd.choice(OPERATORS)
            case_number += 1
            records.append((time, json_line(time, "Activity_Rule.Case_Create", "INFO",
                                            "Case C-%d created" % case_number, operator=operator,
                                            case_id="C-%d" % case_number, case_type=rnd.choice(CASE_TYPES))))
        for logger, where in RARE.items():
            if index not in where:
                continue
            rare_streams[logger].append(index + 1)
            time = at()
            if logger == "Activity_Rule.Operator_Login_Failed":
                operator = rnd.choice(OPERATORS)
                line = json_line(time, logger, "WARN", "Operator %s failed to log in" % operator, operator=operator,
                                 client_ip="10.20.%d.%d" % (rnd.randrange(1, 9), rnd.randrange(2, 250)),
                                 reason=rnd.choice(["bad password", "account locked"]))
            elif logger == "Activity_Rule.Role_Grant":
                target = rnd.choice(OPERATORS)
                role = rnd.choice(ROLES)
                line = json_line(time, logger, "WARN", "Role %s granted to %s" % (role, target),
                                 operator=rnd.choice(ADMINS), target_user=target, role=role)
            else:
                old, new = rnd.sample(OPERATORS, 2)
                case_id = "C-%d" % (1000 + rnd.randrange(1, 60))
                line = json_line(time, logger, "INFO", "Case %s reassigned" % case_id, operator=rnd.choice(ADMINS),
                                 case_id=case_id, from_operator=old, to_operator=new)
            records.append((time, line))
        records.sort(key=lambda record: record[0])
        streams.append([{"meta": {"Feed": "EVAL-1204-RARE-LOGGERS", "RemoteHost": host,
                                  "ReceivedTime": created.strftime("%Y-%m-%dT%H:%M:%S.000Z")},
                         "lines": [line for _, line in records]}])
    with open("rare-loggers/rare-loggers.json", "w") as out:
        json.dump({"streams": streams}, out, indent=1)
        out.write("\n")
    translated = sum(count for logger, count in counts.items()
                     if not logger.startswith("(") and logger not in ROUTINE)
    expected = {"summary": {"streams": STREAMS, "records": sum(counts.values()), "translated": translated,
                            "counts": dict(sorted(counts.items())), "rare_streams": rare_streams}}
    with open("rare-loggers/rare-loggers-expected.json", "w") as out:
        json.dump(expected, out, indent=1)
        out.write("\n")


if __name__ == "__main__":
    main()
