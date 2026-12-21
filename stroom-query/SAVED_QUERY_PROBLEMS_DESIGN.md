# Saved Query Problems screen

2026-12-21

A screen for administrators that lists every saved query, expression, expression tree and time range that the
checker of StroomQL finds a problem in, across dashboards, queries, analytic rules, views, processor filters, data
retention and receipt rules, and fixes those that can be fixed with certainty. It follows stage 9 of the types and
comparisons work (#4047, `stroom-query-language/docs/types-and-comparisons.md`), whose checker today reports only to
the log at start-up and to the `stroomql` command, which no document's owner sees.

It is stage 10 of #4047, as what the upgrade leaves broken has to be seen to be put right: 10a the server, 10b the
screen.


## Decisions

| # | Decision | Decided |
|---|---|---|
| D1 | An item on the Administration menu, **Saved Query Problems**, shown only to users with the Administrator permission. | 2026-12-21 |
| D2 | The checker runs as a **background task**, started by Refresh, with its progress shown and stoppable from Server Tasks. The screen shows the last results and when they were found. | 2026-12-21 |
| D3 | **Fix** is in the first version, for the selected rows and for all: it makes the same fixes as the upgrade, only those that are certain, and logs each. | 2026-12-21 |
| D4 | A warning bar for owners, inside a dashboard's or query's editor, is a **later, separate issue**. | 2026-12-21 |
| D5 | The last result is kept in **a table in the database**, one row replaced by each check, so it is the same from every node and survives a restart. | 2026-12-21 |
| D6 | **An import checks the imported documents**: after an import, their parts are checked and the result's rows for them replaced, so content brought in after the upgrade shows without a full Refresh. | 2026-12-21 |
| D7 | **No schedule at first**: the check runs on Refresh only. A job in Jobs, disabled by default, can be added if administrators ask for it. | 2026-12-21 |
| D8 | **A fix is audited**: an update event for each document fixed, as an edit in its editor would make, as well as the log. | 2026-12-21 |
| D9 | **Every row is shown, in a paged grid.** If a large system's result is too big to keep as one piece of JSON, it is split into rows of a table, decided when D5 is built. | 2026-12-21 |
| D10 | **Part of #4047**, as stage 10, not a later issue. | 2026-12-21 |


## What it shows

The checker's dry run (`StroomQLChecker.fix(false)`) gives two lists, and the screen shows both as rows of one list.

| Kind | What it is | Can be fixed here |
|---|---|---|
| **Can be fixed** | A fix the upgrade would make, as the part is still in its old form: one saved or imported since the upgrade ran, or one the upgrade couldn't read or save at the time. Shows what it is and what it would become. | Yes |
| **Error** | A part that doesn't read under the rules of this version, so fails when it is used. | No, its author changes it |
| **Warning** | A part that reads, but may mean something other than what its author meant, such as an old term left untyped. | No, its author changes it |

Each row has:

| Column | Example |
|---|---|
| Kind | Can be fixed, Error or Warning, with its icon |
| Type | Dashboard |
| Document | `Login failures`, with its folder below it |
| Part | `component 'Query', expression` (the checker's `part`) |
| Problem | the checker's message; for a fix, `'2024-01-01' becomes 2024-01-01T00:00:00Z` (its `was` and `now`) |

A finding of a whole provider (one whose documents couldn't all be read) is a row with no document, of kind Error.

The rows are sorted by kind (Can be fixed, then Error, then Warning), then by type and document, as the checker sorts
its findings. A quick filter above the list filters on every column, with a prefix for each (`type:`, `kind:`), as Stroom's other
quick filters have, so `kind:error type:dashboard` narrows it.


## The screen

A content tab, opened from **Administration > Saved Query Problems**, like Properties and the volume screens
(`ToolsContentPlugin`), with its own `TAB_TYPE`.

```
┌ Saved Query Problems ───────────────────────────────────────────────────────────────┐
│ [⟳ Refresh] [✔ Fix] [✔ Fix All] [↗ Open]                    [ quick filter        ] │
│ Last checked 21 Dec 2026 14:05 by admin, in 2m 3s: 12 can be fixed, 3 errors, 27     │
│ warnings                                                                             │
├────────────┬───────────┬──────────────────┬───────────────────────┬──────────────────┤
│ Kind       │ Type      │ Document         │ Part                  │ Problem          │
├────────────┼───────────┼──────────────────┼───────────────────────┼──────────────────┤
│ ✔ Can be   │ Dashboard │ Login failures   │ component 'Query',    │ '2024-01-01' is  │
│   fixed    │           │ /Security/Logins │ expression            │ now 2024-01-01…  │
│ ✖ Error    │ Query     │ Hourly counts    │                       │ '1M' is a period │
│            │           │ /Reports         │                       │ of months, so …  │
│ ⚠ Warning  │ Dashboard │ Proxy traffic    │ component 'Table',    │ The term of      │
│            │           │ /Ops             │ selection filter      │ 'Size' is …      │
└────────────┴───────────┴──────────────────┴───────────────────────┴──────────────────┘
```

* **Refresh** starts the check. While it runs, the status line says what it is doing ("Checking dashboards: 340 of
  1,200 parts"), Refresh is disabled, the rows of the last run stay shown, and the list is replaced when it ends.
  A check started by another administrator, or on another node, is shown the same way.
* **Fix** makes the fixes of the selected rows of kind Can be fixed, after a confirmation that names how many parts
  in how many documents will be changed and saved. It is enabled when at least one such row is selected.
* **Fix All** does the same for every row of kind Can be fixed, after the same confirmation.
* **Open** opens the selected row's document in its editor, and is enabled when exactly one row is selected; a
  double-click on a row does the same. The editor opens at the document, not at the part; the row's Part says where to look.
* Before any check has run, the list says "Not checked yet. Refresh to check every saved query." in place of
  "No items".

After a fix, the rows of the fixed documents are replaced by what the fix found, so a fixed part disappears and a
part that couldn't be saved, as someone else changed the document, shows as an Error saying so (the checker's
`UNSAVED`).


## How it works

### Server

* **`SavedQueryProblemsResource`** (`stroom-core-shared`, implemented in `stroom-query-impl` by
  `SavedQueryProblemsResourceImpl`), with: `get()`, the last result (`SavedQueryProblems`, whose rows are
  `SavedQueryProblem`s) and what is running, if anything; `refresh()`, which starts a check if nothing is running;
  and `fix(docRefs)` and `fixAll()`, which start making the fixes. Each returns at once, and refuses anyone but an
  administrator.
* **`SavedQueryProblemsService`** does the work. A check is `StroomQLChecker.fix(false, ...)` (a dry run, which
  saves nothing), run as a server task, "Check saved queries", so it is listed in Server Tasks and can be stopped
  there; the checker reads as the processing user. It holds the cluster lock `stroomql-fix`, the start-up fix's, so
  that no two checks or fixes run at once on any node; if another holds it, nothing runs and the screen says so. The
  checker tells it what it is reading, once for each document, and the service writes that for other nodes to show
  at most every two seconds. What is running is taken to have ended with its node when it hasn't been written for a
  minute.
* **The result** is kept in one row of the table `saved_query_check` (D5; migration `V08_00_00_021` in the
  document store's database, `SavedQueryCheckStore`), as JSON: its rows, when it ended, who started it, how long it
  took, whether every part was read, and why the last check or fix failed, if it did. What is running is in columns
  of its own, so writing it doesn't rewrite the result. A check that fails or is stopped keeps the last result and
  says why.
* **A fix** runs `StroomQLChecker.fix(true, docs, progress)` with a filter of the documents to fix (a
  `Predicate<DocRef>`; the rewriter gives back any other document's parts as they are, so only those are saved).
  Fix All has no filter, and replaces every row, as a check does. Each fix is logged as the start-up fixes are, the
  result's rows for those documents are replaced by what is found in them after the fix, and an update event is
  logged for each document fixed, as the administrator who asked (D8).
* **An import** checks the documents it brought in and replaces the result's rows for them (D6), once a whole
  check has been kept (before that, its rows alone would look like a check of everything). The serializer tells
  each `ImportListener` (in `stroom-importexport-api`) what it read, after an import that wrote documents. The check
  is a dry run, so it doesn't take the lock: taking it would hold up the fixes made at start-up, as content packs
  are imported before them. It isn't shown as running.

The checker already reads every document as the processing user, so an administrator sees every document's problems
whatever its permissions; the screen shows the name and folder of each.

### Client

As `UI-GUIDE.md` says: a component, `SavedQueryProblems` (toolbar, status line, quick filter and a `DataGrid`), and
a content tab controller, `SavedQueryProblemsTabController`, which makes the REST calls, polls `get()` every
two seconds while a check or fix is running and stops when it has ended or the tab is closed, shows the confirmation
dialogs, and opens a document with the usual open-document event. A `SavedQueryProblemsPlugin`, a
`ToolsContentPlugin`, adds the menu item under `AppPermission.ADMINISTRATOR`.

The grid has a key provider (document, part and kind), so the selection follows rows through a refresh; Fix selects
as Delete does (the row now at the first fixed row's place).

Stories: never checked, with results, running (progress shown, Refresh disabled), a failed check, Fix's confirmation
OK and Cancel, Fix All, a fix that couldn't save, and Open; run with the leak check.
