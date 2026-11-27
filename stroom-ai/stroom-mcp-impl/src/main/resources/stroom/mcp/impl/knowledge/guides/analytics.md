# Analytics: how compare_activity and activity_timeline score, flag and rank

Read only when the user asks how something was scored, or why someone was or wasn't flagged. Each number below is
the code's (a test holds them together). A finding's own workings are in its row of the findings file and in the
JSON result; `compare_activity` with `explain` (a person and a feature) gives one feature's arithmetic day by day
from the aggregates already read, with no new query. Findings are indicators for an analyst to weigh, never a verdict.

## Constants

| Name | Value |
| --- | --- |
| threshold | 3.5 |
| least skill threshold | 2.5 |
| mad scale | 1.4826 |
| mean absolute deviation scale | 1.2533 |
| constant baseline z | 10 |
| largest z | 50 |
| fewest baseline values | 5 |
| same weekdays | 8 |
| least events change | 10 |
| least active hours change | 2 |
| least count change | 1 |
| least time change minutes | 60 |
| least relative change | 0.5 |
| source share | 0.5 |
| quiet run days | 7 |
| novelty burn-in days | 28 |
| change point fewest weeks a side | 2 |
| source shift days | 7 |
| fewest days a window | 3 |
| drift fewest months | 4 |
| least rhythm distance | 0.1 |
| fewest peers | 5 |
| ranked features | 3 |
| people ranked | 10 |
| population share | 0.25 |
| fewest people sharing | 3 |
| person window days | 30 |
| person baseline days | 180 |
| screen window days | 182 |
| screen baseline days | 365 |
| usual source share | 0.5 |
| usual source fewest active days | 10 |
| silence fewest events for a cadence | 10 |
| silence usual gaps | 10 |
| silence fewest events elsewhere | 3 |
| incomplete unclassified share | 0.25 |

## The score

A robust z: the value less the baseline's median, over mad scale times the baseline's median absolute deviation
(MAD). Where the MAD is 0 but the values vary, the mean absolute deviation times its scale is the spread; where the
baseline is constant, a value equal to it scores 0 and any other the constant baseline z with its sign. No score is
given on fewer than the fewest baseline values. In ranking and in what is shown, a z counts for at most the largest z.

A value is a finding where |z| is at least the threshold and its change from the median is at least the feature's
least change (events, active hours, a count of values) and at least the least relative change of the median; a time
of day (the first or last activity) needs the least time change instead.

## Baselines

- **Unit day**: each window day against the same weekday in the previous same weekdays weeks (its days scored
  only).
- **Unit week or month**: each window against the baseline's windows of the same length, each with at least the
  fewest days a window scored.
- Only scored days enter a baseline: never leave given, an approved exception, a day the source holds no data for
  anyone (an outage or retention), or a quiet run (at least quiet run days with no activity, reported, not scored).
- A field held over only part of the source's days is scored over those days alone.
- New values are counted only after the novelty burn-in days from the baseline's start.

## Change points, drift and rhythm

- **Change point**: on weekly means, the split leaving the least absolute deviation of each side from its median,
  at least change point fewest weeks a side; sized as the medians' difference over mad scale times the sides' pooled
  MAD; a finding at the threshold or more with the least change and the least relative change of the level before;
  dated to the day. Not scored where a feed joins or leaves the source, or a field starts or stops being held, then.
- **Drift**: the Theil-Sen slope of the monthly means (medians for a time of day), months with at least the fewest
  baseline values days, over at least drift fewest months; a finding where the total drift is at least the least
  change and the least relative change of the starting level (the least time change for a time).
- **Rhythm**: a month's events by hour of the week against the baseline months' summed, as a total variation
  distance (0 the same shape, 1 none shared); scored against each baseline month's distance from the rest (at least
  the fewest baseline values months), a finding at the threshold and at least the least rhythm distance past their
  median.
- **Peers**: the person's daily events against their peer group's daily median, with at least the fewest peers.

## Guards (always applied)

