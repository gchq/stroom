# External email

Reviews a person's email with attachments sent outside the organisation over a period: each day's mail to a domain
that isn't one of the organisation's or a partner's, the attachments and their size, and apart the mail to personal
webmail domains; and, against the person's own baseline, bursts of mail, recipient domains never used before and
mail sent outside working hours. Run for one person, for several with run_skill, or for everyone as a population
screen (compare_activity with scope population and this skill, which counts the Event chains below and scores as the
Scoring section says). Findings are indicators with evidence for an analyst to weigh, never a conclusion about the
person.

## When to use

- "has this person emailed attachments to a personal account?"
- "check a person's external email with attachments this month"
- "who sent files to webmail or new external domains?"

## Parameters

- person (required): the person id, as the indexes' person field holds it.
- internal_domains (required): the organisation's own mail domains, separated by commas.
- window_from (default now()-30d): the start of the period reviewed, an ISO 8601 time or a date expression.
- window_to (default now()): the end of the period reviewed (not included).
- baseline_from (default now()-210d): the start of the person's own baseline, before window_from.
- partner_domains (default none): the domains of partners mail routinely goes to, separated by commas; mail to them
  isn't a finding.
- personal_domains (default none): the personal webmail domains the site lists, separated by commas; mail to them is
  a finding of its own.
- time_zone (default UTC): the zone of the times given, of the days and of the results.

## Steps

1. Compare the period with the person's own baseline, scored as this skill's Scoring says (the mail sent, the
   recipient domains used, the mail outside working hours):
   ```json
   {"tool": "compare_activity", "arguments": {"skill": "External email", "person": "{person}", "window_from": "{window_from}", "window_to": "{window_to}", "baseline_from": "{baseline_from}", "unit": "day", "time_zone": "{time_zone}", "sources": ["[[the mail index, by name]]"], "sum_fields": ["[[the attachments' size field]]"], "breadth_fields": ["[[the recipient domain field]]"]}}
   ```
2. Read the person's mail in the period, keeping the fields this skill's Fields to keep names:
   ```json
   {"tool": "activity_timeline", "arguments": {"person": "{person}", "time_from": "{window_from}", "time_to": "{window_to}", "time_zone": "{time_zone}", "view": "spans", "sources": ["[[the mail index, by name]]"], "skill": "External email"}}
   ```
3. Sum each day's mail with attachments to each domain outside the organisation and its partners:
   ```json
   {"tool": "table", "arguments": {"path": "/outputs/timelines/{person}/events.csv", "time_zone": "{time_zone}", "eval": [{"as": "day", "expression": "formatDate(${time}, 'yyyy-MM-dd')"}], "where": [{"column": "[[the event type field]]", "op": "=", "value": "[[its value for mail sent, the Events schema's Send of an Email]]"}, {"column": "[[the attachment count field]]", "op": ">", "value": "0"}, {"column": "[[the recipient domain field]]", "op": "not_in", "value": "{internal_domains}, {partner_domains}"}], "group_by": ["day", "[[the recipient domain field]]"], "aggregates": [{"function": "count", "as": "mails"}, {"function": "sum", "column": "[[the attachment count field]]", "as": "attachments"}, {"function": "sum", "column": "[[the attachments' size field]]", "as": "bytes"}, {"function": "min", "column": "time", "as": "first"}, {"function": "max", "column": "time", "as": "last"}, {"expression": "joining(concat(${StreamId}, ':', ${EventId}), ';', 50)", "as": "events"}], "out": "/outputs/skills/external-email-{person}/mail-days.csv"}}
   ```
4. Write each day's mail to a personal webmail domain as a finding:
   ```json
   {"tool": "table", "arguments": {"path": "/outputs/skills/external-email-{person}/mail-days.csv", "where": [{"column": "[[the recipient domain field]]", "op": "in", "value": "{personal_domains}"}], "eval": [{"as": "indicator", "expression": "'mail_to_personal_domain'"}, {"as": "person", "expression": "'{person}'"}, {"as": "time", "expression": "${first}"}, {"as": "end", "expression": "${last}"}, {"as": "source", "expression": "'[[the mail index, by name]]'"}, {"as": "evidence", "expression": "${events}"}, {"as": "why", "expression": "concat(${mails}, ' mail(s) with ', ${attachments}, ' attachment(s), ', ${bytes}, ' bytes, to the personal domain ', ${[[the recipient domain field]]}, ' on ', ${day})"}, {"as": "confidence", "expression": "'medium'"}, {"as": "skill", "expression": "'External email'"}], "select": ["indicator", "person", "time", "end", "source", "evidence", "why", "confidence", "skill"], "out": "/outputs/skills/external-email-{person}/personal/skill-findings.csv"}}
   ```
5. Write each day's mail to any other external domain as a finding:
   ```json
   {"tool": "table", "arguments": {"path": "/outputs/skills/external-email-{person}/mail-days.csv", "where": [{"column": "[[the recipient domain field]]", "op": "not_in", "value": "{personal_domains}"}], "eval": [{"as": "indicator", "expression": "'mail_to_external_domain'"}, {"as": "person", "expression": "'{person}'"}, {"as": "time", "expression": "${first}"}, {"as": "end", "expression": "${last}"}, {"as": "source", "expression": "'[[the mail index, by name]]'"}, {"as": "evidence", "expression": "${events}"}, {"as": "why", "expression": "concat(${mails}, ' mail(s) with ', ${attachments}, ' attachment(s), ', ${bytes}, ' bytes, to the external domain ', ${[[the recipient domain field]]}, ' on ', ${day})"}, {"as": "confidence", "expression": "'medium'"}, {"as": "skill", "expression": "'External email'"}], "select": ["indicator", "person", "time", "end", "source", "evidence", "why", "confidence", "skill"], "out": "/outputs/skills/external-email-{person}/external/skill-findings.csv"}}
   ```

## Fields to keep

- [[the mail index, by name]]: [[the event type field]], [[the recipient domain field]], [[the attachment count field]], [[the attachments' size field]]

## Event chains

- any: chain [[the endpoint index]]:[[the archive created type]] -> [[the mail index, by name]]:[[the mail sent type]] within 1h

## Scoring

- features: volume, novelty, rhythm
- extra: [[the event type field]]:[[the mail sent type]]
- working hours: [[the site's working days and hours, e.g. Mon-Fri 08:00-18:00]]

## Output

The findings (skill-findings.csv) as a table in the chat, each an indicator with its evidence (StreamId:EventId),
never a conclusion: each day's mail with attachments to a personal webmail domain, then to any other domain outside
the organisation and its partners (the mails, attachments and bytes); then compare_activity's findings (a burst of
mail against the person's baseline, a recipient domain never used before, mail outside working hours), each with its
alternative explanation (a new customer or supplier, a partner not yet listed, sending their own documents home with
permission); or that there are none. Never intent or guilt.
