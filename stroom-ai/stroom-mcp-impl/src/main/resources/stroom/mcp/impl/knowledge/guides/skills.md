# Skills: saved procedures

A skill is how to do one kind of work (a hunt, a timeline, an investigation), saved so the agent, or an analyst,
does it again with new parameters. AGENTS docs hold rules, guides facts, skills procedures.

## Where skills are

Markdown in Documentation docs named `SKILLS` (one a folder), holding several skills, a `#` heading each. Only the
name makes a skills doc: a doc of another name is never read for skills, whatever its front matter says. Every skill the reader can view is listed to the agent (name, folder,
description), those in the folders of the question's context first; `find_skills` searches them and reads one whole.
Two of one name are told apart by folder.

## Front matter

YAML between `---` lines at the top: `stroom: skills` and `history`, its change history. Each
entry has `version`, `date`, `author`, `how` (`agent`: by `propose_skill`; `user`: by hand), `skill`, `change` and
`body` (a short hash of the text below the front matter as the change left it, so an edit by hand since shows).
`propose_skill` writes it; it is never written by hand. It shows as YAML text in Stroom.

## A skill, by convention

~~~markdown
# User activity timeline

Builds a timeline of one user's activity over a period, in time order, on each host.

## When to use
- "build a timeline of jsmith's activity over the past 7 days"
- "what was this user doing last week?"

## Parameters
- user (required): the user's account name.
- days (default 7): how many days back from now.

## Steps
1. Find the user's events in time order:
   ```json
   {"tool": "run_stroomql", "arguments": {"query": "from \"Endpoint\" where UserId = '{user}' and EventTime > now() - {days}d select EventTime, Host, Action sort by EventTime"}}
   ```

## Output
A table in the chat, in time order.
~~~

- The `#` heading is the name; the first paragraph under it the description (what the agent is shown to choose it).
- `## When to use`: how people ask for it, in their words; the agent matches questions against it.
- `## Parameters`: a list, each a name, `(required)` or `(default <value>)`, and what it is.
- `## Steps`: numbered, plain language; `{name}` where a parameter goes; where a tool is used, an example call in
  fenced JSON, `{"tool": "<name>", "arguments": {...}}`, its arguments as the tool takes them (a parameter used as
  a value is quoted: `"{days}"`).
- `## Output`: a table, a summary, or a chart. The chat draws only timelines (`gantt`); any other chart is a
  dashboard's.
- Findings: a skill's indicators go in a `skill-findings.csv`, a row an indicator, with exactly the columns
  `indicator`, `person`, `time`, `end`, `source`, `evidence` (`StreamId:EventId`, `;`-separated, at most 50; never
  empty: a finding of an absence cites its timeline, `timeline:/outputs/timelines/<entity>`), `why` (one line),
  `confidence` (high, medium, low) and `skill`: indicators for an analyst to weigh, never a verdict or score.
  `write_file`, `table` (`out`) and `run_skill` refuse one that doesn't keep to it; check_skill flags a findings step
  whose input loses the events' StreamId and EventId (e.g. a group by without an aggregate of them);
  `propose_annotation` adds one to a case.