- **Source-wide**: everyone else's events per person (the person's own left out), scored against their own
  baseline the same way: past the threshold, the same direction, and moved at least source share as far relative to
  their level. Then the change is the source's (a pipeline, collection), listed apart and never ranked. A change
  point within source shift days of the source's own counts likewise.
- **Leave, exceptions, outages, quiet runs**: those days aren't scored (above).
- **Coverage edges**: a change point where a feed or a field starts or stops is a note, not a finding.
- **Population-wide** (screen): a kind and feature at least population share of the people screened (and at least
  fewest people sharing) have over overlapping days is everyone's, not ranked.
- **Usual sources**: a source is usual for a person where it reported them on at least usual source share of their
  active baseline days (at least usual source fewest active days); its share of their active days is then a feature,
  so a drop while it still reports for others is a finding.
- **Excluded patterns**: each keeps its own daily counts, scored as any feature, so an exclusion never hides a change.

## Ranking (the population screen)

A person's score is the sum of their largest scores of ranked features different features (a source and a feature
counted once, whatever its kind); the people ranked are listed, the rest are in the people file. Not ranked: a
source-wide or population-wide finding; a window with no activity at all (an absence); a day's count (a day ranks
only by when its activity was, outside every baseline day's hours; a day's completed staging chains are the
exception, ranked on their own past the threshold); a category the person already used; a lasting
change dated before the window, with its drift.

## Defaults

One person: a window of person window days against person baseline days before it, unit day. The population screen:
screen window days against screen baseline days. Every result names what it compared.

## A skill's scoring profile

A skill's `## Scoring` section (when a `compare_activity` call names the skill) may choose the feature groups scored
(volume, rhythm, breadth, novelty, peers, periods, location, access, targets), each group's weight in ranking, the
threshold (at least the least skill threshold), the window and baseline, extra daily features (a field's value,
scored as volume), working hours (`- working hours: Mon-Fri 08:00-18:00`, a line for each set of days: the daily
feature `outside_working_hours`, the person's events outside them in the call's zone, counted to the minute (a time
not on the hour, e.g. 08:30, adds one aggregate a source for the hours it falls in; so does any time in a zone
whose offset isn't a whole number of hours, e.g. Australia/Adelaide, one for each side of a change by part of
an hour, e.g. Australia/Lord_Howe's daylight saving), scored as rhythm against their own baseline with the least events change; with one person and in
the screen), exceptions (days not scored, for this feature as for every other), the rank rule (the top n different features, or any over a score) and a screen's peer
field. The method and the guards stay the code's: a guard's own features (coverage, excluded patterns, shared and
orphan accounts) are always scored, at no more than the default threshold, and source-wide and population-wide
change are judged at the default threshold. Every result, its JSON (`scoring`), each finding's workings and `explain`
name the profile, its threshold and how it differs from the default.

A screen under a skill whose `## Event chains` has chain lines also scores each chain (`chain:<steps> within
<window>`, as volume): a person's completed chains a day, the steps one after another within the window, counted on
the day of the first event. Only the people whose day counts by event type allow a chain have their steps' events
read in order (an Elastic Index only); a person not wholly read has no chain feature, said in the notes.

## Timeline silences and completeness

- **Silence**: a source's usual gap on a host is the median gap of its events there (with at least silence fewest
  events for a cadence); silent past silence usual gaps of them (and at least the idle cap), less the host's idle
  periods, while other sources show the person active there (at least silence fewest events elsewhere). One count of
  the source's events from other hosts tells it apart: still reporting elsewhere is a targeted silence (a finding);
  silent everywhere, an outage (a data-quality note).
- **Incomplete**: a timeline is incomplete where at least incomplete unclassified share of its events were
  classified by no route, a source's user field was found by a guess, or reading stopped at a cap or the time limit;
  its result leads with "Incomplete:" and findings made from it are at most medium confidence: a
  `skill-findings.csv` row whose evidence cites an event of an incomplete timeline's `events.csv`, or the timeline
  itself (`timeline:<folder>`) (its folder's `timeline.json` lists why) is capped at medium, its `why` naming what is missing, as `write_file`, `table` (`out`)
  and `run_skill` write it.
