# Saved Query Problems screen

2026-12-21

A screen for administrators that lists every saved query, expression, expression tree and time range that the
checker of StroomQL finds a problem in, across dashboards, queries, analytic rules, reports, views, processor
filters, data retention and receipt rules, and makes the rewrites that the upgrade makes. What it reads in each
includes the saved values of parameters (defaults and saved inputs), time ranges, the values saved in a column's
filter box, its ticks and its conditional formatting, and the pattern and zone of a column's format. It follows
stage 9 of the types and comparisons work (#4047, `stroom-query-language/docs/types-and-comparisons.md`), whose
checker today reports only to the log at start-up and to the `stroomql` command, which no document's owner sees.

It is stage 10 of #4047, as what the upgrade leaves broken has to be seen to be put right: 10a the server, 10b the
screen.


## Decisions

| # | Decision | Decided |
|---|---|---|
| D1 | An item on the Administration menu, **Saved Query Problems**, shown only to users with the Administrator permission. | 2026-12-21 |
| D2 | The checker runs as a **background task**, started by Check, with its progress shown and stoppable from Server Tasks. The screen shows the last results and when they were found. | 2026-12-21 |
| D3 | **Fix** is in the first version, for the selected rows and for all: it makes the same fixes as the upgrade, only those that are certain, and logs each. Changed by D11. | 2026-12-21 |
| D4 | A warning bar for owners, inside a dashboard's or query's editor, is a **later, separate issue**. | 2026-12-21 |
| D5 | The last result is kept in **a table in the database**, one row replaced by each check, so it is the same from every node and survives a restart. | 2026-12-21 |
| D6 | **An import checks the imported documents**: after an import, their parts are checked and the result's rows for them replaced, so content brought in after the upgrade shows without a full check. | 2026-12-21 |
| D7 | **No schedule at first**: the check runs on Check only. A job in Jobs, disabled by default, can be added if administrators ask for it. | 2026-12-21 |
| D8 | **A fix is audited**: an update event for each document fixed, as an edit in its editor would make, as well as the log. | 2026-12-21 |
| D9 | **Every row is shown, in a paged grid.** If a large system's result is too big to keep as one piece of JSON, it is split into rows of a table, decided when D5 is built. | 2026-12-21 |
| D10 | **Part of #4047**, as stage 10, not a later issue. | 2026-12-21 |
| D11 | **Fix makes every rewrite**, not only one that is certain, changing D3: a rewrite that warns is still made, so that the query runs. | 2026-12-30 |
| D12 | **A rewrite that warns is recorded with what it replaced**, and stays listed, after the fix and after any later check, until a person dismisses it. | 2026-12-30 |
| D13 | **A warning that can be known only from the old form is worked out at upgrade and stored**, and the upgrade at start-up writes its rows to the result. | 2026-12-30 |
| D14 | **Every document carries the version of the language** that it is written in. One with no version, or one imported from an old Stroom, is old. Fix runs once for each document, and never on one that carries the new version. | 2026-12-30 |
| D15 | **Nothing is left without an outcome**: a saved use that no rule of the upgrade covers is listed, as an error if it won't pass the check and otherwise as a warning. An accepted difference is not a row. A user's preference has no row: it is mapped at upgrade, and the change is logged. | 2026-12-30 |

D11 to D15 follow the upgrade rules of the time types, in `stroom-query-language/docs/types-and-comparisons.md`,
and are not built yet: see Outcomes, and Warnings and versions, below.


## What it shows

The checker's dry run (`StroomQLChecker.fix(false)`) gives two lists, and the screen shows both as rows of one list.

| Kind | What it is | Can be fixed here |
|---|---|---|
| **Can be fixed** | A rewrite the upgrade would make, as the part's document is still in the old language: one imported from an old Stroom since the upgrade ran, or one the upgrade couldn't read or save at the time. Shows what it is and what it would become, and the warning that the rewrite carries, if it has one. | Yes |
| **Error** | A part that doesn't pass the check of this version, so fails when it is used, or one whose error the check of the new text can't find again, so is kept: an old pattern that isn't constant, which fails on every row. | No, its author changes it. An administrator can dismiss an error that is kept, and not one that the check finds in the text as it stands |
| **Warning** | A part that runs, where either it was rewritten and its result may differ, or it may mean something other than what its author meant, as the old use was probably a mistake. | No, its author changes it, or an administrator dismisses it, whether it is kept or found by the check in the text as it stands |

Each row has:

| Column | Example |
|---|---|
| Kind | Can be fixed, Error or Warning |
| Type | Dashboard |
| Document | `Login failures` (its name; Open goes to it) |
| Part | `Pane 'Query', expression` (the checker's `part`). A pane is named by its name, or by its ID where it has none |
| Owner | the document's owner |
| Severity | a warning's severity, which the compiler gives it and the finding keeps |
| Problem | the checker's message; for a fix, `day() - 1w becomes startOfDay('UTC') - 1w` (its `was` and `now`); for a rewrite that warned, both |

A finding of a whole provider (one whose documents couldn't all be read) is a row with no document, of kind Error.

The rows are sorted by kind (Can be fixed, then Error, then Warning), then by type and document, as the checker sorts
its findings. The filter above the list is a standard quick filter, as every other of Stroom's is, with quotes,
negation, regular expressions and wildcards. Its fields are `kind`, `type`, `document`, `part`, `problem`, `owner`
and `severity`, as each is a column of the list, so `kind:error type:dashboard` narrows it.


## The screen

A content tab, opened from **Administration > Saved Query Problems**, like Properties and the volume screens
(`ToolsContentPlugin`), with its own `TAB_TYPE`.

```
┌ Saved Query Problems ──────────────────────────────────────────────────────────────────────────────────────┐
│ [ Filter, e.g. kind:error type:dashboard owner:asmith                                                    ] │
│ Last checked 21 Dec 2026 14:05 by admin, in 2m 3s: 12 can be fixed, 3 errors and 27 warnings               │
│ [▶ Check] [✔ Fix] [✔ Fix All] [✖ Dismiss] [↗ Open] [⇩ Download]                         ‹ 1-42 of 42 › [⟳] │
├────────────┬───────────┬──────────────────┬────────────────────────┬──────────────────┬─────────┬──────────┤
│ Kind       │ Type      │ Document         │ Part                   │ Problem          │ Owner   │ Severity │
├────────────┼───────────┼──────────────────┼────────────────────────┼──────────────────┼─────────┼──────────┤
│ Can be     │ Dashboard │ Login failures   │ Pane 'Query',          │ day() - 1w       │ jbloggs │          │
│ fixed      │           │                  │ expression             │ becomes start…   │         │          │
│ Error      │ Query     │ Hourly counts    │                        │ '1M' isn't a     │ asmith  │          │
│            │           │                  │                        │ duration: P1M …  │         │          │
│ Warning    │ Query     │ Logon to export  │                        │ within 1M became │ asmith  │ Meaning  │
│            │           │                  │                        │ within P1M, …    │         │          │
├────────────┴───────────┴──────────────────┴────────────────────────┴──────────────────┴─────────┴──────────┤
│ Rewrites made                                                                                    [✖ Clear] │
├──────────────────┬───────────┬──────────────────┬────────────────────────┬─────────────────────────────────┤
│ When, by         │ Type      │ Document         │ Part                   │ Was, and now                    │
├──────────────────┼───────────┼──────────────────┼────────────────────────┼─────────────────────────────────┤
│ 21 Dec 14:05,    │ Dashboard │ Login failures   │ Pane 'Query',          │ day() - 1w                      │
│ start-up         │           │                  │ expression             │ startOfDay('UTC') - 1w          │
└──────────────────┴───────────┴──────────────────┴────────────────────────┴─────────────────────────────────┘
```

* **Check** (titled "Check Every Saved Query") starts the check. While it runs, the status line says what it is
  doing ("Checking: Reading Dashboard 'Logins', 340 parts read so far (started by admin at …)"), Check, Fix and
  Fix All are disabled, the rows of the last run stay shown, and the list is replaced when it ends. A check started
  by another administrator, or on another node, is shown the same way. It is a button of its own, not the pager's
  refresh, which fetches what is shown again.
* **Fix** (titled "Fix Selected") makes every fix of the documents of the selected rows of kind Can be fixed, as a
  document's fixes are made together, after a confirmation that names how many parts in how many documents will be
  changed and saved: every row that can be fixed in those documents, selected or not. It is enabled when at least one such
  row is selected and nothing is running.
* **Fix All** does the same for every row of kind Can be fixed, after the same confirmation. It also gives the new
  version of the language to every old document that it reads and can save, one with nothing to rewrite included
  (D14).
* **Dismiss** (titled "Dismiss Selected"; D12, not built yet) dismisses the selected warnings, whether kept or
  found by the check in the text as it stands, and the selected errors that are kept, after a confirmation that names
  how many. An error that the check finds in the text as it stands, and a row of kind Can be fixed, can't be
  dismissed. It is enabled when at least one row that can be dismissed is selected and nothing is running. See
  Warnings and versions, below.
* **Open** opens the selected row's document in its editor, and is enabled when exactly one row with a document is
  selected; a double-click on a row does the same. The editor opens at the document, not at the part; the row's
  Part says where to look.
* **Download** saves the list as it is filtered, every page of it, so that it can be shared out among the owners.
  It is enabled when the list has rows.
* **Rewrites made** is a list of its own, under the problems: each rewrite that has been made, at start-up, by the
  command, at an import or from the screen, with when and by what, the document, the part, the old text and the new,
  and the warning that it carries, if it has one. Its rows stay until an administrator clears them with **Clear**,
  after a confirmation, so that a rewrite can be put back by hand.
* The rows of enabled analytic rules, reports and processor filters are first, as those are what has stopped, or
  runs unattended with another meaning.
* Before any check has run, the list says "Not checked yet: Check looks at every saved query" in place of "No
  items", and "No problems found" when a check found none.
* Why the last check or fix failed, if it did, is shown under the status line, in the error colour.
* The Document column shows the document's name only, not its folder: the folder would need a look-up of each
  document's path in the explorer, for little gain, as Open goes to the document.

After a fix, the rows of the fixed documents are replaced by what the fix found, so a part whose rewrite was silent
disappears, a part whose rewrite warns stays listed as a Warning that says what it replaced (D12), and a part that
couldn't be saved, as someone else changed the document, shows as an Error saying so (the checker's `UNSAVED`).


## Outcomes

The upgrade rules of `stroom-query-language/docs/types-and-comparisons.md` give every saved use one of three
outcomes, and the screen shows the first two.

| Outcome | When | On the screen |
|---|---|---|
| **Error** | The upgraded query won't pass the check, or its error is one that the check of the new text can't find again: an old pattern that isn't constant, which fails on every row. | An Error row, kept where the check can't find it again. Nothing is rewritten. |
| **Warning** | The query runs, and either its result may differ or the old use was probably a mistake. | A Warning row. A rewrite that warns is still made, so that the query runs (D11): `within 1M` in a join becomes `within P1M`, and is listed. |
| **Silent** | The rewrite gives the old result, or differs only in a way that the upgrade rules name as accepted. | No row. The rewrite is logged, as every fix is. |

* **Nothing is left without an outcome** (D15). A saved use that no rule of the upgrade covers is listed: as an
  Error if it won't pass the check, and otherwise as a Warning.
* **An accepted difference is not a row.** Each is recorded beside its rewrite in the upgrade rules, as a datetime
  shown with no format is, whose text changes while its instant doesn't.
* **A user's preference has no row**, as it belongs to no document that an administrator can open. A preference's
  zone and date pattern are mapped at upgrade by the rules for a column's format, and each change is logged with
  its old value and its new.
* **What is read.** Analytic rules of every kind and reports, which ran in UTC and keep UTC as their zone, so that
  fewer of their rewrites warn. A saved parameter value takes the rules of the term it lands in, and a term whose
  value arrives only at run time can be a warning with nothing rewritten. A saved time range is read as the `where`
  terms that it becomes. A value saved in a column's filter box or in a conditional-formatting rule is read as a
  `filter` term. A saved tick whose column's shown text changes is rewritten to the new text, and always listed as a
  Warning. A Date Time column format's old pattern is converted, and is an Error where the new patterns have no
  form for it.


## Warnings and versions

Decided 2026-12-30 (D12 to D14), and not built yet. Three things were missing: a rewrite that also warns, a warning
that outlives its fix, and a way to tell old content from new.

### The version of the language

* Every document that holds a query, an expression or any other part that the checker reads **carries the version
  of the language that it is written in**, as a field of the document that is saved, exported and imported with it.
* A document with no version is **old**. So is one imported from an old Stroom, as its export has none.
* A document made in this version carries the new version from the start. An old document is given it by the
  upgrade at start-up or by Fix, which stamp every old document that they read and can save, whether it had
  rewrites or none, and whether or not errors are left in it. An import whose dry run finds no rewrite is stamped
  when it is saved.
* **No stored document stays old after the upgrade**, except one that couldn't be saved (`UNSAVED`), which is
  listed. A document imported later from an old Stroom, with rewrites to make, is old until it is fixed, and its
  rewrites are rows of kind Can be fixed.
* **Fix runs once for each document, and never on one that carries the new version.** Some old forms are valid new
  forms with another meaning: `parseDate(x)`, `stDev(x)`, `formatDuration(d)` and `window … by 1d` each read in
  both languages. Typed afresh in a document of the new version, they are never rewritten, and are never rows of
  kind Can be fixed.
* The check goes by the version too: a part of an old document is checked as the upgrade would leave it, with its
  rewrites as rows of kind Can be fixed, and a part of a new one is checked as it stands.
* **An old document opened in its editor is upgraded first.** The editor upgrades the stored text as the upgrade at
  start-up would, before showing it, and records its kept rows; the save stamps the document. So text typed after
  opening is always read as new. If the upgrade has errors, the document opens with them shown, as any error is.

### Rows that are kept

* **A rewrite that warns is recorded with what it replaced** (its `was`, its `now` and the warning), when the
  rewrite is saved. Its row is of kind Warning and is **kept**: it stays in the result after the fix and after any
  later check, until a person dismisses it. A check can't find it again, as the rewritten text is good text of the
  new version.
* **A warning that can be known only from the old form is worked out at upgrade and stored** in the same way, with
  or without a rewrite: an old constant that was never read and now is, for example, is left as it is, and its
  meaning changes. So is an error that the check of the new text can't find again: an old pattern that isn't
  constant.
* **The upgrade at start-up writes its rows to the result**, merged in as an import's are, whether or not a whole
  check has been kept, so what it rewrote with a warning shows on the screen without a check, and not only in the
  log. Until a whole check has been kept, the status line says that a check has not yet run.
* **A check replaces every row but the kept ones.** A check of an import, and the rows found after a fix, replace a
  document's rows in the same way, adding the kept rows of what was just rewritten.
* **A whole check drops the kept rows of a document that no longer exists.**
* **A kept row is written in the same transaction as its document's save**, or before it, so a node that stops
  between the two loses nothing.
* **A kept row is merged in once.** The merge matches kept rows on document, part, old text and new text, so a
  document that is imported again and fixed again doesn't add the same row twice.
* **An administrator can dismiss a warning**, as where the author means what is written, and any row that is kept,
  a kept error included. An error that the check finds in the text as it stands, and a row of kind Can be fixed,
  can't be dismissed: the first goes when its author changes the part, at the next check, and the second when it is
  fixed.
* **A dismissal is kept with the document, the part and the part's text**, so it outlives a check, and a warning
  that the check finds comes back if the text changes.
* **A dismissed warning is left out of the list and of its counts.** One that the check finds can be shown again
  and put back.
* **A dismissal is logged** with the row's document and part, and its `was` and `now` where it has them.

### What changes in the code

* The result's rows gain whether each is kept, and for a rewrite its `was` and `now`; the merge of a check's rows
  into the result carries the kept rows over.
* `SavedQueryProblemsResource` gains `dismiss(rows)`, refused to anyone but an administrator, and run while nothing
  else is, as Fix is. The dismissals of warnings that the check finds are stored with their document, part and text,
  so that a check leaves them out, and can be listed and put back.
* The checker is given each document's version, rewrites only old documents, and sets the version when it saves.
* The start-up fixes write their rows to the result under the lock that they already hold, whether or not a whole
  check has been kept; the status line says when one hasn't.
* An editor upgrades an old document as it opens it, and records its kept rows.
* Stories for Dismiss: its confirmation OK and Cancel, a kept row that is still shown after Check, and a dismissed
  warning that stays out after Check and is shown again and put back.


## How it works

### Server

* **`SavedQueryProblemsResource`** (`stroom-core-shared`, implemented in `stroom-query-impl` by
  `SavedQueryProblemsResourceImpl`), with: `get()`, the last result (`SavedQueryProblems`, whose rows are
  `SavedQueryProblem`s) and what is running, if anything; `refresh()`, which starts a check if nothing is running;
  and `fix(docRefs)` and `fixAll()`, which start making the fixes. Each returns at once, and refuses anyone but an
  administrator.
* **`SavedQueryProblemsService`** does the work. A check is `StroomQLChecker.fix(false, ...)` (a dry run, which
  saves nothing), run as a server task, "Check saved queries", so it is listed in Server Tasks and can be stopped
  there; the checker reads as the processing user. Starting one notes it as running in one conditional `UPDATE`,
  which succeeds only if nothing is noted or what is noted is stale, so of two started at once, on any nodes, one
  runs and the other is refused; a task updates and clears only its own note (by its start time). It also holds the
  cluster lock `stroomql-fix`, the start-up fix's, so that it never runs with the fixes made at start-up; if those
  hold it, nothing runs and the screen says so. A node starting while a check holds the lock waits for it only while
  the fixes of its version are still due, and makes them once it has the lock if they still are. The checker tells it what it is reading, once for each document, chosen
  or not, so that a fix of a few documents can still be stopped and still shows it is running while it reads the
  rest; the service writes that for other nodes to show at most every two seconds. What is running is taken to have
  ended with its node when it hasn't been written for a minute.
* **The result** is kept in one row of the table `saved_query_check` (D5; migration `V08_00_00_021` in the
  document store's database, `SavedQueryCheckStore`), as JSON: its rows, when it ended, who started it, how long it
  took, whether every part was read, and why the last check or fix failed, if it did. What is running is in columns
  of its own, so writing it doesn't rewrite the result. Every change of the result after work ends is made in one
  transaction holding its row (`SELECT ... FOR UPDATE`) and merged into the result as it is then, so a fix and the
  check of an import made meanwhile keep each other's rows. A check that fails or is stopped keeps the last result
  and says why. A fix that is stopped audits the documents it saved before the stop, drops their fixes from the
  rows, and adds their kept rows, as those documents carry the new version and no later check could find the rows
  again. It drops only the rows that it found for the documents it didn't save, which keep the rows they had.
* **A fix** runs `StroomQLChecker.fix(true, docs, progress)` with a filter of the documents to fix (a
  `Predicate<DocRef>`; the rewriter gives back any other document's parts as they are, so only those are saved).
  Fix All has no filter, and replaces every row, as a check does. Each fix is logged as the start-up fixes are, the
  result's rows for those documents are replaced by what is found in them after the fix, and an update event is
  logged for each document fixed, as the administrator who asked (D8).
* **An import** checks the documents it brought in and replaces the result's rows for them (D6), once a whole
  check has been kept (before that, its rows alone would look like a check of everything; the rows of the upgrade at
  start-up are written either way, see Rows that are kept). The serializer tells
  each `ImportListener` (in `stroom-importexport-api`) what it read, after an import that wrote documents. The check
  is a dry run, so it doesn't take the lock: taking it would hold up the fixes made at start-up, as content packs
  are imported before them. It isn't shown as running. Imports made while the check of an earlier one is queued or
  running are checked together, after it, by one task at a time, as each check reads every document.

The checker already reads every document as the processing user, so an administrator sees every document's problems
whatever its permissions; the screen shows the name of each.

### Client

As `UI-GUIDE.md` says: a component, `SavedQueryProblemsTab` (filter, status, error and progress lines, and a
`DataGrid` in a `PagerPanel` with the buttons), and a content tab controller, `SavedQueryProblemsTabController`,
which makes the REST calls, polls `get()` every two seconds while a check or fix is running and stops when it has
ended or the tab is closed, shows the confirmation dialogs, and opens a document with the usual open-document event.
A poll that fails is shown on the error line, not as an alert, and polling goes on while something is running. The
status and error lines are a polite live region, set only when their text changes; the status says what is being
done and who started it, and how far it has got is on a line of its own, outside the live region, so it isn't
announced every two seconds. A `SavedQueryProblemsPlugin`, a
`ToolsContentPlugin`, adds the menu item under `AppPermission.ADMINISTRATOR`.

The rows are held in the client (a `ListDataProvider`, paged by the grid); the pager's refresh and a change of page
fetch them again. What the filter keeps, the status line, the documents Fix sends and a row's key are worked out by
`SavedQueryProblemRows`, without a browser, so JUnit tests them. The grid's key provider (kind, document, part and
problem) lets the selection follow rows through each poll; once a fix that started has ended, the row now at the
first fixed row's place is selected, as after Delete. Which rows those are is noted only when the server says the
fix has started, so a refused or failed start selects nothing later.

Stories (`App/Main/SavedQueryProblemsScreen`): with results (Open and the filter), never checked (Check, then the
poll), running (progress shown, nothing can be started), Fix's confirmation OK (the next row selected) and Cancel,
Fix's count of every fix in a document, Fix All, a poll that fails while a fix runs, a start refused, no problems
found, and a failed check; run with the leak check. The screen has no read-only state, as only an administrator
can open it.
