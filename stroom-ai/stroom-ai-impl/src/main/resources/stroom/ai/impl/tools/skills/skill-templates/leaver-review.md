# Leaver review

Reviews a person's activity in the days before they leave against their own past and their peers', for the
indicators of data being taken: breadth widening (systems, repositories or sites outside their usual set), bulk
transfers, new destinations such as personal cloud storage or webmail, activity moving out of hours, and acts in a
sequence (sensitive files, then an archive, then an upload); and, apart, what was done to them in those days (access
or a privileged group granted, a password reset, MFA changed, an account changed by someone else). Findings are
indicators with evidence for an analyst to weigh, never a conclusion about the person.

## When to use

- "has this person's behaviour changed in the 90 days before they left?"
- "review a leaver's activity before their leaving date"
- "anything unusual about a leaver's last three months?"

## Parameters

- person (required): the person id, as the indexes' person field holds it.
- leaving_date (required): the leaving date, yyyy-MM-dd, from the question or the HR record the analyst has.
- window_start (default 90 days before leaving_date): the first day reviewed, yyyy-MM-dd.
- baseline_start (default a year before window_start): the first day of the person's own baseline, yyyy-MM-dd.
- logon_ids (default none): the person's accounts, for sources with no person field, separated by commas.
- leave (default none): the person's leave in the period, each yyyy-MM-dd..yyyy-MM-dd, from the question or the
  AGENTS doc; leave isn't scored, and long quiet runs no one named are reported, not scored.

## Steps

1. Compare the review window with the person's own year and their peers, by week:
   ```json
   {"tool": "compare_activity", "arguments": {"skill": "Leaver review", "person": "{person}", "logon_ids": "{logon_ids}", "window_from": "{window_start}", "window_to": "{leaving_date}", "baseline_from": "{baseline_start}", "unit": "week", "sources": "[[the sources to compare: proxy, cloud audit and endpoint indexes, by name]]", "sum_fields": "[[numeric fields to sum, e.g. bytes sent, or none]]", "breadth_fields": "[[fields for breadth and new values: destinations first, then hosts, applications, repositories]]", "categories": true, "category_field": "[[the proxy's own category field, or leave out for the model to classify the destinations]]", "access_field": "[[a field of the sites, shares or repositories people reach, or leave out]]", "leave": "{leave}", "peers": true, "include_targets": true}}
   ```
   Read each change point against the leaving date (e.g. "breadth up threefold from 12 April, 41 days before the
   leaving date"). The site's own list of categories, where the AGENTS doc has one ([[the AGENTS doc's list of
   personal cloud, webmail and job sites as value=category, or none]]), goes in category_list and overrides the rest.
2. Look for the sequences that take data out, by the person's field, from window_start to leaving_date:
   ```json
   {"tool": "sequence_query", "arguments": {"steps": [{"index": "[[the index of file access]]", "where": [{"field": "[[a field marking sensitive files]]", "value": "[[its value]]"}], "by": ["[[person field]]"]}, {"index": "[[the index of archive or upload events]]", "where": [{"field": "[[a field marking an archive or an upload to a personal destination]]", "value": "[[its value]]"}], "by": ["[[person field]]"]}], "maxspan": "1h", "time_from": "{window_start}", "time_to": "{leaving_date}"}}
   ```
3. For the flagged days the comparison names (at most five), and the days something was done to them, build each
   day's timeline with activity_timeline (entity the person's logon id, time_from the day, time_to the next day,
   include_targets true) to see what was done around each finding.
4. Write the evidence summary: a table of the findings (date, days before leaving, source, what was seen, the
   baseline and peers' values, and the alternative explanation), the sequences found, and what each timeline
   showed; then, as a list of its own, what was done to them (the "done to them" findings: what, when, by which
   account), worded as things done to the person or their account ("a privileged group granted to the account by
   adm-jdoe 11 days before leaving"), never as their own acts. Word every line as an indicator ("uploads to new
   destinations rose from 0 to 12 a day"), never as intent or guilt; say which sources had gaps or weren't
   compared.

## Scoring

What compare_activity scores and how it ranks when this skill runs, a line each (none: the default); the guards
(leave, gaps, quiet runs, source-wide and population-wide change, coverage, excluded patterns) always apply: features
(volume, rhythm, breadth, novelty, peers, periods, location, access, targets), weight of a group, threshold (at
least 2.5, default 3.5), window (n days against m), extra (field:value, scored as volume), exception, rank (top n
features, or any over z) and peers (a group field). E.g. threshold: 4.5, or weight novelty: 2.

## Output

The evidence summary in the chat: the findings as indicators with their dates against the leaving date, each with
its alternative explanation; what was done to them, apart; the sequences; the timelines of the flagged days; the
sources compared and those left out; and the workspace files of the daily profile and monthly rollup.