- The steps are guidance the agent follows, not replayed exactly; the user's request comes first.
- `[[...]]` in a template is a placeholder for what a site supplies (an index, its role conditions), to fill.
- A timeline skill's `## Event chains`: what its sources' events mean beyond the schema, a line each:
  `- <index>: pair <start type> -> <end type> by <key path>` or
  `- <index>: <type> is active|idle|focus|open|close|action|ignore` (focus: a window or application coming to the
  front, which starts a focus session), or `is period_start <kind>` / `is period_end <kind>` (a state such as
  remote_session or on_site, paired by its kind's key; no activity).
  activity_timeline (with `skill`) applies them first and offers to add what it learns; check_skill checks them
  against the index's recent events. A chain line, `- <index>: chain <type> -> <type> [-> ...] within <window>`
  (2 to 5 steps, at most 24h), is a staging chain: a population screen (`compare_activity` with `skill`) counts
  each person's completed chains a day as a feature of its own; the timeline doesn't read it. A step written
  `<index>:<type>` is of that index, so a chain may span indexes (`- any: chain Endpoint:File/Read ->
  Proxy:Upload within 1h`; every step so on an `any` line), each person's events merged by person id, else by the
  person a linked account is of.
- A timeline skill's `## Fields to keep`: `- <index>: <field>, <field>` (or `- *:` for every source), at most 10 a
  source, read with each event as columns of `events.csv`, so a measure per span or activity is a `table` step
  (`group_by span`, `sum bytes_out`); check_skill checks the index has them. A key span is bounded by a
  session-like key found in the data (a destination field among them), so `group_by span` measures each stretch
  between changes of that key's value; a measure per activity groups by `activity` or `periods` instead.
- A skill's `## Accounts`: the AGENTS doc's lines (`- domain <domain>: <label> <shape>`, `- any domain:`,
  `- never:`, `- not linked:`, `- linked: <account> to <account>`), applied with the docs' by activity_timeline and
  compare_activity to tell a person's other accounts; check_skill checks each line can be read. Its
  `- identity:` line (an identity source, as the AGENTS doc's is written) overrides the doc's for the skill's runs;
  check_skill resolves its index and checks its fields.
- A skill's `## Characterise`: how a site's fields are used when activity_timeline (with `skill`) characterises,
  applied to what the model is given and to the text signature that asks alike items once, never to the tables or
  evidence: `- use: <field>, <field>` (the only fields given; a value from no field, e.g. the Events XML's, isn't
  either), `- ignore: <field>, <field>` (never given; over use), `- transform <field>: <operation>; <operation>`
  (in order: `query names only` keeps a `?k=v&...` query's names and drops its values, `mask tokens [<n>]` makes
  runs of at least n (default 24) letters, digits, `+`, `_` or `-` holding a letter and a digit `<token>`,
  `cut middle <n>`, `lowercase`, `replace /<regex>/ with <text>`; also applied to the event and span labels, use
  and ignore aside, an Events XML Action by `EventDetail/<element>/Action` or `EventDetail/*/Action`) and
  `- by event type <type>: <role> <field>, ...` (a type's TypeId, element/Action or kind; roles application, title,
  object, text: read from that field, fetched with the events; action: the verb the type's event labels lead
  with). Each kind of line overrides
  the AGENTS doc's (a transform a field, a by event type line a type), but ignores are joined: a field an AGENTS doc
  ignores stays ignored; without any, characterising is as without the section. The result names the lines that
  shaped it and any field no source has or reads; check_skill checks the lines and the fields of the indexes its
  timeline steps name.

## The tools

- `find_skills`: search by words, or read one by name (checked first); with `arguments`, its parameters bound and
  any required one missing asked in a form. In Stroom's own chat, `/skills [words]` lists them (all, or those
  matching the words), typing `/skill:` lists every skill to pick from, and `/skill:<name> name=value` runs one by
  name this way.
- `check_skill`: problems (no description or steps, a parameter used but not listed or listed and unused, a tool
  that doesn't exist or the policies deny, an example call off the tool's parameters, a missing index or field, a
  hand edit) and suggestions (a vague step, a value that should be a parameter, a chart the chat doesn't draw, a thin
  "When to use", a near-duplicate, often offered and never chosen, asked for by name and not offered), and how
  `run_skill` runs it (`runs: code`, `runs: model` naming the judgement steps, or not at all and why).
- `run_skill`: a skill for each person in a list or a table's column (e.g. a screen's `people-ranked.csv`). By
  code where every numbered step has an explicit call (each `{name}` `{person}` or one of its parameters): the
  calls made as written, at most 25 people. By the model where a step has no call (a judgement step): the calls by
  code, then the model applies those steps to each person's results alone, at most 10. Only calls that read are
  made, each under the user's tool policies and consent rules and audited; a step that would change something
  (e.g. `write_file`) is refused, so findings are written with `table` `out`. The cost is asked first. Each
  person's findings go in a folder of their own under `/outputs/skill-runs/`; once all have run, one
  `skill-findings.csv` gathers them, with `summary.csv` a row a person. A stopped run gathers nothing.
- `propose_skill`: `draft` (from the chat's calls or a description; what only the author knows asked in a form),
  `template` (the built-in starting points: a user activity timeline, X then Y by the same entity, who of a group
  did X), `trial` (the draft run once on given values: follow the steps it gives back), `propose` (a diff through
  "Review and apply": into the doc's editor unsaved, or a new `SKILLS` doc created), `remove`, `undo` (the reverse of
  a change applied in the chat), `record`.
