# Print volume

Reviews a person's printing over a period: each day's printing outside working hours that reached a number of pages,
with the documents and the repositories they came from; and, against the person's own baseline and their peers', the
pages and jobs printed, printing of documents from repositories they don't usually reach, and printing outside
working hours. Run for one person, for several with run_skill, or for everyone as a population screen
(compare_activity with scope population and this skill, which scores as the Scoring section says). Findings are
indicators with evidence for an analyst to weigh, never a conclusion about the person.

## When to use

- "has this person printed a lot out of hours?"
- "check a person's printing this month against their usual"
- "who printed large jobs outside working hours?"

## Parameters

- person (required): the person id, as the indexes' person field holds it.
- window_from (default now()-30d): the start of the period reviewed, an ISO 8601 time or a date expression.
- window_to (default now()): the end of the period reviewed (not included).
- baseline_from (default now()-210d): the start of the person's own baseline, before window_from.
- min_pages (default 100): the pages printed outside working hours in a day that make a finding.
- day_starts (default 8): the hour working hours start, 0 to 23, in time_zone.
- day_ends (default 18): the hour working hours end (not included), 1 to 24; weekends are outside them.
- time_zone (default UTC): the zone of the times given, of the working hours and of the results.

## Steps

1. Compare the period with the person's own baseline and their peers, scored as this skill's Scoring says (the pages
   printed, the repositories printed from, the printing outside working hours):
   ```json
   {"tool": "compare_activity", "arguments": {"skill": "Print volume", "person": "{person}", "window_from": "{window_from}", "window_to": "{window_to}", "baseline_from": "{baseline_from}", "unit": "day", "time_zone": "{time_zone}", "sources": ["[[the print index, by name]]"], "sum_fields": ["[[the pages field]]"], "breadth_fields": ["[[the field of the repository a printed document came from]]"], "peers": true}}
   ```
2. Read the person's printing in the period, keeping the fields this skill's Fields to keep names:
   ```json
   {"tool": "activity_timeline", "arguments": {"person": "{person}", "time_from": "{window_from}", "time_to": "{window_to}", "time_zone": "{time_zone}", "view": "spans", "sources": ["[[the print index, by name]]"], "skill": "Print volume"}}
   ```
3. Sum each day's print jobs outside working hours:
   ```json
   {"tool": "table", "arguments": {"path": "/outputs/timelines/{person}/events.csv", "time_zone": "{time_zone}", "eval": [{"as": "day", "expression": "formatDate(${time}, 'yyyy-MM-dd')"}, {"as": "outside_hours", "expression": "or(isWeekend(${time}), lessThan(toInteger(formatDate(${time}, 'H')), {day_starts}), greaterThanOrEqualTo(toInteger(formatDate(${time}, 'H')), {day_ends}))"}], "where": [{"column": "[[the event type field]]", "op": "=", "value": "[[its value for a print job, the Events schema's Print]]"}, {"column": "outside_hours", "op": "=", "value": "true"}], "group_by": ["day"], "aggregates": [{"function": "count", "as": "jobs"}, {"function": "sum", "column": "[[the pages field]]", "as": "pages"}, {"function": "min", "column": "time", "as": "first"}, {"function": "max", "column": "time", "as": "last"}, {"expression": "distinct(${[[the field of the repository a printed document came from]]}, ' ', 10)", "as": "repositories"}, {"expression": "joining(concat(${StreamId}, ':', ${EventId}), ';', 50)", "as": "events"}], "out": "/outputs/skills/print-volume-{person}/print-days.csv"}}
   ```
4. Write each day that reached min_pages as a finding:
   ```json
   {"tool": "table", "arguments": {"path": "/outputs/skills/print-volume-{person}/print-days.csv", "where": [{"column": "pages", "op": ">=", "value": "{min_pages}"}], "eval": [{"as": "indicator", "expression": "'print_outside_hours'"}, {"as": "person", "expression": "'{person}'"}, {"as": "time", "expression": "${first}"}, {"as": "end", "expression": "${last}"}, {"as": "source", "expression": "'[[the print index, by name]]'"}, {"as": "evidence", "expression": "${events}"}, {"as": "why", "expression": "concat(${pages}, ' pages in ', ${jobs}, ' job(s) outside working hours on ', ${day}, ', from ', ${repositories})"}, {"as": "confidence", "expression": "'medium'"}, {"as": "skill", "expression": "'Print volume'"}], "select": ["indicator", "person", "time", "end", "source", "evidence", "why", "confidence", "skill"], "out": "/outputs/skills/print-volume-{person}/skill-findings.csv"}}
   ```

## Fields to keep

- [[the print index, by name]]: [[the event type field]], [[the pages field]], [[the field of the repository a printed document came from]]

## Scoring

- features: volume, novelty, rhythm, peers
- extra: [[the event type field]]:[[the print job type]]
- working hours: [[the site's working days and hours, e.g. Mon-Fri 08:00-18:00]]

## Output

The findings (skill-findings.csv) as a table in the chat, each an indicator with its evidence (StreamId:EventId),
never a conclusion: each day's printing outside working hours that reached min_pages (the pages, the jobs and the
repositories printed from); then compare_activity's findings (the pages against the person's baseline and their
peers', a repository printed from for the first time, printing outside working hours), each with its alternative
explanation (a deadline, a board or audit pack, a new role, a shift pattern); or that there are none. Never intent
or guilt.
