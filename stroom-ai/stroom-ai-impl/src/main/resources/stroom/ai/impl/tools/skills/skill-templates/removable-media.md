# Removable media

Reviews a person's copying of data to removable media over a period: a device attached, then files written to it
within a window, on a device that isn't one of the site's approved devices; and, against the person's own baseline,
the volume written, a device never seen before and copying outside working hours. Run for one person, for several
with run_skill, or for everyone as a population screen (compare_activity with scope population and this skill, which
counts the Event chains below and scores as the Scoring section says). Findings are indicators with evidence for an
analyst to weigh, never a conclusion about the person.

## When to use

- "has this person copied files to a USB drive this month?"
- "check a person for data copied to removable media"
- "who wrote files to a new removable device out of hours?"

## Parameters

- person (required): the person id, as the indexes' person field holds it.
- window_from (default now()-30d): the start of the period reviewed, an ISO 8601 time or a date expression.
- window_to (default now()): the end of the period reviewed (not included).
- baseline_from (default now()-210d): the start of the person's own baseline, before window_from.
- within (default 30m): the most time between a device attached and a file written to it, e.g. 10m or 1h.
- approved_devices (default none): the site's approved devices (e.g. issued backup drives), as the device field holds
  them, separated by commas; a copy to one of them isn't a finding.
- time_zone (default UTC): the zone of the times given and of the results.

## Steps

1. Compare the period with the person's own baseline, scored as this skill's Scoring says (the files written, the
   devices seen, the events outside working hours):
   ```json
   {"tool": "compare_activity", "arguments": {"skill": "Removable media", "person": "{person}", "window_from": "{window_from}", "window_to": "{window_to}", "baseline_from": "{baseline_from}", "unit": "day", "time_zone": "{time_zone}", "sources": ["[[the index of device and file events, by name]]"], "breadth_fields": ["[[the device field]]"]}}
   ```
2. Find each device attached then written to on the same host within the window:
   ```json
   {"tool": "sequence_query", "arguments": {"steps": [{"index": "[[the index of device and file events, by name]]", "where": [{"field": "[[the event type field]]", "value": "[[its value for removable media attached, the Events schema's Install of Media]]"}], "by": ["[[the host field]]"], "fields": ["[[the device field]]"]}, {"index": "[[the index of device and file events, by name]]", "where": [{"field": "[[the event type field]]", "value": "[[its value for a file written to removable media, the Events schema's Copy to Media]]"}], "by": ["[[the host field]]"], "fields": ["[[the file name field]]"]}], "maxspan": "{within}", "person": "{person}", "time_from": "{window_from}", "time_to": "{window_to}", "time_zone": "{time_zone}", "out": "/outputs/skills/removable-media-{person}/sequences.csv"}}
   ```
3. Write each sequence on a device that isn't approved as a finding:
   ```json
   {"tool": "table", "arguments": {"path": "/outputs/skills/removable-media-{person}/sequences.csv", "where": [{"column": "s1_[[the device field]]", "op": "not_in", "value": "{approved_devices}"}], "eval": [{"as": "indicator", "expression": "'removable_media_write'"}, {"as": "person", "expression": "'{person}'"}, {"as": "time", "expression": "${s1_time}"}, {"as": "end", "expression": "${s2_time}"}, {"as": "source", "expression": "'[[the index of device and file events, by name]]'"}, {"as": "evidence", "expression": "concat(${s1_StreamId}, ':', ${s1_EventId}, ';', ${s2_StreamId}, ':', ${s2_EventId})"}, {"as": "why", "expression": "concat('a file written to ', ${s1_[[the device field]]}, ' on ', ${[[the host field]]}, ', ', ${gap_1_2_s}, ' s after it was attached; not an approved device')"}, {"as": "confidence", "expression": "'medium'"}, {"as": "skill", "expression": "'Removable media'"}], "select": ["indicator", "person", "time", "end", "source", "evidence", "why", "confidence", "skill"], "out": "/outputs/skills/removable-media-{person}/skill-findings.csv"}}
   ```

## Event chains

- [[the index of device and file events, by name]]: chain [[the removable media attached type]] -> [[the file written to removable media type]] within 30m

## Scoring

- features: volume, novelty, rhythm
- extra: [[the event type field]]:[[the file written to removable media type]]
- working hours: [[the site's working days and hours, e.g. Mon-Fri 08:00-18:00]]

## Output

The findings (skill-findings.csv) as a table in the chat, each an indicator with its evidence (StreamId:EventId),
never a conclusion: when a device that isn't approved was written to, on which host, and how soon after it was
attached; then compare_activity's findings (the volume written against the person's baseline, a device never seen
before, copying outside working hours), each with its alternative explanation (an issued device not yet on the list,
a planned backup, a site visit); or that there are none. Never intent or guilt.
