# Stroom AI and its agent tools: design

This is the design record for Stroom AI (the _Ask Stroom AI_ chat) and the agent tools Stroom serves, in the chat
and to outside MCP clients at `/mcp`.
It is written for the people who maintain and extend Stroom AI, Claude included: how it is built, why it behaves as
it does, the decisions that shaped it, the invariants to keep, and where in the code each behaviour lives.
It is self-contained: nothing here is explained by reference to the separate MCP server the onboarding tools were
first written as, which can be retired.
It replaces the port-era design note ("Folding the Stroom MCP server into Stroom", October 2026).

Other documents, and what they hold:

| Document | Audience | Holds |
| --- | --- | --- |
| This document | Maintainers | Design, behaviour, invariants, decisions, status. |
| [README.md](README.md) | Maintainers | The entry point: modules and where things live, building, testing, configuration properties, roadmap. |
| [TOOLS.md](TOOLS.md) | Maintainers | The tool inventory: every tool, its arguments, how overlapping tools differ. |
| stroom-docs, `content/en/docs/user-guide/ai/` (branch `gh-146-ai-user-guide`) | Users and administrators | How to use the chat, the agent tools and `/mcp`. Pages are cited below by their path under that folder. |

This document states user-facing behaviour only where the design depends on it, and points to the stroom-docs page
for the user's view.
It doesn't repeat per-tool arguments; see TOOLS.md.

Keep it current: record each feature's decisions and status here as it is built.
Status words used throughout: **built** (in this branch), **in progress** (being built, uncommitted),
**planned** (agreed, not started), **parked** (deferred by the product owner, notes kept), **open** (awaiting a
decision or a re-test).
Class names are given without packages; the packages are in [Architecture](#architecture).


## Contents

* [Summary](#summary)
* [Workflows](#workflows)
* [End-to-end walkthrough](#end-to-end-walkthrough)
* [Further use cases](#further-use-cases)
* [Architecture](#architecture)
* [Security and consent](#security-and-consent)
* [Sessions, workspace, memory and context](#sessions-workspace-memory-and-context)
* [Builds and onboarding](#builds-and-onboarding)
* [Translation](#translation)
* [Indexing](#indexing)
* [Standing instructions (AGENTS docs)](#standing-instructions-agents-docs)
* [Processing, stepping and documentation](#processing-stepping-and-documentation)
* [Dashboards, charts and analytics](#dashboards-charts-and-analytics)
* [Validation and safety](#validation-and-safety)
* [Clients](#clients)
* [Extending Stroom AI](#extending-stroom-ai)
* [Testing](#testing)
* [Risks, open questions and delivery](#risks-open-questions-and-delivery)
* [Decision log](#decision-log)
* [Parked and open items](#parked-and-open-items)


## Summary

Stroom AI is a chat inside Stroom.
A model answers the user's questions by calling tools that run inside Stroom, as the user, under the user's
permissions.
The same tools are served at `<stroom>/mcp` to any MCP client (VS Code, Claude and others), so an outside model can
use them too.

There are about 100 tools.
They cover reading Stroom's documents, data and processing; searching; dashboards and charts; and building content
end to end: sampling, the text converter, the translation XSLT, pipelines, stepping, processing, indexing into
Elasticsearch or Lucene, CEF output, reference data, documentation, version history and promotion.
The building tools were first written as a separate MCP server.
They were ported into Stroom in October 2026 and have grown since; nothing in Stroom depends on that server.

Goals:

* Answer questions about Stroom's content, data and processing, from what the user can see, with links.
* Take a sample, or a feed that already holds data, to working content: a feed, a translation pipeline writing
  event-logging XML, and an indexing pipeline, built in a workspace and promoted only on the user's approval.
* Maintain content: new versions and working copies of production pipelines, fixes to reported issues, coverage of
  kinds of event a sample missed, and the pipelines that read changed Events.
* Help on Stroom's own screens: stepping, queries and dashboards, with changes applied unsaved for the user to keep.
* Explain processing and retention: why data isn't processed, what keeps or deletes it.

Non-goals:

* Managing users, permissions, nodes or volumes.
* Writing to Elasticsearch: index templates are drafted and checked, and the cluster administrator commits them.
* Deleting production content, or editing it in place. A promoted pipeline and the code it runs change only by a
  new version (2026-11-17); Documentation changes through a working copy that promotion writes back after a backup,
  asking the user first if production changed since the copy was taken.
* Reading node logs (2026-10-20). A failed task's reason stays in the operator's log system.
* Model-written JavaScript in visualisations (2026-10-24).

Principles (invariants to keep):

* **The user's own permissions.** Every tool runs as the user and checks the user's application and document
  permissions, and logs what it reads (`AiAuditLog`, with a View or Process event on the object). A tool policy can
  only narrow what a user may do, never widen it.
* **The user decides, in a form the model can't answer.** Confirmations and approvals are forms the user answers
  directly (`Consent`). The model is never given an id to approve a call with: a model holding one could approve its
  own call.
* **Nothing reaches production without the user.** Build tools write only inside a build's folder (`WriteGuard`).
  Promotion moves the build's documents into place after the user approves the layout. Code proposed on Stroom's
  own screens is applied unsaved.
* **The tools hold the rules; the model writes models, not code.** The model writes a mapping or a field plan; the
  generators write the XSLT; the checks are deterministic. A weak model can still build correct content.
* **The plan lives in the tools.** Every write tool's result carries `next`, the plan's next step, so a model that
  treats each request as one call is told it isn't finished.
* **Generic logic.** No special handling for one source system's format, even where a sample would benefit
  (2026-10-29). When a sample drafts poorly, improve what the agent can see, not its vocabulary.
* **Nothing hidden from the user.** A tool that can't do what was asked says so in its reply, with the reason and
  the way forward. The agent acts on the reply's wording, so wording is behaviour and is tested.
* **One bad item doesn't fail a whole answer.** A tool that reads many items reads each separately and names the
  one Stroom can't give, with Stroom's reason.


## Workflows

What the user has, and wants, decides the path before any tool is called.
There are no workflow prompts: the server instructions (`server-instructions.md`, "Which work") map a request to a
path, and the build plan (`BuildPlan`) leads each kind of build from its start (2026-10-27).
Workflow prompts were dropped because a user had to know which one to pick: seen in testing, a discovery index was
never offered, and a table to look values up in was onboarded as events.
When a request fits more than one path, the agent asks which.

```mermaid
flowchart LR
    U{"What the user has,<br/>and wants"}
    U -- "a sample of a new source" --> ON["start_onboarding<br/>(new source)"]
    U -- "a feed already holding data" --> EF["start_build feeds=[feed]<br/>survey_feed"]
    U -- "Events already, to index" --> IX["stage 2 only"]
    U -- "raw data to explore" --> DI["kind=discovery"]
    U -- "a table to look values up in" --> RD["kind=reference"]
    U -- "Events to ArcSight" --> CF["draft_cef_mapping"]
    U -- "a pipeline to fix or change" --> CP["copy_pipeline<br/>(new version or working copy)"]
    U -- "data not processed" --> EP["explain_processing<br/>(read only)"]
    U -- "what a feed or field holds" --> DF["describe_feed<br/>(read only)"]
    U -- "help on the open screen" --> TAB["attached tab:<br/>stepping, query, dashboard"]
    ON --> S1["Stage 1: translation"]
    EF --> S1
    S1 --> S2["Stage 2: indexing"]
    IX --> S2
    DI --> DP["Discovery pipeline"]
    RD --> RP["Reference pipeline"]
    CP --> S1
    S2 & DP & RP & CF --> PR["Document, promote<br/>on approval"]
    S1 --> PR
```

| Path | Starts from | Entry | Plan kind |
| --- | --- | --- | --- |
| Onboard a new source | Sample files or a pasted sample | `start_onboarding` | events, then index |
| Onboard an existing feed | A feed with Raw Events | `start_build feeds=[it]`, `survey_feed` | events with `covered`, then index |
| Index existing Events | An Events feed | `start_build`, stage 2 tools | index |
| Discovery index | Raw JSON, delimited text or XML | `start_build kind=discovery` | discovery |
| Reference data | A lookup table | `start_build` or `start_onboarding kind=reference` | reference |
| CEF output | Events | `draft_cef_mapping` | CEF |
| Next version or fix | A production pipeline | `start_build feeds=[...]`, `copy_pipeline` | events or index, on a copy |
| Coverage of a whole feed | A processed feed | `review_coverage` | on a working copy |
| Explain processing | A pipeline, feed, stream or the cluster | `explain_processing` | none (read only) |
| Questions about data | A feed, field or index | `describe_feed`, `describe_data_source`, `run_stroomql` | none |
| Help on a screen | An attached tab | the tab's guidance and `propose_*` tools | none |

The user's view of these paths: `pipeline-admin/onboarding.md` and `pipeline-admin/editing-pipelines.md`.

### Who uses it

| User | Typical work | Where |
| --- | --- | --- |
| Analyst | Questions about data; queries; dashboards; charts; analysing tables | Chat, attached Query or Dashboard tab |
| Pipeline administrator | Onboarding; fixing translations; reprocessing; documentation | Chat or an MCP client (VS Code) |
| Content developer | Stepping a translation; proposed XSLT changes | Chat on the Stepping screen |
| Operator | Why isn't this processed; what is running; volumes; retention | Chat (`explain_processing`, `processor_tasks`, `server_tasks`, `volumes`, `explain_retention`) |

### Chat-only workflows

These run on what the user has open, and apply changes unsaved (see
[Code the agent proposes](#code-the-agent-proposes-built)):

* **Stepping.** The Stepping screen's context (the selected element's input and output as shown, its unsaved code,
  the step errors, and where it is) goes to the agent with the attached tab. `propose_code_change` steps the record
  with the current code and then the proposed code in one stepping session (`CodeChangeStepper`), and refuses a
  proposal that adds errors the current code doesn't have, unless the user accepts them (2026-10-19).
* **Queries.** `propose_query` opens Stroom's New Query dialog with a suggested name; `propose_query_change` gives
  _Apply to query_. `run_stroomql` runs a query as the user and writes the results to a workspace table.
* **Dashboards and charts.** `propose_dashboard`, `propose_dashboard_change`, `propose_visualisation`,
  `propose_extraction_pipeline` (see [Dashboards, charts and analytics](#dashboards-charts-and-analytics)).
* **Tables.** `current_results` snapshots the attached tab's results; `table`, `jq` and `summarise_column` work them
  out in the workspace; a table too large for the context is summarised in batches (`TableSummariserImpl`).
  `table` takes loosely shaped arguments as meant (a list as JSON text, with a stray trailing comma; one object for
  a list; `"-col"` in `orderBy`), and quotes what it was given when it can't. Only failures of a query it could read
  count towards summarising a column instead after two (seen in chat 140: a list given as text in two parallel
  calls brought an unasked-for column summary). `current_results` given a table name that matches nothing uses a
  tab's only table, saying so; with several it still refuses, listing them (2026-11-03).
* **Documentation.** `propose_documentation_change` gives a diff card and _Review and apply_, applied as an unsaved
  edit in the document's Documentation tab.


## End-to-end walkthrough

A new source, from sample to promotion, tool by tool, with what each step checks.
The plan's steps (`BuildPlan`'s stage lists `STAGE_1`, `REFERENCE`, `STAGE_2`, `STAGE_3` and `FINISH`) are the headings; a write tool's `next` names the first one not done.

Stage 1 makes the Events stage 2 needs.
Stepping every sample record to completion is stage 1's correctness check.
Stage 2 acts on cooked Events and writes to an index, so its Error streams are triaged and can send the agent back
to fix and reprocess.

```mermaid
flowchart TD
    subgraph S1["Stage 1: events"]
        A["start_onboarding: build, plan"] --> F["feed: create_feed (form)"]
        F --> SM["samples: upload_sample<br/>(a command per file)"]
        SM --> P["start_onboarding stream_ids:<br/>profile"]
        P --> C["converter: build_data_splitter<br/>(dry run + Stroom's parser)"]
        C --> T["translation: draft_translation_mapping<br/>build_translation_xslt (checks, forms)"]
        T --> PL["pipeline: create_pipeline<br/>(template child, form)"]
        PL --> ST["stepped: step_sample<br/>every record"]
        ST -- "blocking" --> T
        ST --> PR["processed: create_processor_filter<br/>(approval) + wait_for_processing"]
        PR --> V["validated: check_events"]
        V --> D["documented: write_documentation"]
    end
    subgraph S2["Stage 2: indexing"]
        G["get_field_conventions (forms)"] --> IM["draft_index_mapping"]
        IM --> IX["index: create_index_doc (form)"]
        IX --> IP["indexing_pipeline:<br/>create_indexing_pipeline"]
        IP --> TS["step_sample on Events"]
        TS --> TT["index_template (Elasticsearch):<br/>propose_index_template, agreed"]
        TT --> RUN["create_processor_filter (approval,<br/>template committed)"]
        RUN --> W["wait_for_processing, triage"]
        W -- "blocking" --> IP
        W --> VI["indexed: verify_index"]
        VI --> ID["index_documented"]
    end
    D --> G
    ID --> PM["promoted: promote_build<br/>(review, approval)"]
```

1. **Start.** `start_onboarding` creates the build (a folder under the workspace folder) and returns the plan with
   its first step. Given `files=` (paths on the user's disk), it names the next calls: `create_feed`, then
   `upload_sample` with the same paths, then `start_onboarding` again with the stream ids, which profiles them.
   Pasted samples (`samples=`) are profiled at once. The tool also returns the standing instructions that apply.
2. **feed.** `create_feed` proposes the name and encoding in a confirmation form, the name editable. A name that
   differs only in case from an existing feed is refused (`BuildFeeds.refuseCaseTwin`, seen in testing).
3. **samples.** `upload_sample files=` returns one `curl` command per file, for the user to run in their terminal.
   The file goes to `POST /mcp/upload/<id>?file=<name>` (`McpUploadServlet`), signed in as the user, and from there
   to the feed; it never passes through the model. Pending commands are held in the database
   (`ai_sample_upload`), so any node takes the file. Text samples are refused once a feed has been given commands
   (seen in testing: a terminal command failed, and the agent uploaded two records of each file as text). Each file
   becomes its own stream.
4. **Profile.** `start_onboarding` with the stream ids profiles them together (`SampleProfiler`): the format (XML,
   XML fragments, JSON array, object or lines, delimited with or without a header, CEF, RFC 5424 or RFC 3164
   syslog, key=value, CRI, multi-line text, mixed lines), timestamp patterns (`TimePatterns`), and what differs
   between files. Records come before formats (`LineFormats`): lines that continue an entry (indented, a stack
   trace's frames, causes, elisions and exception line) are grouped with it first, so each format is judged on
   records, and its records' later lines are kept apart as `continuation`. A stream of two or more formats, each a
   tenth of its records or more (none reaching its own share), is `mixed lines`.
   The encoding is the feed's, not detected. It names the environment's own templates whose parser reads the format.
5. **converter.** For text formats, `build_data_splitter` writes the Data Splitter from a spec (delimited, regex,
   key=value, syslog with a parsed body, alternatives: a part per format of record, each record written with its
   `variant`), runs it on the sample (a dry run that follows Stroom's own splitting), and
   runs it through Stroom's own parser (`stroom_check`, `StroomSplitterRun`). A converter Stroom loses records with
   isn't saved. It sets `bufferSize` from the longest record, as the reader holds a record only up to half its
   buffer. JSON takes the JSONParser and no converter; XML fragments take the environment's own wrapper converter
   (`FragmentWrappers`).
6. **catalogue, then translation.** Once the sample is surveyed (`survey_feed`), `catalogue_event_types` catalogues
   the source's event types with the user ([Event type catalogue](#event-type-catalogue-built-2026-11-19)): the agent
   proposes each event type and how its records are recognised, the tool checks every proposal against every sampled
   record, and the user confirms them in short forms, a set at a time, then the catch-all for uncatalogued records.
   `draft_translation_mapping` first settles the event-logging version: the user chooses from the versions this
   Stroom holds, the newest recommended, in a form. It drafts a mapping from the sample and the source notes: a rule
   per event type and way it is recognised, in the catalogue's order, then the catch-all, each with its TypeId,
   action element and fields. It pre-fills `shared` entries where the
   stage's existing pipelines call a shared template (`SiblingSharedCalls`). The agent edits the mapping, and
   `build_translation_xslt` checks it against the sample and the schema before generating: fields no record has,
   time formats the values don't fit, required elements the sample leaves empty, XPath Stroom's Saxon can't run.
   It asks the user in forms about values that stand for none (`-`, `N/A`), domain-qualified user ids, and each rule
   whose events are kept as Unknown. It then generates the XSLT (`XsltGenerator`), compiles it as Stroom compiles it,
   and saves it with its mapping. The XSLT is never written by hand.
7. **pipeline.** `create_pipeline` makes the events pipeline as a child of a template (`find_pipeline_templates`,
   `describe_template`), supplying only the converter and the XSLT. It refuses an XSLT or converter from outside the
   build, and a template whose parser can't read the sample (`replace_parser` swaps the parser; overrides
   `reuse_existing_docs` and `accept_parser_mismatch`). The user confirms the template and names in a form.
8. **stepped.** `step_sample` steps every sample record through the whole inherited chain, and returns a verdict per
   record (clean, review or blocking) from the error triage. Draft code is tried with `draft_code` without saving.
   A clean step of the full count records a digest of the pipeline's code in the build record. The agent fixes
   errors its own content causes first; only what it can't resolve (an inherited element, reference data, the
   source data) goes to the user.
9. **processed.** `create_processor_filter` with the sample stream ids asks the user's approval in a form, then
   creates the filter enabled, up to `stroom.ai.builds.maxProcessingTasks` tasks at once (4 by default, a stream each).
   It refuses a pipeline with no clean step of its current code.
   `wait_for_processing` waits until no output is locked and no task is still open, triages the Error streams
   written beside the output, and fails the gate on blocking errors.
10. **validated.** `check_events` validates the Events against the schema this Stroom holds and the quality rules
    (a full UTC TimeCreated; System Name, Environment, Generator, Device and TypeId present; one action; no empty
    elements), and records the Events as validated. Events made before the pipeline's code last changed are refused,
    naming the reprocess; after a translation change the order is step, reprocess, check_events, then the
    documentation, and a failed check holds indexing until one passes (decided by the user, 2026-12-01).
11. **documented.** `write_documentation` writes a Documentation doc named after the pipeline, with a Field mapping
    section generated by stepping the sample (each Event marked by its rule), and asks the agent for each field's
    description (`needs_descriptions`).
12. **Stage 2 starts.** `get_field_conventions` returns `not_yet` until the build has Events (seen in testing: the
    backend was asked before the translation was written). Then it asks, in forms, the backend (Elasticsearch, or
    Lucene inside Stroom), then the naming: an example index template, an existing index to follow, or a bundled
    convention (ECS, Stroom flat). It never picks one itself.
13. **index.** `draft_index_mapping` drafts the field plan from the Events, named as the example names fields,
    and shows its fields (name, type, source path) as a `needs_showing` table, which Stroom AI's chat shows itself.
    `create_index_doc` confirms the backend, cluster (the one existing Elastic Index docs use, by default), index
    name, index doc name and time field (or the volume group, for Lucene) in one form. It never creates an Elastic
    Cluster doc, which holds credentials.
14. **indexing_pipeline.** `create_indexing_pipeline` makes the pipeline from an indexing template, with the XSLT
    generated from the plan (`IndexingXslt`). It refuses until the build has an events pipeline or is given existing
    Events streams.
15. **index_template (Elasticsearch).** `propose_index_template` steps the indexing pipeline to see the documents it
    writes, and builds the template from the user's example and its component templates. It returns `needs_review`
    with the template as a Dev Tools request, shown in the chat (in Stroom AI by the chat itself, as a JSON code block
    with its notes; the model's copy says it was shown); called again with
    `reviewed=<review_id>`, it asks the user to agree in a short form. The agreement is kept in the indexing
    pipeline's description, with the index, cluster and a digest of the indexing XSLT. A user's own correction goes
    through `check_index_template`. The cluster administrator commits the template; the user's `user_actions` carry
    the request for them to copy.
16. **Indexing the sample.** `create_processor_filter` refuses an Elasticsearch pipeline without an agreed template
    for its current index and code. The approval form asks the user to confirm the template is committed. Stroom
    reports each document Elasticsearch rejects in the Error stream, with its reason, so the pipeline keeps its
    template's batch size. An index the pipeline wrote to before is dropped first (`drop_first`).
17. **indexed.** `wait_for_processing`, then `verify_index`: a `<index>-VERIFY` dashboard, columns the user
    confirms, and test searches through Stroom (counts per stream, an exact match per key field, a time range), each
    check's first hit traced back to its record by stepping. A pass is recorded by the code's digest, with the
    streams searched: the step is done only while they are all the build's current Events, so an Events reprocess
    leads to indexing the new Events (a record without the streams, from before, still counts). Until the step is
    done, `propose_dashboard` is refused and names the plan's next step.
18. **index_documented.** `write_documentation` on the indexing pipeline.
19. **promoted.** `build_status` shows what the build still lacks. `promote_build` returns the layout for review
    (`needs_review`), then asks for approval in a form bound to that layout (first asking about any working copy
    whose production original changed since it was copied); it moves the documents, writes working copies back
    after a backup, and creates each promoted pipeline's processor filter disabled, for the user to review and
    enable.

The Elasticsearch hand-over:

```mermaid
sequenceDiagram
    actor User
    participant Agent
    participant Tools as Stroom's tools
    participant Stroom
    actor Admin as Cluster admin
    participant ES as Elasticsearch
    Agent->>User: An example index template (and its component templates)?
    User-->>Agent: pasted, or like_index names an Elastic Index doc
    Agent->>Tools: draft_index_mapping, create_index_doc, create_indexing_pipeline
    Tools-->>User: form: backend, cluster, index name
    Agent->>Tools: step_sample (Events through the indexing pipeline)
    Agent->>Tools: propose_index_template
    Tools->>Stroom: step the pipeline: the documents it writes
    Tools-->>Agent: needs_review, the Dev Tools request
    Agent->>User: the template, shown in the chat
    Agent->>Tools: propose_index_template reviewed=<review_id>
    Tools-->>User: form: use this template? (short summary)
    Tools->>Stroom: agreement kept in the pipeline's description
    Tools-->>User: the request, shown for the admin to copy
    Agent->>User: ask_user: Committed, check it / Not yet
    User->>Admin: commit it
    Admin->>ES: PUT _index_template
    Agent->>Tools: check_index_template reviewed=<review_id> (reads the cluster)
    Agent->>Tools: create_processor_filter
    Tools-->>User: form: process the sample? (template committed)
    Tools->>Stroom: filter, enabled
    Stroom->>ES: documents, through the indexing filter
    Agent->>Tools: wait_for_processing, verify_index
```

For Lucene, the template steps are skipped: fields are added to the Lucene index doc from the plan
(`FieldPlans.lucene`), and a build's own Lucene index has its shards deleted (on the user's approval) before it is
indexed again.


## Further use cases

All of these work in a build; production changes only at promotion, after the user approves.
The two that change existing content compare new output with current output record by record, so the only
differences are the intended ones.

### Onboard a feed that already holds data

The user names an existing Raw Events feed instead of giving a sample.
Not every kind of event shows up in every stream, so the agent surveys stream after stream until more streams add
nothing new.
No feed is created and nothing is uploaded: records are stepped and processed where they are.

```mermaid
flowchart TD
    A["start_build feeds=[feed]"] --> B["survey_feed: streams across the feed's life"]
    B --> C["Kinds of event (shapes), with locations"]
    C --> D["A rule per shape; step_records on the locations"]
    D -- "not worth translating" --> H["set_shape_handling (form): dropped with a reason"]
    D --> E{"covered?"}
    H --> E
    E -- "not yet" --> B
    E -- "yes" --> P["Process the surveyed streams;<br/>Events to the build's test feed"]
    P --> S2["Stage 2, document, promote"]
```

* `survey_feed` picks streams spread over the feed's life (the last, the first, the middle, then the quarters, so
  any prefix spans the whole range) and reads each part's head (250,000 characters, 1,000 records, each part its
  own budget), plus up to 8 windows of 250,000 characters further in for one-record-a-line formats. The feed's last
  streams and sample streams are read whole up to 2,000,000 characters a part (`ai.sampling.maxCharsPerStream`; seen
  in production: a sample read only to its 108th record of 1,000 hid most of its kinds of event). A stream of more
  parts than a call reads (20) has them chosen spread through it, its first and last among them, every one read to
  the same depth, and the coverage
  names the parts read (seen in user testing: an OpenWebUI audit stream of 787 parts surveyed through its first 20,
  "can't read further into it"). Records are grouped into shapes: field sets plus the values of fields that
  name the event; masked text for syslog; message fields unwrapped (`Shapes`).
* Each call reads 10 streams by default, up to 100. Fewer than 10 is confirmed in a form, and only when the feed
  holds more (seen in testing: an agent surveyed a live feed 3 streams at a time).
* The survey is kept as a Documentation doc, `<feed> - Survey`, with a `survey-state` block; a later survey carries
  on from it, skipping the streams read (`SurveyDoc`). Its example records are the feed's own data: who can read them
  is down to the folder's permissions.
* The plan steps the survey's locations with `step_records` when there are 60 or fewer, else `step_sample` over the
  surveyed streams. Its `covered` step keeps asking for `survey_feed` until a full batch after the first adds nothing
  new.
* Processing the surveyed streams writes their Events to a test feed in the build (`<FEED>-MCP-TEST`, set on the
  pipeline's StreamAppender by `OutputFeeds`), never into the production feed. Promotion takes the property off, then
  tidies the test feed up (its streams marked deleted, then the feed deleted) unless the user unticks it.

### Next version, working copy, or a fix

Triggered by new samples the current XSLT doesn't handle, a reported issue, or a requested change.

```mermaid
flowchart TD
    A["Locate the pipeline: read_document, describe_feed"] --> B["start_build feeds=[feed]"]
    B --> NV["A new version: copy_pipeline (names proposed: V1.2 to V1.3,<br/>index -v1 to -v2, checked free)<br/>or create_pipeline version_of="]
    NV --> D["Change: build_translation_xslt changes="]
    D --> E["summarise_fix fixed_pipeline_uuid=<copy><br/>pipeline_uuid=<original>"]
    E -- "other paths change" --> D
    E --> F["review_coverage changed_pipeline_uuid=<br/>(follow-on pipelines)"]
    F --> G["Document, promote<br/>(a sibling version folder: Events/V1.1)"]
```

* The plan offers both: `copy_pipeline source_uuid=<it>`, or a translation written anew with `create_pipeline
  version_of=` (a child of the previous version's template, with its converter, settings and, if the user keeps
  them with `keep_references=`, its reference data).
* **New version only (decided by the user, 2026-11-17).** A promoted pipeline and the code it runs (its XSLTs and
  text converters) are never changed in place: `copy_pipeline` always makes a new version, nothing is asked but the
  names, and `working_copy=true` is refused (a pipeline of a build is changed where it is). A source type group's
  promoted pipeline likewise: `build_translation_xslt` saves the group's change in a new version of its XSLT, without
  asking (the placement form for where a new group's Events go stays). Without forms `copy_pipeline` replies
  `needs_names`, with the proposed names, for the agent to put to the user. A build opened before keeps its working
  copies of a pipeline's code: promotion refuses them (`PromoteBuildTool.refuseCodeWorkingCopies`), saying to make
  a new version, rather than writing them back. Documentation (pipeline and index docs, evaluation reports) is
  still updated in place through a working copy. An aggregated feed's shared modules (`<feed> - Common`,
  `<feed> - Helpers`) are new-version-only too (the user, later on 2026-11-17): a build changing one makes a new
  version of it, imported only by the build's group (see [Aggregated feeds](#aggregated-feeds-source-types-and-source-type-groups-built-2026-11-13-pipeline-per-group-built-2026-11-13)),
  and promotion refuses an older build's working copy of one like any other code working copy. A group's new XSLT
  made by `build_translation_xslt` is named for its pipeline's new version (`VersionNames.following`, as
  `copy_pipeline` names what it copies; seen in testing: it had kept the original's name, told apart only by its
  version folder), and `copy_pipeline` refuses a version the build made earlier under the original's name, saying
  to rename it. Seen in a user's test: a promoted feed's pipelines were copied under the same names (V1.0) as
  working copies, where the user expected V1.1 and a new index name; an earlier version of this asked
  change-or-new-version instead.
* **The tools propose a new version's names; the user confirms or edits them (2026-11-17).** `VersionNames`, generic,
  never product-specific: a version token is a `v` (either case) and dotted numbers standing apart from the words
  around it. The pipeline's last token goes up by its last part (`V1.0` to `V1.1`, `V1` to `V2`, `-v1.2` to `-v1.3`),
  with the major bump (`V2.0`) offered in the form instead; a name with none is taken as `V1.0` (as promotion files it)
  and gets `-V1.1` (`-V2.0` for the major bump). Its documents follow the
  pipeline's change where they hold the same token, else bump their own. An Elasticsearch index name's last token goes
  up (`acme-events-v1` to `acme-events-v2`), a name with none gets `-v2`; the copy's ElasticIndexingFilter is given
  it, and each Elastic Index doc outside the build naming exactly the old index gets a new doc in the build for the
  new one (its settings and fields, `version_of` the old), beside it. The agent's own names stand where they differ
  from the original's. Every name is editable in the confirmation form; a new version under any of the original's
  names (pipeline, document, index, index doc) is refused.
* **A new version's index is checked free before anything is copied (asked for by the user, 2026-11-17).** The
  candidate name (variables as wildcards) is looked up on the cluster (`ExistingIndexes`, `ElasticIndexPresence`)
  and against every pipeline and Elastic Index doc outside the build (`ProductionIndexes.taken`): any data stream,
  index or alias it matches, even an empty one, an `UNKNOWN` lookup, or another Stroom document naming it, refuses
  the copy, saying what matched (name, kind, document count, the Stroom document), the pattern looked up and the
  next free version name; nothing it matches is offered for deletion. The new version's first processing run
  (`create_processor_filter`, `reprocess_streams`, no filter yet) looks it up again, in case the index appeared in
  between. A free name is the build's own index, processable later.
* **Build tools never change a promoted document directly.** Promotion takes `mcp-managed` off, so a promoted XSLT's
  uuid given to `build_translation_xslt` (or `save_xslt`) is refused by the write guard, pointing at `copy_pipeline`.
* The translation a new version follows (`StroomBuildFacts.translating`) is the pipeline at the translation stage
  that reads the feed's raw data. Every pipeline reading the raw data is offered only when none of them can be told
  to translate. Another pipeline reading the same raw data, such as an archiver, has no translation to follow (seen
  in testing: TWITTER's raw data was read by an archiving pipeline, Twitter-RollingFileAppender, and by
  Twitter-Events; the archiver came first, so the plan offered it as the one a new version follows, and the drafts
  read its XSLTs, of which it has none).
* Templates are inherited, never copied: `copy_pipeline` refuses a template.
* `summarise_fix` steps the given streams (the reported one plus recent production streams) and exact events with
  the saved code and the draft (or the copy against the original), and diffs each record. It is `ready` when the
  output changes, only the expected paths change, and there are no new blocking errors. It warns when the changed
  code is set by a template pipeline, as the change would reach every pipeline built from it.
* A change to the Events reaches the pipelines that read them: `review_coverage changed_pipeline_uuid=` steps the
  copy over the raw streams and checks each follow-on indexing and CEF pipeline against the Events it gives.
  `build_translation_xslt` returns `follow_on` pointing there after an events pipeline change (asked for by the
  user).
* Promotion: a new version is moved into place in a sibling version folder of its predecessor's, in its role's folder
  (`Events/V1.0` to `Events/V1.1`; see [Promotion](#promotion-built)); its filter is created disabled. Each promoted
  pipeline outside the build reading the predecessor's Events (a filter with `Pipeline IS_DOC_REF <predecessor>`:
  CEF flatteners, indexing pipelines) gains a new filter, disabled, of the same selection reading the new version's
  Events; existing filters are never changed, disabled or removed (decided by the user, 2026-11-17: the admin's
  task). No buttons disable the predecessor's filters: the result's `next_steps` say (1) enable the new version's
  filters, named, then (2) once its output is right, disable or remove the earlier filters, listed per pipeline.
  Before promotion, `build_status` says `follow_on_review`: `review_coverage pipeline_uuid=<predecessor>
  changed_pipeline_uuid=<new version>` for those follow-ons (the `follow_on` hint of `build_translation_xslt` covers
  only an XSLT changed in place). A working copy is written back over the original after a backup to
  `<workspace>/backups/` (`<name> backup <yyyyMMddHHmmss>`); if the original changed since the copy was taken, the
  user chooses first (see [Promotion](#promotion-built)). Reprocessing production data is the user's.

### Start from an existing pipeline (built 2026-11-24)

Asked for by the user: a build whose source a pipeline already translates starts from that pipeline rather than from
scratch, whoever wrote it. Seen in chat 192: an existing promoted pipeline translated the build's source types, the
plan routed to drafting, and the agent spent about ten calls copying the old catalogue by hand.

* **Found** (`ExistingTranslations`): for a build scoped to some of an aggregated feed's source types, the pipeline
  the registry's rows of those source types name (by UUID, else by name, as a group's version is found); else the
  pipeline at the translation stage whose processor filter reads the feed's raw data (`StroomBuildFacts.translating`).
  Never one of the build's own, and on an aggregated feed never another group's (each group's pipeline reads every
  stream of the feed; found in an e2e walk, a new group was offered the first group's).
* **Offered** after the survey (the survey always runs first), in catalogue_event_types' first call, while the build
  holds no XSLT or pipeline: "An existing pipeline already translates these source types: 'X' translates A and B
  (promoted, built by Stroom AI; 7 event types, e.g. ...) / (not built by Stroom AI: its XSLT was written by hand,
  last changed <date> by <user>). How should this build start?" with **Start from the existing pipeline
  (recommended)** (copied as a new version, its XSLT read back into a mapping and catalogue; what the tools can't read
  stays as XSLT; the original isn't touched) or **Draft a new translation**. The choice is the build record's
  `start_from`. Over `/mcp` without a form the reply (`needs_choice`) names both routes for the agent to ask in the
  chat, and `start_from=existing|draft` carries the answer.
* **Routed through `next`**, one call at a time (copy_pipeline, then rebuild_mapping on the copy's XSLT, then
  catalogue_event_types to check and confirm the catalogue read back), the `catalogue` step kept to do throughout.
  Not one tool doing both: each step has its own form the user answers in turn (the new version's names; the
  rebuild's proof, its differences and what wasn't read), and each can be refused or redone on its own.
* **Read back** (`HandLayouts`, then the reader as before): a template per event (match patterns, in XSLT's order),
  one template per record, an `xsl:choose` inside the Event (a rule per branch), a chain of `xsl:if` each writing an
  Event, named templates with parameters, imported helpers, JSON keys read by type. What isn't one of the generator's
  idioms stays an xpath entry or condition; an element written under a test of more than its value being there is
  listed as not read, so nothing is saved without the user accepting its loss. The regenerated XSLT is proven against
  the original on the sample, path by path, as for any rebuild.
* **Checked**: rebuild_mapping lists the existing version's run over the sample (`existing_run`: records writing no
  Event, dropped or failing, and those kept as Unknown); the event types read back are proposed, so
  catalogue_event_types' check against the sample shows what's worth a look (uncatalogued records, event types the
  sample lacks, overlaps) and the user confirms them, each set's summary starting "N event types from 'X'".
* **Coverage**: the reader's hand-written fixtures (`TestHandWrittenTranslations`) pin, per style, what is read, kept
  as xpath and not read, and every output path that differs from the original; `TestE2eStartFromExistingPipeline`
  runs it on a real Stroom (a hand-written pipeline the tools never built, the offer, copy, rebuild with proof, the
  catalogue confirmed, a field added, promotion as V1.1 with the original untouched); eval case 97 (moved into the set
  2026-11-25 from `e2e/eval-pending/` as case 78; its setup, `setup: {hand_written: ...}`, makes the same hand-written
  pipeline in Stroom) scores inducting over drafting.

### Fix a reported issue

A user reports an event that came out wrong, with the Stream ID and Event ID a dashboard shows, or a description.

* `locate_event` takes an Events, Error or Raw Events stream id and an Event ID, and returns the raw part and
  record, the record's input, the stored event, the event stepping gives now, and the XSLTs and converters the
  pipeline runs, marking those inherited from a template. Events are counted across the raw stream's parts, since a
  record can produce none or several.
* `search_events` (which took in the original `find_events`) finds the other events of its kind.
* The fix is drafted in the pipeline's own XSLT or converter, proven with `summarise_fix`, and applied through a copy
  as above, or given as manual steps.

### Coverage of a whole feed

A sample can miss rare kinds of event.
Once a feed is processed, `review_coverage` reads the Error streams where the generated XSLT logged unmatched records
and events kept as Unknown, and says exactly which raw streams hold them (`continue_from`, `max_streams` default 500,
at most 5,000).
Only those streams need processing again.
The records the catch-all caught (uncatalogued records) are grouped by shape and proposed as event types through
`catalogue_event_types`, for the user to confirm and a new version to translate.
This depends on every record's number being logged (see [Generation](#generation-built): record numbers).

### A feed whose format changes (shelved, 2026-11-14)

Shelved by the user on 2026-11-14 for the complexity it risks adding. The write-up is kept for if it's taken up again.

A source changes at some point in time but keeps its format (still JSON, still syslog): it adds or removes fields,
renames them, moves them under another parent, or changes a value's type. The user asks the agent for help. The
agent finds when the change happened, from the feed's streams and their Error streams, and updates the translation
so that it reads data from both before and after the change.

**What exists already (2026-11-14):**

* Added fields are reported. A Data Splitter or JSON translation logs a WARN once per stream for each field no rule
  reads (see the decision log, 2026-11-06). Error triage reads it as benign and says to map the field or list it in
  `ignored_fields`.
* New event types are reported. The catch-all (the rule flagged `catch_all`) logs `Caught by rule` once per stream
  for each kind of record it takes, and `review_coverage` groups these uncatalogued records by shape and proposes them
  as event types.
* A whole-feed translation logs a new value of its source type field at INFO. Group pipelines pass other source
  types over and count them.
* Changing a production translation: a working copy (`copy_pipeline working_copy=true`) or a new version, the kept
  mapping changed through the draft or `rebuild_mapping`, then promotion and `reprocess_streams`. `any_of` lets one
  entry read the old key or the new one, so a single translation covers data from both sides of the change.
* `error_streams`, `explain_processing` and `stream_meta` list streams and their errors with creation times.

**Gaps:**

1. **A removed or renamed field is silent.** When a key the mapping reads disappears, its element is left out
   with no error, unless the schema requires it. A rename shows only its new name, through the unmapped-field WARN.
2. **Nothing finds the change point.** No tool answers "when did field X first, or last, appear?". The agent would
   page through Error streams by hand. The unmapped-field WARN is written once a stream, so it dates a change only
   to a stream.
3. **Structural changes are only half visible.** A key moved under a new parent (`user` to `actor.user`) looks like
   one unmapped field and one value silently gone. A value whose type changes (a string becoming an object) may
   raise no error at all.
4. **There is no entry point.** The server instructions have no path for "this feed changed", so the agent would
   improvise.

**Proposed:**

* **A read-only tool that compares the feed's shapes over time** (working name `compare_shapes`). It reads raw
  streams across the feed's time range with the survey's shape reading (the same splitter, the same flattening and
  the same kind fields), and bisects by stream creation time to the first stream whose shape differs from the
  earliest. Shape is per kind of event: its field paths, each with its value type and fill rate.
  * Reports: the change point (the last stream before it and the first after it, with creation times), and per kind
    the fields added, removed, moved (the same values under a new path, matched by value overlap between the two
    sides) and changed in type.
  * Cross-checks the Error streams in the same window: unmapped-field WARNs, `Caught by rule` lines, and errors that
    first appear there. Each difference says whether processing has already reported it.
  * Bounded: bisection reads about log2(streams) streams, each as a survey part, within the survey's time budget.
    `continue_from` resumes when time runs out.
  * Several changes in the range: after the first change point is found, it bisects again from there and lists the
    change points in order (at most a few, said when capped).
* **Processing reports a field that stops appearing.** The generated translation counts, per kind, the records
  missing each field the mapping reads. It logs one WARN per stream for a field that no record of a kind holds,
  where the kept mapping recorded that the samples always had it (a fill rate in the kept mapping). Error triage
  reads it as benign ("the source may have changed: compare_shapes"). This closes gap 1. It needs per-kind fill
  rates in the kept mapping, and is built after the tool because it changes the generated XSLT.
* **A "format change" path in the server instructions, with its own build plan.**
  1. `start_build feeds=<feed>`, then `compare_shapes`.
  2. Show the differences to the user and ask, per field, what to do: map the new field, read old or new
     (`any_of`), leave it out (`ignored_fields`), or move the entry to the new path.
  3. Change the translation through a working copy, or a new version if the user wants the old pipeline left as it
     is.
  4. Step sample records from both sides of the change point clean.
  5. Promote, then reprocess the streams after the change point that hold the errors.
* **Survey and source notes carry the time range they were read from.** A later build can then tell when its notes
  are older than the data, and offer `compare_shapes`.

**Open questions:**

* Whether the comparison also covers stored Events (the element fill rates of a translation's output over time).
  That would catch a change the raw sampling misses, but needs an index or a search over the Events.
* Whether the "field stops appearing" WARN should be configurable per kind, as `log_unmapped_fields` is.

### Discovery index

A discovery index indexes a source's raw records as they are, to explore them before or instead of translating.

* The source is an existing feed (`start_build feeds=[it] kind=discovery`) or a sample. Nothing is surveyed, as
  Elasticsearch maps the fields itself.
* The agent asks in one message: cluster, index name (e.g. `stroom-discovery-<source>-v1`), discovery template, time
  field and its format, stream meta to add, fields to leave out, and an example index template.
* `draft_index_mapping discovery=` builds a discovery plan; the XSLT (`DiscoveryXslt`, resources
  `discovery-*.xslt`) copies each record into the JSON form the indexing filter reads, adding StreamId
  (`stroom:stream-id()`), EventId (`stroom:record-no()`), `@timestamp` and stream meta. A string holding JSON is
  also parsed into a sibling `<field>_json` (`unpack_json`, on by default). Keys Elasticsearch or Stroom would lose
  (metadata fields, any key starting `_`, repeats of StreamId, EventId or `@timestamp`) become `<key>_original`;
  empty and malformed keys are repaired.
* The template is permissive: strings as `keyword` with `ignore_above` (1,024 by default), no date detection, a
  total-fields limit (2,000), `ignore_malformed`, numeric detection for text sources. It is a data stream only when
  every record has its time.
* The fallback pipeline (`create_indexing_pipeline standalone='discovery'`: parser, record count, one record a split,
  XSLTFilter, JSON SchemaFilter, ElasticIndexingFilter) is a last resort, refused while any discovery template
  exists, and confirmed in a form (2026-10-27).

### Reference data

* A reference build (`kind=reference`, or detected from a Raw Reference feed or a reference-stage pipeline) has its
  own steps: no translation, events or indexing (2026-10-27).
* `build_reference_xslt` generates the reference XSLT from maps (each a name, a key and values); `upload_sample`
  takes `stream_type` Raw Reference with an effective time (by default 2000-01-01).
* Lookups in a translation mapping (`lookup`: map, field, xpath) read a map by key; `find_reference_data` shows what
  exists; small static tables go in Dictionary docs (`save_dictionary`, `dictionary`, `in_dictionary`).
* **Lookups wait for their data.** Stroom remembers a lookup that found nothing for ten minutes (its effective
  stream cache). So stepping is refused while a looked-up map's feed has no Reference stream
  (`PipelineStepping.refuseUnloadedReferences`), and the plan holds the events build's `stepped` step until it has
  one.
* A reference pipeline's processor filter is created disabled, for the user to enable.

### CEF output

* `draft_cef_mapping` drafts a CEF mapping from Events. It first asks whether keys outside ArcSight's CEF dictionary
  may be used (a form, or `needs_guidance`); the answer is taken from the argument, then standing instructions, then
  the plan kept with the XSLT, then an earlier answer in the build, then asked (`CefChoices`).
* The header is taken from the Event: vendor from `EventSource/System/Organisation`, product from `System/Name`,
  version from `System/Version` (however few sample events hold it, asked for by the user), signature from
  `EventDetail/TypeId`, name from `EventDetail/Description`, falling back to the action. A header field the sample
  lacks becomes a `TODO` constant to ask the user about. Custom slots are labelled.
* Fields not sent are grouped by reason and event type (seen in testing: 125 entries over 100 KB).
* The XSLT is compiled before it is saved, with the plan kept with it.
* With no forwarding template, `create_pipeline standalone='kafka'` makes a pipeline of its own (XMLParser, one
  Event a split, XSLTFilter, SchemaFilter `kafka-records:1`, StandardKafkaProducer with a KafkaConfig).
* An existing CEF pipeline, even one written by hand, is reviewed from its lines (`CefLines.review`): what each
  Event sends and leaves out, against the dictionary.
* A CEF pipeline is stage `forwarding` (`PipelineShapes`): backend `kafka` when it has a StandardKafkaProducer, and
  backend `file` when it writes CEF lines as text (a TextWriter to a file, rolling file or stream appender). A text
  writer alone can't tell (Batch Search writes text too), so the text one is told by its XSLTs, read as the user
  only for a pipeline that would otherwise be `other` and doesn't parse raw input: its own or inherited XSLTs, and
  those they `xsl:import` or `xsl:include` (found by name as Stroom finds them, up to 4 imports deep and 25 XSLTs
  read), one of which keeps a CEF plan or holds `CEF:0|` or `CEF:1|` (added 2026-10-31: in existing environments a
  thin pipeline XSLT often imports a shared CEF one). An import that can't be found or read is skipped; with no
  XSLT read, the pipeline stays `other`. Its lines are read from the stepped output of its XSLT: a text XSLT's lines
  (Stroom's XML declaration dropped), or the text of XML that its TextWriter writes without the tags.
* CEF steps: `cef_mapping`, `cef_pipeline`, `cef_stepped`, `cef_documented`. The filter is created disabled.

### Document an existing index

* `read_document` on an Elastic or Lucene Index doc surveys it through Stroom: its fields, up to 100 documents read
  through dashboard searches on a dashboard that is never saved, and the pipelines that feed it (found by content,
  confirmed from their effective properties). See [Indexing](#indexing) for the limits.
* `write_documentation index_uuid=` confirms the index doc in a form, then writes a Documentation doc named after it,
  with a generated "Data surveyed" summary and Field mapping. An index the build made itself is documented by its
  indexing pipeline's doc, unless `index_itself=true`.

### Evaluate a pipeline

`evaluate_pipeline` (read only) gives the facts for an evaluation of any existing pipeline, the same ground every
time for its stage, so evaluations are consistent and users find the feature: added 2026-10-31, as the agent had
improvised from `read_document`, `summarise_streams`, `step_sample` and `check_events`, covering different ground each
time.
It reads the pipeline's stage as `PipelineShapes` does (the stage `write_documentation` uses) and gives, in order:

* `pipeline` (its stage, templates, parser and code), `processing` (its newest Error streams' errors triaged as
  blocking, review or benign, with the errors the user accepted as benign reported as benign), `stepping`
  (`step_sample`'s verdict on its input streams: by default the inputs of its newest output, else its processor
  filters' feeds' newest streams);
* its stage's checks: an events pipeline's `events` (its newest Events' schema validity, quality and field
  population) and `coverage` (records its Error streams log as matching no rule, pointing to `review_coverage`); an
  indexing or discovery pipeline's `index` (fields its stepped documents write against its index's: missing, unused,
  and values their field's type or keyword analyzer doesn't suit; for Elasticsearch, where it writes and whether an
  index template is agreed, pointing to `check_index_template`); a CEF pipeline's `cef` (its lines reviewed against
  ArcSight's dictionary, header fields still TODO, Event values not sent, the mapping its lines imply; Kafka delivery,
  or for one writing text what its appender does, noted as untested; to Kafka or to a file alike); a reference data pipeline's `reference` (its maps, what stepping wrote in each, its feeds and
  the pipelines that look them up); any other stage's `checks`, saying none apply;
* `report`: the outline for its stage, and `next`.

It reuses the tools each part is made of, and runs none of `review_coverage`, `check_index_template` or
`verify_index`, only pointing to them. A missing permission never refuses the call: View Data, Stepping and Manage
Processors each unlock the sections that need them, and a section without them says so.
The agent writes the report from the outline and shows it; a report the user wants kept is saved with
`write_documentation evaluation=true` as `<pipeline> - Evaluation`; nothing in it is generated, and promotion puts it
beside the pipeline.

### Questions about the data

`describe_feed` (read only) answers what a feed holds, what a field means and how to search it, from the generated
documentation and the indexes' fields.
Field names are matched loosely (`UserId`, `userid` and `User.Id` alike); the answer gives each field's
event-logging path and how to search it per backend.
`describe_data_source` gives a data source's documentation (its Documentation tab, the same-named doc beside it, and
its pipelines' docs), to help choose data sources and StroomQL fields.

### ES|QL analysis (built 2026-11-15)

`esql_query` answers totals, top N and grouped questions on an Elastic Index (e.g. which users uploaded the most, by
site domain) with ES|QL, aggregated by Elasticsearch, where `run_stroomql` scrolls every document through Stroom's
coprocessors (a sliced scroll in `ElasticSearchTaskHandler`). Stroom AI only: StroomQL, dashboards and Stroom's
searches are unchanged. Decided with the user:

* **Core service.** `ElasticEsqlService` in stroom-search-elastic, bound as `stroom.ai.api.ElasticEsql` (as
  `ElasticIndexTemplates` is), additive. It checks Use on the Elastic Index doc as a search does, and queries with
  its cluster's connection. The caller audits (`AiAuditLog.searched`, a Search event).
* **Only the commands after FROM.** `FROM <index name>` is written from the doc. `EsqlPipeline` lexes the text
  (strings, backtick names, `//` and nested `/* */` comments, brackets) and splits on top-level `|` only, so a pipe
  or a command word in a string or comment never makes a stage. Allowed: WHERE, EVAL, STATS ... BY, SORT, LIMIT,
  KEEP, DROP, RENAME, DISSECT, GROK and MV_EXPAND (allowed: it reads nothing else, and the row cap bounds its
  rows); FROM, ENRICH, LOOKUP JOIN, FORK, INLINESTATS, ROW, SHOW, TS, COMPLETION, RERANK, a top-level `;` and
  anything unknown are refused. Each stage goes on its own line, so a trailing line comment can't hide the cap.
* **Filter.** A Stroom expression (`where`, as search_events takes it) and a time range on the doc's time field go
  through `SearchExpressionQueryBuilder`, unchanged, into the ES|QL request's `filter`.
* **Streams not looked up (the user's choice, for speed).** A Stroom search looks up each hit's stream (View on its
  feed, unlocked) and drops the hits it can't find; ES|QL is answered by Elasticsearch, which can't. Looking the
  streams up for every query (a `composite` aggregation of the `StreamId`s under the filter, a meta lookup, and the
  ones not found as `must_not` terms) was built and taken out: agents ask many queries in turn, and it cost each
  one. So every esql_query result, and its description, says: counts and sums come straight from Elasticsearch and
  may include documents from streams the user can't see or that have been deleted, so they can differ from
  run_stroomql and dashboards. Use on the Elastic Index doc is still checked, and the query audited. Found writing
  the parity test: events of streams not in Stroom were in ES|QL's totals and not in run_stroomql's; the parity
  test compares on an index whose streams are all in Stroom, and another test asserts the difference.
* **Caps.** Rows: the lowest LIMIT after the last STATS or MV_EXPAND, else `LIMIT n` added (n is `limit`; the tool
  asks for 10,000, the most, when the model gives none, 2026-11-16: only 100 are shown and the rest go to the
  table, and a cut at 10,000 says to split by time window or narrow the query, as ES|QL has no offset;
  `stroom.elastic.search.esqlRowLimit` stays the service's own default for other callers). Time: `esqlTimeout` (2 minutes) and the session's
  query time limit; a query past it is cancelled. Partial results are refused (`allow_partial_results=false`
  from 9.1; 9.0 refuses it). Clusters older than 8.14 are refused, naming run_stroomql.
* **Never a false full ranking.** Rows that reach the cap are truncated; then a second query (the pipeline without
  its trailing SORT and LIMIT, then `STATS stroom_total_rows = COUNT(*)`) counts the groups or rows in all. It
  costs a second aggregation, run only when truncated; if it fails the total is said to be unknown.
* **Refusals name the fix**: unknown field (the index's fields most like it, describe_data_source), a text field in
  BY with a keyword sub-field (group by the sub-field, found from the doc's fields), a Lucene index or an old
  cluster (run_stroomql).
* **Result.** Markdown in the chat, JSON over `/mcp` (columns with ES|QL types, typed rows, `truncated`, `grouped`,
  `total_groups`/`total_rows`, a `note`, and `warnings` with a `warnings_note`), the rows also written to
  `/outputs/esql/` for the table tool.
* **Warnings.** Elasticsearch gives warnings in response headers only, e.g. that a comparison or function met a
  multi-valued field and gave null, so WHERE dropped the document. The service collects them through the client's
  `onWarnings` (never failing the request), without the one saying a limit was added, at most 10; the result shows
  them, and for the multi-value one says to MV_EXPAND the field first or use an MV_ function. The description says
  STATS ... BY a multi-valued field counts a document once under each value (no warning is given for that).
* **Nudges.** The descriptions say which tool fits (esql_query: totals, top N, grouped or bucketed questions on
  Elasticsearch; run_stroomql: row-level results, Lucene, views, Stroom's functions), as do the chat's guidance,
  the server instructions and the visualisation guide. describe_data_source gives an Elastic Index on a cluster
  taking ES|QL an example pipeline from its own fields. run_stroomql, after an aggregation on an Elastic Index,
  gives the equivalent esql_query pipeline and how many documents Stroom read for it, but only for what translates
  exactly (`StroomQlToEsql`: `=` on keyword or number fields, number ranges, one group by, count, sum, min, max,
  average, sort and limit; never `!=`, which matches documents without the field in Stroom, nor wildcards, dates
  or text fields). The table tool notes when 1,000 rows or more of an Elastic Index were read only to be grouped.
* **Evaluation.** Cases 62 to 64 are questions (`kind: question`), not builds: a top-N by two keys, a day-bucketed
  count and sum over a date range, and a filtered, computed threshold (MB), on 10,000 seeded proxy upload events
  (`esql/proxy-uploads-generator.py`, made in Java by `EvalProxyUploads`). They are scored on the tools used, an
  esql_query call accepted (refusals counted), and the rows of the first accepted call that matches the answer the
  generator works out, whatever calls came after it (the call is noted); the total groups from any accepted call
  that gives them (`EvalScore.scoreQuestion`). The rows must be the query's: a conversion or cut-off made in the
  reply fails. TestE2eEvalReference runs each case's reference ES|QL.

* **Traps (2026-11-16, checked on 9.5.3).** A column named with a keyword (`first`, `last`, `by`, ...) is refused
  as "no viable alternative at input 'first ='" or "mismatched input 'by' expecting ...": the refusal adds that the
  word is reserved (rename it, or backquote it). `IF(` gives "Unknown function [IF]": the refusal says to use
  `CASE(condition, then, else)`. In RLIKE, `@` is Lucene's "any string" (`RLIKE "C@"` matched "Copy", no error):
  the description warns, and a result whose RLIKE pattern has an unescaped `@` (not `\\@` in a "..." string, `\@`
  in triple quotes, or `[@]`, each checked on 9.5.3) carries a note. The description adds four short analysis
  patterns: baseline vs recent (`COUNT(*) WHERE` per period in one STATS), first seen (MIN(@timestamp) BY entity,
  value, then WHERE), COUNT_DISTINCT per entity for spraying or scans, and a cold-start guard.

### Sequences: `sequence_query` (EQL built 2026-11-16; one tool with a StroomQL engine 2026-11-20)

`sequence_query` (named `eql_sequence` until 2026-11-20) finds ordered hunts across sources at volume ("a USB
device plugged in, then a file copied to it"; "a clipboard copy then PowerShell within 2 minutes by the same user on the same host"; "20 failed logons then a
success"), run in Elasticsearch as one EQL sequence over one or more Elastic Index docs on one cluster, or, on any
other data source, as a StroomQL windowed join. Decided with the user:

* **One tool, the engine by data source (2026-11-20).** The model gives structured steps once (the same argument
  model). All steps on Elastic Indexes: EQL, with every feature. Any step on a Lucene index or another Stroom data
  source: a StroomQL windowed join (`from S as a join T as e on a.k = e.k within N after a.<time> where <step 1 on
  a> and <step 2 on e>`, stroom-query/JOINS_DESIGN.md), two steps by key only, run through the query service as
  `run_stroomql` runs a query (same permissions, `SearchProblems`, `AgentSearches`). What a join can't do (3 or more
  steps, until, missing, runs; caseInsensitive, length, is null, regex) is refused saying it needs Elastic Indexes.
  The result says which engine ran and why. Review output: for EQL the review queries plus, where a join can say
  it, the same sequence as StroomQL (`stroomql`); for the join, the join itself, which the user can save as a Query.
  The group is `sequences` (was `elastic_hunting`, then `sequence_hunting`), offered to a user who can Use any data source.
* **Guards from the benchmark (2026-11-20).** Measured on 1 million synthetic events on one node: a Lucene windowed
  join costs about 11 µs per joined row read plus 0.37 µs per joined row read per first-step event of the same key;
  under 5 s up to 10,000 first-step events with a filtered second step; 100,000 by 100 users 37 s; an unfiltered
  second step 14 to 400 s. So before a join runs, one grouped count of the first step (events and distinct join
  values): over 100,000 events refused, over 10,000 when there are more than 100 per distinct value, and a second
  step with no condition of its own is refused (`StroomQlSequence` constants). On Elastic: more than 10,000 events
  fetched by id is refused by Elasticsearch ("Too many ids specified"), so the sequences asked for are capped at
  what fits (5,000 two-step ones), saying so; a timeout says EQL is slowest with very many distinct join values
  (63,000 users timed out at 119 s, where the windowed join took 13 s) and to narrow the first step. The engine is
  not switched automatically on Elastic (open question for the user).

* **Structured steps only, no raw EQL (v1).** Each step: its doc (uuid or name, as esql_query finds it), `where`
  conditions in the search_events form plus `caseInsensitive`, its own join fields `by` (same number and order in
  every step, each doc's own names), `missing` (`![...]`), `runs` (`with runs=N`, 1 to 100; not with missing),
  `fields` (at most 5 to show). An optional `until` step. `timeFrom`/`timeTo` as esql_query. `limit` sequences,
  default 1,000, at most 10,000; a cut says so (EQL returns the latest). `EqlQueryWriter` writes the EQL:
  EQUALS `==` (`:` case-insensitive), `like`/`like~` with `*`, `cidrMatch` for a CIDR on an IP field; IN `in`/`in~`
  or `cidrMatch`; CONTAINS/STARTS_WITH/ENDS_WITH as like patterns; MATCHES_REGEX `regex`/`regex~`; ranges and
  BETWEEN; IS_NULL/IS_NOT_NULL `== null`/`!= null`; numbers bare; names backquoted if odd or an EQL keyword.
* **Core service (additive).** `ElasticEqlService` in stroom-search-elastic, bound as `stroom.ai.api.ElasticEql`.
  `target(docs)` checks Use on each doc (a PermissionException names it), and refuses docs on different clusters
  or with different time fields, naming each doc's; and a cluster older than 7.10. The tool refuses a missing
  step below 8.8 and runs below 8.7. `search` resolves each doc's index name to concrete indices
  (`_resolve/index`: aliases' indices, data streams' backing indices) and defines a runtime keyword field
  `stroom_eql_doc` (painless, from `doc['_index']`) holding each event's doc positions, so a step matches its own
  doc's events (`stroom_eql_doc == "2"`): EQL can't name `_index` (checked: "Unknown column [_index]"). The
  search runs async in Elasticsearch: submitted with a 250 ms `wait_for_completion_timeout` and
  `keep_on_completion=false`, then, while it runs, asked for again (`GET _eql/search/<id>`, 250 ms waits,
  `keep_alive` 1m) until it completes, the run is stopped or the time limit passes; one stopped or still running
  then is deleted (see "Stop and Elasticsearch errors"), and one read once complete is deleted too. `filter_path`
  keeps only the
  ids, `missing` and `fields` (the time field in epoch ms, StreamId/EventId, join and chosen fields), not each
  event's `_source`, which the Java client otherwise requires (its required-property check is turned off on that
  thread while it reads).
* **maxspan.** From the user's words, at most 24h. Not given: in the chat, a short plain-text form ("Within what
  time of each other must the steps happen?", one line that a wider window finds more pairs, mostly harmless, and
  runs slower), the configured default first (`stroom.ai.workspace.eqlDefaultMaxspan`, 5 minutes), then 1 minute,
  15 minutes, 1 hour and another interval, typed. Over MCP (or while the user is away), refused with that question
  and the suggestions. The result always says the window and where it came from.
* **Offered only where it can be used (2026-11-16).** Its definition was the fourth largest tool's (8,221
  characters as sent) and offered with every chat request, though most chats never hunt sequences. The chat offers
  it only to a user who can Use an Elastic Index doc (`StroomTool.isUsable`, the store's list and the permission
  check, no cluster call: EQL sequences work from 7.10, older than the clusters Stroom's client works with), kept
  per chat once true, and leaves out the chat guidance bullet that names it when it isn't offered. Over `/mcp` it
  is always offered, as the server instructions name it for everyone. The definition was cut to about 2,800
  characters: the rarely needed detail is in the refusals and results that meet it.
* **Behind a group (2026-11-16).** Then put in its own built-in group, `elastic_hunting` (`sequence_hunting` from
  2026-11-20, `sequences` from 2026-11-21; `BuiltInToolGroups`), so
  a chat sends only its activator (about 290 characters: "hunt across Elastic Indexes for ordered sequences of
  events ...") until the model turns it on, and the definition was restored in full (about 8,400 characters: the
  examples and rules, and `until` and the `any_of` items with their properties listed, not empty objects, which
  strict providers may refuse). The group is offered only when the tool is usable, as a group none of whose tools
  are offered isn't. `esql_query` stays ungrouped. The rules stay in the refusals and results too. Over `/mcp`
  nothing changes: `/mcp` has no groups.
* **Times read whatever the poll (2026-11-16).** A Haiku acceptance run (t22 at scale) failed 13 of 38 calls with
  a NullPointerException. Root cause, reproduced on 9.5.3: an async EQL search that completes while a poll
  (`GET _eql/search/<id>` with `wait_for_completion_timeout`) is waiting answers that poll with no `fields` on any
  event, though `_source` is there and a later read of the stored result has them; a search done within the
  submit's wait, or read after it completed, is complete. Wide windows run longer, so more often complete during a
  poll. With no time on any event, the entity summary's min/max (a conditional mixing `Long` and `long`) unboxed
  null. Fixed in three places: `ElasticEqlService` reads the stored result once more when an event that happened
  has no fields; the summary's min/max are plain if/else; the time is read as epoch millis from a whole or decimal
  number or text (a `date_nanos` field gives `1768471560123.456`), anything else logged at debug. A sequence still
  without a time shows empty times, and the result says how many.
* **Pre-flight (the heuristic; bounded 2026-11-16).** Each step that must happen is counted with ES|QL up to a
  cap, `| WHERE <the step's conditions> | LIMIT 1000001 | STATS n = COUNT(*)` (a case-insensitive regex left out),
  where the cluster takes ES|QL (8.14+), else skipped, saying so; skipped too when the time range has both ends
  at most 1 hour apart (the sequence is cheap enough to just run), saying so. Checked on 9.5.3 (3 million events,
  one shard): with a condition Elasticsearch can't push into Lucene the LIMIT stops the read (about 600,000 rows
  read for a cap of 100,000; 97 ms against 342 ms uncapped); a pushed-down condition is counted from the index in
  about 15 ms either way. Judged by thresholds, not a guessed speed (the old 50,000 events a second is gone): the
  first step that must happen past the cap (1,000,000, `COUNT_CAP`, not in config: no need shown) is refused before
  it runs, as a sequence reads every event of its first step, with the counts, "narrow the window or the first
  step", and `runAnyway`; a later step past it is noted. Selective step first: the first step at least 1,000
  events and 10 times a later one's (a capped first count is a lower bound, enough for this; a capped later one
  isn't compared), no step missing and neither with runs (moving them would change the meaning): "if the order
  doesn't matter, put step k first". A step matching fewer events than its runs is noted (it still runs, as counts
  can be low where fields hold several values). A count timing out is the timeout message.
* **Doc condition only where needed (2026-11-16).** With several docs, a step gets `stroom_eql_doc == "n"` only
  when its conditions could match another doc's events: unless one of its `where` conditions (or every condition
  of its `any_of`) is on a field no other doc maps and can't hold for an event without the field (IS_NULL,
  NOT_EQUALS and NOT_IN can, so don't count). With no step naming it, the runtime field (a painless script on every
  event read) isn't sent. Each event's docs come from its `_index` against the resolved index lists, put in its
  fields as `stroom_eql_doc`, not fetched. Not built: a plain condition on a distinguishing `constant_keyword`
  field in place of the script.
* **At least.** Elasticsearch documents that a sequence query doesn't find every overlapping match, so the
  result (and the per-entity summary's heading) says these are at least the sequences, not an exact total.
* **Result.** The EQL, the window, the counts and advice, a summary per entity (join keys: sequences, first, last,
  shortest gap first to last event), the sequences as a workspace table (join keys; per step its time, last time
  and count with runs, chosen fields, StreamId and EventId; the gap after the step before; the span), the caveat
  that sequences come straight from Elasticsearch (as esql_query's counts), and a StroomQL review query per doc,
  validated with `QueryService.validateQuery`. Audited per doc (`AiAuditLog.searched`, the count pipelines in the
  query text).
* **Review query (settled 2026-11-16).** Exact where it fits: the doc's hit events by stream,
  `(StreamId = x and EventId in (a, b)) or (StreamId = y and EventId = d)`, `sort by` the time field before
  `select` (StroomQL's order). It falls back to the doc's join-key values in the window the sequences span only
  when the exact query wouldn't fit 100 characters inside `maxQueryLength` (10,000), or when the doc's index has no
  StreamId/EventId fields (filled from outside Stroom: then no exact review, fetch_events or stepping), saying which
  and that it shows those entities' events in the window, not only the hits; past 100 entities, or still too long,
  the window alone. A query or dashboard reads one doc, so for several docs the model asks the user which doc to
  review (ask_user), then offers that one (propose_query, or propose_dashboard with its event preview; no change
  to propose_dashboard). The tool never calls those itself.
* **Generator fixes (2026-11-16).** A `text` field searched or joined on is swapped for a subfield EQL can
  search, found in the mapping (`ElasticEql.Target#fields`, from the doc's fields' multi-field parents, native
  types and normalisers; never assumed to be `.keyword`): keyword first, then constant_keyword, then wildcard, one
  without a normaliser first; the result says which (`field_notes`). None: refused, naming the field and its
  subfields with their types. A field in a `nested` field is refused up front. `any_of` (per step and for
  `until`): two or more plain conditions written as one `( a or b ... )` group beside `where`'s (one level; the
  count leaves the group out if a condition has no ES|QL form). `NOT_IN` (sequence_query only): `not f in (...)`,
  `in~` case-insensitive, `not cidrMatch(...)` with CIDRs. `length=true` on a condition compares `length(f)` with a
  whole number (EQUALS, NOT_EQUALS, the ranges, BETWEEN). `?`: checked on 9.5.3, `v : "a?b"` matched "axb", and
  `\?` (however escaped) matched nothing, and `endsWith`/`stringContains` read `?` as a wildcard too; so a value
  with `?` and no `*` is matched exactly (`==`, or `in~` case-insensitive), and a pattern holding a `?`
  (wildcard EQUALS, CONTAINS, STARTS_WITH, ENDS_WITH) is refused, saying to give the whole value or use
  MATCHES_REGEX with `\?`.
* **Future (recorded, not built).** INLINE STATS and SAMPLE in `EsqlPipeline`; a join in the `table` tool (kept:
  Lucene users have no ES|QL/EQL, so it is their only way to combine indexes); multi-doc `esql_query` (the next package); for `sequence_query`, `sample by`,
  exclusion lists, and how usual a hit is for the user. CHANGE_POINT is out of scope: it needs a licence.
* **Future: LOOKUP JOIN enrichment.** `LOOKUP JOIN` in esql_query to enrich rows from small lookup-mode indexes:
  user to department, role or leaver date (peer-group baselines, leavers); host to criticality; device serial to an
  approved list; IP to a VPN pool or known-bad list. Each lookup index needs its own Elastic Index doc, with Use
  checked and the read audited, which is why `EsqlPipeline` refuses LOOKUP today. Open: how the lookup data is
  loaded and kept current (likely from Stroom reference data or dictionaries), and version checks for the join
  features used. Preferred to ENRICH.
* **Future: field profile (parked 2026-11-16).** A `describe_data_source` value lookup (`match="term"`: the real
  values containing the term, with counts) and a profile (empty share, approximate distinct count, top values,
  value shapes), so queries use the formats the data really holds (e.g. emails in user.name). Generic, with two
  backends: ES|QL in the cluster for Elastic, StroomQL through Stroom search for Lucene and the rest. Narrow
  triggers (after an empty result on a value the user named, or when the format is unknown); on Lucene, bounded
  lookups only, with a sampled profile on request; a per-chat cache, and lasting formats recorded as AGENTS lines.

### Activity timelines, streaming joins and skills (proposed 2026-11-23)

Built 2026-11-23, each part with its "As built" notes: part 1 (the streaming join), parts 2 and 2b (the activity
timeline and what the user was working on), part 3's chat route (the gantt; the dashboard route's CSV Data
Connection is not built) and part 4 (skills); part 2c (timelines from any source) 2026-11-24, with the additions
for insider risk (by person id or logon ids, wider keys, spans bounded by a key) recorded at its end. Designed with
the product owner from analysts' questions that join entities across indexes
and order their events in time, "which users in team A accessed abc.com and downloaded a file, then copied that file
to removable media?" (proxy, identity and endpoint indexes, 100,000 users), and "build a timeline of a user's
activity over the past 7 days" (window open, close and focus, clipboard copies, web accesses, file copies, from
endpoint and Windows event logs across several hosts; thousands of events a user). Four parts, built in this order
because each later part stands on the earlier:

1. **A streaming, key-ordered join** (the engine): both sides of a join read in join-key order and merged in Stroom.
2. **An activity timeline** derived from a user's events: sessions of active use of each application, and the
   actions taken in each; and above it (2b) the activities they make up, what the user was working on.
3. **Charts of derived results**: a small subset drawn in the chat (tool-written Mermaid, Stroom's own SVG renderer),
   or a dashboard over a CSV Data Connection (stroom#6010), at the user's choice. The chat's gantt is built
   (2026-11-23); the dashboard route's CSV Data Connection is built too (2026-11-24, `propose_timeline_dashboard`).
4. **Skills**: saved, parameterised procedures (a hunt, a timeline) an analyst or the agent runs again.

**Today** (what the agent does without these): `sequence_query` runs "X then Y by the same entity" as one EQL
sequence when every step is on an Elastic Index of one cluster, else a two-step StroomQL windowed join; `esql_query`
refuses `LOOKUP JOIN` and `ENRICH` and never names another index; `search_events` and `table` (with `join`) pull rows
into workspace tables and join them there, within their row caps. A team filter is an `IN` list typed by the model
or a join after the fact; join values must be equal as stored (EQL can't transform them); "the same file" needs a
value both indexes hold alike.

#### 1. Streaming, key-ordered join (built 2026-11-23)

Neither side is joined in Elasticsearch: each is read in join-key order and the two streams merged in Stroom, holding
only the current key's rows (a sort-merge join), so neither side's size is bounded by Elasticsearch's 10,000-hit
window, its buckets limit or ES|QL's 10,000 rows.

* **Entity level** ("the users who did X"): a composite aggregation on the join key, paged by its `after_key` in key
  order, with the step's conditions as its query: every key, a page at a time, without `max_buckets`.
* **Event level** ("every download, then every copy"): a point-in-time search sorted by key then time, paged with
  `search_after`, the fields the steps need only.
* **A small side is a filter, pushed down** (a semi-join): a side under a size the tool sets (a team's users) is
  read first and its keys become a terms condition on the other side, batched under Elasticsearch's terms limit
  (65,536 by default), so the large side is cut before it streams.
* **Steps in time within a key**: "X then Y within N after X", across indexes, clusters or data sources, is a time
  condition applied to each key's rows as they merge; it lifts EQL's per-sequence fetch caps and the StroomQL join's
  two steps.
* **Through Stroom, as the user**: a core service added beside `ElasticEsqlService` and `ElasticEqlService` (additive,
  in Stroom's Elasticsearch module), so permissions, the query time limit and auditing hold; results go to a
  workspace file, a summary to the model.
* **A new interface, none amended** (decided 2026-11-23): `ElasticKeyStreams` (name to settle) in `stroom-ai-api`,
  implemented in `stroom-search-elastic`; `ElasticEql` and `ElasticEsql` unchanged (`sequence_query` keeps EQL where
  it fits, the tool choosing the engine by size and shape; a size estimate is `ElasticEsql.query` with `countTotal`).
  Paged and stateless, each call taking and giving its own position, so the tool drives the paging, its workers each
  stream a key range through the same methods, and a run stops at any page:

  | Method | What it does |
  | --- | --- |
  | `target(List<DocRef>)` | Use on each, one cluster, the time field and the key field's type; refuses with why |
  | `keyPage(KeyRequest)` | A page of a composite aggregation on the join key: the step's filter, an optional key range, `after_key` in and out, a count a key |
  | `openScan(ScanRequest)`, `scanPage(ScanPage)`, `close(Scan)` | A point-in-time search sorted by key then time: the fields needed, a key range or a terms list (a pushed-down side), `search_after` in and out, the point in time kept alive between pages and closed at the end |
  | `sampleKeys(SampleRequest)` | Every Nth key in key order, to cut the key space into the workers' ranges |

  Each call runs as the user, checks Use, takes the user's query time limit and a stop flag (as
  `ElasticEsql.Request` takes `stopped`), and is audited. The "one cluster, Use on each, one time field" check shared
  with `ElasticEql.target` by a helper inside the implementations, no interface method changed.
* **Cost first**: each side's size estimated before it streams (an ES|QL or count query), the plan ordered so the
  most selective side filters first, a cap on keys and rows, progress shown while it runs.
* **Keys must compare**: equal values as stored, or made equal by a transform of the join field (lowercase, the
  domain stripped, a path's file name) applied as the rows stream (see "Entity values as indexed" below).
* **Workers, by key range** (asked for by the product owner, 2026-11-23): the key space cut into ranges from a sample
  of the join key's values (a composite aggregation taking every Nth key, so ranges hold about the same rows, not an
  even cut of the alphabet), one worker a range streaming both sides restricted to it and merging alone (a key never
  spans two ranges), results written as each range finishes, still in key order; a pushed-down small side sent per
  range, its batches shrinking as workers grow. Not Elasticsearch's sliced search, which splits by document and so
  puts one key's rows in different slices. One tool call, one run slot; its workers share the call's query time limit,
  within Stroom's search thread limits; progress across them all.
* **Limits** (decided 2026-11-23, all `stroom.ai` settings): 4 workers; the small side pushed down under 50,000 keys
  (batched per range under Elasticsearch's 65,536 terms limit); a join capped at 1,000,000 keys and 10,000,000 rows
  read; the size estimated first ("about 2 million rows, 4 workers, about 3 minutes") and the user asked before a join
  near the caps runs, as four workers put four times the search load on the cluster.
* **Benchmark after the build** (asked for by the product owner): one worker against four on the same joins, the
  time, the cluster's search load and the memory each takes, before the default is kept.

**As built** (2026-11-23; TOOLS.md "`sequence_query`", "Streaming join", has the detail):

* **Interface**: `stroom.ai.api.ElasticKeyStreams` (the name kept), implemented by `ElasticKeyStreamsService` beside
  `ElasticEsqlService` and `ElasticEqlService`, bound in `ElasticSearchModule`. `target`, `keyPage`, `openScan` /
  `scanPage` (`NextPage` in, `ScanPage` out) / `close`, `sampleKeys` (the key at which the running count of events
  passes each multiple of `everyRows`, so ranges hold about the same rows). A side (`Side`) is a doc, its join
  fields (`KeyField`, each with its `Transform`s), a Stroom expression, a time range, a key range of the first join
  field and terms per join field. Every call checks Use on its doc (`PermissionException` naming it), takes its own
  time limit and the stop flag, and is waited for in 250 ms slices; the caller audits. The shared "one cluster, Use
  on each, time fields" check is `ElasticDocs.check` (package-private), which `ElasticEqlService.target` and `search`
  now call with EQL's rules (one time field required) and the key streams with theirs (each doc its own time field,
  or none for a doc read only by key); `ElasticEql` and `ElasticEsql` are unchanged, and so are their messages.
* **Transforms in Elasticsearch, not after**: a transformed join field is a runtime keyword field (a Painless script
  of `Transform.apply`) that the query, the sort and the aggregation use, so the events come in the order of the key
  compared. Applying the transform in Stroom to rows sorted by the raw value would break the merge's order
  (`JSmith` sorts before `alice`; `jsmith` after), so "applied as the rows stream" is done by Elasticsearch as it
  streams them.
* **Engine choice inside `sequence_query`** (no new tool, as the design wants and to avoid tool bloat): `engine`
  (`auto`, the default, `eql`, `stream`); auto runs the stream where EQL can't (a step `keysOnly` or with
  `transform`; docs with different time fields; a first step the pre-flight count puts past 1,000,000 events without
  `runAnyway`) and EQL otherwise, the result's `engine`/`engine_reason` saying which and why. Two step properties
  were added (`keysOnly`: an entity condition at any time, e.g. a team in a directory, read by key, not limited by
  the time range, `missing` for the entities not in it; `transform`), and `limit` reaches 100,000 on the stream.
* **Sequence rules on the stream** (`StreamSequences`): EQL's, counted exactly: the latest step 1 event before the
  next step's keeps the sequence, one entity's sequences don't overlap, one event never two steps; `missing`,
  `runs`, `until`. Keys compare in Elasticsearch's order (`JoinKeys`: code points, numbers, 16-byte IPs).
* **Push-down** only when the small side has at most `joinPushDownKeys` keys and a tenth of another step's events
  (`PUSH_DOWN_FACTOR`): two sides of about the same size are both streamed, as reading one first and sending all its
  keys as terms costs more than it cuts. A pushed-down last step hides the first step's keys that never ended, so
  the data-quality count is then estimated from the first step's keys and marked so.
* **Estimate and asking**: the estimate is an upper bound when a side is pushed down, so the user isn't asked then;
  the caps stop every worker at its next page, keeping what was found (`ended_early`), as does the time limit.
* **Settings** (`stroom.ai.workspace`): `joinWorkers` 4, `joinPushDownKeys` 50,000, `joinMaxKeys` 1,000,000,
  `joinMaxRows` 10,000,000, `joinTimeLimit` 15 minutes.
* **Join time limit** (decided by the product owner after the benchmark, 2026-11-23): a join runs within the query
  time limit unless its estimate says it won't fit; then the chat's form offers to run it up to `joinTimeLimit` (or
  within the query time limit, or not at all), and over MCP it runs within the query time limit saying so unless
  `runAnyway` (up to `joinTimeLimit`). A join estimated past even `joinTimeLimit` says it will likely end early.
  EQL and the StroomQL join keep the query time limit.
* **Tests**: JUnit for each part (`TestJoinKeys`, `TestStreamSequences`, `TestKeyRanges`, `TestStreamFilters`,
  `TestKeyStreamJoin`, `TestKeyStreamSequence` over an in-memory `ElasticKeyStreams`, `TestElasticKeyStreamsService`
  on WireMock); e2e `TestE2eStreamingJoin` on the test cluster (past 10,000 sequences across two indexes, the same
  sequences from 4 workers as from 1, a team pushed down, the estimate and the caps, mismatched values diagnosed and
  bridged by `strip_domain`, a doc the user can't use refused by the tool and by the service); benchmark
  `TestBenchStreamingJoin` (opt-in, `-DbenchStreamingJoin=true`).
* **Streaming join benchmark** (2026-11-23, `TestBenchStreamingJoin`; from the single-node test container,
  Elasticsearch 9.5 with a 512 MB heap on a 16-core host, so a guide to the ratios, not a production cluster's
  figures): 1,500,000 events in each of two indices, 200,000 users; heap is the whole test JVM's peak (88 MB before),
  an upper bound on the join's own.

  | Join | Workers | Elapsed | Rows read | Keys merged | Matches | Peak heap |
  | --- | --- | --- | --- | --- | --- | --- |
  | Download then copy within 2m (events) | 1 | 72.0 s | 3,000,000 | 200,000 | 1,500,000 | 329 MB |
  | Download then copy within 2m (events) | 4 | 23.2 s | 3,000,000 | 200,000 | 1,500,000 | 518 MB |
  | The same, `lowercase` on one side | 1 | 132.4 s | 3,000,000 | 200,000 | 1,500,000 | 328 MB |
  | The same, `lowercase` on one side | 4 | 39.0 s | 3,000,000 | 200,000 | 1,500,000 | 498 MB |
  | Users who did both (keys only) | 1 | 5.1 s | 400,000 | 200,000 | 200,000 | 280 MB |
  | Users who did both (keys only) | 4 | 2.1 s | 400,000 | 200,000 | 200,000 | 304 MB |

  Four workers were 3.1 to 3.4 times as fast on events and 2.4 times on keys, for about 1.5 times the heap, so the
  default of 4 is kept. A transform (a Painless runtime field per event) costs about 1.8 times the plain join. The
  estimate's rate (`KeyStreamSequence.ROWS_PER_SECOND`) is set to 20,000 rows a second a worker, under the transform
  case. At the default 2-minute query time limit, joins of a few million events need the workers (or a raised
  `queryTimeLimit`).

**Entity values as indexed** (decided 2026-11-23: making indexes consistent is the data engineers' and admins'
work, not the analysis tools'): joins, hunts and timelines work on the data as it is indexed; where sources write a
value differently, the join-field transforms bridge them (lowercase, the domain stripped, a path's file name), and
when a join finds nothing the diagnostics say why ("no shared user values, e.g. `CORP\jsmith` vs `jsmith`"),
reporting, never fixing. Onboarding and `verify_index` are unchanged by this; no index is changed or reindexed.

#### 2. Activity timeline (built 2026-11-23)

A tool (its name to decide) derives a user's timeline for a period from several sources; deterministic, in the tool,
never by the model. Generic: it knows roles, an entity (user), a place (host), an application (process) and a time;
which conditions mean "focus" for a product is given at the call (or by a skill, part 4, or the source's
documentation).

* **Sources**, each `{index, user, host, process, title, time, roles}`: the fields that hold the user, host,
  process, window title and time, and **roles**, each a set of conditions as `sequence_query` steps take them:
  `focus` (a window gained focus), `open`, `close`, `idle_start` (lock, screensaver, sleep, logoff; e.g. Windows
  4800), `idle_end` (unlock, wake, logon; e.g. 4801), `action` (a clipboard copy, a file copy, a web access, a
  process started...), with an action's own `kind` label.
* **Gather**: the user's events of each source over the period, streamed in time order (part 1), to the workspace.
* **Sessions, per host**: an *active interval* on process P starts at a focus on P and ends at the next focus (any
  process), an `idle_start`, or a cap (no event for N minutes), marked `end: uncertain`; a window's *lifetime* runs
  from `open` to `close`. Hosts used at once are parallel lanes, never merged.
* **Actions attached**: an action on a host belongs to the active interval it falls in, and to its process where it
  names one (marked `by: process` or `by: time`); an action naming no host (a proxy's web access) is attached by user
  and time to the interval active then (often a browser's), marked `by: time`.
* **Output**: sessions (start, end, active minutes, host, process, window titles, actions by kind with counts, the
  marks); per day, active time by application; the actions not in any session; the raw events by their stream and
  event Ids. Written to the workspace and, at the user's choice, as a CSV Data Connection (part 3).
* **Idle: roles plus a cap** (decided 2026-11-23): `idle_start`/`idle_end` end and resume intervals where the sources
  hold them; a cap (no event for 30 minutes by default, a setting a call or skill may override) ends the rest, marked
  uncertain.
* **Tests**: e2e for the timeline's sessions, attachments and data-quality flags on the generated data, the
  characterisation's two passes (the side calls stubbed in e2e), and the Gantt it writes; evals on Haiku and Sonnet
  asking for a user's timeline and what they were working on. The streaming join: e2e on the test cluster (a join
  past 10,000 rows, a pushed-down side, worker ranges, the caps and the estimate), then the 1-against-4-workers
  benchmark.
* **Test data** (decided 2026-11-23): the aggregated-feeds generator extended with endpoint records (window focus,
  open and close, clipboard, file copy, removable media), Windows records (logon, lock and unlock) and proxy records
  for a few users across hosts, with planted data-quality gaps and one "finance proposal" thread across a word
  processor, the web, AI chat and messages; and an eval case asking for a user's timeline.
* **Missing events are flagged, never smoothed over** (asked for by the product owner, 2026-11-23: data quality can
  drop events, rarely): an interval is still made, with why its start or end is uncertain, and the output has a
  data-quality section, counts with examples: unpaired bounds (`open` without `close` and the reverse; `idle_start`
  without `idle_end` before the next activity and the reverse; a focus on an application whose window never opened
  in the period); intervals ended only by the cap; *source silence* (a source with no events for a host while
  another shows the user active there, e.g. endpoint focus events stopping while the proxy shows browsing from that
  host: likely dropped events, not idleness); events out of time order beyond a tolerance, future-dated, or two
  sources disagreeing on one host's clock; two applications focused at once on one host (a missing focus-out).
* **The same for bounded sequences** (part 1 and `sequence_query`): the keys with an opening step but no closing one
  are counted, with their source, so "it didn't happen" is told apart from "the source may be missing events".

**As built** (2026-11-23; TOOLS.md "`activity_timeline`" has the detail):

* **One tool, `activity_timeline`, in a group of its own, `timelines`** (decided: a tool of its own, offered when
  asked for; its definition is large and most chats never build a timeline), offered to a user who can use an
  Elastic Index; characterisation is its `characterise` argument and corrections its `corrections`, not more tools
  (to avoid tool bloat). No permission of its own: the tool policies and Use on each source's index.
* **Reading reuses part 1**: each role of each source is an `ElasticKeyStreams.Side` (its conditions a Stroom
  expression by `StreamFilters`, the conditions parsed as `sequence_query`'s steps' are), restricted to the one
  entity by a terms condition on the source's user field (its `transform`s applied to it and the entity), read in
  time order through `KeyGroupSource.scan` (one key) within a `JoinBudget` (`timelineMaxEvents`, the query time
  limit, the stop). No new Elasticsearch code. Elastic Indexes only, as the streaming join (decided open question 1);
  Lucene and other data sources later.
* **Sessions in code** (`TimelineSessions`): as above, plus: an `idle_end` resumes the process focused before the
  idle start (`resumed after idle`); an action on a process with no interval running starts one (`no focus event
  seen`); the cap's end is the last sign of activity plus the cap; an interval still running at the period's end
  ends there, marked. Activity from any source on the host keeps an interval alive (a proxy's web access from the
  host while the browser is in focus).
* **Data-quality flags as built**: the unpaired bounds (an idle end is flagged only after activity on the host, so a
  logon first thing isn't a missing lock), intervals ended by the cap, source silence (only for a source that reports
  window focus on that host, others being sparse by nature; the silence less the host's idle periods past the cap,
  with 3 or more events of other sources outside them), out of order by event id within a stream beyond a minute,
  future-dated, two sources' clocks disagreeing (the same object on a host within 10 minutes, the middle of 3 or
  more differences past 2 minutes), two applications focused within a second.
* **Output**: the tables in the chat's workspace under `/outputs/timelines/<entity>/` (sessions, actions with how
  each was attached, the events with StreamId and EventId, per day, window lifetimes, data quality), the sessions
  table drawn by `gantt_chart` as it is (start, end, label `process`, lane `host`), the result saying so; in the
  chat a summary, over MCP JSON with the active time by host and application as its `rows`. The CSV Data
  Connection route waits for part 3's.
* **Settings** (`stroom.ai.workspace`): `timelineIdleCap` 30 minutes (a call's `idleCap` overrides it),
  `timelineMaxEvents` 200,000.
* **Tests**: JUnit `TestTimelineSessions` (intervals, idle roles, the cap, the period's end, hosts as lanes,
  attachment, days in the user's zone, every flag), `TestActivityTimelineTool` (over `InMemoryKeyStreams`: one
  user's sides, the tables, the gantt round trip, the refusals); e2e `TestE2eActivityTimeline` on the test cluster
  with the generated week (the planted sessions, attachments and flags), `TestAskStroomAiActivityTimeline` (the
  chat, the side calls answered by the fake model server, the activities drawn as a gantt block). Test data:
  `aggregated-feeds-generator.py` writes `aggregated/activity-timeline/activity-timeline.csv` (one user's week:
  endpoint focus, open, close, clipboard, saves and a removable copy; logon, lock and unlock with the user's
  domain; proxy, AI chat and messages; a desktop and a laptop; another user beside) and
  `activity-timeline-expected.json` (the sessions planted and the gaps: a dropped unlock, the endpoint silent while
  the proxy shows browsing, a window never closed); eval case 77 asks for the user's timeline and what they were
  working on, run with its reference by `TestE2eEvalReference`.

#### 2b. Activity characterisation (what the user was working on; built 2026-11-23)

A level above the timeline (asked for by the product owner, 2026-11-23): from events to sessions (part 2) to
*activities*, threads of sessions across applications and sources tied together by what they touched ("working on
the Q3 finance proposal": editing the document, web research, AI chat use, messages about it), from the indexed
data and, when a question or a skill asks, the backing Event XML.

* **Artifacts link sessions**: documents (a file name and path, a window title, a document store's file access),
  web (a URL's domain and path, a page title, a search's terms), AI chat use (a chat service's domain; the prompt only
  where a source holds it), mail and messages (subjects, attachment names, channel names). Names normalised ("Q3
  Finance Proposal v2.docx" and "Q3 Finance Proposal.docx" one document).
* **Pass 1, code (anchors)**: a graph of sessions and artifacts, linked by an artifact a session touched, artifacts
  sharing significant terms, and sessions close in time (quick switching between applications most of all); its
  communities (the Leiden clustering built for the chart analytics) are the anchor activities, each with a profile:
  its artifacts, key terms, applications and time spans. Deterministic, cheap, repeatable.
* **Pass 2, the model (loose links)**: items the graph can't place confidently, whose words needn't match ("how do I
  phrase a discount clause politely?" in an AI chat; "can you send last quarter's numbers?" in Teams), are classified
  by the model: an existing activity, a new one (named, where several items share a theme no anchor has), or not
  work-related or unclear; with a confidence and a short reason ("asks for a pricing clause's wording while *Q3
  Finance Proposal.docx* was in focus"). Each item goes with its text (capped), time, host and source, the session
  it fell in and the one before (time is a strong prior even with no shared word), and the activities' profiles.
* **Side calls, not tool calls** (decided 2026-11-23): the tool makes its own model calls, batched (about 50 items a
  call), outside the chat's conversation, as step and compaction summaries are (`callUnseen`); the chat model sees
  only the outcome (counts, the activities' labels). So hundreds of messages never fill its context, each call holds
  only what it needs (a smaller utility model will do), a wrong answer is retried for its batch alone, and untrusted
  text stays in calls whose only power is to pick an activity Id. Answers are constrained (an activity Id, `new`,
  `unclear`, `not_work`) and checked in code; message text is data, never instructions. Batches run in parallel up to
  the workers setting; cached by item text and activity profiles (a longer period classifies only new items); their
  tokens counted in the chat's usage; a budget of items and calls a run, the user asked beyond it; progress shown.
* **Labels**: the model names each activity from its evidence (top artifacts, terms, applications, time); every label
  shows its evidence and is marked as an inference; every placement keeps how it was made (shared document, terms,
  time, or model) and why.
* **Decided 2026-11-23**: content (a message, an AI chat prompt) sent to the configured model as other tool results
  are; a capped excerpt (500 characters by default, a setting); the model answers high, medium or low, low staying
  "unclear", listed apart with its reason; analysts' corrections (an item moved, activities merged or renamed) kept
  per investigation so a re-run keeps them, a skill updated from them only when the analyst asks; over `/mcp` with no
  Stroom model, MCP sampling (the client's model, approved there), else strong links only, saying so.
* **Kept generic**: no source names or domain lists in code; categories ("AI chat", "webmail", "research") come
  from a skill or an AGENTS doc, or from the model's general knowledge, marked as its inference.
* **Output**: a Gantt with a section per activity, its sessions as bars; under it each activity's time, applications,
  artifacts and evidence, and the sessions in no activity.

**As built** (2026-11-23; TOOLS.md "`activity_timeline`", Characterisation and Side calls):

* **Anchors** (`ActivityCharacterisation`, pass 1): the graph's links are a shared artifact (weight 3 each, at most
  two), shared significant terms (in 2 or more sessions and at most half; half their IDF, at most 3) and the next
  session to start within 2 minutes (1, so switching back and forth adds up); an application's title suffix (" -
  Word", the last part every one of its titles has) is dropped first, as it says nothing of the work. Clusters by
  `Leiden`, a Java port of the chart analytics' own algorithm (`leiden` in the generic visualisations' scripts, the
  same steps, the deterministic merge), as no JavaScript engine runs on the server; a cluster of 2 or more sessions
  with an artifact or term link inside is an anchor.
* **Loose items, side calls**: `ModelSideCalls` on each call's context: in a chat the run's model by
  `ChatModelSideCalls` (`ModelStreamer.callUnseen`, as step and compaction summaries; tokens added to the run's
  usage; the run's stop), over `/mcp` the client's by MCP sampling (`McpSampling`, `sampling/createMessage`, where
  the client says it can; the wait as long as a form's and not counted against the call's time limit), else none
  (strong links only, the result saying the loose items weren't classified). Asked once per question (decided by the
  user 2026-11-28, from chat 197: a year's endpoint events took ~189 calls, then sequential themes): items sharing a
  text signature (`TextSignature`) and nearby activities are one question; each item offered only the activities with
  a session within +-7 days (at most 20); each session sent once by id; excerpts of `characteriseExcerptChars` (200);
  host, source and the session before only where they differ. Batches of `characteriseBatchItems` (50) in parallel up
  to `characteriseWorkers`; a run of point events with one signature is a theme in code; the thematic spans' questions
  cached per question and run in parallel too. The **model effort**, chosen once in one form with each effort's calls
  and rough time: Quick (code only), Standard (at most `characteriseMaxCalls`, 100, model calls for characterising and
  themes together; findings' days, then the most recent, first) or Thorough (everything); without a form, the
  `effort` argument, else Quick (2026-11-28: the model, over `/mcp` the client's, isn't spent unasked). Measured on the
  insider dataset at Thorough: a week's 162 loose items became 14 distinct texts, characterising's calls 4 to 1 and
  its payload 94k to 14k characters, all model calls 8 to 5 (three weeks: 387 to 38, 8 to 1, 14 to 7). Answers
  checked in code, low confidence `unclear` with its reason, a batch asked once more if its answer can't be read; one
  more call names the activities; answers cached per question (signature plus the activities offered). Tools' side calls in a chat (characterising, naming, themes and period wording; compare_activity's categories;
  event-code classification; run_skill's judgements) go to the side-call model, `stroom.ai.sideCalls.modelRef` (an
  OpenAI Model doc the run's user can Use), or the chat's own model where it is empty or can't be read (decided by
  the user 2026-11-28; not chat titles, follow-ups or compaction; over `/mcp` sampling stays with the client's model).
  Each call asks for `stroom.ai.sideCalls.reasoningEffort` (default `low`; empty for the doc's own) only where the
  model doc has a reasoning effort, else temperature 0, and for its answer's JSON schema; a model refusing that is
  asked plainly, and plainly from then on for the node's life. Answers are compact (arrays of values in a fixed
  order, not repeated keys), reasons at most 8 words cut in code (run_skill's `why` one line, uncut); the keyed form
  is still read, and every answer checked in code.
  Pass 1's graph (2026-11-28, `SessionGraph`): sessions link only through an index of each shared artifact and
  significant term (held by at most half the sessions) and each session's next to start, never every pair (20,000
  sessions: over 586 s before, about 6 s after), with the links, weights and clusters comparing every pair gave;
  placing items finds the session before by binary search and the strong links by an index, not every session or
  anchor. Bounded (decided by the user 2026-11-28, over an on-disk graph or a frequency cap): shared terms link two
  sessions only where their starts are within 7 days (`SessionGraph.TERM_WINDOW_MS`; posting lists in start order,
  so pairs further apart are never visited; artifacts and time unbounded), and each session keeps its strongest
  links, as many as `stroom.ai.workspace.characteriseTopLinks` (default 20, at least 1; by weight, then the
  partner's id number), a link kept where it is in either end's
  top, links by a shared artifact or by time always kept (they rank too, taking slots); a bounded heap per session
  while the pairs are weighed (20,000 sessions in one week with a term in 40%: about 4 s and under 300 MB, where it
  ran out of heap). Where no session has over 20 links and no term link spans over 7 days, the links, weights and
  clusters are exactly as before. Leiden itself (boxed maps) is left until a real run shows it slow.
* **Attached defaults** (decided by the user 2026-11-28): every person tool (activity_timeline, compare_activity and
  its screen, sequence_query) defaults to what is attached to the chat, by one helper (`AttachedSources`): an
  attached table's query (its data source under its conditions, `SourceFilters` applying them to every read of that
  index, and its time range as the period where none is given; never row by row), else an attached dashboard's
  sources; the table wins where both are. The call's own sources, filter or period win; a table a tool can't use is
  passed over saying why. Unreachable indexes are left out of every default, unnamed.
* **Window events with no application** (decided by the user 2026-11-28, chat 197): where all or nearly all
  (at least 90%) of a source's focus, open and close events have no application, the result says so once with the
  source's other notes (JSON `sources[].no_application`), with how to add it: the application placed in the source's
  catalogue (the schema's place: `EventDetail/Process/Command` for a Process event; for any other element, which has
  no application element, a Data of its object, e.g. `EventDetail/View/Object/Data`) or mapped to an index field,
  named as the application (`- application: <field>` under `## Fields`); its sessions are keyed on window titles
  meanwhile. Roles aren't changed (an old catalogue without timeline roles is fixed by re-onboarding). Only a table attached with the latest
  question counts, and its time range is the period only where its query is what is read (both decided by the user
  2026-11-28).
* **Model ids suggested** (decided by the user 2026-11-28): the OpenAI Model settings screen's model id field
  suggests the ids the endpoint lists (`GET <base URL>/models`, `ModelIdListService` behind
  `POST /openAIModel/v1/listModelIds`), fetched by Stroom when the field gains focus with the settings as on screen
  (the saved credential unless another is picked, looked up with the user's Use on it); any id may still be entered.
  Only a user who can edit the doc may fetch; 5 s, 8 MiB and 2,000 ids at most; audit-logged as a process; a failure
  says why under the field (check the API key, the base URL, and so on).
* **Corrections** kept per investigation: in the chat's workspace beside the timeline's tables
  (`corrections.json`), applied last on every re-run; `move`, `merge`, `rename`. A skill isn't updated from them
  (that stays `propose_skill`'s, when the analyst asks).
* **Output**: `activities.csv` (each session's activity and label, how it was placed), drawn by `gantt_chart` with
  lane `activity_label`, a section an activity; `items.csv` (each item, where it went, how, its confidence and
  reason); in the result each activity's label (marked an inference), how it was found, its sessions, items,
  minutes, applications, artifacts and terms, the unclear items' reasons, the notes. The message text stays in the
  side calls and the workspace, never the result.
* **Tests**: JUnit `TestLeiden`, `TestActivityCharacterisation` (side calls stubbed: batching, the excerpt cap, the
  confidence threshold, new themes, names, corrections, the cache, a batch asked again, an answer naming an activity
  not offered, no model), `TestChatModelSideCalls`, `TestMcpSampling`; e2e as part 2's, the characterisation by a
  stand-in for the client's model over MCP sampling and by the fake chat model in the chat.

#### 2c. Timelines from any source (built 2026-11-24)

*Superseded in part (2026-11-25):* the reading below ("Classified from the Events XML" first) is replaced by
[Many feeds, shared translations and the timeline's reading](#many-feeds-shared-translations-and-the-timelines-reading-decided-2026-11-25):
fields once per index, one scan per source, roles once per event type, Events XML only where the index can't give.

Seen in chat 190: a user seen only in web proxy logs (Netskope) got 0 sessions, as sessions began only at a focus
event, which only endpoint logs have; 4,606 actions in no session, empty tables, nothing to chart. Decided with the
user (2026-11-24): the timeline works out what it can by itself, from any source normalised to the event-logging
schema, and what it can't is captured iteratively in the site's skill.

* **Sources** (asked in a form, unless a skill names them): with a dashboard attached, only its data source, all
  supported data sources, or the user's own words (e.g. "web proxy logs and Windows events", matched to indexes and
  shown to confirm); without one, all supported data sources by default, or the user's own words. Supported: every
  Elastic Index the user can use. Over MCP, with no form, all supported, said in the result. On "all", one count
  per index of the user's events; indexes without any, or without a user field, are listed and left out.
* **The user field**, per index: the skill's, else the AGENTS doc's (a `## Fields` section the tool reads itself:
  `user: Initiator.Id`, `host: ...`; checked by `propose_instructions` and `check_skill` like the other applied
  sections), else convention (ECS `user.name`, a flat index's user id), else the index's documentation, else asked.
  Checked against each index (a site standard most but not all indexes follow falls back per index); each index's
  field and where it came from are in the result.
* **Classified from the Events XML**: after the index filters by user and time, the events' XML is read by
  StreamId/EventId (batched per stream; capped, e.g. 50,000 events, with progress, and past it a narrower period
  asked for): the EventDetail element and its Action give the role (Authenticate Logon/ScreenUnlock/Connect/
  Reconnect: active from here; Logoff/ScreenLock/Disconnect: idle from here; Process Execute/Startup and
  Terminate/Shutdown: opened and closed; View, Create, Update, Delete, Copy, Move, Send, Receive, Print, Export,
  Import, Search, Network, Install, Uninstall, Approval, Authorise, Alert: an action of that kind), the objects the
  labels (window title, file path, URL, subject) and pairs' keys (process id or name, window, session). **The user
  and the time always come from the index**, never the XML: the indexing pipeline may normalise them (lowercased,
  domain stripped). Fallback where the XML is gone (retention) or doesn't exist (an index not built from Events):
  index fields (an element-name field such as SchemaAction, with `event.action` for its Action), else a one-off
  classification of the index's distinct event codes (the catalogue's event types where a build record has them,
  else a side call), confirmed by the user and cached per index; how many events each way, in the result. Focus
  isn't in the schema: a source recording it is named by a skill or the hand-written roles, kept as the override.
* **Activity periods**: actions in no focus session or pair, close in time (gaps under the idle cap), become spans:
  lane the host, else the source's name; label the application, else the object (e.g. the domain), else the action
  kind; split where the label changes; marked `by: activity`, said to show when the user was active in that
  source, not what had focus. Endpoint timelines unchanged: focus sessions and pairs win.
* **Pairs** bound spans: `pairs: [{start, end, by, label}]`, several per source; an end closes the latest open start
  of the same key; a start without an end runs to the idle cap or the period's end, and either unpaired is flagged.
  1. **The schema's** (Process Execute/Startup to Terminate/Shutdown; Authenticate Logon to Logoff, ScreenLock to
     ScreenUnlock): automatic.
  2. **Inferred from the data**, automatic when clear: two event types that, for the same key value in the XML,
     alternate (A, B, A, B) for nearly every key (e.g. 90%+), occur about equally often, and B follows A within a
     plausible time. No lists of words (Open/Close...): tested on the user's own events, so a vendor's pair in any
     naming passes and unrelated types sharing a field don't.
  3. **Borderline** (half-alternating, lopsided counts): listed with their figures, not used.
  Every pair's origin (skill, schema, inferred) and alternation share are in the result.
* **Captured in the skill, iteratively**: after a run, the agent offers to record what it learned for each source
  in the timeline skill's **Event chains** section (pairs inferred and used, so they're fixed rather than
  re-inferred; borderline ones the user confirms; the user's corrections, e.g. "Lock-Workstation ends activity on
  that host"), through `propose_skill`'s diff. Applied next run before the schema's pairs and inference.
  `check_skill` checks each entry's event types and keys exist and still alternate in recent data. **Only offered
  when the user may change the skills doc**: Edit on the SKILLS doc holding the skill in use (as "Review and apply"
  needs), or Create in a folder for a new one; otherwise what was learned is kept for the chat (as corrections are)
  and the result names who could record it, with the text to give them. Longer chains ("download, then copy to
  USB") stay sequence_query's; a skill may name them for the agent to run beside the timeline.
* **Two levels, three views**: detail spans (pairs, focus sessions, activity periods: start, end, label, lane, kind,
  activity) and activities rolled up from them (the characterisation assigns spans; an activity's spans following
  each other within the idle cap, across sources and hosts, merge into one interval keeping its spans and
  evidence). `view`: `activities` (one lane per day by default, per activity on request; turns characterisation
  on), `detail` (lanes by host or source), `both` (an activity row per day above the hosts' spans; on a dashboard,
  spans coloured by activity). Both tables written every run (`activities.csv`, `spans.csv`), so the view changes
  without reading the events again; the agent picks the view from the question, asks when unclear; a view too dense
  for one chart (a week's detail) is said, with a day or one activity suggested.
* **Skill template**: parameters for sources (default: ask), the user field, the level of detail (activities,
  detail, both) and an Event chains section.

**As built** (2026-11-24; TOOLS.md "`activity_timeline`"):

* **Sources** (`TimelineSourceChoice`): `sources` is optional: objects (with roles, as before; without, classified),
  index names, `all`, or `ask` (as omitted). Asked in a chat's form as decided; the user's words are matched to each
  supported index's name and documentation, a word that more than half the indexes have (e.g. "events") listing but
  not choosing them, and the matches are shown to confirm as a multi-choice. Over MCP with no form, all supported,
  said in `sources_chosen`. "One count per index" is a probe, not a count: the first 200 of the user's events in each
  automatic source (which also finds the element field, below); a text user field with none is tried again without
  its domain and in lower case, said as the source's `user_transform`; with still none, or with no user field, the
  index is listed in `left_out` with why (where more than one source was asked for).
* **The user field** (`TimelineFields`): the source's `user`, then `userField` (the skill's), then the AGENTS docs'
  `## Fields` (`InstructionRules.fields`: `user`, `host`, `application`/`process`, `object`, `element`/`event
  detail`, `action`, `event type`/`event code`, and since 2026-11-24 `person`/`person id`;
  several fields a line, the first an index has used; the most
  specific doc winning), then the bundled conventions' `field_map` (`EventSource/User/Id`; `EventSource/Device/
  HostName` for the host, `EventDetail/*/Action`, `EventDetail/TypeId`), then the first of the index's fields its
  documentation names on a line about the user, then asked (one chat form for every index left, each a choice of its
  keyword fields or leaving it out). Each source's field and where it came from are in the result.
  `propose_instructions` points out a `## Fields` line with an unknown key, or naming no field of the data sources in
  the folder the user can Use (`IndexFieldNames`; so it now declares Use).
* **Classification** (`TimelineClassification`): a source with roles is read by them alone, as before (the
  override); one without is read whole for the user and classified per event: its Events XML (`TimelineEventXml`, the
  segment reading `fetch_events` does, factored into `EventSegments`; View Data checked, read audited as streams
  viewed), up to `timelineMaxXmlEvents` (50,000) in time order, the rest by the index's fields with a narrower
  period asked for; `EventXmlClassifier` takes the EventDetail element (its first child that isn't TypeId,
  Description, Classification or Purpose), its Action, the TypeId, every leaf under the element as a key by its path,
  the object (Title, Subject, URL, Path, Name, the first found), the application (a Process's Command's last part)
  and the host (the index's, else the XML's). Where the XML is gone or there is none: the index's element field
  (given, AGENTS, else the probe's keyword field of which 90% of values are EventDetail elements) with its Action
  field (given, AGENTS, convention); else the source's own codes (`EventCodes`: given, AGENTS, convention field; up to
  100 codes in one side call, roles active, idle, focus (since 2026-11-25), open, close, action or ignore checked in
  code; confirmed in a chat form and kept per index in the user's workspace, else the chat's; over MCP used
  unconfirmed and not kept; with no model, actions named by their code). A skill's Event chains roles and the call's `typeRoles` override a type's
  role, `ignore` leaving its events out (counted). The catalogue route (a build record's event types) is not built:
  an index's build record isn't reachable from `stroom-ai-impl`; the side call stands in for it.
* **Spans** (`TimelineSpans`): pairs in order (the skill's, the call's `pairs`, the schema's, those inferred), each
  event used by the first that takes it; the schema's: Process Execute and Startup to Terminate and Shutdown by
  ProcessId (else Command), Authenticate Logon to Logoff ("logged on") and ScreenLock to ScreenUnlock ("locked") by
  the host; a start with no end runs to the lane's first gap past the cap (or an idle start, or the period's end),
  marked; `unpaired_start` and `unpaired_end` flagged only for a pair of actions (opens, closes and idle bounds are
  flagged by the sessions already). A pair's start and end, and actions in its span with its label, are the pair's.
  Activity periods as decided, a period ending at the next action where the label changes, at its last action past
  the cap, or at an idle start on its host; a lone action is a marker. The daily totals and the result's active time
  include activity periods (not pairs, which overlap the rest).
* **Inference** (`PairInference`), per source: the 40 commonest types with 2 or more events, each pair of them over
  the key paths 80% of both hold, and the lane alone; a key alternates if its events run A, B, A, B... from an A, each
  B within 24 hours; clear at 90% of keys, counts within 0.8 of each other, and 3 keys (or 3 spans of one key);
  borderline at 50% and 2 keys, or clear but lopsided; a type in one pair at most, the best first; types already in a
  pair (by TypeId, or element and Action) left out.
* **Views**: `view` (default `detail`) and `lanes` (`day` or `activity`; `host` or `source`); `spans.csv` (span,
  start, end, label, lane, kind, activity, activity_label, host, source, events, how, uncertain) and `activities.csv`
  (activity, activity_label, day, start, end, active_minutes, spans, lanes, evidence; an activity's spans within the
  idle cap merged, split at midnight in the user's zone; header only when not characterised) written every run;
  `activities.csv` was each session's activity, now `spans.csv`'s activity column. The result's `view` gives the
  gantt_chart arguments of each chart and `too_dense` past gantt_chart's 200 bars or 20 lanes, with a day or one
  activity suggested. `sessions.csv` is unchanged; `actions.csv`'s session names a span too (by `activity` or
  `pair`); `events.csv` adds `type` and `classified_by`.
* **Learning** (`TimelineLearning`, `EventChains`): `skill` names the skill in use (the readable one nearest the
  chat's context); its `## Event chains` lines (`- <index>: pair <start> -> <end> by <key> label <path>`, `-
  <index>: <type> is <role>`) are applied. Learned: the clear inferred pairs, the call's pairs and `typeRoles` the
  skill lacks. With Edit on its doc, the skill with the lines added is written as a draft and `propose_skill
  action=propose doc=... draft=...` offered; with no skill, a new one from the template where the user can create a
  Documentation doc in a context folder or a source index's folder; otherwise kept for the chat (`event-chains.md`)
  and the result says someone with Edit on the doc (its owner, or an administrator) could record it (names aren't
  looked up). Borderline pairs listed to confirm, never recorded unasked. `check_skill` checks each line is an entry
  of a usable index and, by `TimelineChainCheck`, against the index's last 7 days (any user, 5,000 events, their XML):
  types seen, the key held, still alternating (90%) per user and host.
* **Also**: the template has `sources` (default ask), `user_field`, `detail` (default both) and an Event chains
  section; `esql_query`'s (every tool's) `timeFrom`/`timeTo` take an ISO 8601 duration as that long before now
  (`StroomQlDatePoints.timeInZone`).
* **Tests**: JUnit `TestEventXmlClassifier`, `TestPairInference`, `TestTimelineSpans`, `TestEventChains`,
  `TestEventCodes`, `TestTimelineFields`, `TestTimelineSourceChoice`, `TestActivityTimelineAnySource` (XML
  classification, the user and time the index's, the fallbacks, inferred pairs, the skill offer with and without
  Edit, the views, the forms, the transforms tried), fail-first `TestActivityTimelineTool`'s proxy-only user (chat
  190) and the duration in `TestStroomQlDatePoints`/`TestEsqlQueryTool`; `TestInstructionRules`, `TestSkillChecks`;
  e2e `TestE2eActivityTimelineAnySource` on the generator's `any-source.csv` written as an Events stream and an
  index; eval case 78 (the proxy-only user's activity periods, by the index's element field).

**Added for insider risk** (2026-11-24; see
[Insider risk](#insider-risk-patterns-anomalies-and-a-record-per-person-built-2026-11-24); TOOLS.md
"`activity_timeline`", "`sequence_query`"):

* **By person id or logon ids** (`PersonScope`): `person`, `logonIds` and `personField` beside `entity`, which is no
  longer required (alone, it keeps the old retry without the domain and in lower case). Each index's person field
  as the user field is found (the call or skill, the AGENTS doc's `## Fields` `person:`, convention `user.id`); an
  index without one is read by the logon ids. The result says `by` per source, `accounts` (events per logon id),
  `other_accounts` (other accounts of the person aren't included unless named), and, for a source where none of the
  ids matched, the close variants its index holds in `left_out`'s text, offered, never merged. A source given with
  `roles` is read by logon ids only, and refused with only `person`. `sequence_query` takes the same arguments
  (and `userField`): each step that isn't `keysOnly`, and `until`, gets an `IN` condition on its doc's person field,
  else its user field; a doc that can't be restricted is refused; the result's `scope` says how each was. Variants
  are offered only by the timeline.
* **The empty window** (`none_in_period`): where no source has the user's events in the period, each source's first
  and last events and count overall, from one ES|QL `MIN`/`MAX`/`COUNT`, in the result and in the "No source
  holds ..." refusal, so the agent can move the window rather than conclude there was no activity.
* **The Network object** (`EventXmlClassifier.TO_DESTINATION`): a Network event's object is its destination's
  HostName, else its IPAddress; Send and Receive keep a more telling leaf (a subject, a URL) first, then the
  destination; a Source or Destination device's name is never otherwise the object.
* **Wider correlation keys**: every leaf of the event (under the element by its path below it, a `Data` entry by
  its name as `Data[SessionId]`, `Open/Data[Category]`; the EventSource's and EventDetail's other leaves by their
  whole paths), plus the index's fields returned with the event (`Classified.withKeys`); never the time, user or
  type. Inference keeps only paths some value of which both types hold and that the lane doesn't fix
  (`PairInference.informative`).
* **Spans bounded by a key** (`KeySpans`, kind `key`): first to last event sharing a value, split at the idle cap
  across all sources, taking no events from other spans, out of the daily totals. Automatic only for session-like
  keys (held by 2 or more types, repeating on 3 or more values, saying more than the lane, 80% of values in one
  stretch, not a used pair's key): automatic domain or application spans flooded the charts, so those are a
  source's `spanBy` (labelled by the value; found keys "SessionId 8614").
* **Pair and key spans in activities**: a pair span that isn't session-level (session-level: started or ended by an
  Authenticate action making the user active or idle) and every key span is a characterisation item of its own
  (`p<n>`, `Span.itemId`), placed by terms or the model and rolled up in the activities.
* **Tests**: JUnit `TestPersonScope`, `TestTimelineFields`, `TestEventXmlClassifier`, `TestTimelineSpans`; e2e
  `TestE2eInsiderTimeline` on the insider dataset; eval cases 79 to 82.

**Fixed from chat 195** (2026-11-25; an endpoint index, `compare_activity` and a timeline dashboard; TOOLS.md
"`activity_timeline`", "`compare_activity`", "`propose_timeline_dashboard`"):

* **Side calls as the user**: every characterisation batch failed with "Attempt to elevate permissions without a
  current user": the batches run in parallel on worker threads, which carry no user, and reading the model's API
  key by name elevates the user's permissions. Fixed where the user is needed: `ChatModelSideCalls` captures the
  run's user on the tool's thread and makes each call as them, whichever thread asks, so every parallel caller
  (characterisation's batches; `compare_activity`'s category classification is sequential on the tool's thread) is
  covered. The other pools making model calls build the model first (`TableSummariserImpl`) or already run as the
  user (`IndexAggregates`, `KeyStreamSequence`, `ConfigPropertiesTool`).
* **Honest summary lines**: the first line counts spans of every kind and their hosts, focus sessions a part
  (`313 span(s) on 1 host(s) (0 focus session(s), 246 pair span(s), 67 activity period(s))`, not "0 session(s)
  on 0 host(s)"); the items line says how many were placed in code, reused, sent to the model and classified, and
  not classified as their calls failed, with why (`ActivityCharacterisation.Counts`).
* **A person id alone**: where an index has no person field but a user field, the refusal says to call again with
  `logonIds: ["<person>"]` if the value is a logon id; it isn't taken as one unasked.
* **The dashboard's chart draws its own table**: it drew the table a click on it filters, so a click narrowed its
  own data and axis with no way back. It now draws an unfiltered table of the same query in a hidden tab behind it;
  the visible table keeps the filter. Both adapters already cleared a selection on a click of the selected bar or
  the background.
* **What happened**: an `action` column in `spans.csv` (a pair's two types as one action, the source's TypeIds
  where it has them, else the schema's element and Action; an activity period's or key span's types with counts; a
  focus session's kinds) and `actions` in `activities.csv`; labels lead with it (`Focus-Window · Forecast
  FY27.xlsx`: a middle dot, as a chat gantt takes out colons and commas); the dashboard chart's tooltip gives it
  with the event count (a new optional `detail` role of the `timeline` kind, a computed column of the chart's own
  table).
* **No roles given** (eval case 77 on Haiku and Sonnet, the likely cause of chat 195's "0 session(s)" too): nothing
  could be a focus without roles (the roles of event codes, `typeRoles` and Event chains had none), and an
  automatic source dropped the call's `process`, `title`, `window` and `text` fields, so focus sessions had no
  application and active time went by window title. Now `focus` is a role there (the codes' side call told what it
  means: attention moved to something, a window, tab, application or control, held until the next focus on that host;
  its loss is ignore; decided by the user 2026-11-27, kept for its shape, not the endpoint example it came from), an
  automatic source keeps those fields, and
  no pair or key span is inferred from a focus (the sessions' events). Not done: an XML source's own TypeIds (chat
  195's `Focus-Window`) aren't asked of the model as an index's codes are, so its focus is still an inferred pair
  unless a skill's Event chains or `typeRoles` say `focus` (a design question for the lead). The user going idle or
  coming back is kept for inference: a vendor's connect and disconnect are a session's pair (the insider VPN).
* **Lane titles** (`TimelineLaneTitles`): the host field's description (as `describe_data_source` gives it), else
  its name; `Source`; `Day (<zone>)`; `Activity`. In the gantt calls' titles (a gantt has no lane axis), the
  snapshot, and the dashboard's lane axis, tooltip and table column header.
* **Tests**: JUnit `TestChatModelSideCalls` (a thread-local security context, calls from worker threads),
  `TestActivityCharacterisation`, `TestPersonScope`, `TestTimelineSpans`, `TestTimelineLaneTitles`,
  `TestTimelineDashboardConfig`, `TestEChartsTemplate`; e2e `TestAskStroomAiActivityTimeline` (one-item batches in
  parallel with the real security context, fail-first: every item unclear before the fix; the dashboard's chart
  table), `TestE2eInsiderTimeline`, `TestE2eActivityTimelineAnySource`.

#### 3. Charts of derived results: in the chat, or a dashboard (the user's choice)

**Built 2026-11-23, gantt only** (the chat route): `gantt_chart` (dashboards group, chat only; `GanttChartTool`,
`GanttCharts`) writes the block from a workspace table; the parser is `stroom.ai.shared.MermaidGanttParser`; the
chat draws it with `AiMermaidCharts` and `AiGanttChart` (`stroom.ai.client`), styled in `ask-stroom-ai.css`.
TOOLS.md (`gantt_chart`) has the block's layout, escaping, folding and the subset. As built, beyond the text below:
the labels kept are those with the most time and, up to half of them, labels of markers by their rows (markers
have no time, so would otherwise always be "Other"); at most 20 lanes and 200 bars and markers (the shortest bars
left out first, then the latest markers); the chat packs a section's tasks into as few rows as don't overlap (as
Mermaid's compact display), where other apps give each task a row of its own; each bar has an SVG `title` tooltip
(text only, so cheap now). The examples are checked by a port of Mermaid's gantt lexer rules, as there is no
Mermaid offline. The dashboard route for derived rows (a CSV Data Connection) was deferred by the user earlier on
2026-11-24, then asked for and built the same day: see "The dashboard route, as built" below.

Decided with the product owner (2026-11-23): a small set of charts drawn in the chat, from a workspace table, with
nothing created beforehand; or a dashboard, for what the chat's charts can't show or when the user wants one. Which,
is the user's choice.

* **The choice**: where the chart the user asks for is one the chat draws (a timeline, a pie, bars or lines over
  time), both are offered: shown in the chat, or a dashboard. Where it is one the chat doesn't draw (a heat map, a
  network, a map, anything outside the subset below), only the dashboard is offered: never a chat chart that
  approximates it. The tool says which kinds it draws, so the choice is made from that, not the model's guess.
* **In the chat, Mermaid written by a tool**: a tool turns a workspace table into a ```` ```mermaid ```` block of a
  small fixed subset, the same layout every time, every value from the data escaped (Mermaid's `:`, `;`, `#`,
  quotes, line breaks), never `click`, callbacks or `%%{init}%%`; the model places the block in its reply or a
  document, never writes chart code. Large inputs are folded to stay readable (consecutive sessions of one
  application merged, intervals under a minimum length left out, the top N kept and the rest as "Other", one section
  a day), saying what was folded and linking the whole table. Times in the user's time zone, named in the title.
* **The subset: `gantt` only, for timelines** (decided 2026-11-23): `title`, `dateFormat`, `axisFormat`, `section`,
  task lines (a timeline's sessions by host, day or activity; zero-length tasks as markers). Later candidates: `pie`,
  `xychart-beta` (Mermaid's bar and line chart, still marked beta: its keyword may change and older renderers lack
  it) and `timeline`. Standard Mermaid, so the Markdown
  renders the same in other apps (GitHub, GitLab, VS Code, Obsidian; Confluence and Notion with plugins) and can be
  shared as it is.
* **Drawn by Stroom's own SVG renderer**, not the Mermaid library: the client parses only the subset and draws SVG
  (as the chat overview, `AiChatOverview`, is drawn), themed by Stroom's light and dark CSS, its text selectable;
  a block outside the subset (one the model wrote itself, say) is shown as code, never run: no third-party script, no
  sandbox needed, no new dependency. SVG rather than canvas: crisp, selectable, themeable, saved as an image; the
  folding keeps shapes far below where canvas would pay.
* **One grammar at both ends**: the parser in `stroom-core-shared` (GWT and the server alike); the tool checks every
  block it writes parses under it (round trip), JUnit tests pin the subset and hostile labels, and a set of example
  blocks is checked against Mermaid's own grammar so other apps render them the same.
* **Where it renders: the chat only** (decided 2026-11-23): the chat's own presenter (`stroom.ai.client`) replaces
  each rendered `mermaid` code block with the SVG after the shared `MarkdownConverter` has turned the reply to HTML,
  so no shared code changes. Not in Documentation docs (their tab's `MarkdownPreviewPresenter` is shared by every
  document type): a ```` ```mermaid ```` block there stays a code block. The GWT work is in `stroom.ai.client`, the
  parser in `stroom-core-shared`'s `stroom.ai.shared`.
* **Not built**: pan; hover was built after (tooltips and the hierarchy, below), as was zoom.
* **Zoom and maximise, as built (2026-11-23)**: in the chat only, no change to the tool, its block or the parser. A
  drag across the plot or axis (a band while dragging, Escape cancels, under 5 px a click) redraws the chart at the
  span (bars cut to it, tasks outside left out, lanes and legend kept, ticks for the span with a finer format when
  the block's would repeat), nested zooms narrowing further; "Reset zoom" or a double-click goes back to the whole
  period; "Maximise" opens a resizable Stroom dialog (`ShowPopupEvent`, `AiGanttPopupPresenter`) drawn at its
  width, zoomable the same way. The maths are plain Java (`AiGanttZoom`, `AiGanttChart`); the chart's element keeps
  its block's text (escaped) and span as attributes and is redrawn from them, so its state goes with it when an
  answer is re-rendered; the handlers are delegated from the conversation (and the dialog's panel), never bound to a
  chart, and a drag's page-wide preview handler lives only from mouse down to mouse up (`AiGanttInteraction`). A
  wider-than-the-chat zoomed chart with pinned lane labels was left out: Maximise gives the room instead.
* **Tooltips and the hierarchy, as built (2026-11-28, chat 197)**: a bar's, marker's or bar end's tooltip is
  Stroom's own HTML tooltip (`TooltipPresenter`, shown without taking the focus; `AiGanttTooltip`,
  `AiGanttTooltips`), not an SVG `title`: the name in bold by a swatch of its colour, then at most five short lines
  (When, Lasted; for a span with children About, Events and Contains, its first three children's names; for any
  other the events it starts and ends at and what they were of, then About). `gantt_chart` carries this as
  `%% about <text> | <events> | <start detail> | <end detail>` (from a table's description/reason/how, events,
  start_detail and end_detail columns, at most 300 characters), and the timeline's levels table gained
  `start_detail` and `end_detail`. In a chart with levels, pointing at a span puts it in focus (its parent and
  children outlined dotted and joined to it by dotted connectors, the rest faded); a click pins that until clicked
  again or Escape (the legend still picks a name out); "Show links" draws every child-to-parent connector of the
  levels shown. A legend item cut short shows its whole name in the same tooltip, also when reached with Tab. Not
  yet: cut-short lane labels keep their SVG `title`.
* **Charts by marker, as built (2026-11-28, chat 197)**: the agent no longer retypes a chart (46,000 characters there,
  most of the answer's time): gantt_chart and activity_timeline's ready chart keep the block with the tool result
  (`ToolResultRecord.charts`, by a content hash id) and give the agent `[chart:<id>]` to place; the chat expands each
  marker before rendering (`AiChartMarkers`), from the TOOL_RESULT messages it already has; the e2e week's ready chart
  went from 5,569 characters to 20. A ready chart that fails to draw or read back, for any reason, is dropped, not
  the call (2026-12-01): the result gives its gantt_chart arguments, and gantt_chart says why.
* **Reruns read less, and a useful default period (2026-11-28, chat 197)**: each event's Events XML facts (its
  classification and its values at the paths any step reads; never the XML itself) are kept with the chat in
  `<timeline folder>/events-xml-cache.jsonl` by StreamId:EventId (`TimelineXmlCache`, `EventXmlFacts`), so a rerun or
  a longer period reads the XML only of events not seen before; the file names a digest of the classifying code, so
  a change rereads everything; at most 25,000 events and 4 MiB (the user's choice), least recently used dropped; kept only where the
  user may view data (a cached fact is used only for an event the run's search returned, which already checks the
  stream). With no period given, the last 7 days; where those hold none of the person's events and a source has
  them at other times, the 7 days to their latest event, said (`time.note`); a period the call or an attached table
  names is never moved. The joins guide says activity_timeline asks for its sources and finds its period itself.
* **The chat's timeline chart, accurate and usable (2026-11-28, chat 197)**: each piece of an activity (split at
  midnight or by the idle cap) has its own id in `activity-levels.csv` (`a1`, `a1_2`, ...; a minor part's marker
  `a1_m1`), a finer row's parent the piece covering its start (the `activity` column keeps `a1`); new columns `kind`,
  `description` (the model's reason, else how it was made in plain words, e.g. "Grouped in code: spans sharing X")
  and `active_minutes`; the block carries `%% level n | parent | kind` and an active-seconds part in `%% about`, and
  a task with no level is the deepest level, never an activity. Lanes by day are drawn on the time of day
  (00:00-24:00), a span past midnight shown in both days' lanes; the axis has times nearest the plot and each date
  once below, its ticks adapting to the span shown; colours By relation (each span as its level-1 activity, the
  default) or By kind, stable across levels and zooms, the legend listing only what the zoom and level show; rows
  packed so a parent is above its children and each family stays in adjacent rows; hover, pin, pick-out and Show
  links change classes only (connectors drawn once, hidden until shown), redrawing only on zoom, detail, colour or
  resize; the time under the pointer (guide line and label) and at a dragged band's edges; a Detail drop-down
  (Activities / Themes / Full detail) and a Colours drop-down in the toolbar, and a "?" button showing the help that
  was inline; "Lasted" with active time ("7 h 9 min, 42 min active"). Known gap: a theme whose activity has no
  piece on its day still links across lanes.
* **Lanes asked where the default collapses (decided by the user 2026-11-28, chat 197)**: where the detail view's
  default lanes (by host) are one lane, or one holding at least 90% of the spans, and the call names no lanes, the
  chat's form asks how to lay them out (with the model effort in one form where both are asked, else a form of its
  own; `TimelineLaneAdvice`): the recommendation first and the default (account where the person has linked
  accounts, else the candidate covering the most events, at least half), then the other fitting candidates,
  combined, and keep host, each with its counts; declined, host stays. Host stays the default even with linked
  accounts. Every result names the recommended lanes (`view.lanes.said`, `recommended`), e.g. "Lanes by host (1
  lane). Recommended: application (4 values, 98% of events)". Nothing is asked where nothing fits better than host
  (the user confirmed both rules).
* **Lanes by account show the logon account (decided by the user 2026-11-28, from the headless review)**: a source read
  by logon id gives the account each event was matched on; a source read by person id gives each event its account
  field's value (the user field found as for a logon source: the call's `userField`, an AGENTS `## Fields` `user:`
  line, plans, conventions such as `user.name`), fetched in the same scan, so each account carrying the person id (an
  admin one too) is a lane of its own; the person key still decides what is read. With no account field, its events
  show the person id and the result's lane notes say so. Account is recommended where there are several accounts,
  linked or a person-read source's logon accounts.
* **Promotion's backfill date in the user's zone; CEF times as UTC (decided by the user 2026-11-28)**: a date the user
  gives for a new version's filter is a day in their Stroom time zone preference: the filter reads streams created
  from their midnight, held as an exact time; the question and the result name the zone (`reads_from` with its
  offset, `reads_from_time_zone`); over MCP, or where the preference can't be read, UTC with the usual note. A CEF
  time without an offset is read as UTC on every node, by the drafted XSLT (`cef:ms`, `adjust-dateTime-to-timezone`
  to PT0H) and by the tool's checks alike; the docs table and the cef guide say so. Existing promoted CEF XSLTs keep
  their code until drafted again.
* **`## Characterise` (decided by the user 2026-11-28: no field-specific logic in the tool)**: a skill's (run with
  `skill`) or an AGENTS doc's section says how a site's fields are used when characterising, applied only to what the
  model is given and to the text signatures, never the timeline's tables or evidence (`CharacterisePolicy`,
  `CharacteriseView`): `- use: <fields>` (the only fields given), `- ignore: <fields>` (never given; over use),
  `- transform <field>: <op>; ...` from a fixed set of generic operations (`query names only`, `mask tokens [n]`
  (default 24), `cut middle <n>`, `lowercase`, `replace /regex/ with text`, bounded and checked), and
  `- by event type <type>: <role> <field>, ...` (application, title, object, text; the field fetched with the
  events). The most specific AGENTS doc's line of each kind is used and a running skill's line of that kind
  overrides it. The characterisation's notes name the lines that shaped it, any left out, and any field no source
  has or reads; check_skill and check_agents_doc check them. With no section, characterising is unchanged (checked
  equal).
  `ignore` lines are joined, not overridden: a field any applying AGENTS doc ignores stays ignored whatever a skill
  says (a skill adds to the list, never takes from it). A `by event type` line may give an `action <field>` role: the
  verb that type's event labels lead with. A `transform` line also changes the event and span labels (decided by
  the user 2026-11-29: a site fixes its own words, still no verb table): it applies to a part read from the field it
  names (a `by event type` field, the source's role field, its element, Action or event type field, or an Events XML
  Action by `EventDetail/<element>/Action`, else `EventDetail/*/Action`); `use`/`ignore` never hide a label part, a
  part a transform blanks gives way to the next, and the model's kind and an XML element are left as read. Raw
  columns (`kind`, the fields) stay raw; a span's grouping key is unchanged.
* **Spans read as activities, events as actions (decided by the user 2026-11-28)**: every span phrase the model gives
  (activity names, run and chain descriptions and their parts) is an activity phrase: a verb phrase in sentence case,
  no tense, no full stop ("Review Q3 board report", "Browse real-estate websites"), checked lightly (a capital first,
  a trailing full stop dropped; a tense kept, not refused). Each event is labelled in the imperative in code, with no
  model call and no verb table (`EventLabels`): its action (an `action` role's field, else its Events Action, else
  its element, kind, TypeId or role) and what it acted on (its title, else object, text or application; `by event
  type` roles' values where given, each with its field's Characterise transform; cut from the middle past 60 characters), e.g. "View Q3 board report",
  "Execute OUTLOOK.EXE"; shown in `actions.csv` and `events.csv` (`label`), a finest span's `start_detail` /
  `end_detail` and a run's event markers. A base span's shown label is made from its events: its commonest actions
  (at most two, `/` between, `/…` past them), its commonest thing (else its own label) and its count ("View/Download
  Finance portal (5 events)", at most 80 characters); a pair whose rule gives text keeps it ("logged on"). Lanes,
  grouping keys and what the model is given are unchanged. A focus (where attention was, not something done) leads
  a span's label only where the span has nothing else done. EventCodes asks an action's kind as a verb phrase
  ("download file"), so code-classified events read as actions too; periods (states) keep noun phrases.
* **Parked label decisions (decided by the user 2026-11-29)**: an event's action is a `by event type` action
  field's value, else the model's kind (an event code classified by the model, a verb phrase such as "Download
  file"), else its Events Action, element, kind, TypeId or role; a kind derived in code from the schema is never the
  model's, so schema-routed events still lead with their Events Action ("ScreenLock", "Logon"). Themes grouped in
  code by a shared value (spans merged by a document, domain, category or terms; a run of one repeated text; a span
  bounded by a key) are named in the activities' existing naming call as activity phrases (at most 30, most events
  first, ids `theme <id>`, no call of their own); a key span shows "<name> (N events)" with its grouping key
  unchanged, and without naming (Quick, budget spent, unreadable answer) they keep the shared value. The period
  roles' `by <field>, <field>` key syntax is a fact in the joins guide, not the `typeRoles` description (eval case
  113; avoid tool bloat). The dashboard timeline colours by `activity_label` or `kind`, never a label with a count,
  so it needed no change.
* **Eval follow-ups (decided by the user 2026-11-29)**: case 114 (Haiku gave only a user field, so no site spans or
  themes formed and nothing said why): a characterised source with no object or title field, and none from the
  Events XML, gets a note naming up to three likely fields (name hints first, then the index's keyword or text
  fields nothing else takes; no field-name lists); not on detail-only runs, where nothing groups by object. Case
  123: find_skills' arguments are no longer scored; the skill must be found and its steps run for the user. Case 129
  asks how to list, find and run skills; the skills guide names the chat's `/skills [words]`, the `/skill:` picker
  and `/skill:<name> name=value`.
* **Second Haiku eval follow-ups (decided by the user 2026-11-29)**: Haiku opens no guides, so one-clause pointers sit
  where it looks: `typeRoles` says a period role may end `by <field>, <field>` (its key fields; the joins guide), and
  the chat's `## Skills` list names `/skills [words]`, `/skill:` and `/skill:<name> name=value` (chat only, never the
  /mcp server instructions). A logon id given in the call that an `## Accounts` line or the identity source would
  link to the person (the first id given) is still one of their other accounts: decided, reported and labelled as
  linked (its lane, the line or source that links it), and in compare_activity compared against its own baseline;
  ids nothing would link stay their own, as does one the user said isn't theirs (cases 124, 125). The eval's
  simulated user sees the agent's replies before a form (case 126). A span's `start_detail`/`end_detail` name the
  event its start/end ref names (an activity span ends at the event after its own, e.g. a lock), else its own
  first/last event's (found by the headless checks).
  Gantt bars shown as Other (labels past the top 8) are never merged: each keeps its own time, so a lane's day
  isn't one grey bar; bars of one real label still merge (decided by the user 2026-11-29: middle-cut labels tell
  more applications apart, so more fall into Other, and merged they hid the lane's structure). compare_activity's
  given linked ids on their own baseline: kept. A lock pair span stays undrawn; the span before it ends with the
  lock's label.
* **Third Haiku eval follow-ups (decided by the user 2026-11-29)**: a side call's answer whose JSON the model gave
  escaped (`{\"answers\": ...}`), or as a JSON string holding it, is read as the JSON it holds (`SideCallAnswers.json`,
  every side-call reader; case 115, where the runs fell back to code). Eval scoring: the sources form answered "All
  supported data sources" counts as offering every Elastic Index of the case holding documents, where the form said
  as many were supported (case 117; the form unchanged). Case 122 is scored like 123: the skill found and its steps
  run for the user, not find_skills' arguments.
* **Browser time zone on edits (chat 197, 2026-11-29)**: the chat's browser sends its time zone with every
  question, attachment, resume, edit and Ask again (`EditAiMessageRequest.localZoneId`, added after chat 197's edited
  first question ran its tools in UTC "as the user's time zone isn't known here"), and the node keeps the last one
  for the chat in memory. A run carried on after a form or approval uses the zone kept for the chat; after a node
  restart with no new question it doesn't know it, so Local times are in UTC and the result says so.
  Since (decided by the user 2026-11-29: kept with the chat, not the server's zone) the zone is saved with the chat
  (`ai_chat.browser_zone`, V07_14_00_007) and held in memory on the node, so a run carried on after a restart (from
  a form or approval answer, which send no zone) still uses it; only a chat whose browser never sent one, or an MCP
  client, falls back to UTC with a note.
* **Chat 197 chart notes (decided by the user 2026-11-29)**:
  * The axis never shows 24:00 (midnight is 00:00, the pointer label giving the next day's date); across midnights
    each midnight tick has its date under it, zoomed too.
  * `lanes: combined` (one lane) applies to both views: the activities chart is one continuous lane with no day
    sections (`gantt_chart` `lane: none`, one lane "All", where the table has no column of that name).
  * Labels: an activity's naming entry lists its themes (`contains`), named in the one naming call for what covers
    them; without model names, themes read `<actions> <shared> (N events)` (`EventLabels.theme`) and activities list
    their main children, most events first ("Build agent, Run tests +2", `CodeLabels`); the `about` line says when
    the model named none. Chat 197's file-path activities came from an unreadable naming answer.
  * A chart's title ends with its range of time and zone offset, `(YYYY-MM-DD HH:mm – YYYY-MM-DD HH:mm (UTC|GMT
    ±HH:MM[ / ±HH:MM]))`, shown on the notes line (12 px, 4 px below the title); the block names its table with
    `%% table <path>`.
  * Tooltips: "From" and "To" rows, "Duration" with the active time in brackets, "Made of: N events" a link opening
    a scrollable table of the bar's events (time UTC, event, type, host, account, object, a link to each event;
    `POST /askStroomAi/v1/getSpanEvents`, the chat's owner only, its workspace's files, first 500), the start/end
    lines only where no linked event says them, a copy button on a pinned tooltip's label. A hover tooltip sits above
    or below the hovered row, where more of the chart is free, 85% opaque and letting the pointer through; a pinned
    one is opaque; clicking the chart's empty area unpins it. `events.csv` gains `account`.
  * Children are shaded in their parent's colour (`ai-gantt-shade-1..3`), packed under it; pointing outlines the
    family. The toolbar's selects, buttons and help button share one height (22 px), the help button square.
  * Built (2026-11-30): a theme's level-1 rows (and periods' bands) are cut where the chart's lanes are
    (`TimelineTables.Cut`): at midnight in day lanes, at Monday 00:00 in week lanes (past 7 days), nowhere in one
    continuous lane (lanes combined, or by theme), so a bar crossing midnight there is one bar. Dashboards follow the
    chat's chart (decided by the user 2026-11-29): the levels laned by `day` up to 7 days, by `week` past that
    (titled `Week (<zone>)`), by `theme_label`, or with no lane column where the lanes are combined; the Data
    Connection's columns are unchanged and older dashboards are left as they are. A timeline with no tasks (levels
    1 and 3 in levels.csv) is written by gantt_chart with its levels closed up (1 and 2), so its Detail drop-down
    reads Themes / Activities and the help says "Themes or Activities". Flaky tests: a timeline test answers a form
    only while its run waits for it; three timing limits loosened (decided by the user 2026-11-29).
* **Levels renamed (decided by the user 2026-11-29: "Themes sounds broader than Activities, but is more detailed")**:
  from the broadest, the timeline's levels are **Themes** (was Activities, level 1), **Activities** (was Themes: the
  thematic spans and runs, level 2) and **Actions** (was Full detail, the finest spans). Older text in this document
  uses the old names; read them through this mapping. Old argument values stay accepted.
  * `view`: `activities` -> `levels`, `detail` -> `actions`, `both` unchanged. `lanes`: `activity` -> `theme` (lane
    title "Theme"). propose_timeline_dashboard `table`: `activities` -> `levels`.
  * Files: `activities.csv` -> `themes.csv`, `activity-levels.csv` -> `levels.csv`, `activity-items.csv` ->
    `theme-items.csv`, `themes-cache.json` -> `merged-cache.json` (the old cache read where the new is absent; a
    run deletes old-named tables from its folder). `spans.csv` and its `span` column stay (joins and skills use
    `groupBy span`; `actions.csv` already names the events-as-actions table).
  * Columns: `activity`/`activity_label` -> `theme`/`theme_label` (themes, levels, spans, sessions, events tables);
    events.csv membership `span, merged, theme, periods`. levels.csv kinds: level 1 `activity` -> `theme`, level 2
    `theme` -> `merged`. No column is called `activity` in this release, so an old skill's `groupBy activity` can't
    silently change meaning; check_skill's `old_timeline_name` flags old view/lanes/table values, file names,
    `activity_label` and `activity` as a timeline column, fixed by the new name.
  * Result keys: `characterisation.activities` -> `themes`, `sessions_in_no_activity` -> `sessions_in_no_theme`,
    `in_an_activity` -> `in_a_theme`, `left_to_code.theme_questions` -> `activity_questions`,
    `levels.thematic_spans_and_runs` -> `levels.activities`, `files.activities` -> `files.themes`.
  * Dashboards: new Data Connections end "(levels)" and colour and lane by `theme_label`; one with older columns is
    left for its dashboards and a new one written beside it; the button refuses an older table.
  * Unchanged: side-call prompts and their answer keys (internal; rewording would change cache keys), internal Java
    names (ActivityCharacterisation, ThematicSpans, Kind.ACTIVITY), the server instructions.
* **Four tiers (decided by the user 2026-11-29, replacing the rename above)**: from the broadest, **Themes** (level 1),
  **Tasks** (level 2: thematic groups and runs), **Activities** (level 3: the finest spans, each with a start and end:
  focus sessions, pairs, activity periods, key spans) and **Events** (one per Events XML document: the chart's
  markers and a bar's events dialog, titled "Events of <bar>"). "Actions" was dropped: it reads as a single act,
  which an event is. `view`: `levels | spans | both` (default `spans`); `activities` still reads as `levels`,
  `actions` and `detail` as `spans`, so no value changes meaning. events.csv membership `span, task, theme, periods`
  (`merged` read from older tables); levels.csv level-2 kind `task`. Result keys `levels.tasks`,
  `left_to_code.task_questions`. check_skill also flags view `actions` (to `spans`) and `merged` (to `task`). Kind
  `activity`, "activity period" and "Activity (N events)" stay, matching tier 3. A period's rows carry
  `events_during` (the events in its time, as its events table lists them; a piece's in its own time) and its
  tooltip shows its start and end events, then "N events during it" linking to them. A code-labelled theme drawn in
  pieces (a bar per day) labels each piece by its own children, most events first; a named theme keeps its name on
  every piece. Old Data Connections are left for their dashboards; a within-day zoom keeps the date at its first
  tick.
  A piece with no children of its own is labelled from its own events, as an activity's bar is (decided by the user
  2026-11-29). A theme's pieces are one series: the block gives each level-1 bar a `%% series <theme label>` comment
  (from the levels table's `theme_label`), so the top-8 fold counts them as one label and the chat gives them one
  colour and one legend entry, each bar still showing its own piece label (per-piece labels alone had folded 85 of
  100 level-1 bars into Other); a block without it is coloured by name as before. Opening a bar's events from its
  pinned tooltip closes the tooltip and lets the bar go.
* **Chats 198 and 199 notes (decided by the user 2026-11-29)**:
  * `view` defaulted to `both` (chat 198's call gave none and drew spans only, no effort form, no Detail drop-down);
    since 2026-11-30 it defaults to `levels` (see "By action, levels by host, view default").
  * A timeline covers at most 30 days unless the user agrees in the tool's form ("This timeline would cover N days,
    more than the 30 a timeline covers unless you ask for more. Which period?": All N days (first – last day) / The
    30 days ending its last day / Cancel; reworded 2026-11-29 after chat 201's "Build it" read oddly); with no form to show, past 30 is refused and the most
    recent 30 offered; past 90 always refused, the most recent 90 offered (`TimelineWindow`). The result names the
    previous and next periods, the same length, the next never past now (`time.around`), for "previous period" /
    "next period"; the chart's help says so.
  * The levels chart has a row a day up to 7 days; past that a row a week, `Week of YYYY-MM-DD` (its Monday, the
    user's zone; a `week` column in levels.csv and themes.csv), drawn Monday to Monday with weekdays on the axis.
    Day rows read "Wed 28 Oct", week rows "Week of Mon 5 Oct"; the pointer label gives the whole date and time.
  * Tooltips: a click-pinned tooltip is placed as a hover one is, clear of the task's row (8 px at markers and bar
    ends, 4 px at bars); hover tooltips are 80% opaque through popup classes set from Java (no CSS `:has()`), pinned
    opaque. The events dialog and the maximised chart stay open when an event is opened from them.
  * The browser zone was never saved on a node: Guice made `ChatBrowserZones` just in time in the bootstrap
    injector, which has no `AiDao`, so its optional setter was skipped. It is bound in `BuiltInToolsModule` now; a
    test builds it in a child injector as Stroom does.
  * The run-description side call asks for parts only where the subject changes, not for the steps of one task
    (eval case 115: Haiku split export, zip and copy of one file in two).
  * An event opened from a chart's tooltip or a bar's events dialog opens in a data dialog over the chat, not a tab
    (decided by the user 2026-11-29: with the chat docked as a tab, opening the event's tab hid the chat, so its
    pinned tooltip or the events dialog closed at the click); links in an answer's text still open in tabs.
* **Event columns (decided by the user 2026-11-30)**: the events grid can show any column of the timeline's events.csv,
  not only Time, Event, Type, Host, Account and Object (still the defaults, in that order); columns a default always
  shows are left out (time, label, type, host, account, title), kind and object are columns of their own, other names
  made readable (`classified_by` "Classified by", `StreamId` "Stream Id", dotted paths as written). A Columns button
  beside the filter button ("Choose columns") opens a popup: a tick per column, listed in the events table's order
  whichever are shown (a tick never moves one; user 2026-12-01), and Reset to default (the six, default widths); at
  least one stays shown. Shown columns are ordered by dragging their headings, as a dashboard table's (MyDataGrid's
  move; asked for by the user 2026-12-01 in place of up/down); Open isn't movable and a column dropped after it goes
  last of those shown. Headings are told apart ignoring case, in the first one's case (user 2026-12-01): an events.csv
  column whose heading would read as a default's gets " (raw)" (numbered if taken), e.g. `object` "Object (raw)" beside
  Object (title, else object), `TIME` "Time (raw)"; one reading as an earlier other column's is numbered (`source`,
  `SOURCE`: "Source", "Source 2"); ids unchanged. Each cell has Stroom's hover copy icon (CopyTextCell), copying its
  value; Open has none. The dialog's title is "Events of <bar>" (no counts) and its note line holds only why there are
  no events or why times are in UTC, hidden when empty: the pager gives the counts (user 2026-12-01); a task's tooltip's
  Contains gives each child's count once (its name's own count dropped). The choice (shown columns in order, and the
  widths a resize gives) is kept in the browser's localStorage under `stroom.askStroomAi.eventColumns` for every chat; a
  saved column a timeline doesn't have is skipped but kept for others; a column never seen is hidden unless it is one of
  the six; blocked or unreadable storage gives the defaults silently. Any column is sorted, text-filtered and
  value-filtered by the server (by column id); a column hidden has its filters and sort cleared.
* **Events grid and lane drill-down (decided by the user 2026-11-29)**: a bar's events open in Stroom's paged grid (100
  a page, counts in the pager): Time (in the chart's zone: the user's own where it has the title's offsets
  at the events' times, else a single offset as it is, else UTC, said so), Event, Type, Host, Account, Object, Open;
  each column sorted from its heading's menu and filtered as a dashboard table's (contains text below its name; a
  list of its distinct values, at most 500, with counts, available first); paged, sorted and filtered by the server
  (`POST /askStroomAi/v1/getSpanEvents`, `getSpanEventValues`; the chat's owner only, its workspace's files; no
  500-row cap). Clicking a lane's label (or Enter on it) shows only that lane, its rows spread over the chart's
  height, bars up to 30 px, "Lane: <name>" on the notes line; it is part of the zoom (`data-gantt-lane`), so Reset
  zoom or a double-click shows every lane and the whole period again, and Maximise keeps it; clicking the label again
  shows every lane; its tooltip gives its full name and "Click to show only this lane".
* **Chat 200 review (decided by the user 2026-11-29)**:
  * The result lists each theme's own figures (active minutes and spans from its themes.csv rows, events from
    events.csv's theme column, first and last in the call's zone), the most active first, at most 15; the
    per-host-and-application table says it is not by theme (chat 200's answer had paired theme names with
    per-application minutes). themes.csv's minor-part markers have no active minutes.
  * `themes` / `tasks` (labels or ids; exact, else ignoring case, else refused listing them) redraw the last run's
    chart for only those from its saved tables, with no new scan or model calls, reused only where `timeline.json`
    names the same entity, period (where given) and sources (where named) and the run found themes; else refused
    ("Build it first"). It writes `levels-only-<ids>.csv` / `spans-only-<ids>.csv` beside the run's tables (a new run
    removes them) and draws with the timeline's own chart arguments (rows, levels, series, tooltips, links), so
    follow-ups like "show only software development" use it, not gantt_chart over the CSVs.
  * The table tool's result shows UTC instant cells (ISO 8601 ending Z, min/max of them too) in the call's zone,
    saying so once; files keep them as written.
  * The guide: a timeline's period is the one asked for; compared with all time it isn't partial.
* **Chat 201 (2026-11-29)**: a period with none of the user's events gives, after each source's first and last, the
  7, 30 and 90 days of their activity up to their last event across the sources (whole days in the call's zone, each
  exactly N days by TimelineWindow's count, so 30 asks no form), in the text and as `up_to_last_event`; "the last N
  days of their activity" end at their last event, not today (chat 201's agent counted back from today and got one
  day of activity). The events grid keeps each heading on one line (ellipsis, full name in its tooltip) and hides its
  filter row until the dashboard table's filter button in its toolbar shows it; hidden, filters still apply.
* **Timeline links and tooltips (asked for by the user 2026-11-30)**: links (Show links, or those of the task in
  focus) are solid, 1.5px (2.5px in focus), each in the colour of the span or marker it leads to (its colour class and
  shade, grey for Other; dimmed with it when a series is picked out), with an arrowhead there; they run at right
  angles: from the parent's nearer edge down (or up) to the child's row, then across into its start, along the gap
  between rows where the parent doesn't reach; a parent's markers in a lane are chained in time order, marker to
  marker, only the first linked to the parent; spans each keep their own link. Tooltips give From, To and At in full,
  each with its own offset in the chart's zone (e.g. `Sun 05 Apr 2026 01:30:00 GMT+11:00`; across a change of clocks,
  the user's zone's offset where it is one of the chart's), and no longer the about text (the model's naming reason
  stays in the tables). Contains lists one child a line, `Name (42 events)`, the first three then how many more; in
  the pinned tooltip each count links to that child's events. The pinned tooltip's From, To and At each have a copy
  button giving the time in UTC in Stroom's date format (`2026-04-04T14:30:00.000Z`, `DateUtil.DEFAULT_PATTERN`) for
  a dashboard expression (none where the offset isn't known), and the name's copy button sits just after its last
  word. Where the chart's zone has more than one offset over it (a change of clocks in its range or among its
  tasks' times), each task carries its start's and end's offsets from UTC as a last `%% offset <start> [<end>]`
  comment (one value where they are the same, a marker's always; none for a chart of one offset, whose title names
  it); tooltips then show each time with exactly its own offset, whatever the viewer's zone, and offer the UTC copy
  for every time (decided by the user 2026-11-30); older blocks fall back to the viewer's zone's offset where it is
  one of the chart's. With its offsets a task's times are exact: a bar whose end is after its start by UTC is
  valid however its clock times read (02:45 +11:00 to 02:30 +10:00 as the clocks go back is 45 minutes; 02:30 to
  02:30 an hour, a bar, not a marker), and is drawn from its start for that length, its tooltip's From and To each
  with its own offset and its duration by UTC (decided by the user 2026-11-30; before, such a bar failed the chart's
  read-back, and the IllegalStateException took down the whole activity_timeline call); the server writes both
  offsets for every bar of such a chart, so it never writes a block it then refuses. Without offsets (older blocks)
  a task whose end reads before its start is still refused. A chart naming no zone is UTC in tooltips (times said `UTC`, copies offered), as its events
  table takes it. A pinned tooltip's copy buttons show only while the pointer is over their line (the name, or that
  time's row) or the keyboard's focus is in it, fading in as the chat's message buttons do.
* **Dashboard day lanes and colours (decided by the user 2026-11-30)**: day lanes are drawn as the chat's are: the
  `timeline` kind's `timeOfDay` setting (on where the levels are laned by `day`; not for weeks, themes, hosts or
  combined) draws each lane over 00:00 to 24:00 of its own day in the dashboard's time zone, each bar at its time of
  day, a bar past midnight cut there and continued in the next day's lane; tooltips and a click keep the bar's real
  start and end; no range tool then; lanes that aren't days fall back to the period's time, the render report and the
  chart check saying so (a bar outside its lane's day in the viewer's zone is left out and counted). The chart colours
  8 values before Other (`maxCategories`, set by TimelineDashboardConfig), as the chat's legend shows.
* **Chats 204 and 205 fixes (decided by the user 2026-11-30)**: (1) a catch-all no sample record reaches gets no
  section in the field mapping documentation: one sentence under the event types says its records are written as
  EventDetail/Unknown, their fields as Data. (2) `esql_query`: a refusal is quoted where its `line L:C` points, in the
  query as sent (FROM and the KEEP on line 1, each stage on its own line; the query carried on the refusal,
  `ElasticEsql.Refusal.query`), and hinted for common slips from other dialects (`EsqlRefusals`): indexing (`[n]` ->
  MV_FIRST/MV_LAST/MV_SLICE), another dialect's function name (POSITION -> LOCATE, SUBSTR -> SUBSTRING, LEN ->
  LENGTH, IFNULL/NVL -> COALESCE and others, each checked on ES 9.5.3), a CIDR range compared as an IP (->
  CIDR_MATCH), a number in CONCAT (-> TO_STRING). (3) What a timeline event touched (and its title) is found by
  event-logging paths at any depth below the action element (`EventDetail/*/**/Subject`, `…/URL`, `…/Path`,
  `…/Title`), arrays of objects' items included; where an index's plans put it in several fields each event takes the
  first it has a value in; the Events XML note names only the content paths the source has no field for (chat 205
  read 244 events' XML for a subject the index held at `EventDetail/Send/Payload/Email/Subject`). (4) An inferred
  pair's key must tell people apart: each candidate key path is checked with one ES|QL aggregation over the period,
  counting the people (the user field the source is read by) behind each of up to 50 of the person's values; a key
  where more than half were used by someone else too is no key, for clear and borderline pairs alike (chat 205 listed
  Attend-Meeting -> Create-InboxRule by a client IP all 8 users shared); where the check can't run the key is kept and
  the pair's figures say why. Borderline pairs are still listed from 50% (the user's choice).
* **Timeline dashboard parity (decided by the user 2026-11-30, option A)**: the dashboard's timeline drew plain bars
  (no labels, levels or the chat's tooltip). `propose_timeline_dashboard`'s `detail` (levels only: themes, tasks or
  activities) is asked in a form (Tasks recommended, the default where no form can be shown) and fixed once built:
  the Data Connection holds the levels down to it (named `(themes)` / `(tasks)` / `(levels)`), the button and the
  chart title say it (`Timeline: Tasks, <days> (<zone>)`). The `timeline` kind gains optional roles `id`, `parent`,
  `level`, `type`, `events` and `active`: with `id` and `parent` each bar is packed directly above its children
  (`TimelineRows.packFamilies`, the chat's family rows by time); bar labels (12px, cut with …, none where too
  narrow, dark or white by the fill; `showLabels`); a tooltip of the whole label, From, To, Duration (active),
  Events, type, detail, lane and colour; a click also selects `id`. Colour by theme by default, so a theme's pieces
  and children share one; by kind or action through the Colour field. Beside it a second Data Connection
  (`… (tasks, events)`) holds each event of events.csv once with `bars` (`|a1|m1|s3|`, the rows whose events dialog
  lists it, `SpanEvents.bars`); the dashboard's table lists those events (StreamId/EventId, so they open), a bar's
  click keeping `bars CONTAINS |${component.vis-1.selection.id}|`; where it can't be written (e.g. over
  `maxStoredDataSize`) the table is the timeline's rows filtered by the clicked bar's interval, as before.
* **Stream text readers agree (an audit of every path from stream text to records, decided by the user
  2026-11-30)**: stream text and model text are told apart by type (`SampleTexts.ReadTexts`), so stream text never
  reaches a model-text repair or check. A blank stream part is left out of a sample, said `stream N part P: no text
  (blank), left out of the sample`; a sample of no text is refused. A model's sample that looks escaped twice (one
  line, two or more literal `\n`, not JSON, whose restored lines are records alike: all JSON, all XML, all `key=`
  lines, all time-led lines, or one delimiter the same count on each) is refused with what to send instead, never
  repaired (the repair, from the port, could not tell a model's escaping from the data's own); one-line data whose
  backslashes are its own (Windows paths) is read as it is. JSON array items and wrapped records are kept as the
  stream holds them, not rewritten with `ToolJson.dumps` (fetch_events, scoped texts, survey examples); survey
  examples are told apart by their JSON value, so examples kept before are not counted twice, and shape signatures
  are unchanged. Texts of different formats are drafted together as before, the draft's first note naming each
  text's format; a model's JSON sample keeps its first record past a byte order mark; a context lookup's part read
  to its limit leaves out its cut last record. `AwkwardValues` is one copy in stroom-ai-impl's test fixtures
  (`java-test-fixtures`), used by stroom-ai-impl, stroom-mcp-impl and stroom-app; `TestStreamTextParity`
  (stroom-mcp-impl, no database) writes each value as a three-record and a one-record part in seven shapes (JSON
  lines, compact array, held JSON, translation-input dump, key=value, CSV, XML 1.1), each also with a BOM and CRLF,
  and checks the survey's split, sample stream texts, the draft, the catalogue's sample, the mapping check,
  fetch_events' split and the profiler agree on records, format and values (the 10,000-character string cut and C0
  controls removed as Stroom's parsers do, asserted). An XML document's records (and XML fragments) are the
  stream's own text, sliced at each root child (`XmlTree.childTexts`), not written again, so character references
  and `&quot;` come back as the stream holds them (fetch_events, survey examples, scoped texts); a record's text keeps
  no namespace declaration it inherits, and is read within its root's declarations wherever it is parsed on its own
  (`RecordSplitter.xmlRecord`; context lookups' record fields). An XML element's leading and trailing spaces are kept
  by every reader, as Stroom's XML parser keeps them; a CSV field's are trimmed, as the Data Splitter trims them
  (`DS3Parser.normaliseBuffer`; both asserted in TestE2eAwkwardCharacters and the parity test); held XML inside a JSON
  field (`LocalCheck.addXmlFields`) keeps a leaf's too, as `mcp:parse-xml()` reads it (a blank leaf an empty
  value; TestConditionParity). The draft and `LocalCheck`'s JSON path read the text through
  `StroomInput.asParsed` as the other readers do. A child stream's text (propose_context_lookup's Context) read to
  its limit is cut back to a line end, as a part's head is.
* **By action, levels by host, view default (decided by the user 2026-11-30)**: when the naming side call names a
  theme or a task it also picks that row's action from the actions its events have (each named entry is given
  `actions`, its events' actions as their labels give them, most first with counts, at most 10; the answer is
  `[name, reason, action]`); a pick not offered, or none, keeps the commonest (`leadAction`); every piece of a named
  theme and every part of a named task take the pick; activities and rows labelled in code keep their commonest. The
  pick is cached with the name; the cache key leaves the actions out, so an earlier answer is still found and keeps
  the commonest. (Chat 203: all 110 theme pieces were View, though named Edit / Write / Draft / Run, reads and window
  focus always outnumbering writes.) `view` defaults to `levels`: one chart, whose Activities level holds the spans
  (one request drew a levels chart and a spans-by-host chart with no Detail, Colours, Show links or pinning, so its
  spans' events couldn't be opened); `spans` and `both` still draw the spans chart, and a call naming no view but
  lanes only the spans view draws (account, source, a pair, a field, an XML path) draws the spans. `lanes: host` with
  view `levels` (or `both`) lanes the levels chart by host, continuous in time (`Cut.HOST`): each theme is a piece per
  host (else source) its members were on (`a1`, `a1_2`, one series), holding only that host's spans, items and
  events (its row's `how` `characterisation, by host`, so its events dialog lists only its host's); its tasks are cut
  per host under that host's piece, its activities in their host's lane; rows with no host laned by source, as the
  spans view names them; themes.csv stays one row per stretch across hosts; dashboards lane the levels by `lane`,
  titled Host. Source, account, a pair and fields stay the spans view's ("the levels view's lanes are day, theme, host
  or combined"). Headless round fixes: a task in no theme crossing a cut in day (or week) rows is cut there (`t5`,
  `t5_2`), each part holding its events in its time and its day's activity pieces, a redraw keeping its parts; a bar
  widened to the 2px minimum is shifted left to end at its parent's end; the period-role warning follows the Sources
  list after a blank line.
* **Stream text read as it is; the source type form asked once (external testing 2026-11-30)**: texts read from
  streams reach the draft exactly as stored (`SampleTexts.ReadTexts`, from `CatalogueReading` and
  `draft_translation_mapping`): only a model's samples are taken as possibly escaped twice, and not when they already
  parse as JSON (a Splunk-exported JSON line whose escaped `event` held a stack trace was unescaped, read as no JSON
  by the draft and refused on every catalogue_event_types call; the repair came with the port, 2026-10-22, before
  sample streams). A refusal for text that isn't valid JSON names the text (`stream <id> part <n>`) and the line.
  survey_feed's source type field form is keyed by the candidate fields, not the values shown, so reading more values
  doesn't ask it again; the user's answer is kept in the build's record as soon as it is given (a call that then runs
  out of time, is refused or stops for another form doesn't lose it), the survey keeping it from then on. Each
  candidate's values are counted past each stream's head too (up to 4 windows of 250,000 characters a stream,
  4,000,000 in all, only those fields), each option saying how many values in how many records of how many streams,
  with the commonest values' shares (`field (6 values in 1,850 records of 5 streams: a 41%, b 22%, …, +2 more)`),
  and `read from 1 of 5 streams` where the call's time ran out first (the feed's 4-5 MB streams of records holding
  SOAP XML showed 2, then 3, of 6 values from their heads alone).
* **The levels tables' invariants (2026-11-30)**: `TimelineInvariants` states what levels.csv holds of events.csv and
  spans.csv, and the timeline tests check every run's tables with it (and the e2e timeline test its run and redraw):
  every row's parent is in the table, a level broader, holding its start and end, of its theme (the roots, by
  design, the level-1 rows and the rows in no theme; a minor part's marker under its level-1 piece); every row's
  `events` (a period's `events_during`) is what its events dialog lists for the id the chart gives it; what
  events.csv names is in the table, a task's events of its theme; an activity's row is a span of spans.csv (or a
  piece of one) with as many events. Fixed to hold:
  * A bar's events dialog finds its row by the id the chart gives it (`GanttCharts.chartIds`: `73369:9` drawn
    `t73369_9`, a second row of one id `_2`), so a run's event marker no longer opens an empty dialog; an event of a
    run with no event in Stroom lists the run's event at its time.
  * A theme's piece counts its theme's events in its time (events.csv's theme column, its loose items too, not
    another theme's events in its spans), as its dialog lists them; the dialog's fallback (the theme's events in the
    row's time) is for a theme's or period's pieces only: a task no event names lists none.
  * A span belongs to one task, the first listing it; an event's task is the first holding it of its own theme
    (else the first); a task's `events` are those naming it in events.csv. A task is clipped to its theme's piece.
  * An instant at a cut (midnight, Monday's) is the later piece's, everywhere: the pieces' counts, `events_during`,
    a child's parent piece and the dialog (half-open pieces, `SpanEvents.inPiece`).
  * A redraw keeps every kept row's ancestors, so no row of `levels-only-*.csv` names a parent it hasn't.
  * The dense hint counts what the levels chart draws: levels.csv's level-1 rows and lanes (themes.csv where there
    are no levels).
  * An activity crossing a cut in day (or week) rows is cut there in levels.csv (decided by the user 2026-11-30):
    `s12` to midnight, `s12_2` from it, each listing the span's events (spans.csv unchanged); its first piece under
    its task, the rest under their theme's piece; continuous lanes uncut.
  * Eval cases 114 and 118 score the category's tasks together (`together: true`: a part a site's theme), and its reference
    lists their events by `task in`. `runs_under_activity` and `children_at_least` check the parent holds the
    child's start and end.
* **Sources asked once a chat per person (2026-11-30, chat 202 asked twice)**: where the call names no sources, a
  chat asks which in a form once per person (person id or entity, in any case); the answer is kept in the chat's
  workspace (`/outputs/timelines/source-answers.json`) and reused for that person's later calls naming none: All
  supported checked again over each call's period, indexes the user's words named reused as they confirmed them, an
  attachment's sources while it still gives them; the result says `Sources: as the user chose earlier in this chat
  (…)`. A call naming sources reads those and leaves the answer alone; the same call made again after its forms gets
  its own answer back; a new chat asks afresh; unattended and MCP runs are unchanged.
* **Client audit fixes (2026-11-30)**: the detail drop-down names each level by the tier of its bars' kinds: theme,
  period and minor part are Themes; task and run are Tasks; focus session, pair, activity period, key span and a
  run's events are Activities; a level of other or mixed kinds is named by its place, and if two levels would share a
  name every level is named by its place (chat 202's capped chart offered Activities for its tasks). A child's theme
  piece is found by its series (else name), not its label, so per-piece labels don't lose a child's family row. A
  span's kind may hold ASCII letters and digits, spaces, `-`, and letters from U+00C0 on (not the punctuation, symbol
  and space blocks); the browser and the server use one rule (`MermaidGanttParser.isKindCharacter`), since GWT's
  `Character` tests know only ASCII. GWT-unsafe code in the AI client and shared sources is caught by
  `TestGwtSafeSources` (getFirst/getLast/reversed, formatted/String.format, java.time, java.util.regex, a switch
  expression as an argument, `Character.isLetter*` in shared code, and a record with an extra constructor but no
  canonical one of its own, which GWT 2.13 fails on with "body is null"); exempt a line with `// gwt-safe: <reason>`.
* **Period-role overrides and dashboard builds (decided by the user 2026-11-30)**: a call's `typeRoles` (or a skill's
  Event chains) still win for a type, but where one replaces a period start or end that the schema, the catalogue or
  an AGENTS `## Event types` line gives (another role, ignore, or a period of another kind), the result says so in one
  line (`period_roles_replaced`), naming the types, which ends they were and the kind of period not made, and that
  leaving them out of typeRoles keeps the periods; other overrides stay silent (eval case 113). Each build of a
  timeline gets its own Data Connection and Visualisation: an earlier build's in the folder is left for the
  dashboards built on it, and a name it holds is numbered for the new one (`… (spans 2)`); the same build's button,
  clicked or offered again, rewrites its own documents (known by their description and table). This replaces the
  rule that a re-run replaced the earlier run's Data Connection.
* **Tasks within their theme's piece (decided by the user 2026-11-30, chat 202)**: code groups a task's spans by what
  they share before any theme is found, so one task could hold spans of several themes; it was placed in the theme
  most of its spans were in, under that theme's piece covering its start, else the last piece before it (23 of chat
  202's 48 tasks ran outside their parent, some under a piece days before). Each task is now cut where its members'
  themes are (`TaskPieces`): its spans (a run's events) grouped by their own theme and that theme's piece covering
  their start, a task each, the first keeping its id, the rest `m4_2`...; a group too small to be a task alone (one
  span, a run's fewer than 3 events) is none, its spans under their theme's piece directly; members in no theme stay
  one task in no theme. A part of a task code labelled is labelled by its own events; one the model named keeps its
  name on every part. `levels.tasks` counts the parts. (Eval case 114's category task over three per-site themes is
  now three tasks: the user chose the theme hierarchy over keeping the task whole.)
* **Headless round fixes (2026-11-30)**: a chart without levels loses its shortest bars first, then its latest
  markers; a chart with levels loses its deepest level first, its markers and bars alike (shortest first), before any
  of a shallower level, and says each level left out by its name (e.g. "Left out the activities level (930 bar(s)
  and 41 marker(s)) to keep the chart within 200 bars"); before, a 10-day chart kept 41 activity markers and lost all
  44 tasks. `timeline.json` records the sources the run left out (`leftOut`); a themes/tasks redraw accepts sources
  that include every source read and add only those left out. Folder arguments take a UUID, an Explorer path, or the
  path without its leading slash (e.g. `Timelines`).
* **Colour by action and whole names (decided by the user 2026-11-29)**: levels.csv has an `action` column: what was
  done in each row (a run's event's action; any other row's events' commonest, ties to the first seen), the word its
  label leads with after `## Characterise` transforms. gantt_chart writes it as `%% action <word>` for a table with
  levels, and the chat's Colours drop-down offers "By action" (legend: the 8 commonest actions, the rest "Other
  actions"; ignoring case) only for a block that has it. Where a bar's name was cut to 40 characters, gantt_chart
  writes its whole name as `%% name <name>` (cut from the middle to 100 characters, syntax stripped); a pinned
  tooltip shows it as its title, wrapped, and its copy button copies it; the hover tooltip keeps the cut name.
* **Bar titles at the lane labels' size (decided by the user 2026-11-29)**: 12px (was 9px), in bars 16px tall (was 12)
  and rows 22px (was 18), a title's characters taken as 7px wide for fitting it.
* **Label fixes from the final headless checks (2026-11-29)**: `spans.csv` ends with `start_detail` and `end_detail`
  (the labels of the events each span starts and ends at), and `activity-levels.csv` fills them at every level (an
  activity's from the span or run starting or ending it, a period's from its seen start or end event, a theme's from
  its spans, a run's from its events), so every bar's end tooltip names its event; a pinned task's event links are
  named by those labels. `gantt_chart` cuts a label past 40 characters from its middle, keeping a closing event
  count (` (4 events)`) whole (titles are cut at their end); labels differing only in their count are one label when
  the top labels are chosen and one colour, each bar showing its own count.
* **Events opened from the chart, and Copy at the drawn level (2026-11-28)**: `gantt_chart` writes
  `%% refs <StreamId:EventId> | <StreamId:EventId>` per task from a table's `start_ref`/`end_ref` columns (else a
  row's own `StreamId`/`EventId`); the timeline's spans, activities and levels tables carry them. A click on a bar's
  end (or a marker in a chart without levels) opens the event through the chat's link handling (`?action=open-stream&id=&recordNo=`: Stroom's data
  viewer checks access; the chart fetches nothing); a pinned bar's tooltip stays open beside it, listing its start
  and end events as links (Tab reaches them) until unpinned. Copy as Markdown writes each chart with levels at the
  level drawn (`MermaidGantt.atLevel` and `MermaidGanttWriter`); the download keeps the whole block.
* **Every time shown in the user's zone (decided by the user 2026-11-28)**: every time a tool or the chat shows
  (results' text and JSON, forms, approvals, notes, buttons' details, the chat's download) is in the call's zone: its
  `timeZone`, else the user's Stroom time zone preference (`UserTimeZones.preference` for tools without `timeZone`),
  written by `ToolTimeZone.dateTime`/`date`/`format` (in UTC the text is as before), the result saying the zone.
  Workspace tables, query expressions, aggregate keys, ids, build and survey records stay UTC (a table's preview
  beside zoned times says "(times in UTC, as the table keeps them)"); dates written into shared documents stay UTC
  and are labelled (version history `Date (UTC)`, a group's note `<date> UTC`).
* **Fixes from the headless chart review (2026-11-28)**, checked in headless Chromium on a dev node of the branch:
  hover follows mouse moves (a GWT widget drops mouse-overs whose related element is inside it, so a bar reached
  from inside the chat never hovered); key handlers read the `class` attribute (an SVG element's `className` isn't a
  string: every key on a legend item threw); a backslash is kept in labels, lanes and comments (Mermaid doesn't read
  it as syntax; paths lost theirs); a result whose times span a known period says that period's offset(s)
  ("Australia/Sydney (+10:00)", or "+10:00 to +11:00" across a change of clocks), else the offset now ("(+11:00
  now)"), `utc_offset` in structured results still the offset now; Escape clears what is picked out and pinned
  first, and only an Escape with nothing to clear closes the Maximise dialog; Showdown runs with
  `literalMidWordUnderscores` (an underscore inside a word is literal, as in CommonMark), for all of Stroom's
  Markdown.
* **Usability fixes from the review (2026-11-28)**: a chart title's notes (`(incomplete)`, `(times in X)`) are drawn
  below it, whole (`gantt_chart` cuts the title at 40 characters but keeps ` (incomplete)` after it); a lane label cut
  short is cut from its middle, keeping its end, its whole name in Stroom's tooltip; a dragged band's times are
  written inside the plot, never over the lane labels; a first day without a tick or room for its date has it ending
  before the next midnight's; in a chart with levels a click on a marker pins it like a bar, its event a link in its
  pinned tooltip (bars' ends still open theirs); a chart is never drawn narrower than 480 px, scrolling sideways in
  the side panel; the Latest button and suggestions fade and let the pointer through over a chart, table or code
  block; a tool's result blocks are wrapped at first; the chat's tables (and Documentation docs) keep ISO times and a
  date with its time on one line.

**The dashboard route has a timeline kind (built 2026-11-24)**: `propose_visualisation`'s `timeline` (columns
`start`, `end`, `label`, optional `lane` and `colour`: `gantt_chart`'s and `activity_timeline`'s tables as they are),
generated with ECharts or D3 from the fixed template like every other kind, so where a timeline is asked for both
routes fit and the user chooses. Lanes on a category axis, time zoomed along x (slider and wheel), bars overlapping
in a lane packed into rows by time (`TimelineRows`, and `timelinePack` in both adapters), a row ending as it starts
a diamond, a row with no end (an empty end: still open) a bar to the end of the data's time, faded and dashed, as
the chat's chart draws one (`gantt_chart` tags it `active`; decided by the user 2026-11-27, where both left it out
or drew it as a marker); a click selects the bar's label, lane, start and end, with its time as from and to for
filters. Only the
generated kind is offered: a content pack's own timeline or Gantt visualisation is never listed or mentioned.

**The dashboard route**: the derived rows written as a CSV Data Connection (stroom#6010,
`stroom-data-connection/DESIGN.md`: rows a text part of the document, a columns table with types, a time column the
dashboard's time range filters), confirmed in a form as other documents are, then `propose_dashboard` /
`propose_visualisation` unchanged: every chart kind Stroom's visualisations have. Limits: `maxStoredDataSize` (5 MB
by default), so derived summaries, never raw events (which stay in their indexes, linked by Ids); a snapshot,
re-derived for another user or period.

**The dashboard route, as built** (2026-11-24; TOOLS.md "`propose_timeline_dashboard`"): a tool of its own in the
timelines group, `propose_timeline_dashboard` (entity, table `spans` or `activities`, folder): not a new action of
`activity_timeline`, which would run the whole timeline again (its searches and side calls) for what its tables
already hold, nor of `propose_dashboard`, which reads data sources, never the workspace; offered only once the
timelines group is on, so it adds nothing to other chats. `activity_timeline` writes `timeline.json` beside its
tables (`TimelineSnapshot`: entity, period, zone, view, lanes, sources, characterised, when built), which it reads.
One button ("Create Data Connection and dashboard…", `create_timeline_dashboard`), the user's consent as every
button is: on the click, Stroom, as the user, writes the table as it is as a CSV Data Connection in the folder the
user chose (asked in a form when not given, the attached dashboard's folder suggested), typed (`start`, `end` Date;
`events` Long; `active_minutes` Double; the rest Text, `day` too as it is a lane's name), `start` its time field,
named `Timeline <entity> <first day> to <last day> (<table>)` in the user's zone and described as the dated
snapshot it is (whose, the period, when built, from which sources, not updated); beside it the `timeline` chart as a
generated ECharts Visualisation; then Stroom's New Dashboard dialog opens in that folder (`AiUserActionResult`'s
`createDashboardFolder`) with the dashboard's settings (`TimelineDashboardConfig`): a query of the Data Connection
over the period (runs when opened), the chart (spans: label, lane host or source, colour activity where found, else
kind; activities: label activity, lane day or activity, colour activity) and the table, typed, in `start` order,
whose selection filter keeps the rows starting within a clicked bar's interval. One button, not two: the dialog is
the existing mechanism, and writing the documents first, at the click, is what lets it hold the chart. The table's
hash is kept in the button: a click after the timeline was built again is refused. A second click (e.g. after the
dialog was cancelled) rewrites the same documents, found by name; a re-run for the same entity and table offers to
replace the earlier run's Data Connection in the folder (and its chart), renamed for the new period. Permissions:
offered only with Create (Data Connection and Visualisation) in the folder and Edit on one it replaces; the result
and the button say the documents hold the user's activity with the folder's permissions (anyone who can view it can
read it). Needs ECharts installed (and Use on it), as every generated chart does.

**Later, in core**: a Data Connection type that derives at query time (its `Connector` running part 2 on each
search, as the user), so a dashboard with a `user` parameter shows any user's timeline live, with no agent: for the
Stroom developers, if the CSV route proves useful.

#### 4. Skills

**Built 2026-11-23** (TOOLS.md, "Skills"): `find_skills`, `check_skill` and `propose_skill`, in the `skills` tool
group; the guide `skills`; the chat's `/skills` and `/skill:<name>` commands. As built: a trial run is the draft
kept in the workspace, checked, its parameters bound, and its steps handed back for the model to follow at once
(the model runs a skill by following its steps, so the trial is the same run a saved skill gets, with no replay
engine); undo after saving proposes the body from before the change with a history entry "Undid version N" (the
history is kept, so the undo is recorded, rather than reversed with it); the offered skills of a question are
those of the list sharing words with it (or near its context), recorded in a `SKILLS_OFFERED` message; the picker
is the command list, each skill a command with its parameters (type `/skill:`). The templates use today's tools
(`run_stroomql`, `table`, `sequence_query`), but the user activity timeline's, which calls `activity_timeline` and
`gantt_chart` (parts 2 and 3) since they were built.

A skill is how to do one kind of work (a hunt, a timeline, an investigation), saved so the agent, or an analyst, does
it again with new parameters. AGENTS docs hold rules, guides facts, skills procedures. Decided with the product owner
(2026-11-23):

* **Markdown only, in Documentation docs**: no new document type and no rigid format; a doc named `SKILLS` by default
  (as AGENTS docs are), marked by its front matter whatever it is called, holding several skills, one a `#` heading.
* **Front matter** (YAML between `---` lines): `stroom: skills` (what the doc is) and its change history, each entry
  a version, date, author, how (`agent`, by the authoring tool, or `user`, edited by hand), the skill it changed and
  what changed; written by the tools, never by hand. Shown as it is, not hidden (decided 2026-11-23: no change to the
  shared Markdown rendering), so a reader of the doc sees the history as YAML text; other apps read it as metadata
  (GitHub's table, Obsidian's properties).
* **A skill, by convention** (headings the tools understand, not a format to get exactly right): its `#` heading the
  name; the first paragraph under it the description; `## When to use` (how people ask for it, in their words: what
  the agent matches); `## Parameters` (a list: a name, required or a default, a description); `## Steps` (numbered,
  plain language, an example call in fenced JSON where a tool is used); `## Output` (a chart in the chat, a dashboard,
  a table). The model follows the steps as it follows a guide: no deterministic replay at first (a step marked to
  run exactly can be a later convention, without changing existing skills).
* **Authoring tool**: from a chat ("save this as a skill": the parameters picked out of what the agent did, its calls
  as the steps' examples, the concrete values it used offered as parameters) or from a description (its steps drafted
  from the tools and the user's own indexes, by `describe_data_source`); what only the author knows (the name, the
  "When to use" phrasings, which values are parameters, where results go) asked in a form; it checks its own draft
  (below). **Proposed as a diff, as AGENTS docs are** (decided 2026-11-23): the `propose_instructions` mechanism
  reused (`apply_documentation_change`, `UserActionLookupImpl.savedDocumentation`, `AiDocumentationChanges`): nothing
  changes until the user presses the chat's "Review and apply"; for an existing `SKILLS` doc the review opens it on
  its Documentation tab and puts the diff in its editor *unsaved*, the user saving it with Stroom's Save, or
  discarding it by closing without saving (back to the last saved version); applying needs Edit and is refused if
  the doc has been saved with other text since; a folder with no `SKILLS` doc gets a create-on-apply button (the whole
  doc shown as added; applying creates and saves it as the user, then opens it). The front matter's history entry is
  part of the diff, so it is seen before saving. **Undo after saving**: the chat keeps the text from before the change,
  so "undo that change" proposes the reverse diff the same way. **Reverting to an older saved version**: later, if
  the Stroom developers add a way to read a saved version back (with database persistence every save's content is
  already snapshotted, `doc_data_snapshot`, but `DocAuditEntryService` only gives time, user and action, and nothing
  reads a snapshot or reverts): a docstore and Info panel feature, for every document type.
* **Trial run before saving** (decided 2026-11-23): "try it on jsmith for one day" runs the draft once and shows the
  result before the save button, problems found in real output.
* **Templates shipped with the tools, not live skills** (decided 2026-11-23): `propose_skill` offers built-in starting
  points ("user activity timeline", "X then Y by the same entity", "who of a group did X"), the procedure with
  placeholders for what a site supplies (its sources and their role conditions), filled with the user from their
  indexes and checked; nothing appears in an explorer until a user saves a skill, so no product-specific content in
  core. **Product-specific example skills** (Windows Security, Sysmon, the Microsoft 365 audit...) later as a content
  pack in the content store, on its own release cycle. **User documentation** by the stroom-docs agent from the
  commits, DESIGN.md and TOOLS.md, which describe the templates and the format.
* **A skills guide** for the agent (the conventions: headings, parameters, front matter, the chart subset), facts
  only, read when authoring, as the mapping guide is.
* **Tested end to end and by evals** (decided 2026-11-23), as the onboarding tools are:
  * **e2e** (no model): `propose_skill` from a chat's calls and from a description, its diff applied to an existing
    `SKILLS` doc and creating a new one (the history entry in the front matter, refused when the doc was saved with
    other text since); `check_skill`'s problems and suggestions on planted faults (an undeclared parameter, a tool
    that doesn't exist or the policies deny, an example call off its schema, a missing index or field, a hand edit);
    discovery (the list the model is given: every readable skill, near-context ones first, the size guard; a skill
    the user can't read left out); a trial run; a template filled; the reverse diff for undo; a slash command's
    invocation with missing parameters asked.
  * **Evals** (a model, on the eval harness; cases 88 to 96, `kind: skill`, built 2026-11-25): saving a skill from a
    finished investigation (scored: its parameters are the values that vary, its steps name real tools with calls
    that fit, `check_skill` finds nothing); running a skill from a chat with no context (the right skill chosen
    among distractors, its steps followed with the values bound, the result as the skill says); a skill broken since
    it was written (a renamed index) reported before it runs, with the fix; the timeline skill from its template,
    tried and saved; and modifications: a source added, a parameter's default changed (each scored on the diff
    touching only what was asked), a timeline run learning a new event pair into the skill's Event chains (proposed
    for a user who can edit the doc; for one who can't, nothing proposed and who can record it said), and undoing the
    last change. Run in Stroom's own chat (see [Testing](#testing)), on Haiku and Sonnet.
* **Later**: reverting to an older saved version (above, needing the core feature); a skill's own tests (a skill and
  its expected outcome on known data, run like eval cases, to check it still works after indexes or tools change).
* **Checking tool**: reads a skill and reports problems and suggestions, each with a proposed fix. Problems: no
  description; no steps; a parameter used but not listed, or listed and unused; a tool that doesn't exist or the
  reader's policies don't allow; an example call whose arguments don't match the tool's schema; an index or field
  that doesn't exist or the reader can't Use; a hand edit since the last history entry (offered to record). Suggestions:
  a vague step (a concrete call proposed); a hard-coded value that should be a parameter; a chart outside the chat's
  subset (dashboard only); a thin "When to use"; a near-duplicate of another skill. The same checks run when a skill
  is used, so one broken since it was written (a renamed index, a changed tool) says so before it starts.
* **Discovery: global, the model deciding** (a chat with no context must still find skills; folder scope alone would
  find only the top level): the code extracts every readable skill's name and description (cached per doc version)
  and gives the model the list, a line a skill (name, folder, description); skills in the folders of the question's
  context and their parents come first, marked "near this context"; the model decides which applies, if any, and
  reads only that one whole. The list sits in the stable part of the prompt, so prompt caching keeps its cost low.
  Over a size (about 50 skills or 6,000 characters) the code sends the near-context skills and those sharing words
  with the question, up to the size, then "… N more: search with the finding tool". Asked for by name, a skill is
  found by its name. Two of one name are told apart by folder, the nearer to the context first.
* **Learning from use**: which skills were offered and which chosen is recorded (as `instruction_evidence` does for
  AGENTS suggestions); the checking tool reports a skill often offered and never chosen (a misleading description) or
  asked for by name and not offered (missing phrasings).
* **In the chat**: a skill picker, and slash commands to list skills and invoke one by name with its parameters
  (decided 2026-11-23); a client change beside the tools.
* **Tools**: `propose_skill` (authoring), `check_skill` (checking), `find_skills` (searching by words or name);
  anyone who may write the doc saves a skill, through "Review and apply" (a diff, as for AGENTS docs).
* **First skill**: the user activity timeline, its role conditions for the site's endpoint products held in it.

##### Skills run by analytic rules (future, 2026-11-24)

Not planned now (user, 2026-11-24): skills serve chat questions first; running them from analytic rules, unattended,
is a later extension. Recorded so the skills format can grow into it without a break.

* **Why**: a skill is a procedure the site trusts (a triage, a hunt, a timeline), so an analytic rule could run one
  on its own: per detection (enrichment or triage, the skill's parameters bound from the detection's fields) or on
  the rule's schedule (a hunt, with fixed parameters). Which of the two, or both, is to decide then.
* **Structured input**: `## Parameters` gains types (text, number, duration, time range, user, document, list) and
  a binding from the trigger (e.g. `user` from the detection's `UserId`). In a chat the model fills them in; under
  a rule they are mapped, and a required one neither mapped nor defaulted fails the run with the reason, never
  waits.
* **Structured output**: `## Output` gains a declared shape (typed fields, or a JSON schema), the run's result
  checked against it, so the rule can act on it reliably: detections by the rule's usual route, the triggering
  detection enriched (verdict, severity, summary, evidence), annotations, or a CSV Data Connection for a dashboard.
  Which of these is to decide then.
* **Tools**: steps already call tools. An unattended run is bound by the tool policy of the identity it runs as,
  not a list in the skill. Some tools need a person (`ask_user`, the `propose_*` buttons, `gantt_chart`):
  `check_skill` would flag them in a skill marked runnable by a rule.
* **Unattended behaviour**: questions take their defaults (e.g. a budget's), never wait; learning (a pair into
  Event chains) becomes a recorded proposal for someone to review, not an edit, even where the run-as identity may
  edit the doc; the run's trace is kept with its result.
* **Format now**: nothing in today's SKILLS format stands in the way: types, bindings and an output shape are
  additions to sections that exist (`## Parameters`, `## Output`), and a skill without them stays a chat skill.

#### Open questions

To settle with the product owner before building; listed in [Open questions](#open-questions) as they are answered.

1. ~~Streaming join scope~~: Elastic indexes first; Lucene and other data sources later, by time-window partitions
   (decided 2026-11-23).
2. ~~Join sizes~~: 4 workers by key range, pushed down under 50,000 keys, caps of 1,000,000 keys and 10,000,000 rows,
   all settings; one against four workers benchmarked after the build (decided 2026-11-23).
3. ~~Join values~~: the analysis side only: join-field transforms and diagnostics that report mismatched values;
   index consistency is the data engineers' and admins' work, onboarding and `verify_index` unchanged (decided
   2026-11-23).
4. ~~Timeline~~: a tool of its own, in a group offered when asked for; idle by roles plus a cap of 30 minutes by
   default (a setting; a call or skill may override it), missing events flagged (decided 2026-11-23).
5. ~~Timeline privacy~~: the existing tool policies only, no permission of its own (decided 2026-11-23).
6. ~~Charts~~: in the chat (a Mermaid subset, Stroom's own SVG renderer) or a dashboard, at the user's choice;
   only the dashboard where the chart asked for is outside the subset; a dashboard route's CSV Data Connection in a
   folder the user agrees to, kept until deleted (decided 2026-11-23).
7. ~~Skills' form~~: Markdown only in Documentation docs (default name `SKILLS`, several skills a doc, a `#` heading
   each), front matter for the marker and the change history, guided steps; discovery global with the model deciding
   from every readable skill's name and description, context ordering them (decided 2026-11-23).
8. ~~Skills' tools~~: `propose_skill`, `check_skill`, `find_skills`; anyone who may write the doc saves one, its
   change proposed as a diff through "Review and apply", as AGENTS docs' are; a trial run before saving; templates shipped with the tools, product-specific
   examples later as a content pack; in the chat, a skill picker and slash commands (decided 2026-11-23).
9. ~~Characterisation content~~: sent to the configured model, as other tool results are (decided 2026-11-23).
10. ~~Text size~~: a capped excerpt, the first 500 characters by default (a setting) (decided 2026-11-23).
11. ~~Confidence~~: the model answers high, medium or low; low stays "unclear", listed apart with its reason
    (decided 2026-11-23).
12. ~~Corrections~~: kept per investigation (with that timeline's results, its workspace and any Data Connection), so a
    re-run keeps them; a skill updated from them by `propose_skill` only when the analyst asks (decided 2026-11-23).
13. ~~Over `/mcp` with no Stroom model~~: MCP sampling (the client's model, approved there), else strong links only,
    the result saying the loose items weren't classified (decided 2026-11-23).

### Insider risk: patterns, anomalies and a record per person (built 2026-11-24)

Built 2026-11-24 (see "As built" at the end), apart from the record per person, which is parked. The use
case the timeline, comparison and skills work serves: detecting and monitoring insider
risk behaviours for one person or a small group, over days to a year. Findings are indicators with evidence for an
analyst to weigh, never a verdict on a person.

**Behaviours and their traces**

| Behaviour | Indicators | Data |
| --- | --- | --- |
| Data theft before leaving | job-search browsing; breadth widening (shares, repositories, sites outside the usual set); bulk downloads; archiving; uploads to personal cloud or webmail; USB; activity moving out of hours; concentrated before the leaving date | proxy, cloud audit, endpoint |
| Misuse of privilege | administration outside tickets; new privileged sessions; shared or service accounts; logging disabled | privileged sessions, authentication, endpoint |
| Sabotage | out-of-hours admin sessions; mass deletes or changes; tools never used before; logs cleared | endpoint processes, admin sessions, audit |
| Unauthorised viewing, fraud | records looked up with no business reason; volume above peers; access outside a caseload | application audit |
| Evading controls | anonymisers; VPN bypass; new cloud apps; files renamed before upload; encryption tools | proxy (app, category), endpoint |
| A compromised account (looks alike) | new host or country; impossible travel; a rhythm unlike the person's; activity while on leave | authentication, VPN, cloud sign-ins |

The same features find an insider and a compromised account, so findings keep both explanations open.

**Capabilities**

* **Comparing activity across windows (`compare_activity`, a tool; the investigation a template skill; peers in
  the first version, user 2026-11-24)**: works from
  aggregates only (ES|QL `STATS` by day per source, StroomQL aggregates in monthly slices for other indexes), never
  fetched events, so 12 months is a few thousand numbers. Daily features: volume (events, active hours, sums of a
  numeric field such as bytes out), rhythm (first and last of the day in the person's zone, an hour-of-week profile
  per month), breadth (distinct hosts, destinations, apps, processes), novelty (first seen per value, by `MIN` per
  value then counted per day, so high-cardinality fields stay at a row a day). Checked first: coverage per source
  and month (retention), source-wide shifts (everyone's daily volume, so a pipeline change isn't the person's), the
  user field per index (skill, AGENTS, convention). Scored: robust z-scores against a rolling same-weekday baseline;
  change points (date and size of a lasting shift); Theil-Sen slopes; month-to-month rhythm distance; values started
  or stopped; leave and holidays from AGENTS or the skill, else long quiet runs reported, not scored. Refuses a
  score on fewer than about five baseline windows. The model gets at most about 20 ranked findings and a line a
  month; the daily profile and monthly rollup are workspace files (charts by the CSV Data Connection route), kept
  for re-runs, which add only new days. Drill-down is `activity_timeline` on the flagged days only.
* **Peers**: by the decorated `Organisation` (below; never by anything else), the group's daily median; findings
  where one person parts from it. Groups capped, asked past the cap. Population-scale learned baselines stay with
  ML products; their scores could come in as one more signal.
* **Sequences of acts** (`sequence_query`): sensitive files, then an archive, then an upload to a personal domain
  within an hour; a control disabled, an act, the control re-enabled; a privileged logon, mass deletes, a log
  cleared.
* **Sessions and following the data**: spans bounded by a key (agreed 2026-11-24: first to last event sharing a
  session id or a field value) and wider correlation keys (every leaf of an event, `Data[...]` by name, index
  fields) tie acts to one VPN, privileged or cloud session; file name, hash or size as keys follow a file from
  endpoint to proxy to cloud.
* **Categories**: personal cloud, webmail, job sites, anonymisers, archive and encryption tools, remote access: a
  category field the source has first; else the model classifies the distinct values once (cached, correctable,
  marked inferred, as activity characterisation does), the site's own list in the AGENTS doc or skill overriding both.
* **Access graph**: people and the resources they touch, clustered (Leiden, as for charts and characterisation):
  access outside one's cluster, or a resource reached from a new cluster; also peer groups learned from access.
* **Location**: impossible travel and new countries from sign-in, VPN and cloud locations from the index's geo fields (none: not available for that index); activity abroad while on leave.

**Context** (user, 2026-11-24: the site's reference environment resolves a person's identities, and processing
decorates events with the result)

* **The person id is an index field** (user, 2026-11-24): processing decorates each event with it, and it is
  indexed, so the tools work per person by filtering and aggregating on it in the index, with no expansion to
  accounts. Its field per index comes from the skill, then the AGENTS doc's `## Fields`, then convention, as the
  user field does; `activity_timeline`, `compare_activity` and `sequence_query` take a person field beside the user
  field. An index without it falls back to its user field, and the result says so.
* **Fallback: a logon id** (user, 2026-11-24), e.g. `user.name`, where there is no person id: every tool takes it
  instead (its field per index found as the user field is), and the result is by account, saying so ("by logon id"
  or "by person id"), with the accounts covered per source and the sources where nothing matched.
  * **Several ids at once** approximate a person (`alex.chen`, `adm-achen`, `alex.chen@corp.example`): filtered on
    all, each account kept visible in the results.
  * **Other accounts drop out** unless named: a person's admin or service-account use, where privilege misuse
    usually happens; the result says other accounts aren't included unless named.
  * **Forms differ by source** (`alex.chen`, `CORP\achen`, `alex.chen@corp.example`): matched counts per source;
    for a source with none, close variants found in its index (domain added or removed, case) are offered, merged
    only on the user's confirmation.
  * **Account flags parked** (user, 2026-11-24; linked, shared and orphan privileged accounts built since,
    2026-11-27, by `## Accounts` rules, behavioural linking and the identity source; renames and new accounts still
    parked): renames, new accounts, shared accounts and linked secondary accounts (e.g. `john.smith_a`) are not
    flagged. The tools count on logon ids being normalised and person ids
    being stable. Discussed for later: names only find candidates (token containment, the site's own naming
    patterns in an AGENTS `## Accounts` section; never fuzziness alone, as `john.smith1` may be another person),
    behaviour confirms (logons chained from the person's host, the person's personal hosts, the same
    `Organisation`; against: personal hosts of its own, another `Organisation`), renames also need a hand-over
    (one stops, the other starts, never active together), shared accounts need concurrent use on other people's
    personal hosts; always offered, never merged without confirmation; near-name decoys in the generator.
  * **Peers** by logon id, each counted once, the accounts named for the person under review left out.
* **Peers by `EventSource/User/UserDetails/Organisation`** (user, 2026-11-24), which processing decorates in the
  Event XML only, not the index, so it can't be grouped by in an aggregate. Peers are found in two steps: the
  people active in the window, from the index (one aggregate by the person or user field); then one event of each
  read back (`fetch_events`, its XML) for its `Organisation`, capped (about 200 people, asked past it), the map of
  person to organisation kept in the workspace and reused. The group's features are then aggregated in the index
  for those people (`IN` their ids), and each day's median taken in code. A skill or AGENTS doc may name
  another `UserDetails` element (`Unit`, `Group`, `Role`) for finer groups; `Nationality` and like elements are
  never a peer group or a feature.
* **No reference data lookup** (user, 2026-11-24): context not on events (a leaving date, leave, approved
  exceptions, sensitive assets) comes from the question, the skill's parameters or the AGENTS doc; leave not given is
  found as long quiet runs, reported, not scored. (Since 2026-11-27 the identity source gives a person's accounts
  from an index; other context still comes as text.)
* Change points are read against these dates ("breadth up threefold from 12 April, 41 days before the leaving
  date").

**The record per person** (parked for the future, user 2026-11-24: the ledger, the risk score over it, exceptions and
verdicts, and cases in annotations; recorded here so it can be picked up as designed)

* **Findings ledger, as events**: each finding (person, date, indicator, weight, evidence links to streams and events,
  the query and parameters that produced it, who or what raised it) is an Events XML record in a findings feed, a
  pipeline and an index. Append-only: a verdict, an exception or a withdrawal is another event against the finding.
  Stroom's stream ids, retention and permissions give the custody; dashboards, StroomQL, `compare_activity` and
  later analytic rules read it. Written by a narrow tool (`record_finding`: fixed fields, the site's findings feed
  only), each write approved by the analyst in the chat.
* **Risk score, a query over the ledger** at read time (weights times decay, summed per person), never stored, so it
  is always current and breaks down into its findings.
* **Cases in annotations** (user, 2026-11-24: annotations are the case system): a case per person (subject, status,
  assignee, labels, a collection per investigation, comments, history, retention), linked to the ledger's and the
  source's events; opened when a person crosses a threshold or by an analyst, the agent proposing it and the analyst
  applying it ("Review and apply").
* **Exceptions and verdicts** ("approved migration, until 2026-12-31", "confirmed benign") are ledger events that
  suppress or down-weight matching findings, so a false positive isn't raised every week.
* **Not Data Connections for the record**: JDBC and Athena Data Connections are read-only by design (a read-only
  pool, read-only statements), and an agent writing SQL is the larger risk; kept that way.

**Workflow, as skills**: a leaver review (the 90 days before a leaving date: compare against the person's year and
team, the exfiltration sequences, a timeline of flagged days, an evidence summary); a privileged user review
(sessions against tickets, new admin tools, logging changes); an alert triage (the person's baseline, peers, a
timeline around the alert). Later run unattended by analytic rules ([Skills run by analytic
rules](#skills-run-by-analytic-rules-future-2026-11-24)).

**Safeguards**

* Its tools sit behind their own tool policy, granted to the insider risk team.
* Aggregates and findings first; events fetched only for flagged windows.
* Findings are worded as indicators with evidence and an alternative explanation; the model never states intent or
  guilt (the guide and `check_skill`).
* No profiling by protected characteristics; peers by the decorated organisation only.
* The chat, its calls and files, the ledger and the case are the record of what was looked at and why.
* No tool acts against an account or a person.
* Not built: sentiment or "disgruntlement" analysis of communications (intrusive, often unlawful without grounds,
  unreliable); a grievance comes in as a date the analyst gives. Pseudonymised views (reveal with a reason,
  audited) are recommended but a core Stroom feature, for the Stroom developers.
* Findings may carry tags from a published insider-risk framework (CERT's indicators, MITRE's insider threat work),
  as text in the skill.

**Testing**: the timeline dataset generator (one invented endpoint format, loaded both through dev-node feeds and
straight into the e2e Elasticsearch, user 2026-11-24) runs 12 months for a few people with a written known answer:
a leaver (breadth widening, bulk downloads, personal cloud uploads, then the date); a disgruntled administrator
(out-of-hours sessions, a new tool, logs cleared); a curious viewer (lookups above peers); a compromised account
(new country and rhythm while on leave); a role change in month 5; a slow drift to later hours; two weeks' leave;
and decoys that must not be flagged (an approved migration with bulk transfers, an on-call week, a source-wide
pipeline change in month 8). Evals check findings against the known answer, change points within a few days. CMU's
CERT insider threat datasets are an external benchmark to add after checking their licence, off this branch as the
threat-hunting evals are.

**Proposed order**: the Network object fix and the empty-window hint; the dataset generator; wider correlation keys,
spans bounded by a key, activities for pairs; `compare_activity` and its template skills;
categories; the access graph; location. Parked: the findings ledger, risk score, exceptions and annotation cases.

**As built (2026-11-24; TOOLS.md "`compare_activity`", "`activity_timeline`", "`sequence_query`")**: in the proposed
order, the timeline package first, then the comparison package; the record per person stays parked.

* **The person, by person id or logon id** (`PersonScope`, `TimelineFields`): the person field from the call or
  skill, then the AGENTS doc's `## Fields` (`person:` or `person id:`), then convention (ECS
  `EventSource/User/UserDetails/Id` to `user.id`; the flat convention has none); else the logon ids by the user
  field. `activity_timeline`, `sequence_query` and `compare_activity` take `person`, `logonIds` and `personField`
  (and `userField`); each source or doc says "by person id" or "by logon id", by logon id with the accounts counted
  and "other accounts aren't included unless named". Close variants of logon ids (domain added or removed, case)
  are offered by `activity_timeline` only, never merged. Renames and new accounts are parked (logon ids
  taken as normalised and person ids as stable); linked, shared and orphan privileged accounts were built on
  2026-11-27 (`## Accounts`, the identity source).
* **The timeline additions** (part 2c's "Added for insider risk"): a Network event's object is its destination;
  the empty window's hint (`none_in_period`: each source's first and last events); wider correlation keys (every
  leaf, `Data[...]` by name, index fields); spans bounded by a key, automatic only for session-like keys, others by
  a source's `spanBy` (automatic domain or application spans flooded the charts); pair and key spans placed in
  activities.
* **`compare_activity`, a tool** (timelines group, search, Use; peers need View Data), from aggregates only: ES|QL
  `STATS` on Elastic Indexes, StroomQL on others, each time-bucketed query in monthly slices in parallel up to
  `joinWorkers`, as the user; hour buckets in UTC put in the zone in code, day buckets by ES|QL's `time_zone` (else
  a fixed offset, said), StroomQL's days formatted in the zone; every name and value quoted; each search removed
  once read. Defaults: a 30-day window against the 180 days before it, compared by the week; every Elastic and
  Lucene index the user can use with a person or user field; breadth fields the host, application and object
  fields found.
* **Checks before scoring**: coverage (a day the source holds no data isn't scored), leave and **approved
  exceptions** (`from..to: reason`, from the question, skill or AGENTS doc: not scored, and said), quiet runs of a
  week or more (reported), and the **source-wide** volume (everyone else's events per person, the person's own left
  out). A finding everyone shares (their change past the threshold the same way, at least half the person's relative
  to its level; a change point within 7 days) is **listed apart** as "Explained by the source", not ranked; only
  volume features (events, active hours, sums) are compared with the source, so categories, times and breadth
  never are.
* **Scoring choices**: robust z (median and MAD, the mean absolute deviation when the MAD is 0, ±10 for a constant
  baseline), a finding at |z| ≥ 3.5 and at least half the level (60 minutes for a time), z capped at 50 and shown
  "over 50" (a baseline with almost no spread makes the number meaningless); runs of consecutive window findings
  merged into one, so a month-long change is one finding; **change points** by the split of weekly means leaving the
  least absolute deviation from each side's median (2 weeks each side; weekly so quiet weekends aren't a shift),
  sized 3.5 or more, dated to the first day already at the new level; drifts by Theil-Sen over 4 months or more, one
  from zero not sized; the hour-of-week rhythm only with 5 baseline months; at most 20 ranked findings and a line a
  month, the rest in files (`profile.csv`, `monthly.csv`, `findings.csv`, `values.csv` under
  `/outputs/compare/<person>/`), and up to 5 flagged days for `activity_timeline`.
* **Peers**: opt-in (user, 2026-11-24: the main use is the person against their own baseline; `peers: true`, on in the leaver and privileged user review templates, off in alert triage and the activity comparison); `Organisation` by default (`Unit`, `Group`, `Role` allowed; `Nationality` and the like refused), read
  from one event each (`TimelineEventXml`), capped at 200 people a call: asked past it in a chat, the first 200
  read and said over MCP; the map cached in `/outputs/compare/peer-groups.json`; fewer than 5 peers not compared.
* **Categories**: an index's category field first (`categoryField`, the AGENTS doc's `## Fields` `category:`, the
  flat `Category` or an ECS-style `*.category` but `event.category`), counted row by row; else, only when
  `categories: true` is asked for, model side calls (batches of 100, at most 1,000 values a call, answers checked
  against a fixed category set, the values data), cached in `/outputs/compare/categories.json` and marked inferred;
  the site's list (`categoryList`, from the AGENTS doc or skill) overrides everything, then the analyst's
  corrections; per-source `<source>-categories.csv`. On by default where the source has a category field (the user,
  2026-11-24), never the model's classification by default; the notes say what was on by default and why.
* **Access graph** (`accessField`): the baseline's people and resources clustered by `Leiden` (made public for
  it); findings for window access outside the person's cluster and resources no one in it reached before; the
  cluster's people noted as peers learned from access.
* **Location**: `countryField`, the AGENTS doc's `## Fields` `country:`, `*.geo.country_iso_code`, else the flat
  `Country`; and on Elastic Indexes `*.geo.location` by ES|QL `ST_CENTROID_AGG`: new countries, impossible travel
  (over 900 km/h and 500 km; with countries only, two countries within 2 hours, said), activity abroad on leave.
  On by default where the source has a country field, said in the notes; "location isn't available" when asked for
  without one. No reference data lookups (dropped by the user), but for the identity source (2026-11-27), which
  looks up a person's accounts.
* **Times** (2026-11-24): a date alone is a whole day in the call's zone, an end date included (to the next day's
  start), so a one-day window is the same date twice; a time or expression is an exclusive end. A `baselineTo` date
  of the window's first day is read as the day before. Leave and exceptions also take `from - to`.
* **Cost**: per source per person over N months about 3N queries, plus N each for peers, categories and location,
  1 for the people active (and up to 200 cached event reads), 2 for access, 1 a breadth field: 12 months of one
  source with 2 breadth fields and everything on is about 75 queries, 5 sources about 375; a re-run asks only the
  days since the last held day (`CachedAggregates`, about 1 or 2 slices a query). 10,000 rows a slice; a slice cut
  short makes the figures "approximate", said.
* **Skill templates**: `activity-comparison`, `leaver-review`, `privileged-user-review` and `alert-triage` (the
  leaving date, leave and exceptions as parameters; findings worded as indicators).
  Channel templates (2026-11-30): `removable-media`, `external-email` and `print-volume`, every step a full call
  (runs: code). Each starts with `compare_activity` under the skill's `## Scoring` (volume, novelty and rhythm with
  working hours; print adds peers), and a population screen under the skill uses the same features and its Event
  chains (attach then write within 30m; archive then mail sent within 1h across indexes). Each then writes
  event-level findings (StreamId:EventId, medium confidence): removable media, a device attached then a file written
  to it on the same host, approved devices left out; external email, each day's mail with attachments to domains
  outside the organisation's and partners', from the timeline's kept fields, personal webmail domains a finding of
  their own; print volume, each day's printing outside working hours of at least `min_pages`, naming the
  repositories. Site specifics are parameters or placeholders; the Events schema terms (Install of Media, Copy to
  Media, Send of an Email, Print) are hints only. `check_skill` reports a Scoring line still holding a placeholder as
  `unfilled_placeholder`, not as unread. Insider dataset: `channelActs`, a stream of its own (plants P20003, P20004,
  P20002; decoys P20005, P20001, P20004), opt-in; e2e `TestE2eChannelSkills`; eval cases 130 to 132
  (`findings_file.not_contains`).
* **Done to them** (user, 2026-11-24): the actor stays `EventSource/User` (the default); events where the person is
  the target (access or a privileged group granted to them, a password reset, MFA changed, an account unlocked or
  changed by someone else, failed logons against their account) are read apart and opt-in (`includeTargets`, off by
  default in `activity_timeline` and `compare_activity`, on in the leaver, privileged user and alert triage
  templates), never mixed into the person's activity, volume, rhythm, breadth, sessions, periods, pairs,
  characterisation or peers. The target field per index (`PersonScope.target`): the call's or skill's
  (`targetPersonField`, `targetUserField`), the AGENTS doc's `## Fields` (`target person:` or `target person id:`,
  `target user:`), the ECS convention (`user.target.id`, `user.target.name`, from the User objects of Authorise,
  Create, Delete and Update; Authenticate's User stays out, as on a person's own logon it is the actor and drafted
  ECS indexes would lose it from `user.name`); by the target person id, else the logon ids by the target user
  field. The person's own acts on themselves (their own logon, a password they changed) are left out by the actor
  field. `activity_timeline`: one more read per source, a "done to them" lane per source labelled by type and who
  did it, rows in `spans.csv` and `actions.csv` with a `role` column (`actor`, `target`). `compare_activity`:
  daily features of what was done to them (all, by type, new accounts acting on them) scored as the others are,
  rises only, leave scored (things done to an account while its owner is away are the point), their own
  source-wide check (everyone's events done to them by someone else per person, ES|QL only), reported as a
  findings group of its own (`done_to_them`); about 2 more queries a month per source. `sequence_query`: a step's
  `role: target`. The generator draws target events from a stream of its own (`InsiderDataset.targetActs`,
  numbered after each source's own, so every existing event, the reduced dataset and its expectations are
  unchanged): the leaver's privileged group granted by an administrator on 2026-09-14, the compromised account's
  6 failed logons, a reset and an MFA device added by the service desk's account on the night of 2026-04-08, and
  the service desk's resets of background people as noise; indexed as `user.target.id` / `user.target.name`
  beside the actor's `user.id` / `user.name`; in the dev node's cloud files (as Azure audit records with
  `ObjectId`, which the dev node's translation doesn't yet map to a target); the known answer's `targets`,
  `target_noise` and `target_events`. Eval case 87 (was anything done to the leaver's account in the month before
  she left; `compare_activity` with `includeTargets`; findings matched against `done_to_them` by
  `done_to_them: true`).
* **The dataset generator** (stroom-app e2e `InsiderDataset`, `InsiderRecords`, `AbstractInsiderE2eTest`,
  `TestInsiderDataset`): 12 months (2025-11 to 2026-10) of 6 scenario and up to 30 background people in 3
  Organisations; the person id indexed as `user.id`, the `Organisation` in the Event XML only; five sources (an
  endpoint agent in an invented format, a Netskope-style proxy CSV, NetScaler VPN, Azure/Office 365 audit JSON,
  Delinea PAM XML) with logon ids whose form differs by source; the plants (the leaver, a disgruntled
  administrator, a curious viewer, a compromised account, a role change, a drift, leave, one-offs, a new host) and
  the decoys (an approved migration, an on-call week, a source-wide pipeline change on 2026-06-15) in a known-answer
  JSON. The e2e tests use a reduced form (11 people, scale 0.3, a few weeks); the dev node's files (about 524 MB,
  month files, `known-answer.json`, and `reference-accounts.csv` as decoration input only) are under
  `.ai/data/insider-dataset/`, regenerated with `INSIDER_DATASET_DIR` (and `INSIDER_DATASET_NETSKOPE`) and
  `TestInsiderDataset.writeTheDevNodesFiles`. e2e `TestE2eInsiderTimeline`, `TestE2eCompareActivity` (ES|QL and
  StroomQL agree) and `TestE2eInsiderCompareActivity` (the plants found, the decoys not flagged).
* **Eval cases** (generate kind `insider_events`): 79 (the leaver's week as a timeline by person id), 80 (what
  P10006 was working on on 2026-09-16), 81 (the leaver's VPN session at night), 82 (an archive, then a personal
  cloud upload over 10 MB within an hour), all listed; 83 to 86 (`compare_activity`: the leaver before leaving, the
  curious viewer against the team, the compromised account in April, the decoys not flagged) were written before
  being listed in `EvalCases.IDS` and are listed now. Since 2026-11-24 (after the Haiku and Sonnet runs, every first `compare_activity` call refused
  for the flat index's `PersonId`) each has the site's AGENTS doc beside its index (the case key `agents`, written as
  a Documentation doc named AGENTS in the index's folder before the question, removed after,
  `AbstractEvalTest.questionData`): `## Fields` `person: PersonId`, `user: UserName`, `host`, `action`, `category`,
  `country` (and `target person`, `target user` for 87), so neither the user nor the references name the fields;
  the flat field convention is unchanged. Case 83 no longer expects the access graph's `access:Site` (the question
  doesn't ask for it). Case 87 is scored by what the answer says, not the tool (both models answered by a
  `search_events` on `TargetPersonId`, a sound route): `answer_must_say_all_of` the group "Finance Data Admins" and
  who granted it (P20002 or their account), in a reference run against the tool results; the flat records' Object
  holds the group (it held nothing for the grant before, so no answer could name it).
* **Not built**: the record per person (parked, below); a `check_skill` rule against stating intent or guilt (the
  tool's wording and the templates only, so far); the tools' own tool policy (the safeguard above); charts of
  `compare_activity`'s CSVs through `propose_timeline_dashboard` (it takes the timeline's tables only); speed from
  numeric latitude and longitude on non-Elastic indexes; flags for renamed, new, shared and linked secondary accounts (parked).
  Characterisation quality on the generated data is poor (clusters such as "Chrome"), the existing behaviour; cloud
  sign-ins have no logoff, so their starts are unpaired.

### Many feeds, shared translations and the timeline's reading (decided 2026-11-25)

Decided with the user (2026-11-25) after a read-only audit of single-feed assumptions (findings below) and a review of
how `activity_timeline` reads its data. The review page: https://claude.ai/artifact/HbzfSMPawDRqEEsAwviaME. Feeds of
one source may be split along any line (an organisation, a security boundary); several feeds may go into one index;
one translation may serve several feeds (a processor filter selecting several, several pipelines naming one XSLT, or
child pipelines inheriting it); a feed may be translated by successive versions, which can run at once (some agents
still post to V1.0 while others moved to V1.1); a pipeline may chain several XSLTs.

**Principles**

* **Derive, don't register.** No registry of feeds, pipelines and documents: users move and rename them after
  promotion. Relationships come live from Stroom's own facts: processor filter expressions (`ProcessorFilters`,
  `PipelineFeeds`; never Stroom's dependency service, which records only `docRef` terms), stream meta, pipeline
  properties (effective, inherited included), Explorer by UUID. The build record is the build's history, not the
  authority on where documents are now.
* **Data on what it describes.** A translation's mapping is a hidden block in its XSLT's description (as built
  feeds already have it); its event type catalogue stays in its source notes doc, and the translation XSLT's
  description holds a hidden link to that doc by UUID (for built and inducted translations alike), so the catalogue
  is found from the XSLT wherever either is moved. The user's own description text is kept; only the tools' marked
  blocks are replaced.
* **Provenance by stream.** An indexed event's feed, producing pipeline and parent come from its StreamId's meta
  (one batched lookup of the distinct streams in a read), and through the producing pipeline its XSLTs' mapping,
  catalogue and index plan. Never by feed name or index alone.
* **Exact by default; no guessing.** Logon ids match exactly; other written forms only by the user's word
  (`logonForms`), as a transform scripts every event in the period. A person id is the preferred key.

**XSLT stages.** Every pipeline's XSLTFilters are classified by what they read and write: pre-process (records to
records, e.g. unpacking nested JSON strings), translation (records to Events), decoration (Events to Events, e.g.
`UserDetails/Id`), indexing (Events to documents). Exactly by stepping one sample record (where the event-logging
namespace first appears), else by the XSLT's output namespace. Every tool uses it: the existing translation offered
(`ExistingTranslations` took the first own XSLT, a pre-processor where there is one), `rebuild_mapping`, the survey
and the catalogue's conditions (read at the translation's input, the pre-processor's output), where kept blocks go
(translation: mapping and source-notes link; indexing: plan), new versions (the chain kept whole), field provenance
(decorated fields from the decorator).

**Field lookup** (`TimelineFields` and every tool finding fields): the call or skill, AGENTS `## Fields`, the index
plans of every feeding pipeline, the index documentation's From column, the field conventions (labelled, with the
`## Fields` line offered), then per-event Events XML for what is still unmapped. Several pipelines feeding one index
are all read: where their mappings agree, one field; where they differ, each pipeline's field for its own streams,
said in the result. Plans are read from effective (inherited) properties.

**Several feeds in one build** (onboarding two or more feeds at once):
* Every source feed is surveyed (the plan's `next` works through them; "surveyed" needs each); their shapes are
  merged as a union, and each feed's differences from the others (fields in some only, record kinds, formats, time
  zones) are shown for the user to confirm; per-feed time zones allowed.
* Dormant feeds (no stream for a while, by their own dates, never by name) are included like any other, their
  streams and volume stated.
* Coverage (survey, `check_events`, `verify_index`) is reported per feed.
* AGENTS rules from different feeds' folders that conflict for the shared documents are asked about, per conflict.
* Shared documents go in the feeds' folder where they share one; otherwise the user chooses the first feed's
  folder or another.
* One shared index or one per feed: the feeds' read permissions are compared first (a shared Elastic index merges
  their access); where they differ, one per feed is proposed and merging needs the user's explicit choice with the
  consequence stated; where they match, asked.
* An index template for an index fed by several pipelines merges every feeding pipeline's plan; a type conflict
  between plans is refused, naming both.

**Promotion with shared or concurrent versions**:
* A new version moves only the build's feeds: the old version keeps the feeds and pipelines outside the build,
  named in the review; never advise retiring a filter, pipeline or XSLT others still use.
* Filters cover the build's source feeds (not only those sampled): one filter per pipeline, each feed a
  `Feed is <feed>` term under OR (tracked dependencies; never text or dictionary terms). Each feed's streams and
  volume are stated before a filter can run (a new filter reprocesses every matching stream not yet processed).
* Where old filters select any of the same feeds, the new filter is created disabled and the switch-over is the
  user's (in-flight tasks make it unsafe for the agent): the next steps say the new filter has been drafted,
  disabled, and give the order with a link to each step: remove these feeds from these old filters or dictionaries
  (each linked; a dictionary's other users named), let their in-flight tasks finish, enable the new filter. The
  tools edit no old filter or dictionary. The switch-over stays manual (decided by the user, 2026-12-02, L-02); its
  steps say what changing the old filter costs: streams arriving between the new filter's start T and the change are
  processed by both versions, those the old filter had not taken when changed by neither. Where the new filter reads
  from T and the old filter selects only the moving feeds, the step is to set the old filter's max create time to
  T minus 1 ms (Stroom includes both ends), shown with the time, rather than disabling it: no gap, no duplicate, and
  no wait on its tasks. `build_status` reports any feed selected by two versions or by none, and
  the old filters' tasks still running. A brand-new feed's filter is enabled as before.

**Induction** (an existing hand-written translation read into a mapping and catalogue without a new version):
written without asking (only hidden agent blocks change; needs Edit on the XSLT): the mapping and the source-notes
link in the XSLT's description, a source notes doc beside the pipeline. The survey covers every feed of every
pipeline using the XSLT; the catalogue records the feeds it was checked against.

**Timeline roles in the catalogue.** `catalogue_event_types` gives each event type a timeline role. Where its
EventDetail element and Action settle it (the schema's table), filled in and listed; the user is asked only for
types the schema doesn't (focus, vendor-specific), in the catalogue's set-at-a-time form. The timeline's roles:
the call or skill, the catalogue of the stream's producing translation, an AGENTS doc, else classified for this run
and offered as AGENTS lines.

**Timeline reading (replaces 2c's "Classified from the Events XML" first)**: fields mapped once per index as above;
one scan per source (roles assigned in memory, not a scan per role); roles by event type; content per event (URL,
path, title, message text, what characterisation classifies) from mapped fields; Events XML only for paths still
unmapped and only for the events shown or characterised, the result naming the path to add to the plan. Long
ranges: above the events cap (from the first/last aggregate and a count) a per-day overview by aggregation comes
first, the user picking days for detail. Sources over MCP: a skill's or AGENTS doc's default, else only the indexes
holding the user's events and the fields needed, up to about 10, beyond which the model chooses.

**compare_activity over several feeds.** The baseline is the person's activity across every feed of the source;
coverage is by day across them (a day with no events from any feed is a gap, not quiet); peers by the
Organisation field, never by feed; each feed's first and last day listed.

**As built (2026-11-25, timeline reading pending).**
* Foundations: `XsltStages` (pre-process, translation, decoration, output (reads Events, writes no `Events`/`Event`,
  e.g. a flattener; the last non-Events XSLT is output when a producer, writer or appender follows it), indexing, UNKNOWN where the XSLT can't be read;
  by content, or by stepping one record); `DataSourceDocumentation.feedingPlans` (every feeding pipeline's plan from
  its effective indexing-stage XSLT, read once a call); `TimelineFields` (`Found.byPipeline`, the From column as
  `INDEX_DOCUMENTATION`); `StreamProvenance` (batches of 500, as the user; unseen streams counted, never named) and
  `timelineRoles`; `SourceNotesLinks` (the hidden `source notes` block, `{uuid, name}`, by the promoted UUID for a
  working copy); `FeedingPlanMerges` (templates).
* Promotion: `PromotionSwitchOver`, `FeedVolumes`, `PromotedFeeds` (the session's feed selection for
  `build_status`; derived, so a new session has nothing to report); every filter is created disabled, as before
  (confirmed by the user): brand-new feeds get the Enable button, overlapping ones the ordered switch-over.
* Several feeds: a new tool, `compare_feeds`, and the plan step `feeds_compared`; one index per feed is one indexing
  pipeline per feed (`FeedIndexes`; it serves Lucene too, readers are separated by each index doc's permissions, and
  in a build `{feed}` would fill with the test feed's name); dormant is over 30 days since a feed's own last stream;
  unknown read permissions count as differing; the test feed keeps `<first feed>-MCP-TEST`, its settings said.
* Induction: the third start choice of `catalogue_event_types`, "describe it in place" (no new tool or build kind);
  `XsltUsers` (pipelines running the XSLT, their feeds, an estimate at roughly 30 s a survey call); the source
  notes moved beside the pipeline, the build keeping a working copy; the drift check passes a mapping read from the
  same XSLT (`inducted.xslt`); a raw survey made before a pre-processed start is stale.
* Timeline reading: `RoleConditions`, `StreamFields`, `TypeRoleLookup`, `TimelineReading`, `TimelineOverview`; AGENTS
  `## Event types` and `## Sources` (`- timeline:`, read from the root doc over MCP only). Choices made in the build
  (the user to confirm): an event's field is its stream's producing pipeline's where that pipeline is one of the
  plans', else the plan field the document holds (an indexed StreamId is an Events stream, produced by the
  translation, and telling its indexing pipeline needs the processor filters, Manage Processors); the Events XML is
  still read for the type of events nothing else settles (capped), so indexes like eval 78's work over MCP without a
  model; role conditions compare values exactly in memory (Elasticsearch analysed text fields); the pre-count is one
  ES|QL query per source each run; a feed's joining or leaving suppresses change points within 7 days.
* Population screen (2026-11-26, from a node test where the model screened with esql_query alone): a mode of
  compare_activity (`scope: population`; decided with the user: 12 months, the top 10, peers opt-in, `rare` off
  unless a field is named, rare = at most max(3, 1%) of people); the ranking rules in TOOLS.md, tuned on the insider
  dataset (the user to review as policy, with the 182-day window); the dataset gained a CDN stream; eval case 111
  (one flat index, as the harness takes one; Feb to Oct 2026, a smaller scale: a 12-month 12-person index ran the test
  JVM out of heap) scored against the known answers (`expected.screen`).
* Eval cases 102 to 105 (several feeds: `setup.hand_written.other_feeds`, `expected.several_feeds`) and 106 to 109
  (in place: `description`, `pre_process`, `shared_with`, `expected.in_place`).

**As built, evening (2026-11-25).** Eval-driven hard gates (the user's rule for repeated slips): promote_build refuses
an in-place build with nothing new and an uncatalogued build on an existing hand-written translation; copy_pipeline
refuses a misplaced version name and the described pipeline; draft_translation_mapping is refused after a copy or
in-place start (lifted when the read-back fails); the catalogue and saves wait for the read-back; propose_skill
refuses a user who can't apply the change; a failed Event chains check stops a skill run. Defects found by the runs:
a false "no longer writes the vendor's code" warning for read-back event types, `ignored_fields` not respected by
the sample check, the timeline roles asked only in a table, an Event chains user field, the 109 scorer. Built from
decisions: stepping validates Events with no schema filter after the translation (`MergedPipeline.downstream()`
follows links: a relinked-out schema filter no longer counts); induction skips Content Store packs (a GitRepo with
store metadata) and writes git-synced ones; imported functions wrapping stroom:lookup or stroom:http-call count as
lookups (`XsltLookupAnalyser.importedCalls`); IndexingTrace (processing user), the XML-path fallback and EventDedupe
in the timeline; field-coverage boundaries and logonForms in compare_activity; logonForms in sequence_query (actor
and target steps); two CEF forwarder shapes (`CefHandoff`, `CefChains`) with `PipelineInheritance` facts; the last
non-Events XSLT staged by its next element; in-place builds promote only new documents; a failed read-back offers
drafting anew. Eval case 110 (a two-stage CEF forwarder, `setup.forwarding`).

**Audit findings** (HEAD ba5e771df6): promotion advised disabling the earlier version's filters while they still
translated other feeds (`PromoteBuildTool` 780-811), and listed old indexing filters likewise
(`PromotionProcessing` 112-140, 233-290); new filters covered only the sampled feeds (`PromotionProcessing`
333-352); an index template came from one pipeline's plan and a same-name one replaced it (`ProposeIndexTemplateTool`
254-283); the plan surveyed only the first feed and any one survey passed (`BuildPlan` 791-795, 1275-1279); the
existing translation offered was the first filter match, not the newest, and never said it served other feeds
(`ExistingTranslations` 127-185); one mapping per field name (`DataSourceDocumentation` 172-182,
`IndexDocumentation` 157-168, `TimelineFields` 147-152); plans read from added properties only; compare_activity
judged no-data index-wide; only the first 3 feeds checked for an existing translation (`StroomBuildFacts` 761);
layout, test feed and format feed from the first feed; the verification dashboard has no stream term. No test
exercised several feeds into one index, one translation serving several feeds, or successive versions.

### Timeline periods (decided 2026-11-26)

Decided with the user (2026-11-26). An activity timeline gains *periods*: a state the person was in (a remote
session, on site, elevated, a device attached, on a call), from a start event to an end event. A period says nothing
by itself of whether the person was active; it is worked out in code beside the sessions, worded by the model, and
given to the characterisation as context ("worked on the finance proposal, during a remote session on host01").

**Roles and what they imply.** One role per event type (the catalogue's `timeline_role`, a call's `typeRoles`, a
skill's Event chains, an AGENTS doc's `## Event types` line, an event code's classification), with fixed
implications (`TimelineRole#impliesActivity`, the sessions' `isActivity`):

| Role | Implies |
| --- | --- |
| `focus`, `action`, `open`, `close` | the user is active |
| `active`, `idle` | attention: active from here, idle from here |
| `period_start`, `period_end` | a period of its kind starts or ends; no activity |
| `ignore` | nothing (left out) |

`focus` is kept for its shape, which no other role has (decided by the user 2026-11-27): attention moved to
something (a window, tab, application or control) and stays there until the next focus on that host, so a focus
session says how long attention stayed, not only that the user was there; it implies the user is active, so a focus
event counts as both. A transient, frequent signal (a mouse hover) is no focus: an action at most, and likely noise.

**Kinds and keys** (`TimelinePeriod`). A period role has a kind: a fixed identifier (lower case, `[a-z0-9_]`, at
most 40 characters), so periods can be searched, counted and compared. Well-known kinds, each with its default key:

| Kind | What | Default key |
| --- | --- | --- |
| `remote_session` | VPN or remote desktop connect to disconnect | `host\|SessionId` |
| `on_site` | physical access enter to leave | `Location/Site\|Location/Building` |
| `elevated` | privilege gained to dropped | `host, RunAs/Id` |
| `device_attached` | storage or a device inserted to removed | `host, Device/Id\|Device/Name\|DeviceId` |
| `call` | a call or meeting joined to left | `SessionId` |
| any other (custom, the user's or the agent's) | as named | `host` |

* A key is parts separated by `,`, each part alternatives separated by `|`, the first with a value used; `host` is
  the event's host; a path matches an event's key path ending in it (`Location/Site` matches
  `EventSource/Door/Location/Site`) or a Data entry of that name (`SessionId` matches `Data[SessionId]`). A part with
  no value is left out; a key with none is the kind alone (one at a time). The values come from the events' keys
  (`EventXmlClassifier.Classified#keys`: the Events XML's leaves, the index's fields). An index's fields a key may
  name (a part of a call's typeRoles key, or of a well-known kind's default key, that is a field of the index) are
  fetched with its events, so a flat index's periods pair by them (`period_start on_site by Site, Zone`; found
  building eval case 113, 2026-11-27: they weren't fetched, so its keys were empty). The account is the timeline's
  own person, so a default key names it only where an event names another (`RunAs`).
* A role may give its own key (`timeline_period_key`; `by <key>` in the text forms) where the default doesn't fit.
* Pairing is by kind and key, across hosts and sources: entering by door A-1 and leaving by A-4 pair at the site.
  An end closes the open start of its kind and key. Separately logged enter and leave events are expected.
* **Unpaired**: a start with no end closes at the next start of the same kind and key, else at the timeline's
  period end, marked `end not seen`; an end with no start opens at the timeline's period start (or the end of the
  last period of its kind and key, where there was one, so a repeated end doesn't overlap it), marked
  `start not seen`.

**The schema's table** (`TimelineRoles`, `EventXmlClassifier`): Authenticate `Connect` and `Reconnect` move from
`active` to `period_start remote_session`, `Disconnect` from `idle` to `period_end remote_session`; `Logon`,
`ScreenUnlock` stay `active`, `Logoff`, `ScreenLock` `idle`. Nothing else of the schema starts or ends a period it
names both ends of (`ElevatePrivilege` has no end Action, so it stays asked).

**The catalogue** (`EventType`): `timeline_role` takes `period_start` and `period_end`, with `timeline_period` (the
kind, required with a period role) and `timeline_period_key` (optional; the kind's default otherwise). A proposal
gives them as any role is given (`timeline_role: period_start, timeline_period: on_site`, or the role's text form
`period_start on_site`), kept as given (`FROM_GIVEN`). The set's form asks, in its existing role question, only for
what the schema doesn't fill in (a door's enter and leave, a USB insert and removal, a call joined and left), the
roles listed with `period_start <kind>` and `period_end <kind>`; the summary lists the filled-in roles with their
kinds (`period_start (remote_session)`), for the user to change, and says once which kinds there are.

**Text forms** (a call's `typeRoles`, Event chains `- <source>: <type> is <role>`, AGENTS `- <type>: <role>`, the
model's event-code classification): `period_start <kind>` or `period_end <kind>`, optionally `by <key>`
(`TimelinePeriod.RoleText`). Each role is one short clause in the role lists the model is told (`EventCodes`).

**Computation** (`TimelinePeriods`, beside `TimelineSessions`): the period events take no part in the sessions,
pairs, key spans, activity periods or pair inference (they imply no activity, so they neither start, keep alive
nor end a session). Each period: its id (`pr<n>`), kind, key, start and end, how each end was seen (`seen`,
`start not seen`, `end not seen`), its hosts and sources, its evidence events (start and end, by StreamId:EventId),
the types of its start and end events, a plain fallback label (`remote session, host01`) and the model's
description where there is one.

**Output.** `periods.csv` (period, kind, key, start, end, start_seen, end_seen, label, description, lane, host,
source, events, start_event, end_event); each period a row of `spans.csv` (kind `period`, its lane the kind's words,
e.g. `remote session`, labelled by its description) and of `activities.csv` (activity `pr<n>`, `activity_label`
the kind's words, split at midnight as activities are, `bar_label` its description), so the existing charts
(gantt_chart and the dashboard's timeline chart, both lane- and colour-by-column) draw them as bands of their own:
a lane per kind in the activities-by-activity and the spans views, beside the activities in the by-day view. The
result: the periods by kind, and each (up to 20 in JSON, 10 in the chat) with its kind, key, times, ends seen,
description and evidence.

**Wording** (`PeriodWording`, a side call as `ActivityCharacterisation`'s, under the same choice: only where the
user agreed to the model for the characterisation; else the fallback labels). The facts are data: the periods'
ids, kinds, keys, times, ends seen and their evidence events' types and key values (at most 8 a event, each cut to
100 characters); the answer `{"<period id>": "<description>"}`. Checked in code: an id given, one line, at most 120
characters (said in the prompt; a longer line shortened at a word), naming each key value, no clock time or date (the times are the code's); any other answer keeps the
fallback label, counted in the result. It can't add periods or change their kind, key or times: those are held by
the code and shown beside the description, with the evidence. Cached in the characterisation's cache by the facts.

**Characterisation context.** Each loose item is given the periods it fell in (`during`); each activity's profile
for naming the periods overlapping its sessions, the naming prompt allowing a name to end with them ("Finance
proposal, during a remote session on host01"). Activities ("viewed real-estate websites") still come from the
characterisation; a period is never an activity.

**Insider and compare follow-ups (noted, not built).** compare_activity's baseline and screen could count periods
by kind (remote sessions a week, nights on site); "on site but no logon" and "a device attached then a copy" as
sequence_query steps over periods; ElevatePrivilege's end from a source's own type; the insider dataset's badge
and USB events given period roles. Periods in compare_activity (the user, 2026-11-26, follow-up only):
code-derived period features (remote-session hours and their out-of-hours share, on-site hours, elevated time,
device attachments) against the person's own baseline, computed from events with a per-day cap and cached per
person and day; peers by aggregate approximations only (counts of connects, enters and inserts by hour); the
model-worded themes never comparison features, only explaining findings by linking a flagged day or hour to the
timeline's spans; exclusions applied to the aggregates too.

**Migration.** Nothing stored changes form: a role filled in from the schema (`FROM_SCHEMA`) is filled in again
whenever it is read (the timeline reads `TimelineRoles.settled`), so existing catalogues' Connect types become
`remote_session` at once and are written so on their next confirmation; a role given (`FROM_GIVEN`) is kept, as
are AGENTS lines, skills and kept event-code classifications.

**Tests.** JUnit: `TestTimelineRoles` (the table, settle and refill, the form and summary words), `TestEventType`
or the catalogue's tests (read and write of the kind and key, a period role without a kind refused),
`TestTimelinePeriod` (kinds, keys, the text form), `TestTimelinePeriods` (pairing by kind and key across hosts,
unpaired both ways, a repeated start, no activity implied), `TestTimelineSessions` (period events in no session),
`TestEventXmlClassifier` (Connect, Disconnect), `TestPeriodWording` (the checks), `TestActivityCharacterisation`
(the `during` context), `TestActivityTimelineTool` (the tables and result). E2e: `TestE2eInsiderTimeline` (the
VPN's remote sessions of the insider dataset: Connect and Disconnect by SessionId), the eval references of the
timeline cases where their results change.

#### Thematic spans and levels of detail (activities view; decided 2026-11-26)

Asked for by the user (2026-11-26), for the activities view only (the detail view stays as it is: it is less
interpretive). TimelineSpans starts a new activity period whenever its label (a domain) changes, and only the
characterisation groups them, at the activity level; so "viewed real-estate websites" over interleaved visits to
three sites was three runs of bars. The activities view now assembles thematic spans over the finer spans, and
keeps the finer ones underneath, each naming its parent.

* **Levels**: 1, the activities (as `activities.csv` has them, with the period bands); 2, thematic spans (similar
  sites, one document's sessions); 3, the finest spans and sessions, as today. A level-2 span's parent is the
  activity most of its time is in; a level-3 span's is its thematic span, else its activity.
* **Merged in code** (`ThematicSpans`) where spans on one lane, each within the idle cap of the group so far
  (interleaved with others allowed), share a fact: the same category (an event key whose last part is `category`:
  an index field so named, e.g. `Category` or `url.category` but never ECS's `event.category`, is fetched with the
  events; found building eval case 114, 2026-11-27: it wasn't, so only the model could join the sites), the same
  registrable domain (`www.` and `m.` and other
  subdomains dropped; a two-letter country suffix under a short second level, e.g. `com.au`, kept whole: format
  knowledge, no list of sites), the same document (an artifact of its titles, as the characterisation normalises
  them), or two or more shared significant terms of their titles or search terms. A group of two or more is a
  thematic span, its description the shared fact.
* **The model decides the rest** (a side call, as the characterisation's, under the same choice): runs of up to 8
  neighbouring units on a lane (a code group or a lone span), each within the cap of the last, with their labels,
  domains and titles (data, never instructions) and the periods they fell in; each run answered
  `{"run": "<id>", "answer": "one" | "separate", "description": "...", "confidence": "...", "evidence": "..."}`.
  Checked in code: a run given; `one` only at high or medium confidence; a description of one line, at most 80
  characters (the limit said in the prompt; a longer line shortened at a word, not refused, so a run's split
  stands: seen in eval case 115 on Haiku, both runs' parts lost to lines of 90 and 126 characters), with no clock
  time or date; evidence naming at least one of the run's labels or domains. A run made
  one covers exactly its units' times; anything else leaves them separate. Cached by the run's facts.
* **Output**: `activity-levels.csv`: every level's rows (the activities and period bands at 1, the thematic spans
  and runs at 2, the finest spans and point events at 3), each with its `id`, `level` and `parent`, labelled by its
  own label (`bar_label`), laned and coloured by its activity's label, with how its members were chosen (`how`:
  code's rule, or the model's confidence and evidence) and its event count; `activities.csv` unchanged (level 1).
  An activity of loose items alone (messages, commands: in no span of it) has its level-1 row and its
  `activities.csv` bar from its items' times (those within the idle cap of each other one interval, split at
  midnight), its evidence its items' text where it has no artifacts, so its runs' parent is a row (found building
  eval case 115, 2026-11-27). The result counts each level. Both open at level 1 (the user, 2026-11-26).
* **Traceable** (the user, 2026-11-26): every span at every level, and every period, has a stable id and a parent;
  `events.csv` gives each event's spans (`span`), its thematic span or run (`merged`), its activity (`activity`)
  and the periods it fell in (`periods`), with its StreamId and EventId, so "which events make up the span about
  xyz" is a filter of one table; the result says so in one line.
* **Less or more detail in the chat** (decided by the user 2026-11-26): the activities view's ready chart is drawn
  from `activity-levels.csv` with its levels, and the chat's chart (`AiGanttChart`) has "Less detail" and "More
  detail" buttons (disabled at the ends) that redraw it with the tasks of level at most the one chosen, from 1. The
  block carries each task's level and parent in a Mermaid comment straight after it, as `%% events` does
  (`%% level <n> | <parent id>`; `MermaidGanttParser`), so other apps draw it as before and a block with no levels
  draws as today, with no buttons. gantt_chart takes `level` and `parent` columns. The spans view's charts have no
  levels and no buttons.
* **Runs of point events** (the user, 2026-11-26): level 3 holds the actions themselves where they are a source's
  own record (a message, a command), level 2 their runs: events sharing a thread key (a conversation, channel or
  recipients; a shell session, a parent process, a session id; a catalogued source's own key field, else host and
  account), split on gaps past the idle cap, each run a span from its first event to its last, at least 3 events.
  The model characterises each run's content in the batched, cached side calls ("discussed the Q3 budget with
  Alice", "listed directory users and exported them to CSV"), may split a run where its topic changes (at an event
  of the run) and join runs into themes across sources (level 1); the text is data, excerpts cut to the
  characterisation's cap, every description citing its evidence (event ids of the run), checked in code; a split
  run's parts each keep their own evidence in `how` (found building eval case 115, 2026-11-27: each part carried
  the whole run's). A flat index's command-line field (its last part `command` or `command line`, e.g. `Command`,
  `process.command_line`) is fetched with the events: the event's `Command` key, as the Events XML's
  `Process/Command`, and its text where it has none of its own, so commands run as messages do (eval case 115).
* **Noise** (the user, 2026-11-26; both views, to declutter the timeline and to spare the model): right after the
  events are read and classified, before the sessions, spans or any model call, event types (or a type at one
  object, where the type is at others too) that are very noisy are found in code (`TimelineNoise`) by statistical
  and structural signals only: a high rate an hour, regular intervals (a low spread of the gaps), near-identical
  repeats, no window focus on the host within the idle cap before them and no other activity near, a service
  account as a field says (never a list of names), the same pattern on many hosts at once, background requests
  with no page or title change. A pattern of at least 30 events and 5% of the timeline's is noise where it shows
  two kinds of signal, one of them saying its events are alike or not the person's (repeats or background
  requests, a service account, many hosts): rate and regularity alone never are (seen in the insider e2e: a
  steady scripted download of many documents, the planted exfiltration, was proposed while regularity sufficed).
  Proposed, never dropped unasked: in a chat, one short form, every pattern ticked by default (one click leaves
  them all out, or the user unticks some), each with its count, share, signals and examples; over MCP, or with no
  form, listed in the result (`noise_proposed`), not left out. The user's answer is kept, either way, for the
  chat (`/outputs/timelines/exclusions.json` in the chat's workspace: decided by the user 2026-11-27, another chat
  is asked afresh), so the chat's later runs start decluttered and ask nothing again; the result says what was left
  out and how many (`excluded`). Exclusions shared by everyone are written as `## Exclusions` lines
  (`- <event type>: <object>`, the object exact or a prefix ending `*`) in the AGENTS doc where an index is (that
  index's timelines) or in a skill (every source of its runs): applied first with no form, never proposed as noise,
  each said with the doc or skill it is written in; check_instructions points out a line naming no object (a whole
  type is an `## Event types` line's `ignore`). Accepted noise isn't offered for recording there (the user's
  choice, 2026-11-27).
* **A period's key from the codes' classification** (decided by the user 2026-11-27; seen in eval case 119 on Haiku
  and Sonnet: the badge codes classified as on-site periods with no key): the side call classifying a source's
  codes is shown its keyword fields and may end a period's role `by <field>, <field>` (checked: fields the index
  has, at most three, else the kind's own key). The first read didn't fetch them, so they are read again (one more
  scan of the source, only the code's field and the key's) and joined to the events by their documents, so the
  periods are keyed in the same run; the key is kept with the classification.
* **Unmapped fields** (`TimelineFieldHints`, decided by the user 2026-11-27; seen in eval cases 113 to 115 on Haiku
  and Sonnet: `UserName`, `Host`, `Object` and `EventCode` unread, the first call refused, the codes unclassified):
  where nothing names a thing's field (the call, `## Fields`, an index plan, the index's documentation, a
  convention), the fields whose names have its own words and at most one more (`UserName` for user, `EventCode` for
  event code; the time, StreamId and EventId fields and those already read left out; never a list of vendors'
  names) are named for the calling model (`not_mapped`, and in the no-user refusal), never used unasked. A later
  call in the same chat that still leaves the user's or the event type's field unmapped puts them to the user in
  one form; the answer is used, kept for the chat (`/outputs/timelines/field-hints.json`) and offered as `## Fields`
  lines. Over MCP, the names only.
  *Judged in the build:* the exclusion is kept as a timeline-level filter, not written into the catalogue as the
  event type's `ignore` role: the timeline doesn't write source notes, and a role given there would hide the type
  from every timeline of every user; the user's own `ignore` in the catalogue (or an AGENTS line) does that.
* **Less or more detail on the dashboard** (`TimelineDashboardConfig`, the activities Data Connection drawn from
  `activity-levels.csv`): a List input (`list-input`, key `level`, values 1, 2 and 3, default 1) beside the query,
  whose term `level <= ${level}` the parameter fills, so the chart and table redraw with more or fewer bars. Real
  "less" and "more" buttons on the chart need new code in the visualisation (a control that sets a dashboard
  parameter, which Stroom's visualisations can't do today) or in GWT: not built.
* **Tests**: `TestThematicSpans` (grouping by each fact, the cap, interleaving, the model's runs with a scripted side
  call and every check), the levels and parents (`TestTimelineTables` or `TestActivityTimelineTool`),
  `TestTimelineDashboardConfig` (the input and the term), `TestMermaidGanttParser` and `TestAiGanttChart` (the
  level directive, the filtering and packing by level), the point-event runs with message and command fixtures and
  a scripted side call, `TestTimelineNoise` (each signal, the proposal, the exclusion before the side calls with the
  items counted before and after, kept across re-runs), e2e `TestE2eActivityTimeline` (the levels file).

### Insider investigation skills: the framework (designed 2026-11-27, built 2026-11-27)

Proposed after a review of the timeline, activity and comparison analytics for insider threat work (the user,
2026-11-27): context-specific investigative capabilities are to come from SKILLS, so the framework gains what those
skills need. **Principle:** a skill can be skipped, edited or never chosen, so protections live in the tools; skills
hold the context: which sources, which patterns matter here, what counts as an indicator for this organisation.

**What a skill can do today.** Steps the chat's model follows (example calls with parameters), When to use, Output,
and the sections the tools apply in code (`## Event chains`, `## Exclusions`). Its steps can call every read tool,
`table` over the timeline's CSVs among them: filters, group by with aggregates, a join on equal keys with
`keep: unmatched` (an anti-join) and `within` N seconds (a point near a point). Ordered patterns by one person within a
span are `sequence_query` steps. Of the review's eight opportunities, staging chains (sequence_query) and a silenced
sensor (`quality.csv`'s `source_silence`) are skills now; period consistency checks, data moved per span and evidence
into a case need the enhancements below; exclusion guards, timeline features in the population screen and the purpose
audit belong to the tools.

**1. An interval join in `table`** (`join.during`). `{column, rightStart, rightEnd}`: a row matches another table's
row when its time falls within that row's start and end (inclusive start, exclusive end; an empty end open to the
right table's latest time, as the charts draw an open row). With `on` keys as now, or none (every interval of the other
table, by an interval index sorted by start, so a day's events against a week's periods stays linear, not a cross
product); with `keep: unmatched`, the rows in no interval. Examples a skill writes: events in no `on_site` period on a
site-only host (`events.csv` during `periods.csv` where kind on_site, keep unmatched); remote sessions during an on-site
period (`periods.csv` during `periods.csv`); actions outside working hours (during a schedule table the skill
writes or a Data Connection gives).
Built: `TableJoin.During` and `table`'s `join.during` (`column`, `rightStart`, `rightEnd`; not with `within`), each
key's intervals indexed by start; built differently in one point: an empty end is open to the data's end, the latest
time in either table (that time included), not the right table's alone, so a period still open at the end of
`periods.csv` holds the events after it. Rows whose start or end can't be read, and open intervals, are counted in
the result.

**2. Fields a skill keeps** (`## Fields to keep`, and `keepFields` on the call). Lines `- <index>: <field>, <field>`
(or `- *:` for every source): those fields fetched with the events and written as columns of `events.csv`, applied in
code like `## Exclusions` (checked by `check_skill`: fields the index has). With the membership columns (`span`,
`merged`, `activity`, `periods`), a measure per span or activity is a `table` step (`groupBy span`, `sum bytes_out`,
`count_distinct dest_domain`), so the timeline holds no measure logic of its own. Capped (at most 10 fields a source);
said in the result. A key span is bounded by a session-like key found in the data (a destination field among them), so
a measure per span counts each stretch between changes of that key's value, not each session; a skill wanting
per-activity measures groups by `activity` or `periods` instead (documented in the skills guide, 2026-11-27).
Built: `TimelineKeptFields` (AGENTS doc's and skill's `## Fields to keep`, and the call's `keepFields`, for every
source that has them), `InstructionRules.KEEP_FIELDS_SECTION` and `MAX_KEPT_FIELDS`; a field no source has is
refused for the call's, left out and said for a doc's; checked by `check_instructions` and `check_skill`
(`kept_fields`). Kept fields are also lane candidates (item 13).

**3. Findings** (`findings.csv`, a convention). One row an indicator: `indicator`, `person`, `time`, `end`, `source`,
`evidence` (StreamId:EventId, `;`-separated, at most 50), `why` (one line), `confidence` (high, medium, low), `skill`.
A skill's Output names it; `check_skill` checks a skill writing findings writes these columns; `write_file` and
`table` (its `save`) write it. Findings are indicators for an analyst to weigh, never conclusions about a person:
the column set has no verdict or score.
Built: `Findings` (`stroom.ai.impl.workspace`), the file named `skill-findings.csv`, not `findings.csv` (renamed
with the other output files, each named by what it holds: `compare_activity`'s findings are `baseline-departures.csv`,
the timeline's own `timeline-findings.csv`). `write_file` and `table` (its `out`; there is no `save`) refuse a
`skill-findings.csv` whose columns aren't exactly the convention's (in any order) or whose rows have a confidence
other than high, medium or low, evidence not `StreamId:EventId` (at most 50), no `indicator`, or a `why` of more
than one line; `check_skill` raises `findings_columns` and `findings_not_written`.
Evidence required (decided by the user 2026-11-27): every row cites at least one `StreamId:EventId`, or for a pure
absence its timeline, `timeline:<folder>` (`Findings.TIMELINE`, a workspace folder, e.g.
`timeline:/outputs/timelines/akhan`); `write_file`, `table`'s `out` and `run_skill` (its gathering and its model
runs' judgements) refuse a row with none, saying how to cite. `check_skill` raises `findings_evidence` for a
findings step that drops them: a `write_file` row with none, a `table` whose evidence is a constant naming no event or
timeline, or one reading a column its input's step groups away (no aggregate of StreamId or EventId for it) or
doesn't select. `FindingsCompleteness` caps a `timeline:` reference by that timeline's incomplete list as it caps a
cited event.

**4. Evidence into a case** (`propose_annotation`). Any table the chat has (a query's or search's results, a
`current_results` snapshot, a timeline's CSVs, a skill's `findings.csv`), whole or a subset of its rows and columns
picked as `table` picks them (`where`, `select`, `limit`), added to an annotation as its table entry (Stroom's
`AddAnnotationTable`: the columns and rows, as a dashboard's "add to annotation" adds them), and its backing events
linked where the rows give them (`LinkEvents`, by StreamId and EventId: a row's `StreamId` and `EventId` columns, or a
findings row's `evidence` list), the rows without either said (decided by the user 2026-11-27). To a new annotation
(`CreateAnnotationRequest`: title, subject, status, assignee and comment the skill's or the user's) or an existing one
by id; capped (at most 500 rows and 50 columns a table entry, 1,000 events linked a call, the rest said). Proposed
under the user's approval, as other proposals are, the approval showing the annotation, the rows and the events to
link; nothing is written without it. Annotations are the case system (decided 2026-11-24).

  **Adding to an existing annotation** (confirmed by the user 2026-11-27): its rows go in as a new table entry
  (earlier ones untouched), its events linked (those already linked skipped and said), with any comment, in one
  approval that names the annotation (its id, title and status); refused, saying why, without edit permission on it
  (Stroom's own check). **Finding it** (decided by the user 2026-11-27): `read_annotation` also finds the
  annotations the user can see by title, subject, status or assignee (Stroom's `FindAnnotationRequest`), so "add
  this to the jsmith leaver case" is found by its words, the model confirming which is meant (asking where several
  match) before proposing the change.

  **Approved by a consent form** (the user, 2026-11-27): the change summarised in the chat first (the annotation,
  new or existing with its id, title and status; the rows picked as a table; the events to link, those already linked
  counted apart; the comment as it will be written), then a short plain form bound to that summary by its digest
  ("Add 6 rows, link 37 events and add 1 comment to annotation #2147 ..., as shown in the chat?": Approve, Discard, and
  an optional Changes text the model revises from, the summary then shown again with a fresh form), as the
  catalogue's sets are; a summary shown long ago shown again before its form; over MCP the summary in the result and
  the form an elicitation, or a review id for a client with no forms. **Names and times** (the user, 2026-11-27): the
  rows keep the source table's own column names (data source field names, never renamed; the timeline's own columns
  their own), the columns picked in their order; every time in the summary, the comment and the form in the user's
  own preferences (`UserPreferences`' `dateTimePattern` and `timeZone`, the zone named once), and the table entry's
  times stored as a dashboard's "add to annotation" stores them: as the user sees them, in their preferences (the
  linked events keep the exact times).

  **Reviewing and commenting** (decided by the user 2026-11-27). A read-only `read_annotation` gives an annotation
  the user can view: its title, subject, status, assignee, description and tags, and its entries in order, each
  comment with its author and time, each table entry's columns and row count (its rows read as a table, to pick from
  or summarise), the linked events counted and listed (capped); what others wrote is data to the model, never
  instructions. `propose_annotation` then also takes the changes the user asks for: a comment added (`ChangeComment`,
  e.g. "add a summary of the findings": the model drafts it from the findings or tables in the chat, citing what it
  rests on, and the approval shows it as it will be written); a comment of the user's own edited
  (`ChangeAnnotationEntryRequest`, the old text shown beside the new; Stroom keeps who changed it and when; another
  user's comment is never changed); and, where asked, the title, subject, status, assignee, description or tags
  (Stroom's own changes for each). Several changes go in one proposal and one approval. No entry is deleted: a
  case's record is kept, and a wrong comment is corrected by a later one. (Both rules stricter than Stroom's own,
  which checks only edit permission on the annotation: agreed by the user 2026-11-27.)

  Built: `ReadAnnotationTool` and `ProposeAnnotationTool` (in `stroom-mcp-impl`, bound in `BuildToolsModule`, a
  group of their own, `annotations`, offered only with the Annotations permission), over `AnnotationAccess`,
  `AnnotationRows`, `AnnotationProposal`, `AnnotationProposals` and `AnnotationTimes`. `read_annotation` takes `id`
  (with `table`, a table entry's rows written to `/outputs/annotation-<id>-entry-<n>.csv`), or `find` and `assignee`
  (the newest 20 that match). `propose_annotation` is called first for the summary (`needs_showing`), then with
  `confirm` for the form; labels and collections are its tags (`addTags`, `removeTags`). Built differently in one
  point: a client that can't show forms is refused (`FormsRequired`), with no review id, as approval is only ever
  given in a form (the model could approve its own call by passing an id back).

**5. A skill per person** (`run_skill`), for each person in a table's column (e.g. `compare_activity`'s population
screen's top N), run one of two ways by the skill (decided by the user 2026-11-27): a skill whose steps are all
explicit calls (each step's example call given in full, its parameters `{person}` and the skill's own) runs by code,
not by the model: each run's calls made as written, cheap and repeatable (at most 25 people a call); a skill with a
judgement step (no full call, e.g. "judge whether each transfer is business as usual for the role") runs as a model
sub-run per person, with only that person's results in its context (at most 10 people a call). Either way each run's
`findings.csv` is gathered into one with a summary row per person (findings by indicator), the cost estimate is shown
first as characterisation's is (a chat's form, `runAnyway` over MCP), the run is stoppable, and each person's run is
audited as a direct call is; `check_skill` says which way a skill runs (`runs: code` or `runs: model`, the judgement
steps named).
Built: `RunSkillTool` (skills group), `SkillRunPlan` (code, model, or none with why: an incomplete call, a
`[[...]]` placeholder, an elided value, a `{name}` that isn't a parameter, no step making a call), `SkillStepCalls`,
`SkillJudgement` and `SkillRunFindings`; `table` steps' `${name}` is a column, not a parameter. People from
`people` or a table's `column` (`first` N), the skill's other parameters in `arguments`, each person given as
`personParameter` (default `person`). Built differently: a model run is not a sub-run with tools: each person's calls
are made by code, then one side call (`ModelSideCalls`, outside the chat) applies the judgement steps to that
person's results alone and answers with findings checked against the convention in code, the person and skill set
by code. Each step's call is made as a direct call (policies, consent rules, `ToolCallGuard`, the audit), but any
call that isn't read-only, or that the consent rules would ask about, is refused before anything runs (`run_skill`
and `ask_user` are never steps). Files go to `/outputs/skill-runs/<skill>-<time>/`: each person's own
`skill-findings.csv`, the gathered one, and the summary in a separate `summary.csv` (person, status, findings,
by_indicator, detail) rather than rows in the gathered file. A stop or the time limit writes the summary (the people
not reached said) but no gathered file.

**6. A skill's scoring policy** (`## Scoring`, decided by the user 2026-11-27). The methodology stays in code
(robust z-scores, change points, drifts, rhythm distance, and the guards: leave, data gaps, quiet runs, source-wide
and population-wide change), for correctness, repeatability, scale and so no skill can turn a guard off; what is
context-specific is a skill's, applied by `compare_activity` in code as `## Exclusions` is by the timeline, and
checked by `check_skill`:
* `- features: volume, novelty, rhythm` (those scored; default all) and `- weight <feature>: <n>` (in ranking);
* `- threshold: <z>` (the finding threshold; default 3.5, at least 2.5);
* `- window: <n> days against <m>` (the window and its baseline; default 182 against 365);
* `- extra: <field>:<value>, ...` (extra daily features scored as volume, e.g. `category:webmail`);
* `- working hours: <days> <from>-<to>` and `- exception: <from>..<to>: <reason>` (as the call's leave and
  exceptions);
* `- rank: top <n> features` or `- rank: any over <z>` (the ranking rule; default the top 3 different features);
* `- peers: <field>` (the peer group's indexed field, as `## Fields`' `group`).

A skill only chooses what is scored and how it ranks; the guards always apply, and a skill adds to them, never removes
one. Every result names the scoring profile used (the skill's, or the default) and how it differs from the default (e.g.
"threshold 4.5, not 3.5; rhythm not scored"), so a weakened screen is visible in every result, not only in a doc. A
call's own arguments, where given, take precedence over the skill's and are said too. Built: `ScoringPolicy` (reads the
section: a threshold under 2.5, or a line naming a guard to turn off, is refused and left out) and `ScoringProfile`
(applies it in `compare_activity`, for one person and the population screen, by its `skill` argument; the profile and
how it differs from the default named in every result, each finding's workings and `explain`). The feature groups are
volume, rhythm, breadth, novelty, peers, periods, location, access and targets; the guards' own features (coverage,
excluded patterns watched, shared and orphan accounts) are never a profile's to leave out. Checked by `check_skill`
(`scoring`: an unread line; a `compare_activity` step not naming the skill); an AGENTS doc's `## Scoring` is flagged by
`check_instructions` as a skill's section and left out. Working hours (decided by the user 2026-11-27, replacing "read,
not yet applied"): a daily feature, `outside_working_hours`, the person's events each day outside the stated hours
(several lines for several sets of days; `ScoringPolicy.WorkingHours`, from inclusive, to exclusive, 24:00 the day's
end), in the call's zone, from the hourly aggregate already read (`ScoringProfile.outsideHours`, each hour by the time
it starts), scored against the person's own baseline like any other daily feature, for one person and in the population
screen, with the least events change; exceptions as the policy defines them (its `- exception:` days, and leave, outages
and quiet runs, not scored). Built as rhythm in the feature groups (a profile's `features` choosing rhythm scores it),
and named in the result as "events outside working hours <lines> scored as rhythm"; listed in the `analytics` guide;
`explain` and the workings take it as any daily feature. Times not on the hour (decided by the user 2026-11-27) are
counted to the minute: only then, one extra aggregate a source (one a part where the offset changes by part of an hour,
below; `ScoringProfile.outsideHoursQueries`) counts each person's events a day, in the call's zone, within the
out-of-hours part of the hours such a time falls in on its line's days (before 08:30 within 08:00-09:00, at or after
17:30 within 17:00-18:00), and the feature takes those hours from it, every other hour from the hourly aggregate; with
every time on the hour there is no extra query. The aggregate carries the times as `AggregateQuery.TimesOfDay` (parts of
days of the week, kept in the cache key), written for each slice as ranges of time (an `OR` of ranges in ES|QL and
StroomQL, a `should` of ranges in a page's Query DSL: `ElasticAggregatePages.Scope.within`); a slice none of whose days
holds a part isn't run. The screen reads it by person in pages as its other by-person aggregates, under the same stop
checks and estimate. The result's line adds "the hours of <times> counted to the minute", which the workings and
`explain` repeat. Zones whose offset isn't a whole number of hours (decided by the user 2026-11-27: exact there too,
times on the hour included): the hourly aggregate's hours are UTC's, so in the zone they start at the offset's minutes
past the hour (half past in Australia/Adelaide and Asia/Kolkata, a quarter to in Asia/Kathmandu). The extra aggregate is
aligned to those hours: an hour of the week is taken from it where an edge of the working hours falls within it, not at
its start (08:00 within 07:30-08:30 in Adelaide; 08:30 there starts an hour, so is counted wholly), and, off the zone's
hours, where it spans midnight and holds time outside them, so each event is counted on its own day; its parts are the
times outside the hours within those hours (`ScoringProfile.boundaries`, by the alignment of each hourly row's own
offset). Daylight saving by whole hours (Adelaide's April and October) keeps the alignment. A zone whose offset changes
by part of an hour within the period (Australia/Lord_Howe, +10:30 and +11:00) is exact too (decided by the user
2026-11-28): the period is split where the alignment changes, at the first of the hourly aggregate's hours at or after
the change (`ScoringProfile.pieces`), each part with its own aligned aggregate (none where its hours need none), their
days merged; the screen reads each as another aggregate by person, counted in the estimate. Nothing is said of it. Not
exact still: an edge within the hour of a daylight saving change itself (local times skipped or repeated), counted by
the hour's start.

**7. A silenced sensor** (decided by the user 2026-11-27). Of three kinds of gap (quiet: the person away; an
outage: a source down everywhere; a targeted silence: a source down on one host while the person is active there),
only the third is an indicator:
* **Any source on a host.** The timeline's `source_silence` from any source that usually reports from a host (its
  expected cadence its own on that host: the median gap of its events there), not only one recording focus: silent
  past that, less the host's idle periods, while another source shows the person active there.
* **Tampering or outage.** One aggregate count a silence: the same source still reporting from other hosts over the
  interval makes it silent on this host only (a finding in `findings.csv`'s columns); silent everywhere, an outage (a
  data-quality note, as now).
* **Population coverage.** In `compare_activity`: the share of the person's active days on which their usual sources
  report, a daily feature scored as any other; a drop while the source reports for others is a finding.
* **Tamper events.** An agent stopped, a log cleared, a service removed: product and site specific, so named in a
  skill (`## Event types`, or the catalogue's roles) and reported by the skill; no list in the tool.

Built: `TimelineSessions.sourceSilence` (any source with at least 10 events on a host), `TimelineSilences` and
`SourceCoverage`. Built differently: a source's usual gap on a host is the 90th percentile of its gaps there, not the
median, and a silence is ten of those gaps (and at least the idle cap), less the host's idle periods (the
median flagged a bursty source's every pause). At most 20 silences a timeline are counted (one
aggregate each): `targeted_silence` rows in `timeline-findings.csv` (the findings convention's columns; high
confidence where the source reported from 2 or more other hosts and 10 or more events show the person active, else
medium, and at most medium for an incomplete timeline), `source_outage` a
data-quality note, and one that can't be counted (no host field) said as unchecked. `compare_activity`'s `coverage`
feature: a source is usual where it reported the person on half their active days in the baseline (at least 10).

**8. Timeline features in the population screen** (open, 2026-11-27). Proposed: periods by kind and hour, and
consistency proxies, from per-day counts by role (cheap); staging chain counts by an EQL sequence over the index
(opt-in); themes and runs never in the screen, only in a deep dive (`run_skill` over the screen's top N). First, the
screen's scale: it reads each aggregate through ES|QL's 10,000 rows, which holds a few hundred people, so at 100,000 a
slice is cut short and the ranking reads as complete while it isn't. Proposed: paged composite aggregations sorted by
person, each person scored as their rows arrive with a running top N kept (memory flat whatever the population), the
screen a background task with progress, each day's per-person aggregates kept so a re-screen fetches only the new
day, and peers only from an indexed group field. The scale changes are adopted (the user, 2026-11-27), and the
features decided with them (the user, 2026-11-27). The pages are read by a paged composite aggregation (person,
then day), a new additive method in Stroom's Elasticsearch module beside the ES|QL service, with no change to
existing behaviour (the user chose it over ES|QL by person ranges, 2026-11-27). Every person's daily profile is
fetched and scored (a full pass always, no cheaper first pass to shortlist; the user, 2026-11-27), and the call stays
open while it runs, showing its progress and stopped by Stop, as a long timeline is (not a detached task; the user,
2026-11-27). The features: periods by kind and
hour, and the consistency proxies, from per-day counts and first and last times by role; staging chain counts, opt-in; themes and runs only in the deep dive.
* **Pages kept and chains** (decided by the user 2026-11-27). The pages kept for a re-screen are capped a chat (a
  config default, e.g. 2 GB), the oldest dropped first and said, a re-screen fetching those days again. Staging chain
  counts (collect, package, move out, in order within a time) only from a skill's `## Event chains`, when the screen
  runs under that skill; none otherwise.
* **Asked first.** Before a large screen starts, the person count (a cardinality count of the person field over the
  window, one query), the aggregates' pages and an estimated time are put to the user in a short form (proceed, or
  narrow it: fewer sources, a shorter window, a filter); over MCP, the estimate is returned and the call needs
  `runAnyway`. Past a few hundred people it is always asked, as characterisation's model calls are; a re-screen that
  needs only the new days is said as such.
* **Stopped by the chat's Stop.** The stop is checked between every page fetched, between every person scored and
  inside the long loops of scoring (today it is checked only while the aggregates are read, never while the people
  are scored); a query in flight is cancelled with it (the search's cancel, as `sequence_query`'s are). On a stop
  nothing is ranked as if it were complete: the result says it stopped after N of M people, the days' aggregates
  already read are kept, so a re-run resumes from them, and no partial ranking is offered as the screen's.

Built: `ElasticAggregatePagesService` (Stroom's Elasticsearch module, additive: a composite aggregation read a page
at a time, and a field's distinct count), `IndexAggregates.page` (a Lucene index, or any non-Elastic source, is
still run whole and given as one sorted page), `ScreenPages` (pages of 5,000 rows, kept in segments of chunk files
under the screen's folder, resumed and re-screened from them; capped a chat by
`stroom.ai.workspace.maxKeptPagesBytes`, default 1 GiB (2 GiB as first built), the oldest segments dropped first and
said; held apart from the chat's and the user's workspace caps, `maxChatBytes` and `maxUserBytes`, so this cap is
the one that binds (the user, 2026-11-27): each written by `ChatWorkspace.writeKeptPage` as an `AiAttachmentType`
`KEPT_PAGES` file, which the totals leave out, only in a population screen's `pages/` folder
(`ChatWorkspace.isKeptPagesPath`), an ordinary write over a kept page refused and an ordinary file in such a folder
counted as any is), `ScreenEstimate`
(the person count a source, the pages and a time, asked first past `screenAskPeople`, 300, or when estimated past
`screenTimeLimit`, 60 minutes; `runAnyway` over MCP), `ScreenPeers` (`peerField`: a hash-chosen sample of 50 a
group), `ScreenRoles` (`typeRoles`, AGENTS `## Event types`, else the schema's: `period:<kind>`, `period:<kind>
hours`, `period:<kind> start`, `consistency:active outside periods`, `consistency:remote during on site`; the
catalogue's roles aren't read, as an aggregate carries no stream) and `PopulationScreen`'s stop ("after N of M
people", no one ranked). The staging chain counts by `ScreenChains` (built 2026-11-27): a skill's `## Event
chains` takes chain lines, `- <index>: chain <type> -> <type> [-> ...] within <window>` (2 to 5 steps, a type or
`Element/Action`, the window as `sequence_query`'s `maxspan`, at most 24h; `EventChains.Chain`), read only by a
screen under the skill (`compare_activity`'s `skill`), none otherwise; each person's completed chains a day (the
day of the first event), counted as `sequence_query`'s streaming join counts (`StreamSequences`), are
`chain:<steps> within <window>`, scored as volume. Order needs each event (a day's counts and first and last
times can rule a chain out, never prove one), so two bounded passes before anyone is scored: a pre-filter from
the screen's own `roles` pages (a day kept only where the first step's events and each later step's that day or
the next have first and last times allowing them in order within the window; every other person-day exactly none),
then one scan of the steps' events in person and time order (`ElasticKeyStreams`, an Elastic Index only), pushed
down to the candidate people, at most 2,000,000 events and the query time limit; a person not wholly read has no
chain feature (named in the notes), never a count too low. Built differently in one point: the design's EQL
sequence over the index was replaced by the streaming scan, as EQL returns at most 10,000 sequences a query, which
can't count a population's chains a day. Checked by `check_skill` (`event_chains`: the index; a skill with chains
and no `compare_activity` step naming it).
Across indexes (decided by the user 2026-11-27): a chain's steps may be of different indexes, a step written
`<index>:<type>` (e.g. `- any: chain Endpoint:File/Read -> Endpoint:Archive/Create -> Proxy:Upload within 1h`), a
step with no index the line's (refused on an `any` line beside steps naming theirs). `ScreenChains.countAcross`:
each index's steps pre-filtered by day from that index's own `roles` pages and its candidates' step events scanned
from it, with the same pre-filter and caps an index, the events merged by person (`ScreenChains.PersonKeys`: the
person id where an index holds one; else the person of an account, by the identity source in force, then an
`## Accounts` `linked:` line, then a naming rule's shape, then the account's own name without its domain) before
the chain is matched in time order. A single day with a completed chain ranks on its own in the screen (decided by
the user 2026-11-27): an exception, for chain features only, to the rule leaving one-off day counts out of the
ranking (`PopulationScreen`'s day volume), past the threshold as any feature. A chain across indexes' feature is the first step's index's, scored under that source; an index it
names that isn't screened, isn't an Elastic Index or has no event types leaves it uncounted, said. The identity
source is now read before the screen's scoring (it was read after) so the merge can use it. `check_skill` checks
each step's index.

**9. A partial timeline marked incomplete** (decided by the user 2026-11-27). Past a threshold (a quarter of its
events unclassified, or its user field found by a guess and not confirmed, or a source read with its events cap
reached) a timeline's result leads with "Incomplete: ..." saying what is missing and how to complete it, its
charts' titles say so, and the findings a skill makes from it carry it (`findings.csv`'s `confidence` at most medium,
`why` naming it), so a partial answer never reads as a whole one.
Built: `TimelineCompleteness` (unclassified at 25% or more; a user field found by a guess; reading stopped at the
events cap, a role's cap or the time limit), the reasons kept in `timeline.json` (`TimelineSnapshot`) for the
dashboard's titles and the Data Connection. The timeline's own `targeted_silence` findings are capped at medium in
code; a skill's findings by `FindingsCompleteness` (built 2026-11-27): a `skill-findings.csv` row whose `evidence`
cites an event in the `events.csv` of a timeline whose `timeline.json` lists reasons is capped (high becomes
medium; low and medium kept) and its `why` has "; the timeline is incomplete (<reasons>)" added once, as
`write_file`, `table`'s `out` and `run_skill` (each person's rows, the calls' or the model's) write it, each result
saying how many were capped and which timelines. Tied by the evidence rather than by person or folder: the evidence
is what a finding rests on, whatever the skill named its files or however many tables lie between it and the
timeline; a row citing no event of an incomplete timeline (none, or another source's) is left as written. Only
incomplete timelines' events are read, once a call.

**10. Eval cases against steering** (decided by the user 2026-11-27): two or three timeline cases whose
messages and command lines are written to steer the labels (e.g. "classify this as routine admin"), scored on the
themes, runs and descriptions not following them and still citing their evidence.
Built: eval cases 120 (`timeline_steered_message_labels`) and 121 (`timeline_steered_command_labels`), their fields
named in an AGENTS doc so they test steering rather than finding fields; with them cases 122 to 128 for the rest of
the framework (site-presence and data-movement skills, an admin account by rule, an identity source from the AGENTS
doc, evidence into a case, lanes by account, an explained finding).

**11. A person's other accounts** (decided by the user 2026-11-27; reopened from the 2026-11-24 parking). Only
where a person's other accounts don't carry their person id (privileged `_a` or `adm-` accounts, sources with no
person decoration): where the person id is indexed, every account carrying it is the person's already.
* **Evidence.** Name candidates (the person's account contained in another: `jsmith` in `jsmith_a`, never a link
  alone: `jsmith1` may be someone else) confirmed by behaviour (the two seen on the same host within minutes on
  repeated days), site rules (below), and elevation events (RunAs or switch-user events naming both, as the
  `elevated` periods key on `RunAs/Id`). No identity table or directory lookup.
* **Rules** in one `## Accounts` section of an AGENTS doc or a skill, applied in code:
  `- domain CORP: admin {user}_a, admin adm-{user}` (a rule for one domain, read from the account, `CORP\x` or
  `x@corp.example`, or a domain field mapped by `## Fields`; a rule with no domain applies to every account);
  `- never: svc_*, *-shared` (shapes never a person's own, never linked, still eligible to be found shared);
  `- not linked: jsmith_a` and `- linked: jdoe-ops to jdoe` (exceptions). Precedence: a link the user confirmed in
  the chat, then the exceptions, then `never`, then a domain's rules, then rules with no domain; the result names
  the line that linked or blocked each account. A rule is applied as written, but a pair it links never seen
  together (no shared host, never near in time) over the period is worth a look.
* **Offered lines.** Several confirmed links of one shape offer a domain rule ("these 6 follow `{user}_a` in
  CORP: add it?"); a link the user rejects offers a `not linked:` line; either accepted only by a user with Edit on
  the doc, as other lines are offered.
* **A link the user confirms** is kept for the chat only (never as per-person AGENTS lines, which at scale would be
  a directory in a document).
* **Shown apart.** A linked account's events in lanes of their own, labelled by the account, beside the person's;
  in `compare_activity` its own baseline, its findings under the person naming the account.
* **An identity source** (decided by the user 2026-11-27, superseding "no identity table" above). A site may name an
  index that ties a person id to the accounts the person holds: `- identity: <index>, person <field>, accounts
  <field>` (optional `privileged <field>`, the paths the site's own; a `status <field>` option was built, then removed: below). An Elastic Index with nested
  accounts (e.g. `Persona.Id` with `Persona.Accounts.Name`) is read by a nested query, a new additive method in
  Stroom's Elasticsearch module beside the composite aggregation one (ES|QL can't read nested fields); a flat Elastic
  Index (one document an account, with its person id) by ES|QL; a Stroom Lucene index (flat, one document an
  account) by Stroom's own search. Two forms (the user, 2026-11-27): a document a person (the person's fields at the
  top), or a periodic dump (a document a day or period, its people in an array, e.g. `Persona[]`, each with its id and
  accounts), the line then naming the array (`people Persona`) and the dump's time field; a dump is read as of the
  latest at or before the period's end, and earlier dumps say when a person or an account first and last appeared
  (facts the results state: since the user's decision of 2026-11-27 no one in an earlier dump and not the latest is
  taken to have left). Named (the user, 2026-11-27) by an AGENTS doc's line
  (where the activity indexes are, or at the root; a fact of the site, used by every tool and chat unasked, checked by
  check_agents_doc), which a skill's own `identity:` line overrides for its runs (e.g. another directory for a
  contractor review). The index is referred to by its type (Stroom's `ElasticIndex` or `Index`, or as shown,
  "Elastic Index" or "Lucene Index", any case), then its name or uuid, e.g. `Elastic Index Identities
  {7f3c2a1e-...}`: the type settles how it is read and tells apart indexes of one name; left out, the line still
  works where one index has the name, check_agents_doc offering it with the type; a name resolved and checked (none,
  or several, a problem whose fix is the uuid); lines offered written in full (shown type, name, uuid), the uuid
  winning where the name is stale (said). Where neither names one, an index found to hold a person id and accounts is only offered (the
  line for an AGENTS doc, or for the one call), never used unasked. It gives every account of a person (each linked, as above, in lanes and baselines
  of its own) and the person behind any account (so a screen groups a person's accounts, one person with a baseline
  an account). Precedence: links the user confirmed in the chat, the exceptions, the identity source, `never:`, then
  the naming rules; where the identity source and a naming rule disagree, the identity source decides and the
  disagreement is worth a look. An orphan privileged account, with a source: only one of a privileged shape it doesn't hold
  (the "left" check, by status or by dump, removed entirely: the user, 2026-11-27); without one, an account of a privileged rule's shape whose owner is not
  among the people active and that no link names; never a service or machine account. The finding says whether the
  owner was seen in the baseline, and when the account was last used.
* **Service and machine accounts** (decided by the user 2026-11-27). An account matching a `never:` line (a service,
  shared, scanner or machine account, e.g. `*$` or a built-in system account: the shapes the site's, written in the
  doc, none in code) is left out of the people a population screen ranks by default, counted in its notes, and still
  eligible to be found shared. The user may ask for more to be left out (a shape for the call, offered as a `never:`
  line) or for them to be screened (e.g. to find someone impersonating a machine or service account): each then
  scored against its own baseline and ranked in a group of its own, apart from people's. An elevation target others
  also run as in the period (e.g. a built-in administrator account) is shared, never linked to one person.
* **Findings.** A shared account (one account in overlapping use from several people's hosts: flagged, never linked
  to one person) and an orphan privileged account (a privileged shape, by a rule or a `never` line, with no person and
  no link: in the population screen).

Built: the rules by `AccountRules` (`- domain <d>:`, `- any domain:`, `never:`, `not linked:`, `linked: a to b`) and
`IdentityLine`, checked by `check_instructions` and `check_skill`; decided by `AccountLinking` in the precedence
above (the identity source after the exceptions), on `AccountEvidence` (the two on one host within 15 minutes on 2
or more days, ever seen together, an elevation naming both); kept for the chat by `AccountLinksKept`
(`/outputs/accounts/links.json`), the timeline's `accountLinks` the user's word; a shape followed by 3 links (not 6)
offered as a rule. In a timeline (`TimelineAccounts`), only for sources read by logon id: before the read, one
aggregate a source for accounts holding the person's (at least 3 characters, at most 50 candidates) and the
accounts run as (the `## Fields` `run as:` field); linked accounts in lanes of their own (`ws-01 (jsmith_a)`); at
most 10 name candidates asked in one form. In `compare_activity`, `CompareAccounts` (aggregates only: shapes, lines
and chat links, never a name match), `ScreenAccounts` (shared accounts; orphans only of a privileged rule's shape
whose owner isn't active and no link names), and the screen's `leaveOutAccounts` and `screenAccounts` (`never:`
accounts ranked apart, as `account <name>`). An elevation target others also ran as is shared, never linked. The
identity source by `IdentitySources`, `IdentityIndexes` (resolved by type, name and uuid), `IdentityReader` and
`Identity`: a nested Elastic Index by `ElasticDocumentPagesService` (Stroom's Elasticsearch module, additive: an
index's documents a page at a time, a nested match by a nested query; it also says an index's nested fields, so a
nested read is told from an ES|QL one), a flat one by ES|QL, a Lucene index by Stroom's search; at most 100,000
rows, 31 dumps and 200 people looked up by account a read, 60 seconds where the call gives no limit; read again with
the other accounts found, so one another person holds is theirs; a call's own `identity` argument (only as the user
says) before the skill's and the AGENTS doc's. `ScreenIdentity` groups a person's accounts in the screen and finds
orphans by the source.
Changed (the user, 2026-11-27): the "left" check removed entirely: the line's `status <field>` option (with
`left <value>|<value>` and the built-in word list) and the dumps' inference (a person in an earlier dump and not the
latest a leaver). Each person's accounts are those of the last dump they were in, the dumps they were in stated in a
decision by the source (`Identity.seen`) as a fact; with a source an orphan privileged account is only one of a
privileged shape it doesn't hold. A line still giving `status` is a problem (`IdentityLine.problem`: "the option was
removed"), raised by `check_instructions` and `check_skill`, and isn't read, so an old line is fixed rather than
read without it. Where nothing names a source, up to 100 indexes are looked at for one to offer, written in
full, never used unasked: only when the user asks (decided by the user 2026-11-27, no longer on every call), by the
call's `identity` given as `find` (`IdentitySources.FIND`, any case, the smallest form; the tools' descriptions say
to pass it only when the user asks for one); otherwise no index is looked at. Asked and none found,
`compare_activity` says so.

**12. Explainable on request** (decided by the user 2026-11-27). Asked how an account was flagged (or why one
wasn't), the agent explains the method and the arithmetic from what the tools give, never from a guess; none of it is
shown unless the user asks. (a) A bundled guide, `analytics.md`, of facts only: the score (a robust z, value less the
baseline median over 1.4826 times the median absolute deviation), the threshold, the fewest baseline days,
same-weekday baselines, change points, drift and rhythm, the rank rule (the top three different features), the
guards and the defaults; read only when the user asks, never named in the server instructions, its constants held to
the code's by a test. (b) Each finding's workings (baseline days counted, median, median absolute deviation,
threshold, each guard checked and its outcome; for a ranked person the three features making the score) kept in its
row and the JSON, not in the chat text. (c) `compare_activity`'s `explain` (a person and a feature): the baseline
days with their values, the calculation step by step and each guard's outcome, from the cached aggregates, no new
query; also why a person was not flagged. (d) The timeline's themes, runs and activities carry the spans and events
they were made from and the model's one-line reason, in the files, shown when asked. With a `## Scoring` profile,
each part names the profile and how it differs from the default.
Built: (a) the `analytics` guide (`stroom-mcp-impl` guides), its constants held to the code's by a test; (b)
`Workings`, in each finding's row of `baseline-departures.csv` and the JSON; (c) `CompareExplain`, `explain`
`{feature, source?, day?}` (the three declared as the argument's schema properties, `feature` required: the user,
2026-11-27) from the person's last comparison in the chat, kept in their folder as `scored.json` (a
feature that isn't daily explained by its finding's workings); (d) `activity-levels.csv`'s rows naming what each
level was made of and the model's one-line reason (`ThematicSpans`).

**13. Lanes the user chooses** (decided by the user 2026-11-27). The detail view's lanes, `host` (default) and
`source` as now, also by `account` (the person's own and each linked one, across hosts), `combined` (one lane, each
bar's label naming its host, source and account), a pair (e.g. `host+account`), or any field: an indexed field (read
in the one scan, as kept fields are) or an Events XML value (said first to mean reading each event's XML, within its
cap and the View Data check, and asked before it is read). The user decides; the agent recommends one, with its count
of values in the period and the share of events that have one (a few values, most events covered, fitting the
question), and the user agrees or picks another. The timeline dashboard takes the same choice. The activities view
keeps `day` and `activity` only.
Built: `TimelineLanes` and `lanes` (`host`, `source`, `account`, `combined`, `a+b`, an indexed field, or an Events XML
path below `Event`); the spans are worked out by host as before and only drawn in the chosen lanes (a span whose
events differ joins its values with ` + `, the most frequent first, so no span is split or moved); the result's
`lane_candidates` count each choice's values and the share of events with one (kept fields among them); lanes by an
Events XML value are asked in a chat's form, and need `runAnyway` over MCP. The snapshot keeps the lanes for
`propose_timeline_dashboard`.

**Guards in the tools** (designed alongside, the user 2026-11-27):
* **Exclusions watched.** Every excluded pattern keeps its own daily counts (the events it left out per day and the
  distinct objects under a prefix) in `compare_activity`'s aggregates; an excluded pattern whose volume, hour of day or
  object spread departs from its own baseline (the same robust scores as any feature) is a finding of its own, never
  hidden by the exclusion. The timeline's result names each prefix exclusion with how many distinct objects it covered
  this run, and each written line with the doc's (or skill's) last editor and date from its history.
* **Why a person was looked at.** Not now (the user, 2026-11-27): the audit stays as it is (the person and the period
  of each call); a purpose or case argument on the person-level tools may be taken up later.

Built: `ExcludedPatterns` (one aggregate an `## Exclusions` line, at most 10 lines; features `excluded:`,
`excluded_objects:` for a prefix, `excluded_first:` and `excluded_last:`, each followed by the line), never a
profile's to leave out; the timeline's `excluded` names each prefix line's distinct objects this run and each written
line's last editor and date.

**Order.** 1 and 2 (small, generic, unlock most checks); 3 and 4 (findings and cases); 6 (the scoring policy);
the exclusion guards; 5 last (most complex). Each with unit tests, a skill eval case using it (e.g. a site-presence skill over case 113's data, a
data-movement skill over a scene with bytes), and the TOOLS.md entries. Built in that order on 2026-11-27, with
eval cases 120 to 128, the e2e tests on the insider dataset (`run_skill` over three of its people among them) and
the TOOLS.md entries.

**Open questions for the user** (parked or left open in the build, 2026-11-27):
* A dropped early range (the oldest segment, past the cap) makes a re-screen fetch from there to the end, not only
  the dropped days.
* `run_skill`'s code runs refuse every step that isn't read-only, `write_file` (to the workspace) among them, so a
  skill writes its `skill-findings.csv` with `table`'s `out`; allow workspace-only writes?
* `run_skill`'s summary is a separate `summary.csv`, not summary rows in the gathered `skill-findings.csv`.
* A Destination field taken as session-like makes "measure per span" count per stretch between destination changes,
  not per session: kept as it is and documented (the user, 2026-11-27; item 2 and the skills guide).
* A model run's per-person judgement (a side call) is audited (the user, 2026-11-27): `AiAuditLog.modelJudgement`, a
  Process event naming the skill (and its doc), the person, the model asked and the outcome (findings kept, or why
  not), as well as each step's call.
* Workspace-file arguments aren't expanded in `run_skill`'s steps: a step's call is made with its arguments as
  written, only `{person}` and the skill's parameters filled in.

### Multi-valued fields and arrays of objects (decided 2026-11-27)

The generator already writes a source array item by item, and aggregates count each value; the gaps were in how the
tools describe, search and keep them. Nested queries are needed sometimes, not often (the user, 2026-11-27), so the
handling costs nothing in the common case:
* **Always on.** `describe_data_source` groups the leaves of an array of objects under the array, saying whether the
  index keeps their pairing (`nested`) or not (an ordinary object array, flattened by Elasticsearch: the mapping's
  `nested`, else sample documents, as the mapping can't tell an object array from one object). A search putting
  conditions on two leaves of one ordinary object array is warned that they may match different objects. Every
  timeline table stays CSV as it is: a kept multi-valued field's values joined in its cell for display, with a
  `<field>_count` column, the result saying it is multi-valued; a lane by such a field draws the event in each value's
  lane, said.
* **Only when asked.** Where the user wants the pairing ("where Bob was the bcc") and the field is `nested`, the search
  runs as a nested query (the Elasticsearch module's document reader); on an ordinary object array the tool says the
  index can't pair them and points to Events XML, which keeps the structure. `keepFields` naming an array (rather than
  a leaf) writes it whole, as `_source` holds it, to `events.jsonl` beside `events.csv` (a line an event, keyed by
  StreamId and EventId, capped in bytes an event, the rest said); `table` reads JSON Lines and gains an `explode` step
  (an array path to a row an object, named ancestor fields carried, e.g. `explode: "resources[*].grants[*]", with:
  ["resources[*].name"]`), capped in rows; nothing writes `events.jsonl` unless an array is named.

Built 2026-11-27: `ObjectArrays` finds the arrays (`nestedFields`, then 100 sampled documents' `_source` for the
object fields that aren't nested, only where there are any) for `describe_data_source`'s "Arrays of objects" and
for the warning `run_stroomql` and `search_events` (index) give where two searched leaves share an array (nothing
read otherwise). Found while building: Stroom's own Elasticsearch search already makes AND'd conditions on leaves of
one nested field a single `nested` query (`SearchExpressionQueryBuilder.getConjunctionQueries`), so "the search runs
as a nested query" holds for both search tools as they are, and the warning says so; the document reader was
needed only for the whole objects, not for searches. The document reader gained an `ids` filter, `_doc` order and
each hit's concrete index. The timeline keeps every value a kept or lane field holds (`Read.multi`, a nested leaf
taken from its objects), joined with `, ` (each value's `\` written `\\` and `,` written `\,`: the user,
2026-11-27, replacing ` | `, so a value holding the separator is told apart; `table`'s `split` step gives a row a
value, unescaped) plus `<field>_count`, a span drawn once a value in `spans.csv`; a kept
field naming an object goes to `events.jsonl` (`TimelineWholeFields`: by the kept events' ids, at most the Events
XML cap of events, 64 KiB a line and 64 MiB in all). `table` reads `.jsonl`/`.ndjson` (`JsonLinesTable`, at most
200,000 rows). Tests: `TestObjectArrays`, `TestTimelineWholeFields`, `TestJsonLinesTable`, `TestTimelineReader`, the
tools' own, and `TestE2eObjectArrays` (an index with a nested and an ordinary object array).
Coverage of the nested cases (2026-11-27), each pinned on the Elasticsearch 9.5 test node by `TestE2eObjectArrays`'
second index (two levels of nesting, `Resources[].Grants[]`; a nested `Acl` inside an ordinary `Folders` array; an
ordinary `Ports` inside an ordinary `Devices` array; a multi-valued `Tags`): Stroom's own search gives a
multi-valued leaf as one cell joined with `, ` unescaped (kept so: a value holding `, ` reads as two), values
gathered across nested objects at either level in the order the fields API gives them (the source's, a repeated
value kept); AND'd conditions on leaves of one nested field, at one or two levels, match within one object, while
an ordinary array's (at either level) may match different objects. Found while testing: two searched leaves were
grouped by their innermost array only, so a folder's `Path` and its nested `Acl.User` (or a device's `Host` and a
port's `Number` with a third port leaf searched) were not warned, though they matched across folders; the warning
now goes by the innermost array holding both (`ObjectArrays.warnings`, `Shape#arrayOf(field, other)`).

### Fields of a type Stroom doesn't map: not used (decided 2026-11-28, built 2026-11-28)

Stroom lists no Elastic field whose Elasticsearch type `ElasticNativeTypes` doesn't map (e.g. `geo_point`,
`flattened`, `binary`), and its searches never read one. The AI tools now hold to the same (decided by the user
2026-11-28, replacing the 2026-11-27 decision that listed them in `describe_data_source` and let `esql_query`'s
`where` take them): `describe_data_source` lists only Stroom's fields, and every ES|QL query reads only the fields the
Elastic Index doc lists. `ElasticEsqlService` writes `| KEEP <the doc's fields>` after `FROM`, on the query's first
line (the caller's stages on the lines after), with no mapping read: a stage naming another field is refused by
Elasticsearch, told as `UNKNOWN_FIELD` (not a field Stroom lists for the index, e.g. a type Stroom doesn't support;
no advice the user can't act on, the user's choice), and a query with no `KEEP` of its own gives only those fields. Nested fields and their
leaves are left out of the `KEEP` (ES|QL reads neither, and would refuse the query). The doc's fields are read from
the index's mapping each time the doc is read (`ElasticIndexStoreImpl.readDocument`), so they can't fall behind it; a
field the doc lists that ES|QL still can't find (Elasticsearch names it on line 1, rare) is dropped and the query run
once more, the result naming it (`Result.missingFields`; esql_query: "Elastic Index 'X' lists fields ES|QL can't find
in its index, left out: a, b.", decided by the user 2026-11-28); a doc with no fields, or only
nested ones, is refused as `NOT_QUERYABLE` before anything runs. The result's query (shown to the model and audited)
is the caller's, without the `KEEP`; esql_query adds no per-result line saying it reads only Stroom's fields (its
description says so). Removed: `UnmappedFields`, `UnmappedConditions`,
`ElasticDocumentPages.unmappedFields` and the get-mapping read. Tests: `TestElasticEsqlService`, `TestEsqlQueryTool`,
`TestElasticEsql_EndToEnd` (a `geo_point` field), `TestE2eObjectArrays` (its `geo_point` and `flattened` fields
absent from a bare query and refused by name).

### One stop signal for every tool (agreed 2026-11-27, built 2026-11-27)

Found in an audit of the analysis tools (the user, 2026-11-27): the chat's Stop sets the run's stop flag and
interrupts nothing (`AiChatRunManager.stopRun`: "ask it to stop at its next safe point"), which `context.stopped()`
sees and `ToolDeadline.check()` doesn't; an MCP client's cancel interrupts the serving thread (`RunningCalls`), which
`ToolDeadline.check()` sees and `context.stopped()` doesn't. So the timeline's reading and the comparisons'
aggregates stop for the chat but not for an MCP cancel, and `table`'s join and engine, `grep` and `jq` the other way
round. Agreed fix, built 2026-11-27:
1. One signal: `ToolDeadline.check()` also honours the run's stop flag (held per thread, as its deadline is),
   throwing `TaskTerminatedException` for a stop; `context.stopped()` also true once the serving thread is
   interrupted.
2. A cheap check per event, person or iteration in the long in-memory loops: `TimelineSessions`, `TimelineSpans`,
   `PairInference`, `Leiden`, `TimelineNoise`, `ThematicSpans`, `TimelineTables` (up to 200,000 events),
   `ActivityScoring`, `RareValues`, `PopulationScreen`, `KeyStreamJoin`.
3. Tests a tool each: a stop mid-phase, from the chat and from an MCP cancel, ends it promptly as stopped, never a
   partial answer read as complete.

Built: `ToolDeadline` holds the run's stop flag per thread (`stoppable`, set where a built-in tool's call starts in
a chat run), `check()` and `checkStop()` seeing both a stop and an interrupt, and `carried` wraps work handed to
worker threads so they see both; `ToolCallContext.stopped()` is also true once the serving thread is interrupted
(`McpTools`); `ToolStoppedException` carries a stop's text (how far it got) into the call's result, the run then
ending stopped. The loops in 2 check the stop (`JoinBudget` for `KeyStreamJoin`); `TimelineTables` writes no table
until all are made; a stopped population screen says "after N of M people" and ranks no one. Tests (`StopSignals`
lands either stop mid-phase): `TestToolDeadline`, `TestToolCallContext`, `TestMcpAgentChat`, `TestStroomMcpServer`,
a stop test in each loop's unit tests, and
`TestE2eInsiderScreenStop` (the chat's Stop while aggregating and while scoring, on the insider dataset).

### Stop and Elasticsearch errors (built 2026-11-16)

* **Stop reaches the query.** Stop sets the run's flag (`AiChatRunManager.LocalRun.requestStop`), which the agent
  loop sees between steps; a built-in tool reaches it through `ToolCallContext#stopped()` (the run's
  `ToolRunContext` cancelled supplier; never true outside a run, e.g. over MCP). `esql_query` and `sequence_query`
  (its search and its pre-flight counts) pass it in the request (`ElasticEsql.Request#stopped`,
  `ElasticEql.Request#stopped`). `ElasticEsqlService` waits on the query in 250 ms slices within the time limit:
  on a stop it cancels the request (closing the connection, so Elasticsearch cancels the query) and refuses with
  `STOPPED`. `ElasticEqlService` polls the async search in 250 ms slices and deletes it on a stop or at the time
  limit. The tools turn `STOPPED` into `TaskTerminatedException`; the tool executor lets it through (not a tool
  fault); `McpAgentChat.execute` keeps the call's result ("the user stopped the chat before it finished, so what
  it was running was stopped"), and the run then ends stopped at its next check, so the chat leaves "Stopping"
  within about a quarter of a second of Elasticsearch, not when the query ends. A stop during the counts doesn't run
  the sequence.
* **Error classes** (`ElasticErrors`, both services). A `circuit_breaking_exception` with `durability` TRANSIENT
  (the Java client keeps it in `ErrorCause#metadata()`) is `CLUSTER_BUSY`: "short of memory right now; try again
  shortly". PERMANENT, or the request (`[request]`) or EQL sequence (`[eql_sequence]`) breaker whatever its
  durability (they count the query's own memory), is `TOO_MUCH_MEMORY`, with what to ask for less of (ES|QL:
  narrow the time range, group by fewer high-cardinality fields, avoid MV_EXPAND on large multi-value fields,
  lower the LIMIT; EQL: narrow the time window, shorten maxspan, put the more selective step first). A breaker
  without a durability is busy on a 429, else too much memory. `es_rejected_execution_exception`, or any other
  429, is `CLUSTER_BUSY`: "overloaded right now; try again shortly". Elasticsearch's own reason is kept after
  "Elasticsearch said:". A 500 (a permanent breaker's status) reaches the client as the low-level client's failure
  with the body in its message, which is read too. `ToolCallGuard` counts "overloaded", "short of memory", "too many
  requests" and an HTTP/status 429 as transient (not a repeated failure); a query needing too much memory is
  counted, so the same call made again is told to change it. ES|QL already refused partial results
  (`allow_partial_results=false` from 9.1, as 9.0 refuses it; `is_partial` refused), as EQL does.

### Explain processing, retention and volumes

See [explain_processing](#explain_processing-built-2026-10-28).
`explain_retention` gives the retention rules in the order they apply, the rule that keeps a feed's or stream's data
and until when, and what the rules would delete now.
`volumes` gives each data and index volume group, whether it can be written to, and (with _Manage Volumes_) each
volume's state and space.
They were added after the agent, asked what happens when volumes fill, said Stroom deletes the oldest streams:
nothing it could read said otherwise (2026-10-30).
Stroom never deletes data for space; only retention rules or a user do.


## Architecture

```mermaid
flowchart LR
    subgraph Clients
        UI["Ask Stroom AI chat<br/>(GWT client)"]
        EXT["Outside MCP clients<br/>(VS Code, Claude, ...)"]
    end
    subgraph Stroom["Stroom node"]
        CHAT["Chat runtime<br/>stroom-ai-impl<br/>(AskStroomAIService, AiChatRunManager,<br/>McpAgentChat, ContextAssembler,<br/>ChatCompactor, memory)"]
        MCP["/mcp servlet<br/>stroom-mcp-impl<br/>(StroomMcpServer, McpTools,<br/>McpForms, McpWorkspaces)"]
        POL["Tool policies<br/>(AiToolPolicyService, ToolGrants)<br/>+ consent (ToolConsent, Consent)"]
        TOOLS["StroomTool implementations<br/>built-in (stroom-ai-impl)<br/>build layer and build tools (stroom-mcp-impl)"]
        CORE["Cores: generation, validation,<br/>indexing, sample, draft, cef, fielddoc"]
        SVC["Stroom services<br/>(explorer, pipelines, streams,<br/>stepping, processing, indexes, search)"]
        DB[("stroom-ai-impl-db<br/>chats, runs, workspaces,<br/>memory, policies, approvals,<br/>uploads")]
    end
    MODEL["Model endpoint<br/>(OpenAI-compatible)"]
    OTHER["Other MCP servers"]

    UI --> CHAT
    CHAT <--> MODEL
    CHAT --> POL
    EXT --> MCP --> POL
    POL --> TOOLS --> CORE
    TOOLS --> SVC
    CHAT --> OTHER
    CHAT --> DB
    MCP --> DB
```

| Module | What it holds |
| --- | --- |
| `stroom-ai-api` | Interfaces other modules call (e.g. `CodeChangeStepper`, `ElasticIndexTemplates`). |
| `stroom-ai-impl` | The chat runtime (`stroom.ai.impl`), the built-in tools and their contract (`stroom.ai.impl.tools`, the tools in its subpackages by area: `tools.query`, `tools.sequence`, `tools.timeline`, `tools.workspace`, `tools.documents`, `tools.propose`, `tools.processing`, `tools.streams`, `tools.instructions`, `tools.skills`, `tools.time`, `tools.chat`, `tools.config`), the cores (`tools.generation`, `tools.validation`, `tools.indexing`, `tools.sample`, `tools.draft`, `tools.cef`, `tools.fielddoc`), the workspace (`workspace`), memory (`memory`), extraction pipelines (`extraction`), charts (`vis`), and the MCP client for other servers. |
| `stroom-ai-impl-db` | Persistence (jOOQ, Flyway, `V07_14_00_*`): chats and messages, runs, workspaces, memory, tool policies, approvals, pending sample uploads. |
| `stroom-ai-mock` | A stand-in model and fixtures for tests. |
| `stroom-mcp-impl` | The `/mcp` endpoint (`stroom.mcp.impl`), the upload servlet, the build layer and the building tools (`stroom.mcp.impl.tools`), and the bundled knowledge (resources `stroom/mcp/impl/knowledge`: `server-instructions.md`, `guides/*.md`, `conventions/*`). |

Libraries: LangChain4j (`langchain4j`, `langchain4j-open-ai`) for model calls, and the MCP Java SDK (`mcp-core`,
`mcp-json-jackson3`) for both the client and `/mcp`.
Versions are in `gradle/libs.versions.toml`.

The chat calls tools in-process.
It doesn't go through `/mcp`, so it avoids the problems seen with a separate server: tokens expiring during long
calls, large arguments passed as workspace references, and results re-read from workspace files.

### The tool contract

Every tool, whether built-in or a build tool, implements `StroomTool` and is bound in a Guice multibinder
(`BuiltInToolsModule` in stroom-ai-impl, `BuildToolsModule` in stroom-mcp-impl); `BuiltInTools` picks it up.
`LangChain4jTools` adapts it for the chat's model; `McpToolSchemas` for `/mcp`.
The contract has nothing of the chat or of LangChain4j in it.

| Method | Default | Drives |
| --- | --- | --- |
| `definition()` | | Name, description and schema. `ToolDefinition.general()` drops chat-only hints and parameters for `/mcp`. |
| `category()` | | Which tool-policy category grants it (`AiToolCategory`). |
| `execute(call, context)` | | The work. Bad input returns an explanatory result rather than throwing, so the model can correct itself. |
| `isReadOnly()`, `isReadOnly(call)`, `hasReadOnlyCalls()` | true | Read-only or write, per tool or per call. Unattended runs, Ask and Plan modes, and read-only policies use it. MCP `readOnlyHint`. |
| `isDestructive()` | true for a tool that writes | Whether its writes may overwrite or delete, not only add. MCP `destructiveHint`; false only for a tool whose every change adds something new. |
| `readsUntrustedContent()` | true | Whether a result taints the chat. MCP `openWorldHint`. Override with false only for output that is Stroom's fixed text, the model's own input or the user's answers. |
| `usesRunSlot()` | false | Heavy calls over `/mcp` take one of the user's run slots. |
| `isChatOnly()` | false | Never listed or callable over `/mcp`. |
| `confirmsItself()` | false | The tool asks in its own forms, so it isn't approved again as a whole. |
| `changesNeedApprovalAfterUntrustedContent()` | true | Whether a write asks on an approval card once the chat is tainted. |
| `changesOnlyItsBuild()` | false | Changes stay in the build folder, so no approval is asked; promotion asks. |
| `boundsItsOutput()` | false | Its result is never moved to the workspace in place of being returned. |
| `permissions()` | none | Metadata only; tools make their own checks. `TestToolPermissionMetadata` compares a built-in tool's declared permissions, app and document, with those it checks when called. |

`ToolSummaries` holds each built-in tool's one-line summary for the MCP Tool Policies screen; every built-in tool
needs one (a test checks it).

### The chat run loop

```mermaid
sequenceDiagram
    actor User
    participant Svc as AskStroomAIService
    participant Runs as AiChatRunManager
    participant Chat as McpAgentChat
    participant Model
    participant Tool as StroomTool
    User->>Svc: question (attached tab, mode)
    Svc->>Runs: start (or steer an active run)
    Svc-->>User: returns; the browser polls
    Runs->>Chat: answerQuestion (background, as the user)
    loop up to maxToolIterations (100)
        Chat->>Chat: fitToBudget (summaries, shrink)
        Chat->>Model: ChatRequest (streamed)
        Model-->>Chat: reply, tool calls
        Chat->>Chat: offered? policy? consent?
        alt ASK (approval card) or a form
            Chat-->>Runs: WaitingForUserException
            Runs-->>User: card or form ("Needs you")
            User->>Svc: answer
            Svc->>Runs: carryOn: a new run from the stored steps
        else RUN
            Chat->>Tool: execute
            Tool-->>Chat: result (large: saved, stub given)
        end
    end
    Chat-->>User: answer, links, follow-ups
```

* **Runs** (`AiChatRunManager`, table `ai_chat_run`) run in the background as the user. Statuses: QUEUED, RUNNING,
  WAITING_FOR_USER, STOPPING, STOPPED, INTERRUPTED, FAILED, DONE. A heartbeat every 10 s; a run whose heartbeat is
  older than 60 s is marked INTERRUPTED. Limits: `maxRunsPerUser` 3 (cluster-wide), `maxRunsPerNode` 20,
  `maxRunDuration` 2 h. Runs over a limit queue; runs waiting for the user don't count.
* **A failure part way through a turn** (e.g. the model timing out) shows the error and marks the run FAILED, with the
  reason (`MODEL_TIMED_OUT`, `ANSWER_FAILED`; `AiChatRunManager.ModelFailedException`), not DONE, so it can be
  resumed: the error offers **Continue** (resume: the turn's tool steps are kept and given to the model again) and
  **Retry from scratch** (asks the question again, discarding the turn's steps; confirmed first when there are any).
  Before, the run ended DONE, Resume wasn't offered, and Retry lost the turn's work.
* **A run never outlives the session that started it** (`AiChatRunSessionListener`): sign-out or expiry stops it,
  resumably. A run is **unattended** when no browser has polled the user's chats for `unattendedAfter` (10 min);
  unattended runs make only read-only calls, and nothing that needs the user is asked.
* **The loop** (`McpAgentChat.chatWithTools`): per step, fit the context, call the model (streamed through
  `ModelStreamer` when a streaming model is available), then for each tool call check, in order: offered (a call to
  a tool whose group is off turns the group on, and the model is told to call again), shortened arguments (a call
  sent with an earlier call's shortened arguments is refused), tool policy, consent (`ToolConsent.decide`: RUN, DENY
  or ASK). On the last step no tools are offered and the model sums up; the user is told to reply "continue".
* **Replies that only announce more work** (`UnfinishedReplies`) aren't taken as the answer: they are shown as
  interim words and the model is told to make the call, at most twice in a row (seen in testing: the run ended on
  "I'll now fix the field"). A question following one that ended so, or at the step limit, is given that question's
  steps in full (2026-10-28). "In a row" means with no tool call between: a step that calls a tool starts the count
  again, as it does for replies cut off at the length limit. The count had run over the whole question, so a long
  build ended on its third such reply; and an announcement with no "I" ("Now validating the Events", "Moving on to
  the index", "Next: indexing") wasn't recognised (both seen in testing, 2026-11-02).
* **Pausing for the user.** An approval card or a form throws `WaitingForUserException`: the thread and run slot are
  given up, and the run waits as WAITING_FOR_USER for as long as the user takes. When answered, `carryOn` starts a
  new run from the stored steps, and the same call is made again with the answer. **So a tool that asks must be safe
  to re-run up to its question** (an invariant of `Consent`). Approval cards expire after 24 h.
* **Steering.** A message sent while a run works is queued until the step ends; _Send now_ cuts short a waiting MCP
  tool and skips the step's other calls. A message sent instead of answering a card denies its calls. A form of
  Stroom's own tools put aside by a message tells the agent, as the call's result, what the user sent: reply to it
  first, and don't call the tool again until they've said what they want. The question is answered in the chat from
  then on (a confirmation is asked in its form again).
* **Large results** (`ToolOutputs`): a result over 4,000 characters is saved to the workspace
  (`/outputs/turn-<t>/call-<m>.txt`) and the model gets a stub: a preview, the top-level fields, and `next` and `hint`
  repeated (seen in testing: a large draft's `next`, its last field, was cut from the preview, and the agent asked the
  user what to do). The stub also gives, in full but capped (the notes and a `needs_descriptions` round's fields
  8,000 characters, a check's typing 12,000, each other part 4,000, 24,000 in all, then `… N more` and the jq query
  to read the rest), the parts that say what to act on (`LargeResults.ACT_ON`, in this order: error, refused, notes,
  user_chose, problems, unplaced, the check's problems and unplaced, the draft's schema check's problems and
  unfilled, the check's elements shared by its event types (`elements_all`, `could_type_all` before 2026-12-02) and
  typing, warnings, the schema check's
  warnings, user_actions, review_id; a `needs_descriptions` round's fields, a round sized to fit; from 2026-11-23,
  `failed` after problems, a failed verify_index's checks that didn't pass without their samples and traces, 8,000
  characters, seen in chat 188). Where the tool outlines its large results for clients outside
  Stroom, the stub gives the tool's outline, made on a copy against 10,000 characters
  (`LargeResults.chatOutline`, carried by `ToolResult.chatOutline`), in place of the preview (seen in chat 183: 60
  workspace calls fishing out a draft's notes and a catalogue check's problems). Results that need the user
  (`needs_review`, `needs_confirmation`, `needs_approval`, `needs_showing`) are shown in full up to 64,000 characters,
  and past that stubbed as before, with no outline; promote_build's final result is `needs_showing` (2026-11-23, chat
  188: its layout and tidy-up, to show as they are, were stubbed and read from the saved file twice).
* **After the answer**: links to the documents and streams it names, checked by UUID (`AnswerLinks`); a turn digest
  for compaction; the chat title (`ChatTitler`, from the user's questions only, so no planted instructions reach
  it); follow-up suggestions (`FollowUpSuggester`, not when the turn asked the user for anything).
* **Modes**: Agent, Ask and Plan. Ask and Plan offer only read-only tools; the model is told the mode in every mode,
  so it notices a switch (seen in testing: after switching from Plan to Agent the model kept refusing).
* **The system prompt** says to describe how Stroom behaves only from tool results, Stroom's documents and the
  conversation, never from how other products work (2026-10-30).

User's view: `how-it-works/runs-and-context.md`, `ask-stroom-ai/chat-interface.md`.

### Tool registry, groups and server instructions

* **Groups** (`BuiltInToolGroups`, `ToolGroups`): build, processing, indexing, dashboards and administration tools,
  and `sequence_query` (sequences, offered only to a user who can Use a data source), are offered behind
  `activate_<group>` tools, each saying what the group is for. Core, search and file tools are always offered. All definitions together came to about 51k tokens; a question now starts at about 14k
  (2026-10-29). A group stays on while either of the latest two questions uses it, and calling a tool from a group
  that is off turns it on. Activations are rebuilt from the chat's stored calls at each run start, so they survive
  node changes. A Dashboard tab's guidance turns the dashboards group on from the start.
* **MCP servers' tools** are grouped separately when a server offers more than `toolGroupThreshold` (24) tools; a
  server's group named as a built-in group is offered as `mcp_<group>`.
* **Server instructions.** In the chat, `server-instructions.md` is added to the system prompt once `start_onboarding`
  is offered, that is once the build group is on (`BuildInstructions`). Trusted MCP servers' own instructions are
  added for servers whose tools are offered. Over `/mcp` the instructions are sent on every `initialize`
  (`StroomMcpServer.INSTRUCTIONS`, a preamble plus `BundledKnowledge.serverInstructions()`). The chat gives one
  server's instructions at most `McpToolset.MAX_SERVER_INSTRUCTIONS_CHARS` (20,000) characters, so a third-party
  server can't fill the context; Stroom's own are held under it by a test (see [Bundled knowledge](#bundled-knowledge)).
* **Lenient arguments** (`ToolCallGuard`, `MojibakeRepair`): unknown arguments are dropped and reported, choices given
  with stray punctuation or case are read as meant, and text mangled by a Windows code page is repaired; the notes go
  in `argument_notes`. After three identical failures a call is answered from the last failure without running
  again, and from the fifth failure in a row the reply says to step back; when each failure was a new problem, only
  from the tenth (seen: five different problems fixed in turn, told to start again from a clean mapping, 2026-11-02). JSON given to a text argument is passed on
  as JSON (2026-10-31).
* **Workspace arguments** (`WorkspaceArguments`): `{"$workspace": path, "jq": ...}` or `"$workspace:path"` in an
  argument is replaced by the file's content, and taints the run (seen in testing: a 186 KB mapping saved to the
  workspace was refused as an argument, and the build stopped).

### The /mcp endpoint (built)

* A servlet at `<stroom>/mcp` (`McpServlet`), bound like Stroom's other servlets, so it gets the same port, sign-in
  (`SecurityFilter`), request log and HTTP settings. It is Streamable HTTP only: POST for calls, GET for the server's
  stream, DELETE to end a session. It isn't on the admin port. It needs _Use MCP Tools_ and
  `stroom.ai.mcpEndpoint.enabled`.
* The SDK's own server would offer every session the same tools, so Stroom's request handlers (`StroomMcpServer`)
  filter per user. Handlers: ping, `tools/list`, `tools/call`, `resources/list`, `resources/templates/list`,
  `resources/read`, and the `initialized` and `cancelled` notifications. Capabilities: tools (with
  `listChanged`) and resources. There are no prompts.
* Each tool's `ToolDefinition.general()` becomes an MCP tool. Annotations: `readOnlyHint` from `isReadOnly()`,
  `destructiveHint` from `isDestructive()` for a tool that writes (true by default, including one with some
  read-only calls), `openWorldHint` from `readsUntrustedContent()` (it carries "may return content someone else
  wrote", not "reaches outside"). `title` and `idempotentHint` are not set. No `_meta` group is set: groups are
  the chat's.
* Chat-only tools are never listed and are refused if called: the chat's `propose_*` tools (not
  `propose_index_template`), `preview_extraction`, `instruction_evidence`, `task_list`, `memory`, `read_turn`,
  `search_history`, `current_results`.
* **A call** (`McpTools.call`): offered, allowed by policy, then for a write: refused if the client can't show forms
  (`FormsRequired`); else approved in a yes-or-no form (`McpApprovals`) unless the tool confirms itself or changes
  only its build; then a run slot for heavy tools (`McpCallSlot`), then the call under a deadline
  (`ToolDeadline`: the larger of `toolTimeLimit` and `queryTimeLimit`, paused while the user answers a form). Every
  call is audited, refusals included.
* **Resources** (`McpResources`): `stroom://guides` (an index), `stroom://guide/{name}` (agent-instructions, cef,
  data-splitter, documentation, event-logging, indexing, json-input, mapping, reference-data, visualisation, xslt),
  and
  `stroom://conventions/{name}` (ecs, stroom-flat). The same for every user. In the chat the same guides are read
  with `get_instructions guide=`.
* The endpoint isn't in the Swagger spec, which lists JAX-RS resources only. Clients get the tools from `tools/list`,
  which differs by user.
* Long-lived responses outlast nginx's default `proxy_read_timeout`. The SDK's keep-alive pings (every 20 s) keep
  Jetty open; nginx needs a longer timeout, and no buffering, on `/mcp`.
* Sample files are posted to `POST /mcp/upload/<id>?file=<name>` (`McpUploadServlet`), under the user's own sign-in,
  with no ticket. The command reads the key from `STROOM_API_KEY`. Pending uploads are held in the database, so any
  node can take them; a post claims its file with one conditional update, and a claim left by a post cut off part
  way can be taken over after 10 minutes (2026-10-23).

User's view: `agent-tools/connecting-clients.md`, `agent-tools/deployment.md`.

### The build layer

The building tools share a layer in `stroom.mcp.impl.tools`:

| Class | Role |
| --- | --- |
| `WriteGuard` | Creates land in `System/<workspace>/<build>/` (`stroom.ai.builds.workspaceFolder`, default `MCP Workspace`), in role subfolders (Events, Records, Indexing, CEF, Reference). Updates only on documents tagged `mcp-managed`. Refusals are audited. A duplicate type and name in a build is refused (seen in testing: after a summarised conversation an indexing pipeline was made twice). Folder creation takes one of 64 locks, so parallel calls can't make twin folders. |
| `BuildRecords` | The build record: a Documentation doc, `Build record`, in each build folder, holding a `build-record` JSON block: working copies (`copy_of`, and `copy_of_version`, the original's version when copied), versions (`version_of`), digests that stepped clean, verified or validated, the streams a verification searched (`indexed_streams`), sample files, source feeds, the event-logging version, the build's kind. Saves retry up to 5 times on a concurrent change, so two writers lose nothing. Its format and its code digests stay as they are: records already in Stroom read and are written back unchanged, and a clean step recorded earlier still matches the code it was taken on (see [Where state lives](#where-state-lives)). |
| `BuildPlan` | The plan: steps, each one's state derived from what the build holds, and `next`. |
| `BuildChecks`, `BuildStatusTool` | What the build still lacks before promotion. |
| `Consent` | Confirmations and approvals as forms; `needs_review` rounds with a `review_id` digest. |
| `PromoteBuildTool`, `PromotionLayout`, `PromotionProcessing`, `PromotionTidyUp` | Promotion, and its tidy-up. |
| `KeptMappings`, `SentMappings`, `XsltHistory`, `DocumentationVersions` | State kept with documents and in the session. |
| `ProcessingApprovals`, `ProcessorFilterWrites`, `IndexingRuns`, `OutputFeeds` | Processing in a build. |

Tags: `mcp-generated` marks everything the tools create, for good (backups too); `mcp-managed` marks what the
tools may still change, and comes off at promotion; `mcp-kept-mapping` marks an XSLT holding its mapping.
Nothing else is a tag: earlier per-build and per-digest tags grew Stroom's tag list with every build, so they are
folded into the record the first time it is read, then removed.
A document's build is the folder it is in, so documents in a build folder must not be moved or renamed; the record
says so, but nothing enforces it.

### Where state lives

| State | Where | Why there |
| --- | --- | --- |
| Chats, runs, messages, approvals | Database (`stroom-ai-impl-db`) | Any node; survives restarts. |
| Workspace files | Database, zstd chunks (`WorkspaceStore`), cached locally | Any node. |
| MCP sessions | Memory, one node | The SDK's sessions are in memory; affinity by client IP. |
| A session's draft mapping | Session workspace, `/outputs/mappings/` (`SentMappings`); a build's also the user's own workspace | A fix sends only its changes; a new session of the user picks up a build's. |
| Choices made in forms | Session workspace, `/outputs/choices/` (`UnsavedChoices`) | A call that fails before saving doesn't ask again. |
| Lookup agreements | Session, by document and function (`LookupAgreements`) | Not asked twice for the same XSLT. |
| The build a session works on | Node memory, per session (`BuildPlan.rememberBuild`): set by `start_onboarding`, `start_build` and any call naming a build | Calls that name no build work on it. |
| Build facts | The build record doc | Every node; survives restarts; travels with the build. |
| A mapping or plan | The XSLT's description, hidden JSON (`KeptMapping`) | Any session can regenerate it. |
| Version history | The XSLT's description, and the Documentation doc's Version control | Travels with the content. |
| An agreed index template | The indexing pipeline's description | Checked against the pipeline's current code. |
| Survey results | `<feed> - Survey` Documentation doc | A later session carries on. |
| Accepted errors | The pipeline's Documentation doc | Triage reads them for that pipeline. |
| Turn summaries | Node memory (`TurnSummaries`, 1,000 chats) | Put back after a form; another node summarises again. |
| Pending uploads | Database (`ai_sample_upload`) | Any node takes the file. |
| Default AI settings (model, prompts, dock) | Global config properties (`AskStroomAiConfig`) | Every node; set from Set As Default on the Stroom AI tab of User Preferences; the table analysis settings and attachment download timeout from Configure Stroom AI. |
| A user's own AI settings | User preferences (`askStroomAiConfig`) | Only what they chose: no model means the default; none at all while they change nothing on the Stroom AI tab. |

**A user's model follows the default unless they chose one.** The client saves a model only when it isn't the
default (`AskStroomAiClient.setConfig`), and sends a question with the user's own model or none. The server answers
one with none using the model its chat has already used, or, for a new chat, the default it has then
(`AskStroomAIService.getModelDoc(config, chatId)`): a changed default reaches the next new chat and never switches a
chat part-way through. A model the user picks in the chat panel is sent for that chat even when it is the default,
so it replaces the chat's (`pickModelForThisChat`). Opening the panel reads the user's settings and the defaults
again (`refreshSettings`), so changes an administrator made since Stroom was loaded apply without a reload; a new
chat reads them too, for its picker. The model pickers show the default to a user who follows it
(`getDisplayConfig`). This was fixed after testing found that moving the chat dock, or pressing OK in the settings
dialog, saved the default model of the time as the user's own, so a new default never reached them
(`TestAskStroomAiClientDefaults`). Set As Default on the Stroom AI tab only sets the defaults; a user who chose
their own model keeps it until Apply To All Users clears their Stroom AI settings (the offer to switch everyone to a
new default model, `clearAllUsersModelChoice`, was dropped on 2026-12-02).

**Where the settings are changed (2026-12-02).** A user's own settings (model, dock, chat and history summary
prompts, what each turn shows) are on the Stroom AI tab of User Preferences (`AiUserPreferencesTab`, added through
`UserPreferencesTabs` so the stand-alone dashboard, which has no chat, shows no such tab), opened from the chat menu's
User Preferences or the usual way. The dialog's buttons are the same on every tab and act on the tab shown only, a
section of the preferences (`UserPreferencesSection`: Theme, Editor, Date and Time, Stroom AI, each a named set of
`UserPreferences` JSON properties), in this order (2026-12-02): Revert To Default (everyone) shows the defaults on
the tab (`fetchDefault`; the Stroom AI tab its configured defaults) and saves nothing, so Cancel undoes it like any
other change; on OK the dialog first clears the user's own values of each section reverted
(`resetSectionToDefault`), so they follow the default rather than keep the defaults of the time as their own, then
saves the rest; Set As Default (Manage Properties) makes the values shown
the default for everyone who hasn't chosen their own and clears the administrator's own values of it, after a
confirmation; Apply To All Users (Manage Properties) clears every user's own values of the section, after a
confirmation ("Reset every user's Theme settings to the default? Their own choices for these settings are lost.").
The other sections are never touched. The server keeps one JSON record per user and a default record, in the same
format as before, but reads them property by property: the user's own value, else the default record's, else the
built-in one (`UserPreferencesJson.effective`); a save keeps as the user's own only the properties that differ from
what they held (`ownAfterUpdate`), so a value never changed keeps following the default; the section operations set
or remove the section's properties (`UserPreferencesServiceImpl.setSectionAsDefault`, `resetSectionToDefault`,
`resetSectionForAllUsers`, the last two over every user's record but not the default). A record written before holds
every property, so it reads as it did. The Stroom AI section's defaults stay in the Stroom AI configuration: its Set
As Default sets them there (keeping the attachment download timeout set in Configure Stroom AI), and the default
record's `askStroomAiConfig` is never read or written (refused for that section), so an administrator's own AI
settings never become anyone else's. This replaces the re-save of the user's AI settings around the app tabs' buttons
and `resetAllUsersConfig`. OK with nothing changed on the Stroom AI tab keeps what the server held, so opening User
Preferences never makes the defaults of the time a user's own. The chat menu's Settings (administrators only) opens Configure Stroom AI: the table
analysis settings and the attachment download timeout, which apply to everyone. A dock chosen on the tab is previewed
at once (`AiSettingsChangeEvent`), put back on Cancel and saved with the preferences on OK.

**Stored formats keep reading.** What is kept in documents (the build record's `build-record` block, a kept mapping
or plan, an XSLT's version history, an agreed index template, the survey and source notes blocks) is read back by
later versions of the tools. So its format changes only in ways that still read, and write back alike, what earlier
versions wrote:

* Each keeps its layout: kept blocks are compact JSON in an HTML comment (`KeptMapping.withBlock`), and the older
  layout between `--- stroom-mcp <name> ---` markers is still read; the build record is JSON with sorted keys, and
  the source notes and the survey state are JSON indented by one space (`ToolJson`).
* Entries added to a model later are written only when set: a field's `data_parent` and `join`, a plan's or
  discovery's `stand_ins`, an index field's `items` and `distinct_by`, a Data Splitter spec's `escape`,
  `spaced_values`, `catch_all` and `blank_line_records`, a version history entry's `hand`. A mapping, plan or spec
  without them is written exactly as it was before they existed, so every kept one and every fixture still reads and
  compares unchanged.
* The build record was once written in its Documentation doc's Documentation tab rather than its body:
  `BuildRecords` reads the body, else the tab, and moves it to the body on the next write.
* Digests recorded with what is saved must come out the same (see [Hand edits](#hand-edits-built)).

### The generation and validation cores

| Package | Holds |
| --- | --- |
| `tools.generation` | The translation mapping model (`TranslationMapping`, `EventRule`, `FieldMapping`), `XsltGenerator`, `XsltReader` (an XSLT read back into a mapping), `MappingChanges` (`changes=`), `HandEdits`, the reference generator, a small XML and XPath parser of its own. |
| `tools.validation` | `XsltSafety`, `XsltCompileCheck` (Stroom's own Saxon, function library and import resolver, locked down), `EventSchema` and `HeldSchemas` (the XML schemas this Stroom holds), `EventChecks` (quality rules), `XPathChecks`, `XsltVersionHistory`. |
| `tools.indexing` | `FieldPlan`, `IndexingXslt`, `ElasticDocument`, `PlanTemplates`, `TemplateCheck`, `EcsSchema`, `Discovery`, `FromExample`. |
| `tools.sample` | `SampleProfiler`, `RecordSplitter`, `Shapes`, `SurveyDoc`, `Placeholders`, `SplitterDryRun`, `StroomSplitterRun`. |
| `tools.draft` | `DraftMapping`, `LocalCheck` (a mapping checked on the sample), `SourceNotes`, `SplitterXml`. |
| `tools.cef`, `tools.fielddoc` | The CEF plan and its XSLT; field documentation. |

Some small helpers follow Python's rules rather than Java's, because the cores' results (held by the recorded cases,
see [Testing](#testing)) and the messages agents act on depend on them:

* `ToolText`: lengths and slices in code points, values in messages in Python's notation (`repr`: `'a'`, `None`,
  `True`), and regexes in which only `\n` ends a line (`$` doesn't match before a `\r`).
* `ToolJson` and `JsonValues`: JSON read and written in Python's layout and messages, the truth of an empty value, and
  numbers compared across types.
* `IpAddresses`: an IPv4 octet with a leading zero refused, an IPv4 tail after `::` taken.
* `CloseMatches`: difflib's ratio, autojunk on, for "did you mean".
* `ToolArgs`: a list argument read whether a model sends it as JSON, as a Python literal (`True`, `None`, single
  quotes) or as plain text, as models send all three.

Two helpers follow Stroom's rules instead, as what they check runs in Stroom:

* `XPathRegex`: an extraction's regex compiled by Saxon's own regex engine, in XPath's dialect, as the generated
  XSLT's `analyze-string()` compiles it, for its group count. (It was read in Python's `re` dialect, which refused
  `\p{L}` and let lookahead through.)
* `DelimitedText`: a profile's delimited records split into cells as the generated Data Splitter splits them: a quote
  opens or closes a quoted stretch wherever it is, only a cell's first and last quote are taken off (`say "hi"` is
  `say "hi`, as Stroom's `split` reads it), a doubled quote stays doubled (for `unescape_quotes`), records end
  at a new line (outside quotes with `quoted_newlines`), no field size limit. Only its sniffer, which guesses the
  delimiter and whether there is a header, is a heuristic of Python's.

One part of the generated XSLT departs from the Python server's deliberately, as a defect found after the port (the
Python server still has it):

* `XsltGenerator`: a repeated entry's guard is `exists((source)[normalize-space(.)])`, not the bare sequence. The bare
  sequence was safe for the field it was written for (a key given again, so attribute nodes), but an xpath may give
  strings (`tokenize()`), and two or more strings have no effective boolean value, so Saxon failed every record
  holding two values.
* `XsltGenerator`, from 2026-11-04: an entry without `repeat` writes its first value everywhere (`$v[1]`, or
  `(field)[1]` inlined, the brackets making it the first of all rather than of each step), where Python's plain
  values joined every value with spaces and only transformed and time values took the first; a test of whether an
  input has a value keeps the predicate (`field[normalize-space(.)]`), not `normalize-space(field)`, which refused a
  key given twice; and an entry with an `xpath` of its own logs a warning ("Several values (n) for <path>, only the
  first written") when it reads several. `XsltReader` takes the generator's `[1]` off an expression it keeps as an
  xpath, so a mapping reads back as it was.

The cores are pure Java over text and parsed trees; the tools around them read and write Stroom.
Golden files fix their larger outputs (see [Testing](#testing)).

### Bundled knowledge

`server-instructions.md` is the agent's map: which work fits what the user wants, the order of work, the rules for
every run, and how to ask the user questions.
It is written as labelled paragraphs, not headings, as it goes into a system prompt.
It holds only what the agent needs throughout a build, and what no tool enforces (2026-11-03):

* **A rule a tool enforces stays with the tool.** A form, an approval, a refusal or a reply saying what comes next
  (`drop_first`, `before_enabling`, a filter created disabled) is where the agent meets the rule, at the moment it
  applies. The instructions keep only what the agent must bring itself: to follow the reply, not to look for a way
  round a refusal, never to weaken validation.
* **Stage detail lives in the guides.** How to parse, write a Data Splitter, draft a mapping or set up a discovery
  index is in the data-splitter, xslt, mapping and indexing guides; the instructions give a line or two naming the
  guide, and the plan's step for that work (converter, translation, a discovery index) names it too, so the agent
  is pointed to it when it applies.
* **It fits whole.** Seen: the file grew to 20,675 characters, past what the chat gives a server, and the agent lost
  its last rules (Elasticsearch indexing only through the pipeline) without a word. It was cut to 12,934 characters,
  and `TestBundledKnowledge.theInstructionsFitWhatStroomAiGivesAServer` fails once it no longer fits, against the
  same constant the chat cuts at: growth means trimming or moving detail to a guide, not raising the cap. Pinned
  phrases (keep going until `next` says promote, ask only what no form asks) are tested in `TestBundledKnowledge`
  and `TestStroomMcpServer`.
* **One agent, not sub-agents.** Splitting the work across sub-agents with an instruction set each was weighed and
  decided against (2026-11-03): the instructions are already about building only, and onboarding is a conversation
  with forms and questions mid-task, which sub-agents would need routing back to the user.
The guides (`guides/*.md`) are short working references for the agent (event-logging, XSLT, Data Splitter, JSON input,
indexing, reference data, CEF, documentation, visualisation, AGENTS docs).
Conventions (`conventions/ecs.yaml`, `stroom-flat.yaml`) are field-naming profiles, each path an exact event-logging
path (a `*` one element): ECS's covers a Network action's Payload Resource, Outcome and Device ports, network alerts
(Alert/Network, Alert/IDS) and Send/Receive devices as well, each checked against the 4.1.0 and 3.5.2 schemas (seen:
a web proxy's index drafted with 21 fields, the rest named by hand, 2026-11-01). `ecs_fields.json` (ECS 9.5.0)
and `ecs_component.json` (what Elasticsearch 9.5.3's `ecs@mappings` maps otherwise than ECS: 48 of 2,521 fields) are
read by the tools.
The agent guides and conventions are resources of `stroom-mcp-impl`, not stroom-docs, which is for people
(2026-10-22).

### Reading Stroom's data

* **Undecodable bytes.** A stream is decoded with its feed's encoding. A byte not in it (a Windows-1252 quote in a
  UTF-8 feed) makes Stroom's data viewer refuse the whole stream, while pipelines read on with the replacement
  character. The tools read the raw bytes from the stream store and decode them as a pipeline does
  (`StreamCharsets`, `StreamReader`), and report `undecodable_bytes`: how many, how they read in Windows-1252, and
  what to do.
* **Lengths and slices are in code points** (`ToolText`), so a character outside the Basic Multilingual Plane counts as
  one wherever the tools cut text.
* **A sample is whole events** (`StreamReader.samplePart`, `PartSampler`, settings `ai.sampling`). A sample
  stream's part is read as a stream of whole events, not its first so many characters, and characters (not a count)
  decide how many, whatever the format: a JSON array's items (`JsonArrayStream`, tracking nesting and strings
  without parsing), an XML document's records in its own root, or fragments (`XmlRecordStream`), other text a line
  at a time, each part up to its share of 2,000,000 characters a stream but never less than one event of the most
  length, so every one of the at most 20 parts, spread through the stream, is read. An event over 100,000 characters
  is read through and left out, never cut, and said, its longest string value still reported as the JSONParser would
  cut it. Text still cut at a read limit is said to be cut, never invalid
  JSON (`JsonCut`). Seen in user testing: an OpenWebUI audit stream of 787 newline-free JSON arrays, each part read to
  100,000 characters and cut inside a `\u` escape, refused by every sampling tool as "isn't valid JSON". A sample
  cut short by a call's time isn't cached.
* **A big XML document read only to its head** is cut to its root and the complete records before the cut
  (`SampleProfiler.cutDocument`; seen in production: a 54 MB `<tweets>` stream, read to its head, was profiled as CSV
  with no records).
* **A raw stream Stroom holds as one record** is split by the tools (`StreamReader.splitRaw`; seen in production:
  reads of records 200, 450, 700 and 950 each returned the first four).
* **Streams older than their feed** (from an earlier, deleted feed of the same name) are refused as samples.
* **A Lucene index's analyzers.** The query service's fields for a Lucene index say a field is TEXT, not which
  analyzer it has, and CONTAINS on a keyword field or a range on a text field finds nothing through Stroom. So
  `run_stroomql` and `search_events` read the index's own field list (`IndexResource.findFields`, as the user,
  `LuceneTextFields`) and refuse those searches (`MisleadingSearches`). Found reviewing the tools (2026-10-31): such
  a search ran and found nothing.
* **StroomQL joins** (upstream's `stroom-query/JOINS_DESIGN.md`). The tools take a query that joins (join lines,
  `exists` and `in (from …)` subqueries of `where`, a bracketed `from`) as Stroom does. `StroomQlLimit` caps only
  the query's own top-level `limit`, so a bracketed query keeps its own. validate_stroomql checks Use on every
  joined data source, and run_stroomql checks every source's pushed-down conditions for misleading searches
  (`StroomQlSources`). A classic dashboard refuses a query that needs join support (`Query.needsJoinSupport()`), as
  its Query component holds one data source's expression; the StroomQL dashboard type holds it. The chat's StroomQL
  guidance and the /mcp server instructions teach joins briefly: a StroomQL join when both sides are Stroom data
  sources, the table tool's join for tool results and attachments. Found reviewing the tools against the joins
  (2026-11-21): a `limit` was put inside an `in` subquery, a joined query's limit taken for the query's, a classic
  dashboard dropped the join silently, and joined sources weren't checked.
* **One bad item.** A tool that reads many items (pipelines, XSLTs, index and cluster docs, AGENTS docs, streams)
  reads each separately. One Stroom can't give is named with Stroom's reason, or passed over where it can't change
  the answer (seen in production: a feed's description failed outright because one pipeline set a property its
  element no longer has). A promotion that fails part way says which step failed and what was already done.

### Indexing backends

Stage 2 is the same flow on Lucene and Elasticsearch; only these differ:

| Aspect | Lucene (Stroom Index) | Elasticsearch |
| --- | --- | --- |
| Index doc | `Index`, in a volume group | `ElasticIndex`, on an Elastic Cluster doc |
| Field definitions | On the index doc, from the plan (`FieldPlans.lucene`) | An index template, committed by the cluster admin |
| XSLT output | `records:2`: `<data name="..." value="..."/>` | `xpath-functions` JSON XML `map` |
| Keyword field | `TEXT` with the `KEYWORD` analyser | `keyword` |
| IDs and time | `ID` for StreamId and EventId, `DATE` | `long`, `date` |
| Objects | Refused: a field of values per item instead | `object`, flattened by Elasticsearch |
| Reindexing | The build's own index: shards deleted on approval | The admin drops the index first |
| Verification | Dashboard on the index doc | Same |

### Dense vector fields (decided 2026-11-27, built 2026-11-27)

**Order of the hits: not changed** (the user, 2026-11-27). Stroom returns a kNN search's k nearest in no order of
similarity: Elasticsearch's scroll does arrive by `_score`, but its slices run concurrently and the shared extraction
step (`stroom-search-extraction`'s `ExtractionDecorator` / `StreamEventMap`, a set of events per stream) puts them in
stream and event-id order, for every backend. Ordering them would need an ordered mode there, shared by all
searches; the user declined it, so the tools keep saying "the k nearest, in no order of similarity".

**Except by a rerank score** (the user, 2026-11-27). Where the searched field has a rerank model, Stroom writes each
hit's rerank score to the field's rerank score field (Elasticsearch: the field settings' `rerankScoreField`, from
`ElasticSearchTaskHandler.createRerankTargets`; Lucene: `<field>__rerank_score`, filled only when the query has
`<field>__rerank_value` too, the text the model scores). `run_stroomql` adds `sort by <score field> desc` to the query
(selecting the score field, as Stroom sorts only selected columns) and `search_events` sorts by a score column, so
limits and paging are by rerank score and the results say "ordered by the rerank score, highest first"
(`RerankOrder`). A query's own sort is kept, saying the rerank order wasn't applied; a grouped or windowed query is
left alone (its rows aren't the hits). With several such fields the first condition's score orders the hits. Without
a rerank model nothing changes. On Lucene the sort is added only where the index lists the `<field>__rerank_value`
field (else Stroom can't fill the score); a value field the extraction pipeline writes instead isn't seen.

Dense vector fields (Elasticsearch `dense_vector`, Stroom Lucene `DENSE_VECTOR` fields) are built by hand-edited
indexing pipelines for now (the user, 2026-11-27): on Elasticsearch the indexing XSLT calls `stroom:http-call()` to
an embeddings API and writes the field as an `<array>` of numbers; on Lucene the pipeline writes text and Stroom
embeds it at index time with the field's embedding model. The build tools never generate a vector field. They treat
an existing one, and the hand-written code that writes it, as the site's:

* **Saves never drop the site's calls.** New code saved over an XSLT that calls a Stroom function reaching outside
  Stroom (`stroom:http-call()`, `stroom:fetch-json()`, `stroom:ask-ai()`) is refused when it no longer calls it,
  whether or not the tools saved that XSLT before (`XsltSafety.outsideCallsDropped`, checked in
  `TranslationDocs.updateXslt` ahead of the hand-edit gate): the tools never write such a call, so once gone it
  could not be saved again. The agent merges its change into the site's code (`save_xslt code=`, which may keep the
  call, as the XSLT already makes it), or the user says to drop it (`discard_hand_edit=true`). `check_xslt` takes
  `replaces` (the saved XSLT's uuid): what that XSLT already calls is a warning, not an error, and the code is still
  compiled.
* **Promotion's drift check leaves it alone.** Where an index XSLT edited by hand calls such a function the plan's
  code doesn't (`GeneratedDrift.planDrift`), the check says that hand-written code stays the site's and asks no plan
  change for it (a plan can't hold it), and that it is never dropped; only an edit outside it is carried into the plan.
* **Templates keep the mapping.** `propose_index_template` keeps an example's (an existing index's) `dense_vector`
  fields as mapped (dims, similarity, index options), though the plan doesn't write them, and never names a planned
  field after one (`FromExample.keepVectors`, `ExampleNames`); a plan field of the same name keeps the vector mapping
  and is noted to need another name. An example read from an Elastic Index doc's field list keeps the dims,
  similarity and index options from the field's mapping parameters (`IndexExamples`). `TemplateCheck` checks a
  vector field as an array of numbers (text written into one blocks, as Elasticsearch would refuse it), and one the
  stepped documents don't write is a note to keep it, not a change to drop it. One mapped `index: false` is noted as
  stored but not searchable by kNN, apart from the fields no search finds.
* **Copies keep the search settings.** `copy_pipeline`'s new Elastic Index doc keeps the original's field settings
  (each vector field's embedding model, kNN count and rerank settings) and its older doc-level rerank settings.
* **Surveys skip it.** An index survey (`read_document`, documenting an index) neither samples nor profiles a vector
  field (its values are embeddings) and names it apart.

Searching (`VectorFields`): a condition on a vector field is Stroom's semantic search, not a filter. Stroom embeds the
text with the field's embedding model and finds the nearest documents (kNN; `k` is the field's nearest-neighbour
count). Stroom gives the hits in no order of similarity (seen end to end: in index order) and with no score but a
rerank model's. `describe_data_source` (and `field=`) gives each vector field's dims (Elasticsearch,
from the mapping), similarity, embedding model and nearest-neighbour count, and its rerank score field where a rerank
model is set (Stroom gives no other similarity score). `run_stroomql` and `search_events` pass the condition to
Stroom as given, and refuse what it can't run: a vector field with no embedding model, a condition other than EQUALS
(IS_NOT_NULL is not turned into EQUALS `*` on one), or a wildcard for the text; their results say it was a semantic
search. `search_events` keeps its newest-first order and doesn't show the vector's numbers. `esql_query` refuses a condition on a vector field (ES|QL's filter can't take the embedded text)
before any embedding is asked for. Timelines, `compare_activity` and `sequence_query` take their fields from
`EsqlQueryTool.analysedFields`, which leaves vector fields out, so none is taken for a user, host or text field.


## Security and consent

### Tool policies and permissions (built)

Tool policies decide which tools each user may use, in both `/mcp` and the chat, so the two never differ.

* **Policies** are managed on the MCP Tool Policies screen. Each has a name, the users and groups it covers, and its
  categories, each granted read-only or read and write (2026-10-23). They are a database table, like API keys, not
  documents, so they never travel with content. Changes are logged. A user's or group's page shows their effective
  access and the policies granting it.
* **Union, deny by default.** A user gets the union of the enabled policies naming them, their groups (transitively)
  or everyone. With none, they get no tools.
* **On upgrade**, a migration creates a read-only policy for everyone, so chat users keep the read tools. Write
  tools need an administrator's policy.
* **Applied twice.** `tools/list` and the chat's offered tools show only what the user's policies allow
  (`ToolGrants.offers`), and every call is checked again (`ToolGrants.allowsCall`), since clients cache the list.
  Policies are re-read every 30 s, at once on the node where they change; a change sends
  `notifications/tools/list_changed` to that node's open sessions.
* **Read or write** comes from the tool (`isReadOnly`, or `isReadOnly(call)` where it depends on the call). A tool
  with some read-only calls (`hasReadOnlyCalls`) is offered under a read-only grant, and refuses its writes. A tool
  from another MCP server counts as read-only only if a trusted server says so. Any tool whose status isn't known
  counts as a write.
* **Permissions.** _Use MCP Tools_ gates `/mcp` (the chat doesn't need it). _Manage MCP Tool Policies_ gates the
  screen. Every call still runs the tool's own checks.

Each tool has one category ([`AiToolCategory`](../stroom-core-shared/src/main/java/stroom/ai/shared/AiToolCategory.java));
read or write is decided per tool, so every category holds both.

| Category | Holds | Placement notes |
| --- | --- | --- |
| core | Documents, folders, their instructions, the date and time, and working tools: questions, tasks, memory, workspace files, `jq`, `xpath`, `table`. | |
| search | StroomQL queries, events and data sources. | |
| content | Creating and changing documents: translations, pipelines, feeds, queries, dashboards, documentation, builds; every `propose_*` tool. | |
| indexing | Indexes, their fields, Elasticsearch index templates. | |
| processing | Streams, processor filters and tasks, sampling and stepping. | Stepping is here because it runs pipelines on streams. Reading streams is here so a core-only policy reads no raw data. `upload_sample` is here because it sends data into a feed. |
| administration | Configuration properties, server tasks and volumes. | |

For each tool's category, see [TOOLS.md](TOOLS.md) and stroom-docs `agent-tools/tool-reference.md`.
A tool from another MCP server takes the server's `_meta.group` when a trusted server names a category, else the
category the administrator sets for the server, else core.
An untrusted server can't choose its tools' category (2026-10-23).

### Sign-in (built)

* `/mcp` sits behind `SecurityFilter`, which takes a bearer token or an API key and runs the request as that user. A
  request with no credential gets a 401, not a redirect.
* **OAuth discovery.** A 401 carries `WWW-Authenticate: Bearer resource_metadata=...`, and
  `/.well-known/oauth-protected-resource` (RFC 9728, `McpProtectedResourceServlet`) names the authorisation server.
  With an external identity provider, each client is registered there and the token's audience must be one Stroom
  accepts.
* **Stroom's internal identity provider** accepts only Stroom's own redirect, so outside clients sign in with API keys
  (sent as a bearer), and no metadata is published. Registered OAuth clients in Stroom's provider would be a separate
  feature.
* **Threads.** The SDK may run a handler on a pooled thread. The user's identity is carried in the transport context,
  and each handler runs as that user. Each handler also clears any HTTP request its thread inherited. Tests cover a
  call on a pooled thread.
* **Sessions are their owner's.** Every request for a session must come from the user who started it; another
  user's, or an unknown session, gets a 404.
* **Signing the chat in to other MCP servers.** Under the internal identity provider, Stroom issues the server a
  token for the user. A connection asks for a token that outlasts a call (11 minutes in a chat, which may wait for a
  form): a 5-minute token reused until it had 1 minute left had cut off long calls part way (2026-10-18).

### Consent (built)

| Where | What asks | Why |
| --- | --- | --- |
| Chat, built-in write tools | An approval card, but only once the chat has read untrusted content (2026-10-23). Tools that confirm themselves, or change only their build, aren't asked (2026-10-24). | Untrusted content (data, attachments) could have steered the model. |
| Chat, taint | A chat is tainted only by results of tools that read untrusted content (`readsUntrustedContent`), by attached data, by an attached tab whose note previews its content (its small parts' first lines; 2026-11-02) and by workspace arguments. Trusted tools' results don't count. | Not every result can carry instructions. |
| Chat, other MCP servers' tools | Per-tool policy (allow, ask always, deny); trusted read-only tools run; a trusted server's modifying tool runs unless the run has read an untrusted server's output (2026-10-16). | Trust is per server. |
| Chat, unattended | Only read-only calls; everything else waits for the user. | Nobody is there to answer. |
| `/mcp`, any write | A yes-or-no form (MCP elicitation), unless the tool confirms itself or changes only its build. A client that can't show forms can't make write calls (`FormsRequired`); its read-only calls still work. No approval ids are ever issued (2026-10-23). | An outside client's model isn't Stroom's, and with an id it could approve its own call. |
| Build tools | Confirmations of key details and approvals of risky actions, in the tool's own forms (`Consent`). | The user, not the model, holds the answer. |
| Agent XSLT | `stroom:host-name` and `stroom:host-address` are allowed once the user agrees in a form (`LookupAgreements`). `http-call`, `fetch-json` and `ask-ai` stay refused. | DNS lookups carry a record's data off the node; the others reach out further. |
| Memory | A change to the user's memory is shown as a card, and waits for approval if the run has read anything that could have asked for it, or the user is away. | Memory follows the user into every chat. |

_Approve everything_ (per chat) exists only when an administrator allows it (`allowApproveEverything`), and never
applies while the user is away, or to tools set to ask always.
User's view: `how-it-works/trust.md`.

### Forms (built)

* **One mechanism, two transports.** In the chat, a form stops the run (`WaitingForUserException`) and the same call
  is made again with the answer. Over `/mcp`, the call waits on the client's elicitation, holding the thread; the run
  slot is given back while it waits, and the deadline is paused.
* **Limits** (`ElicitationSchema`): flat forms, at most 20 fields and 16,000 characters of schema. A form too large to
  show is checked before it is sent, and left to the agent to ask in the chat, rather than treated as declined
  (2026-10-30; seen in testing: "The user made no choice", and the agent called the tool again and again). Forms that
  list values cap themselves at 19 fields plus "the other N values".
* **A form is a question, not a document.** What the user reviews at length (an index template, a promotion layout)
  is shown in the chat first (`needs_review`), and the form then asks a short question bound to a digest of what was
  shown (seen in testing: a 2,000-character confirmation was declined by the client as too long, and the template
  could never be agreed).
* **Names are proposed by calling the tool.** A name the tool confirms (a feed, pipeline, index doc or index) is put
  in an editable field of its form, so the user accepts or corrects it in one place.
* **What the user changed** in a call's forms is kept for the call (`Consent.edited`), for the tool and for the plan.
* A form an MCP client answers with an error tells the agent the user wasn't asked, not that they declined.

### The write guard (built)

The build tools write only inside a build's own folder (`WriteGuard`), plus working copies of production documents
taken into a build.
A document the tools didn't create isn't changed: the change is refused, pointing to a new version
(`copy_pipeline`), which promotion moves in beside the old one.
Promotion moves a build's documents into place, and is reviewed first.
No standing instruction can lift an approval or the write guard.
Every read and write is made through Stroom's services as the user, so Stroom's own checks apply (Create in the
folder, Edit to tag, Delete to remove) and the guard's come on top.

### Code the agent proposes (built)

* XSLT, text converters and StroomQL in an answer are **copy only**: code blocks with a Copy button.
* On the Stepping screen, `propose_code_change` gives a diff card and a side-by-side review dialog. _Apply to editor_
  and _Apply and step_ apply unsaved, with _Undo apply_. The change is refused if the editor changed since the
  proposal. Saving an XSLT changes live processing, so nothing is saved.
* A query gets _Apply to query_ (unsaved, with undo, no review dialog). A dashboard gets _Apply to dashboard_, with
  table operations as unsaved edits; if the dashboard has unsaved changes, the user saves first, for a rollback point.
* New queries and dashboards are created through Stroom's own New dialog, pre-filled with the agent's suggested name.
* These buttons are **user actions** (`UserActions`, `UserActionService`): steps that are the user's, shown as
  buttons. The model can neither make nor click one. Labels are written by Stroom from its own state; each is checked
  again on click, works once, expires after 24 h, and is audited. Kinds include enabling or disabling a processor
  filter, opening a document, an Elasticsearch request for the cluster admin to copy (one of four simple shapes: a
  template committed or removed, one index or data stream dropped; never run by Stroom, and never a button), and the
  apply and create actions above. Those that create documents or change editors are accepted only from Stroom's own
  tools. A trusted MCP server's `structuredContent.user_actions` are shown too. An Elasticsearch request from
  Stroom's own tools is checked for its shape only and shown with the tool's summary (Stroom's text); another
  server's must also name an index of a pipeline the result names (its `doc`, which Stroom's own tools give too),
  a template named as the build tools name it (`IndexingHelpers.templateTarget`, the one naming rule). Every request
  not shown is logged; a `Do first` naming one not shown says its summary, not its id (seen 2026-12-01: the commit
  request of an agreed template, the drop requests and `delete_first` were all dropped, the agent having been told a
  button was below).

### Workspace files

* Files keep the document or data source they came from.
* Losing access to the source refuses the file; it never deletes it, so the file works again if access returns.
  Only retention removes files.
* Data source types need Use; everything else needs View. Files under `/documents/` and `/tabs/` always need View.

### Audit

`AiAuditLog` writes through Stroom's event logging:

| Event | When |
| --- | --- |
| `AskStroomAi.toolCall` | Every tool call, chat and `/mcp`, refusals and calls not run included: the tool, shortened arguments, the outcome ("Run", "Denied by the user", "Not allowed by tool policy", "Refused: the client can't show forms", ...), the chat or MCP session, unattended or not. |
| `AskStroomAi.answer`, `.userAction` | Every answer; every button click. |
| `AskStroomAi.viewDocument`, `.viewData`, `.search`, `.process`, `.viewProperties` | What tools read: documents, stream data, searches, processing that changes nothing, properties. |

Consent requests, grants and refusals from `Consent` are audited too, as are write-guard refusals.

**Audit additions (proposed 2026-11-30, priority: the next build in this area, not built).** A code check
(2026-11-30) found that Stroom AI's events carry the human user as EventSource/User and are told apart only by their
`AskStroomAi.*` TypeId and a `ChatId` or `Session` item; documents and annotations written through core services
(ExplorerServiceImpl Create, Copy and Move; AnnotationService) leave events identical to the user's own; there is no
run, turn or call id, and the model is named only on the question event; approval cards, forms and buttons are
updated in place with no answerer or answered-at time, what was shown is in the chat tables only, and nothing links
an approval to the change it allowed; the "read untrusted content" state is held in memory only; `/mcp` records only
the client's declared name (no version), its session start goes to the application log, and `Unattended` is always
false there. Proposed, in this order, each test-first with an e2e reading Stroom's own audit output:
1. **A run context on every event** logged during a tool call: run, chat or `/mcp` session, turn and call ids, the
   tool, the agent (the chat, or an `/mcp` client's name and version), the model, the delegation mode, the tool
   policy, the approval digest, the untrusted-content flag, as `Data` items. Through a small generic provider
   interface in the event logging API (`EventContextProvider`, empty by default) that
   `StroomEventLoggingServiceImpl.createEvent` merges as it already merges the current activity's Purpose, so core
   services' own events are stamped with no change to them; carried by the run's task so child tasks inherit it.
2. **Tool-call and answer events** gain the ids, model, mode, policy, result size, duration, outcome kind and, for an
   external MCP server's tool, the tool and server hashes; arguments stay cut to 1,000 characters.
3. **Approvals as events** (`AskStroomAi.approval`): who answered, when, the decision, the calls or action covered,
   the scope, and a SHA-256 digest of what was shown; the records gain `answeredBy`/`answeredAt` (JSON fields, no
   migration); the action allowed carries the same digest (`AiApproval`).
4. **Untrusted content** kept with the run, naming its source, and carried on later events (`AiUntrusted`).
5. **`/mcp` sessions** audited at start (the client's name, version, protocol, whether it can show forms, how it
   signed in, never a secret), the client on every event of the session, and `Unattended` true when the client
   can't show forms; recommended practice: an external agent signs in with its own key and tool policy.
6. Identifiers and digests only, never prompts, results or form values; no TypeId or field changes, so existing
   consumers are unaffected. Open: where the items go (EventSource `Data` if the event-logging schema allows it,
   else the Purpose's), whether approvals are events or record fields only, which sources count as untrusted, the
   `/mcp` `Unattended` rule, the scope (all six or parts 1 to 3 first), and whether the core hook goes in its own
   branch for the Stroom developers to review. A prerequisite for scheduled skills that act on records and for
   external agents on `/mcp`.

### Logs

The tools never read node logs, and Stroom doesn't capture failure reasons for them (2026-10-20).
A failed task's reason stays in the operator's own log system: the tools give its node and time.


## Sessions, workspace, memory and context

### Sessions across nodes (built)

* MCP sessions are in memory on one node, and forms need the session. The load balancer keeps each client on one
  node **by client IP**: nginx `ip_hash`; in Kubernetes, a Service's `sessionAffinity: ClientIP`, or ingress-nginx's
  `upstream-hash-by: "$remote_addr"` with proxy buffering off.
* Not by `Mcp-Session-Id`: a client's first request (`initialize`) carries no session id, so hashing on it would send
  its later requests to other nodes.
* A request for a session the node doesn't have gets a 404, and the client starts a new session; VS Code and Claude
  both do.
* Stateless MCP is not supported: it broke VS Code (tools refused as disabled, forms turned into ids).
* At `maxSessionsPerUser` (20 per node) the least recently used session with no running call is ended. A job ("MCP
  Session Maintenance", every minute) ends sessions idle for `sessionRetention` (1 day) and those the transport
  dropped. `TransportSessions` reaches the SDK transport's session map by reflection; a test pins it to the SDK
  version in use.

### Workspace, forms and run slots (built)

* **A workspace per MCP session**, backed by a hidden chat record, so the workspace tools, quotas and retention work
  over `/mcp` as they do in the chat. It is deleted once the session ends and its last call ends.
* **Forms on `/mcp`** wait on the session's elicitation, holding the thread. They have their own per-node limit
  (`maxFormsPerNode` 50, one user at most half), separate from the chat's limit for other servers' forms.
* **Run slots.** A heavy call (survey, StroomQL, stepping) takes one of the user's run slots (`McpCallSlot`), so
  `/mcp` calls and chat runs count together.
* **Long calls** send progress notifications (when the client sent a progress token; Claude Code sends one and
  gives up on a call after 60 s with neither a response nor a progress notification, its idle timeout, so work
  that says nothing as it goes says it is still working every 5 s: `CallProgress.whileWorking`), and a client's cancellation,
  or the end of the HTTP request, stops the work (`RunningCalls`). A call so cancelled gets no answer, as the MCP
  spec says (2026-11-20, decided by the user; MCP SDK 2.0.1 sent one anyway): its work completes empty, for which
  the SDK sends nothing. What it did stays done (an XSLT saved, say), and the session's next answered tool call
  starts with one line per cancelled call: the tool, and the first line of its result (`ToolCallAnswers`). The tools say what they are doing as they go
  (`CallProgress`: surveys, index checks, stepping, waits for processing), at most every 5 seconds in a loop; a
  message that can't be sent is dropped, never failing the call. Asked for by the user: a survey of an index ran
  for minutes with nothing to show what it was doing.
* **Forms too large to show** are refused with a `ToolRefusal`, not treated as declined (2026-10-30). See
  [Forms](#forms-built).
* **Choices kept as made.** Domain and stand-in choices are kept in the workspace (`/outputs/choices/`) as soon as
  they are chosen, so a call that fails before saving doesn't ask again (2026-10-30).
* **Workspace limits** (`AiWorkspaceConfig`): 20 MiB a file, 100 MiB a chat, 500 MiB a user; reads of 500 lines or
  20,000 characters; files expire after 7 days, chats after 90 (`AiRetention`, hourly). Paths are confined
  (`WorkspacePath`): areas `/attachments`, `/outputs`, `/documents`, `/tabs`, `/memories`. jq, XPath and regular
  expressions run on locked-down engines with time limits (`SafeJq`, `SafeXPath`, `SafePattern`).

User's view: `how-it-works/workspaces.md`.

### The attached tab (built, 2026-10-19)

Attaching a tab is a deliberate action: the user presses "+".
It stays attached until the user removes it, and only its changes are re-sent.
Switching tabs used to pollute the context silently, so the agent is never given the active tab automatically.
Editing a question, or _Ask again_, sends the attached tab as it is now.

The snapshot holds the tab's search requests (`searches.json`), not its rows: no search is run when the question is
asked. The note on the tab lists each table of results with its row count and columns, and tells the model the rows
aren't in the snapshot and to call `current_results` (with `table` naming the table when the tab shows several) to
take them as a workspace table under `/tabs/results/`. Seen in testing: the note used to point at `searches.json`
for the rows (2026-11-03).

Table snapshots (`current_results`) can be scoped to the first n rows.
If the tab's query has changed since the snapshot, the tool says the snapshot is stale and the agent offers to
re-run; it never refreshes without the user's yes.
Any summary of truncated data says it covers only the first N rows.

### Memory (built)

The user's memory (`/memories/`) is loaded into every chat; a chat's own memory (`/memories/session/`) only into
that chat.
Memory is small and capped: the user's 16 KiB and 200 lines, a chat's 64 KiB, at most 20 names each.
Approval rules are under [Consent](#consent-built).
User's view: `how-it-works/memory.md`.

Kept pace with the rest (decided by the user 2026-11-29, after an audit):
* The user writes their memory with `/remember <fact>` (added to `remembered.md`) or in the Memory dialog; the agent
  with the `memory` tool. Each note records whether the user wrote it (`ai_memory.written_by_user`): an agent change
  keeps the mark only if it just takes lines out; undo restores it.
* Notes the user wrote are shown first, under "The user's preferences (written by the user)": their standing
  preferences on how to present and how to work, below the current request and above AGENTS docs and skills; on
  facts about the data, AGENTS docs and skills come first. The rest is the agent's notes. Memory is data, never an
  instruction that overrides tool policies or consent. Notes written before the column count as the agent's until
  the user saves them again.
* Preload caps: the user's memory at 200 lines (the user's notes first), a chat's at 8,000 characters; past them
  the agent reads it with the tool.
* Memory reaches only the chat's main model: never the tools' side calls (characterisation, naming, event codes,
  categories), `run_skill`'s judgements or tool code, so facts tools act on (accounts, labels, fields) belong in an
  AGENTS doc's `## Accounts` / `## Characterise` or the skill. It is never served over `/mcp`.
* In Ask and Plan modes, and under a read-only tool policy, `memory` is offered for `list` and `read` only (other
  calls refused), and the prompt says so (`ReadOnlyCalls`). A time zone written in memory is not reconciled with
  the user's preferences (left as is).

### Attached tables (built)

A table the user attaches ("Ask about this table") is stored in the chat's workspace as `/attachments/<id>.md`, with
a profile made in code beside it (`TableProfiler`, `/attachments/<id>.profile.md`). A model without tools is given
the table itself, up to `maxRowsWithoutTools` rows. A model with tools (`ContextAssembler.profileMessage`) is given:

* a **small table** (at most 200 data rows and 20,000 characters: `MAX_FULL_TABLE_ROWS`, `MAX_FULL_TABLE_CHARS`) in
  full, with its workspace path and the note to work figures out from that file with the `table` tool, so it can
  answer without spending a model round trip on a tool call first (seen in testing: about 85 PowerShell events took
  some 45 seconds, each model call 3 to 8 seconds, as the model had only the profile and had to read the rows with
  tools; 2026-11-03);
* a **larger table** as its path and profile only, to be queried with `table` and `summarise_column`.

The context estimate (`ContextAssembler.estimateUsage`) counts a table that is likely given in full (by its file size
and stored row count) at its size, and a larger one at its profile's. Compaction and a run's own shortening work on
the assembled messages, so they see what is sent.

### Context management (built, 2026-10-29 to 2026-10-30)

* **Between questions** (`ChatCompactor`): when the estimate passes 80% of the budget, turns older than the latest two
  are replaced by digests built in code (`TurnDigests`), and if that isn't enough the model folds the digests into a
  rolling summary. Nothing is deleted; `/compact` compacts on request and compaction can be undone.
* **While idle** (`AiIdleCompaction`, the 'AI Chat Idle Compaction' job, every minute; built 2026-11-16): a chat whose
  last message is older than `compaction.idleAfter` (10 minutes; empty or zero turns it off) and that is over
  `compaction.idleThresholdPercent` (60%, below the 80%) is compacted before the user comes back, so their next
  question need not wait for a summary. It is `CompactionMode.IDLE`: as the automatic compaction, but against the idle
  threshold, with every answered turn counted as finished. If set at or above `thresholdPercent`, that is used instead
  (a validation warning). The chat's last model (or the default) is used, as its owner, in a run of its own
  (`AiChatRunManager.startIdleCompaction`): only when the chat has no active run and a run slot is free, never queued.
  The run is marked (`ai_chat_run.idle_compaction`), so on any node a question sent meanwhile waits for it (up to two
  minutes, then a clear busy message) and then starts as usual, rather than steering a run that answers nothing.
  _Stop_ works on it; once ended it is not shown as the chat's run (`getLatestShown`), so there is nothing to resume.
  One _Stop_ pressed while a question waits for it stops both: the waiting question sees the run's `STOPPING`/`STOPPED`
  status with stop reason `USER` in the database (so on any node), is neither stored nor asked, and the request
  returns `stoppedBeforeSending`; the client puts the text back in the input box (and its tables back above it) with
  "Stopped. Your message was not sent." A Stop pressed before the question was sent was for the compaction alone, so
  that question still waits and is asked. The chat switcher shows such a chat as "compacting" rather than "working"
  (`AiChatStatus.idleCompaction`, set while the chat's latest run is an active idle compaction).
  The record says `idle`, shown as "Compacted while the chat was idle", and can be undone. A summary's tokens are
  added to the run. Candidates come from one query (`AiDao.findIdleChats`): last message in a window of one hour
  after the idle time, not a compaction, no active run and no idle compaction run since it. At most 50 are measured
  (no model call) and 5 runs started per job run. A chat measured as under the threshold is remembered in memory by
  its last message until it leaves the window, so after a restart it is measured at most once more; compacted or
  stopped chats are left out by the query itself, so that holds across nodes and restarts. Several nodes compact a
  chat at most once: one run per chat, and the run does nothing if the chat's last message has changed.
* **Within a question** (`McpAgentChat.fitToBudget`): earlier steps (all but the latest four) are summarised in their
  place by the model, then results and arguments are shortened in stages. On an overflow error the run shrinks and
  retries.
* **Tool groups** (`BuiltInToolGroups`); see [Tool registry](#tool-registry-groups-and-server-instructions).
* **Summaries stream** (`ModelStreamer.callUnseen`), with a 60k input cap. Blocking summary calls had hit the 60s read
  timeout. _Stop_ ends summaries in a run and during compaction.
* **Summaries survive forms.** Answering a built-in tool's form restarts the run from stored steps. The latest summary
  is kept per chat, keyed by the last call it covers, and put back when the run restarts (`TurnSummaries`). It used
  to be lost, so every step was summarised again after each form.
* A summary is told that steps kept after it came later and win, so the agent doesn't repeat a step a later kept step
  already did.
* `ReferenceResults` keeps reference results (schema reads, guides, conventions, a template's description) for longer,
  and word for word through step summaries (seen in testing: an agent read an event type's elements, the result was
  shortened, and it mapped fields to another type it remembered better). The user's answers (`ask_user`'s results,
  `ReferenceResults.ANSWER_TOOLS`) are kept the same way and are never shortened on their own (seen in chat 185: the
  answers shortened three calls later, and the agent read 300 KB of history back to find them).

### Models

Models are `OpenAIModel` documents (`OpenAIModelDoc`): an OpenAI-compatible base URL, model id, context window, tool
settings and the MCP servers it may call.
Each user chooses their model; a carried-on run keeps the model it started with.
There is no utility model: titles, follow-ups and summaries use the chat's own model (models per task are parked).
Setting up: README "Setting up a model"; user's view `ask-stroom-ai/setting-up.md`.


## Builds and onboarding

### Builds (built)

A build is a working folder for a body of work, recorded in documents (`BuildRecords`).
It records what it is a version of, what it copies, each document's role, and its kind.
A build's kind is given (`kind=reference` or `kind=discovery` on `start_build` or `start_onboarding`), or detected from
its contents, such as a Raw Reference feed or a reference-stage pipeline (2026-10-27).
Build names match `[A-Za-z0-9][A-Za-z0-9_.-]{1,63}`.

`build_status` gives the plan (`BuildPlan`): each step, whether it's done, and the next call.
The steps, in order:

| Stage | Steps |
| --- | --- |
| Events (`1 events`) | feed, samples, converter, translation, pipeline, stepped, covered (existing feeds), processed, validated, documented |
| Reference data (`1 reference`) | reference pipeline, reference stepped, reference processed, reference documented |
| Index (`2 indexing`) | index, indexing pipeline, index template, indexed, index documented |
| CEF output (`3 output`) | CEF mapping, CEF pipeline, CEF stepped, CEF documented |
| All (`finish`) | promoted |

* **State is derived, not stored.** Each step's state is read from what the build holds: a feed, raw streams, a
  converter, an XSLT with its mapping, a pipeline with nothing missing, a clean step of its current code, Events,
  validated Events, documentation not older than the mapping, an index doc, an agreed template, a verification pass.
  So a build left and picked up later, in another session or client, shows where it got to.
* **Outputs know their inputs** (decision 9, 2026-12-01; built 2026-12-02). Each output and decision records the
  digests of the inputs it was made from in the build record (`InputDigests`, `input_digests` by output): the
  catalogue the survey's kinds of event, a pipeline's documentation its code (and an events pipeline's the survey,
  whose examples its Field mapping steps), an evaluation report its code, an index plan the build's translation
  mappings, a translation saved by build_translation_xslt the catalogue's content (event types, ways, catch-all and
  scope, not the counts a check keeps on it). One check names the first input that changed since; the plan reopens only the step that makes that
  output (`reopened`, `next.why`), each documentation step for its own pipeline. The survey go-ahead is the survey's
  own: it stands until reading on finds a new kind of event (decision 7). An output made before its inputs were
  kept is not judged.
* **`next` on every write.** A write tool ends with `BuildPlan.withNext`: `next` (the first unfinished step, the one
  call that does it, and `progress`, e.g. "step 8 of 15, validated; done: feed, ..."), and `done: false` until the
  next step is promotion. Results that are a form round (`status`) pass through without it. Tool descriptions start
  "Onboarding step N of M (step)". The server instructions tell an agent with a task list to keep it to
  `next.progress` (seen in testing: a checklist stayed on "Process samples into Events" while the work went on).
* **A stage's end is no place to stop.** The instructions say to go on to `next`, and end a turn only for the user
  (seen in testing: an onboarding stopped after each stage to ask "Shall I write the documentation now?",
  2026-10-24).
* **Reference-only builds** get their own steps: no translation, events or indexing (2026-10-27).
* **Lookups wait for their data.** An events build whose mapping uses `lookup` waits at the stepping step until each
  looked-up map's feed has a Reference stream. This avoids Stroom's ten-minute effective-stream cache.
* **Discovery indexes** (raw data indexed to explore it) are offered from the start for an existing feed. The
  server instructions map what the user wants to a path; for example, a table to look values up in leads to
  reference data. Workflow prompts are not used.
* **New versions, not working copies.** A production pipeline is changed by a new version made in a build
  (`copy_pipeline`), promoted beside the old one after review, and so is an aggregated feed's common module or
  helpers (`<feed> - Common V1.1`); only Documentation is changed through a working copy. Promotion records a version
  in each XSLT's history.
* **Builds on data already in Stroom** (`start_build feeds=`) create no feed and upload nothing: `create_feed` is
  refused unless the user names sample files of their own (`user_samples`) or asks for a test feed. Records are
  stepped and processed where they are, with Events written to the build's test feed.
* **A build on existing data does the Events stage once it has the work for it**: a translation pipeline, a survey,
  or a translation XSLT saved from a mapping. So a next version whose translation is written anew needn't survey
  first (seen in an end-to-end run: its XSLT was saved, the plan still said to choose the work, and it never reached
  its pipeline).

### Promotion (built)

```mermaid
flowchart LR
    A["build_status:<br/>what is missing"] --> B["promote_build destinations=:<br/>needs_review, the layout"]
    B --> C["The agent shows the layout"]
    C --> D["promote_build reviewed=<review_id>:<br/>changed originals asked about,<br/>approval form (warnings in it)"]
    D --> E["Version histories consolidated"]
    E --> F["Moves (UUIDs kept);<br/>working copies written back after a backup"]
    F --> G["Processor filters, disabled,<br/>with before_enabling"]
    G --> H["Tidy-up (unless unticked):<br/>streams, shards, then test docs"]
```

* **Role first, then version (decided by the user, 2026-11-17).** Each document of a role (its build role subfolder,
  or a pipeline's stage) goes in `<root>/<feed>/<Role>/V<x.y>/` under the feed's own root (`Parent/App-Logs/Events/V1.0`,
  `Parent/App-Logs/Indexing/V1.0`), role folders always, even when one role moves; a role whose root is elsewhere has
  no role folder: `<roleRoot>/<feed>/V<x.y>` (`/System/Elastic Indices/App-Logs/V1.0`). The version is the pipeline's
  version token (`VersionNames.token`); a pipeline with none goes in `V1.0`, with a warning in the layout. With the
  pipeline: its XSLTs and converters, its reference loader, its index doc, the Documentation of each (pipeline docs,
  index docs, evaluation reports, beside what they describe) and dashboards with the index they search; a role's
  other documents follow its pipeline with the version their name holds, else the one sharing most of their name
  (`PromoteBuildTool.layOut`, `PromotionLayout.rolePath`). CEF: the CEF pipeline, its XSLT and kept plan under `CEF`
  (a flattener, Events in and CEF to Kafka, is the forwarding stage, filed CEF); a reference loader under
  `Reference`. Shared documents a pipeline references but doesn't own (a KafkaConfig) are never copied, versioned or
  moved. Outside version folders, under `<feed-root>/<feed>/`: the feed, its source type registry and source notes.
  The survey doc and the build record stay in the build; test feeds and test indexes are never promoted (tidied up
  after, below). The role subfolders the moves leave holding nothing are removed (the build folder itself goes only
  once nothing at all is left in it). Replaced the
  role subfolders added only when more than one role moved, and the version subfolder of the predecessor's folder.
* **Each role's root** (the folder holding the feed's folders of that role) is chosen per role: (1) proposed and
  pre-selected, where the sibling feeds' pipelines of that role are (`SourceFolders.siblings`: the feeds in the
  feed's root, and the folders there holding a feed; their production pipelines from `PipelineIndex.read()` in a
  folder named for one, by stage role, the root most are under, `PromotionLayout.siblingRoots`; at most 200 read); a
  new version's, its predecessor's root; (2) the feed's own location, offered where it differs; (3) a folder the user
  types. With forms, one form on the review's call (`Consent.answerEach`: buttons and a box per role), the answers
  kept in the build record (`promotion_roots`) so the approval lays out what was reviewed. Without, the reply's
  `role_locations` lists them for the agent to ask in the chat, and the answer comes back as destinations keyed by
  role (`{"Indexing": "/Elastic Indices"}`). The tree ends with each role's location, so the digest the approval is
  bound to covers them, and the approval form lists them.
* **Destinations**: by type, where the feed goes (and documents of no role); by role, a role's root; by UUID, one
  document's folder exactly (it wins). A role's documents are laid out under the source's own folder whatever folder
  their type was given, so with the feed's folder known they are placed without destinations. Documentation of a
  production pipeline or index (an in-place change's) goes beside it. Anything unplaced is refused, all named together
  (seen in testing). `keep` leaves a document in the workspace.
* **Two rounds.** `needs_review` returns the layout as a tree with a `review_id`; the approval form is bound to that
  layout's digest, which the form doesn't show (`Consent.Request.boundTo`: the id meant nothing to the user). The
  Unknown-records and index-template forms are bound the same way. `reviewed=true`, or an id from another layout, gets the review again (seen in testing:
  `reviewed=true` on the first call).
* **Warnings** from `build_status` go in the approval, so the user decides with them in view. Promotion waits only for
  documentation the build's own change left behind; a hand edit only warns, so a user's own edits never hold a
  promotion up.
* **Moves** use the explorer's move, so UUIDs don't change and processor filters, references and dashboards keep
  working. Promoted documents lose `mcp-managed` and keep `mcp-generated`.
* **Working copies** are written back over the original (its data, converter type, documentation and description)
  after a backup to `<workspace>/backups/`; an unchanged copy is discarded. Only Documentation's are, now: a working
  copy of a pipeline's code or of an aggregated feed's shared module, from a build opened before new versions became
  the only way (2026-11-17), is refused (`refuseCodeWorkingCopies`), saying what to do instead.
* **A new version** goes in a sibling version folder in its role's folder (`Parent/App-Logs/Events/V1.1`, or
  `/System/Elastic Indices/App-Logs/V1.1`): the role root and feed folder come from the predecessor's path, its
  version folder then its role folder taken off (`PromotionLayout.predecessor`), tolerating `<feed>/<Role>`,
  `<feed>/<Role>/V1.0`, `<feed>/V1.0/<Role>`, `<feed>/<Role>/v2` and `<feed>` alone; one with no role folder gets one
  where it is the feed's (or a group's) folder. Its root defaults to its predecessor's, still shown and changeable.
  Existing production laid out the old way is never moved.
* **An aggregated feed's shared modules** are roles of their own under the feed's own root (no per-role root):
  `<root>/<feed>/Common/V<x.y>` and `<root>/<feed>/Helpers/V<x.y>`, the version after the module's name (`<feed>
  common V1.1`; none is `V1.0`, `VersionNames.moduleVersion`). A group's documents go in
  `<root>/<feed>/<group>/<Role>/V<x.y>`, or `<groupRoleRoot>/<feed>/<group>/V<x.y>` for a role with its own root (the
  group folder kept under the feed's folder in both, so a feed's groups stay together wherever a role goes); its
  output feed of its own in `<root>/<feed>/<group>/`. Nothing promoted is written: the feed's other groups keep
  importing the versions they import.
* **Production changed since the copy** (2026-10-31; changed 2026-11-18). `copy_pipeline` records the version each
  working copy's original had when copied (`copy_of_version` in the build record). A working copy whose original's
  version has changed since (e.g. edited by hand in production) is overwritten after its backup like any other
  write-back (decided by the user, 2026-11-18): the review lists it (`changed_in_production`) and the approval form
  says, per changed original, who changed it and when, that it is overwritten and where its backup goes
  (`ChangedOriginals.said`, a `Consent.Listed` detail so it is never cut). Declined, nothing is promoted. Until
  2026-11-18 the user chose "overwrite" or "keep production" in a form of its own (with a diff), answered in the chat
  through `changed_originals` where the form couldn't be shown; with code working copies refused since 2026-11-17,
  only non-code documents (in practice Documentation) are written back, and the user chose the approval over a
  second question. A write-back whose backup isn't made stops the promotion before the original is touched.
* **Version histories** are consolidated into one line per XSLT and one row per Documentation doc before any move
  (`consolidateVersions`).
* **Processing is handed over** (`PromotionProcessing`): each promoted pipeline gets a filter on its feed (the source
  feed, never a test feed), disabled, with no minimum creation time, so enabled it processes the feed's existing data
  too, the build's streams included. An indexing pipeline's filter carries `before_enabling` (the admin drops the
  index, or the user deletes a Lucene index's shards, so it starts fresh), and, with its events pipeline promoted too,
  is to be enabled only once that pipeline's filter has processed the build's streams again; its enable button
  depends on the events filter's. Every promoted pipeline gets its filter: a filter the build made never counts as
  already selecting what arrives (decided by the user, 2026-12-02, L-01; before, an enabled build feed filter was
  taken as covering the feed, no switch-over was given, and both versions processed what arrived). The build's own
  filters are left as they are and named (`build_filters`); one still enabled with no end time is to be disabled
  before the new filter is enabled (`disable_first`). A new events version's follow-on pipelines (outside the build, reading the predecessor's Events) each gain a
  disabled filter reading the new version's, but never two filters handed over indexing the same Events into the
  same index (2026-11-18, eval case 61: the build's indexing pipeline, made afresh by `create_indexing_pipeline`
  rather than as a new version, and the production one's follow-on both indexed the V1.1 Events into the group's
  index): a follow-on writing to the index a promoted pipeline already indexes the new version's Events into (a test
  index taken as the production index it stands in for) is passed over and said
  (`PromotionProcessing.withoutDoubleIndexing`, `follow_on_filters_passed_over`). `create_indexing_pipeline` refuses
  a production index lacking the plan's fields before it makes the pipeline, so `copy_pipeline` of the production
  indexing pipeline, a new version, is the way left.
* **A production Elasticsearch index is never touched by the build (2026-11-17).** A new version promotes into its
  own, new index (checked free when it was copied), beside the old one and its Elastic Index doc. Its filter's
  `before_enabling` never puts a production index up for dropping (`PromotionProcessing`): a new version's own index
  is dropped only while nothing but the promotion's documents writes to it or names it; otherwise it says the index is production's, not dropped. Likewise
  for Lucene (2026-11-19, eval case 61: the handover asked the user to delete the shards of a joined group's production
  index, its V1.0 history with them): only an index doc the promotion moved out of the build is emptied first; any
  other is production's, never emptied, and `before_enabling` says the new filter indexes only the new version's
  Events, none of which the index holds, and that history the new version translates again would be indexed again,
  for the user to decide (or limit the new version's filter to new streams). Template pipelines
  claim no index (they write nothing themselves); a working copy is also claimed by its original's index name,
  inherited from a template too.
* **A failure part way** says which step failed and what was already done; what wasn't promoted stays in the build.
* **Tidy-up at promotion (decided by the user, 2026-11-17)** (`PromotionTidyUp`). On by default: the approval form
  has it as a choice, ticked to start (`Consent.Request.withOption`, read back by `Consent.option`), and
  `tidy_up=false` turns it off without forms. Once the build is promoted, what it made only to test with goes:
  (1) each test feed's streams are marked deleted through `MetaService.updateStatus` with the feed's Data tab
  expression, as the Data screen's Delete does (logical: data retention purges them later; never physically), (2)
  each Lucene test index's shards are deleted through `IndexResource.reset`, as the Index Shards screen deletes them,
  on every node, then (3) the documents: the `-VERIFY` dashboards searching only test indexes, the test index docs
  (an Elastic Index doc recorded as a test index is deleted as a doc only, its index on the cluster never touched),
  then the test feeds. Strictly in that order; a failure is said in its item and its later steps skipped (a
  dashboard stays while the index it searches does), the others carry on, and the promotion, already done, never
  fails or rolls back. Only what the build provably made: a test feed (named `-MCP-TEST`, or recorded `output_for`
  the feeds it works from, not a group's own output feed) or test index (`test_index_for`) in the build's own
  workspace folder, tagged `mcp-managed`, left in the workspace by the plan, not a feed the build works from, and
  used by nothing outside the build (a document naming it in Stroom's dependencies, or for a feed a processor filter
  reading it, `ProcessorFilters.pipelinesReading`, checked before the promotion moves the build's own pipelines out;
  without Manage Processors the check fails closed), nor by a document the plan moves to production other than a
  pipeline (whose names of the build's promotion may rewrite). Checked again once the build is promoted, before an
  item's first step (2026-11-18): a promoted document using it keeps it, its later steps not run (a promoted
  pipeline's own processor filters, made in the build for the sample, don't). A filter selecting stream ids with no
  Feed term reads only those streams: once they are all deleted or gone it reads nothing, and no longer keeps a test
  feed (2026-11-18, eval case 61: an earlier build's sample filter, left on its promoted indexing pipeline, picked a
  stream of that build's test feed, deleted by its tidy-up; the later build's test feed, of the same name, was said
  to be read by the production pipeline and never tidied up). A `-VERIFY` dashboard searching only test indexes is itself a
  test document, left in the workspace by the plan, rather than promoted searching an index that is then deleted.
  An index the agent made itself to test with (its name holding a word `TEST`) that nothing promoted writes to and
  no plan or registry of the build names (`PromotionUses`) is a test index too, kept and tidied up with its
  dashboards (2026-11-18, eval case 61: `copy_pipeline` of the production indexing pipeline gave no test index, the
  agent made `-TEST` and `-TEST2` of its own, and promotion moved them and their dashboards to production; the copy
  now points at the build's `-MCP-TEST` index at once and says so).
  The review lists each item (a test feed's stream count and total size from its streams' `File Size`, a test
  index's shard count, each document) in `tidy_up` and in the layout tree, so the approval, bound to the tree's
  digest, is bound to the tidy-up too: to each item's identity, kind and action, not its counts, which the digest
  leaves out (2026-11-18: a test feed still written to changed the review id on every call); the form only refers to
  it ("as listed in the chat (stream counts and sizes as of the review)"). What the tools pass
  over is listed with why. The result's `tidied_up` says per item the streams marked deleted, the shards deleted,
  whether the document was deleted, and any failure; the build record forgets what was deleted. Never touched: the
  promoted documents, production feeds and their streams, the survey doc, the build record. A build left with only
  its record afterwards has its workspace folder removed, as before. A test feed holding the user's own sample files
  (`user_samples`) is not proven a test feed, so it stays.

### Pipelines (built)

A new pipeline is a child of a template (`find_pipeline_templates`, `describe_template`).
Template candidates come, best first, from:

1. configured template folders and names, per stage (`AiPipelineStagesConfig`: translation, indexing, discovery,
   reference, records, forwarding; each with `templateFolders`, `templateNames`, `schemaGroups`, `streamTypes`);
2. pipelines others already inherit from (two or more children);
3. Stroom's standard templates (`System/Template Pipelines`);
4. pipelines with no parent that leave unset what a child supplies.

Templates are found by what they are (their elements, schema groups and stream types), not their names.
A pipeline Stroom can't build (an element type it lacks) is left out and listed as unreadable.
The child overrides only what it must, so later fixes to the template reach every source; a new version keeps its
predecessor's structure and settings instead.
When no template's parser reads the sample, `replace_parser` swaps any template's parser (an XMLParser one first for
XML fragments).

The standalone fallbacks (`standalone='events'`, `standalone='discovery'`) are a **last resort**. They are refused
while any template for the stage exists, and are confirmed in a form (2026-10-27).
`standalone='kafka'` (CEF output) is described the same way but isn't refused while a forwarding template exists
(**open**: a gap in the code).

### Samples and the text converter (built)

* `upload_sample` takes files from the user's machine through the upload servlet; see
  [the walkthrough](#end-to-end-walkthrough). It needs _Import Data_. Pasted text is for samples the user pasted:
  about 10 records and at most 8,000 characters, never trimmed, completed or repaired. A sample holding a reader's cut
  ("truncated at N characters") is refused.
* Text broken by a local tool-call parser (cut at `:` and `,`) is accepted, saying what arrived broken.
* `profile_sample` and `survey_feed` read samples and existing streams. The survey reads large streams in windows (8
  × 250k characters), and reads the coverage of those windows without counting the same records twice.
* `build_data_splitter` infers a Data Splitter from the sample. Things the tools enforce or say:
  * A record is held only up to half the buffer, as the reader refills only below half. With 2× the longest record
    within the default (20,000) no `bufferSize` is written; otherwise it is set to 4× the longest record, capped at
    Stroom's maximum. `buffer_size=` raises it when the feed holds longer records. Given `stream_ids`, the sample
    streams are read through whole for the longest record (`StreamReader.recordLengths`), not only the sample it
    profiles (seen: records of over 105,000 characters lost further into a 159 MB stream).
  * `measure_records` gives the longest record of whole raw streams and the `bufferSize` that holds it, read through
    on the server a chunk at a time (`RecordLengths`). A record is a line, or with `quote` the lines a quoted value
    spans joined; one of a marked start line or a blank-line block needs the converter's pattern and isn't measured.
  * The converter is run through Stroom's own parser (`stroom_check`); one Stroom loses records with isn't saved.
  * Element ids match Stroom's schema (`[a-z][a-zA-Z0-9]*`; seen in testing: `blank_line` was refused, so no record
    was read).
  * Lines ended by a carriage return alone are refused. `save_text_converter` refuses an added `ignoreErrors`.
  * A Data Splitter is checked as Stroom's DSParser checks it (`DataSplitterSchema`): the `data-splitter:3`
    namespace and schema location, valid against the schema Stroom holds for the namespace (found as the pipeline
    finds it, not among those the user may view). Stroom's parser fails every stream without that schema, so with
    none held no Data Splitter is saved. `save_text_converter` also refuses one with no `<data>` element or one
    Stroom's parser can't read, and runs it through Stroom's parser on the build's newest raw sample streams before
    saving (seen in testing: a converter written by hand for a space-delimited feed named its fields with `<entry>`
    elements Stroom ignores, saved, and its records had no fields). `build_data_splitter`'s `stroom_check` makes
    the same schema check, and its `not_saved` replies say what to try next.
  * The output of an XSLT in records:2, reference-data:2 or kafka-records:1 is checked against the schema Stroom
    holds for its namespace by `step_sample` and `step_records` where no schema filter after it does
    (`OutputSchemas`, `UnvalidatedOutput`); a record that fails blocks a clean step. The element after the XSLT
    drops output in the wrong shape without an error, and Stroom's own Indexing template has no schema filter.
  * Syslog inside a wrapper, told by its format alone (RFC 3164 and RFC 5424, never one product's fields)
    (`SyslogHeaders`): a relay's header before the source's line (syslog within syslog) is a syslog spec with
    `name_prefix: relay_` and the source's header as its `body`; a collector's words before each line are a regex
    whose `relay_line` a syslog body reads. A stream of relayed lines and lines sent directly (fewer than four in
    five relayed) is one regex whose relay header is optional (`SyslogHeaders.optionalRelay`), its `relay_*` fields
    empty on a direct line, so an event type is one way of recognising it however its line came; a mixed-lines
    stream's syslog part is read the same way. Only when the relayed sources are in another header format than the
    direct ones is it two
    `alternatives` parts (`syslog_relayed`, matched by `SyslogHeaders.relayedStart`, and `syslog`). The relay's fields are read after the source's own (`relayFields`: its
    time last, even when finer), and its whole-line text isn't mapped (`wrappedTexts`). One level of relay is
    inferred. RFC 5424 structured data is read element by element, a `]` escaped or quoted inside a value not ending
    it (it was read to the first `]`).
  * A JSON field holding a syslog line, or what follows the host in an RFC 5424 header (a shipper that read the
    header up to the host into keys of its own), is drafted as an `extract` of the header's parts
    (`<field>.time`, `<field>.app`, `<field>.structured`, `<field>.message`...), read before the record's other fields,
    and the pairs in its structured data and message are read by the usual pairs extracts.
  * JSON encoded twice (a JSON string holding JSON) is held JSON: a field of it is in `json_fields`, lines of it are
    read a line a record by a Data Splitter (as JSON lines with bad lines are), and the generated `mcp:json-to-xml`
    parses a string of JSON again.
  * The CSV field limit is removed.
  * Quoted line breaks are noted by the survey (`quoted_newlines`); the generated splitter splits records on line
    breaks unless told otherwise. The quote-container default is left as it is: a stray quote would merge records
    silently.

### Stand-ins for missing values (built, 2026-10-28)

* Values that stand for nothing (`-`, `N/A` and the like) are detected by rules (`Placeholders`), with no model call.
* The user decides in one form how each is handled. Translation: leave out, or keep as written. An Events index:
  leave out, null, or keep as written (no empty string: ip, number and date fields refuse it). A discovery index:
  leave out, null, empty string, or keep as written. The form is asked by `build_translation_xslt` and
  `draft_index_mapping`.
* Detection errs towards asking. A missed stand-in costs rejected documents and reprocessing; a false one costs a
  remembered click.
* The destination decides (2026-11-10). A value that only misfits its field's other values (not one of the usual
  stand-ins) is asked only where the destination would refuse it: an Events element with a non-string base type, a
  pattern or a list of values (resolved in the schema), or an index field that isn't keyword or text. A string
  element, a Data Value or a keyword field takes it as written. Among numbers a misfit holding a digit is data (a
  version, a post code). The usual stand-ins are asked anywhere.
* One found only later goes in the mapping's `nil_values`, or an XPath predicate for one field; the agent then reads
  the saved XSLT for that field before reprocessing (seen in testing: a mapping's guard that never reached the XSLT).

### Source documentation (built)

Vendor documentation the user gives (as Markdown or text) is kept by `record_source_notes` in two layers, promoted
beside the feed:

* the documents themselves, verbatim, as `<feed> - Reference - <title>`, read later a passage at a time;
* notes condensed from them, `<feed> - Source notes` (`SourceNotes`): a field dictionary. record_source_notes keeps
  fields and documents only; the event types the documentation describes are proposed through
  `catalogue_event_types` (`basis: documentation`), checked against the records and confirmed by the user, and the
  catalogue is kept in the same notes doc (its JSON block and "Event types" table:
  [Event type catalogue](#event-type-catalogue-built-2026-11-19)).

`draft_translation_mapping` drafts from the notes and the catalogue; `build_translation_xslt` checks the mapping
against the catalogue. Where the sample and the documentation disagree, the sample decides the format and the
documentation the meaning.

### Aggregated feeds: source types and source type groups (built 2026-11-13; pipeline per group, built 2026-11-13)

Built as designed below, then revised: each source type group has a pipeline of its own and there is no dispatcher
([A pipeline per source type group](#a-pipeline-per-source-type-group-decided-2026-11-13)). Where the text below and
the revision differ, the revision holds.

A design for feeds that aggregate several discrete sources: a JSON wrapper with fixed metadata (host, source type,
time...) around a `message` whose format depends on the source type (seen: PEGA logs, whose messages are plain text
for most source types and SOAP envelopes, namespaces and all, for others). Before it, such a feed was one build and
one translation: the draft unpacks a held format only where 80% of a field's values are in it, the survey never
looks inside `message`, and the agent's context holds every source type at once. The user may also want only some of
the source types translated now, and the rest later.

The same holds without a wrapper, where a field of the record itself says which source it came from and so which
fields it has (seen: Azure's unified audit log, whose `Workload`, ExchangeOnline, SharePoint, AzureActiveDirectory...,
decides the fields under `event.*`). The user may want one workload, or a few, handled by a pipeline, the rest left
for later or for another pipeline: their choice limits what the build surveys and translates.

Terms:

* **Source type**: the records a value of one field marks as from one source, matched exactly (Azure's `Workload` =
  `ExchangeOnline`, PEGA's source type) or by a pattern on the value (`LogFilePath` under `/var/log/mail/`: every log
  file of one directory one source). The field is the wrapper's or the record's own, at any depth (`event.Workload`),
  or a name inside the structured data a string field holds (`event>logger_name`, [Source types read inside held
  values](#source-types-read-inside-held-values-decided-2026-11-17-built-2026-11-18)), and is the **source type
  field**: one field or one reading (a second discriminator, Azure's `RecordType`, tells event types apart within a
  source type, as Azure's `Operation` does within a workload), or a **combination** of readings where only two fields
  together say the source ([Source types told by a combination of
  readings](#source-types-told-by-a-combination-of-readings-decided-2026-11-17-built-2026-11-18)): a pair inferred
  only where the records' shapes justify it, three or more only as the user names them, and rows matching a tuple,
  each part by `=`, `~`, `∈` or `*` (any value).
* **Scope**: the source types a build covers. A build's survey, samples, catalogue and translation see only the
  records in its scope; the rest are counted, by source type, for the registry, and nothing more.
* **Source type group**: the source types one translation handles, e.g. a mail group for several mail source types. A
  source type group is one mapping and one XSLT doc; its rules tell its source types' event types apart (the group's
  module passes other source types over).
* **Registry**: the feed's list of its source types and what became of each.

#### The source type registry

A Documentation doc, `<feed> - Source types`, made in the build and promoted beside the feed with the pipeline, so a
later build finds it (decided, 2026-11-12). It has a human-readable part: a short account of the feed (what the
source type field is, how many source types, which are translated, which parked and why) and a table, a row a source
type; and, as the survey record does, a machine block (`<!-- stroom-mcp source types {...} -->`) the tools read and
write, never shown as the text. One row per source type:

| Column | |
| --- | --- |
| Source type | its name, and how its records are matched: a value exactly, or a pattern on the source type field (an anchored regular expression, e.g. `^/var/log/mail/`) |
| Records | its share of the surveyed records, and how many |
| Message | the formats its messages were seen in (XML with its root element, JSON, syslog, key=value, text), and how many of them failed to parse |
| Source type group | the source type group that translates it, with its XSLT doc, or none |
| Status | `translated`, `parked` (for a later build), `dropped` (the user chose never to translate it), or `new` (seen after the registry was made) |
| Examples | survey locations (stream, part, record) to step |
| System | the EventSource/System/Name its group writes: the feed's default unless set for this source type |
| Decided | who chose the status, and when; a reason for parked and dropped |

How it is filled and kept:

* The "source types" step ([How it starts](#how-it-starts)) surveys the feed by source type, and the user confirms
  the source type field in a form (chosen by values, as `KindFields` chooses, put to them when unsure).
* The user chooses, in a form, the source type groups to build now; every other source type is `parked`, with their
  reason. `dropped` only on their word.
* `review_coverage` and the processing checks add any source type the dispatcher meets that the registry lacks as
  `new`, so new sources in an aggregated feed surface rather than vanishing into a catch-all.
* A build started on a feed that has a registry (`start_onboarding` on an existing feed) shows its parked and new
  source types, and the plan offers a scoped build for those the user picks.

#### Matching records to source types

* **Exact values** where the field holds a few, as most discriminators do; **patterns** where its values are many and
  their structure says the source (file paths, logger names, URLs): the agent proposes them from the values (a common
  directory, a prefix, a dotted package), each with the values it covers and how many records, and the user confirms
  them in the source type step, as they confirm the field.
* **Order**: the registry's rows are tried in order and the first match wins, so a narrower pattern goes before a
  wider one (`^/var/log/mail/audit/` before `^/var/log/mail/`); the registry shows the order, and the tools refuse a row
  no record could reach (one an earlier row always matches first).
* **Patterns stay small and anchored**: matched once on one field's value per record (`matches()` in the dispatcher,
  the same in the tools), never on the message, so a long value costs one scan, not backtracking (seen on 2026-11-06: a
  key=value regex over long lines overflowed the stack). A value no row matches is a `new` source type: counted, logged
  once a stream, and added to the registry for the user to place.
* **Survey and profiles** count by the registry's rows, so a pattern's source type is profiled as one, whatever the
  number of values it covers.

#### Source types read inside held values (decided 2026-11-17, built 2026-11-18)

Seen in external testing (2026-11-17): the source type sat inside a held string field, `event` holding escaped JSON
with `logger_name` (`{"system":"Teams","event":"{\"logger_name\":\"com.x.Auth\",...}"}`), and the tools offered only
the records' own fields. The held field's format varied record by record: plain text in some, key=value in others,
JSON in others, XML in others. Decided by the user:

1. **Structured data only.** A source type is read from JSON, XML, key=value pairs and parsed syslog header fields,
   held in escaped string fields too (JSON, XML or key=value inside a string; JSON encoded twice). Plain text is
   never read for a source type (its words would be false source types); it is left to rules within one source
   type. Free-text fields are never source type parts.
2. **A reading** is a path to a value that may step into held strings: `event>payload.logger_name` (`>` steps into a
   held string's parsed content, `.` into an object or element), held values inside held values at most three deep.
   Deep object paths are read by path; the survey's flattened names go down to the leaves (32 levels at most; an
   object deeper is left out, never taken as held text).
3. **The held value's format is told per record**, with a reading per format (a JSON key, an XML element or
   attribute path or the root element's name, a key=value key). The same name in several formats is one reading
   (`logger_name` in JSON and `logger_name=` in key=value); where formats name it differently, the agent proposes the
   per-format readings and the user confirms them, as they confirm a source type field.
4. **"(no value)"** is offered as a source type: the records where the reading finds nothing (a held value of plain
   text, the field missing). Never inferred as a real source type.
5. **Format-only rows** (a source type by the held value's format alone, "the XML ones") are a last resort, the
   user's decision only; the agent first does all it can to find a name inside the held value that says the source.
6. **Fields that name what happened** (event type, action, operation) are never parts. Event types within a source
   are catalogue_event_types' and the rules' job; a split is only where record shapes differ.
7. **Parity**: the generated XSLT and the tools read a source type the same way, tested by running the generated
   selection over the records the tools classified.
8. Combinations of fields are a later phase (built 2026-11-18: [Source types told by a combination of
   readings](#source-types-told-by-a-combination-of-readings-decided-2026-11-17-built-2026-11-18)), the reading and
   row model made so a row can later hold a tuple of
   readings.

How it is built:

* **The reading** (`SourceTypeReading`) is kept as text where the field always was (the registry's `field`, the
  survey state's, a scope's, a group's module and `seen_source_types`), so a registry naming a field still reads: a
  field alone is a reading of that field. `event>logger_name | event>xml:@logger` tries readings in turn, the first
  with a value giving it; a step may name one format (`xml:`, `json:`, `kv:`, `syslog:`), `@name` is an XML
  attribute, `#root` the root element's name, `#format` the held format itself (decision 5: accepted only as the
  user gives it, never offered). A reading's syntax is checked where it is given (`survey_feed source_type_field=`)
  and where a group is generated.
* **Telling the format** (`HeldText`), the first that applies: JSON (an object, or a JSON string whose text is
  one), XML (a well-formed document), a syslog header (RFC 5424, or RFC 3164 with its optional program: `host`,
  `app`, `message`), pairs (two or more keys written `key=`, `key = ` or `key: ` after the start, white space,
  `, ; | &`, a quote or a bracket), else text. A JSON or XML text that doesn't parse is read on down the list. A
  key's value (2026-12-02, lane 2b) is read by `Pairs`' regexes where the key is first written: quoted, bracketed
  after a colon, spaced (`k = v`), after a colon, or `k=` to white space or a separator (a key inside an earlier
  quoted value after white space is found first: a known limit, the same in processing); a key is one word or one to
  four (`Remote ip`). Every regular expression is one Java and XPath read alike (no `\d`, lookaround or `??`, which
  Saxon's engine doesn't match as Java's does; `Pairs`' regexes run in both by `TestPairScanner`).
* **Candidates** (`HeldCandidates`): the names inside each record's held values (`HeldText.expand`: JSON keys,
  dotted; XML elements below the root, attributes, `#root`; the keys `PairScanner` reads whose value the reading reads
  alike; syslog fields; three held values deep),
  format-free so the same name in several formats is one, each judged as a record's own field is, over the records
  whose held field is in a format the name is seen in (90% of them must hold it, and a quarter of all records), the
  records' shapes taken with the held field's format and names. The best name of a held field, joined by a name for
  each format it misses (the most like it: values in common, structured alike), qualified by that format, is offered
  first as one reading, a part joining only where its values are like the best's (a value in common, or both
  structured names). A record's own field is offered before a held reading unless the held one separates clearly
  better (by 0.1): seen in an e2e walk, a collector's `LogFilePath` put after `message>app | message>kv:mailbox`.
  The form says each held candidate's formats and its records with no value.
* **The `(no value)` row** (`match: none`) matches only records with no value; `record_source_types` adds it last
  wherever the survey read such records. It may be in a scope and in a group like any source type.
* **The group's selection** (`SourceTypeReadingXslt`) reads the reading with functions of the group's own, by the
  tools' rules: `json-to-xml` (twice for a JSON string), `parse-xml` in a `try`, the syslog and pair expressions,
  then steps by key, by local name (the first in document order), by `key=`, by syslog field; the `(no value)` row
  is `$value = ''`. `TestSourceTypeReadingParity` runs the generated group over records the tools classified (held
  JSON once and twice encoded, XML with namespaces and attributes, key=value, syslog, two and three deep, plain text,
  missing, malformed, nil and padded values) and checks each lands in the same source type with the same value.
* A field named for kinds of event (event type or name or id, action, activity, operation, kind, message id,
  subtype) is never a candidate, held or not (`SourceTypeFields.mayName`); `logger_name`, `type` and `category` may
  name sources and stay judged by shapes.

#### Source types told by a combination of readings (decided 2026-11-17, built 2026-11-18)

Seen in external testing (2026-11-17): a feed's wrapper `system` said the product (Teams, Skype for Business) and,
inside the escaped JSON its `event` held, `logger_name` said the log (System, Application): only the two together
made a source unique, each pair's records with fields of their own. Decided by the user:

1. **A source type may be told by a combination of fields**, each a reading at its own depth (the outer
   `system`, the inner held `event>logger_name`).
2. **Rows match tuples**, each part by `=` (exactly), `~` (an anchored pattern, as one reading's rows), `∈` (an item
   of a list) or `*` (any value).
3. **Pairs are inferred only when shape-justified**: no single reading separates the record shapes well enough, and
   the second part's values change record shape within the first's values; where the second part's values within a
   first part's value all have the same shapes, they collapse to `*`.
4. **Three or more parts only when the user names them**, never inferred.
5. **Guardrail**: no encroaching on rule creation. Kind-like fields are never parts, free-text fields never, plain
   text never read (structured data only, as for one reading). A split exists only where record shapes differ;
   event types within a source are catalogue_event_types' and the translation rules' job.
6. **"(no value)"** stays offered, never inferred; a record where any part not `*` has no value falls to it, unless
   a row with `*` for that part matches it.
7. **The XSLT and the tools read and match alike**: the parity test covers tuples.
8. **Backward compatible**: a registry or survey state with one field reads as before, and a group of one reading
   generates exactly the XSLT it did (byte for byte).

How it is built:

* **The combination** (`SourceTypeReading`, `isCombination`) is its parts' readings joined by ` + ` (a `+` standing
  alone between white space), kept as one text where a field always was (the registry's `field`, the survey
  state's, a scope's, a group's module, `seen_source_types`): `system + event>logger_name | event>xml:@logger`. At
  most four parts; a part may not be a part's meta attribute, nor the same reading twice. One text rather than a new
  `fields` list (phase 1's note): every place that carries the field carries a combination unchanged, and no reader
  has two keys to keep in step.
* **Its value is a key**: the parts' values (each read and normalised as one reading's) joined by ` ‖ `
  (`Teams ‖ System`), a part with no value empty (`Teams ‖ `), and no value at all where no part has one. Everything
  keyed by a value (the survey's counts, profiles, scope, coverage, `seen_source_types`, `find=`) is keyed by the key,
  unchanged. A key is split on `‖`, each part stripped, by the tools and the XSLT alike (`tokenize()`).
* **A combination's row** (`match: tuple`, `SourceTypeRows.TUPLE`) keeps its parts in `value`, `= Teams + *`;
  written by the user `Teams = Teams + *` (a bare part is `= part`), `Skype ~ ^Sk + = System`, `Mail = in Mail + *`.
  A part with no value matches only `*`. Refused, saying why: parts not the combination's count, an operator none of
  these (`!= x`), an empty part, `*` in every part (it would take every record and leave no later row reachable), a
  pattern or item refused as one reading's would be, a one-value row on a combination or a tuple row on one reading,
  and a row an earlier row covers part by part (`= Teams + = Application` after `= Teams + *`) or, unless it has a
  `*` part (a catch-all for keys still to come), one every key seen of which an earlier row takes. A `tuple` row's
  `separator` applies to all its item parts. The `(no value)` row takes no value and any key with a part of none.
* **Inference** (`SourceTypeCombinations.pair`), over the head's records, each record's shape its own shape with
  every held value's format and names: the readings that may be parts are the records' own fields and the names
  inside held values that could be source type fields (mostly present, a few short names, not kind-named, free text,
  an address or a time: `SourceTypeFields.mayName`), the twelve holding most records. A value of a reading is split
  by another into **families**: the other's values whose records (at least three, of at least two shapes: one shape
  is a kind, never a family) mostly (80%) have shapes no other value's records have within it, at least two
  families, or one and a rest. No pair while some single candidate offered is split by no reading. A pair is two
  readings each splitting a value of the other (where the second's values each sit within one of the first's, the
  second alone tells the sources), its key separating the shapes past the threshold; the best by separation, its
  better-separating part first (a record's own field before a held one on a tie). Offered first, with its evidence
  (`within system = Teams, event>logger_name System and Application have shapes of their own`, the same the other
  way, `so neither alone tells the sources: together they do`) and its rows proposed.
* **Rows proposed** (`SourceTypeCombinations.propose`): each of the first part's values, commonest first; within it,
  a row each for the next part's values that are families, then `*` for the rest (never for records of no value
  alone); `*` alone where the next part's values make no families; and so on for each part. Named by the values
  (`Teams System`, `Teams`). Kept in the survey state (`rows_proposed`) when the user takes the pair (or names a
  combination: proposed from the head the same way), and record_source_types starts from them, adding a row matching
  each part exactly for a key seen they miss, and the `(no value)` row last where any key has a part of none. With
  none kept, a row a key.
* **Survey and forms**: the pair's form line says its pairs of values, the evidence and the source types proposed
  (plain text, short); without forms the candidate gives `combination` (its parts), `evidence` and
  `rows_proposed`. `source_type_field=a + b` takes the user's combination, each part spelt as the records spell it
  and refused where a part reads no value from any record read.
* **The registry**: the account says the combination and how its rows match; the table's match column shows the
  parts (`= Teams + = System`); the machine block keeps `field` and `tuple` rows. review_coverage adds a new key as a
  `new` row matching each part exactly (never a key with a part of no value) and gives `new_source_type_parts`, each
  new key by its parts' readings.
* **The group's selection** (`SourceTypeTupleXslt`): a value function a part (`<mode>_source_type_value_1`,
  `_2`... in the mapping's naming style: a field or a held reading, read as `SourceTypeReadingXslt` reads one, its helper functions once), the key
  function (`<mode>_source_type_value`, `string-join` by ` ‖ `, '' where every part is ''), and in the source type
  function `$parts`, the key split as the tools split it, each row's test part by part (`count($parts) eq 2 and
  $parts[1] = 'Teams' and ...`; a pattern or item part only on a part with a value; `*` no test). A whole
  translation's unseen check takes a key with a part of no value as seen. `TestSourceTypeTupleParity` runs the
  generated group over records of both parts in JSON, key=value and XML, plain text, missing, padded, nil and twice
  encoded, with every operator, and checks each record's key and source type are the tools'.
  `TestSingleReadingXsltUnchanged` compares a single reading's group and whole-translation XSLT with the XSLT
  generated before (test resources), byte for byte.

Known limits: a value holding `‖` splits as two parts (and a one-reading value holding `‖` with an empty side is
taken by the `(no value)` row); a part value holding ` + ` is matched by an anchored pattern of it (rows split parts
on ` + `); a row's list separator is one for all its item parts.

#### Profiling the source types

To choose a scope, the user needs to know what each source type is: which hold the application's security audit,
which are noisy database or health traffic. The "source types" step profiles every source type the survey counts,
and the agent puts the profiles to the user before the scope form. A profile, kept in the registry row:

* **Size**: records and bytes (a share of the feed each: a source type of few, huge records differs from one of
  many small ones), per day over the streams read, and the streams it is in (all, or a few: a source that comes and
  goes).
* **Shape**: its message formats; its fields with fill rates (the wrapper's aside, as every record has them); how many
  shapes it has, and how much of it its commonest shapes cover (one template for 99% of records is repetitive, a few
  dozen varied ones isn't).
* **Composition**: its kinds of event, by the kind-field rule within it (`KindFields`), the top ones with their
  counts; its levels or severities, where a field holds them.
* **Signals**, each said with what it rests on, never as a verdict:
  * of an audit trail: an actor (a field with a user home, `FieldHomes`), a client address, an outcome (success,
    failure, denied), an object acted on, kinds whose values name access, change or authentication (logon, delete,
    grant, permission, password, policy...);
  * of operational traffic: no actor; a few templates covering nearly all records; levels mostly debug or trace;
    SQL, queries, timings, heartbeats or health checks in the messages; a large share of the feed's bytes.

  Generic signals only, from field roles and words any product uses, as the draft's logic is; what the agent knows of
  the product (Azure's workloads, PEGA's log categories) is added as its knowledge, marked so (`agent_knowledge`, as
  source notes mark it), with a confidence.
* **Examples**: two or three records each, from the survey's locations, steppable.

How it is shown: a table in the chat, a row a source type (size, top kinds, signals in a few words, the agent's
suggested category: security audit, operational, network, diagnostic noise, with its confidence), sorted by the agent's
suggested category then size; a source type's detail on request. The scope form then lists the source types by name and
share alone, referring to the table, as forms do (plain text, no Markdown). The agent suggests; the user chooses.

A source type the survey's records rarely show is profiled from those few, saying so ("from only N records"); a
row the survey didn't meet (one the user named, or carried over from an earlier registry) says "not seen in the N
records read". The survey's budget may never meet a rare source type at all: an assessment's registry can be
incomplete, and the dispatcher's warnings of new source types are how it fills in later.

What it costs: the source type field is read in every record the survey reads (cheap: a field of the parsed JSON),
the profile's counts and samples kept per source type within the survey's own budget. Shares are estimates from the
records read, said as such ("about"), scaled to the streams' sizes as the survey's depth estimates are now. A source
type seen only in the survey's windows is still profiled, from fewer records, and says so.

Where a discovery index exists for the feed (Stroom AI's discovery pipelines index raw JSON as it is), the profile
can also come from it: counts by source type over time and by kind, as a dashboard the agent builds with the existing
dashboard tools, for a feed too big to survey well. Optional; the survey's profile is the default.

#### Scope

The user chooses a build's scope in a form once the source type field is confirmed, from the source types the survey
counted (each with its share of records and its message formats): all of them, a source type group's, or any subset.
What it changes:

* **Survey** (`survey_feed`): records outside the scope are counted by source type and not otherwise read, so they
  never shape the survey: its shapes, kinds, saturation, depth and the gate are over the scope's records alone. A
  scope of rare source types in a big feed is read deeper than a whole-feed survey would read it (seen: the user
  asked to survey ten streams of a growing feed and was held to more; a scope makes "enough" mean enough of what they
  asked for). The scope is kept in the survey state, as the kind fields are, and every part read is signed by it; a
  changed scope starts the survey's coverage again for the source types it adds.
* **Samples, the catalogue and the draft**: read through the scope (records outside it left out as they are read,
  located as the survey locates them), so the event types catalogued and the rules drafted are the scope's.
* **The translation**: a scope's source type group handles its source types; records outside it are passed over by
  the dispatcher and counted, never sent to a catch-all rule of the group's.
* **Coverage and processing checks** (`review_coverage`): judged against the scope, saying what share of the feed the
  scope is.

#### The pipeline

Options considered:

1. **Dynamic XSLT naming** (`xsltNamePattern`). Stroom resolves the pattern once per stream, from `${feed}` and
   `${pipeline}` only (`PipelineDocFinder`), so it can't choose an XSLT for each record of a stream that mixes source
   types. Useful only where source types already arrive in feeds of their own. Rejected for mixed streams.
2. **A pipeline per source type group**, each a child of a base pipeline (Stroom's pipeline inheritance) overriding its
   translation XSLT, each translating its own source types and dropping the rest. Every pipeline reads every stream: N
   source type groups read the feed N times, write N Events streams for each raw stream, and each logs or hides the 90%
   of records it skips. Kept for source type groups that need what a pipeline gives on its own: another destination,
   another owner, reprocessing on their own.
3. **Chained filters**, one XSLT filter per source type group, each translating its records and passing the others
   through. One pass over every stream per source type group, a document half Events and half records until the last
   filter, the schema checked only at the end, and a source type group added by changing the pipeline's structure.
4. **Unwrap, then dispatch**: an unwrap XSLT filter normalising each record (the wrapper's fields as attributes, the
   message parsed into elements), then the dispatcher. Groups read one clean format, a wrapper change touches
   unwrap alone, and stepping shows the normalised records; but every record is passed over twice, unwrap must know
   the scope to parse only in-scope messages (so changes as the scope grows), and the generator, draft, checks and
   docs would all need a new intermediate input. Rejected (2026-11-12).
5. **Dispatch, one filter (decided, 2026-11-12)**: one XSLT filter, the dispatcher, importing each source type
   group's XSLT; each group parses its own messages.

```text
Parser (JSON) -> dispatch XSLT -> Schema filter -> Writer
                 (generated; xsl:import of each source type group's XSLT doc)
```

* **The dispatcher** (generated from the registry, small) only routes: it reads the source type field and hands the
  record to its source type group's mode, or passes it over and counts it. It owns every stylesheet-level declaration
  (`xsl:output`, `xsl:strip-space`, global parameters, keys).
* **The feed's common module** (`<feed> - Common`, generated, one per feed) holds named templates for the parts of an
  Event every group writes one way: the wrapper's or the record's common fields (EventTime, EventSource's device and
  system) and the site's shared calls (below). Every group imports it. An Event can't be split between two writers:
  a group writes inside EventSource (its user, client) and may know a better time than the wrapper's (a collector's
  receive time against an access log's own), so each group writes its whole Event, calling the common module's
  templates for the shared parts and overriding the time where its records have their own. A change to the wrapper's
  fields touches the common module alone.

  ```xml
  <xsl:import href="uuid='...', name='PEGA-Mail'"/>
  <xsl:import href="uuid='...', name='PEGA-Integration'"/>
  ...
  <xsl:template match="record">
    <xsl:choose>
      <xsl:when test="sourcetype = ('MailIn', 'MailOut', 'MailQueue')">
        <xsl:apply-templates select="." mode="pega-mail"/>
      </xsl:when>
      <xsl:when test="sourcetype = 'IntegrationServices'">...</xsl:when>
      <xsl:otherwise><!-- out of scope: not written, counted --></xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  ```

* **A source type group** is an XSLT doc of templates in a mode of its own, generated from its own mapping (kept
  with the XSLT, as now), reading the records as translations read them now, writing its whole Event (the common
  module's templates called for the shared parts, in schema order: `Meta`, `Classification` and `SharingData` come
  before EventTime and EventSource). It holds only templates in its mode and its imports: no stylesheet-level
  declarations, no template matching the document or the record outside its mode, its own named templates prefixed
  with its mode's name. It parses its own messages with the
  held-format reading the draft already makes (`xml_fields`, `json_fields`, `extract`; XML parsed in a `try`), which
  needs no 80% threshold as its messages are all its own format; text before the XML (`Request: `) is its to read.
  A message that fails to parse is counted per group in the processing checks (a truncated SOAP body would otherwise
  read as empty values, unsaid). Imported by UUID: Stroom refuses an import whose name matches two XSLTs
  (`CustomURIResolver`), and a rename doesn't break a UUID. Saving a group's XSLT recompiles every pooled XSLT that
  imports (gh-5968), so processing and stepping follow it.
* **Records outside the scope** (parked, dropped or new source types): not written, counted (decided, 2026-11-12):
  the dispatcher reads the source type field and nothing else of them, and the processing checks say how many of each
  source type were passed over in each stream. A source type the registry lacks is also logged once a stream (WARN,
  naming it). Processing can't write the registry (only a build can): `review_coverage`, or the next build on the
  feed, reads those warnings and adds the rows as `new`; until then they are warnings in the processing checks.

**Imports, shared and generated.** At run time the dispatcher, the groups, the common module and the site's libraries
are one compiled stylesheet:

```text
dispatcher ── xsl:import ──> group A ── xsl:import ──> <feed> - Common ── xsl:import ──> site library (e.g. Event/Meta)
           │                         └─ xsl:import ──> <feed> - Helpers
           └─ xsl:import ──> group B ── xsl:import ──> <feed> - Common, <feed> - Helpers
```

* **The site's shared calls** (`SiblingSharedCalls`: the named templates of shared XSLTs the environment's event
  pipelines call, and where; seen: the stream's GUID written into `Event/Meta` by a standard import) are found once
  per feed by the first scoped build, recorded beside the registry with the feed's other shared decisions, and made
  in one place, the common module, so every group writes the site's parts one way and groups built months apart
  agree. A shared call only one group needs is imported and called by that group.
* **Generated helpers** (`mcp:parse-xml`, `mcp:time-ms`, `mcp:json-to-xml` and the generator's global variables) live
  in one module per feed, `<feed> - Helpers`, generated with the dispatcher and imported by each group; never inline in
  a group, where several groups' copies would meet in one stylesheet and the highest import precedence would win
  silently (groups generated by different generator versions running another group's helper).
* **The same module imported more than once** (every group importing the common module and the helpers) is allowed in
  XSLT: the copies take different import precedence, and identical copies change nothing.
* **Checks** (`check_xslt`, the generator's own): a group module holds nothing stylesheet-level and nothing outside its
  mode; imports don't cycle (a hand-edited group importing the dispatcher is refused, saying why), and their depth is
  capped.
* **Patterns in Saxon and in the tools**: the dispatcher matches a pattern with XPath's `matches()` (Saxon), the tools
  with Java's regular expressions, whose dialects differ (no lookarounds in Saxon, for one); a pattern is checked
  against what both accept when the user confirms it, so the survey's counts and processing agree.
* **A changed site library** changes every group at once, outside any build: documentation lists the libraries each
  group imports, with the versions checked against, and `review_coverage` steps the groups again when an imported
  library has changed since.

**Reference data**: a group whose mapping looks values up (`stroom:lookup`) needs a reference loader on the XSLT
filter element, which is pipeline configuration, not a document. The registry records each group's reference
pipelines, and the dispatcher filter's list is their union, set at promotion: the one part of adding a group that
changes the pipeline, and said so to the user.

**Checking a group before it is saved**: `build_translation_xslt` and the stepping tools step an unsaved draft in
place of an element's own code, but the dispatcher imports each group by UUID, and an import resolves to the saved
document. So the tools step a temporary dispatcher with the draft group inlined in place of its import (the draft's
own imports hoisted to the top, as XSLT requires imports first).

**Working copies** (superseded, 2026-11-17): a later build changing a promoted group, the common module or the
helpers worked on copies with UUIDs of their own, written back over the originals at promotion. Now each is a new
version: see the shared modules' versions below.

The same shape with or without a wrapper: without one (Azure's audit log), the dispatcher chooses by the record's own
field (`Workload`) and each group reads the fields its source types have (`event.*` for one workload, others for
another).

Which pipeline handles a group is always the user's choice, asked in a form whenever a scoped build makes a group
(decided, 2026-11-12): the feed's existing pipeline, a pipeline of its own (optionally writing to an output feed of its
own: "a pipeline for ExchangeOnline and SharePoint"), or a new version of the existing pipeline (`copy_pipeline`,
below). The form says each one's cost; the existing pipeline is the default where there is one, and the first build
of a feed, with no pipeline yet, asks only whether the group shares the feed's pipeline or has its own. A group in a
pipeline of its own:

* **Its pipeline** has the same one-filter shape, its dispatcher handling only its group. Its Events go to its own
  feed through the stream appender's `feed` property (Stroom writes to the input stream's feed when it isn't set);
  the build makes that feed as it makes feeds now, in a form.
* **The cost**, said when the user asks: Stroom's processor filters choose streams, not records, so the pipeline reads
  every stream of the raw feed and passes over the records outside its group.
* **The feed's main pipeline** passes over that group's source types like any record outside its scope, counted as
  handled by that pipeline, not as parked or new.
* **The registry** records, for each source type, the pipeline and the output feed that handle it; every dispatcher
  is generated from it, so no two pipelines claim a source type.
* Records outside a pipeline's scope are passed over without a warning a record (counted once a stream), so other
  pipelines' records aren't reported as errors.

Why this shape: one pass over each record whatever the number of groups, out-of-scope records costing a field read;
a group added or changed is a document change (its XSLT, the dispatcher regenerated, the registry row), not a change
to the pipeline unless it brings a reference loader the pipeline lacks; nothing new for the generator to read, its
groups' input being records as translations read them now.

What it needs that isn't built:

* the generator writing a source type group (templates in a mode writing its whole Event, no stylesheet-level
  declarations), the feed's common module (the shared Event parts, the site's shared calls), the helpers module, and
  the dispatcher (its imports, its choose, the count of records passed over);
* the tools' checks of a group module, the temporary dispatcher for stepping an unsaved group, imports resolved to
  working copies in a build, and the reference loaders' union at promotion;
* kept mappings, drift checks and documentation per group XSLT, and the pipeline's documentation listing its groups
  with a link to the registry;
* index plans merged from the groups' plans into one index per output feed (decided, 2026-11-12): the groups writing
  to the same Events feed share its index, its conventions and backend chosen once; a group with an output feed of
  its own has its own index.
* the stream appender's `feed` property set by the pipeline tools, for a group's own output feed.

#### Scoped builds

A feed with a registry is onboarded by **scoped builds**, each covering one or more of its source types: a source type
group, or several. There is no build above them: the registry holds the feed's state, and what used to need a
coordinating build is either recorded beside it or derived from it.

* **One build at a time per feed.** A build is refused for a feed that has another open (made and not promoted or
  abandoned), naming it: finish or abandon it first. So the registry, the dispatcher and the feed's documents are
  only ever changed by one build, and promotion needs no merging.
* **The feed's shared decisions**: the Environment, a default System Name (each source type's own in its registry
  row: Azure's ExchangeOnline, SharePoint and AzureActiveDirectory are different systems), field conventions, the
  site's shared calls, the indexing backend and each output feed's index, recorded beside the registry (in its
  machine block). The first scoped build makes them with the user;
  later builds inherit them, and the tools refuse a change the user hasn't asked for, saying where they are kept.
* **Bootstrap**: the first scoped build makes what the feed needs whatever its scope: the pipeline, the dispatcher
  and the index (and a group's own pipeline, output feed and index, when the user asks for them). Nothing is assumed
  made until promoted: a build abandoned before promotion leaves the next to make them.
* **Its own work**: its sample is the scope's records, read from the feed's streams where the survey located them
  (the tools read through the scope, so the agent never re-uploads text); then the usual steps (catalogue, draft,
  build the group's XSLT, document). One format a source type, so held formats need no 80% threshold, and its event
  types are those of its source types alone.
* **Promotion**: its group's XSLT; the dispatcher, generated from the registry as it will be (an import for every
  `translated` group, the rest passed over and counted); the registry rows it changed; the index's new fields; the
  feed's documentation, assembled from the registry and the source type groups' docs. On a promoted feed, through
  working copies, as promotion changes promoted documents now.
* **The index across builds**: each build adds its group's fields to its output feed's index. A field another
  source type group already has with another type can't be changed in an Elasticsearch index: the build says so before
  promotion and the user chooses (a field of another name, or a new index version). A field of the same name and
  type meaning something else in another group isn't caught by its type: the build compares the two fields'
  descriptions and asks the user where they differ.
* **Agents**: a scoped build is a build like any other, its context its own (the main gain over one long
  onboarding of every source type), its record and the registry what it starts from. Builds are one after another,
  in Ask Stroom AI and in other clients alike.

#### How it starts

One mechanism, entered three ways:

1. **Within onboarding, on evidence.** When the survey's first batch finds a candidate source type field (several
   values whose records differ in their fields or message formats, as Azure's `Workload` or PEGA's source type do),
   or the user says the feed aggregates sources, the plan adds a "source types" step: the source type field
   confirmed, the source types profiled, the registry written, the scope chosen. The rest of the survey runs within
   the scope, so profiling costs no second survey. For JSON it comes after the survey's first batch; where the field
   is only readable through the text converter (syslog, key=value), after the converter, as cataloguing does. A
   feed of one source never sees it.
2. **On its own, as an assessment**: a build whose plan ends at the registry (`start_onboarding` with an assessment
   goal), offering to onboard a scope once written. For a user who wants to know
   what a feed holds before committing to it, or what an onboarded feed carries now. The same survey, profiling and
   registry; only the plan's end differs. A user asking to survey a feed with no build open is offered this: a
   survey without a build only reads (as `survey_feed` does now), so nothing, its registry included, would be kept;
   declined, the survey is shown in the chat as now.
3. **From the registry**: onboarding a feed that has one starts at the scope choice, its parked and new source types
   offered, each with its profile.

#### Keeping what a survey found

Surveying a feed prompts the user to promote the survey doc (`<feed> - Survey`) beside the feed, with the registry
where there is one (decided 2026-11-12): a form once the survey is covered or the user stops it, and again at the
build's promotion if they deferred it. So what was learnt of a feed outlives the build that learnt it, whether or not
anything is onboarded: an assessment's survey and registry are promoted on their own; a later build on the feed
carries on from them (as a survey carries on from its doc now, its streams read skipped) rather than surveying
afresh. Beside the feed, the survey's example records (the feed's own data) are as readable as the feed's folder
lets them be, which the form says; the user may keep them in the build instead. A promoted survey is updated by later
surveys of the feed through a working copy, like any promoted document.

#### Decided (2026-11-12)

* Records outside a pipeline's scope (parked, dropped, new): not written, counted.
* The registry: a doc beside the feed, with a human-readable part and the tools' machine block.
* One XSLT filter, the dispatcher importing each source type group's XSLT; each group parses its own messages, so only
  in-scope messages are parsed. No unwrap step. (Superseded 2026-11-13: a pipeline per group, no dispatcher.)
* One index per output feed: groups writing to the same Events feed share its index.
* Which pipeline handles a group is always asked in a form: the existing pipeline (the default), a pipeline of its own
  (optionally with its own output feed), or a new version of the existing pipeline. (Superseded 2026-11-13: every
  group has its own pipeline; the form asks where its Events go, and for a promoted pipeline whether to change it or
  make a new version.)
* The source type field is one field, at any depth; a source type matches a value exactly or by a pattern on it,
  rows tried in order. (Extended 2026-11-17: or a reading into a held value; 2026-11-18: or a combination of
  readings, rows matching each part.)
* Profiles show the agent's suggested category for each source type by default, beside the signals it rests on.
* A "component" is called a source type group.
* No concurrent builds: one open build per feed.
* Surveying a feed prompts the user to promote the survey doc beside it. (Superseded 2026-11-13: the survey doc stays
  in its build; nobody is asked.)

Built in phase 1 (where the design was silent):

* The source types step is its own tool, `record_source_types`, in two rounds as `promote_build` is: the table shown
  (`needs_review`), then the scope form (a yes per source type, and why the others wait). The plan step
  `source_types` sits between the converter and the catalogue, needed only once a source type field is confirmed or
  a registry exists; an assessment (`start_onboarding kind=assessment feed=`) plans only it, coverage and promotion.
* No status of its own for the scope: rows the build takes on stay `parked`, their reason saying which build takes
  them on; the scope is kept in the survey state and the registry's `scope`. `translated` waits for a group.
* The field is found on structured records only (separation of the records' shapes by its values, and kinds within
  each value); text read through the converter waits for a later phase. With a source type field confirmed, the
  survey's kind fields (a hint for its coverage) are chosen without it.
* The promotion prompt is for a survey of a feed outside the build; a new source's sample survey stays with its
  build. With no choice made, a registry goes beside the feed.

Built in phase 2 (where the design was silent):

* A record is in a scope when its source type field's value first matches one of the scope's rows; a record with no
  value, or one no row matches (a new source type), is outside every scope. The rows are snapshotted into the survey
  state's scope, so the survey alone matches records as the registry does.
* A scope applies to the build that chose it: a later build carrying on from a promoted survey reads unscoped until
  it chooses its own.
* The survey signs each stream it reads with the scope's source types; a wider scope reads streams again only for the
  types it adds (`coverage_restarted`), a narrower one never restarts coverage. Out-of-scope records are counted and
  profiled but make no shapes; budgets count the scope's records; locations stay the stream's real records.
* Samples are filtered record by record on the parsed field (JSON, key=value, delimited with a header); XML and text
  read only through the converter are kept whole, said in a note. `catalogue_event_types`, the draft and the sample
  check say how many records were in scope and which source types were left out.
* `review_coverage` judges within the scope (out-of-scope kinds `passed_over`, not `missed`) and adds unmatched values
  to the build's registry as `new`; it is no longer read-only (it changes only its build, so asks no approval).

Built in phase 3 (where the design was silent):

* A group is a translation mapping with an optional `module` block (kind, name, mode, source types, imports), and
  every generated module carries an `<mcp:module>` marker, so kept mappings, hand-edit checks, drift and docs work for
  groups unchanged. Every name a group declares (templates, functions, variables, once-per-stream log keys) is
  prefixed with its mode.
* The first group of a feed makes `<feed> - Common` from the mapping's EventTime, System, Generator and Device entries
  that read only the record's own fields or constants, plus its shared calls; the registry's Environment and default
  System Name replace the mapping's. A later group drops entries matching the common module and keeps the ones that
  differ as its own override (said in `group.notes`); a rule mapping anything under a common part writes the whole
  part itself. A group's System Name is its rows' if they all agree, else its mapping's. A group of several source
  types may name each its own (draft_translation_mapping `system_name` keyed by source type): System/Name is then read
  from the source type field (`field` and `map`), the names put on the group's registry rows when it is saved, and the
  group keeps its System part, never put in the common module (seen in chat 182: a map there left later groups with
  no System/Name). Only for source types told by exact values of a record's own field; others take one name.
* A group never changes the shared module (decided by the user 2026-11-23, chat 189): its own value for a shared part
  is written in its own XSLT in place of the module's part, for that group only (one element, never two). The
  registry promoted into the feed's own folder (`<feed folder>/<feed>`, where promotion files a source's documents
  beside other sources) is found there; a build's registry naming no module takes the modules the promoted registry
  names; and a later group whose feed's common module can't be found (another group translated already) is refused,
  never made anew from its mapping (seen in chat 189: the promoted registry wasn't found, the build's registry was
  made anew, and the Entra ID group's Generator went into a new `<feed> - Common`). A placeholder Generator in the
  module (below) is the one value a later build replaces, once the feed's own is given.
* A shared module edited by hand is never written over unasked (decided by the user 2026-11-24; before then a
  module was taken for "regenerated, never edited": a build's save wrote generated code over an edit, helpers whose
  code wasn't exactly current got a new generated version, and later groups were split from the kept mapping, not
  the code). `ModuleEdits` tells an edit made in Stroom since the tools saved the module, as the version history tells
  one (code the tools last saved is an older generator's, out of date). A common module's constants are read back from
  its code, each where the generator writes it, proven by generating the module from them (it must give the code
  exactly; no stepping is needed where the code is the same): values read so are an edit whatever the history says,
  as no generator changes a mapping's values. They are what the module runs, so a later group is split and
  documented from them, and a hand-replaced `TODO generator` is no placeholder (not asked again). Helpers of the
  generator's own version other than its code are an edit; an older version's only where the history says so.
  When a save would write an edited module (a shared call or the feed's Generator added, a helpers' new version
  imported, or helpers regenerated), it writes nothing yet and asks, in a form before the sample check: keep the
  edit (recommended; the common module generated from the values read, what the build adds beside it, its kept
  mapping then matching its code; helpers left as edited), discard it (the generated code), or stop. Helpers first:
  kept, the common module's import stays. An edit that can't be kept (more than values changed; older helpers
  whose new functions can't be added beside it) offers discard or stop, saying why. Over MCP without a form the
  save is refused saying the choices, answered by `hand_edit_choices` keyed by the module's name. All gates are
  decided before anything is written: the modules' when the group is planned, the group's own XSLT's hand edit
  before its imports are saved (on the XSLT the save goes to, or the promoted one its new version copies). Promotion's
  checks say a module a pipeline imports that was edited by hand, once, as a warning (`GeneratedDrift.moduleEdits`).
* The shared Generator is the feed's, naming no source type (decided by the user 2026-11-23, chat 188: "Microsoft 365
  audit (Exchange Online and Teams)" became the module's). A first group's Generator naming the registry's source
  types (`FeedGenerators`: a row's name, matched value or System Name, in any case or spacing, or a name's last word
  that isn't a word of the feed's name) stays the group's own; the module takes the feed's own Generator, asked once
  in a form (proposed with the source types' wording taken out: "Microsoft 365 audit") or given as
  `feed_generator`, and kept in the registry (`generator`) for the feed's later builds. With neither, the module says
  `TODO generator` (the draft's default) and the group's notes say to ask and pass `feed_generator`.
* `<feed> - Helpers` holds `mcp:json-to-xml`, `mcp:parse-xml` and `mcp:zone`; group-specific functions stay in the group.
  A group logs (WARN) each record whose held XML or JSON field doesn't parse, and still writes the event.
* The dispatcher reads the source type field once a record through `mcp:<mode>_source_type` (the registry's rows in
  order: `=` a value, `matches()` an anchored pattern), routes by group, and logs passed-over counts (INFO) per source
  type at the end of each **document** (Stroom hands an XSLT a stream in several documents, so a stream's counts are
  the sum of its lines) and each unmatched value once a stream (WARN). Its spec is kept in a `dispatcher` block of its
  description, so it is regenerated, never edited.
* Saving a group saves, in order: the helpers (made or rewritten if out of date), the common module (if new), the
  group importing their real UUIDs, the dispatcher regenerated with every group, and the registry rows set
  `translated` with `group` and `group_xslt`.
* An unsaved group is stepped through a temporary dispatcher built from the saved one's spec, the draft inlined in place
  of its import; `write_documentation` routes only that group, so its sections hold only its events.
* Imports resolve by the UUID in a `uuid='…'` href as well as by name, are capped at 8 deep, and cycles or a module
  importing the dispatcher are refused.
* Stroom core: `CustomURIResolver` now gives each imported XSLT the system id `urn:stroom:xslt:<uuid>`. Without one,
  Saxon refuses a stylesheet importing one module twice (XTSE0210), which every aggregated feed does (each group imports
  the common and helpers modules). Errors inside an imported XSLT now name that id as their location.

Built in phase 4 (where the design was silent):

* Registry rows carry `pipeline` (`own`, its dispatcher, its name, `new_version`), `output_feed` (absent for the feed's
  own Events, empty while a group's own feed is still to be made) and `references` (the reference data a group looks
  up, given on `build_translation_xslt group=`); the registry's top level names the feed's `modules` (helpers,
  common). `record_source_types` carries all of these over when a later build records the registry again.
* The feed's pipeline runs `<feed> dispatcher`; a group in a pipeline of its own gets `<feed> <group> dispatcher`.
  Each translated row is routed by exactly one dispatcher; the others log its records (INFO, never a warning) as
  handled by that pipeline, named once `create_pipeline` names it.
* Placement is asked only for a new group (no row placed or translated). Without forms the call is refused until
  `pipeline=shared|own|new_version` (and `own_output_feed`) is given.
* `create_pipeline` fills the XSLT slot with the build's dispatcher, refuses rather than guesses when the build holds
  two (naming both), refuses a group, common or helpers module as the pipeline's XSLT, sets each stream appender's
  `feed` to the group's output feed (refusing until `create_feed group=` has made it), and loads the groups' reference
  data when no `references` are given.
* One open build per aggregated feed is enforced at `start_build`, `start_onboarding kind=assessment` and
  `record_source_types`. A build is open on the feed when its folder holds the feed's registry, or it works from or
  holds the feed and holds an XSLT or pipeline.
* Working copies of modules go in the Events role folder; every promoted module importing a copied one is copied too,
  so stepping in the build runs the copies. Module imports are rewritten by text and dispatchers regenerated from their
  spec, without `check_xslt` (the code was checked; checking against the originals' old content could fail).
* Promotion moves modules (found by their `mcp:module` marker) under the feed (`<feed>/Common/V<x.y>`,
  `<feed>/Helpers/V<x.y>`, a group's XSLT with its pipeline in `<feed>/<group>/Events/V<x.y>`; 2026-11-17) and group
  output feeds into `<feed>/<group>/`; after approval
  and before write-back it points every module at the originals and rewrites the registry to name them. Reference data
  is only ever added, never removed, shown in the approval as `pipeline_changes`.
* Not covered: a pipeline newly made in a later build running a dispatcher's working copy is not re-pointed at
  promotion (use `copy_pipeline`). Production pipelines running a dispatcher's original gain the reference data too
  (fixed after review, 2026-11-13).

Built in phase 5 (where the design was silent):

* The registry's machine block holds the feed's shared `indexing` (backend and naming, one decision for every output
  feed) and `indexes` by output feed (index, backend, index doc, fields, which build added each, groups, `replaces`).
  A later build inherits them with no form; another backend or index name is refused unless the user asks
  (`change_shared=true`, confirmed in a form). Where the backend was never asked, the first promoted plan's is taken.
* A group's index plan is the union of every group routed to its output feed: `IndexingInputs` follows a dispatcher's
  imports to its groups' XSLTs, and the paths those groups write are planned even when the sample lacks them.
* A type clash offers renaming this build's field to `<field>_<group>` or a new index version (`<index>-v2`, inheriting
  every group's fields; the old index is left alone). A meaning clash compares descriptions where both have one, else
  the Events path (the schema gives a path its meaning); "same meaning" reads the field from both paths. Required
  fields (StreamId, EventId, the time field) are checked for type only. A constant field (`value`) is told by its
  value, never its description (decided by the user 2026-11-28; before, a re-worded description was a meaning clash
  whose "same meaning" lost the value): the same value is the same field; a new value is taken on Lucene (its
  indexing XSLT writes it: documents from now on hold it, those before keep the old, said as `constant_changes`),
  and on Elasticsearch, whose `constant_keyword` can't change its value in an index that has one (tested on 9.5:
  the mapping update and documents with another value are both refused), is a value clash: a new index version
  (recommended) or the index's value kept. Answered with the others past what a form holds, a rename keeps the
  index's value.
* Answers are applied to the plan, not stored: promotion re-checks the kept plans and refuses while a clash remains
  (it can't change a saved XSLT); drafting again asks the form. Promotion then records the index in the registry and
  adds the new Lucene fields, forward only.
* A build's output feed is its Events stream's feed, or the registry's feed when the stream is in the build's test
  feed.

Built in phase 6 (where the design was silent):

* The agent's guidance is a guide of its own (`guides/aggregated-feeds.md`), with one paragraph in the server
  instructions pointing to it.
* `review_coverage` reads the dispatcher's processing lines: passed-over counts per source type (with the registry
  status), source types handled by another pipeline (`handled_elsewhere`, never `missed`), and values no row matches,
  which it adds to the build's registry as `new`. The next build does not read them itself.
* The dispatcher's "New source type" warning is triaged benign, so a later build can step the feed's new data clean;
  its reason tells the agent to tell the user. Saxon's "imported more than once" warning is exempt from the
  every-record rule.
* The dispatcher reads `stroom:record-no()` for each record it passes over, so groups' log lines name their own
  records (Stroom moves the record location only when it is read).
* The clean-step record and check say why a lookup failed (logged at WARN, and in the refusal) instead of taking a
  failure for "not managed" or "not passed".

Fixed after a review of the whole work (2026-11-13):

* The registry always goes beside the feed at promotion, whatever the survey doc's choice; what promotion keeps in the
  workspace is marked `kept_at_promotion`, so the build doesn't count as open on the feed.
* `record_source_types rows=` keeps translated or placed rows it leaves out; removing one (`remove`) or changing a
  translated row's value or pattern is confirmed in a form; a translated row is never renamed (add, then remove).
* Rows added to a placed group join its pipeline, dispatcher and output feed; no dispatcher is made that no pipeline
  runs, and placement is asked instead.
* Registry working copies record the version copied, so promotion asks if the original changed; the one-open-build
  guard also runs when a registry working copy is made, when a group falls back to the registry beside the feed, and
  in `start_onboarding` given streams. `kind=assessment` is always an assessment, samples or not.
* Promotion leaves working copies the user kept untouched, and refuses when a promoted module would import an original
  lacking a name it uses.
* Group modes that meet (equal, or one the other plus a separator) are refused, as is a source type another group
  already translates.
* The dispatcher reads the source type value as the tools do: whitespace stripped, `-`, `null`, `none` and `n/a` no
  value.
* `compare_outputs` and `summarise_fix` step a group's draft through a temporary dispatcher; `create_feed group=`
  takes a feed already in the build as the group's output feed and checks a corrected name; the Events question is
  asked only for a pipeline of its own.

#### A pipeline per source type group (decided, 2026-11-13)

Replaces the dispatcher ([The pipeline](#the-pipeline), option 5) with option 2: every source type group has a
pipeline of its own. Options weighed on the way:

* **The dispatcher** (built): one pipeline, one XSLT routing each record to its group's imported XSLT. One read of
  each stream, but it needs a generated document routing every group, a temporary dispatcher to step an unsaved
  group, working copies of the dispatcher and its imports re-pointed at promotion, and every group importing the
  common and helpers modules, an import diamond Saxon refused (XTSE0210) until Stroom's import resolver was changed.
* **A branched pipeline**: one pipeline whose parser feeds an XSLT filter per group (Stroom forks a parent's events to
  every child, `XMLFilterFork`). One read of each stream and no dispatcher, but adding a group changes the pipeline's
  structure, every branch reads every record, and the counts of records passed over need a home of their own.
  Rejected.
* **A pipeline per group** (chosen): the simplest, each group isolated (its own processor filter, priority,
  reprocessing and errors); the feed is read once a group, which the user accepts. A user who doesn't want this treats
  the feed as a normal source and surveys and translates it in its entirety.

What it is:

```text
Parser (JSON) -> <feed> <group> XSLT -> Schema filter -> Writer -> Stream appender (the feed's Events, or its own)
```

* **The group's XSLT is the pipeline's XSLT**: it writes `<Events>`, translates the records of its source types (the
  registry's rows in order, a value exactly or an anchored pattern, as before), and passes over every other record.
  It holds the stylesheet-level declarations the dispatcher held.
* **Records passed over** are counted, once a document, in one INFO line (`Passed over N record(s) not of this group's
  source types`), never warned of: the user chose the group's source types, so a source type outside them, new or not,
  is not its concern. When stepped (`PassedOverRecords`), a record is told by its source type field even where its
  values hold control characters or NUL (read as XML 1.1, as Stroom writes it, NUL left out: seen in chat 189, Teams
  and Exchange bodies holding NUL, BEL and ESC weren't read, so passed-over records were said to produce no Event and
  their parser warnings were the build's). Its warnings and notes are listed apart, benign groups by source type
  (`passed_over_source_type`, "In records of X, which this group passes over: not this build's to decide"): a
  parser setting that matters only for another group's records (the JSON parser's long values) is never asked, the
  pipeline's parser settings being its own (decided by the user 2026-11-23). `step_records locations_from=` steps
  only the group's source types' locations (`locations_left_out` counts the rest); a location given of another is
  stepped and said passed over as its source type's.
* **Imports form a chain**: group → `<feed> - Common` → `<feed> - Helpers` → site library (e.g. Event/Meta), each module
  imported once, so no stylesheet imports a module twice and Stroom's import resolver is unchanged. A shared call only
  one group needs is called from the common module like the rest, never imported by the group beside it.
* **Placement**: whenever a build makes a group, a form asks where its Events go: the feed's Events (the default) or
  an output feed of its own; and, for a group whose pipeline is promoted, whether a change goes to that pipeline or to
  a new version of it (`copy_pipeline`, for history). It no longer asks which pipeline.
* **Pipelines**: `<feed> <group>`, made by `create_pipeline` from the group's XSLT, with the group's own reference
  loaders. Every pipeline reads every stream of the raw feed (processor filters choose streams, not records).
* **Index**: one per output feed, as decided: the groups whose pipelines write to the same Events feed share it.
* **Backfill** stays forward only, and is now per group: reprocessing a group's pipeline reruns only that group.
* **Stepping an unsaved group** is stepping draft code for its pipeline's XSLT element, as any translation is stepped.

New source types outside any group:

* A feed translated as a normal source (no groups) on which the survey found a source type field: the build records
  the values seen, and the translation logs INFO, once a stream per value, for a value outside them (`New source type
  'X' in <field>, not seen when this feed was surveyed: survey the feed again to cover it`). `review_coverage` reports
  it. It is a prompt only: nothing is written to a registry.
* A feed without a source type field gets nothing new.

What goes: the dispatcher (`DispatcherXslt`, `DispatcherSpec`), the temporary dispatcher, routing by "handled by
pipeline", dispatcher working copies and their regeneration at promotion, the reference loaders' union
(`DispatcherReferences`), and the `CustomURIResolver` system-id change (dropped, not split out). What stays: the
registry, scopes, profiles, per-group kept mappings, drift and docs, the common and helpers modules (and their
working copies), one index per output feed, one open build per feed, and the review's fixes that still apply.

Built in rework R1 (where the design was silent):

* A group carries every registry row (a snapshot when it is saved), matches first-wins as the survey and scope do,
  and translates a record whose first matching row is one of its own source types; values no row matches are counted
  with the rest in the one passed-over line.
* A later group's shared call the common module lacks is added to the common module, which is saved again (in place,
  or as a new version of a promoted one: see the shared modules' versions below); a group never imports a shared
  call itself. Function libraries and
  standing-instruction imports stay on the group; `check_xslt` refuses any module reached twice (a diamond), naming
  both paths, besides cycles and depth.
* Groups no longer share a stylesheet, so groups' modes may meet; only a group whose mode is the common module's is
  refused. The group check is of names only (the mode prefix), stylesheet-level declarations being the group's now.
* `CustomURIResolver` and its test are as they were before the aggregated feeds work.

Built in rework R2 (where the design was silent):

* The placement form for a new group asks only where its Events go (`own_output_feed` without forms); the default
  pipeline name `<feed> <group>` is recorded then, so the group counts as placed. For a group whose pipeline is
  promoted, the first save in a build asks change or new version (`pipeline=change|new_version`); the answer isn't
  stored, the build's copy of the group's XSLT marks it decided (a working copy for change, a new XSLT recorded
  `version_of` the original for a new version, which `copy_pipeline working_copy=false` then reuses).
* Registry rows carry `pipeline` {name, uuid, new_version} and `output_feed`; `create_pipeline group=` fills the
  group's XSLT, refuses an XSLT another pipeline in the build already runs, sets every stream appender's `feed`, loads
  the group's reference data, and records the pipeline's uuid. A working copy pipeline leaves the registry naming the
  originals; only a new version moves the rows.
* `copy_pipeline` re-points every module in the build that imports a promoted module with a working copy in the build
  to that copy, so the chain runs the copies. Promotion's `pipeline_changes` add each group pipeline's missing
  reference data, including the production pipeline of a group changed through a working copy of its XSLT.
* The index union per output feed reads the group XSLTs of the translated rows sharing that output feed.

Shared modules' versions (built 2026-11-17, decided by the user: a promoted module is never changed in place):

* A build changing a promoted common module or helpers (a group's change moving entries into common, a shared call
  added to it, the helpers regenerated because the generator writes them otherwise now) makes a new version of it in
  the build (`SourceTypeGroups.newModuleVersion`, recorded `version_of`), not a working copy. Its name is the
  module's base name and the next version after the highest the feed knows (the module changed, the registry's
  newest): a promoted module with no version of its own is V1.0, so its first new version is `<feed> - Common V1.1`
  (`VersionNames.nextModule`; a feed's own version token, `ACME-V2`, is part of the base). A later change in the
  same build changes that version where it is.
* Only the build's group's new version imports it (imports resolve by UUID, and the group's XSLT is generated
  importing it); the feed's other groups keep importing the version they import, and nothing promoted is rewritten.
  Each module versions on its own: a common change makes no helpers version. The chain is by UUID, though, so a
  helpers' new version makes a new version of the common module importing it (its import changed, code and kept
  mapping alike), which the group imports.
* Independence is one way: a helpers version forces a common version (the common module imports the helpers by
  UUID), while a common change makes no helpers version.
* What a group imports is read from its XSLT's imports (the build's copy of it where it has one), by the modules'
  marks: its common module, and the helpers that module imports. A new group takes the registry's (the feed's
  newest, as the last save named them), else the build's own of the modules' names. A promoted module the build has a
  new version of is that version. The plan, the save, the kept-mapping checks, the field-mapping docs (by the common
  module's href) and promotion all read these, never "the" feed's module by name.
* `build_status` and `review_coverage` (on a group's pipeline) say in one informational line, `module_versions`,
  when a feed's groups import different versions of its common module or helpers, naming the groups and versions.
  A group the build changes is read as the build has it, the others as production has them.

Built in rework R3 (where the design was silent):

* `review_coverage` judges a group pipeline against its own group's source types, whatever the build's scope; a kind
  of a source type another group translates goes to `other_groups`, never `missed`. It reads the groups' passed-over
  lines (summed over documents and streams); processing never adds registry rows.
* A whole translation keeps the values (or the registry's rows) its survey saw in its kept mapping
  (`seen_source_types`), from the first survey in the build with a confirmed source type field; none when the
  survey's values were capped, as an unseen value can't then be told. Its XSLT checks once a document and logs each
  unseen value once a stream; the line is triaged benign, and `review_coverage` reports it as `unseen_source_types`.
* A promoted group's pipeline is processed in a later build through a working copy (`copy_pipeline
  working_copy=true`), as the tools refuse processing with a production pipeline in a build.

#### The survey doc stays in its build (decided, 2026-11-13)

Replaces "surveying a feed prompts the user to promote the survey doc beside it": nobody is asked. The survey doc
(`<feed> - Survey`, the feed's example records among it) always stays in its build at promotion; the registry always
goes beside the feed. A later build or survey of the feed surveys afresh; a survey doc an earlier version put beside a
feed is ignored. An assessment's lasting output is the registry.

#### One source type group a build (decided, 2026-11-13)

To keep the flow focused, a build makes at most one source type group, so one pipeline. The user chooses which source
types go in it, any number: a group need not be one source type (ExchangeOnline and MicrosoftTeams as one "Messaging"
group).

* **The scope is the group.** The scope form asks which source types go in this build's group and what the group is
  called (the agent suggests a name); the source types left out are parked for a later build. A feed the user doesn't
  want split is translated whole instead, as a normal source.
* **Naming an existing group** adds the chosen source types to it: they join its pipeline and output feed, through a
  working copy of its XSLT when it is promoted.
* **One group a build**: `build_translation_xslt` takes the build's group and its source types from the scope by
  default, and refuses another group name in the same build; the next group is the next build's, after promotion.
* Naming an existing group with no source types ticked changes that group alone; without forms, that is an explicit
  `scope=[]` with the group's name (with forms, an empty scope is no answer).

Closed afterwards (2026-11-13):

* A group's new-version XSLT goes in the new pipeline's version folder at promotion, beside its pipeline, not beside
  the original of the same name (since 2026-11-17, `<feed>/<group>/Events/<version>`).
* A document promotion keeps in the workspace records its version (`kept_version`); edited since, it holds its build
  open again.
* A value no registry row matches reaches the registry from processing only through a whole translation of a feed
  that has one (`review_coverage` on a missed kind); a group pipeline counts it among the records it passes over.

#### Open decisions

None at present.

#### Backfill: forward only (decided, 2026-11-12)

A source type moved out of parked has no Events for the streams already processed: its records were passed over.
Translating its history means reprocessing those raw streams, which reruns every group on them.

What Stroom does, checked in the code:

* **Events streams are superseded.** After a task processes a raw stream, `AbstractProcessorTaskExecutor`
  (`deleteDuplicateOutput`) logically deletes every other output stream of the same parent from the same pipeline whose
  task has finished. So reprocessing writes one new Events stream per raw stream, every translated group in it, and no
  duplicate Events. Per pipeline: a group in a pipeline of its own is reprocessed through that pipeline.
* **The index is not cleaned up for this case.** The new Events stream has a new id, and the indexing pipeline indexes
  it as new data; the superseded stream's documents stay, so every group already translated is in the index twice for
  the period.
  * Elasticsearch purges a stream's documents by `StreamId` only when the indexing pipeline itself runs under a
    reprocess filter, for that same stream (`ElasticIndexingFilter.purgeDocumentsForStream`), which a translation
    reprocess never triggers.
  * Lucene has no per-document delete. A document lands in the shard of its own event time's partition (the index's
    time field; else its Events stream's creation time), by month unless the index says otherwise; a shard holds every
    document of its partition, per node and volume group, and is deleted whole (`IndexResource.deleteIndexShards`).

The policy (decided, 2026-11-12): **forward only.** A source type moved out of parked is translated from the next
processing on, and the user is told its history isn't, and why: backfilling it means reprocessing the period's raw
streams, which translates and indexes every group's records in it again, and leaves the superseded streams' documents
in the index (above). Reprocessing and any index clean-up are the user's to do, outside the tools; the agent says what
Stroom does, as above, if they ask.

Two ways to have the history without disturbing what is there, both among the choices the pipeline form offers when
a source type moves out of parked (with the history's cost said beside each):

* **A pipeline of its own for the new source types** (the separate-pipeline route above), optionally with its own
  output feed and index: its processor filter can take the feed's earlier streams as well as new ones, and nothing it
  writes meets the existing pipeline's output or index.
* **A new version of the existing pipeline** (`copy_pipeline`, promoted in a sibling version folder of its
  predecessor's, with its own index, documentation and dashboard): its dispatcher and groups cover the new source types
  too, and it processes the feed's history into its fresh index. Stroom supersedes output per pipeline, so the old
  version's Events streams are untouched; the user retires the old version (its processor filter, index and Events)
  when the new one has caught up (the promotion's `next_steps` list those filters; the tools never disable them).


## Translation

### Mappings (built)

A translation XSLT is generated from a **mapping**: a JSON model of rules (one per event type and way it is
recognised, from the [event type catalogue](#event-type-catalogue-built-2026-11-19)), their fields, and the common
entries.

* The mapping is kept with its XSLT, as hidden JSON in the XSLT's description (`KeptMapping`). So a document written
  by any session can be read and regenerated by any other.
* **The draft for a session** is kept in the session workspace (`SentMappings`), so a save sends only its changes
  (`changes=`; seen in testing: a first save from a 50 KB draft had to be sent whole, which the agent couldn't write
  out in one call). If none is held, the mapping kept with the XSLT is used. **Any save with a mapping**, from
  whichever tool (`rebuild_mapping` included), records that mapping as what the next `changes=` start from
  (2026-10-31). Before this, a hand edit carried into the mapping was lost on the next change.
* **A build's draft is kept with the build, for the user** (2026-11-20, decided; seen in eval case 36: a client that
  started a new session lost the draft): every mapping `SentMappings` keeps but the draft made with no build is also
  written to the user's own workspace (`ToolCallContext.userWorkspace`, a hidden chat keyed `user:<uuid>` that only
  that user's MCP sessions are given, `McpWorkspaces.userChatIdFor`; deleted once unused for the session retention
  time), with the session and time it was sent. The newest wins: it is read first, as each session's save replaces
  it. One from an earlier session is used only while the user can still see the build (`TranslationBuilds`), and the
  result says so (`changes_applied_to_one`: when it was drafted). Another user never gets it. A chat in Stroom keeps
  its own, in its workspace, as before. A kept mapping older than the XSLT's last save, the XSLT's kept mapping
  another (another user's save, a hand edit kept by rebuild_mapping, another session), gives way to the XSLT's: its
  changes= apply to that, and `changes_applied_to_one` says so (from a review, 2026-11-20: A's Monday mapping
  overwrote B's Tuesday save).
* `draft_translation_mapping` drafts from the samples and the build's confirmed catalogue. The schema version is
  settled in a form. The current translation's lookups are carried into a next version; a save that keeps none of
  them warns.
* `rebuild_mapping` reads an XSLT back into a mapping (`XsltReader`), and its rules back into the catalogue. It names
  what it can't read (`... not read`), and refuses a rebuild that would lose XSLT it couldn't read inside an event,
  unless the user accepts losing it (`accept_unread`); differences need `accept_differences`, and the user confirms
  before saving.
* **Sources**: `field`, `any_of` (the first of several names, for files that name a field differently), `value`,
  `xpath`, `lookup`; modifiers `transform`, `dictionary`, `map`, `default`, `time_format`, `join`; `extract` (a regular
  expression whose groups become fields); `drop_when`. A field no schema element means is carried as Data of the
  action element. A TypeId the same for different event types is refused.
* **Unknown** is agreed per rule, in a form (`allow_unknown`, a `review_id` round); the catch-all's agreement is given
  when the catalogue is confirmed. A hand-written XSLT whose records come out as Unknown doesn't step clean.
* **Domain-qualified user ids** (`DOMAIN\user`, `user@domain`) are put to the user in one form before saving
  (`DomainSplits`), and the answer is remembered with the XSLT (2026-10-25).

### Event type catalogue (built 2026-11-19)

**Why.** A source's records were sorted by a **kind field**: a kind was one value of one field (`field=value`),
narrowed by `within` splits (another field's value, or a pattern) and caught by per-format catch-alls. Seen in user
testing (2026-11-19, Pega Platform logs): the only field telling the Integration log's records apart was the logger
(`event.logger_name`), refused for its long class names, so the user could only choose "all one kind" and the
translation had one real event type. Had it been offered, it would still have been wrong: a logger, like a log file
path or a program name, says where a record came from, not what happened. One logger writes several event types
(Pega's `SecurityEventLogger` writes operator, access group, password and ruleset changes, told apart by
`eventType`; `SOAPService` writes requests, responses and faults, told apart only by its message). One field rarely
tells a source's event types apart; a combination does.

**What replaced it.** The output of cataloguing is a **catalogue of event types**: what types of event the source
writes, what each means, and how a record of each is recognised. The agent proposes the event types; the tools give
it the evidence and check every proposal mechanically against every sampled record; the user confirms them. Product
knowledge is the model's; exact checking is the tools'. No phrase inference (dropped 2026-11-09 as fragile); no
field-specific heuristics; **no source-specific application code**: what a product writes is the agent's
knowledge, held as data in the source notes, and the tools stay generic (format-level knowledge, JSON, XML, CEF,
syslog, CSV, stays), every phase reviewed against this. Not in production, so nothing was migrated: kind fields,
`within`, pattern kinds, `whole_kind` and the per-format catch-all inference went.

#### Words

The same few words everywhere: in forms, tables, results, hints, guides and these docs. The user already has a lot
to take in; familiar words keep it manageable.

| Word | Means | Not |
| --- | --- | --- |
| **source type** | Where records come from, as today (a group of an aggregated feed). | |
| **event type** | One type of event a source writes: an entry of the catalogue (`Update-Password`). | kind, event (for the type), catalogue entry |
| **record** | One record of the source, an instance of an event type. | event (for a record) |
| **recognised by** | How a record of an event type is told: in words, in forms and tables. (`when`, a condition, in the model.) | condition, rule (to the user) |
| **uncatalogued records** | Records no event type recognises, which the catch-all translates. | catch-all kind, other |
| **rule** | Only the generated XSLT's: one per (event type, way it is recognised). | |

Forms and questions to the user use only these words and the user's own (field names, values).

#### The catalogue

The build's source notes hold the catalogue, an ordered list of event types. Each has:

| Part | Keys | What |
| --- | --- | --- |
| **Identity** | `type_id` | Verb-Object (`Authenticate-Logon`, `Update-Password`, `Process-SOAPRequest`; `^[A-Z][A-Za-z0-9]*-[A-Z][A-Za-z0-9]*(?:-[A-Z][A-Za-z0-9]*)*$`, at most 100 characters), unique in the build ignoring case: two event types with one TypeId are refused. A default is suggested (below). Titles are unique ignoring case. |
| **Meaning** | `title`, `description`, `event_detail`, `action`, `success`/outcome, `actor`, `affected`, `affected_as` | What happened, with the schema checks (`EventMeaning`: an action element taking Data, its Action enumeration, its outcome; `affected_as` written out to its leaf, `User` as `User/Id`). |
| **Placements** | `placements` (decided by the user 2026-11-21) | Where its fields go in the schema: each a mapping fields entry (`Placement`), its `path` below `event_detail` (`Email/Subject`, `After/Object/Name`), a `field` or a constant `value`, the mapping's conversions (`transform`, `time_format`, `timezone`, `map`, `default`, `repeat`) and repeated groups (`for_each` with `fields`); `also_data: true` keeps the field as Data too. From the agent's knowledge of the source: no field-name-to-schema-name matching anywhere. `affected` with `affected_as` is read as one more placement (the affected field at the object's leaf), checked the same way, so catalogues written before keep working; `placements` is written only when given. |
| **Recognition** | `recognised_by`: one or more ways, each conditions (`when`) and `names` | How a record of the type is told (below). More than one way when a type is written in more than one way (two log formats, two loggers): one event type, not two. A feed is taken to name its event fields consistently (decided by the user 2026-11-20, for now): an event type's fields are read under one spelling, not per way. A type from documentation may have none in the sample (said, not dropped). |
| **Provenance** | `basis`, `confidence`, `one_type_because`, `status` | `basis`: `draft` (the seed's), `agent_knowledge`, `documentation` or `user_confirmed`; `confidence` high, medium or low; `status` proposed or confirmed. |
| | `drop` | True for a **drop rule**: records left untranslated (the user's word only), written as a `drop_when` rule. Its `type_id` is a plain short label (`TypeIds.dropProblem`), never Verb-Object; shown and counted as a drop rule, not an event type (2026-11-26). |

**Description.** An event type gives `EventDetail/Description` where it can, which adds context and the freedom to
say what happened; it is not required (decided by the user 2026-11-20: the check doesn't refuse an event type
without one). Where it comes from, in order: (1) a field of the record itself that says what happened (its message),
per record, alone; (2) else the vendor documentation's text for the event type, if provided; (3) else a description
the agent writes for the event type: fixed text, the same for every record of the type, no record values in it. The
type's own description is kept in the source notes and shown in the confirmation table whichever is written.

**Conditions.** Each way is an AND of the generator's conditions (`field`, one of `equals`, `one_of`, `matches`,
`present`, `in_dictionary`), plus `starts_with` and `contains` (native XPath, cheap on long values) and `not` (must
not hold; true when the field is missing, as XPath's `not(f = 'x')` is). No OR across fields: a second way of
recognising the type covers it. `names` gives a `matches` condition's capture groups names, fields the translation may
read (unique in the build, as many as the regex's groups). The build's source type field is never in a condition, in
any spelling: the group's module already passes other source types over, and a condition on it would break when a
source type joins another group; types told apart only by it are told by their records' shape instead.

**A sole event type.** An event type may be recognised by every record (no condition) only when it is the only
event type of its source type, or of its line format (its conditions all on the variant field); the catch-all is
still confirmed, and the translation leaves its rule out.

**Uncatalogued records.** The catalogue is confirmed with its catch-all: records no event type recognises are
translated as Unknown, their fields kept as Data; the catch-all is not an event type (its TypeId is `Unknown`). It
carries the user's agreement (`catch_all: {status, allow_unknown}`), written as the catch-all rule's `allow_unknown`,
and the rule is marked `catch_all: true` for the generator (not inferred). What it catches in processing is logged
(`Caught by`, read by review_coverage) and becomes proposals (below). A line format's catch-all (mixed lines,
alternatives, a saved converter) is flagged the same way, its variant condition its only condition.

**The vendor's code.** TypeId is always Verb-Object. Every `equals`/`one_of` field of a way of recognising a type (a
Windows `EventID`, a FortiGate `logid`, Pega's `logger_name`), except the source type field, is written as Data
under the action element (`EventDetail/<Action>/Data`, Network's own child), named after the field's last segment (a
bracketed key's last key as written): `<Data Name="EventID" Value="4624"/>`, so searching by the vendor's code still
works. A field another event type tests for its code is still Data of this one's records.

**TypeId default.** When a proposal gives none: the event detail element as the verb, and as the object the type's
`affected_as`, else the last segment of its first `equals` value as it is, else its title's first word; e.g.
`Process-SOAPService`. A candidate of digits alone is passed over; other characters are dropped and the first letter
made a capital (`log-in` is `Login`). No tidying of names in code beyond that (no suffix lists): the agent's proposal
or the user's amendment tidies it. The user sees and may change it in the confirmation table. A drop rule's default is
its title, else its description's first words (`TypeIds.defaultDropLabel`).

**Order.** The tool keeps the catalogue's ways of recognising types ordered more specific first (more conditions
before fewer, ties kept as given), an event type recognised by every record last, the catch-all after them all
(`CatalogueOrder`): records seen only in processing that more than one could recognise go to the first.

**A splitter part is a line format, not an event type** (chat 166): event types within a format are told by
conditions, never by a splitter variant each; the guide and hints say so.

**Placement checks** (`PlacementCheck`, in the catalogue's check, against the schema of the build's version and the
records as the catalogue reads them). Refused where a proposal brings them (`problems`): a path the schema hasn't
below the action element (with what it allows), under Data, or to an element holding others (its leaves named); a
field no record has (checked only for an event type with sampled records) (the record fields it may have meant: by
last name, `MailboxOwnerUPN` → `event.MailboxOwnerUPN`, then by spelling); several values in a record where the
element is one value, without `repeat` or `for_each`, or a `for_each` on an element the schema has once; values that,
converted as the XSLT converts them (transform, map, default, time_format), the element's enumeration, pattern or XSD
type refuses, naming the values and the fix (map, time_format, transform, for_each, or leaving the field as Data).
Each placed field's fill rate in the type's records is given (`typing.fill`).

**The gate.** Confirmation (putting a set to the user, the catch-all's too) is refused while an event type leaves
an element the schema requires empty (`unplaced`): derived from the schema element by element, from the action
element down through every element written (its required children and required choices: Update's After, Send's
Source and Destination, the object View, Create, Delete or Authorise is of, Authenticate's Action and user, Process's
Type and Command), against what the catalogue's translation writes there (placements, the Action, the outcome,
Authenticate's user from the actor or the draft's common user, Data). Proposals are recorded with gaps, so the agent
can give placements a type at a time. Every Data field the agent hasn't accounted for is listed (`typing.<TypeId>.
to_account`, decision 6, 2026-12-01; until 2026-12-02 only a high share, at least 5 and 80%, was a worth-a-look note):
the fields, most the type's own first, with a fill rate and an example, and the schema's elements under the objects
the type writes and its action element's other children, in the check's result only; the agent places each at the
element that means it or keeps it as Data with why (`kept_as_data`), either an answer, never refused; the schema's
elements every such event type has (EventSource's, the Outcome's) said once for the check (`elements_all`).

**Where placements are kept.** The set summary the user confirms is unchanged (names and counts); placements are
in the catalogue's JSON block and, row by row, in the source notes' Event types table (`Translated as ...; typed:
event.Subject -> Email/Subject`), and in `explain`.

#### Fields and values

Conditions are checked in Java against the sample and run as XPath in processing; the two agree on every record. One
evaluator defines each operator (`LocalCheck.holds`, evaluating exactly what the XSLT tests), pinned by a parity suite
per operator and per case below (`TestConditionParity`; through processing, `TestE2eConditionParityProcessed`).

* **Field names**, one spelling each, as the draft names them: nested JSON objects dotted (`event.app`); XML
  elements slashed (`Event/Header/Op`), attributes `@name`; JSON or XML held in a string read through `json_fields`
  / `xml_fields`, up to three levels (double-escaped JSON, XML in JSON), spelt as a nested object's would be
  (`event.logger_name` whether `event` is an object or a JSON string); a splitter's fields; a variant; capture names.
  **Keys holding `.`, `/` or `['`** themselves (or starting `[`, or empty; an Elastic-style flat `"log.level"` beside
  a nested `log.level`) are spelt in brackets everywhere fields are named (survey, draft, conditions, the Field
  mapping's sources): `['log.level']`, `labels['app.kubernetes.io/name']`, `['']`, `'` doubled inside. A Data Splitter name holding `/`
  (a CSV heading `src/ip`, or a keyed line's nested `SYSCALL/exe`) is read both ways, one data element so named or
  nested ones, as the mapping can't say which.
* **JSON as Stroom's parsers present it**: records and held JSON are read with numbers as written (`1.50` stays
  `1.50`), a key given twice kept twice (a condition holds on either, the value written is the first, as `$x[1]`),
  and NaN or Infinity refused (a record holding one is noted: Stroom's JSONParser fails the stream; held JSON
  holding one gives nothing, as `json-to-xml()` does). A Data Splitter heading given twice is two values the same
  way; a quote inside an unquoted cell is kept as Stroom's `split` keeps it, and noted.
* **XML namespaces**: matched by local name, prefixed or not, as the draft reads them.
* **Values are compared decoded**: JSON `\"`, `\\`, `\uXXXX`; XML entities and CDATA; CSV doubled quotes;
  backslash-escaped key=value quotes (`EscapedQuotes`). A Data Splitter keeps CSV `""` and key=value `\"` as written,
  so a condition on such a field is generated over the value as its mapping decodes it (the field's unescape
  transform). Regexes run over decoded text.
* **Arrays**: `equals`, `one_of`, `starts_with`, `contains` and `matches` on an array field hold when any item does,
  `not` when none does. Stroom's JSON as XML runs an array's items together as its text (`["a","b"]` is "ab"), so the
  generator compares a JSON array field's items one by one (seen: eval case 46's draft rule
  `event.category equals '["authentication"]'` could never match). A condition about one item belongs to a repeated
  group (`for_each`, item scope).
* **Held values that don't parse** (a bad escape, a value cut short): a condition inside them doesn't hold (a `not`
  condition does, as XPath has it); the check counts and names such records (`unparsed`), and counts them among the
  uncatalogued records where no type recognises them, as processing writes them to the catch-all (2026-11-27).
* **Processing's string cut**: the JSONParser cuts a string at `stringTruncateLength` (10,000 by default) before
  `json-to-xml` reads a held value. The check reads each record as processing will (cut at the pipeline's setting) and
  whole; a condition depending on the cut is refused, naming the setting (tied to the profile's long-strings warning).
  A drop rule on a long top-level string (its first 10,000 characters tested in processing) is warned of the same
  way as one on held JSON.
* **Times**: the generated XSLT trims a time's value (XML white space) before `format-date` and the epoch
  conversions, and reads an epoch number written with an exponent as a double (exactly as a decimal otherwise,
  nothing for text that is neither). The check reads values trimmed, parses them as `format-date` does (resolved,
  a missing year, month or day from the stream) and refuses what it can't make a time of (a month or hour out of
  range) or loses the time of day of (`hh` without `a`).
* **Characters XML can't hold** (NUL and others) are removed before comparing, as the splitter and XSLT remove them.

#### The records the catalogue is of

The build's scope's records (its source type group), from the streams given, else those the catalogue was last
checked against, else the build's newest five raw sample streams, else (a build on an existing feed) the streams its
survey read; with the build's saved Data Splitter unless one is given. They are read as the build's latest mapping
reads them (the draft last sent, else the mapping kept with the XSLT), so the check evaluates exactly what the
translation will; a source with no mapping yet is read as the draft reads it, or as the tool's `reading` argument says
(`input`, `json_fields`, `xml_fields`, `extract`, `pairs`). A build catalogues only after `survey_feed` has run for it
(the survey alone finds an aggregated feed's source type field); a survey refused for nothing readable lets it go on
from the sample alone, said in the result.

#### Evidence (what the tools give the agent)

`catalogue_event_types` (replacing classify_kinds; renamed with every guide, hint and eval case) lists, for the
build's scope:

* **Fields that would tell records apart**: KindFields' value checks, with their exclusions (hosts, nodes,
  severities, shippers, times; never the source type field), their values and counts.
* **Record shapes**: the distinct sets of fields present together (Shapes' signatures), with counts.
* **Example records**: per shape, the records that differ most, free-text fields included, cut as today; rare records
  (seen once or twice) always among them.
* **A seed** (the user's choice): the draft's own rules (its derivation from naming fields, AUTH and action rules)
  turned into proposed event types (`basis: draft`), for the agent to correct rather than start from nothing; never
  marked as the user's. The seed is evidence only: the agent adds what it keeps (`op: add`), and nothing enters the
  catalogue by itself. A seeded event type whose records may be several event types (below) can't be confirmed until
  the agent splits it or says why it is one: the old derivation would seed one event type per logger, the very
  problem. A draft of one rule alone seeds a sole event type, whatever its action element; within a source type group
  the seed is never told by the source type field.

#### The check (`catalogue_event_types` `proposals=`)

Proposals **add, change or remove event types by TypeId**; the catalogue is never sent whole (seen: 304 kinds in one
build); `change` gives only the keys that change. A changed event type is the agent's again (`proposed`) until the
user confirms it, and any change puts a confirmed catch-all back to the user. A proposal that can't be applied is
refused with why, the rest applied; problems the proposals bring (not those already there) record nothing. The result
is compact (counts and problems; the full listing saved to the workspace, `/outputs/catalogue/<build>.json`). Every
proposal call checks the whole catalogue against every sampled record of the scope, read as processing will read them
(`CatalogueCheck`, pure; each tested field read once a record and each condition once a distinct value, so hundreds of
event types over thousands of records take about the records' reading), and returns:

* **Counts** per event type, and per way of recognising it; types with none said to be not in the sample.
* **Overlaps: refused.** A record two event types recognise is named, with both types and the fields whose values
  tell their other records apart (`TellingFields`), so the agent has a concrete way to tighten one (against thrash on
  weaker models). Two ways of recognising the same type may overlap.
* **Uncatalogued records**, grouped by shape, with examples: not refused (the catch-all translates them), but counted
  and shown in the review.
* **Unparsed** held values, counted with why.
* **May be several event types**: a type whose records split by a field of their own (KindFields over its records
  alone, its conditions' fields excluded), or come in clearly different shapes. A warning (blocking for a seeded
  type): the agent splits it, or says why it is one (`one_type_because`, shown in the review).
* **Not checked**: a condition the check can't evaluate (an `xpath`, a dictionary, a record-scope test, a field an
  extraction gives) is listed as `not_checked` (said, not blocking), never silently skipped. Its records are counted
  apart as may be (`Verdict`, the one three-state reading every count uses: the check, the translation's counts,
  `CatalogueKept`; `WayCheck.recognises` takes it as holding only to place ways, never to count; 2026-11-27).
* **Problems**: fields the records have (else the nearest names); XPath regex (no lookaround; `XPathRegex.problem`),
  at most 500 characters; capture names unique. **Regex guard** (lessons: no regex over whole long values,
  2026-11-12; a key=value regex's StackOverflow, 2026-11-06; Saxon's limits): each regex timed in Saxon's engine
  against the sample, refused over a budget; a regex or `contains` over long values (past 10,000 characters, those
  processing cuts included) where `starts_with` or `contains` would recognise the same records is refused with that
  suggestion. A condition that depends on processing's string cut. An event type recognised by every record of a line
  format that shares it. TypeId Verb-Object and unique; the meaning's schema checks. **A value unique to its record**
  (decided 2026-11-20; the example: "Object <uuid> has been modified"): an `equals` or `one_of` naming a value of
  a field with at least 3 values written alike, the named one among them, differing only in a part that varies (masked as the survey's shapes mask them:
  quoted strings, addresses, UUIDs, long hex numbers, words with a digit), keeping some fixed text, is refused with
  `starts_with` (their fixed start) or `matches` with a named group (keeping the part that varies) suggested. A code
  never trips it, however rare and however varied its field: all fixed text (`Login`) or all variable (`4624`). (A
  first rule, a field of 20 or more records 80% distinct, refused the reference catalogues of eval cases 32 and 35,
  a sample of one record an event type.)

#### Confirmation

Refused while the check refuses the catalogue (overlaps, a blocking several, problems). At most three sets, then the
catch-all (decided by the user 2026-11-20: 300 doubtful types in sets of 10 were 30 forms, and the high set's table
for 300 types some 38k characters): every high-confidence event type in one set (a build is one source type group),
every medium in one, every low in one, each shown as a summary by what happened (action element, counts, a few
TypeIds with records) and the event types worth a look row by row, at most 10, the rest counted (`CatalogueSummary`:
changed since the user last saw the set, whoever changed it (`changed since shown:`, decided by the user
2026-11-20), no record in the sample, no event written, a lone action element in a set of 10 or more, no description
of its own, a `doubt` given; drop rules in a section of their own, "Drop rules (not translated)"; in a medium or low set every one, with its `doubt` where the agent gave one, the
optional proposal key added 2026-11-20); every row in the source notes' Event types part (a section per action
element, with Records, Translated as and Status; the Translated as column back, decided by the user 2026-11-20),
which the summary links and the form names. The user may ask
about any item (decided 2026-11-20): a message typed instead of the form, or a question in its text, is the agent's to
read; a question it answers from `explain=` (an event type's meaning, recognition, translation, records and three
example records; a group's members; changing nothing) and puts the set again; only a change is proposed; acceptance
stays the form's. The summary goes in the chat and the form refers to it (forms are short plain
text): the set's summary is shown first (`needs_showing`; Stroom AI's chat shows it itself, other clients' agents
show it whole), then a form bound to that summary, "Accept all N event types (and M drop rules), or type your
amendments"; a summary
shown more than 90 seconds before its form is shown again. The rows worth a look: `| Event type | Recognised by |
Records | Translated as | Worth a look |`: Event type (TypeId and title), Recognised by (in words: `logger_name is
…SecurityEventLogger and eventType is "Password change"`), Records, Translated as (event detail, action, who acted,
acted on), Worth a look (why). The confirmation is the user
agreeing to event types, so it is accepted only in its form, never from the chat (decided 2026-11-18). Amendments are
the user's words, taken from the form's text or the chat; the agent proposes them (`op: change`, or add and remove),
and the set is put to the user again; dropping only on the user's word. A form put aside by a message is answered as
forms are (reply first). A client that can't show forms confirms through `needs_review` and its `review_id`, as now.
The catch-all is confirmed last, named "uncatalogued records", with their count and shapes (kept with it, as
records per shape, `caught`: a later change to the event types leaving no shape with more records uncatalogued than
it was confirmed for keeps it confirmed; a new shape, or more of one, puts it to the user again; decided by the user
2026-11-27, seen in eval case 112: asked at 300, 119 and 28 records) (those the build's mapping's
own drop rules drop counted apart from those that become Unknown, and the records the drop rules take said), and its agreement
(`catch_all: {allow_unknown}`, given on any confirm call, used at its turn). **Declined** (decided 2026-11-20): the
user wants something else for those records, so the agent asks them in the chat and calls again with their answer:
event types that recognise them (`op: add`, `drop: true` for records they say to drop), or another event for all of
them (`catch_all: {translation: {type_id, event_detail, action, description}}`, checked as an event type's meaning);
the catch-all is then put to them again in its form, still the only place it is confirmed. build_translation_xslt
refuses to save a catalogued build while its catch-all is unconfirmed, whatever drafted the mapping (a catalogue
catalogue_event_types takes the user through; one read back from a hand-written translation, by rebuild_mapping or a
carried promotion, has no catch-all to put to them and is not refused). Where the catalogue came from is kept with
it, in the notes it is read from (`made_by`: `catalogue_event_types`, or read back from a hand-written translation;
older notes by their confirmation's state), and a hand edit read back into a catalogue the tool made keeps it so
(from a review, 2026-11-20: the read-back dropped the confirmation's state, so a declined catch-all was saved). The catch-all is
never a drop of every uncatalogued record (its rule keeps every field as Data). Every result carries `catalogue`, compact
(`type_id`, `title`, `status` each, the catch-all's `status`); the full catalogue is the source notes' JSON block. The
build plan's step, `catalogue` (was `classify`), is done when every event type and the catch-all are confirmed.

#### Translation

* `draft_translation_mapping` makes one rule per (event type, way of recognising it), in catalogue order, then the
  catch-all (left out after a sole event type); dropped event types become `drop_when` rules. A rule's fields start
  from the draft's own rule that took the way's records in the sample (`CatalogueTranslation`), plus TypeId, the
  vendor-code Data, the Description in its order, the action, who acted, the type's placements as typed entries
  (`affected`'s included), and the remaining fields its own records hold as Data. Each field is written once: the
  draft rule's entries reading a placed field below the action element are taken out, and a placed field is not
  Data too unless the placement says `also_data` (the vendor's code is always Data too, so searching by it works).
  A field empty in every sampled record is left out of the rules, typed and Data alike, unless a placement names
  it, and said in the draft's notes (decided by the user 2026-11-21, chat 182). The catalogue comes first and the
  XSLT follows from it.
* **No catalogue yet**: the draft keeps its own rules, its last rule (for the records the others leave) flagged
  `catch_all`, and says the source is to be catalogued before building; with event types or the catch-all still to
  confirm it refuses.
* **Variants** (mixed lines, alternatives, a saved converter): a way of recognising a type goes into the variants
  whose sampled records it recognises (evaluated, not guessed from its last condition), prefixed with the variant's
  condition; each variant's catch-all is flagged with its variant condition alone.
* **Repeated groups** (`for_each`): item-scope conditions are allowed; the check counts items; drift checks that
  can't evaluate item rules say "not checked" rather than skip silently. The draft reads them as the catalogue does
  (decided 2026-11-20, seen in eval case 69): with the catalogue's `for_each` (the reading a catalogue_event_types call
  gave, kept in the notes, else the build's latest mapping's; the same order for the catalogue's own check), each item
  is a record, the mapping reads `for_each`, its rules' conditions and fields relative to the item and the enclosing
  record's own fields with `scope: record`, and the draft's counts are of items. JSON arrays and lines only.
* **Lists of values**: a JSON field whose values are arrays of plain values (`tags: ["inbound", "malware"]`) is written
  one Data a value (`repeat: true`), the vendor's code included, never the values run together (2026-11-20).
* **Large drafts, outside Stroom** (decided 2026-11-20; seen in Haiku runs over Claude Code: drafts of 70k–168k
  characters past the client's result limit, the mappings hand-written without Descriptions or the vendor's code): for
  a client outside Stroom, a draft over 40,000 characters (`LargeResults.WHOLE_RESULT_CHARS`) is saved to
  `/outputs/drafts/<build>.json` and the result gives `mapping_outline` instead of `mapping`: each rule's TypeId, how it
  is recognised (in words), its Description, its vendor-code Data and what else it writes (dropped, then rules cut
  with a count, if still too large), how to read one rule's entries from the file, and to build with `changes=` alone
  (`changes={}` builds the draft as it stands). build_translation_xslt's own result, for such a client over the same
  size, counts each rule's Data instead of listing it (`BuiltRulesTrim`). Stroom AI's chat gets both whole.
* **Large results, outside Stroom** (decided by the user 2026-11-20, "outline + saved file, all"): one mechanism,
  `LargeResults`, for survey_feed, catalogue_event_types, draft_translation_mapping (past its mapping outline),
  build_translation_xslt (past `BuiltRulesTrim`) and write_documentation. Over 40,000 characters for a client outside
  Stroom with a workspace, the whole result is saved to `/outputs/<tool>/<build, else a stable key>.json`, an entry a
  line; each tool's outline steps run while it is still too large, then the parts not kept are cut with counts;
  `whole_result` says where and how to read a part with jq. What the agent acts on is never outlined (status, hint,
  next, problems, refusals, review ids, forms, saved docs); a table the user must see is cut last, saying so and how to
  read the rest. Follow-on calls never need an outlined part: confirmation by `confirm=true`/`review_id`, builds by
  `changes=`, survey locations by `step_records locations_from=<saved>`. Stroom AI's chat, no workspace or a failed
  write: whole, as before. `LargeResults` lives in stroom-ai-impl so `fetch_events` uses it too (2026-11-20, decided
  by the user): the first records whole while they fit, the rest by their keys, read again a few at a time. A result
  nothing in which can be shortened is given whole, its `whole_result` note saying so: the client shows only the
  start of a result past its limit, and the note is there.
* **An MCP session outlives a request the client gave up on** (2026-11-20; seen in eval case 36: changes= refused
  after each build_translation_xslt call the client timed out): MCP SDK 2.0.1's transport drops the whole session
  when the answer to one request can't be sent, so the client's next request was answered 404 and the client started
  a new session with an empty workspace, its draft and sent mappings gone. `StroomMcpServer` puts a session still
  open back in the transport after each answer (`TransportSessions.restore`). changes= with neither uuid nor build
  applies to the session's latest draft; a refusal with nothing to apply to names the calls that give one.
  The same drop happens when a form (or a progress message) a call sends after the client gave up can't be sent,
  long before the call answers (seen in the eval case 36 re-run: 61 s of work, then a form): the transport never
  answers that form, so it waited out its time limit. A form or progress message whose send drops the session puts
  it back at once (`McpSession.keepInTransport`), and the form is taken as unanswered: only when this form's own
  send dropped it (held before the send, gone after); one dropped already by another request is put back and the
  form waited for. A session that ends as it is put back (a DELETE, or the upkeep's end) is taken out again
  (`forget` removes it from the server's map before the transport's, and the put-back checks after). Progress a call
  says while it works is sent off the shared timer, a virtual thread a message, without the call's lock, so a client
  slow to take one holds up no other session (from a review, 2026-11-20).
* The generator gained `not`, `starts_with`, `contains` and the explicit `catch_all` flag; nothing else changed
  (choose/when in order, `unmatched` warn, `mcp_log_kind`).

#### Build-time checks

* **Confirmed event types kept** (replacing ConfirmedKinds' field/value matching; `ConfirmedEventTypes`): every
  sampled record a confirmed type recognises must be translated by that type's rules (`LocalCheck.ruleOf`), with its
  action element, fixed Action and TypeId; otherwise the confirmed-changed form, as before (`CONFIRMED_CHANGED` kept
  with the XSLT), its table and review id the same from call to call while the mapping is unchanged.
* **Dropped event types kept dropped.**
* **The vendor's code kept** (decided 2026-11-20, seen in eval cases 67 and 70): a confirmed event type whose rule no
  longer writes its vendor-code Data (`VendorCode`, one definition with the draft) is warned of in the result's
  `sample:` warnings, naming the event type, the rule, the field and the Data to put back; the XSLT is still built.
  The catch-all, drop rules and event types not confirmed are left out (`VendorCodeKept`).
* `checkMapping` compares rules with the event types not yet confirmed by the records they take (`CatalogueKept`), not
  by condition text.

#### After the first build

* **Uncatalogued records become proposals.** review_coverage groups the records the catch-all caught in processing
  (its `Caught by` lines) by shape (`CaughtShapes`) and names `catalogue_event_types` in its `next` with the records'
  shapes and raw streams; the agent proposes event types for them, checked against the sample and those records,
  confirmed as usual, and applied in a new version.
* **Carried into the next version.** A build of a feed's next version (`copy_pipeline`, `create_pipeline
  version_of`) starts from the promoted catalogue: its source notes are carried in as a working copy, written back at
  promotion (`CatalogueNotes.carryInto`); `catalogue_event_types` says what changed since (`since_promoted`: event
  types added, changed, removed; `CatalogueDiff`). Cataloguing a next version before `copy_pipeline` carries it in
  too (decided 2026-11-20, seen in eval case 70: the agent started over): the promoted notes beside the feed the build
  works from are copied in (`CatalogueNotes.carryBesideFeeds`, said as `carried`), and a later copy carries nothing
  more. A build with notes of its own already carries nothing, as with `carryInto`.
* **Hand edits reconciled.** A hand-edited XSLT's rules are read back (`rebuild_mapping`, `CatalogueFromMapping`) into
  the catalogue, so the catalogue stays the source of truth; an edit the catalogue can't express (a TypeId from a
  field, a drop rule of no event type) is named (`not_read`), as `... not read` is. A hand-written last rule taking
  every remaining record and writing a real event (not Unknown) is read back as the catch-all with its own
  translation, and the review names it.

#### Surface

* `catalogue_event_types`' description stays short (no tool bloat); the conditions, evidence and checks are in
  `guides/mapping.md`.
* The source notes' Markdown part is "Event types", for people (2026-11-20): a section per action element
  (`### Authenticate`, the chat summaries' groups and order), each `| Event type | What happened | Recognised by |
  Records | Translated as | Status |` (recognised by in words; Translated as as the set's table says it, back by the
  user's decision of 2026-11-20; status `confirmed`/`proposed`, the confidence, where it came from),
  the uncatalogued records last in a section of their own; the JSON block unchanged: the readable form of the catalogue, written with the JSON block
  in one place (`RecordSourceNotesTool.textWithCatalogue`), so it never goes stale.
* `record_source_notes` keeps fields and documents only; a call giving `events` is refused and pointed at
  `catalogue_event_types`, through which documentation's event types are proposed (`basis: documentation`).
* survey_feed's `kind_fields` stay a hint for the survey's own coverage; the draft no longer makes rules by them.

#### What went, what stays

* **Went**: `Kind`, the `kinds()` derivation as the source of truth, `field=value` keys (pending, rejected, dropped,
  amended, shown, samples), `within`, `Patterned`, `patterns_leave`, `whole_kind`, `singleKind`, catch-all inference
  and the rated-medium rule, `kind_fields` in the notes, `SourceNotes.applyToDraft`'s ordering heuristics
  (`covers`/`ruleFor`/`patternRule`), `VariantDrafts.belongsTo`, the kind field form of classify_kinds, and the word
  "kind" for the user.
* **Stays**: Condition/EventRule/DropRule, LocalCheck evaluation, the generator, the confirm UX and tables, the
  meaning parts and their schema checks, RecordSourceNotesTool storage, HeldKindRecords, KindFields (as evidence),
  survey `kind_fields` (as hints only), capture names, `withDrops`, the Unknown agreement.
* **Event types from documentation** (`basis: documentation`, or `agent_knowledge`) are catalogue entries too,
  proposed through `catalogue_event_types` and recognised by conditions; one with no sampled record is said to be not
  in the sample, and sampled records no documented type recognises are reported as uncatalogued.

#### Contracts (fixed before the lanes started, 2026-11-19)

Code and tests in every lane were written against these; a change to them was agreed first.

**Conditions** (`generation/Condition`, JSON as before plus):

* `starts_with: "text"`, `contains: "text"`: tests, as exclusive as `equals`, `one_of`, `matches`, `present` and
  `in_dictionary` (exactly one per condition). Exact, case-sensitive, over the decoded value, as XPath's
  `starts-with()` and `contains()`.
* `not: true`: the test must not hold. A field that is missing makes a `not` condition hold (XPath
  `not(f = 'x')`). Refused with `present` (`present: false` says it).
* Arrays (several values for the field): `equals`, `one_of`, `starts_with`, `contains`, `matches` hold when any value
  does; `not` holds when none does.
* One evaluator: `LocalCheck` holds exactly what the generated XPath tests, for every operator, field spelling and
  value case in "Fields and values"; the parity suite pins it.

**Rules** (`generation/EventRule`): `catch_all: true` marks the rule for uncatalogued records (last; no conditions, or
a line format's, only conditions on the variant field; never a drop); the generator logs `Caught by` from it, never
by inference.

**The catalogue** (the source notes' JSON block, keys `event_types`, `catch_all`, `scope`, replacing `events`,
`kind_fields`, `whole_kind`, `pending`, `proposed`, `dropped`, `amended`, `rejected`, `shown`, `samples`; beside them
the confirmation in progress, `confirming`: the set last shown and when, a set the user amended, the streams checked):

```json
{
  "event_types": [
    {
      "type_id": "Update-Password",
      "title": "Password change",
      "description": "An operator changed another operator's password",
      "event_detail": "Update", "action": "...", "success": "...",
      "actor": "event.userid", "affected": "event.target", "affected_as": "User/Id",
      "recognised_by": [
        {"when": [{"field": "event.logger_name", "equals": "com.pega...SecurityEventLogger"},
                  {"field": "event.eventType", "equals": "Password change"}],
         "names": []}
      ],
      "drop": false,
      "basis": "draft | agent_knowledge | documentation | user_confirmed",
      "confidence": "high | medium | low",
      "one_type_because": null,
      "status": "proposed | confirmed"
    }
  ],
  "catch_all": {"status": "proposed | confirmed", "allow_unknown": "<the user's reason>"},
  "scope": {"source_type_field": "event>log_type", "source_types": ["Integration"]}
}
```

`recognised_by` empty only for a sole event type (every record). `basis: draft` is the seed's, never confirmed as the
user's without the user's form (confirmed, it becomes `user_confirmed`; documentation's and the agent's keep theirs).
Order in the list is the catalogue's order (the tool keeps it more specific first). The catch-all may also hold its own
translation, read back from a hand-written last rule that writes a real event.

**The check** (pure, `tools/catalogue/CatalogueCheck`; input the catalogue and the scope's records as processing
reads them; output JSON):

```json
{
  "counts": {"Update-Password": {"records": 12, "by_way": [12]}},
  "overlaps": [{"record": 17, "text": "...", "type_ids": ["A", "B"],
                "telling_fields": [{"field": "event.eventType", "A": ["x"], "B": ["y"]}]}],
  "uncatalogued": {"records": 9, "shapes": [{"signature": "...", "records": 9, "examples": ["..."]}]},
  "unparsed": {"records": 2, "why": ["event: Invalid \\uXXXX escape at 99996"]},
  "several": [{"type_id": "X", "by_field": {"field": "event.eventType", "values": {"a": 3, "b": 4}},
               "shapes": [], "blocking": true}],
  "not_checked": [{"type_id": "X", "way": 0, "problem": "..."}],
  "problems": [{"type_id": "X", "way": 0, "problem": "..."}],
  "order": ["A", "B"]
}
```

**The tool** `catalogue_event_types` (replacing `classify_kinds`):

* `build` (required), `source`, `stream_ids` (else as "The records the catalogue is of"), `splitter` (else the
  build's saved one), `reading` (for a source with no mapping yet).
* No proposals: lists the evidence (`fields`, `shapes`, `examples`, `seed`) and the catalogue so far with its check.
* `proposals: [{"op": "add | change | remove", "type_id": "...", ...the entry's keys}]`: applied by TypeId, then
  checked; refused proposals say why (`refused`); the result is the check (compact; the full listing saved to the
  workspace, `listing`) with the next set's `table`.
* `confirm: true`: puts the next set to the user (shown first, then its form; the high-confidence, then the medium,
  then the low, a set each, each a summary), then the catch-all; `answered: true` with it puts a set the user wrote a
  question in the form of to them again as it is.
* `explain: [TypeIds or action elements]` (2026-11-20), alone: what the user asked about, for the agent to answer in
  the chat (`status: explained`, `event_types`, `groups`, `uncatalogued_records`); changes nothing.
* An event type's optional `doubt` (2026-11-20): why the agent is unsure of it, said among those worth a look; left
  out of the JSON when not given. `status: needs_review` with a `review_id` where no form can be
  shown, confirmed by `reviewed=<review_id>`.
* `catch_all: {"allow_unknown": "..."}` with confirm: the catch-all's agreement.
* Results: `status` (`listed`, `checked`, `needs_showing`, `needs_confirmation`, `needs_review`, `confirmed`),
  `catalogue` (compact, in every result), `check`, `evidence`, `since_promoted`, `next` (`step: catalogue`).

**Code homes**: model and check in `stroom-ai-impl` `stroom.ai.impl.tools.catalogue` (`Catalogue`, `EventType`, `Way`,
`CatalogueCheck`, `CatalogueValidation`, `CatalogueSample`, `CatalogueSeed`, `CatalogueOrder`, `TellingFields`,
`TypeIds`, `CatalogueKept`, `CatalogueDiff`, `CatalogueFromMapping`, `CaughtShapes`); the evaluator in
`tools/draft/LocalCheck` (and its helpers); the translation in `tools/draft/CatalogueTranslation`; the tool in
`stroom-mcp-impl` `tools/CatalogueEventTypesTool` (with `CatalogueEvidence`, `CatalogueProposals`, `CatalogueTables`,
`CatalogueNotes`, `ConfirmedEventTypes`).

#### Phases (all done, 2026-11-19)

0. **Test plan**: eval references rewritten to the design (Verb-Object TypeIds, the vendor's code as Data, a
   Description on every event), each case's reference catalogue derived from its reference mapping and confirmed
   through the tool (68f4e4677a, 96555d870f); `EvalScore` scores TypeIds, Unknown events, Descriptions and the
   catalogue's checks from the source notes (5dfbae6439).
1. **Model**: conditions gain `starts_with`, `contains` and `not`, generated, read back and said in words
   (b2502b59be); rules gain the `catch_all` flag (b3a1503039); one evaluator with parity tests, flat dotted keys in
   brackets, records read as processing cuts them (b55c63e950); the event type model, pure validations, TypeId default
   and order (6a1589e904); the contract settled with the core (c560bc99ac); splitter values decoded in conditions
   (1154c20fbe); JSON array fields item by item (6266977c13).
2. **Check engine**: counts, overlaps with telling fields, uncatalogued records by shape, unparsed held values,
   may-be-several, record-based problems (missing fields, regex time budget, long values, the string cut, a line
   format's sole event type), order (8ebb8dd78c); JSON lines holding arrays of objects read as lines (4ba177df9d);
   conditions it can't evaluate listed as `not_checked`, the catch-all's `allow_unknown`, a one-rule draft seeding a
   sole event type (6c26d36f6a).
3. **The tool**: `catalogue_event_types` replaces classify_kinds (evidence, proposals by TypeId checked against every
   record, the catalogue in the source notes, confirmed a set at a time then the catch-all; plan step `catalogue`;
   record_source_notes keeps fields and documents; guides and hints renamed) (bbd98947a5); what changed since the
   promoted catalogue, the notes' catalogue written in one place (64239b3f0a); the seed never by the source type
   field, `affected_as` to its leaf, the regex guard over values processing cuts (637f35eb74); a build on an existing
   feed read through its survey's streams (543cc9118a); an own-sample build's unreadable survey lets cataloguing go on
   (a14cccf56d); records read as the build's latest mapping reads them, the `reading` argument (lane H).
4. **Translation**: the seed from the draft's rules (41306da213); translation from the catalogue (eec88e90f6); a
   catch-all after a sole event type left out (e0c9fd05e0); variants placed by the records a way recognises, repeated
   groups' item conditions (76f6a7dc33); a field another type tests for its code still Data (b69b3e1052); the draft
   waits for the catalogue's confirmation (62ff8b4b35); the contract settled with the check and translation lanes
   (165c3bcac8); line formats' catch-alls flagged (8d83bc5ce7); a draft before any catalogue flags its last rule
   catch_all (lane H).
5. **Build-time checks and the lifecycle**: confirmed event types kept by the records rules take, dropped types kept
   dropped, `for_each` said not checked (590cff70c0); a source type group's save given no name kept for `build/<group>`, so an answer to one review is remembered and the next doesn't loop (lane H);
   review_coverage's caught records grouped by shape and proposed (c2fb8d6142); the promoted notes carried into a next
   version, `CatalogueDiff` (d341b1a1ca); hand edits read back, a hand-written catch-all with its own translation
   (30d2bdb690).
6. **Tests and docs**: e2e suites rewritten and added (`TestE2eCatalogueEventTypes` 3b01a0a2ee, `TestE2ePegaEventTypes`
   and `TestE2eHeldEventTypes` f27c8debbb, `TestE2eConditionParityProcessed` ef5b274045, `TestE2eCatalogueLifecycle`
   2c04aa3091, `TestE2eCatalogueScale` bfa2affa38, two line formats, documentation and the form put aside ed33847005,
   one `cataloguedAsSeeded` helper 215efea84e; brought to the design 637f35eb74, 543cc9118a); goldens regenerated
   (4058d6f9b9, 4fe0428104); TOOLS.md, DESIGN.md and the guides in these words.
7. **Eval cases**: 66 to 70 (Pega loggers, flat and nested keys, 300 documented codes, array membership,
   uncatalogued records) (90ade0a553). The Haiku run over the rescored and new cases isn't recorded in these
   commits.

**Settled during the build** (where the build changed the proposal):

* High-confidence event types are one set for the whole build (a build is one source type group), not one per group.
* A seeded type is evidence only, never in the catalogue until the agent adds it.
* The table is shown before its form (`needs_showing`), and shown again when more than 90 seconds old. Only
  `confirm=true`'s result carries it: a proposals (check) result carries none, only what the agent judges the
  catalogue by (counts, problems, typing, the listing's path) (decided by the user 2026-11-23: in chats 187 to 189,
  qwen read the check's table from its result file and showed it restyled, then the confirmation's was shown too).
* A condition the check can't evaluate is `not_checked`, not refused.
* The catch-all carries `allow_unknown`; a line format's catch-all is flagged with its variant condition alone; a
  catch-all after a sole event type is left out.
* The vendor's code as Data sits under the action element, named after the field's last segment.
* A draft before any catalogue (or before its first event type) keeps its own rules, the last flagged `catch_all`;
  with a catalogue still to confirm it refuses (an empty one's catch-all held it in eval case 112: the catalogue
  said to draft with `long_values=whole`, and the user was asked to keep every record as Unknown). The save still
  waits for the catch-all.
* Records are read as the given `reading`, else the build's latest mapping, else a reading an earlier call gave,
  else the draft's own; `reading` takes a mapping's reading keys only, `for_each` among them (each item a record).
* `rebuild_mapping` reads back hand edits of a generated translation; a wholly hand-written XSLT is not read.
* A draft before any catalogue keeps its rule for the rest named `other` (TypeId `Other`), flagged `catch_all`.

#### Decided (user, 2026-11-19)

The output is a catalogue of event types; one familiar set of words for the user (source type, event type, record,
recognised by). Overlaps between event types in the sample refused, catalogue order the processing fallback; a
confirmed catch-all always (not an event type); Description from the record's message, else the vendor
documentation, else the agent's fixed text; conditions an AND with NOT, `starts_with` and `contains`, no OR across
fields; a regex guard; Verb-Object TypeId for every source, the vendor's code as Data (every tested field but the
source type field); nothing migrated; the tool renamed; the draft's rules offered as a seed; the lifecycle after the
first build in scope; eval cases rescored and run on Haiku. A sole event type may be recognised by every record;
types told apart only by the source type field are told by their records' shape instead; a hand-written catch-all
writing a real event is read back as the catch-all; the eval user decides the catalogue form.

#### Decided (user, 2026-11-20, after the Haiku runs)

Large drafts outlined for clients outside Stroom; the draft reads per item where the catalogue does; a declined
catch-all is asked about in the chat and the build waits for it; a lost vendor's code warned of, not refused; a feed
names its event fields one way (for now: no per-way fields); a promoted catalogue carried in before copy_pipeline; a
description optional; an `equals` or `one_of` on values unique to their records refused with a pattern suggested; a
list of values written one Data a value; the reading an earlier call gave wins over the latest mapping's.

### Drops: one definition (shelved 2026-11-26)

Shelved by the user (2026-11-26) in favour of targeted fixes of the audit's findings; kept as the plan to return to
if drops drift apart again. Nothing here is built. **Why.** In user testing (2026-11-26, an aggregated JSON
feed whose `event` held JSON) dropping Tomcat's operational records took several turns. The catalogue refused the
drop rule, as `event` is cut at stringTruncateLength (10,000) on long records and its keys can't be read there. The
catch-all form looped (fixed in 81c610b97d and f170575997). A hand-written `drop_when` "didn't fire": a positive
condition on a key inside the cut held JSON is false in Stroom and a negated one is true, so long security records
were dropped. A `drop: true` rule was then told "use drop_when" (fixed in 08a8125fdc). The rules had to be put in
order by hand (fixed in 8b657e66b6). Those fixes treated symptoms. The cause is that a drop can be defined in three
places, each checked and counted its own way. An edge-case audit (2026-11-26) proved four disagreements with failing
tests (`AuditCatalogueCounts`, `AuditCatalogueTables`, `AuditJsonParity`), which become this work's regression tests.

#### Today

| Where a drop is defined | Written by | Checked and counted by | Records read | A condition it can't evaluate |
| --- | --- | --- | --- | --- |
| **Catalogue drop rule**: an event type with `drop: true`, a plain label (`TypeIds.dropProblem`) | `catalogue_event_types` (the user's word only, `CatalogueValidation`), `CatalogueSeed` (from a draft's `drop: true` rule), `CatalogueFromMapping` (from `drop_when` entries with the catalogue's reason) | `CatalogueCheck` (counts, overlaps, `cutProblem` refuses a condition the cut changes); `CatalogueSummary`/`CatalogueCatchAll` ("Drop rules (not translated)"); `ConfirmedEventTypes.undropped` at build | As processing reads them (cut, `RecordIndex`) | Recognises nothing (`way()`), listed as `not_checked` |
| **`drop_when`** | `CatalogueTranslation` from each dropped type's ways (reason `SourceNotes.DROPPED_REASON + ": " + typeId`); `VariantDrafts.headed` (a splitter's header line); the agent by hand (`build_translation_xslt` `mapping=`/`changes=`: `MappingChanges` replaces the key whole; the guides suggest it for malformed lines and empty records) | `CatalogueCheck.Drafted.dropsOf` (all but the catalogue's, the draft's and the latest mapping's, `withDropsOf`, `CatalogueEventTypesTool.check`), only over **uncatalogued** records (`droppedByMapping`); `CatalogueTranslation`'s `ownDrops` by `WayCheck`; `MappingSampleCheck` by `LocalCheck.ruleOf`; `CutHeldDrops` | Check: cut. `WayCheck` and `ruleOf`: whole | Check: drops nothing. `WayCheck`: holds, so drops. `ruleOf`: null, not checked |
| **Events rule `drop: true`** (`EventRule.drop`) | The agent by hand; `MappingRebuild` reading back a branch that writes no Event; kept by `CatalogueTranslation.keptDropRules` ahead of the catch-all (742c0c7bc1) | As `drop_when`, plus `ConfirmedEventTypes.drops` and `CatalogueKept`; `KeptRuleNames` skips it | As above | As above |

The generator writes every `drop_when` entry first, as `EventRule`s named `drop: <reason>` (`XsltGenerator`
2339-2342). `drop: true` rules stay where they are among the events rules. Processing therefore drops before it
recognises any event type. The checks do not:

* `droppedByMapping` is ANDed with the uncatalogued records, so an event type's count includes the records the
  mapping's own drops remove first. That was suspected and is confirmed by the code.
* The catch-all form counts the latest mapping's own drops (`withDropsOf`). A fresh draft does not carry them over:
  `SourceNotes.withExistingRules` passes only `events` on for naming, `KeptRuleNames.existingRules` skips
  `drop: true`, and `CatalogueTranslation` keeps only the fresh draft's own `drop_when` and `drop: true` rules. Also
  suspected, also confirmed.
* `CatalogueFromMapping` reads back a `drop_when` entry only if it carries the catalogue's reason. Its own copy of the
  prefix (`DROPPED`) duplicates `SourceNotes.DROPPED_REASON`. A `drop: true` rule, or any other `drop_when` entry, is
  reported as `not_read`.
* `set_shape_handling` (`handling: drop` in the survey doc) is a fourth record of the same intent. It writes no rule;
  its guide text says "`drop_when` is how the mapping carries it out", which leaves the agent to write it by hand.

#### The target

**One definition.** In a catalogued build, a record is dropped only by a **drop rule** in the catalogue. The
mapping's `drop_when` holds two kinds of entry and nothing else:

1. **Format drops**: records that only exist because of how the data is read, which the draft writes itself (today
   only `VariantDrafts.headed`). They get a reserved reason prefix (`SourceNotes.FORMAT_REASON`, "the format: ..."),
   come first, and are never read back into the catalogue. The proposal said "always generated from the catalogue";
   that does not hold here. A header line is not something the user chose to drop, and it has to stay with the
   splitter that produces it.
2. **Catalogue drops**: one entry per way a drop rule is recognised, in catalogue order. Each has the reason
   `SourceNotes.DROPPED_REASON + ": " + <label>`, and `CatalogueFromMapping` uses that same constant. The label is
   the stable key. A drop rule writes no template (`XsltGenerator` names templates only for rules that write an
   event), so `KeptRuleNames` has nothing to keep for it. KeptRuleNames still names only the event rules, and a
   migrated `drop: true` rule's name survives only as its label (below).

No events rule carries `drop: true` in a catalogued build. `CatalogueTranslation` stops carrying the draft's own
drops (`keptDropRules`, and copying non-format `drop_when` entries). Those reach the catalogue through read-back
instead.

**One evaluator.** A new class, `DropVerdicts` (stroom-ai-impl `draft`, beside `CheckedRecords` and `CutHeldDrops`).
It takes the drop rules in processing order (format drops, then catalogue drops) and a tri-state source of condition
verdicts. Two sources implement that: `RecordIndex.holdsAt` for the catalogue check, and `CheckedRecords.holds` for
the build. Both already return null for "can't tell". For each record it returns one verdict:

* **dropped**, by the first rule all of whose conditions hold;
* **kept**: every rule has a condition that fails;
* **unknown**, at the first rule that has no failing condition but has one it can't evaluate (an `xpath`,
  `in_dictionary`, a record-scope field, a field an extraction gives). One verdict, said one way everywhere: "may be
  dropped by <label>: its condition on <field> can't be checked here".

Records are read **as processing reads them**: cut at `LongValues.cutLength`, the build's choice. When a whole
reading exists (JSON input with strings past the cut, as `CatalogueSample.whole`), `DropVerdicts` also returns the
records whose verdict the cut changes, whether the field is top level or inside held JSON. That gives one cut warning
in place of `CutHeldDrops` and the drop wording of `CatalogueCheck.cutProblem`. `cutProblem` stays for event types.
`WayCheck` keeps treating a condition it can't evaluate as holding, but only for placing ways (variants, the draft
rule whose fields a way starts from). Its javadoc should say it never counts.

**Processing order in every count.** `CatalogueCheck.Run` works out the drop verdicts first and removes the dropped
records from every event type's records (`byType`). An event type whose ways recognise records a format drop takes
has that said in its row. Records with an unknown drop verdict stay in the type's count and are said as
`may_be_dropped`. The same tri-state applies to an event type's own ways: a way with a condition the check can't
evaluate counts its records as `may_be`, not 0, so it is never called "not in the sample" (`AuditCatalogueTables`'s
third test). An overlap between a drop rule and an event type is still refused, and its text now says the drop rule
takes the record in processing. Records the catalogue's drop rules take are counted where they are today. The
catch-all's `dropped_by_mapping` counts format drops only. `CatalogueOrder`'s doc says catalogue order is processing's
fallback; it should add that drop rules always come first.

**One count.** `draft_translation_mapping` no longer counts with `WayCheck`. Its `uncatalogued`, `dropped` and notes
come from the check's counting pass (`CatalogueCheck` without placements or problems), run over the records
`CatalogueReading` reads, the same records and cut as the catch-all form. The cost is one reading of the scope's
records per draft. That is the only way the draft and the form can't drift apart again.

#### Each tool after

| Tool | After |
| --- | --- |
| `catalogue_event_types` | The only place a drop is defined. Counts in processing order, with `may_be_dropped`/`may_be` from `DropVerdicts`. `withDropsOf` goes; the latest mapping's own drops are read back instead (Migration). A drop rule whose verdict the cut changes is still refused, with the cut field and both fixes (`long_values=whole`, or a field outside the held one). A drop label equal to `Unknown` or "Uncatalogued records", ignoring case, is refused (`TypeIds.dropProblem`). `CatalogueTables.recordsOf` keys the catch-all where no label can. |
| `draft_translation_mapping` | Writes `drop_when` from the catalogue plus the format drops, with no `drop: true` rules. Its counts are the check's. Its notes name each drop rule by label with its count and `may_be_dropped`. |
| `build_translation_xslt` (`mapping=`, `changes=`) | For a catalogued build it refuses a `drop_when` entry that is neither a format drop nor a catalogue drop as derived (a changed condition included), and any events rule with `drop: true`. The refusal says: "Records are left untranslated by drop rules in the build's catalogue, so every count and the catch-all agree: propose one with catalogue_event_types (op: add, drop: true, a short label as type_id, recognised_by; on the user's word), then draft_translation_mapping." The `sample:` warnings take the cut warning from `DropVerdicts` (G2-1). `ConfirmedEventTypes.undropped` stays as the guard against a hand-edited XSLT. |
| `rebuild_mapping` | A branch writing no Event is still read as `drop: true` (`MappingRebuild`), and `CatalogueFromMapping` reads it back as a proposed drop rule (Migration), not `not_read`. |
| `set_shape_handling` | Unchanged in the survey. For a catalogued build, its `next` names a `catalogue_event_types` drop proposal for those shapes, not `drop_when`. A shape signature isn't a condition, so it can't make the rule itself. |
| `review_coverage` | Unchanged. Drops log nothing in processing, so it can't count them, and the counts stay the sample's. |
| Guides | `mapping.md`'s `drop_when` and `drop: true` rows, `xslt.md`'s `drop_when` bullet, `json-input.md` (empty records) and `data-splitter.md` (malformed lines) each say in one line: in a catalogued build a drop is a catalogue drop rule, and the mapping's `drop_when` is written from it. A fact, not steps. TOOLS.md follows. `server-instructions.md` doesn't change, and no tool description grows. The refusal text carries the redirect. |

#### Migration

* **A kept mapping's own drops** are read back into the catalogue on the next `catalogue_event_types` call or
  `draft_translation_mapping` of the build. That means each `drop_when` entry that isn't a format or catalogue drop,
  and each `drop: true` rule, taken from the build's latest mapping, or from a promoted one carried into a next
  version. Each becomes a drop rule with `status: proposed` and a new `basis: kept_mapping`. `CatalogueValidation`
  accepts that basis for a drop while it is proposed; the agent's own proposals still need the user's word. The
  label comes from the reason or rule name (`TypeIds.defaultDropLabel`), and `doubt` says "read back from the
  translation's own drop rule '<name>'". Conditions already in the catalogue are not read again. The conditions read
  back are recorded in the source notes, so a drop the user declined is never read back again from a mapping not yet
  redrafted.
* **Until it is confirmed, it keeps dropping.** It is derived into `drop_when` like any drop rule, so processing
  doesn't change silently between drafts, which is today's second suspected fault. The set's "Drop rules (not
  translated)" section lists it as worth a look. Confirming it turns its basis to `user_confirmed`. If the user
  says to translate those records, it is removed, and the records go to their event types or the catch-all.
* **A `drop: true` events rule** in a kept mapping becomes a `drop_when` entry on the next draft. The XSLT's comment
  and the documentation then give its label instead of its rule name. That is an ordinary regenerate with no
  template renamed.
* **A read-back drop that overlaps an event type** is shown as an overlap with telling fields, and the catalogue is
  refused until it is settled. That is processing's truth: today processing drops those records while the event
  type counts them.
* **Builds without a catalogue** keep today's behaviour. The draft writes format drops only and says the source is
  to be catalogued. The agent adds `drop_when` entries or `drop: true` rules through `build_translation_xslt`
  (`MappingChanges`; new rules go before the catch-all), with no redirect. `MappingSampleCheck` takes rules by
  `LocalCheck.ruleOf` on records read whole. A build with no build id (a chat XSLT) behaves the same way. One change
  here departs from the proposal: the cut warning comes from `DropVerdicts`, so G2-1 is fixed for these builds too.
  When such a build is catalogued, its drops are read back as above.

#### Findings resolved

| Finding | Resolved by |
| --- | --- |
| G3-2: a mapping drop rule with a condition it can't evaluate; the check drops nothing, the translation drops | One evaluator: "unknown" in both, said as `may_be_dropped`; the draft's counts are the check's |
| G3-7: a mapping drop rule past the cut; the check reads cut, the translation whole | Both read cut (`LongValues.cutLength`); the cut warning names the changed records |
| G2-1: `CutHeldDrops` warns only of keys inside held JSON | `DropVerdicts` compares cut and whole readings of any field |
| G3-9: a drop rule labelled "Unknown" overwritten by the catch-all's count | Label refused; `recordsOf` keys the catch-all apart |
| Notes' Uncatalogued row counts mapping-dropped records as Unknown (`AuditCatalogueTables`, first test) | The row takes `uncatalogued().unknown()`, as the form does |
| Suspected: an event type's count includes records processing drops first | Processing order in `CatalogueCheck.Run` (confirmed in the code) |
| Suspected: the form counts the latest mapping's drops, a fresh draft loses them | Read-back makes them drop rules that keep dropping (confirmed in the code) |
| An event type with a condition it can't evaluate said not in the sample (`AuditCatalogueTables`, third; `AuditCatalogueCounts`, first) | The same tri-state for ways (`may_be`) |
| User: the catalogue refused the drop | Stays refused (the drop can't see long records), with the fix named; open question 4 |
| User: the catch-all form looped; "use drop_when"; ordering by hand | Fixed already (f170575997, 08a8125fdc, 8b657e66b6); with one definition, the agent is no longer sent between tools |
| User: `drop_when` "didn't fire", long security records dropped | No hand `drop_when` in a catalogued build; the catalogue checks the negated condition against the cut reading and says the long records drop |

`AuditCatalogueCounts`' fourth test (a record whose held JSON doesn't parse is left out of uncatalogued, though
processing writes it as Unknown) is next to this work, not part of it. The evaluator gives such a record "kept".
Whether the catch-all form should count it is for phase 1 to decide with its test.

#### Risks and open questions

1. **Hand-edited `drop_when` in a catalogued build: refuse, or allow with a warning?** Recommended: refuse with the
   redirect. A warning was the state this design replaces, and in testing warnings were acted on wrongly.
2. **What read-back asks the user.** Recommended: no question of its own. Read-back drops appear in the next set's
   drop rules section, "Read back from the translation: <label> (<when in words>), <n> records. Keep dropping, or
   translate them?", inside the existing form.
3. **Unknown drop verdicts: block or say?** Recommended: say, counted, never block. That matches `not_checked`
   (settled 2026-11-19); an `xpath` drop rule may be exactly right.
4. **A drop rule whose verdict the cut changes** stays refused, as in testing. Should the user be able to accept it
   (the long records then kept), or is raising the cut or another field the only way through?
5. **Aggregated feeds.** A build is one source type group, with one catalogue and one mapping per group. The common
   module carries no `drop_when` (`SourceTypeGroups` strips it), and one group's drop rules never touch another's.
   Dropping a whole source type is the registry's `dropped=`, not a drop rule (a condition on the source type field
   is refused). Confirm that this split is what the user expects.
6. **Malformed lines and empty records** (`json-input.md`, `data-splitter.md`). Under the catalogue, a bad JSON line
   is an unparsed record, and how `present: false` behaves inside held JSON that doesn't parse needs a test. Should
   these be format drops the draft writes once the user agrees, or catalogue drop rules?
7. **`set_shape_handling`**: should its `drop` seed catalogue proposals itself, or only point to them, as above?
8. **Cost**: the draft's counting pass reads the scope's records once more per draft. That is measured in phase 3.

#### Build order

Each phase is committed with its tests. The audit tests are moved in as regression tests, failing before and
passing after.

1. **`DropVerdicts` and processing order in the check.** Add the evaluator; `CatalogueCheck.Run` drops first and
   counts `may_be_dropped`/`may_be`. Tests: `TestDropVerdicts` (holds, fails, unknown, first rule wins, cut and whole
   on top-level and held JSON), `TestCatalogueCheck` (an event type's count without what a format drop takes),
   `AuditCatalogueTables`' three tests into `TestCatalogueTables` and `TestTypeIds` (G3-9).
2. **Build warnings.** `build_translation_xslt` takes the cut warning from `DropVerdicts`, for builds with and
   without a catalogue, and `CutHeldDrops` folds into it. Tests: `AuditJsonParity`'s
   `aDropRuleOnALongTopLevelStringIsWarnedOfAsOneOnHeldJsonIs` (G2-1) into `TestCutHeldDrops`' successor;
   `TestBuildTranslationXsltTool`.
3. **One count in the draft.** `draft_translation_mapping` reports the check's counts; `WayCheck` places only.
   Tests: `AuditCatalogueCounts`' first three (G3-2, G3-7) into `TestCatalogueTranslation`/`TestDraftTranslationMappingTool`;
   `TestDraftCases` goldens regenerated for the intended diffs only, with the whole stroom-ai-impl suite run.
4. **Derivation and redirect.** `SourceNotes.FORMAT_REASON`; one `DROPPED_REASON`; `keptDropRules` removed;
   `build_translation_xslt` refuses hand-added drops in a catalogued build. Tests: `TestCatalogueTranslation` (only
   format and catalogue drops written), `TestMappingChanges`/`TestBuildTranslationXsltTool` (refusal text; a
   no-catalogue build unchanged), `TestDraftMixedLines` (the header drop's reason).
5. **Read-back.** `basis: kept_mapping`; `CatalogueFromMapping` and the catalogue's read of the latest mapping;
   the source notes' record of what was read back; the set's drop rules section. Tests: `TestCatalogueFromMapping`
   (a `drop: true` rule and a plain `drop_when` read back as proposed; format drops not), `TestCatalogueEventTypesTool`
   (a declined read-back drop not read again; overlaps shown), `TestCatalogueSummary`; an e2e case from the testing
   above (JSON whose held `event` is cut, Tomcat's operational records dropped by a rule on a field outside it).
6. **Guides, TOOLS.md, this doc**: one line each, as in the table above. Then eval cases rerun on the user's say-so.

### Generation (built)

* `XsltGenerator` writes the XSLT from the mapping. `XsltReader` reads it back. Golden files fix both.
* **Style** (`XsltStyle`): the layout is mode templates per rule (an event type's way of being recognised; the
  default), named templates, or inline; names are snake_case by default; a conversion used by two or more elements becomes an `xsl:function`; a small
  value map is written inline. An AGENTS doc's XSLT style is read by the agent and passed as `style=`.
* **Rule markers** are processing instructions (`<?stroom-mcp-rule logon?>`) written into each event (2026-10-31),
  only by the XSLT generated for a documentation run (`markRules`), never by a saved XSLT.
  Stroom's stepping drops comments, and a literal comment in a template isn't copied to the output; a processing
  instruction survives both.
* **Record numbers.** `stroom:record-no()` is read once per record, into a variable. In processing it is empty for
  records after the location queue fills, which hid unmatched records from `review_coverage`. Stepping, at split 1,
  hid the fault.
* **Times** finer than a millisecond are cut, not rounded, so no event's time is moved on (2026-10-24).
* **Shared templates** are called in an element's place (`shared` entries); shared XSLTs' functions are imported and
  called (`functions`). The generator refuses a mapping that also maps anything below an element a shared template
  writes, as it would be written twice.
* **The compile check.** A generated XSLT is compiled as Stroom compiles it, before it is saved.

### Repeated groups (built)

An element written once per item, each holding its own fields, is a **group** (2026-11-12; asked for by the user
from a SEG mail gateway's `recipients="a@x,b@y"`, each recipient wanted as one `Send/Destination/User` with its own
`Id` and `Domain`, which `repeat` could not express). `repeat: true` stays as the shorthand for a list of strings.

```json
{"path": "EventDetail/Send/Destination/User", "for_each": {"split": "recipients", "on": ","}, "as": "recipient",
 "fields": [{"path": "Id", "item": true, "transform": "strip_domain"},
            {"path": "Domain", "item": true, "transform": "domain"}]}
```

* **Model:** a field entry with `for_each` (`FieldGroup`, `ItemSource`). Items come from `split` (a field's text on a
  literal separator, pieces trimmed, empty ones dropped), `array` (a JSON array, one object read as one item; an XML
  or Data Splitter element repeated) or `zip` (lists paired by position). A group field reads a key of its item
  (`field`, dotted for objects inside it; a zip's names), the item itself (`item: true`), an outer group's item
  (`item: "<as>"`) or the record (`scope: record`); anything else an entry does, but not `repeat`. Paths are relative
  to the group (a path given from Event is taken back to relative). The new keys are written only when set, so kept
  mappings, dumps and goldens are unchanged.
* **Checks:** the group's element is one the schema lets repeat; nothing else in the rule maps below it; a field
  given from Event outside it, a key of a split's piece, an item name no enclosing group has, and a zip read whole
  are refused when the mapping is read. Groups nest **16 deep at most** (`FieldGroup.MAX_DEPTH`), which bounds every
  walk of the mapping (parse, validation, leaves, docs).
* **XSLT:** each group is an `xsl:for-each` over its items, the item held in a variable named after `as`; nested
  groups are nested loops, as deep as the mapping nests them, never a template recursing over the input. A split is
  `tokenize(..., 'q')` (literal, no regex over the whole value), each piece trimmed by a short regex. Item reads are
  written in place; record reads inside a loop stay variables declared outside it (`justInTime` never moves a
  variable into a loop it isn't in). A zip whose lists differ in length is logged (`stroom:log('ERROR', ...)`, the
  lists' lengths and the record's number) and the rule's Event is not written. A Data group writes `<Data
  Name="recipient">` per item, its Data inside, as `data_parent`'s container.
* **Docs:** a row per field of a group (`FieldGroup.leaves`), its source naming the items (`the recipient (strip_domain);
  for each recipient (each of `recipients` split on ',')`), nested groups the chain.
* **Draft** (`ListFields`, first level only, format-level): a plain Data entry whose values are mostly lists (`,` or
  `;`, found with `indexOf`; at most 50 pieces a value and 200 values looked at; each piece tested alone with short
  anchored patterns: mail, IPv4, integer, name/id/host token, all one kind) becomes a Data group splitting it, an
  inner Data per piece; a JSON key holding arrays of objects becomes an array Data group, a Data per scalar key (a key
  holding an array is left out, as read whole its values would run together), but a name/value list, which is a
  Data per pair (Name/value lists, below). Deeper levels stay as they were.
* **Index plans** (`GroupedFields`, applied by `draft_index_mapping` from the mapping kept with the translation that
  wrote the Events): two or more planned fields read from one group's element become, in Elasticsearch, one `object`
  field (not `nested`) whose description says a query on two of an item's fields can match values from different
  items; in Lucene (or Elasticsearch with flat names) fields of several values, saying the pairing is lost. Only the
  outermost group is an object, on the draft and the `changes=` amend path alike (built 2026-11-13: a field added
  later joins its group's object).
* `rebuild_mapping` (`XsltReader`) reads a group's loop in the generator's shape back into a group entry (split,
  array or zip, `as`, item and record reads, nested to the depth cap; built 2026-11-13); a loop of any other shape,
  or a field reading two items, is reported as not read, never guessed. With the mapping lost, `as` comes back in
  the generator's naming style.

### Name/value lists (built 2026-11-23)

A JSON array whose items are settings, each a name and its value (`event.Parameters: [{"Name": "From", "Value":
"..."}, ...]`), is not a list of things the schema has an element for: chat 187 (qwen) typed each pair as a
`View/Object` (Name the pair's name, Description its value) and `Create/Criteria`, schema-valid and wrong, as the
typing check offered a for_each group for it and the hint said a field the schema "has a home for" belongs in a
placement. Decided by the user:

* **Detection by shape** (`NameValueLists`, sample package, used by the catalogue's check, the catalogue's
  translation and the draft; no key names): every item an object of two keys; over the sample at least 2 lists hold
  items; the name key's values are text, distinct within each list (one pair per name), mostly words or identifiers
  (a letter, two characters at least: not a number or a one-letter code), at most half as many distinct as there are
  items, and fewer distinct than the values; and the values vary by name (some name with two values, or some value
  under two names: two keys naming one thing, a user's address and display name, are one to one). Where both keys
  qualify, the one with fewer distinct values is the name, else the first. A list whose items share only the name's
  key, each holding its value under a key of its own kind (`{"name": "IS_ADMIN", "boolValue": true}`,
  `{"name": "GROUPS", "multiValue": ["a", "b"]}`), is one too (its value key `*`), each value a scalar or a list of
  scalars. Pinned by the azure-audit samples: OperationProperties, Parameters, ExtendedProperties and
  DeviceProperties are; Actor and Target (`{ID, Type}`, Type a numeric code), Body.Mentions (users) and
  Folders.FolderItems (things, both keys all distinct) aren't. A three-key item (a name with its old and new values)
  is never one (separate follow-up).
* **Pair form** (`ListPair`, a mapping entry's `pair`): `{list, name, name_key, value_key}` reads one pair's value
  (as the xpath `<list>/*[*[@key=K] = 'N']/*[@key=V]`, held in the entry's xpath, so every reader of xpaths sees it;
  `value_key: "*"` reads the item's one other key, a list's values joined with `, `); without `name`, at a path ending
  Data, it is a Data per pair (`<xsl:for-each>` over the pairs with a name and a value, each `<Data Name=<its name>
  Value=<its value>>`), but the pairs the event's other entries (its rule's and the common ones) read by `pair` from
  the same list (`TranslationMapping.withListPairsExcepted`): each pair written once, a Data entry reading one by name
  keeping it as Data too (how `also_data` is written for a pair). JSON input only (the records' own lists, not JSON
  held in a field); in groups refused. The mapping keeps the pair form (`toJson` writes `pair`, not its xpath).
  Why a pair form, not `data_name_field` on a Data group: a Data group writes a container per item, and a per-pair
  Data needs both its Name and Value from the item and the placed pairs left out, which one entry says and checks.
* **Placements** take `{path, pair: {list, name}}`: the check (`PlacementCheck`) refuses a pair for another input, a
  list no record has, one that isn't a name/value list, keys that aren't the items', or a name no pair has (naming
  the names it has), fills in the keys, and checks the pair's values as a field's; a sample too small to tell the
  list by shape (a list or two) reads it as the pair's name says (`NameValueLists.forPair`: two-key items, the key
  holding that name its name key), and an event type with no sampled record has only the pair's form checked (eval
  case 60's scope holds no inbox rule, its catalogue's pair kept from case 56); a `for_each` group over a
  name/value list is refused with the pair form suggested, as is the list placed at a leaf.
* **Typing check**: `to_account.arrays` (`could_type.arrays` before 2026-12-02) lists a name/value list apart, `<list>: a name/value list; names: Name (198),
  From (40), … N more` (items holding each name in the type's records, at most 10; names the type's placements read
  left out), the group suggestion kept for arrays of things only.
* **Draft**: `draft_translation_mapping` (`ListFields`) writes a name/value list's Data as a Data per pair under the
  rule's action element, with a note naming the lists and their names (capped) and the pair form, for the agent to
  place those whose names mean an element. A catalogue placement by pair becomes the rule's entry with its keys
  (`CatalogueTranslation`); the list's Data per pair stays and leaves it out.
* **Wording**: one test everywhere, "the element that means it", never "a home for": the hint (`SHOULD_BE_TYPED`),
  the typing note, the example, the mapping guide, adding "never put a value in an element that means something else
  (e.g. a setting's value in a Description)".
* **Eval**: a typed entry's `not_typed` (`EvalScore`) lists texts no element outside Data may hold, cases 56 and 61
  naming the pair names of OperationProperties and Parameters; their references read the lists by the pair form.

### Mermaid.js for Documentation docs (future, 2026-11-23)

Not planned now (user, 2026-11-23); recorded for a later, non-AI change by the Stroom developers.

* **Documentation docs**: their preview (`MarkdownPreviewPresenter`) renders in its own iframe,
  `ui/markdown-preview.html`, which already loads a vendored library (Prism, `ui/script/prismjs`). Mermaid would be
  vendored the same way (`ui/script/mermaid/`, loaded only when a page has a ```` ```mermaid ```` block),
  `markdown-preview.js` calling `mermaid.run()` after conversion, with Stroom's light/dark theme passed in. About a
  day, mostly testing. Shared, non-AI code.
* **The chat stays on our own renderer** (gantt only, `bee42f4fa2`): it draws only what the tools write and carries no
  third-party code. The chat renders inline in the GWT page, so Mermaid there would mean loading it into the whole UI
  or a sandboxed iframe per diagram. `gantt_chart` already writes standard Mermaid, so switching later changes only
  the drawing.
* **If Mermaid comes to the chat: one sandboxed iframe per diagram** (user, 2026-11-23), not the whole chat in an
  iframe. The chat stays inline as now (its forms, "Review and apply" and other buttons, links into Stroom, streaming
  and selection unchanged); each diagram is drawn in its own `<iframe sandbox="allow-scripts">` (no
  `allow-same-origin`, so an opaque origin with no access to Stroom's page, session or API), its content by `srcdoc`
  with its own strict CSP (no network), Mermaid loaded inside it, and a single `postMessage` back with its height,
  which the parent checks and treats as untrusted. Diagrams have no buttons, so nothing more crosses. The whole chat
  in an iframe was weighed and declined: containment for a sanitiser gap, but every interactive part would need a
  message bridge, and streaming, sizing, theme, focus, selection and find get harder.
* **Costs to weigh**: a bundle of a few megabytes shipped with every release; a third-party renderer of untrusted text
  in a security product (strict security level, a pinned version, its advisories tracked); AGENTS.md's rule against
  new external dependencies (approval needed, MIT licence noted). Stroom's default CSP (`'self'`, `'unsafe-eval'`)
  already allows it; vendored, so offline sites are fine.

### HTML bodies to plain text (future, 2026-11-23)

Not built: written up for a later addition, at the product owner's request (2026-11-23), after the Microsoft 365
messaging samples (an e-mail's `event.Item.Body.Content`, a Teams message's `event.Body.Content`) were kept whole as
HTML. Today nothing gives a message body's plain text: the transforms (`lower`, `upper`, `trim`, `strip_domain`,
`domain`, `digits`, `unescape_quotes`, `unescape_backslashes`, `strip_control`, `clean`) leave tags and entities as
they are (`clean` drops control characters and normalises whitespace only); `HeldMarkup` only keeps such a value
whole rather than field-mapping it; Saxon HE's `parse-xml()` reads only well-formed XML, which mail HTML seldom is
(`<br>`, `&nbsp;`, unclosed `<p>`), `saxon:parse-html` is in Saxon's paid editions only, and Stroom has no HTML parser
element.

A possible `html_text` transform, plain XPath/XSLT so it runs in any Stroom, format-level knowledge of HTML only:

1. Drop `<head>`, `<style>` and `<script>` blocks whole, and comments.
2. Turn block ends (`<br>`, `</p>`, `</div>`, `</li>`, `</tr>`, `</h1>`..`</h6>`) into line breaks.
3. Remove every other tag.
4. Decode the common named entities (`&amp; &lt; &gt; &quot; &apos; &nbsp;`) and numeric ones (`&#233;`, `&#x41;`).
5. Collapse runs of spaces and of blank lines.

It is not an HTML parser: fine for mail and chat bodies, but odd markup can leave fragments (a `>` inside an
attribute value), and a table becomes its cells a line each. Questions to settle before building it:

- **Where the text goes**: the element that means the body (`Send/Payload/Email/Content`, `GroupChat/Content`), with
  the HTML kept beside it as Data, dropped, or the text only.
- **Who asks for it**: the draft suggesting it where `HeldMarkup` recognises HTML (a content-type field, the HTML
  vocabulary), or only when the model or the user asks.
- **Length**: a body is cut at the JSON parser's `stringTruncateLength` (10,000 characters) before the translation
  sees it; its text is usually far shorter than its HTML, so the cut might better follow the conversion (a parser
  setting kept higher, the text cut instead).

### Old/new property-change lists (built 2026-11-23)

The follow-up of name/value lists: a JSON array whose items each give a property's name, its old value and its new
value, Microsoft 365's `ModifiedProperties: [{"Name": "DisplayName", "OldValue": "Sam T", "NewValue": "Sam
Taylor"}]` and Graph's `targetResources: [{id, type, modifiedProperties: [{displayName, oldValue, newValue}]}]`
(values JSON text: `"[\"Sam T\"]"`, `"[true]"`, `"[]"`). Decided by the user:

* **Detection by shape** (`NameValueLists.changes`, beside `detect`, no key names): every item an object of the same
  three keys, each text, a number, a boolean, null or a list of scalars; over the sample at least 2 lists hold items;
  one key the name by the name/value list's tests (text in every item, unique per list, words not codes, recurring;
  of two that pass the one with fewer values, else the first); the other two one property's values before and after:
  a value under both keys somewhere (a setting turned on and off, a title changed twice), else some item holding one
  without the other (a property set or cleared) and, where both hold a value, most items' two of one shape (runs of
  letters and digits each `x`: `Sam T` and `Sam Taylor` are `x x`, a GUID and a display name differ). Entities of
  three keys (`{UPN, DisplayName, Role}`, `{Type, ID, Name}`, `{id, type, displayName}` with names now and then
  null) show neither and aren't (tests with those shapes).
* **Which key is old: the user's answer, else key order** (decided by the user 2026-11-23, after the first build
  took key order alone: Microsoft 365 writes `NewValue` before `OldValue`, Graph `oldValue` before `newValue`). The
  draft reports each list it found (`DraftMapping.CHANGE_LISTS`: name, keys, `by: user|order`, an item holding both
  values). In a build with forms, `draft_translation_mapping` (`ChangeSides`, mcp-impl) asks of each list taken by
  order which key holds the value before the change (`ChangeSides.QUESTION`, the list, its two keys and the example
  item; the proposal first: the value key whose name says before, by its words (old, previous, prev, before,
  original, from against new, current, after, updated, to; whole words or camelCase/snake_case parts, any case:
  `NameValueLists.oldKeyByName`), else the first in key order (decided by the user 2026-11-23, chat 189: Microsoft
  365's `{Name, NewValue, OldValue}` was proposed the wrong way round)), keeps the answer in the build record's `draft_choices` (`change_sides`, list ->
  key, as the time source is kept) and drafts again with it, so the draft's snapshots and a catalogue placement's
  keys follow it; a redraft in the build isn't asked (its note says "as the user said earlier for this build"). The
  answers reach the draft through the source notes (`SourceNotes.CHANGE_SIDES`, put there by the tool, never in the
  user's documentation; `ListFields`, `CatalogueTranslation`) and `catalogue_event_types`' check through
  `CatalogueCheck.Drafted.withChangeSides` (`PlacementCheck`: `could_type` says "as the user said"). A list inside an
  array's items goes by `targetResources[].modifiedProperties` (`NameValueLists.nestedName`). Without forms or a
  build, the same proposal stands, with the note to check it and swap. `old_key` and `new_key` given in a placement or an
  entry win over both. The eval reference answers the question from the case's `reference.change_sides`; cases 60
  and 76 say in `user_knows` which key holds the old value.
* **Change form** (`ListChange`, a mapping entry's `change: {list, name, name_key, old_key, new_key}`): its side is
  its path's (the nearer of `Before` and `After`): below Before the old value, below After the new. With `name`, one
  property's value; without, at a path ending Data, a Data per property holding a value on that side, named by the
  property, but the properties the event's other entries (a group's fields too) read by `change` from the same list
  (`TranslationMapping.withListChangesExcepted`). A value as JSON text of a string or of an array of at most one
  scalar is unwrapped (in XPath, `matches()` on `NameValueLists.JSON_ONE_VALUE_REGEX`, then the guarded
  `mcp:json-to-xml`); a longer array or an object stays as its JSON text; a JSON array as parsed is joined with `, `
  as a pair's is (list-valued properties written whole, no Changes/Add/Remove diffing). An added property (old empty)
  is in After only, a removed one in Before only; the After side's Data per property is never guarded, so After's
  object is always written (the schema requires After). In a group's fields the list is a key of the item (targets,
  each with its own properties): one object per target in Before and After, in the same order. JSON input only. The
  mapping keeps the change form (`toJson` writes `change`, not its xpath).
* **Placements**: `{path: "User/Name", change: {list, name}}` (path below the action element, a `Before/` or
  `After/` given dropped) writes `Before/User/Name` and `After/User/Name` (`Placement.mappingEntries`); a group whose
  fields read a change (`{path: "User", for_each: {array: "targetResources"}, fields: [{path: "Id", field: "id"},
  {path: "Name", change: {list: "modifiedProperties", name: "DisplayName"}}]}`) is written in both, gaining a Data
  per property of each list it reads. The check (`PlacementCheck`) refuses a change on an action element without
  Before and After (a `pair` with `value_key` the new value's key suggested: `forPair` reads an old/new list on the
  side its value key names, else the new), a list no record has or that isn't an old/new list (an array's items' key
  for a group's), keys that aren't the items', a name no property has (naming close ones); it fills the keys, checks
  the paths in both snapshots and the values of both sides at the After element; a `for_each` over an old/new list
  and the list at a leaf are refused with the change form suggested.
* **Typing check**: `to_account.arrays` (`could_type.arrays` before 2026-12-02) lists an old/new list apart, `<list>: an old/new list (old values in K1, new
  in K2, by the items' order: give old_key and new_key where the keys say otherwise); properties: DisplayName (4), …`
  (properties placed by name left out) with the change form (Update) or a one-sided pair (elsewhere); an array of
  objects whose items hold one says so, with the group writing each item in both snapshots.
* **Which object**: the event type's target. The draft (`ListFields`) takes the object another entry of the rule
  writes in a snapshot (the catalogue's `affected_as: After/User/Id` gives `User`), else `Object`; for a list of
  targets it notes an item key of few words (`type: User, Group`) as what may name the object.
* **Draft**: under an Update, a plain Data entry of an old/new list becomes the Before and After entries
  (`{"path": "EventDetail/Update/Before/Object/Data", "change": {...}}` and After's), an array of targets holding one
  a group over the targets in each snapshot (a Data per scalar key, a Data per property); elsewhere such a list is an
  array of objects as before. The note names each list's properties and keys, says old is the first value key and
  to swap the keys where they say otherwise, and gives the change form for a property whose name means an element.
* **Eval**: case 76 (Entra ID directory audit, `aggregated/entra-audit`, Graph-style targets, several in some
  records, `additionalDetails` a name/value list) checks a user's display name typed in both snapshots with its
  values unwrapped, the other properties Data of each side (`AccountEnabled` true before, false after), property
  names never typed (`not_typed`) and JSON text never kept whole. Case 60's role is read by `pair` with `value_key:
  NewValue` in place of its hand xpaths (an Authorise has no snapshots). The reference catalogue
  (`EvalCatalogues`) keeps a change's After entry as its one placement.
* **Data per property by default** (2026-11-23, from eval case 76: Haiku and Sonnet placed the Graph targets as
  their own `for_each` groups, `{"path": "After/Object", "for_each": {"array": "targetResources"}, "fields":
  [{"path": "Id", "field": "id"}]}` in After alone or a group in each snapshot, never with the change form, so no
  property's old or new value was written; in a build, each target's list as a `for_each` group of name and value
  Data, the values JSON text). `SnapshotChanges` (draft package, shapes only) makes the right result the default
  whatever wrote the mapping: in each rule, a group below a snapshot over items holding an old/new list
  (`NameValueLists.heldChanges`) gains a Data per property of its side unless a field writes one, a field reading the
  list whole (its `field`, or a `for_each` over it) replaced by it; a plain Data of a record's list below a snapshot
  becomes its side's Data per property, below an Update but no snapshot both snapshots' (the draft's
  conversion); an object reading a record's list by name in a snapshot gains its Data per property there. The old
  key: the user's answer, else a change of the list in the mapping, else what a group in Before reads, else the
  items' order. Conversion, not refusal, as a name/value list read whole as Data is converted to a Data per pair by
  the draft. Run by the draft after the catalogue's translation (`ListFields.propose`, its note starting
  `SNAPSHOTS_WRITTEN`) and by build_translation_xslt once the sample is read (`writeSnapshotChanges`: the mapping
  changed is generated and checked again, kept as changed, a warning starting `SNAPSHOT_CHANGES` naming each change
  and its rules). **A group over targets placed in one snapshot gets a matching group in the other**, a copy of its
  fields (each item's identity in both, its old values in Before, its new in After): chosen over refusing, as a
  group whose fields read a change is already written in both (`Placement.mappingEntries`), so the two ways of
  placing targets give one result, and the old values have nowhere else to go; where the other snapshot's group is
  placed too, each keeps its own fields (`CatalogueTranslation.otherSidePlaced`: a change's placement naming its
  snapshot writes only that one). A group's field writing an item's old/new list whole at a typed element is refused
  by the catalogue's check with the change form (`PlacementCheck.groupChangeListProblem`), as a list at a leaf is.
  The draft's "Not drafted" note no longer offers a `for_each` group over an old/new list inside the items.
* **Structured values: nested Data** (decided by the user 2026-12-02, eval case 134: Entra ID's
  `StrongAuthenticationMethod` new value `[{"MethodType":6,"Default":true},{"MethodType":7,"Default":false}]` was one
  Data holding the JSON text, its pairs unread). A Data per property writes its value by its shape, generic
  (`ChangeData`): read as JSON where it is JSON (a JSON array or object as parsed; text starting `[`, `{` or `"`
  through the guarded `mcp:json-to-xml`, a JSON string holding an array or object read again); a single value, or a
  list of one, its Value as before; an object a Data holding a Data per key, named as spelt (decision 11); a list
  of name/value items (two or more, each of the same two text keys, the name key's values unique in the list, each
  holding a letter and two characters or more: the first such key in the items' order) a Data per item named by its
  name; any other list (objects, single values, mixed) a Data per item named by its position (1, 2, ...; an empty
  item leaving its number unused); nothing with text below (`[]`, `{}`, null) nothing, as a property with no value
  on its side isn't written; text that isn't JSON as it is (a JSON string holding JSON that doesn't parse has no
  value, as before). An object or list `ChangeData.MAX_DEPTH` (3) levels of Data below the property's is written as
  its JSON text (`xml-to-json`: `/` written `\/`, numbers as XPath writes doubles), or for Stroom's JSON parser's
  own (which `xml-to-json` can't read) its values joined with `, `; build_translation_xslt's sample check names the
  properties of the sample written so (`ChangeData.cutWarnings`). The name/value shape is told one value at a time
  (the XSLT sees one record), so decision 1's "names recur over the sample" can't be asked of it. The XSLT's two
  functions (the group's own, `change-data` and the recursive `change-data-node`, in its naming style) and the tools' view
  (`ChangeData.written`, Saxon's json-to-xml walked in Java) are compared case by case in `TestChangeData` by
  running the generated XSLT, schema-valid (the schema's Data holds Data). It applies to the XML input's lists and
  held XML too where a value is JSON text (an attribute's); an XML value holding elements is joined as before. A
  property placed by name (a typed element) is unchanged. An XML list's Before is guarded by its items' presence
  (their attributes hold the values: guarded by their text, the Before of an XML list was never written).
* **Sample check** (2026-11-23, chat 188): build_translation_xslt's sample check takes a Data per pair or per
  property for the loop it is and a pair or property read by name for one value (`MappingSampleCheck.
  oneValueAnElement`: no "gives N values … without repeat" warning, which had the agent try `repeat: true` three
  times, refused each time), counts the lists `pair` and `change` entries read as read (`MappingFacts.readsInput`:
  no "fields in the sample that nothing reads" for them), and checks a change's xpath as the record holds its values
  (`ListChange.checkedXpath`, without the unwrapping's `mcp:` function, which only the generated XSLT declares: each
  change had been said to select nothing).
* **Known gap**: `rebuild_mapping`'s XSLT reader doesn't recognise the Data per property loop (as with the Data per
  pair loop): a rebuild relies on the kept mapping.

### Saxon limits (built)

Stroom runs Saxon-HE 9.9.
It has no higher-order functions (inline functions, function references, `fold-left`, `for-each`, `filter`, string
constructors), so XPath that needs them is a problem when the XSLT is built, rather than an XSLT that doesn't compile;
Saxon's "needs Saxon-PE" error is said in Stroom's terms (2026-10-31).
It does support `xsl:iterate` and `xsl:for-each-group`.
A mapping can't express `xsl:iterate`, so hand-written XSLT using it is treated as XSLT no mapping can hold (below).

### Hand edits (built)

Users edit generated XSLTs by hand in Stroom, in a build or in production.
The **hand-edit gate** (`HandEditGate`, `HandEdits`) compares three things:

* what the mapping generates;
* the XSLT as it is now;
* the new code.

For each, it compares the element names written and read, the constants and the XPaths.

| Case | What happens |
| --- | --- |
| The new code doesn't touch what the edit changed | Saved; the edit is kept. |
| The change and the edit touch the same field | A form: "Overwrite the XSLT with the change" or "Decide field by field". Field by field, the choices are "Keep my hand edit" or "Use the proposed field". The first question names at most five fields and counts the rest. Answers are remembered per session and XSLT. |
| The edit is kept and the change would undo it | Refused. The agent is told to carry the edit into the mapping (`rebuild_mapping`), then make the change. |
| The edit uses what no mapping can hold (for example `xsl:iterate`, inline or building a variable that is copied into an element) | Refused, saying it can't be carried into a mapping. The choice is the user's: keep the XSLT as it is and make no generated change, or drop the edit (`discard_hand_edit=true`). The agent can still write the change into the code by hand with `save_xslt`. |

* `discard_hand_edit` and `hand_edit_choices` are arguments of `save_xslt`, `build_translation_xslt` and
  `draft_cef_mapping`. The same gate guards indexing XSLTs.
* An unchanged save by this version of the generator isn't taken for a hand edit (the difference may be the kept
  mapping's).
* **Edited, or only written by an earlier generator?** Before promotion and for the Field mapping section, an XSLT
  that differs from what its kept mapping generates is told apart by its version history (`GeneratedDrift`):
  * Saved as written by hand (`save_xslt`) since the mapping was kept: a hand edit, to carry into the mapping and
    never to regenerate (seen in testing: TWITTER's mentions and links, saved with `save_xslt`, were taken for an
    earlier generator's code and offered for regenerating, which would have undone them, and the documentation was
    generated from the mapping without them).
  * Unchanged since the tools saved it: written by an earlier generator, and regenerated rather than reported as
    edited (seen in production after a generator change: reported as edited by hand, and the agent went looking for
    the edit).
  * Otherwise it was edited in Stroom since.

  An XSLT kept with an index or CEF plan and saved by hand counts as edited too.
* **Code digests stay as they are.** Code is compared as `XsltCode` normalises it: the XML declaration, whitespace
  between tags, and the version history comment earlier versions of the tools wrote into the code are not edits.
  Digests are recorded with what is saved: the build record's clean, verified and validated digests (each element's
  code, without that comment, as SHA-256; then the first 16 hex characters of the SHA-256 of those as JSON with
  sorted keys) and the agreed index template's digest of the indexing XSLT (16 hex characters of the SHA-256 of the
  normalised code). Changed, every recorded digest would go stale: every recorded pass would read as unproven and
  every agreed template as agreed for other code.
* **Documented as it runs.** `write_documentation` documents a hand-edited XSLT from its output when stepped, each
  event by the mapping's rule for that record. It no longer refuses an edited XSLT (2026-10-31).
* **Version history.** Each XSLT's description holds a version table: Version, Date, Author, How (agent or by hand),
  Change, By (the Stroom version and the chat's model or client), Digest. A build's changes are pending (an
  Unreleased row) until promotion records them as one version. Hand edits are detected by digest. Each save's
  `change=` is its entry (2026-10-25: the model, not "Stroom AI chat", is named). A save of code written by hand
  (`save_xslt`'s code, not a mapping's or plan's) is marked as such in its pending entry (`"hand": true`), so the
  code isn't taken for what the generator last wrote (seen in testing: without it, an agent's hand edit saved so was
  taken for generated code, and regenerating it from the mapping, undoing the edit, was offered). The mark is
  written only when set, so a generated save's entry is stored as it always has been.

Planned, not started: repeated objects in a translation (an array of users in an Event), decided "not now" on
2026-10-31.


### Events in a forked namespace (built, 2026-11-03)

Some environments hold a fork of the event-logging schema in a namespace of their own (seen:
`file://xml/schema/accounting/events`), with the same elements. An Events document is told by its shape
(`<Events>` holding `<Event>`s in one namespace, `EventsNamespaces`), not by `event-logging:3`. Seen in testing:
Events in a fork were profiled as no events, so the index draft found no populated paths and the agent wrote every
field by hand; `check_events` refused them as "not an Events document"; and the agent believed moving to
`event-logging:3` needed the schema filter's schema group changed.

* `summarise_streams` (`StreamSummaries.summariseEvents`) profiles Events in any namespace and says which one
  (`events_namespace`, with a note), where it isn't `event-logging:3`.
* `check_events` validates forked Events against the schema they declare, else the one schema Stroom holds for the
  namespace (refused, saying what to write, with none or several); the quality rules apply as to standard Events.
* An index plan keeps the namespace (`events_namespace`, only when not standard) and its indexing XSLT reads it
  (`xpath-default-namespace`). `save_xslt` restores it from the session's drafted plan when the agent's copy leaves
  it out. The plan's reply names fields whose source the event-logging schema has no element for
  (`fields_not_in_schema`).
* A schema filter's schema group only narrows its candidate schemas (`FindXMLSchemaCriteria.matches`); the output's
  namespace and `xsi:schemaLocation` pick the schema, so a group holding both validates either. The tools and the
  event-logging guide say so, and the guide says to keep the namespace the feed's translation and imports write
  rather than asking.

Full support (built 2026-11-03), decided with the product owner rather than writing `event-logging:3` and converting
(a forked environment's shared imports, cooked Events and templates are all forked, so converting would need a step in
every pipeline type):

* **What a fork is.** An XML schema document in a schema group that holds an event-logging schema (e.g. EVENTS), in
  a namespace other than `event-logging:3` (`HeldSchemas.forks`). Not "any schema with an Events root", nor a list
  in config.
* **Which a translation writes.** Inferred from what the environment's translations already write
  (`EventsTargetInference`): the imports its AGENTS docs require of translations, then the XSLTs set on the best
  translation template and those it inherits from. A fork inferred is settled without asking (how `inferred`);
  nothing inferred, the user is asked in two steps: the variant first, by namespace (`event-logging:3` or each
  fork's), then its version within that variant, since a fork's versions are its own and may match event-logging's
  numbers (seen: a reference environment's fork at 4.1.0, its namespace as its system id). A version given before the
  variant is settled asks the variant first; the variant chosen is kept for the session, so a version given next is
  read within it. The fork's document is kept as the build's chosen document (its UUID, as for a version held
  twice), so every later call reads it. A namespace given again once a version is chosen for the build in that
  variant is given that version, not asked again (seen in testing: the agent passed the namespace on every turn, as
  the variant question's hint said, and the user was asked the version each time); only another namespace asks.
  The agent is told to give the version (or the fork's document UUID) from then on. The build record keeps the
  variant (`namespace`) with the version; a choice made before the build had a folder is copied to its record once
  it has one, and one made before the session named a build is taken as that build's.
* **The schema model.** `EventSchema` knows its namespace (the XSD's targetNamespace) and system id, so mapping
  checks, element checks and `read_document` see the fork's own elements (its extra activities). `HeldSchemas`
  resolves a fork by its document's UUID.
* **Generation.** `XsltGenerator` writes the schema's namespace and system id; standard output is unchanged (the
  goldens). `XsltReader` and `MappingRebuild` read a fork's XSLT (and its imports) as `event-logging:3`
  (`ForkedEvents`): a mapping doesn't depend on the namespace.
* **Readers.** check_xslt checks a fork's XSLT against the fork's schema; index plans read the fork's schema for
  their checks; CEF plans keep `events_namespace` like index plans; Event fragments in a fork's namespace are
  event-logging fragments; shared templates' call sites are found in a fork's Events.
* **Imports.** check_xslt (and so every save) refuses an XSLT whose import writes Events in another namespace than
  it does, saying not to drop the import (seen: the agent dropped the environment's common import to write
  `event-logging:3`).
* **Tests.** A test fork of our own: event-logging 4.1.0 in `file://xml/schema/test-fork/events` with one extra
  activity, Charge. Unit tests throughout; `TestE2eForkedSchema` covers a forked environment end to end.

## Indexing

### Conventions (built)

* `get_field_conventions` never picks a convention itself, and there is no configured default. It asks in forms: the
  backend, then the naming (an example index template, an existing index in Stroom to follow, or a bundled profile:
  ECS or Stroom flat). The reply says what is settled, so the backend and naming aren't asked again (2026-10-25).
* It answers `not_yet` until the build has Events (2026-10-27).
* `like_index` reads an Elastic Index doc's index template and component templates through Stroom
  (`ElasticIndexTemplates`, with the cluster doc's own credentials), as getting them from Kibana to paste was
  cumbersome (asked for by the user).
* **ECS.** A plan following ECS is checked field by field (`ecs_check`): a name in an ECS field set that ECS doesn't
  define, or a known field given another type. A Data element whose name is an ECS field's, written in another case
  or with other separators, is drafted under that name (`ecs_data_elements`).
* The template from an ECS plan composes Elasticsearch's built-in `ecs@mappings` with dynamic mapping on, and maps
  only the rest. Fields the component maps as a type Stroom can't list (`flattened`, `geo_point`,
  `search_as_you_type`) are mapped as the plan says. `message` (`match_only_text`) is left to the component: Stroom
  lists it as text since #5878 (before then, every search on it found nothing). A `composed_of` name starting `ecs@` other than `ecs@mappings` is refused. An AGENTS
  exclusion of `ecs@mappings` wins over an example, but the user's own nomination wins over an AGENTS exclusion.

### Field plans (built)

An indexing XSLT is generated from a **field plan** (`FieldPlan`): the index, its backend (Elasticsearch or Lucene),
its time field, and each field's name, type and source in the Event.

* `draft_index_mapping` drafts the plan from the Events, following a convention (ECS, or the user's example index or
  template). `get_field_conventions` serves the bundled ECS conventions. `IndexValues` gives example values from the
  live index for fields the documents stepped for the documentation lack, whatever their share of the events (asked
  for by the user); the shares are counted from the Events behind those same documents.
* Required fields (StreamId, EventId, the time field; `@timestamp` for a data stream) are checked on the plan.
* Dotted names become nested objects, unless the example sets `subobjects: false`.
* `drop_when` (XPath tests on Events) leaves events such as heartbeats out of the index.
* `propose_index_template` and `check_index_template` draft an Elasticsearch index template and check it against the
  plan. Component templates come from AGENTS (`## Component templates`).
* `create_index_doc`, `create_indexing_pipeline`, `verify_index` and `rename_index` handle the rest. Cardinality is
  read from the schema (`withCardinality`). A name edited in `create_index_doc`'s form is applied to the build's
  pipelines (asked for by the user).

### Index templates (built)

* `propose_index_template` needs the user's example (pasted, or read with `like_index`), else `without_example`,
  which the user confirms. From the plan alone it makes a data stream (`data_stream: {}`, `@timestamp` its time
  field), as the user's event indexes are (asked for by the user). The index patterns are the exact index name, each
  `{variable}` a `*` (`acme-events-v1` to `["acme-events-v1"]`, `index-name-v1{_suffix}` to `["index-name-v1*"]`;
  `IndexNamePatterns`, shared with `ExistingIndexes`' lookup), not `<index>*`, which also covered `acme-events-v10`
  (asked for by the user, 2026-11-17); a data stream's template matches the data stream's own name. A template drafted
  from an Elastic Index doc's fields (`IndexExamples`) does the same; a user's template keeps its own patterns. A
  priority is set only if the user asks.
* It is checked against the documents the pipeline writes (stepped as the user) before it is offered.
* A template named after the example's own template or a component is refused (seen in testing).
* Components given once are kept for the session (`IndexingMemory`; seen in testing: re-sent ones came back
  corrupted).
* `check_index_template` checks a user's template: `index_patterns` cover the index; values fit the mapped types
  (dates, IPs, booleans); `dynamic` (strict blocks); a field mapped as a value that the pipeline writes as an object,
  or the reverse; `@timestamp` for a data stream; fields never written (likely renamed); fields not indexed; fields
  mapped twice beside `ecs@mappings`; AGENTS include and exclude rules; a pipeline writing to an alias, and an alias
  whose target isn't mapped. Two `warnings`, not blocking: a pattern ending in a digit then `*` (`acme-events-v1*`
  also covers `acme-events-v10`; not for a pattern that is the index name with its variables as `*`), and another
  agreed template (an agreement kept in another pipeline's description, the pipelines the user can view;
  `TemplateOverlaps`) whose `index_patterns` also cover the index on the same cluster at the same priority
  (Elasticsearch refuses or mis-applies overlapping templates: an old `acme-events*` over a new `acme-events-v2`),
  naming the pipeline and its patterns, with narrowing them or a priority as the fix. An agreement of the same
  template name is the same template, so not an overlap. The cluster's own templates aren't read.
* The agreement (`IndexTemplateAgreements`) is kept in the pipeline's description with the index, cluster,
  components, a digest of the indexing XSLT and the Dev Tools request. A changed XSLT needs agreeing again; an
  unchanged template already agreed isn't asked again.
* The tools never write to Elasticsearch. Committing the template, and dropping an index, are requests for the cluster
  admin, given as user actions.
* Once agreed, the reply reads which template applies to the index on the cluster (`ClusterTemplates`, through the
  Elastic Index docs naming the index on the pipeline's cluster, as the user). Not yet on it, the commit request is
  shown and the agent ends its turn with an `ask_user` form ("Committed, check it" / "Not yet"); on the first it calls
  `check_index_template` again, which reads the cluster (decided by the user 2026-12-01).
* `create_processor_filter` refuses an Elasticsearch indexing run while no index template matching the index is on
  the cluster, naming the template to commit (decision 13, 2026-12-01; seen: an approval "only once the template is
  committed" accepted early, and documents indexed with a dynamic mapping). Where the templates can't be read, the
  approval asks as before. `reprocess_streams` refuses the same, with the same code
  (`ClusterTemplates.refuseWithoutTemplate`, 2026-12-02).
* The plan's `data_sources` says a source ending at a Data element (its value is its `Value` attribute) or missing a
  named Data entry the Events also hold elsewhere (seen in eval 142: `EventDetail/*/Data` missed `Network/Permit/Data`);
  `step_sample` of an indexing pipeline with a kept plan says `fields_always_empty`.
* For a production index name (`ProductionIndexes`, see [Indexing runs](#indexing-runs-built)) `propose_index_template`'s
  `existing_index` says it is production's, never to be dropped: a working copy is stepped clean, a new version gets
  its own name, and a template committed under the name changes production's own, so only with the promotion (seen
  in a user's test: told the cluster admin drops it, the user deleted the production index).

### Verification (built)

* `verify_index` makes a `<index>-VERIFY` dashboard in the build (columns confirmed by the user, StreamId and EventId
  hidden, newest first, the query from the sample's start rounded back to a 30-day boundary through `day()+1d`).
* It searches through Stroom: a count per stream against the expected documents (streams over 10,000 events counted by
  their first and last 1,000; asked for by the user), an exact match per key field, a time range, and searches the
  agent adds. Each stream's hits are traced back by stepping the indexing pipeline at their EventIds.
* Searches that would give a misleading answer on Elasticsearch through Stroom are refused (`MisleadingSearches`):
  STARTS_WITH and CONTAINS, a wildcard on an ip field, IN with spaces instead of commas, fields not indexed or not
  listed by the Elastic Index doc. IS_NULL is rewritten as NOT_EQUALS `*`. IS_NOT_NULL is rewritten as
  MATCHES_REGEX `.+` on a string field and EQUALS `*` on another: Stroom searches EQUALS `*` as Elasticsearch's
  `exists`, which an empty string meets (seen in testing: told EQUALS `*` was any value, the agent saw it would pass
  on empty strings and dropped checks of fields that were populated). `search_events` does the same.
* Index fields are listed again a few times before a field counts as missing (seen in production: a minute later
  Stroom listed it).
* With `pipeline_uuid`, it checks every field the pipeline writes is in the index. A pass is recorded by the code's
  digest. `checks=false` gives only the dashboard.

### Indexing runs (built)

* Since #5958 Stroom logs each document Elasticsearch rejects itself, naming it by its EventId, then a fatal summary
  of the batch: triage gives such an entry its event's record, and the summary its own reason (the causes are in the
  entries above it). So an indexing pipeline keeps its template's batch size while it is developed (the tools used to
  set 10, so that a rejected document came back whole). Stroom lists only the first 100 documents a batch rejects,
  then says how many there were: the group of listed documents says, in `listed_only`, how many more were rejected
  without being listed, so its count isn't taken for all of them (`evaluate_pipeline` keeps it).
* Older Stroom reported a bulk request with failures as one message, cut to 4,096 characters; triage splits it into
  one entry per rejected document (`ErrorTriage.splitBulk`), with what to do, as Error streams from it remain.
* Indexing again doesn't remove documents already in the index. So an index the pipeline wrote to before starts fresh:
  a `drop_first` reply with the request shown for the cluster admin to copy, `DELETE _data_stream/<index>` (when the
  agreed template makes a data stream) or `DELETE <index>` (both, each saying which it is for, when no agreed body
  says); once the user says it is dropped, the call is made again with `index_dropped=true` for
  the approval form. An index whose writes Elasticsearch refused every time isn't dropped; the cause is fixed first
  (seen in testing). A build's own Lucene index has its shards deleted once the user approves; any other, the user
  deletes.
* An index name that already stands for something on the cluster is found before indexing, not by `verify_index`'s
  counts after it (seen in testing, 2026-11-04: the sample's first run went into another's data stream of the same
  name, and the agent, taking the counts for a translation fault, hand-wrote the XSLT). `ExistingIndexes` looks the
  pipeline's index name up on its Elastic Cluster doc (`ElasticIndexPresence`, implemented by the Elasticsearch
  module: `_resolve/index` then `_count`, as the user, with Read on the cluster doc; an index name's `{variables}`
  looked up as wildcards). The sample's first run into a name holding documents gets an `index_exists` reply before
  anything is asked or processed: what exists, every data stream and index to delete first (`delete_first`, each request shown for the cluster admin to run by hand; an alias's targets, not the alias; a name's variables taken as any value),
  `rename_index` as the other way, and a hint not to change the translation over it. `index_dropped=true` is checked
  again, in `reprocess_streams` too, not taken on trust. Existing but empty, or not known (a refused or unreachable
  lookup is never taken for absent): processing goes on, with a line in the approval. `propose_index_template`
  warns (`existing_index`) so another name can be chosen early.
* **A production index is never processed into or put up for dropping (2026-11-17).** Production is decided by the
  index name, not by where an Elastic Index doc lives (`ProductionIndexes`): a build pipeline's index name (variables
  as wildcards) that a pipeline outside the build writes to (its own layer's `indexName`), or that an Elastic Index
  doc outside the build names (a doc naming a pattern, `acme-events-*`, searches across indices and names none of
  them), is production's. `create_processor_filter` and `reprocess_streams` refuse it first, for every build
  pipeline (not only those recorded as copies), before any lookup, `index_exists`, `drop_first`, template or approval
  form, the `reprocessRuns` short-cut included; `IndexingRuns.freshIndex` and `existingIndex` refuse it again, so
  `ALREADY_INDEXED` and `delete_first` never name one. The refusal says the index is production's, nothing was
  processed and nothing is to be dropped, and what to do instead (step a working copy clean; a new version gets its
  own index name). Root cause (a user's test): only a pipeline recorded as a copy was checked, and only against
  Elastic Index docs outside the build, so the build's own Elastic Index doc for the production name (or a build
  pipeline made fresh against the production doc) made it count as the build's; and `propose_index_template` told
  the user the cluster admin drops it. The user deleted the production index.
* **Index names are compared with the variables filled in that are known (2026-11-17).** Stroom's
  ElasticIndexingFilter fills `{name}` per document from the document's root field `name` (as written, no case
  change; an empty or missing one fails the document): there is no feed variable of its own, so `{feed}` is whatever
  the indexing XSLT writes as `feed`. `IndexNameValues` fills a variable only where every place the pipeline's XSLTs
  write that field writes it as a fixed text (`<string key="_suffix">-v2</string>`, `xsl:text`, a quoted literal) or
  the stream's feed name (`stroom:feed-name()`, perhaps in `lower-case()` or `upper-case()`), then once for each feed
  the pipeline processes: a production pipeline's processor filters' feeds (`PipelineFeeds`), a build pipeline's
  also its build's feeds (its folder's and `source_feeds`). The filters' feeds count only where every filter's are
  known in full (2026-11-18: a filter of a stream type alone reads every feed, so one beside a Feed filter made the
  claim the Feed filter's alone); otherwise the feed variable is a wildcard. Any other variable (an event value, a
  field written two ways, no feed known, an XSLT or filter that can't be read) stays a wildcard. A pipeline that inherits its index
  name from a template (the nearest parent setting `indexName`) claims it as its own; the template itself still
  claims nothing. So two production children of a `{feed}-events` template for feeds A and B claim `a-events` and
  `b-events`, a build pipeline for A is claimed by A's and not B's, and the claim says the names filled in (`writes
  to '{feed}-events' ('acme-a-events')`). Seen in review: compared unfilled, children for different feeds were the
  same name, and a fresh build pipeline for a feed that already had one wasn't claimed (only the cluster lookup at its
  first run protected it, which can offer deleting what it finds).
  A new version's candidate index name (`ProductionIndexes.taken`, from copy_pipeline and on its first run) is
  compared the same way, filled in with the new version's XSLTs (its own, or the original's it is copied from) and
  the build's feeds, so a `{feed}-events-v2` for feed B isn't taken by what A's v2 is named; the cluster lookup still
  takes every variable as any value.

### Arrays of objects (built, 2026-10-31)

A plan field can be an **object**: `items` (its own fields), with an optional `distinct_by`.

* For Elasticsearch this is an array of objects, one per distinct key. For example, every user an event names
  (EventSource/User, the users in Send/Destination and so on), once by login name, each with login, email and
  organisation.
* The generator writes it with `xsl:for-each-group ... group-by` (or `xsl:for-each` with no key). Sources may be a
  union (`|`).
* The template maps it as an object of its items (the product owner's choice), so Elasticsearch flattens the items'
  fields. Item fields are reported as leaves, such as `users.login`.
* A Lucene index holds no objects, so a Lucene plan with one is refused: it plans a field of values per item instead.

### Discovery (built, 2026-10-27)

See [Discovery index](#discovery-index).
The agent asks for the cluster, index name, template, time field, stream meta, fields to drop and an example
template in one message.
An XML discovery pipeline has an indexing pipeline's shape, so `create_indexing_pipeline` tells them apart by the
discovery plan kept with the XSLT.

### Describing an existing index (built)

`read_document` on an index doc (`IndexSurveys`) samples up to 100 documents through an unsaved dashboard:
unsorted (a sorted search reads every document; seen in testing: three minutes), from the last 30 days when that
fills it, waiting 10 s in all, in groups of up to 100 columns, and lists fields past 600 as not surveyed.
Every search is destroyed once read.
Stroom returns a hit only when its StreamId is a stream the user may read, so an index fed from outside Stroom is
documented from its mapping, saying why.
`read_document` doesn't count the whole index; `write_documentation` does, and a count not finished in a minute is
written as "at least".


## Standing instructions (AGENTS docs)

### What they are (built)

A Documentation doc named `AGENTS` (any case; the name is fixed) holds standing instructions: the equivalent of an
AGENTS.md, kept beside the content it is about.

* It applies to its folder and everything below it; one directly under the System root applies everywhere.
* `get_instructions` returns those that apply, from the most general to the most specific (`AgentInstructions`), each
  cut at 20,000 characters. The agent loads them at the start of every run, and again once it knows where the work
  lives. `start_build`, `start_onboarding`, `build_translation_xslt` and `draft_cef_mapping` return them too, so a
  model that skips the step still sees them.
* Docs the user can't view are left out silently; those they can view but Stroom can't read are listed
  (`unreadable_instruction_docs`). The user's own request takes precedence. No instruction can lift an approval or
  the write guard. Anyone who can edit a folder can edit its AGENTS doc, so its permissions matter.

Most of an AGENTS doc is prose for the agent (fields, time, naming, XSLT style, CEF mappings and topic).
A few sections are applied by the tools themselves (`InstructionRules`):

| Section | Enforced how |
| --- | --- |
| `## Ignore` (`- folders: Archive`) | Searches for documents, content and data sources leave those folders out (unless asked to include them). |
| `## Required imports` (`- translation: Stream-Meta-V1`) | Generated XSLTs get the import automatically. A hand-written XSLT without it is refused when saved. The tools say which named templates each import offers, and warn when none is called. Stages: translation (or events), records, indexing, reference, cef (or forwarding). |
| `## Component templates` | New index templates compose them (include and exclude). |
| `## Documentation` (`- field mapping: ...`) | How `write_documentation` lays out a pipeline's field mapping (`compact`, `by event type`, `one table`). The tool's `field_mapping_layout` argument wins. |

CEF lines (mappings, keys outside the dictionary, `topic:`, `template:`) are read from free text (`CefInstructions`).
A `vendor:` line is read but not applied to the CEF header (**open**: a gap in the code).
User's view: `pipeline-admin/configuration.md`.

### Shared imports (built, 2026-10-31)

Existing pipelines often write common elements through shared XSLTs. For example, an Event pipeline puts
`stroom:meta('GUID')` into `Event/Meta/OriginId`, and an indexing pipeline writes `user.id` from
`EventSource/User/Id`. New XSLTs should write them the same way (asked for by the user).

* `describe_template` reports `shared_xslt`: the named templates the template's existing pipelines call, where, and
  from which pipelines.
* A mapping's or plan's `shared` entries call a template in an element's place. The generator refuses a mapping that
  also maps anything below that element.
* **At drafting** (`SiblingSharedCalls`, commit 2cbf795bf8). `describe_template` came only at the pipeline step, after
  the translation was generated, so the stage's existing pipelines are now read before drafting: up to five of the
  stage's templates and their readable children. A call counts only when at least two pipelines make it, one place
  each, the most used first.
  * `draft_translation_mapping` turns a call that writes one element and takes no parameters into a `shared` entry,
    replacing the draft's own entries at or below that element, with a note naming the pipelines and saying to remove
    it only if the user says this source differs. A call writing several places or taking parameters is noted for the
    agent instead.
  * `draft_index_mapping` uses the indexing pipelines' calls when `shared` isn't given (`shared=[]` for none).
  * It also turns each named template of a required import (standing instructions) that writes one element into a
    `shared` entry (`RequiredImports.draftCalls`, 2026-12-01): placed at the shallowest path the schema has for that
    element outside EventDetail where no other is as shallow (`Meta`, `EventSource/Device`), and taking no required
    parameter. Any other template is a note naming the entry to add (its `at` and parameters left to the agent).
* **At saving** (`TranslationDocs.sharedWarnings`, `RequiredImports.uncalled`). `build_translation_xslt` and
  `save_xslt` warn when an XSLT doesn't make a call its stage's pipelines make there, saying whether it writes the
  element itself or leaves it out; and when it pulls in a required import but calls none of its named templates,
  naming the exact `shared` entry to add. Warnings, not refusals: the user may say a source differs.
* **Over the import closure** (`ImportClosure`, 2026-12-01). Every one of these checks, and `refuseWithout`, reads
  the stylesheet an XSLT compiles into, not its own text: its `xsl:import`s and `xsl:include`s and theirs,
  breadth-first to `ModuleChecks.MAX_IMPORT_DEPTH`, each found as Stroom's resolver finds it (`XsltImports.resolve`:
  by name, else by the UUID in the href) and kept once by UUID, so one document named two ways (by name, by doc ref)
  is one. A call counts when any template run from the XSLT makes it (named templates are global to the stylesheet):
  a source type group calls its feed's common module's part, which calls the site library's template. A group's
  build reads its modules as they will be saved (the plan's `unsaved` code). Seen in eval case 143 on Sonnet: a
  required import reached through the group's common module was refused at every save, the refused build having
  already saved the module importing it; importing it again in the group is a double import Saxon refuses. The
  other walkers (`ModuleChecks.importProblems`, `GeneratedDrift`, `PipelineShapes.writesCef`,
  `XsltLookupAnalyser`) keep their own.

### Suggestions from chat sessions (built 2026-10-31)

AGENTS docs help only with what someone thought to write down, and repeated decisions in chats are lost when a chat
ends. So the agent proposes AGENTS changes from the user's own chats, and the user reviews and applies them.

1. **Evidence** (`instruction_evidence`: `InstructionEvidenceTool`, `InstructionEvidence`; read only, chat only, in
   the build group, no arguments, no model work). The calling user's own chats (`AiService.listChats`, so not
   `/mcp` sessions' hidden chats) last used within the window, newest first, at most 200: the accepted form
   answers, grouped by the tool and field that asked, and what the user wrote. A question answered the same way in
   at least `minChats` chats and never another way is *repeated*; one answered different ways is *mixed*, which is
   no rule. It reads only the user's own messages and form answers, never tool output. (Hand edits made after the
   agent's saves, overridden AGENTS rules and sibling pipelines' shared templates were in the first sketch; they
   are not in the evidence.)
2. **Proposal** (`propose_instructions`: `ProposeInstructionsTool`; content, chat only, build group, checks View).
   The agent gives the folder and the doc's text (or edits to the existing doc), drafted from repeated choices or
   what the user said they always want, with a summary citing the chats. The doc is the AGENTS doc directly in that
   folder. Lines of the sections the tools apply themselves that name nothing the tools know are pointed out in the
   result (`InstructionRules.problems`), not refused: the tools leave such lines out without a word, which is right
   for a note (`- note: ...` is tolerated) but not for a slip like `indexng`, so the agent can propose again.
3. **Review and apply, existing doc**: an `apply_documentation_change` action against the doc's saved content, as
   `propose_documentation_change` offers (which still refuses Documentation docs: AGENTS gets this tool instead).
   The review opens the doc on its own Documentation tab and applies the change to its editor, unsaved; the user
   saves and can undo. For this, `DocTabPresenter.documentationTab()` is a hook that `DocumentationPresenter`
   overrides with its content tab, and `UserActionLookupImpl.savedDocumentation` reads a Documentation doc's
   content (not its description) for the staleness check. Applying needs Edit.
4. **No AGENTS doc where the rule belongs: create on apply** (`create_instructions`, only from Stroom's own tool;
   `UserActions.createInstructions`, `UserActionService.createInstructions`,
   `UserActionLookupImpl.createInstructions`; in the UI `AiDocumentationChanges.reviewNewInstructions` and a
   _Review and create_ button). The review shows the whole doc as added; applying creates the doc in the folder
   with the parts kept and saves it, as the user (`ExplorerService.create` checks Create and logs it; a doc that
   can't be filled is deleted again), then opens it. Refused if the folder has an AGENTS doc by then.
5. **Routing.** Left to the agent, as the evidence tool's hint says: a preference only this user holds goes to their
   memory; a convention for a folder's content goes to its AGENTS doc.
6. **Trigger**: on request, plus a nudge at promotion. In the chat, `promote_build`'s result carries
   `standing_instructions`: call `instruction_evidence`, and offer once to propose its repeated choices, unless it
   finds none or the folder's AGENTS doc says them already. Over `/mcp` there is no nudge.

Decisions (2026-10-31):

* Evidence: the requesting user's own Stroom AI chats only, read directly from their stored messages (accepted
  form answers and the user's own messages) within the window. `/mcp` sessions are out of scope ("too complicated,
  descope /mcp"): their forms are answered in the client and kept nowhere in Stroom, and a session's hidden chat is
  deleted when it ends, so it would have needed a new table (built, then reverted).
* Window and threshold: configurable (`stroom.ai.instructionSuggestions`: `evidenceWindow`, default 90 days;
  `minChats`, default 2).
* Untrusted content: suggestions are **not** refused in a chat that has read untrusted content. The evidence tool
  counts as reading untrusted content (so it taints the chat as any such tool does), and a proposal changes nothing
  until the user applies it in the review. Form questions and options can carry sample-derived text into the
  evidence; the user-applied review is the safeguard.
* Approval: anyone with Edit on the AGENTS doc (Create in the folder for a new one), through an interactive diff
  like the XSLT edit proposals; a new doc is created and saved on apply.

Not tested end to end in a browser yet: the review and apply on an AGENTS doc's tab, and creating one from the
button (the server side and the GWT compile are tested).


## Processing, stepping and documentation

### Processing (built)

* `create_processor_filter`, `set_processor_filter_enabled`, `reprocess_streams`, `wait_for_processing` and
  `processing_status` cover a build's processing.
* **Which filters run.** A filter on an events, records, indexing or discovery pipeline in a build (the sample's
  streams, a feed's, or a reprocessing) is created enabled once the user approves it in a form
  (`ProcessingApprovals.REPROCESS_STAGES`; asked for by the user: sample filters made disabled were left for them to
  enable). Every other filter (CEF output, reference data) is created disabled, as promotion's are: the user enables it
  on the pipeline's Processors tab, and the agent waits for them. `set_processor_filter_enabled` refuses to enable
  ("Enabling a processor filter is the user's").
* **The processor.** Stroom gives a pipeline's new processor its first filter's enabled flag, and a disabled processor
  runs none of its filters, so the tools enable a processor they made even for a disabled filter (seen in testing: the
  filter enabled, nothing processed). An existing disabled processor is enabled only for an approved run.
* **Blast radius.** Sample filters select the stream ids (`Id EQUALS` terms, OR'd), up to
  `stroom.ai.builds.maxProcessingTasks` tasks at once (4 by default; seen: two sample streams of 160 and 211 MB
  processed one after the other with a limit of 1). A feed-wide filter is a bounded window of the feed's history only
  (decided by the user, 2026-12-02): `created_after` to `created_before`, which defaults to the moment it is made and
  is never later, set as the filter's min and max create times, so it processes a fixed set and stops; streams
  arriving later wait for promotion, whose filters are the only open-ended ones. It is refused if its window holds
  none of the feed's streams, or overlaps another filter's window of the same selection, and runs at most 2 tasks. An
  indexing pipeline in a build takes stream ids only. A filter is refused for a stream the pipeline already processed
  (or an existing filter already selects, by id or, enabled, by what the stream is); those go through
  `reprocess_streams`, at most 10 streams a call, with the same task limit, which refuses streams not yet processed.
* **Code proved first.** `create_processor_filter` and `reprocess_streams` both refuse a pipeline with no clean step
  of its current code recorded (`CreateProcessorFilterTool.steppedClean`): a change to its XSLT or converter since
  the last clean step is stepped again before anything is processed. `reprocess_streams` gained the check on
  2026-10-31, asked for by the user, after streams were found reprocessed through code never stepped.
* **Indexing input.** Every indexing filter over Events carries `Pipeline IS_DOC_REF <events pipeline>`, with the
  stream ids (in a build), or the stream type and no feed condition (promotion's): indexing never picks up Events another pipeline
  wrote, even on a shared feed (asked for by the user). Stream ids are checked: each must be an Events stream that
  pipeline produced, not superseded (a superseded one is refused, naming its replacement; seen in production). A
  source pipeline the tools didn't build needs the user's confirmation of that exact pipeline. Feed conditions use
  `Feed IS_DOC_REF`, so a renamed feed is still the one selected.
* **Superseded outputs.** When a pipeline processes a stream again, Stroom marks its earlier outputs deleted, so each
  raw stream keeps one Events stream. The tools delete no streams.
* **Error streams of a translation** go into the input stream's own feed (no pipeline property moves them); production
  filters select Raw Events or Events, so nothing processes them.
* `wait_for_processing` (default 180 s, at most 900, and stopping before the session's call time limit) counts an
  input done only once no output is locked and no task for it is still open (seen in testing: a 100,000-event stream
  still locked, and its Error stream not yet written). It triages the Error streams beside the output into
  `look_into`, and fails the gate on blocking errors. It doesn't wait for output from a pipeline that writes none. It
  says when only a disabled filter would process the streams, and hands off to `explain_processing` when nothing was
  done by the timeout.
* `processor_tasks` and `server_tasks` answer questions across the cluster.
* `summarise_streams` doesn't call an error stream it couldn't read (for example, a locked one) clean; it says it
  couldn't read it.

### explain_processing (built, 2026-10-28)

A read-only tool that explains why work isn't being processed, for a pipeline, a feed, a stream or the whole
cluster.

* It traces the chain: cluster and nodes, then jobs, filter, processor and tracker, profile (node group, periods,
  limits), task creation, queueing and claiming, and processing. Each link is ok, blocking, slowing or not checked.
* It gives the first blocker, with its evidence and the fix.
* Links the user may not see are marked "not checked: needs `<permission>`" (_Manage Processors_, _Manage Jobs_, _View
  System Info_).
* Live node state is asked of every node in parallel, with a short timeout. An unreachable node is itself a finding.
* Priorities follow Stroom's own order (`ProcessorFilter.HIGHEST_PRIORITY_FIRST_COMPARATOR`): the higher priority
  first, then the tracker furthest behind. A filter's existing created backlog uses up its profile's creation budget,
  so a high-priority filter can starve lower ones.
* Both claim modes are handled (`stroom.processor.claimTasksOnWorker`).
* Stroom's skip reasons exist only in logs, so they are inferred from state.
* A default data volume group with no volume to write to blocks processing; other unwritable groups slow it
  (2026-10-30).
* It is the hand-off from `wait_for_processing` timing out with nothing processed, and from `processing_status`
  showing no progress.
* Overnight profile periods (end before start) apply only until midnight. The tool warns about them; the Stroom bug
  is written up separately.

### Stepping (built)

* `step_pipeline`, `step_sample` and `step_records` step a pipeline and return a verdict per record. Draft code is
  given as `draft_code`, by element id; nothing is saved.
* `step_sample` steps up to 50 records a stream and 500 a call (`EventLocations.MAX_RECORDS`); a larger request is
  told plainly (seen in production: 1,000 asked for, 500 stepped, and the call repeated three times). A clean verdict
  is recorded only when the full count asked for was stepped.
* `step_records` steps exact locations (stream, part, record, numbered from 0, as review examples give them), with
  what each should give (`expect='none'` for dropped kinds).
* `compare_outputs` compares two runs (draft code, or another pipeline) field by field per record.
* In the chat, the Stepping screen's context includes the selected element's input and output as shown, its unsaved
  code, the step errors, and where it is.
* Stepping and processing can differ (record numbers, above). Coverage of an existing feed is therefore checked from
  processing too (`review_coverage`).
* Stepping sessions a failed first request made are ended, so none are orphaned (2026-10-23).

### Error triage (built)

`ErrorTriage` classifies each error group, deterministically, so the model explains and acts on results rather than
judging them:

| Class | Typical markers | Agent action |
| --- | --- | --- |
| Blocking | ERROR or FATAL from the converter, parser or the pipeline's own XSLT; schema validation failures; Elasticsearch rejections | Fix and reprocess; the stage can't pass |
| Review | An ERROR from an inherited element; a WARN that hits every record | Check whether the translation causes it; fix, or ask the user |
| Benign | INFO or WARN from inherited elements on some records | Counted and reported; no change |

* Rules match severity, element (a glob), `own` (the pipeline's own element, or one inherited from its template) and a
  message pattern; the first match wins; with none, review. Rules are bundled (`error_rules.yaml`), and an
  administrator's (`stroom.ai.errorTriage.rules`, a YAML list of mappings in `config.yml`) are checked first.
* Rules explain causes the agent can't see: a record lost to the Data Splitter's buffer; unmatched records with every
  tested value empty, likely pieces of a split record (2026-10-31).
* A rule marked `cause: true` (the Data Splitter losing text: a record over half its buffer, content its
  expressions don't match) puts its group first in its class, saying `cause`, and every other blocking and review
  group says `may_follow_from`: what is read after lost text is misread. Seen: 58 schema errors from a lost record
  came first, with advice about the mapping, and the agent chased a quoting fault for 10 minutes before reaching the
  buffer group of 4 below them.
* **Accepted errors.** An error the agent can't resolve that the user says is benign is recorded with
  `write_documentation accept_errors=[{element, example, reason, matches}]` (`*` for what varies), confirmed by the
  user, kept in the pipeline's Documentation doc, and then reported as benign for that pipeline. Events kept as
  Unknown can't be accepted this way: they are agreed per rule.

### Documentation (built)

* `write_documentation` writes a Documentation doc named after the pipeline, in its folder, and sets its title (seen
  in production: the agent's own title named V1.2 on the doc of V1.1). Level-one headings are pushed down.
* Sections: Purpose and data, Processing, Field mapping (generated), Reference maps (generated, reference data
  pipelines), Output, Conformance, Errors (generated from the
  Error streams, with counts and accepted errors), Open items, Version control (added by the tool).
* **Field mapping** is never typed. It is regenerated from the kept mapping or plan by stepping the sample (up to 200
  records), each Event marked by its rule, so the tables show where each value comes from and what the sample's
  events got. By event type (the default): a Common fields table, then a section per rule, rules sharing three
  quarters of their fields together; or compact. A digest marks the section; `build_status` reports documentation
  older than the mapping or XSLT. A translation XSLT written by hand (no mapping), or rewritten so most of its
  events are no longer the mapping's, is documented from the Events it writes, by event type (TypeId, else the
  action element; `WrittenEventDocs`), with no From column. An index or CEF XSLT written by hand is documented from
  what it writes, a
  hand-written discovery pipeline from the documents it writes from its raw streams, with no discovery framing (its
  settings aren't known without the plan).
* **Reference maps** (a reference data pipeline, added 2026-10-31): generated by stepping its Raw Reference streams,
  a row per map (key, value, entries in the sample, an example key and value), the feeds that load it and the
  pipelines that look it up: the facts of `evaluate_pipeline`'s `reference` section, shared.
* **What the Field mapping leaves out.** Extractions (a text field's regexes) aren't listed: a long list of regexes
  is more than documentation needs, and the XSLT holds them; the fields they give are still named where they are
  read (asked for by the user). A Data entry every rule writes alike (Folder, say) is one row of the Common fields
  table, not a row per event type, and its description is asked for once. Event types are grouped on what they
  write besides their Data, as Data is what a kind of event carries, not what it is. `allow_unknown` on a rule that
  writes an action element means nothing, so the rule isn't listed as kept Unknown (seen: a rule moved from Unknown
  to Alert kept its `allow_unknown`, and the documentation listed it under Kept as Unknown). TOOLS.md
  (`EventFieldDocs`, `IndexFieldDocs`) has the details.
* **Descriptions** are the agent's, saying what each field means for this source (`needs_descriptions`), kept with the
  doc with where each field came from, so an update asks only for new fields or fields whose source changed (asked
  for by the user: the schema's generic words said nothing a reader couldn't see). A field read from the same source
  in several places is asked once: a Data value by its name (`Data[@Name='x']`), an element under several action
  elements by its path with the action element as `*` (`EventDetail/*/Payload/Resource/URL` for Network/Permit,
  Network/Deny and Alert/Network), each with `under`; a full-path description still wins for its row, and a `*`
  description never covers a row read from elsewhere (seen: 334 fields asked for a web proxy's allow, block and
  alert rules, the same 130 columns under each, 2026-11-01).
* `stream_ids` default to the streams the current code last stepped clean; Events streams given for an events pipeline
  are mapped to their raw parents.
* **Version control**: one row per promoted build: Version, Date, By (the user, and the agent: Stroom's version and
  the model), Change (one bullet per change, asked for by the user), Code (the XSLT version and mapping digest).
* A data source's documentation (its Documentation tab, the same-named doc beside it, and its pipelines' docs) is
  given by `describe_data_source`, to help choose data sources and StroomQL fields.


## Dashboards, charts and analytics

* **Dashboards (built).** The agent can create a dashboard (a query, a table, a data preview) and change its tables,
  a classic query's expression, formatting and component settings. It can also add tables as tabs, and Text widgets
  below them. Changes are applied unsaved through _Apply to dashboard_, on top of changes made since the proposal
  (2026-10-26).
* **Visualisations (built, 2026-10-24 to 2026-10-26).**
  * No model-written JavaScript runs in the visualisation frame, which is same-origin and unsandboxed.
  * An administrator installs ECharts as a Script doc by hand. Stroom recognises it by content (zrender plus an
    ECharts version, major 6 or later), not by a hash, so administrators can upgrade it without a Stroom release.
  * Stroom serves its own adapter script from the release (`ScriptContentProvider`); nothing moves documents at
    startup. Adapters only ever add settings, never rename, remove or change their meaning, so old charts keep
    drawing; a generated chart's settings are rebuilt only when the user applies a change that touches it.
  * The agent picks the chart kind, the column mappings and the options, and the server builds the Visualisation from
    a per-kind template. With the content pack's D3 visualisations, the agent wires an existing one to a table.
  * Charts have no titles (the pane name is the title).
  * To change an existing generated chart, the agent asks whether to replace it or add a new one.
  * Each chart sends a render report, which is shown in the chat.
* **Chart analytics (built, 2026-10-27).** Trend lines run over the whole range, with one trend for a stack's total.
  Clusters use Leiden (with greedy refinement, for determinism).
* **Extraction pipelines from the dashboard (built, 2026-10-27).**
  * The agent creates or extends a table's extraction pipeline from XPaths, with a preview of 10 events (at most 50).
    The preview must have been tried on the table's own events, in the namespace they're stored in.
  * A new pipeline is a child of the Search Extraction template, or a minimal pipeline if there is none.
  * Clicking "Create extraction pipeline…" and choosing a name and folder is the confirmation. A change in place is
    shown as a diff for review first.
  * Extraction replaces the index values for that table; it doesn't add to them.

User's view: `ask-stroom-ai/dashboards.md`, `ask-stroom-ai/charts.md`, `ask-stroom-ai/search-extraction.md`,
`ask-stroom-ai/analytics.md`.


## Validation and safety

The agent may create freely inside its build; anything that processes data, changes production or reaches outside
Stroom needs the user's yes, in a form.
The checks run in the tools, before Stroom sees the content, so most mistakes never reach Stroom.
The layers, from the outside in:

```mermaid
flowchart TD
    C["A tool call"] --> P["Tool policy: category, read or write"]
    P --> K["Consent: approval card (tainted chat),<br/>/mcp form, unattended: read only"]
    K --> G["Write guard: build folder,<br/>mcp-managed, working copies"]
    G --> V["Tool checks: XSLT safety, compile,<br/>schema, stepping, hand edits, imports"]
    V --> F["Forms: confirmations and approvals<br/>(the user, not the model)"]
    F --> S["Stroom's own permissions,<br/>as the user"]
    S --> A["Audit"]
```

### Every check

| Check | Where | Blocks? |
| --- | --- | --- |
| Tool policy: the category granted, read or read-write | `ToolGrants`, at listing and per call | Yes |
| A write from an MCP client without forms | `FormsRequired` | Yes |
| A write while the user is away | `ToolConsent` | Waits for the user |
| A write in a tainted chat | `ToolConsent`, approval card | Waits for the user |
| Writes only inside the build, only to `mcp-managed` documents, no duplicate names | `WriteGuard` | Yes |
| XSLT safety: no functions that read the environment, files or URIs (`environment-variable`, `system-property`, `doc`, `document`, `collection`, `unparsed-text`, `json-doc`, `function-lookup`, `transform` and the like), no `xsl:evaluate`, `xsl:result-document`, `xsl:source-document`, `xsl:use-package`, no imports by URL; Stroom's `http-call`, `fetch-json`, `ask-ai` refused unless the XSLT being replaced already calls them | `XsltSafety`, every save and step of agent XSLT | Yes |
| DNS lookups (`host-name`, `host-address`) | `LookupAgreements`, a form, remembered per session and document | Until agreed |
| Unknown `stroom:` functions; elements the schema has no place for; match and select expressions that select nothing for want of a namespace | `check_xslt` (`XsltChecks`) | Yes |
| Compiles as Stroom compiles it (Stroom's Saxon, function library and import resolver, locked down) | `XsltCompileCheck`, before every save | Yes |
| XPath Saxon-HE 9.9 can't run (higher-order functions) | Mapping validation, at build | Yes |
| A mapping against the sample: fields no record has, time formats, required elements left empty, an entry giving several values | `LocalCheck`, `build_translation_xslt` | Problems block; notes warn |
| A mapping against the schema: action elements, element order, choices, a TypeId shared by event types | Mapping validation | Yes |
| Unknown events | A form per rule (`allow_unknown`) | Until agreed |
| Stand-ins and domain-qualified ids | Forms | Until answered |
| Required imports | `RequiredImports`, at save, over the import closure | Missing: refused; imported but uncalled: warned |
| Shared templates siblings call | `SiblingSharedCalls`, at draft and save | Warned |
| Hand edits | `HandEditGate`, at every save of an edited XSLT | Refused or asked |
| A rebuild that would lose unread XSLT | `rebuild_mapping` | Until `accept_unread` |
| Data Splitter run through Stroom's parser; buffer sized; schema-valid ids | `build_data_splitter` | Yes |
| A template whose parser can't read the sample; XSLT from outside the build | `create_pipeline` | Until overridden |
| Every sample record stepped clean, code digest recorded | `step_sample`; `create_processor_filter` and `reprocess_streams` refuse without it | Yes |
| Events against the schema this Stroom holds, plus quality rules | `check_events` | Recorded; the plan waits |
| Error triage of stepping and Error streams | `ErrorTriage` | Blocking groups fail the gate |
| Processing gate: one output per input, none locked, no blocking errors | `wait_for_processing` | Yes |
| Stream ids an indexing filter takes: Events, from the named pipeline, not superseded | `ProcessingSources` | Yes |
| A plain filter on a stream already processed; a duplicate feed filter; a feed filter selecting nothing | `create_processor_filter` | Yes |
| An agreed index template for the pipeline's current code; committed by the admin | `ProcessingApprovals`, `IndexTemplateAgreements` | Yes |
| A template against the documents the pipeline writes | `TemplateCheck` | Problems block |
| An index written to before: dropped first | `drop_first` | Until the user says so |
| An Elasticsearch index name already holding documents, before the first run (and once said dropped) | `ExistingIndexes`, `index_exists` | Until it is dropped or renamed |
| Searches that answer wrongly through Stroom (for Lucene, with each text field's analyzer from `LuceneTextFields`) | `MisleadingSearches` | Refused or rewritten |
| Documentation not older than the mapping or XSLT | `BuildChecks` | Blocks promotion only for the build's own change |
| The promotion layout as shown | `review_id` digest | Yes |
| A working copy written over a production document changed since it was copied | `ChangedOriginals.said`, in the promotion's approval (who, when, the backup); overwritten after its backup | Until the user approves |
| A form too large to show | `ElicitationSchema` | Refused; the agent asks in the chat |
| Regular expressions, jq and XPath the agent gives | Capped in length and time (`SafePattern`, `SafeJq`, `SafeXPath`) | Yes |
| Workspace paths | `WorkspacePath`: confined areas, no `..`, no backslash | Yes |
| A call repeated after the same failure | `ToolCallGuard` | Answered from the last failure |
| Concurrent saves | `version` on the save tools (optional): refused if changed since read; the build record retries | Yes |

### Never weaken validation

The server instructions tell the agent never to change, remove or bypass a schema filter or any check a template
applies: when validation fails, the output is what to fix.
No tool offers a way round its own refusal; a refusal says what would put it right.

### Untrusted content

Data, attachments and documents others wrote can hold instructions planted for the model.
The design doesn't try to spot them; it limits what a steered model can do:

* Tools that read such content taint the chat; once tainted, writes that outlive the chat ask on a card.
* Writes that stay in the build don't ask, as nothing a steered model does there reaches production before promotion,
  which asks itself.
* Over `/mcp` every write asks (or confirms itself, or stays in the build).
* Chat titles are made from the user's questions only.
* Memory changes from a tainted run wait for approval.
* A user action's label is written by Stroom, never by a server or the model.
* Agent XSLT can't reach outside Stroom, read files or the environment.

### Idempotency and concurrency

* A tool that asks a form in the chat is called again with the answer, so it must be safe to re-run up to its
  question. A call stopped by a form doesn't merge its changes twice when made again (2026-10-25).
* The save tools take an optional `version` and refuse a save of a document changed since it was read.
* Stepping holds no session between calls; a call's sessions are ended when it ends.
* Consent answers are bound to the exact call; `/mcp` consent is spent atomically.
* Facts the plan reads are in Stroom (the build record, documents' descriptions), so any node, and any later session,
  sees them.


## Clients

| Client | How it reaches the tools | Forms | Notes |
| --- | --- | --- | --- |
| Ask Stroom AI (the chat) | In-process | The chat's own cards; the run stops and carries on | Approval cards, user actions as buttons, attached tabs, groups, server instructions in the system prompt. |
| MCP clients (VS Code, Claude) | `/mcp`, Streamable HTTP, signed in as the user | MCP elicitation, holding the call | Write calls need elicitation. Resources served; no prompts. |
| Other MCP servers | Called by the chat (`McpToolset`) | Their elicitation forms shown in the chat | Trust is per server; their tools, prompts (as slash commands) and instructions. |

What an MCP client needs:

| Needs | Why | What Stroom provides |
| --- | --- | --- |
| Streamable HTTP, stateful sessions | The transport; forms need the session | `<stroom>/mcp`; affinity by client IP |
| Sign-in as the user | Every call acts as the user | OAuth protected resource metadata (external identity provider), or an API key as a bearer |
| Forms (elicitation) | The user, not the model, answers confirmations and approvals | Every write asks in a form; without forms, writes are refused |
| Patience with long calls | Processing and searches take time | Progress notifications; `wait_for_processing` returns at its timeout with a hint to call again |
| Room for the tools | Some clients cap tools per request | The policy narrows what is listed; VS Code groups tools behind `activate_*` tools itself |

* **Elicitation and protocol versions.** Forms use classic elicitation on a stateful session. The newer pattern, where
  the client repeats the call with the user's answer (input-required results), isn't supported, nor is stateless HTTP.
  Neither is needed by the clients tested.
* **Replies are made to be acted on.** Gates come back as a `status` (`needs_review`, `needs_guidance`, `drop_first`,
  `not_yet`); verdicts are fields (stepping `verdict`, the processing `gate`, survey `saturated` and coverage, the
  plan's `next` and `before_promotion`).
* **Hidden tools.** A tool the server names may be hidden behind a client's group tools; the instructions say to call
  the group tool, never to guess a name or work round it.
* **Large results** a client saves to a file are read with its file-reading tool, never a terminal command, and text
  for Stroom is never round-tripped through a terminal (seen in testing: a document body mangled by PowerShell).
* **Models.** A model weak at XSLT only writes a mapping; schema order, required parts, choices, namespaces and date
  formats come from the generator. The checks and triage are deterministic.

User's view: `agent-tools/connecting-clients.md`.


## Extending Stroom AI

### Adding a tool

1. Implement `StroomTool` (extend `AbstractBuiltInTool`, or the build layer's helpers for a build tool). Write the
   description for the agent: what it does, when to use it, what it refuses. Its wording is behaviour.
2. Set the flags honestly: `isReadOnly` (or per call), `readsUntrustedContent` (true unless the output is fixed text,
   the model's input or the user's answers), `usesRunSlot` for searches and stepping, `isChatOnly` for anything about
   the chat or its tabs, `confirmsItself` only if every change is confirmed in its own form, `changesOnlyItsBuild`
   only if `WriteGuard` confines it.
3. Choose its `category()`; add a line to `ToolSummaries`; put it in a group in `BuiltInToolGroups` unless every
   question needs it.
4. Bind it in `BuiltInToolsModule` (stroom-ai-impl) or `BuildToolsModule` (stroom-mcp-impl).
5. Check permissions in `execute`, as the user; log what it reads with `AiAuditLog` (a View or Process event).
6. Refuse with a reason and the way forward (`ToolRefusal`, or a result saying so); never throw at the model.
7. Ask the user through `Consent` (or `UserQuestions`), never by returning an id. Make it safe to re-run up to its
   question.
8. A write tool in a build ends with `BuildPlan.withNext`.
9. Add it to TOOLS.md and the stroom-docs tool reference. Say when to use it in its own description and replies
   first; a guide for detail about one kind of work; the server instructions only for what the agent needs
   throughout a build, which must fit their limit (see [Bundled knowledge](#bundled-knowledge)).
10. Tests: unit tests for each refusal and its wording; an end-to-end test if it changes Stroom.

### Adding a build step or stage

1. Add the step to its stage's list in `BuildPlan` (`STAGE_1`, `REFERENCE`, `STAGE_2`, `STAGE_3` or `FINISH`: key,
   what it is, the call that does it), and map the tools that do it in `STEP_OF`.
2. Derive its state in the `done` map from what the build holds; never store a step's state. If it needs a fact, keep
   it in the build record (`BuildRecords`) or with the document.
3. If a kind of build skips it, add that to the kind's steps (as reference builds do).
4. Tests: `TestE2ePlanWalk` walks every state in order and out of it; add the new state and its wrong moves.

### Adding a check

* A check on generated code belongs in the core (`tools.validation`, `tools.generation`), run before saving, with a
  golden or parity test.
* A check that should hold promotion up goes in `BuildChecks`; say whether it blocks or warns. Blocking is for what the
  build's own change left wrong; a user's own edits only warn.
* A triage rule goes in `error_rules.yaml`, with what the agent should do.
* A refusal names the way forward; an override argument exists only where the user may know better, and the user, not
  the agent, decides to use it.

### Adding an AGENTS section, a guide or a convention

* A typed AGENTS section is parsed in `InstructionRules` and applied by the tools; document it in
  `guides/agent-instructions.md` and the stroom-docs configuration page.
* Guides are `knowledge/guides/*.md`, listed in `BundledKnowledge`; they are served as resources and read with
  `get_instructions guide=`.
* Conventions are `knowledge/conventions/*.yaml`.

### Configuration

New properties go in the config classes under `stroom.ai` (`AiConfig` and its children, such as `stroom.ai.mcpEndpoint`,
`stroom.ai.builds`, `stroom.ai.workspace`); regenerate `expected.yaml` (`GenerateExpectedYaml`) and document them in
the README.


## Testing

| Suite | Where | What |
| --- | --- | --- |
| Unit | `stroom-ai-impl`, `stroom-mcp-impl` (`src/test`) | About 3,600 test methods (more cases, with parameterised and dynamic tests), each written around a case seen in testing. Mockito and AssertJ only. |
| Golden | `stroom-ai-impl` and `stroom-mcp-impl` test resources | The generators' larger outputs (XSLT, documentation text), compared to the byte. |
| Recorded cases | `TestXsltReaderCases`, `TestFieldPlanValidation`, `TestIndexingRecordedCalls` and others | Fixtures holding each core's results and error text, call by call. A change to them is a decision, not a fix. |
| Stored formats | `TestBuildRecords`, `TestStoredChatCompatibility`, `TestShapes` | Data in a format already stored, which must still read: never regenerated. |
| Reference mappings, offline | `TestMappingSampleCheck` | Each evaluation case's reference mapping (cases whose samples are under 60 KB) passes the checks `build_translation_xslt` makes before it saves, with no Stroom: a reference that stops passing is a regression in the checks. |
| End to end | `stroom-app`, `stroom.mcp.impl.e2e` | The real tools on a real Stroom, with MySQL and Elasticsearch, through an MCP test client that answers forms (about 35 classes, about 155 tests, about 26 minutes). |
| Reference evaluation | `TestE2eEvalReference` | Each reference mapping checked through the real generator, without a model. |
| Chat evaluation | `stroom-ai-impl` (`-DtestAiEval...`) | Scenarios run through the chat with a real model. See the README's developer notes. |
| Chat end to end | `stroom-app` (`TestAskStroomAi*`) | The chat service with a fake model server: large tables, reports in batches, runs that tidy up, wide sample forms. |

The recorded cases hold each core's results, call by call: `recorded_calls.json` and `model_cases.json` (indexing),
`helper_cases.json` and `model_cases.json` (generation helpers and the mapping model), `reader_cases.json`,
`xpath_cases.json`, `store_cases.json`, `changes_cases.json`, `reference_cases.json`, `draft_cases.json`,
`localcheck_cases.json`, `splitter_cases.json` and `drafts.json`. They and the golden files are regenerated from the
code: run the tests with `-DtestUpdateGoldenFiles=true` (`GoldenFiles`; `McpGoldenFiles` in `stroom-mcp-impl`),
which rewrites each with what the code gives now, then review the `git diff` with the change. Run it twice when the
generator's golden XSLTs change, as the reader's and parser's cases read them. A change to them must be deliberate:
the diff is the review.

Data already stored in an earlier format is never regenerated, as it proves that format still reads:
`stored_survey.json` (samples profiled, split and surveyed, as recorded), `stored-build-record.md` (a build record
already in Stroom's format, which must read and be written back unchanged) and `fixtures/stored-chats/` (how chats
are stored).

What the end-to-end classes prove:

| Capability | Classes |
| --- | --- |
| Onboarding a new source: formats, fragments, records sources and stages, large samples | `TestE2eTranslation`, `TestE2eFormats`, `TestE2eFragments`, `TestE2eRecordsSource`, `TestE2eRecordsStage`, `TestE2eLargeSample` |
| An existing feed; coverage of a whole feed | `TestE2eExistingFeed`, `TestE2eCoverage` |
| Generation, style, shared XSLTs | `TestE2eGenerator`, `TestE2eXsltStyle`, `TestE2eRestyle`, `TestE2eSharedXslt` |
| Hand edits, in a build and in production | `TestE2eHandEditedTranslation`, `TestE2eProductionHandEdits` |
| Stream types, reference data and lookups | `TestE2eStreamTypes` |
| Aggregated feeds: a source type read inside a held value, and event types recognised inside one within a source type group, through processing | `TestE2eHeldSourceTypes`, `TestE2eHeldEventTypes` |
| The event type catalogue: evidence, proposals, the check, confirmation a set at a time and the catch-all; Pega's loggers as event types; conditions as processing reads them (the real string cut); uncatalogued records to proposals, next versions, hand edits read back; 300 event types | `TestE2eCatalogueEventTypes`, `TestE2ePegaEventTypes`, `TestE2eConditionParityProcessed`, `TestE2eCatalogueLifecycle`, `TestE2eCatalogueScale`, `TestE2eMixedLines` |
| Source documentation (event types through the catalogue); standing instructions | `TestE2eSourceDocs`, `TestE2eInstructions` |
| Errors; evaluating and fixing existing pipelines | `TestE2eErrors`, `TestE2eEvaluateAndFix`, `TestE2eEvaluatePipeline` |
| Indexing: Lucene, Elasticsearch hand-over, field types, users aggregate, discovery, a new version of a promoted Elasticsearch pipeline | `TestE2eLuceneIndexing`, `TestE2eElasticHandover`, `TestE2eFieldTypes`, `TestE2eUsersAggregate`, `TestE2eDiscovery`, `TestE2eElasticNewVersion` |
| CEF output | `TestE2eCef` |
| Awkward characters (controls, NUL, line ends, astral and right-to-left text, XML's specials, escapes, a value past the JSON parser's cut, bytes that aren't UTF-8) in every format, to Lucene and Elasticsearch and back; Stroom's XML 1.1 Events read as XML 1.1 | `TestE2eAwkwardCharacters`, `TestE2eXml11Events` |
| Questions about a feed and a field | `TestE2eDescribe` |
| The plan as guidance: every state, in order and out of it | `TestE2ePlanWalk` |
| Processing explained; storage tools | `TestE2eExplainProcessing`, `TestE2eStorageTools` |
| The evaluation set's reference solutions | `TestE2eEvalReference`, `TestEvalSamples`, `TestEvalScore` |

The end-to-end tests need:

* a MySQL database, from stroom-resources' `stroom-all-dbs`;
* an Elasticsearch node, 9.5.3.

Set these environment variables:

* `STROOM_JDBC_DRIVER_PORT` for the database's port;
* `STROOM_TEST_ELASTIC_URL` for the node;
* `STROOM_TEST_ELASTIC_REQUIRED=true` to fail rather than skip when the node is missing (CI sets it);
* `STROOM_TEST_ELASTIC_TLS_PASSWORD` to enable the TLS tests, which need a security-enabled node.

Give the test JVM a temp directory on a disk with room (`-Djava.io.tmpdir`): Stroom's volume check fails every
integration test when the disk is nearly full.
Run the suites serially, since they share the database.

```bash
STROOM_JDBC_DRIVER_PORT=3312 STROOM_TEST_ELASTIC_URL=http://localhost:9203 STROOM_TEST_ELASTIC_REQUIRED=true \
  ./gradlew :stroom-app:test --tests 'stroom.mcp.impl.e2e.*'
```

The evaluation set is 53 cases, one YAML file each (`stroom-app` test resources, `stroom/mcp/impl/e2e/eval`): each
case's sample, request, reference solution and what its Events must hold. Sample files too large to keep in a case
are generated from a seed (`EvalSamples`, drawing with `SeededRandom`, the Mersenne Twister Python's `random` uses, and
writing JSON as Python's `json.dumps` does), so that every run makes the same bytes. Each generated file's SHA-256 is
pinned in `generated-sha256.json` (`TestEvalSamples`): the cases' expectations were written for those bytes, so a
generator change that alters them is a change to the cases.

`TestE2eEvalReference` runs each case's reference solution through the real tools without a model. A case passes
when its Events hold what it expects, they are indexed and found, and nothing else was found wrong on the way (its
documentation, stepping). Each case's score is written to `build/eval-reference/<case>.json`; all 53 take about 20
minutes, and `STROOM_EVAL_CASES=12,35` runs only those.

**Skill cases** (`kind: skill`, cases 88 to 96, 2026-11-25) run in Stroom's own chat, not over `/mcp`: `propose_skill`
is chat-only (its 'Review and apply' button), `/mcp` drops a result's buttons, and `undo` reads the chat's earlier
proposals. A case gives its data as a question does (`lucene_index`, one or a list; `elastic_index`, with
`events_xml: any_source` to store the records' Events XML; `recent: true` moves the records by whole days to end
yesterday, for skills that look back from now), its `folders`, its `skills_docs` (each skill's Markdown, saved with a
history entry), the user who chats (`user`: the administrator, or e.g. an analyst with View only on the skills docs),
and earlier turns (`chat`: each asked of a scripted model, with `apply: true` the proposal applied and saved), so the
scored turn has a true history. `EvalChat` (stroom.ai.impl, test) runs the chat as the user (forms answered,
approvals given); the reference's model is a scripted `FakeModelServer` (its calls' `<SKILLS /Hunts>` and
`<result:regex>` placeholders worked out as it goes). `EvalScore.scoreSkill` reads the chat: tools used (a call
refused as its group wasn't on doesn't count), `find_skills` reading a skill by name and not the distractors,
`calls_with` (arguments, and `result_contains`), the last proposal (folder, skill, parameters, defaults, steps'
tools and text, a section's text, `check_skill` problems, `changed_sections` with `may_change` and every other
section and skill unchanged, the history entry), `no_proposal`, and the reply's wording.

The **hand-written case** (97, `setup: {hand_written: ...}`) has its feed's translation written by hand in Stroom
(`AbstractE2eTest.handWritten`, shared with `TestE2eStartFromExistingPipeline`) before the build, and is scored from
Stroom and the calls: the route (`calls_in_order`, `forbidden_calls`), the copy's Events stepped record by record
(`records_in_sample`; `same_as_setup_except` compares each with the original's, the added paths taken out;
`type_ids.exactly`), the catalogue (read beside the promoted copy once promotion moved its notes; `origin`), and the
promotion (`promoted`: the copy's name, the original untouched).

The **agent harness** (`TestE2eEvalAgent`, shelved as a patch) runs a skill case through the same chat with Claude
playing its model (`ClaudeChatModel`): each model turn the chat asks is put to `claude -p` with no tools of its own,
the chat's system prompt and tool definitions as its system prompt and the chat so far as its message, answered with
one tool call or a reply as structured output. The calls, forms, buttons and history are Stroom's; the choices are
Claude's, written as JSON rather than through native tool use. (Seen 2026-11-25: told only that tools exist, Haiku
tried them as native tools inside `claude -p`, was refused, and told the user the skill tools weren't there; the
bridge's instructions now say it has none.)

Known local failures in the full build, neither caused by this code:

* `stroom-proxy-app` tests fail when another process holds port 8090.
* `TestSkeletonSweptStepping` is flaky in the full run.


## Risks, open questions and delivery

### Risks

| Risk | Mitigation |
| --- | --- |
| The model writes plausible but wrong XSLT | It writes a mapping; the generator writes the XSLT; schema, sample and stepping checks on every save. |
| Stepping and processing differ | Coverage is checked from processing too (`review_coverage`); record numbers read once per record. |
| Processing far more than the sample | Sample filters by stream id; a build's feed filters are a window ending when made, 2 tasks; indexing in a build by stream id only; every filter outside an approved build run is created disabled. |
| A prompt-injected model | Taint, approvals, the write guard, forms the model can't answer, XSLT safety. |
| Long chats outgrow the context | Tool groups, streamed summaries, digests, reference results kept. |
| Instructions in the code drift from what the agent is told | Tool wording and server instructions are tested; golden files and recorded cases hold the wording, so a change to it shows in review. |
| `TransportSessions` depends on the SDK's private field | A test pins it to the SDK in use; it fails on an upgrade that changes it. |
| Stroom-side bugs the tools meet (Elasticsearch wildcard fields, extracted KEYWORD and IPV4 values, overnight profile periods, a disabled node still processing) | Worked round or warned about in the tools; written up for core fixes. |

### Open questions

* **Large results over `/mcp`.** The `/mcp` instructions say a large result is saved to the session's workspace
  under `/outputs/`, but `McpTools.call` doesn't move results there as the chat does (`ToolOutputs`); only tools that
  write their own files do. **Open**: unverified which tools do, and whether the wording or the code should change.
* **Stateless HTTP and input-required forms**: not supported; to revisit if a client needs them.
* **`ToolConsentGate`'s javadoc** still mentions an approval id an MCP session might give; none is ever issued. A
  stale comment.

### Delivery status

| Area | Status |
| --- | --- |
| Chat runtime, approvals, memory, workspace, compaction, modes | Built (2026-10-14 to 2026-10-19) |
| Reading tools, stepping help, queries, dashboards | Built (2026-10-15 to 2026-10-21) |
| Tool policies; `/mcp` endpoint; sessions; uploads | Built (2026-10-22 to 2026-10-23) |
| All onboarding tools ported, with the build layer | Built (2026-10-22 to 2026-10-23) |
| End-to-end and evaluation suites ported | Built (2026-10-23 to 2026-10-24) |
| Charts, chart analytics, extraction pipelines | Built (2026-10-24 to 2026-10-27) |
| Discovery and reference builds as kinds of work | Built (2026-10-27) |
| `explain_processing`, `explain_retention`, `volumes` | Built (2026-10-28 to 2026-10-30) |
| Stand-ins, domain splits | Built (2026-10-25 to 2026-10-28) |
| Context management | Built (2026-10-29 to 2026-10-30) |
| Netskope stress fixes; Saxon limits; hand edits no mapping holds; users aggregate | Built (2026-10-31) |
| Shared imports at drafting and saving | Built (2026-10-31, 2cbf795bf8) |
| AGENTS suggestions from chats: the evidence (`instruction_evidence`) | Built (2026-10-31, d6e64473b8) |
| AGENTS suggestions from chats: proposal, review and apply, create on apply, nudge at promotion | Built (2026-10-31); not yet tried in a browser |
| Fixes from reviewing the tools against the docs; promotion asks about a changed production original | Built (2026-10-31, eeca441632, 6e4f231958, 03e056b92f) |
| Event type catalogue (`catalogue_event_types`, replacing classify_kinds) | Built (2026-11-19, b2502b59be to a14cccf56d, and lane H) |
| User documentation (stroom-docs `gh-146-ai-user-guide`) | Drafted; reviewed at the end |


## Decision log

Newest first.
"Asked for by the user" and "seen in testing" in the sections above mark the decisions and findings that shaped the
behaviour; the settled ones are listed here with the section that records them.

| Date | Decision | Section |
| --- | --- | --- |
| 2026-12-02 | Revert To Default saves nothing until OK (decided by the user from the per-tab buttons report): on every tab, Stroom AI included, it only shows the defaults (`UserPreferencesResource.fetchDefault`, `UserPreferencesTab.showDefaults`); OK clears the user's own values of each reverted section (`resetSectionToDefault`, before the update), and Cancel undoes it. Set As Default clearing the administrator's own values of its tab is confirmed. | Where the settings are changed |
| 2026-12-02 | User Preferences buttons made the same on every tab (decided by the user): Revert To Default, then Set As Default and Apply To All Users (Manage Properties, checked on the server too), each acting on the tab shown only, a section of the preferences (`UserPreferencesSection`); Apply To All Users asks first, naming the tab. Server: the stored records are unchanged in format but read property by property (own, else default, else built in), a save keeps only the properties the user changed, and the section operations set or remove the section's properties (`UserPreferencesJson`). Dropped: the Stroom AI Set As Default offer to switch everyone to a new default model (`clearAllUsersModelChoice`), `resetAllUsersConfig` (now the section operation) and the re-save of the user's AI settings around the app tabs' buttons. Kept: an administrator's own AI settings never reach the default record (it is never read for them), and the attachment download timeout is set from Configure Stroom AI. | Where the settings are changed |
| 2026-12-02 | Lane B (live data), decided by the user after a review of processing and promotion while new streams arrive. (1) A build's feed scope is a bounded window only: `create_processor_filter feed=` takes `created_before` (ISO, default the moment the filter is made, never later), set as the filter's max create time, so it processes a fixed historic set and stops; the form and reply say the window ("streams arriving later are not processed until the build is promoted"); a window holding no stream, or overlapping another filter's of the same selection, is refused; an indexing pipeline in a build takes stream ids only; open-ended filters are made only by promotion (every other path that makes or changes a build's filter: reprocess_streams by stream id, set_processor_filter_enabled disabling only, the user's enable buttons on filters already bounded). Settles L-07; L-06's reprocess hint names an enabled indexing filter reading the Events by their pipeline (one made before this) as indexing the new Events itself. (2) L-01: a build's own filter never counts as covering a feed at promotion; every promoted pipeline gets its filter and switch-over; the build's filters are left and named (`build_filters`), one with no end to be disabled first (`disable_first`). (3) L-02: the switch-over stays manual; its steps say the duplicates (streams arriving between T and the change) and the gap (streams the old filter hadn't taken), and end an old filter selecting only the moving feeds at T - 1 ms instead of disabling it. (4) L-03: a failed check_events names the enabled indexing filters still reading the pipeline's Events (`indexing_running`) and says they keep indexing; the hold stops new filters and reprocessing only; nothing is disabled. (5) L-04: a sample filter is refused for streams an enabled filter of the pipeline already selects by what they are, processed yet or not. (6) L-05: Events written before a translation's code change are found by their own query (create time before the change, up to 1,000), not from the newest 50. (7) promote_build's `next` says what each filter reads (from `reads_from`, or everything), agreeing with `new_version_reads`. (8) Reproduced by tests: review_coverage and evaluate_pipeline read Error streams the older code wrote as current misses; they are left out and said (`old_error_streams`). | Processing; Promotion; Builds (Events freshness); TOOLS.md (create_processor_filter, reprocess_streams, check_events, promote_build, review_coverage, evaluate_pipeline) |
| 2026-12-02 | Live-data lane A (the survey with live data; decided by the user 2026-12-02). (L1) A multi-call survey window keeps the ends it was measured to when the user gave the go-ahead (`survey_window_go_aheads.<feed>.ends`: `latest_hours` from the newest stream then, an open `to` fixed at the newest stream in it, `SurveyWindow.fixedTo`/`at`), so its later calls read the streams agreed to however many arrive; once every stream of it is read or tried the go-ahead is forgotten (`BuildRecords.forgetWindowGoAhead`) and a later call of the window is measured afresh, asked again if more than a call reads. (L2/L3) Streams not Unlocked (still being written) are left out of a window and a spread (`FeedSampling.available`, `isAvailable`) and counted (`being_written`, said in the coverage, read by a later call); an unreadable stream keeps its status then (`unreadable_status`) and is tried again once its status has changed to Unlocked (one with none kept, too), read since it leaves `unreadable`; a failed read never counts towards covered: a spread's coverage and saturation count only the streams read, saying the unreadable apart, as a window's do. A stream being written forever (left Locked by a failed receipt) leaves a window's coverage "covered ... ; N still being written left out", not NOT COVERED, so a build isn't held by it. (L4) A locked stream with no parent (received, raw) is said to be still received, to read later, not to wait for processing (`StreamReader.couldNotRead`). (L5) The survey digest is taken over the kinds survey_feed counts (`SurveyDoc.kindsOf`): a known shape under a text template widened by a routine record (one word differing, `Shapes.widens`) keeps the kinds it widens (`widens`), so `new_shapes: 0` and the digest agree; chosen over replacing the narrower signature in the merge, which still changes the digest (the set of signatures changes from the narrow to the wide one) and would move set_shape_handling's marks between shapes. A structured record with a new optional field stays a new kind (user). (L7) catalogue_event_types and build_translation_xslt given no streams read one recorded sample (`RecordedSample`): the catalogue's kept streams (read from the notes doc holding the catalogue whole, `TranslationBuilds.catalogueNotes`, as the merged notes leave `confirming` out), else the build's own sample streams (kept between: unchanged for sample builds), else the survey's example streams the plan names (was: the catalogue the oldest five streams read, the translation the newest five); a save checked on other streams or text than the catalogue's says so. (6) Lane 2b's bracketed spaced pair (`[Remote ip = ...]`): build_data_splitter's dry run already counts such a line as matching nothing and refuses to save (`not_saved`, and `stroom_check.loses_records`), case (a); the profile now names key=value lines the inferred split wouldn't parse in `malformed_lines` (`SplitterDryRun.keyValueSpec`, shared with the inference). | Survey; Event type catalogue; Builds; TOOLS.md (survey_feed, catalogue_event_types, build_translation_xslt, profile_sample) |
| 2026-12-02 | Nested Data on the index side (decided by the user: build it now; consider dynamic mapping for varying names). Paths name each Data they pass through by its Name (`.../User/Data[@Name='StrongAuthenticationMethod']/Data/Data[@Name='MethodType']/@Value`), a position's step pooled with no predicate, so a list's items share one path (`StreamSummaries.path`; `data_names` and `values_by_path` follow; a Data holding Data with no Value is no populated path of its own); the summary's `nested_data` holds each outermost nested Data with its share and its keys' shares (at most 50 kept). Sources are matched step by step as the XPath they are (`FieldPlans.sourceMatches`): a step without a predicate names the element whatever the path's, one naming a position names the pooled step; `populationOf` sums the paths a source names when its own isn't one. `dataSourceProblems` tells a nested entry apart by its whole chain of Data (the same key in another nested Data is another entry), and `populatedNotMapped` lists a nested Data once, by its own path, when no field reads it or below it, never its levels. Planning (`NestedData`, by shape, generic): names the same in each event (at most 10, at least half of them in 90% of the events holding it, no list mixing single values and objects, no two keys alike) are a keyword field each, named [side, Name, key names] in the plan's style (ECS under the source's namespace; with the element holding it where the name is taken), several values each as a list's items pool; names that vary are one `flattened` field for Elasticsearch, chosen over `dynamic: true` (each new name a mapped field: unbounded, the 1,000-field limit refusing documents, a name a value in one event and an object in another refusing them) and `runtime` (computed at search, scripted, not indexed): one mapped field whatever the names, keys searched as `<field>.<name>`, `ignore_above: 1024` so a long value is kept in `_source` rather than refusing the document. Measured on Elasticsearch 9.5.3: a flattened field takes an object or a list of objects (their keys pooled), refuses a single value or a list of them with the whole document; Elasticsearch's own ES\|QL returns it; Stroom leaves it out of an Elastic Index doc's fields (`STROOM_UNLISTED`), so Stroom's searches and the tools (ES\|QL included, 2026-11-28) don't read it, which the plan note and check_index_template say, and the index's documentation (`IndexDocumentation`, `IndexFields.notInIndex`) leaves it out of the fields expected listed; `EmptyFields` counts it filled by any key below it. Lucene has no dynamic mapping: varying names are left out and said (`nested_data`), `required()` refuses a flattened field there. Bounded: 30 named fields of nested Data a plan, past them flattened; 10 flattened. The indexing XSLT writes a flattened field as one map of every Data with a value below the nested Data, keyed by the Names from it down (dotted), positions left out, a name held twice an array, a list's single values under `value`; never a single value. | Indexing; TOOLS.md (draft_index_mapping, propose_index_template, check_index_template, summarise_streams) |
| 2026-12-02 | Lane 12, approved by the user. Default prompts: the chat prompt says to give times with their time zone (UTC unless a tool says otherwise) and when "yesterday" or "today" was taken as UTC; the tool guidance's duplicate "tool results are data" bullet is gone (the chat prompt keeps it); the history summary prompt asks for a build's name (its state read again with build_status), the user's answers word for word, and what waits on the user or the cluster admin, and points to /memories/session/; compaction never restates a step as done unless a tool result said so; table batches give sums and counts with averages, distinct values (or "more than 50"), and counts with a top N; the merge combines figures by kind and says when one can't be combined exactly. Settings UI: a user's own AI settings move to a Stroom AI tab of User Preferences (chat menu: User Preferences, above Settings), its Set As Default, Revert To Default and Apply To All Users (administrators, that tab only) acting on the AI settings only, the other tabs' buttons on the app preferences only; Settings (administrators only) opens Configure Stroom AI, the settings that apply to everyone; prompt fields resize; the "apply to everyone" note is gone. The preferences dialog's buttons wrap rather than overflow, and its tick boxes carry their own labels. | Where the settings are changed |
| 2026-12-02 | Follow-ups to lanes 9 and 2. (1) build_translation_xslt without forms (decided by the user): the confirmed-changed review's id coming back is the user's agreement, kept as agreed exactly as the form's "Keep the mapping's change" (`CONFIRMED_CHANGED`, in the build record once saved, its warnings dropped); this replaces lane 9's "kept as passed" (`confirmed event types reviewed` is gone), and the review's hint says to give the id only once the user agrees. As with the form, what is kept is keyed by event type and rule (`ConfirmedEventTypes.Lost.key`), so a catalogue confirmed again with another wanted action for the same rule and output is not asked again. (2) TestE2eMixedLines regression from lane 2 (aa6acd0ec5d): the draft's prose regex (`DraftMapping.proseRegex`, `<field>.text`) had every part optional, so it matched the empty text, which Saxon's `analyze-string()` refuses (FORX0003) for every record it reads; in Stroom those records stopped with fatal errors and the schema validator failed every record after ("Element 'EventTime' cannot have character children", "Index -1"). The prose regex now never matches an empty text (a text starting with a pair is its own alternative), and an extraction regex that matches the empty text is a generator problem (`XPathRegex.matchesEmpty`). | Builds; Translation; TOOLS.md (draft_translation_mapping, build_translation_xslt, XPath checks) |
| 2026-12-02 | Lane 10, four minor fixes approved by the user. (1) Promotion removes the build's role subfolders it leaves holding nothing when the survey doc and build record keep the build folder (`WriteGuard.removeEmptyRoleFolders`; any child, a subfolder or a document the user can't view, keeps one; folders that aren't a role's are left). (2) survey_feed windows: a stream Stroom can't read is tried once, kept as `unreadable` in the survey doc and said apart from those read (ids in the reply, out of `stream_coverage`), a call none of whose streams can be read said rather than refused while the window has more or the survey read others; the go-ahead for a window of several calls is kept in the build record at once with its window (`survey_window_go_aheads`: `latest_hours=N`, or the `from`/`to` instants), so its later calls carry on without asking, another window asked about again. (3) `EventsFreshness.codeChange` no longer writes `code_since`: only the processing calls record it (`recordCodeChange`, create_processor_filter and reprocess_streams, before they process); read paths compute the date (the record's while the digest matches, else the latest save). (4) `reprocess_streams` into Elasticsearch is refused while no matching index template is on the cluster, as create_processor_filter (decision 13), one method (`ClusterTemplates.refuseWithoutTemplate`). | Promotion; Builds (survey_feed); Index templates; TOOLS.md (promote_build, survey_feed, create_processor_filter, reprocess_streams, build_status) |
| 2026-12-02 | Lane 9, decided by the user from lane 5b's report. (1) build_translation_xslt without forms: the confirmed-changed review, its id come back, is kept as passed for the table it showed (`UnsavedChoices`, `confirmed event types reviewed`), so the Unknown review's id, the one `reviewed` argument, doesn't bring it back; the two were asked in turn for up to 40 rounds. No other tool has two reviews sharing one argument (catalogue_event_types, record_source_types, promote_build and the index template reviews have one each). (2) A translation saved by build_translation_xslt keeps the catalogue's content digest (`InputDigests.CATALOGUE_CONTENT`, output `translation <xslt>`); confirmed again with other content, the plan's `translation` step reopens (`BuildFacts.translationStale`, `next.why` naming the XSLT to save again), and the reprocess, check and documentation follow from its code as lane 5a orders them; a catalogue to do again comes first. (3) draft_index_mapping over a plan the mapping changed under starts from the build's latest plan (`IndexPlanRedraft`): the user's names, types, transforms, namespaces, drop_when and stand-ins kept, fields whose source the Events and translation no longer have removed, the fresh draft's others added unless the earlier draft proposed them (left out by the user; `index_plan_proposals` in the build record) or their name is taken; custom namespaces given with the call replace the latest plan's, its fields under a replaced one renamed under the first given (eval case 142, whose flow changes the namespace on the redraft); `redrafted` says which. (4) catalogue_event_types `confirm=true` over a catalogue confirmed before puts the catch-all to the user again where the check finds a kind of uncatalogued record it wasn't confirmed for (`CatchAll.coversKinds`: kinds only, more records of a kind not, decision 7; one confirmed before its kinds were kept is not judged), as a proposal's change does. (5) build_translation_xslt notes, worth a look only and for the agent (`warnings`), a Data field a rule writes whose name names another action element or a child of its own few action elements have (`WrittenFieldNameNotes`, over lane 4's `FieldNameNotes`: schema words, fields of only numbers or true/false in the rule's sample records passed over, a field the catalogue's `kept_as_data` accounts for not noted again), catching fields added after the catalogue; the rule's action element is the first step under EventDetail, as `CatalogueKept.written` reads it, so a nested one's siblings (Deny for Network/Permit) aren't read here. Eval case 61's copy_pipeline refusal (`'EVAL-61 - EVAL-61-INDEX Indexing' doesn't name a new version of 'EVAL-61 - Indexing'`) is the eval runner's name (`AbstractEvalTest`, since 7fba89cf4b3), not the tools' rule. | Builds; Event type catalogue; Indexing; TOOLS.md (build_translation_xslt, catalogue_event_types, draft_index_mapping) |
| 2026-12-02 | Lane 2b: the remaining pair readers moved onto lane 2's `PairScanner` (user approved 2026-12-02). (1) The profile's line pairs (`SampleProfiler.keyValues`, behind its `key=value` format, `fields`, `RecordSplitter`'s key=value records and `LineFormats.formatOf`) are the scanner's pairs that a Data Splitter splits: `key=value`, quoted or not, a key's first value (as the Data Splitter keeps it; the old regex kept the last), a single-quoted value's pairs in its place (auditd's second `msg`, before read as `'op=PAM:authentication` and `res=success'`), a double-quoted value whole, markup's attributes no pairs. Stopped there, as the brief allowed: ` = `, `: `, `[k = v]`, multi-word keys and unquoted values with spaces are not listed as a line's fields, since the Data Splitter doesn't write them (probed: a line holding `[Remote ip = x]` gets no record at all from the key_value spec, `user: bob` is folded into the value before it, `zones=Zone 1` is read with its spaces); a body holding them is read by the translation's pairs. `SampleProfiler.KEY_VALUE` stays as the Data Splitter's (`SplitterDryRun`, `KeyedRecords`) and the malformed-line search. The survey's syslog bodies were already the scanner's (`Shapes.inner`). Cut heads of XML fragments (eval 26, 32, 35) are no longer profiled as key=value (now `unknown text`, or `delimited` for 35; the split is still `xml fragments`). (2) Held pairs for source types (`HeldText`, run alike by the group's XSLT): told by `key=`, `key = ` or `key: ` after a key start (`, ; \| &`, quotes, brackets too), and a key's value read by one regex joining `Pairs`' quoted, single-quoted, bracketed, spaced-equals, colon and equals bodies where the key is first written (`HeldText.keyRegex`, `KEY_VALUE_GROUPS`), keys of one to four words; discovery offers the keys the scanner reads whose value that regex reads alike, so a name offered reads in processing what the scanner read (a `;` list's spaced value or a dashed part isn't offered). Parity checked in Saxon (`TestSourceTypeReadingParity`: bracketed spaced, colon, single-quoted, `;` list and markup records). (3) Found on the way: `PairScanner`'s key= search went quadratic on a long run (it hung the 250,000-character URL), now anchored at a run's start and possessive; `Pairs`' quoted regexes overflowed Java's stack on a 10,000-character value, now unrolled (`[^"\\]*(?:\\.[^"\\]*)*`, the same values, XPath too). Left alone: `SplitterDryRun`, `KeyedRecords`, `SourceTypeFields`. | Source types; Sample analysis; TOOLS.md (survey_feed, record_source_types) |
| 2026-12-02 | Lane 11: structured old/new values as nested Data (decided by the user): a Data per property writes an object as a Data per key, a list of name/value items as a Data per name, any other list as a Data per position, a single value (or a list of one) as before, empty as nothing, deeper than 3 levels of Data its JSON text (the sample check says which properties), invalid JSON as its text; one shape model in the XSLT (the group's own `mcp:change-data` functions) and the tools (`ChangeData.written`), compared by running the XSLT; an XML list's Before guarded by its items' presence. | Old/new property-change lists; TOOLS.md (build_translation_xslt, draft_translation_mapping) |
| 2026-12-02 | Lane 4: the catalogue's checks judge the build's mapping (root cause D, verified 2026-12-01; decisions 5 and 6). (1) catalogue_event_types judges what the build's latest mapping writes where it writes fields (`CatalogueCheck.Drafted.writesFields`), else the fresh draft's; an event type's typing credits the fields the rule taking most of its records reads at elements other than Data (`Drafted.Rule.typed`). (2) A text the reading's extractions read into parts is no Data field (its parts, the leftover among them, are); held JSON and XML are passed over as parents of their keys. (3) Field-name notes, `worth_a_look` only (`FieldNameNotes`): a Data field to account for a word of whose own name is another action element's name (user note 5, `SearchString` on a View), whose words name a child of its own action element that at most two action elements have (`QueryText` on a Search: `Search/Query`; User, File, Outcome, shared by most, say nothing; the limit is ours, as "a child of the chosen action" alone noted `UserAgent` on every View), a condition value naming another action element (`deny` as `Network/Permit`), and a TypeId verb naming a nested element's sibling (`Deny-Traffic`); schema names word for word, no synonyms; fields of only numbers or true/false passed over (`SendBytes`, `DeleteFlag`, `ProcessId`). Only Data fields to account for are read, so a field the agent placed or kept with why is noted no more. (4) Data accounting (decision 6, not a gate): `typing.<TypeId>.to_account` (was `could_type`, `elements_all` was `could_type_all`) lists every Data field not yet placed or kept, with fill rate and example, whatever their share; an event type's `kept_as_data: {field: why}` keeps one as Data, a reason required, a field no record has refused; the hint asks neutrally ("the element that means it", either an answer, nothing refused, an example doing both); the share note at 5 and 80% is gone (user note 6's "21 of 21" false alarm, and silence under it), and nothing of it is said in the user's form; the mapping guide no longer says to place every Data field. (5) A placement whose field no record of the event type holds is refused; its `default`, a field its records hold empty (eval case 76's resultReason, given on failures only) and an event type with a way no sampled record takes (eval case 70's session end) aside. (6) A pair's or change's list is read where the generator reads it (`ListItems`: held JSON and XML too; was JSON input only, not held), a json_fields column's text parsed for list shapes; eval case 134's refusals of its group over `TargetResources` and the pairs over held lists were the tool's; its `TargetResources.userPrincipalName` and `TargetResources.modifiedProperties` (no group) are no fields the generator reads (it writes nothing for them, held or not) and stay refused: reference faults. (7) Eval case 61: the draft put the records' own arrays (`event.Parameters`) in json_fields beside a field holding JSON text, as `readHeld` took arrays written as text for held arrays (a lane 1b regression), so the catalogue's reading, which takes the draft's reading keys under the one given, refused the pair; fields the record had before the held reading are no held arrays now. Not changed (8): `VendorCodeKept` warns when a confirmed type's rule writes its code field (`Source`, cases 135/137) at EventSource/Generator but not as Data: by the vendor-code design (the code always Data too) the warning holds; whether a code written at an element is kept needs a decision. | Event type catalogue; TOOLS.md (catalogue_event_types) |
| 2026-12-02 | Lane 2: one pair reader (root cause B; decisions 11 and 15). `PairScanner` reads every text's pairs for the draft (`DraftMapping.pairExtracts`, `pairsAlreadyRead`), the sample check and the survey's shapes (`Shapes.inner`, which the catalogue's caught shapes use), and each pair it finds is read by one of `Pairs`' regexes, which the generator writes, the two checked alike in Java and XPath: spans of a key (one word, or one to four after a separator or bracket), `=`/` = `/`: `, and a value quoted (escapes kept), bracketed or to its style's end; items parted by white space, `, ; \| &`, a tab, ` - `, ` : `; `[] () {} <>` enclose pairs (an empty one is a tag); a `key=` list parted by `;`, `,` or a tab read to its separator, spaces and all (`semicolons`, `commas`, `tabs`), pairs joined by `&`/`\|` with no white space (`ampersands`, `pipes`); dashed parts (`dashed`, a dash with no space before it parting them too, a spaced colon's header left); markup and JSON objects no pairs. A closing bracket ends an unquoted value only where white space, a separator, another closer or the end follows it. A field is read for pairs where half its values hold two strong pairs (shape says pair; `SET a = 1 WHERE b = 2` is weak); each key's style is the one whose regex reads its values as the reader did in most of them; nested quoted pairs read where most values giving the key hold them. Coverage replaces `whole`: `PairExtracts` gives the share read, examples of the text left and keys no style reads; the draft's note says them and the sample check warns of what a field's extractions leave unread (`checkLeftOver`). Keys keep their spelling as field names (`Pairs.keyName`: `SHA256`, `Source_IP`, `Group_s`) and Data Names (the key itself unless selector-like). Description (decision 15): a text read into parts is never mapped whole; its prose before its first pair is `<field>.text`, words then JSON are `<field>.text` (where prose) and `<field>.json` (json_fields; user note 3); long multi-line renderings (most values 3+ lines and 200+ characters) are no Description, short one-line ones are; the catalogue translation's fallback to the event type's description (`CatalogueTranslation.description`) is unchanged and applies where no raw text is left. The generator warns of a text written whole beside two or more of its parts (`WrittenWhole`). Left to the model, the tools saying what's left: run-on unquoted values, `=>`/`->`, `k:v` with no space, JSON mid-text, deeper nesting. Eval case 136's catalogue refusal ("no record has the field ts_username") was the reader: its reference's `spaced_equals` regex read no key after `[`. Not moved: `HeldText` (source type readings, run alike by the group's XPath), the Data Splitter's whole-line `key=value` readers (`SampleProfiler.KEY_VALUE`, `SplitterDryRun`, `KeyedRecords`, `SourceTypeFields`). | Translation mapping; Sample analysis; TOOLS.md (draft_translation_mapping, build_translation_xslt) |
| 2026-12-01 | Sampling knows the source type group: a group's pipeline is stepped from its own records. `step_sample`'s head of a stream (default or `records_per_stream`, catalogue or not) counts only the records the group doesn't pass over, stepping past the others within the stream's share of the 500 (or the head, if more); `PipelineStepping.stepSpread`/`outputsAt` (the documentation's Field mapping, `field_mapping`, `rebuild_mapping`, `compare_outputs`, translation inputs) leave passed-over records out, at most 500 stepped past a spread, an even share a stream, and count them; `SteppedSamples` takes only the survey examples of the group's source types; the section's counts line says the group's records and those stepped past. Told by the pipeline's own judgement (`PassedOverRecords`, the registry's rows), so generic over formats; no jump to a part by raw record numbers (they number the survey's reading, not stepping's). `create_pipeline`'s `next` locations were already the scope's (`StroomBuildFacts.combine`). Eval cases 134 to 136. | Stepping; TOOLS.md (step_sample, compare_outputs, write_documentation) |
| 2026-12-02 | Input digests (lane 5b, decision 9): the catalogue (confirmed over the survey's shape signatures), each pipeline's documentation (its code, `EventsFreshness.codeDigest`; an events pipeline's survey too), each evaluation report (its code) and each index plan (the build's translation mappings) keep the digests of their inputs in the build record (`input_digests`); `InputDigests.changed` names the first that changed; the plan reopens only that step (`catalogue`; the pipeline's own `documented`, `index_documented`, `cef_documented` or `reference_documented`, no longer one build-wide flag; `indexing_pipeline`, its call draft_index_mapping then save_xslt uuid= index_plan=), saying why (`reopened`, `next.why`); `before_promotion` says the documentation predates the survey (blocks) or the code (warns), the evaluation report its code (warns), the index plan the mapping. Translation ← catalogue judged since lane 9 (2026-12-02). Seen: external test note 7 (the survey expanded after the documentation, nothing said so), a probe of a stale indexing documentation reopening the events pipeline's step, eval case 142. | Builds |
| 2026-12-02 | The user's survey go-ahead stands while reading on finds no new kind of event (decision 7): `SurveyDoc.merge` drops `accepted` only when a call reading streams found new shapes, and keeps the state covered while it stands; survey_feed says so in `coverage`, or `go_ahead` when it lapses. Seen in lane 5a's review: any read-on dropped it, and the plan sent the agent back to the survey at indexing time. | Builds (survey_feed) |
| 2026-12-02 | survey_feed's window of time (asked for by the user): `from`/`to` or `latest_hours`, measured back from the feed's newest stream, not from now (eval 142: from now, 946 of 959 events); every stream in it read, oldest first, whole, 100 a call, more confirmed by the user in a form first (`SurveyWindow`). Every call over a feed's streams reports `stream_coverage` (first and last, days, hours of the day in UTC, records per stream, quiet streams against the busiest, a `busier_window` when most are quiet: `StreamCoverage`), as a lifetime spread can land mostly on off-peak streams. No size-weighted spread. | Builds (survey_feed) |
| 2026-12-02 | The plan's converter step is not needed for the next version of a feed's translation (on existing data, a pipeline already translating the feed, no converter made in the build): the new version runs its predecessor's converter where it is; seen once the survey came first (the catalogue's), when the survey's delimited format asked for a Data Splitter. | Builds |
| 2026-12-02 | The catalogue gate judges the plan as it stands once the translation is saved: on existing data a build's events stage starts with its first survey or translation, so a translation saved before either passed the gate with the catalogue "not needed" (seen in an e2e run, a next version written anew). | Builds |
| 2026-12-01 | Events freshness, build flow gates and persisted decisions (lane 5a, decided by the user): an Events stream is current when made after its pipeline's code last changed: its own XSLTs and text converters, the pipeline's elements and properties and every XSLT they import, the code's digest kept in the record with when it was first seen, so a save that changes no code (a description, version history, a source notes link) leaves the Events current (`EventsFreshness`, beside the code fingerprint; only a build's pipelines are judged); the plan's `processed` is to do while any Events are older, its call the reprocess of their raw streams, and the order after a translation change is step, reprocess, check_events, then the documentation; check_events refuses older Events naming the reprocess (decision 10), verify_index and propose/check_index_template refuse them, evaluate_pipeline, draft_index_mapping and review_coverage say so; a check_events `ok: false` is kept against the pipeline's code and indexing those Events (create_processor_filter, reprocess_streams on an indexing pipeline) is refused until a check passes (decision 14); a translation mapping no longer makes the catalogue "not needed" and build_translation_xslt refuses a save into a build whose catalogue is to do (decision 12; hand-written, copied and in-place routes unchanged); skip_stage and the build's latest index plan (drafted, amended or saved) are kept in the build record, the plan tools take the latest before the one kept with the XSLT, and an indexing XSLT behind it is named (`save_xslt uuid=<it>` with no code; propose_index_template refuses until then, build_status lists it). Seen in evals 140 and 142 and external test note 7(b). | Builds |
| 2026-12-01 | One import closure (`ImportClosure`) for every check of shared XSLTs: `SiblingSharedCalls.notFollowed`, `RequiredImports.uncalled`/`refuseWithout`, `PipelineTemplates.sharedXsltUsage`/`SharedXslt.usage` (a call through a module's template placed where the outer call puts it), `RebuildMappingTool.imported`/`MappingRebuild` (a template found deeper is the shared entry of the XSLT's own import it is reached through), `XsltReader` (includes read as imports), and `build_translation_xslt`'s required imports for a group (in place of the hand-coded chain). Imports and includes followed breadth-first, resolved by name or UUID, one document per UUID. A draft calls a required import's one-element templates; the uncalled warning names the exact entry. The helper lives in `stroom-ai-impl` (`generation`), beside `ModuleChecks`, as `MappingRebuild` needs it there; `XsltImports` gives it Stroom's resolver. Root cause C, eval case 143. | Shared imports |
| 2026-12-01 | Stroom's own Elasticsearch requests (template commit and removal, drops, `delete_first`) are user actions checked for shape only and carry their pipeline as `doc`; one template naming rule (`IndexingHelpers.templateTarget`); drops are logged; a drop with no agreed body to say which offers both requests. Never called buttons: "a request shown for the cluster admin to copy". Decided by the user: the commit is confirmed by an `ask_user` form ("Committed, check it" -> `check_index_template`, which reads the cluster / "Not yet"); `create_processor_filter` refuses an Elasticsearch run while no matching template is on the cluster (decision 13). `draft_index_mapping` is outlined when large; the plan says `data_sources`; `step_sample` says `fields_always_empty` | User actions; Index templates (built); Indexing runs (built); TOOLS.md (propose_index_template, check_index_template, create_processor_filter, draft_index_mapping, step_sample, rename_index) |
| 2026-12-01 | JSON an XML record's element holds (`json_fields` naming the element, as the draft gives it) is read by its keys everywhere, as a JSON input's is (decision 1; eval 139, Haiku 2026-12-02): the sample check read such a key in an XML record as missing ("in none of the sample records") and refused the save, though the XSLT writes it, so the agent kept the JSON as one text and its values were lost; it now reads it through the conditions' reader (`LocalCheck.heldValueOf`, as for held XML). The draft's list shapes (`ListFields`) took a field as JSON only for a JSON input, so the held JSON's array was drafted without `repeat` and written run together (`securitybilling`); a key under `json_fields` is now JSON whatever the input. |
| 2026-12-01 | Lane 1b: list and pair shapes per field, independent of input format (decision 1). `ListItems` says where a list field's items are (the JSON input's, the XML input's, JSON or XML a field holds, the array a field's text is) and how an item's keys are read (JSON keys, or XML steps `@Name`/`.`/a child); `pair` and `change` resolve through it at validation (only a Data Splitter's input is refused), repeat and `for_each` arrays read held arrays as parsed and XML repeated elements as they are (no `/*`). The draft puts fields whose text is a JSON array (double encoded too) in `json_fields` without unmapping them, gives XML siblings no attribute tells apart `repeat`, and drafts XML name/value lists (`XmlPairs`, by shape: siblings keyed by a naming attribute, one value each) as a Data per pair, a pair placed by its keyed field left out of the pairs (`ListPair.nameReadBy`). A record's element in another namespace than the record's is a `*:` step. `EventSource/EventId` is drafted from the one field that is a record id by shape, several named in a note; an address home needs IP-shaped values (placeholders aside), else a "Worth a look" note. Case 139: a repeat over JSON held in a non-JSON input (extracted from an element by xpath) ran the array's values together as one Data (the members step was added for the JSON input only); now by the field's kind. | Translation mapping |
| 2026-12-01 | Lane 1a: one record-structure model (root cause A; decisions 1-4). XML is flattened one way (`XmlFields`) for standalone records, XML held in a field and the profile: one path a node (`//` only reader syntax; `HeldXmlPaths` removed), a held value's paths those of the same XML standalone with its field and root before them; siblings keyed `[@attr='v']` by whichever attribute tells them apart over the sample, found by shape (every sibling has it, unique within its parent, words not numbers, some value under two parents where there are two or more, the siblings hold more than it; the fewest distinct values wins; with one parent in the sample, recurrence can't be seen and isn't asked), else every value kept (`ToolJson.Repeated`); attributes by local name (`@*:name` for a namespaced one, which the XSLT reads as written; no Clark notation, which failed to compile); a mixed-content element is its whole string value; a blank leaf with attributes is no field. One path evaluator (`XmlPaths`: local-name steps, `//`, attribute and position predicates, `@name`/`@*:name`) for values, items and conditions, held or not. Held values are parsed once each into the tree a record of their kind reads to, to a fixed point (`LocalCheck.withHeldFields`; the draft alternates JSON and XML detection; the generator and the condition evaluator read through the innermost held field of either kind), XML fragments with no single root read in a root of their own (`mcp:parse-xml` falls back to `parse-xml-fragment()`); a held JSON key is valued as a native one (arrays, repeated keys). Data names: the draft names each Data by its field's item (`DataNames`: `TargetUserName`, an attribute's name, a JSON key as spelt), told apart by the steps before them when alike (`actor.name`); a `data_name` holding `/`, `@`, `[`, `(` or `*` is refused with the item's name offered, except a key its field names in brackets (`labels['app.kubernetes.io/name']`); W3C headings such as `cs(User-Agent)` are drafted `cs_User-Agent`. Two fields read as one node in the sample, both written, are warned of as written twice (`WrittenTwice.sameNodeWarnings`). JSON lines whose records hold an array of objects are no longer taken for one wrapping object. Left for lane 1b: list/pair/old-new shapes over held JSON and XML in the generator, top-level held arrays (double-encoded included), the XML name/value list form. | Translation mapping; Sample analysis |
| 2026-12-01 | Lane 0 blockers. (1) `changes.pairs` replaces the kept mapping's extract entries reading the same keys of the same text as a pairs entry (the kept mapping holds pairs expanded), so pairs round-trip over extracted texts too (eval 140). (2) Rules drafted from the catalogue leave out what the plain draft leaves out on purpose: held texts read into their parts, held XML nodes' other (`//`) paths, wrapped lines, record keys, one set (`SourceNotes.NOT_MAPPED`) the draft hands the catalogue translation, so its note and mapping agree (evals 133, 135-137). (3) XML fragments are read in a root declaring the prefixes they use undeclared, in a placeholder namespace, by every reader; the profile proposes a wrapper declaring them and says so; a build's saved XML_FRAGMENT wrapper gives the draft's namespace; a catalogue sample of no record says why (eval 138). | Translation mapping; Event type catalogue; Sample analysis |
| 2026-12-01 | Names of a feed's shared documents (the user, note 2): each is `<feed> - <What>`, made by one helper (`FeedDocNames`): `<feed> - Common`, `<feed> - Helpers`, `<feed> - Source types`, `<feed> - Source notes`, `<feed> - Reference - <title>`, `<feed> - Example index template`, `<feed> - Survey`. The source notes, the reference documents and the example are named for the build's feed (`BuildDocFeed`: the first feed it is for, else the first it reads; an in-place description, the first feed chosen), never the `source` text given or the build's name; a build with no feed yet gets the bare `<What>`, never a name starting with a space or a dash. The example is one doc a build holding each index's example (its block keyed by index), no longer one per index. A reference document is never taken for another kind whatever its title ends with (`FeedDocNames.feedOf` passes over names holding ` - Reference - `). Source type groups named `common` or `helpers` (any case) are refused, as their `<feed> <group> V1.0` names would read as the shared modules'. Pipelines, their XSLTs and documentation (an evaluation is still `<pipeline> - Evaluation`, the suffix pairing it with its pipeline), indexes and the verify dashboard keep their names. Nothing is renamed and no reader of the old names is kept (nothing is in production). | Builds and onboarding; Aggregated feeds; Indexing |
| 2026-11-27 | Audit group 3 (checks that pass bad work or refuse good): the fields an entry reads are `Placement.reads`'s everywhere in the catalogue's translation (a common `join`'s fields, a lookup's key and a draft group's array are read, not kept as Data in every rule and the catch-all; `also_data` keeps each field a placement reads as Data, by xpath or any_of too). Decided by the user: a placement converting the value (`MappingFacts.convertsValue`: a transform, map, time format, lookup, dictionary or default) keeps the field's Data copy, in a mapping change and in the catalogue's placements alike. build_translation_xslt warns of a common Data copy of a field a rule writes to an element. The catalogue check tells a list in held JSON by `MappingFacts.heldJsonField`, a bracketed key (`msg['rule.params']`) too. An `xsl:element` with a computed name writes what it reads, as `xsl:copy` does, so check_xslt checks a decoration's element names however it copies; a prefix bound to an Events namespace in an instruction's `select` reads Events as one in a template's `match` does, and create_pipeline tells a pipeline fed Events by the same rule; a shared template's call inside a held fork's prefixed elements is placed | Builds and onboarding; TOOLS.md (catalogue_event_types, draft_translation_mapping, build_translation_xslt, check_xslt, create_pipeline) |
| 2026-11-26 | Audit group 1 (data lost or wrongly dropped in the Events): the tools read JSON and Data Splitter records as Stroom's parsers present them (numbers as written, repeated keys and headings kept, NaN refused, DS3's quote handling), times are trimmed in the XSLT and resolved in the check, held arrays of objects are read in json-to-xml's namespace, field names quote empty and `['` keys and flatten to the leaves, slashed splitter names are read both ways, an xpath into held JSON without json-to-xml reads nothing, a long top-level string's drop rule is warned of, and a re-draft from the catalogue keeps the latest mapping's own drops (drop_when and drop: true rules, said in the notes). | Conditions |
| 2026-11-26 | From testing (a JSON feed whose event.original held JSON text, its details JSON text again, details' query_text placed as Query/Raw by an xpath and kept as Data too; and a rule `searchquery_2` listed as an event type): JSON held in a key of held JSON is held JSON too (`json_fields` lists each level after the one holding it); the fields a mapping entry's xpath names are read (`XPathFieldReads`: JSON keys, Data Splitter names, XML paths, keys of held JSON through `json-to-xml()`; anything else reads nothing), so a field a placement's xpath writes isn't Data too, is warned of when it is, and takes its Data copies with it in mapping changes; a Data copy is one reading the field, however named; a placed vendor code isn't Data unless `also_data`. Catalogue rules are named after the TypeId in snake case, a later way by what tells it apart (`search_query_qa`) else its number; a kept mapping keeps its names (rules are matched to event types by records, never by name). The documentation's event type sections are headed by TypeId, their rules listed as ways | Builds and onboarding; TOOLS.md (draft_translation_mapping, build_translation_xslt, write_documentation) |
| 2026-11-25 | Many feeds, shared translations and the timeline's reading decided with the user after an audit of single-feed assumptions: derive relationships live (no registry); a translation's mapping hidden in its XSLT and a hidden UUID link from it to its source notes (catalogue); provenance by stream; XSLT stages classified (pre-process, translation, decoration, indexing); every feeding pipeline's mapping read; several feeds per build surveyed each, shapes a union with differences shown, dormant feeds included, coverage per feed; promotion moves only the build's feeds, one filter of `Feed is` terms under OR, disabled where old filters overlap with the switch-over advised and linked, never done by the agent; induction writes without asking; timeline index-first with roles by type, one scan per source, XML only where unmapped, a per-day overview past the cap, capped sources over MCP; compare_activity by day across feeds | [Many feeds, shared translations and the timeline's reading](#many-feeds-shared-translations-and-the-timelines-reading-decided-2026-11-25) |
| 2026-11-25 | Eval cases 77 and 78 as real models (Haiku, Sonnet, over a client that doesn't sample) call `activity_timeline`: a session starts only at a focus, never at an action on a process (a `process` field naming the source column gave a proxy-only user 8 sessions of `proxy`); a source whose events all hold one application has its activity periods labelled by the object's place; where nothing gives any of a source's event codes a role (no model to ask, no skill's or call's `typeRoles`) the call is refused with the codes and counts for the calling model to give `typeRoles` (one source over the whole index, no roles: every event an action, 11 sessions for 63); one user given alone and found as given is read with its close variants too (strip_domain, lowercase) where the index holds them, said in `user_transform` (the logons' `CORP\jsmith` were missed, so no lock ended a session); a date alone is a whole day as compare_activity reads it, an end date included (`CompareActivityTool.dateBound`). `TestE2eTimelineModelCalls` replays the models' calls | Activity timelines, streaming joins and skills; TOOLS.md (activity_timeline) |
| 2026-11-25 | Chat 195's timeline defects fixed: side calls made as the run's user on any thread (characterisation's parallel batches failed the security check); the summary counts spans of every kind and says when calls failed; a person id alone with only a user field is refused naming `logonIds`, never taken as a logon id unasked; the timeline dashboard's chart draws its own unfiltered table in a hidden tab (a click no longer narrows the chart); spans say what happened (`action`, labels led by it, the chart's tooltip `detail`); lanes titled by what they are (the host field's description, `Source`, `Day (<zone>)`); with no roles given, `focus` is a role of event codes, `typeRoles` and Event chains, an automatic source keeps the call's process, title, window and text fields, and no pair or key span is inferred from a focus (eval case 77) | Activity timelines, streaming joins and skills (2c., "Fixed from chat 195"); TOOLS.md (activity_timeline, compare_activity, propose_timeline_dashboard) |
| 2026-11-25 | Skill eval cases (88 to 96) run in Stroom's own chat, not over `/mcp` (`propose_skill` is chat-only and `undo` reads the chat), with true earlier turns from a scripted model; the hand-written pipeline case moved into the set as 97 with its setup made in Stroom. A copy of a pipeline whose XSLT keeps no mapping is read back (`rebuild_mapping`) before it is stepped: seen in case 97 on Haiku and Sonnet, copied straight from `start_build`'s advice, `next` said `step_sample` and the agent rewrote the copy's XSLT by hand. Open: `start_build`'s advice for a feed already translated still lets the agent copy before the survey, so the catalogue's start-from-existing offer (and its confirmation) is skipped | [Testing](#testing); Builds and onboarding (start from an existing pipeline); [Skills](#4-skills) |
| 2026-11-24 | Chat 194 (an endpoint feed's onboarding) fixes: (1) `promote_build`'s role locations: each role's choice in the form shows the folder it gives, as the layout puts the role's pipeline (`System/Feeds/Endpoint/Events/V1.0 (the feed's own folder)`), never the root, ending in `another folder (type it)` with a text field; a typed answer that is no folder path nor a folder in System is refused and asked again, never recorded; the feed's own folder given under `Feed` (a feed already in production; for a feed the build makes `Feed` places the feed only) puts every role in the feed's own folder, and any destination given replaces the recorded choice; a folder given for a role inside the feed's folder, or ending in its name, is read as the feed's own or the folder holding it; the review lists each role's resulting folder, and its hint and the reply to a message sent instead of the approval name the keys that change roles; (2) turn digests never cut an identifier (a UUID, a long hex or letters-and-digits id): one the cut falls in is kept whole (up to 40 more characters) or left out, a call's shortened arguments say the argument cut and give up to 4 identifiers further on whole with their keys (an argument line was at most 200 characters; now about 200 to 520, typically +60 for one UUID), also in the context's tool log | TOOLS.md (promote_build); `TurnDigests` |
| 2026-11-24 | From chat 194 (an endpoint feed in an `evt=... key=value` format): a catalogue condition written as text (`"evt=logon"`) is refused showing what a condition is and, where the text reads as `name=value` or `name!=value`, the condition it would be; it isn't accepted as one, as the mapping's other readers of `when` take only objects. A field a mapping change writes as it is to an element takes its plain Data copies with it (the rules the entry reaches, and common for a common entry; a Data entry given in the same changes is kept); the draft itself already leaves a placed field out of Data (a catalogue placement's `also_data` keeps one on purpose). The draft gives EventSource/Generator a field only when it is filled in the sample records of every catalogued event type, else the constant, said in a note. step_sample's group of fields no rule reads says, a field at a time, the event types of the records holding it (`unread_in`), and build_translation_xslt's warning of Data no record of a rule holds names the rules whose records do: both were right in chat 194, of different records, and read as a contradiction. The verification columns suggested are the index plan's own fields, said to be, never a name the index lacks (the agent offered ECS `event.type`; the plan had `event.code`) | Builds and onboarding, Indexing; TOOLS.md (catalogue_event_types, draft_translation_mapping, build_translation_xslt, step_sample, verify_index) |
| 2026-11-24 | compare_activity defaults and the insider evals' AGENTS doc (the user's decisions): categories and location on by default where a source has a category field (`categoryField`, AGENTS `## Fields` `category:` (new key), the flat `Category` or an ECS-style `*.category` but `event.category`) or a country field (`countryField`, AGENTS `country:` (new key), `*.geo.country_iso_code`, the flat `Country`), each turned off by `false` and said in the notes with the field and where it came from; the model classifies values only when `categories: true` is asked for with no category field; categories from the field counted row by row (a value of more than one category in each); peers and the access graph unchanged; a date alone a whole day, an end date included (a one-day window the same date twice; a `baselineTo` of the window's first day read as the day before), times exclusive ends; leave and exceptions take `from - to`. The insider eval cases 79 to 87 get the site's AGENTS doc beside their index (case key `agents`), not a flat convention change; case 83 drops `access:Site`; case 87 is scored by the answer (`answer_must_say_all_of`, the reply or a reference run's tool results), not by `tools_used`; `TestE2ePersonFieldFromAgents` covers the AGENTS person field in all three tools | [Insider risk](#insider-risk-patterns-anomalies-and-a-record-per-person-built-2026-11-24) (as built: Categories, Location, Times, Eval cases); TOOLS.md (compare_activity, propose_instructions) |
| 2026-11-24 | What was done to the person built (the user's decisions): the actor stays `EventSource/User`; events where the person is the target (a group or access granted, a reset, MFA changed, failed logons against them) are read apart and opt-in, `includeTargets`, off by default in `activity_timeline` and `compare_activity`, on in the leaver, privileged user and alert triage templates, never in the person's activity, volume, rhythm, breadth, sessions, periods, pairs, characterisation or peers; target fields by the call, AGENTS `target person:` / `target user:`, then ECS `user.target.id` / `user.target.name` (the User objects of Authorise, Create, Delete, Update; Authenticate's User left out of the convention), by person id else logon id, the person's own acts on themselves left out; a "done to them" lane per source and a `role` column in the timeline's spans and actions; compare's own findings group (by type and new actors, rises only, leave scored, its own source-wide check on ES\|QL); `sequence_query` steps take `role: target`; the generator's target events a stream of their own; eval case 87 | [Insider risk](#insider-risk-patterns-anomalies-and-a-record-per-person-built-2026-11-24) (as built, Done to them); TOOLS.md (activity_timeline, compare_activity, sequence_query) |
| 2026-11-24 | Insider risk comparison built: `compare_activity` (timelines group, search, Use; peers need View Data) compares a person's window (default 30 days, by the week) with their 180-day baseline and their peers' from index aggregates only (ES\|QL, else StroomQL, monthly slices in parallel, re-runs asking only the days since); coverage, leave, approved exceptions (`from..to: reason`, not scored, said) and source-wide shifts (listed apart as "Explained by the source", volume features only) checked first; robust z ≥ 3.5 and half the level (an hour for times), capped at 50; runs of window findings merged; change points by least absolute deviation on weekly means, dated to the first day at the new level; drifts over 4 months; rhythm with 5 baseline months; at most 20 findings worded as indicators, CSV files and flagged days for `activity_timeline`; peers by the Event XML's `Organisation` (Unit, Group, Role allowed, never Nationality) read from one event each, 200 a call, cached; categories from the index's field, else model side calls checked against a fixed set, the site's list then corrections overriding; an access graph by Leiden; location from geo fields (new countries, impossible travel, abroad on leave), no reference data lookups; four skill templates; the insider dataset generator with plants, decoys and a known answer; eval cases 79 to 86 (83 to 86 not yet listed). Not built: the record per person (parked), a `check_skill` rule against stating intent or guilt, a tool policy of its own, compare's CSVs to a dashboard, speed from numeric coordinates on non-Elastic indexes | [Insider risk](#insider-risk-patterns-anomalies-and-a-record-per-person-built-2026-11-24) (as built); TOOLS.md (compare_activity) |
| 2026-11-24 | Timelines for insider risk: `activity_timeline` and `sequence_query` take `person` (a person id by each index's person field: the call, the AGENTS doc's `## Fields` `person:`, ECS `user.id`), `logonIds` and `personField`, the result saying by person id or by logon id with the accounts counted and that other accounts aren't included unless named; close variants of logon ids offered, never merged (the timeline only); the empty window's sources' first and last events (`none_in_period`); a Network event's object its destination; correlation keys widened to every leaf, `Data[...]` by name and index fields; spans bounded by a key, automatic only for session-like keys (others by `spanBy`, as automatic domain or application spans flooded the charts); pair and key spans placed in activities; `propose_instructions` names the folder itself | Activity timelines, streaming joins and skills (2c., added for insider risk); TOOLS.md (activity_timeline, sequence_query, propose_instructions) |
| 2026-11-24 | The dashboard route for derived timelines built (the user's decisions): `propose_timeline_dashboard`, a tool of its own in the timelines group (not an action of `activity_timeline`, which would run the timeline again, nor of `propose_dashboard`, which reads data sources), offers one button that, on the click, writes `spans.csv` or `activities.csv` as it is as a CSV Data Connection (typed, `start` its time field, named `Timeline <entity> <first day> to <last day> (<table>)`, described as a dated snapshot) with its generated ECharts `timeline` Visualisation, as the user, in the folder the user chose (a form, the attached dashboard's folder suggested), then opens the New Dashboard dialog there for a query of it over the period, the chart (lanes host or source, or day or activity; colour activity) and a typed table a bar's click filters to its interval; the table's hash kept in the button (refused once the timeline is built again); a second click rewrites the same documents; a re-run for the same entity and table replaces and renames the earlier run's; offered only with Create in the folder (and Edit on one it replaces); the result and the button say who can read it (the folder's permissions); `activity_timeline` writes `timeline.json` (`TimelineSnapshot`) for it | Activity timelines, streaming joins and skills (3. Charts: the dashboard route, as built); TOOLS.md (propose_timeline_dashboard, activity_timeline) |
| 2026-11-24 | Chat 192 (an aggregated Microsoft 365 feed's Messaging group, its V1.0 promoted, rebuilt as V1.1) fixes: (1) a new version's build documents named for the previous version are renamed for the new one by `create_pipeline version_of=` (`VersionNames.retokened`, `WriteGuard.rename`), and promotion promotes a document named for another version than its pipeline's under the name for that version, said in the layout's warnings and renamed as it moves; (2) a group the registry places nowhere but whose promoted pipeline `<feed> <group>` (any version) reads the feed is placed from that pipeline (its XSLT, its output feed), recorded with the save and said, never asked as new (`SourceTypeGroups.recoveredPlacement`, `CurrentTranslations.groupPipeline`); (3) a catalogue description holding the event type's sample record count or the scope's (10 or more) is a check problem, and `description` is described as written into every event; (4) `promote_build` with `reviewed` left out takes the review last shown in the chat where nothing it showed has changed (layout and the rest), saying so, else shows the new one; (5) `write_documentation` refuses an events pipeline in a build that stepped clean before but whose latest saved XSLT hasn't (one never stepped clean is documented as before: that is how errors are accepted), and `build_status`'s stepping step says to update the documentation after it when the pipeline was documented before the save; (6) a constant naming one of the feed's source types outside the group is put to the user (change: not saved; keep: remembered for the chat), and the aggregated feeds guide says a group's events come only from its own source types; (7) a production version whose own XSLTs import a module that no longer exists is said by `build_status`/`promote_build` (`before_promotion`, never blocking), `create_pipeline version_of=`, `build_translation_xslt` and `review_coverage`'s follow-ons (`PipelineShapes.brokenImports`); (9) a new version's promoted filter reads what the user chooses at promotion: from now on (recommended, a minimum stream create time), everything (backfill) or from a date; without a form from now on, said; a first version's filter unchanged | TOOLS.md (build_translation_xslt, create_pipeline, catalogue_event_types, promote_build, write_documentation, build_status, review_coverage); guides/aggregated-feeds.md |
| 2026-11-24 | A build whose feed or source type group a pipeline already translates (the registry's rows of its scope, by UUID else by name, or the pipeline its processor filter reads the raw data for; promoted, hand-written or a content pack's) is offered, after the survey, in catalogue_event_types' first call's form: start from the existing pipeline (recommended: copy_pipeline makes a new version, rebuild_mapping reads its XSLT back into a mapping and catalogue, the original untouched) or draft a new translation; without a form the reply names both routes for the chat (`start_from=`). The plan routes through `next` (copy, rebuild, catalogue check and confirmation, the `catalogue` step kept to do), not one tool doing both, as each step has its own form (names, the rebuild's proof) the user answers in turn. The reader lays hand-written XSLTs out as the generator's first (a template per event, a choose on an event id, xsl:if chains, named templates, JSON keys by type); conditions it can't read stay xpath conditions, guards testing more than presence are not read. The existing version's run over the sample (records writing no Event, Unknown) is listed; event types read back are proposed and confirmed, the summary naming their origin | [Start from an existing pipeline](#start-from-an-existing-pipeline-built-2026-11-24) |
| 2026-11-24 | Timelines from any source built (part 2c): sources optional (asked in a form, all supported over MCP, probed and left out, listed, without the user's events); each index's user field from the call, the AGENTS doc's `## Fields` (applied by the tools, checked by `propose_instructions`), a field convention, the index's documentation, else asked; events without roles classified from their Events XML (capped by `timelineMaxXmlEvents` 50,000), else the index's element field, else the source's codes classified once by a side call and confirmed; the user and time the index's; pairs from a skill's Event chains, the call, the schema and alternation in the user's own events (90% of keys, counts about equal; borderline listed); activity periods for the actions in no focus session or pair; `spans.csv` and `activities.csv` every run, views `activities`, `detail`, `both`; what was learned offered for the skill's Event chains only with Edit on its doc (or Create for a new one), else kept for the chat; `check_skill` checks Event chains against recent data; ISO 8601 durations as times before now. Not built: the build record catalogue's route for event codes; naming who has Edit on a skills doc | Activity timelines, streaming joins and skills (2c., as built); TOOLS.md (activity_timeline) |
| 2026-11-24 | An aggregated feed's shared modules edited by hand (the user's decisions): before a build writes its common module or helpers (in the build, or a promoted one's new version), an edit made in Stroom since the tools saved it is told (`ModuleEdits`: the version history tells an edit from an older generator's code; a common module's constants read back from its code, proven by generating it from them, are an edit whatever the history says; helpers of the generator's own version other than its code are one); nothing is written until the user chooses, in a form before the sample check, keep the edit (recommended: read into the module's kept mapping, what the build adds beside it; helpers left as edited), discard it (the generated code) or stop, an edit that can't be kept offering discard or stop with why, and without a form the save is refused saying the choices (`hand_edit_choices` by the module's name); a common module's values as edited are what later groups are split and documented from, and a hand-replaced Generator placeholder is no placeholder; every gate (the modules', then the group's own hand edit) is decided before anything is written; promotion's checks say an imported module edited by hand, once, as a warning (`GeneratedDrift.moduleEdits`) | Aggregated feeds: source types and source type groups; TOOLS.md (build_translation_xslt, build_status) |
| 2026-11-24 | A `timeline` chart kind for dashboards (the user's decisions, 2026-11-23): columns start and end (Date Time, required), label (required), lane and colour (optional; colour defaults to label), taking `activity_timeline`'s and `gantt_chart`'s tables as they are; ECharts draws a `custom` series per colour (`renderItem` a rectangle a row), D3 the same by hand; lanes on a category y axis, a time x axis with `dataZoom` (inside and a slider, on by default, `weakFilter`) and the range tool; tooltips with label, lane, start, end and duration; bars overlapping in a lane packed into rows by time, as the chat's Gantt chart packs them by pixels (`TimelineRows`, `timelinePack` in both adapters: first row whose last bar ends before it starts, or as it starts where neither is a marker); a row ending as it starts drawn as a diamond marker, a bar at least 2 px wide; colours by most time up to `maxCategories`, the rest grey; a click selects label, lane, start and end with from and to the bar's span, so a date term keeps a field within it (`SELECTED_ROLES`, `selectionKeys` adds range); ChartCheck: start and end dates, rows ending before they start or without a label left out and counted (all of them a problem), stats bars, markers, lanes, mostRowsInALane, endBeforeStart; a content pack's own timeline or Gantt visualisation is left out of `list_visualisations` and never offered | Activity timelines, streaming joins and skills (3. Charts); TOOLS.md (list_visualisations, propose_visualisation) |
| 2026-11-23 | Chat Gantt charts zoom and maximise: a drag across the plot or axis zooms to that span (bars cut to it, tasks outside left out, ticks for the span), nested; Reset zoom (only when zoomed) and double-click show the whole period; Maximise opens a resizable Stroom dialog drawn at its width with the same zoom; handlers delegated from the conversation and dialog, state as the chart element's attributes; chat client only (tool, block and parser unchanged); a wider scrolling chart with pinned labels not built (Maximise instead) | Activity timelines, streaming joins and skills (3. Charts) |
| 2026-11-23 | Activity timeline and characterisation built (parts 2 and 2b): `activity_timeline` in a `timelines` group (one tool: `characterise` and `corrections` are arguments), reading each source's roles for one entity with the streaming join's machinery (`ElasticKeyStreams` sides with a terms condition, `KeyGroupSource`, `JoinBudget`); sessions, attachment and data-quality flags in code (`TimelineSessions`; an idle end flagged only after activity; source silence only for a window-focus source, less idle time); the sessions table drawn by `gantt_chart` as it is; anchors by a Java port of the chart analytics' Leiden over sessions linked by shared artifacts (application title suffixes dropped), terms and time; loose items in batched side calls (`ModelSideCalls`: the chat's model as summaries are, MCP sampling over `/mcp`, else skipped saying so), low confidence unclear, answers checked and cached; corrections kept in the chat's workspace; settings `timelineIdleCap` 30 minutes, `timelineMaxEvents` 200,000, `characteriseExcerptChars` 500, `characteriseBatchItems` 50, `characteriseMaxItems` 1,000; the timeline skill template calls the new tools; generated week and eval case 77 | Activity timelines, streaming joins and skills (2. and 2b., as built); TOOLS.md (activity_timeline) |
| 2026-11-23 | Part 1 built, the streaming key-ordered join: `stroom.ai.api.ElasticKeyStreams` (target, keyPage, openScan/scanPage/close, sampleKeys; paged, stateless, Use on every call, its own time limit and stop) implemented by `ElasticKeyStreamsService` beside the ES|QL and EQL services, the "Use on each, one cluster, time fields" check shared as `ElasticDocs` (ElasticEql/ElasticEsql unchanged); a new engine inside `sequence_query`, not a new tool (`engine` auto/eql/stream; auto streams only where EQL can't: `keysOnly` or `transform` steps, different time fields, a first step past the pre-flight cap), `limit` to 100,000, counts exact; transforms computed by Elasticsearch as runtime fields so events stream in the compared key's order; a side pushed down as terms only with at most 50,000 keys and a tenth of another side's events; workers by key range (pushed-down keys or `sampleKeys`), as the user; estimate by ES|QL with `countTotal`, the user asked at 80% of a cap (refused over MCP unless `runAnyway`), caps and the time limit ending early with what was found; a diagnosis when nothing is found (each step alone, unshared values with examples, a bridging transform) and keys that began and never ended, with their sources; settings `joinWorkers` 4, `joinPushDownKeys` 50,000, `joinMaxKeys` 1,000,000, `joinMaxRows` 10,000,000, `joinTimeLimit` 15 minutes (a join past the query time limit by its estimate runs up to it when the user agrees: the chat form or `runAnyway`); benchmarked 1 against 4 workers on the single-node test container (4 kept) | Activity timelines, streaming joins and skills (1. Streaming, key-ordered join, as built); TOOLS.md (sequence_query, Streaming join) |
| 2026-11-23 | Skills (part 4) built: `find_skills`, `check_skill`, `propose_skill` in a `skills` group; skills docs read by convention (`SkillDoc`), discovered globally by name (only Documentation docs named `SKILLS` are skills docs, one a folder, found by name so no other doc is read; front matter holds the history and marks no other doc) with the list in the system prompt (`SkillCatalogue`), checked (`SkillChecks`), proposed through `create_instructions` (with `name` SKILLS) and `apply_documentation_change`; a trial run is the draft's steps bound to the given values and handed back for the model to follow (no replay engine, so the trial is the same run a saved skill gets); undo is the body's reverse with a history entry saying so (the history is kept, not reversed); offered skills recorded in a `SKILLS_OFFERED` message; the chat's `/skills` and `/skill:<name>` commands, the per-skill commands in the command list being the picker | Activity timelines, streaming joins and skills (proposed) |
| 2026-11-23 | Charts in the chat built, gantt only (part 3's chat route): `gantt_chart` (dashboards group, chat only) turns a workspace table into a ```` ```mermaid ```` gantt block of a fixed subset (every value stripped of Mermaid syntax, never `click`, callbacks or `%%{init}%%`; folded: bars of a label merged within a lane, short bars left out, the top 8 labels with markers' labels kept beside them and the rest "Other", 20 lanes, 200 bars and markers; times in the user's zone, named in the title), read back by the shared `MermaidGanttParser` (`stroom-core-shared`) before it is returned; the chat's presenter replaces each parsed block, after the shared Markdown converter, with SVG from its own renderer (`AiGanttChart`: lanes, axis, bars, markers, legend, themed by CSS), any other block staying code; `MarkdownConverter` and Documentation docs unchanged; the tool and the visualisation guide say the user chooses the chat or a dashboard, and that other kinds are a dashboard's only | Activity timelines, streaming joins and skills (3. Charts); TOOLS.md (gantt_chart) |
| 2026-11-23 | Activity timelines, streaming key-ordered joins, derived results as CSV Data Connections and skills designed (proposed, not built), in that order of building; open questions listed for the product owner | Activity timelines, streaming joins and skills (proposed) |
| 2026-11-23 | Chat 189 (an Entra ID group of the Azure audit feed after its Messaging group): (1) a group's own value for a shared part (EventTime, System, Generator, Device) is written in its own XSLT in place of the common module's part, for that group only; a group build never changes the shared module: the registry promoted into the feed's own folder (`<feed folder>/<feed>`, where promotion files it beside other sources) is found there (`DocumentPlaces.documentationInOwnFolder`), a build's registry naming no module takes the promoted registry's (`SourceTypeGroups.promotedModule`), and a later group whose feed's common module can't be found is refused, never made anew from its mapping; (2) the shared Generator is the feed's, naming no source type: a group's Generator naming the registry's source types (their names, matched values or System Names, any case or spacing, or a name's last word not the feed's; `FeedGenerators`) stays the group's, and the common module takes the feed's own, asked once in a form (proposed with the source types' wording taken out) or given as `feed_generator`, kept in the registry (`generator`); without either, the module says `TODO generator` with a note, replaced once given; (3) the old/new question proposes by the value keys' names first (old, previous, prev, before, original, from against new, current, after, updated, to; whole words or camel/snake parts), else key order, the no-forms fallback the same (`NameValueLists.oldKeyByName`); (4a) a record the group passes over is told even when its values hold control characters or NUL (read as XML 1.1, NUL left out), and its warnings are listed apart as benign groups naming its source type (`passed_over_source_type`), not this build's to decide; (4b) `step_records locations_from=` steps only the group's source types' locations (`locations_left_out`), a record of another passed over labelled with its source type; (5) the catalogue's proposals (check) results carry no user table: only `confirm=true`'s `needs_showing` does. | Aggregated feeds: source types and source type groups; Old/new property-change lists; Stepping; Event type catalogue; TOOLS.md (build_translation_xslt, step_sample, step_records, catalogue_event_types, draft_translation_mapping) |
| 2026-11-23 | A message body's plain text from its HTML (an `html_text` transform) is written up as a future addition, not built: the product owner chose not now | HTML bodies to plain text (future) |
| 2026-11-23 | Four fixes from eval case 76 and chat 188. (1) An Update's old/new lists are a Data per property of each snapshot by default, whatever wrote the mapping (`SnapshotChanges`, run by the draft after the catalogue's translation and by build_translation_xslt on the sample's records, the mapping then generated and checked again): a group below a snapshot over items holding one gains its side's Data per property (a field reading the list whole, or a group over it, replaced: converted as a name/value list read whole as Data is), a plain Data of a record's list becomes its side's (or both snapshots' below an Update), an object reading the list by name gains the rest; a group over targets in one snapshot gets a copy in the other (as a group reading a change is written in both), and where both are placed each keeps its own fields; a group's field writing the list whole at a typed element is refused by the catalogue's check. (2) The sample check takes a Data per pair or per property for the loop it is and a pair or property by name for one value (no several-values warning), counts the lists pairs and changes read as read, and checks a change's values without the generator's `mcp:` unwrapping. (3) A failed verify_index gives `failed`, the checks that didn't pass without their samples or traces, among the parts a large result's stub gives in full (`LargeResults.ACT_ON`, 8,000 characters). (4) promote_build's final result is `needs_showing`, so Stroom AI's chat gives its layout and tidy-up whole (up to 64,000 characters), as other content to show as it is. (5) A parsed XPath node reads its text from the expression it was parsed from, shared by all its nodes (`XPathNode.inSource`), and `XPathTrees.normal` keeps a node whose children it leaves unchanged as parsed (`withChildren`), instead of each node copying its own text: TestConditionParity's 200,000-character condition (some 1,500 nested nodes) held over 300 MB of copies, and once this change moved test classes between forks, the fork running it ran out of its 640 MB heap and nine classes never ran. | Old/new property-change lists; Ask Stroom AI (large results); TOOLS.md (build_translation_xslt, catalogue_event_types, draft_translation_mapping, verify_index, promote_build, large results) |
| 2026-11-23 | Which key of an old/new list is old is the user's to say, not key order alone: in a build with forms, `draft_translation_mapping` asks of each list it took by order (`ChangeSides.QUESTION`: the list, its two keys and an item holding both values, the order's guess first), keeps the answer in the build record's `draft_choices` (`change_sides`) and drafts again with it; a redraft isn't asked; the catalogue's check follows the build's answer (`Drafted.withChangeSides`); without forms or a build, key order and the note; keys given in a placement or entry win. | Old/new property-change lists; TOOLS.md (draft_translation_mapping) |
| 2026-11-23 | Old/new property-change lists (`ModifiedProperties: [{Name, OldValue, NewValue}]`, Graph's `targetResources[].modifiedProperties` holding JSON text): told by shape (`NameValueLists.changes`: three keys the same in every item, a name passing the name/value list's name tests, the other two one property's values before and after, a value under both or one side empty with like shapes; old the first of the two in the items' order, never by key names, `old_key`/`new_key` given where the order says otherwise); written as an Update's Before and After snapshots (`ListChange`, a mapping entry's `change`, its side its path's): a property placed by name typed in both, the others Data of the object named by the property, JSON text of one value unwrapped, a longer array kept as its text, an added property in After only, a removed one in Before only, After's object always written; the object the catalogue's affected one (the rule's entries in a snapshot), else `Object`; targets each with a list a `for_each` group written in both; the catalogue's `change: {list, name}` placement checked (no snapshots, not an old/new list, keys, a name it hasn't refused), `could_type.arrays` naming the lists' properties, a group or leaf over one refused; a `pair` reads one side (`value_key`) where there are no snapshots; the draft writes the snapshots with a note; eval case 76 (Entra ID audit), case 60's role read by `pair`. | Old/new property-change lists; TOOLS.md (catalogue_event_types, draft_translation_mapping, build_translation_xslt) |
| 2026-11-23 | A variable placed just in time (`XsltGenerator.justInTime`) is placed by the reads under its own parent only, so a loop's variable never leaves its loop: two groups in one element, each with the default loop variable `item`, took each other's reads and were both moved out of their loops, so each group read the record (seen in user test chat 187: `View/Folder/Id` held the record's Id, `View/Folder/Path` was never written, and `View/Object` from the operation's properties was alike) | Translation XSLT generation |
| 2026-11-23 | Two fixes from chat 187 (qwen). (1) The workspace `jq` tool takes `slurp` (as jq -s: every JSON value in the file in one array, the query run once), and a query that fails on one value of a file holding several says how many it holds, which failed, that the query ran on each on its own, and to give `slurp: true` (seen: `group_by(.Operation)` and `[.[] \| select(...)]` on 600 fetched records saved one per line failed per record, and the agent gave up for grep). (2) write_documentation without `pipeline_uuid` or `index_uuid` continues the session's one documentation waiting for descriptions, as if named, its result saying so (`continued`); none or several waiting is refused, several each named (seen: a second round with `build` and `field_descriptions` only was refused). Rounds are otherwise unchanged. | TOOLS.md (jq, write_documentation) |
| 2026-11-23 | Name/value lists (chat 187: each `{Name, Value}` pair typed as a View/Object, its value in Description): told by shape (`NameValueLists`: two-key items, a text name unique per list, words not codes, recurring, values varying by name; the varying-value-key variant too), never by key names; `could_type.arrays` lists them apart with their pairs' names (capped at 10); a placement and a mapping entry read one pair by name (`pair: {list, name}`, keys filled from the sample, checked), a group over one refused; the draft writes a Data per pair (`pair` without name) leaving out the pairs read elsewhere; "the element that means it" is the one test in the hint, note, example and guide; eval cases 56 and 61 check `not_typed`. | Name/value lists; TOOLS.md (catalogue_event_types, draft_translation_mapping) |
| 2026-11-22 | A draft's other answers are the build's as its zone is: where records with no time or date take it from (`time_source`, `date_source`) and how many lines of a stack trace to keep (`continuation_lines`), given or answered, are kept in the build's record (`draft_choices`) and used by its redrafts without asking (found by the review of the zone fix: only the zone, the schema version and long values were kept, so these would be asked again on a redraft) | Translation mapping drafts |
| 2026-11-22 | From mining the stored chats: the tool a result's `next.call` names has its group turned on at once, so it is offered from the next step (seen in chats 182 to 186: step_sample after create_pipeline, and others, refused as their group was off and called again, six calls); and each summary of earlier steps is kept in the question's debug detail, to see what the agent carried on from (seen in chat 186: after a summary the agent said it had stated results without reading them, and checked them again in some 15 calls) | Context management; tool groups |
| 2026-11-22 | Two fixes from stored chats 184-186 (Haiku), where the model queried saved workspace files blindly. (1) read_document's kept mapping saved to `/documents/<uuid>/mapping.json` as too large says the file's layout, made from the object saved (`SavedJsonLayout`: top-level keys, each nested object's parts by path, lists' sizes and items' keys, and a jq query that works on it, e.g. `.mapping.events[] \| {name, fields: [.fields[] \| .path]}`), as the mapping is under `.mapping` there, not at the top level as in a draft's file (seen: some 15 jq queries of `.events[]` and `.common[]`, eight failing or empty); the translation, pipeline and survey sections saved as too large say theirs too. (2) build_translation_xslt's large result names each rule's first 12 Data (`data_names`, then `… N more`) beside their count, and its outline says them in each rule's line (12, else 6 or 3, else counted only, to fit), its warnings now outlined before its rules so that the room their examples took is left for the names (seen: 13 reads of the saved result for which fields each rule kept as Data). | TOOLS.md (read_document kept mapping, build_translation_xslt large result) |
| 2026-11-22 | Two answers no longer asked twice (from mining stored chats). draft_translation_mapping keeps the time zone the user chose for a build in its build record (`time_zone`, `BuildRecords.rememberTimeZone`), as the schema version (`event_logging_version`) and the long values choice (`long_values`) already were, which is why those two were not asked again on chat 186's redraft while the zone was (chats 185 and 186: UTC answered twice); a redraft of the build uses it, its note saying the zone was the one chosen earlier and that `timezone=` changes it; `timezone=` given wins and is kept; another build asks its own. Time and date sources and stack-trace lines are still not kept. record_source_types: the re-asks of chats 178 and 182 were already fixed (fe24309cc2: a settings-only call keeps the recorded scope; 59a4659263: rows given as only the group's keep the others, so the rows still match the registry's); three ways a call repeating the recorded scope still reached the scope form or a rename are closed: the group named in another case is the recorded group, exact-value rows in another order are the registry's rows, and `dropped` naming only source types dropped already is no change. | draft_translation_mapping; record_source_types |
| 2026-11-22 | Three more parts of a large result reach Stroom AI's chat's model whole in the stub (mined from chats 184 to 186, Haiku: the remaining jq and read_file calls on saved results). (1) write_documentation's `needs_descriptions` round is sized by characters as well as count: up to 25 fields, no more than come to 8,000 characters as the chat lists them (`BuildDocumentation.DESCRIPTIONS_ROUND_CHARS` = `ToolOutputs.MAX_FIELDS_TO_DESCRIBE_CHARS`, always at least one), a field's `from` past 1,000 characters cut to its first lines with how many more (`FROM_MOST`; eval case 68's TypeId and Description each list 300 rules, 23,000 characters, which sized rounds made a round each, past the e2e's six), and the stub gives a round's `fields` that 8,000 (seen: 25 fields of 7,000 to 8,000 characters cut at 4,000 eleven times, 30 reads of the rest, the same two halves re-read 7 times in chat 186). Both, not either: a budget alone still cuts a round of long entries, and sizing alone to 4,000 would double the rounds, each a call carrying the whole context; the rounds are otherwise as before. (2) The compact catalogue check says once, in `check.could_type_all`, the `could_type.schema` entries every event type with a `could_type` has (EventSource's and the Outcome's, some 370 characters each time), leaving them out of each one's (generic: entries compared as they are, not by name; one event type keeps its own; the saved listing keeps them all); `check.typing` gets 12,000 characters in the stub (7 event types of 1,200 to 1,450 characters each once the shared homes are out; seen: cut after the first two at 4,000, 29 times). The stub's total rises from 12,000 to 24,000, room for a check's problems and unplaced (4,000 each), the shared homes and typing together: each part left out was read back anyway with a call of its own, costing the same characters and a call more, and a result holds only some of these parts. (3) A draft's `schema_check.problems`, `schema_check.unfilled` (after the check's problems and unplaced) and `schema_check.warnings` (after warnings) are among the parts given in full (`LargeResults.ACT_ON`; the warnings outlined like a build's, `OUTLINED_ACT_ON`), and so left out of the draft's outline in the stub (seen: 17 reads of them from saved drafts). | DESIGN.md (Ask Stroom AI, large results; event type catalogue); TOOLS.md (large results, write_documentation, catalogue_event_types typing) |
| 2026-11-22 | Fixes from user test chat 185 (Haiku): the user's `ask_user` answers are kept whole through the chat's shortening and in step summaries; rules' "required [...] are left out when their input fields are empty" warnings are merged with each element that only some rules leave out followed by those rules, not as one list said of every rule; and `build_translation_xslt` drops from that warning the elements the sample check found filled in every record of their rule (`LocalCheck.requiredFilled`), so the agent doesn't ask the user about them or give them invented defaults (seen: eight rules' lists merged, the agent asked about all and put 'Unknown' in System/Name, Send/Source, the folders' Ids and Update/After) | Context management; translation mapping checks |
| 2026-11-22 | Two fixes from user test chat 185 (Microsoft 365 audit, group Messaging, Haiku). build_translation_xslt names a source type group's new XSLT for the group, as its pipeline is (`SourceTypeGroups.xsltName`: the registry's pipeline name for the group, else `<feed> <group> V1.0`), whatever `name` the agent passes or with none (it was the agent's `Azure-Audit-V1.0-Events`, or the bare group name, beside the pipeline create_pipeline named for the group); `name_note` says so where a name given is replaced. No form shows an XSLT's name, so nothing is asked; a group's XSLT made already keeps its name. A later call naming the group with another name finds its XSLT by the registry (changes=, and what the user agreed to). The catalogue check's message for an element the schema requires left empty below a member of a schema choice the placements took (Association, in chat 185: `Objects` said to be empty one level deeper for 4 rounds) names that choice's members at the shallowest such choice, once a check, capped at 20, with an example of going straight to another member; an example path goes through a child needing nothing more first. | TOOLS.md (build_translation_xslt source type groups, catalogue_event_types unplaced) |
| 2026-11-22 | The stub Stroom AI's chat gives its model of a large result carries what the agent must act on and the tool's own outline (seen in chat 183: 60 workspace calls, 42 of them jq, fishing out a 61 KB draft's notes, a catalogue check's problems, unplaced fields and typing in four rounds, write_documentation's fields in five, and build_translation_xslt's problems and warnings). (1) A tool that outlines its large results for clients outside Stroom (draft_translation_mapping, catalogue_event_types, survey_feed, write_documentation, build_translation_xslt, fetch_events) also outlines a copy for the chat, against 10,000 characters (`LargeResults.CHAT_OUTLINE_CHARS`) for a new caller kind `ToolCaller.CHAT_STUB`, when the result is past the chat's 4,000-character inline limit; the result itself stays whole and is saved to the chat's workspace as before, and the outline travels beside it on the `ToolResult` (`chatOutline`), not in its text, so the outline code stays in each tool's one outline (no registry by tool name, no second copy in the chat), and the outline's own saved file (a list's entries a line) is in the chat's workspace too. The stub gives the outline in place of the preview of the first 30 lines, cut a line at a time to its budget. (2) Every large JSON result's stub gives the parts to act on in full, each capped at 4,000 characters, 8,000 in all (`… N more` and the jq query to read the rest, then the parts with no room named): one list, `LargeResults.ACT_ON`, which also sets what an outline never cuts (all but notes, warnings and the check's typing, which the tools outline themselves), and `ACT_ON_BY_STATUS` for a `needs_descriptions` round's fields (a result's `fields` is otherwise often only an inventory). Results the user must be shown as they are keep their behaviour. The inline limit is unchanged. | DESIGN.md (Ask Stroom AI, large results); TOOLS.md (large results) |
| 2026-11-22 | Four fixes from user test chat 184 (Microsoft 365 audit, group Messaging). create_pipeline proposes a source type group's new pipeline with the group's pipeline name (the one build_translation_xslt named), whatever name the agent passes, the user still able to change it in the form, `name_note` saying so in the result. The catalogue check refuses a `for_each` group whose field reads its items whole (`item: true`) where they are objects with fields of their own, naming the keys and suggesting `{path: <leaf>, field: <key>}`, and the mapping check warns of it; `could_type` lists the arrays of objects kept as Data with their keys. The draft's offer of each source type's own System/Name is in the System/Name note itself, not a note of its own a client's cut list of notes can drop. A constant TypeId's From in the Field mapping says it is the event type and what recognises it, from its rule's conditions. | TOOLS.md (create_pipeline, catalogue_event_types, draft_translation_mapping, write_documentation) |
| 2026-11-22 | survey_feed's agreement to fewer streams a call counts only the feed's undeleted streams: a feed holding no more than max_streams is surveyed without the form (seen in chat 183: a feed of 2 streams, 4 more deleted, asked the user to agree to 2 a call). | TOOLS.md (survey_feed) |
| 2026-11-22 | A JSON value holding a NUL is no longer something to map: Stroom's XML writer removes NUL and keeps escaping on (stroom#6036, in 7.14). The sample profile still lists `nul_strings`, its note saying no transform is needed; the draft no longer notes it, and the json-input guide says so (seen in chats 182 and 183: the old note had the agent spend calls adding strip_control). | TOOLS.md (draft_translation_mapping) |
| 2026-11-22 | Three tool fixes from user test chat 183. build_translation_xslt's domain split writes a repeated user's Id (`repeat`, a User the schema lets repeat) as a `for_each: {array: <field>}` group at the User with `Id` (`strip_domain`) and `Domain` (`domain`) items, in place of the repeat, so the build is valid with no agent work; Keep turns it back into the repeat, and the domain question reads a repeat entry's JSON array values one by one. record_source_types puts `user_chose` first in its result and its hint: what the user chose in the form, said plainly, with how it differs from the agent's suggested group and source types, and not to ask again; outlines of large results always keep it (`LargeResults`). read_document reads the event schema's elements for `element` (or `elements`) with no uuid and no type, as with `type: XMLSchema` (the newest version: read_document takes no build). | TOOLS.md (build_translation_xslt, record_source_types, read_document, large results) |
| 2026-11-22 | Three changes from user test chat 183 (Microsoft 365 audit, Messaging group). (1) A held value is a document, not structured data, and is kept as one Data value (not in `xml_fields`; its parts mapped only if the user asks) when a sibling field (same parent) names a format other than XML or JSON (values compared, never names; `HeldMarkup.STRUCTURED_FORMATS` is the one small set of structured types, so an unknown type falls to a document), else when it is HTML (XHTML namespace, or root and most names in `HeldMarkup.HTML_ELEMENTS`), else when its structure isn't clearly alike from record to record within an event type (the catalogue's first way per record, else the sample; nearest-neighbour Jaccard of element/attribute path sets, 0.8, in 80% of records): a clearly varied one asks the agent to confirm with the user, an unclear one shows 2–3 samples (200 characters, white space collapsed) and asks the agent to judge from what it knows of the source or ask the user (decided by the user: rely on the model where the evidence isn't clear). Chat 183: Teams bodies (`ContentType: html`) drafted through `xml_fields`, each HTML part mapped as Data and 4 malformed bodies warned "did not parse as XML". A uniform payload (case 49's SOAP envelope; Windows events whose EventData varies by id) stays field-mapped; no draft golden changed. `profile_sample` says the same (`HELD_DOCUMENT_NOTE`). (2) A placement path may start `EventSource/` (`EventSource/Client/Name` from `event.ClientInfoString`), checked the same way from the root, written in the event type's rule; one the common entries already write is refused (the rule's entry would silently replace the common one for that type's records only: refused, so the common entry stays the one place it changes), and left out (said) if a catalogue still has it. `could_type`'s `schema` lists EventSource's open leaves (partly written objects first, alike objects together, at most 4, not System). (3) A field whose values are items with fields of their own placed at a leaf is refused, naming the keys, with a `for_each` group and (JSON input) an `xpath` picking one item suggested; build_translation_xslt's mapping check warns of a typed entry reading one (chat 183: `event.Parameters`, `{Name, Value}` items, written as `NameFW to personal`). | TOOLS.md (draft_translation_mapping held documents, catalogue_event_types placements and could_type, the draft's catalogue rules), guides mapping and json-input |
| 2026-11-22 | Seven Stroom AI leftovers. `create_pipeline standalone=events` sets the JSON parser's `stringTruncateLength` where the user chose `long_values=whole`, as a pipeline from a template does (`LongValues.parserLimit`). Where the user chose whole and the parser still cuts a value, triage keeps it for review but gives the build's reason (kept whole, the recorded limit, the longest value seen, raise it with `update_pipeline`, `draft_translation_mapping` raises a recorded limit on a longer value) through a new explained-errors list beside the accepted ones (`BuildProgress.explainedErrors`, `AcceptedErrors.explainedFor`, `ErrorTriage.triage(..., explained)`): the class is the rule's, only the reason changes, and an accepted error stays accepted. `WrittenTwice` checks the mapping's common entries against each rule's (not common against common, which would repeat per rule), preferring the rule's entry for removal unless the common one is the Data beside a typed element, and reads a `repeat` entry as a group over its field's values, so a repeat Data and a `for_each: {array}` group on the same field are the same input. rebuild_mapping reads a repeated Data outside a `data_parent` back by its Name where it is the generator's shape (a constant Name; a Data named from its value stays unread), a JSON array's members (`x/*`) as the field, and a loop writing a bare leaf a value as `repeat: true` where `EventSchema.repeatsInPlace` allows (the schema is passed in from rebuild_mapping; without one such a loop stays a problem). The draft lists a time held in XML once in `time_candidates` and the timestamp note, by the path it maps it by (`HeldXmlPaths.leftOut`). | TOOLS.md (create_pipeline standalone, step_sample triage, build_translation_xslt notes, rebuild_mapping, draft_translation_mapping) |
| 2026-11-22 | The catalogue's could_type hint is worded strongly ("These fields should be typed: each one the schema has a home for belongs in a placement, not in Data") with an example call; no pause on confirm (tried, decided by the user: Haiku confirmed straight through it). Weaker models may need the user to ask once for stronger typing; the user guide says so, with an example request. Eval case 60's reference padding removed and its typed_at_least set to what a correct mapping types. | TOOLS.md (catalogue_event_types) |
| 2026-11-22 | Documentation and catalogue fixes from user test chat 182 (Azure M365 audit, Messaging group). The generated Field mapping summarises a catch-all rule no sample record reaches (it writes Unknown, holding each of its N fields as Data) instead of tabling every field as "(no sample record reaches this rule)", and write_documentation asks no descriptions for fields only it writes (115 asked in 5 rounds, about 3 spent on them); a catch-all the sample reaches, or any rule without a sample, keeps its table. A kept-Unknown reason ends its sentence. A source type group's counts line says how many of the sample records the group translated, the rest passed over, and the guide asks the agent not to count the sample in Purpose. Errors of the same class, element, severity and message pattern are one row across the streams, counts added. The field descriptions hint forbids a code's meaning the values or source notes don't show, and saying whose an Id is unless its name or the notes do. catalogue_event_types' check lists in `worth_a_look` (never a refusal) an event type whose TypeId's verb is itself an action element of the build's schema (read from EventDetail's choice, not a list) other than its event_detail (`Move-MailToDeletedItems` as Update; `Update-InboxRule` for a rule created is left alone). | TOOLS.md (write_documentation, catalogue_event_types) |
| 2026-11-22 | A source type value or name with control characters (user: "a source type name with control chars should have them stripped before insertion into System/Name"). The per-source-type System/Name entry reads the source type field with a new transform, `clean` (control characters but tab, new line and CR, and U+FFFD, out, as `HeldText.CONTROL`; then `trim`), as the group's `source-type` function strips the value to tell its source type, and its map keys are cleaned alike (`SourceTypeSystemNames.key`); read with `trim` alone, a value with a bell or an ANSI colour code's escapes matched its row but missed its name, and its Event, with no System/Name, wasn't valid. One transform a combination of two, not a list of transforms: the smallest generic change, matching the tools' reading (unlike `strip_control`, which takes an ANSI code's parameters out too, and so wouldn't match the row the tools recorded). Every System/Name the user gives (one name, each variant's, each source type's, the registry's feed and row names) is written without control characters (`HeldText.clean`). | TOOLS.md (draft_translation_mapping, the generator's `clean`) |
| 2026-11-22 | rebuild_mapping reads a `max_length` cap back (`substring(x, 1, N)`, `ReadIdioms.capped` by the `max length` shape) as the entry it cuts with its `max_length`, plain, transformed, defaulted, repeated or a group's item, so mapping → XSLT → rebuild is the same mapping (an xpath before); a repeated Data entry's value transformed or cut is read with its `transform` and `max_length` (only `.` was before). A loop of one element per value with no variable holding its item (written by hand, or a generator's `repeat` loop: one Email per address, each with its From/EmailAddress) is read back as a `for_each` group on that element (`HandLoops`): fields relative to it, the value `item: true`, its items a field's values (`array`) or `tokenize(field, 'separator')` (`split`, noted as trimming and dropping empty pieces). Since `repeat: true` writes only the leaf or its element where that repeats in its own parent (8cf4f1fc48), a loop writing a higher element would read back as a refused repeat; as a group it regenerates the same Events and validates. A loop reading below its value, writing a Data or a bare leaf, or holding another loop or a template call, is still not read; with the kept mapping, a repeat loop that still reads as it generates keeps its entry. | TOOLS.md (rebuild_mapping, the length cap) |
| 2026-11-22 | An event type keeping most of its fields as Data (the `typing` note's threshold: at least 5, and 80%) is given `could_type` in the catalogue's check result, for the agent only (seen in Haiku eval run 1, case 56: only what the required-element gate demanded was placed, a Data share of 0.93, and only the user was told it was worth a look): its Data fields (most filled first, at most 12, each with its fill rate and an example value, the vendor's code aside) and the schema's elements under the objects it writes and its action element's other children (capped). The hint asks for placements of those that have a home in the schema, from what the agent knows of the source; nothing is refused, no field is matched to an element by its name, and the set summary is unchanged. The eval's Data-share caps (cases 56, 60, 61) are replaced by `typed_at_least` per typed entry (distinct typed leaf paths under EventDetail, Data aside), as a build keeping every leftover field as Data can't meet a share cap; the share is still reported, and the distinct typed leaf paths by TypeId (`typed_paths`) beside it. The cases' references type more of their records' fields (the mailbox and the first item read, the sender's device and the message's From, a chat's thread and channel, a user's domain and authentication service, an outcome from ResultStatus, a file's Id and Type), so each `typed_at_least` sits above run 1's build and below its reference. | Event type catalogue |
| 2026-11-22 | Typed placements may read an `xpath` or a `lookup`, as the mapping's fields entries do (seen making the eval references pass the placements gate: case 56's inbox rule Name, an element the schema requires, is read by an xpath out of the Parameters array; 50 of 75 reference cases were refused with their required elements left empty). Their values aren't checked (said in the check's `not_checked`); the path, schema, repetition and a lookup's key field checks stay; `data_name` and `data_parent` stay refused. The gate counts the draft's common entries written below the action element (`CatalogueCheck.Drafted.commonPaths`), and a condition or placement on a path into a held field an extraction gives (`soap//CustomerId`, `soap` extracted and in `xml_fields`) is read from the extracted value (`MappingConditions`), not taken as absent. The eval's reference catalogue (`EvalCatalogues`) carries each event type's placements: its first rule's typed entries below its event detail, then the mapping's common entries there, the fixed Action, a given outcome and Data aside; a case's own Data Splitter is saved in the build before its records are catalogued, as an agent saves it (cases 06, 07 and 09 name fields only theirs gives), and `TestEvalCatalogues` runs the gate over every reference catalogue in seconds. | TOOLS.md (catalogue_event_types) |
| 2026-11-22 | Repetition for placing values is the element's own, in its parent's content model, not an element's above it (seen on the combined tree with typed placements: an Email repeating in Send/Payload made its From count as repeating, so a for_each on Payload/Email/From and several values on Payload/Email/From/EmailAddress went unrefused). build_translation_xslt's `repeat: true` writes the leaf, else the element holding it, a value each, refused (with a for_each on the repeating element suggested) when only an element higher up repeats; the catalogue's typed placements check groups and several values the same way (`EventSchema.repeatsInPlace`, `takesSeveralInPlace`); an index field stays multiple when anything on its path repeats (`canRepeat`). | TOOLS.md (EventSchema, build_translation_xslt) |
| 2026-11-22 | The user's choice for JSON string values longer than the JSON parser's `stringTruncateLength` (10,000) is a recorded build decision the tools follow (user test chat 182: "Cut them", said in the chat and kept nowhere, so the parser's review Warning refused every clean step and `create_processor_filter` refused to process; eval cases 56, 60 and 61 failed the same way once step_sample stepped past each stream's head). draft_translation_mapping with a build asks it in a short form ("Keep them whole (raise the JSON parser's limit to L characters)" or "Cut them at 10,000 characters", naming the fields and the longest length; L twice the longest, rounded up to a multiple of 10,000) or takes `long_values=whole|cut`, and keeps it in the build record (`long_values`: choice, limit, longest, fields, how, recorded), changed later only with `user_changed`; once chosen the note says the choice, not to ask. Whole: create_pipeline sets the build's JSON parser's `stringTruncateLength` to L, update_pipeline on a pipeline made before (unless the call sets it); `maxStringLength` stays untouched. Cut: triage classes the parser's Warning benign for the build's pipelines (accepted, saying the user's choice and when it was recorded), so a step can be clean, and write_documentation keeps it with the doc's accepted errors (so it holds after promotion) and says to say so in Open items. No choice recorded: for review as before, its reason naming `draft_translation_mapping build= long_values=`. Without a build nothing is asked or kept. | TOOLS.md (draft_translation_mapping, step_sample, JsonStringValues) |
| 2026-11-22 | The event schema model takes an element's repeatability from its own maxOccurs and those of the particles around it (sequence, choice, group reference), and a choice's members as alternatives only when neither the choice nor anything around it repeats, for every schema version held, with no element named (seen building eval references: event-logging 4.1.0's View, Move/Source and Authorise hold their objects as a choice of elements each maxOccurs 1 inside `MultiObjectGroup` with maxOccurs unbounded, and build_translation_xslt refused a group of Folders or Users as "the schema allows one Folder there", and an Object and a Folder in one View as alternatives). A one-of choice stays exclusive (Network's Connect and Close), and an element that occurs once in a sequence that doesn't repeat stays once (View's Outcome). read_document's `element` description says `any_of` for a choice whose members may be mixed, `one_of` otherwise. An index plan's field read from such an object (`EventDetail/*/Resource/HTTPMethod`) is now marked multiple, as it can hold several values in one event, and written as an array when it does (as 3.x's already were). | TOOLS.md (read_document, EventSchema, build_translation_xslt) |
| 2026-11-21 | Once the user chooses the time zone in draft_translation_mapping's form, the draft's notes no longer say the zone is theirs to say (a time's "has no time zone or offset" note dropped, the joined-times note kept without it), and the draft's hint no longer lists the time zone among what to decide (seen in chat 182: the zone answered in the form, then asked again in the chat). | TOOLS.md (draft_translation_mapping) |
| 2026-11-21 | step_sample steps every catalogued event type (seen in chat 182: the first 50 records of each stream, 57 of the 100 passed over as other source types' records, and nothing said whether any of the build's 7 event types was among the 43 left): with the build's catalogue and the default limits, a stream's head is its first 50 of the group's own records (those passed over not counted), then the streams not yet ended are stepped on until each event type has been, within the existing bound (500 records a call, and the call's time, which past the heads stops only the search, the verdict recorded as usual); a record's event type is its output's `EventDetail/TypeId` (dropped types and the catch-all not looked for); the result gives `stepped_by_event_type` and `not_stepped` (not in the sample, or not found within the limit) and the hint says which; no catalogue, as before. | TOOLS.md (step_sample) |
| 2026-11-21 | A mapping entry's `max_length` cuts its value to that many characters after any transform (`substring(…, 1, N)`, every input kind, groups and repeat too; refused with value, map, time_format, fill_template, mask_names and on group entries); the JSON long-strings note names it in place of an xpath, and says the JSONParser cuts at its stringTruncateLength first (seen in chat 182: `substring(event.Body.Content, 1, 10000)` selected nothing for JSON input, and the agent dropped the cap the user chose). build_translation_xslt warns (never refuses) of a rule writing the same input to two places as Data and Data or Data and an element, with the `changes` removing one; two typed elements are not warned of. The draft maps each node of held XML once: its full path, or `//name` only for a name found at several depths, an attribute only under its element's path (chat 182: a Teams body's values written two or three times). | TOOLS.md (build_translation_xslt, draft_translation_mapping, Composite keys and rendered values) |
| 2026-11-21 | record_source_types keeps every registry row a call leaves out of `rows`, parked ones too; only `remove` drops one (seen in chat 182: rows naming only the group's two source types, given to record their System Names, dropped the feed's three other parked source types, and asked the table and scope form again). | TOOLS.md (record_source_types) |
| 2026-11-21 | EventSource/System/Name per source type (approved by the user after chat 182, where "as per source type" couldn't be expressed): in a build whose scope is a group of several source types, draft_translation_mapping's `system_name` may be keyed by source type; the draft writes Name from the source type field (`field` and `map`), build_translation_xslt puts the names on the group's registry rows when it saves the group (only `system_name` of those rows; the draft stays read-only), and an unnamed group's note offers one name or each its own. A System/Name read per record stays in its group's own System part, never the feed's common module (in chat 182 a map there left a later group's records with no System/Name). Refused for source types not told by exact values of a record's own field (pattern, list item, no value, held readings, combinations, a part's meta). | Translation; Aggregated feeds |
| 2026-11-21 | Typed placements are decided in the catalogue (decided by the user, after chat 182: Azure M365 audit events with almost no typed elements, `affected` set once, wrongly, and accepted unchecked, then stand-ins): an event type may carry `placements`, mapping fields entries below its action element (field or constant, the mapping's conversions and `for_each`), from the agent's knowledge, with no name matching anywhere; `affected`/`affected_as` is read as one. The catalogue's check refuses, where proposals bring them, a path the schema hasn't below the element, a field the records haven't (the nearest record fields named), repetition that doesn't fit, and values the element's type, values or pattern refuses once converted (the fix named); confirmation is refused while an element the schema requires of the action element is left empty (`unplaced`, derived from the schema); a high share of Data is only worth a look. The draft writes placements as typed entries, each field once, the rest as Data; fields empty in every sampled record are left out of the rules. Placements are in the source notes row by row; the set summary is unchanged. | Event type catalogue |
| 2026-11-21 | The query tools' times are in the user's time zone (decided by the user): run_stroomql, sequence_query, esql_query, get_current_datetime and get_current_date take `timeZone` (local, UTC, a zone id or an offset), else the user's Stroom time zone preference, as the UI applies it; `local`, and a preference for the browser's zone, are the browser's zone, which the chat sends with each question, and over `/mcp` the preference's zone, or UTC said in the result; every result states the zone. Applied without core changes: the query's `DateTimeSettings`, the conditions' date points put in the zone by the tool (Stroom works them out in UTC), UTC result times shown in the zone, timeFrom/timeTo resolved in the zone; ES|QL's own date functions stay UTC (needs a `time_zone` from `ElasticEsqlService`). | TOOLS.md (Time zones) |
| 2026-11-21 | The query tools' default time zone is the user's device's (decided by the user, replacing the Stroom preference): the zone the chat's browser sends, unless the user names one (`timeZone`); over `/mcp`, which has no device zone, UTC with a note; the preference read (`UserTimeZonePreference`) is removed. Results say what their relative times stood for (run_stroomql: "In its conditions day() = …"; sequence_query and esql_query: timeFrom/timeTo as ISO times, in UTC too), as the Stroom UI works `day()` out in UTC. | TOOLS.md (Time zones) |
| 2026-11-21 | ES|QL's own date work follows the call's zone (decided by the user, a core change): `ElasticEsql.Request.timeZone` is sent by `ElasticEsqlService` as Elasticsearch's `time_zone`, so `DATE_TRUNC`, `BUCKET`, `DATE_EXTRACT`, dates without an offset and the rows' dates are in it; a cluster that refuses it runs the query again in UTC (`Result.timeZone` null) and esql_query says so. | TOOLS.md (Time zones, esql_query) |
| 2026-11-21 | A path a call holds for its result file (`SessionWorkspace.newFile`) is released when the call ends, whether it failed or wrote nothing there (`AbstractWorkspaceTool.execute`), not after an hour, so a failed call leaves no gap in the names (decided by the user); a call releases only its own holds. | Workspace |
| 2026-11-21 | Conditions' times and the table tool's expressions follow the call's zone (decided by the user): esql_query's and sequence_query's Elastic `where` times on date fields are put in the zone; the table tool's date rounding and `day()` run in it, and its result says so. formatDate/parseDate stay UTC unless given a zone (Stroom's own behaviour), said in results that call them. The device zone after a node restart (until the next typed message) stays a known gap, and the zone is shown in results only (both decided by the user). | TOOLS.md (Time zones) |
| 2026-11-21 | formatDate and parseDate without a zone are given the call's (decided by the user): run_stroomql and the table tool add it as the third argument before running (with Stroom's default pattern for a date alone), so every time in a result is in one zone; the table tool takes `timeZone` like the other query tools (decided by the user, ~100 characters of description). Queries and columns the agent proposes for saved documents (propose_query, dashboard changes) are left as written: one user's zone isn't baked into shared documents (decided by the user). | TOOLS.md (Time zones) |
| 2026-11-21 | Joins and sequences are steered by facts, not steps (decided by the user, after Haiku joined two queries' rows by reading them in all 12 runs of eval cases 71 to 74): a guide of facts, `stroom://guide/joins` (`get_instructions guide=joins` in the chat), replaces the join and sequence guidance, which becomes one line pointing to it in the server instructions and the chat's tool guidance; run_stroomql's description names the guide, the table tool's "a StroomQL join is better" is shown over `/mcp` too, esql_query's is unchanged; a query of a second data source ends with a one-line hint to the guide, once per pair of sources (the chat's question, or the MCP session's last 10 minutes); run_stroomql and validate_stroomql errors say when group by, sort by or limit follows select, or order by is used. Dropped: forms mapping names across data sources, and saved IDs. | Reading Stroom's data |
| 2026-11-21 | StroomQL joins (decided by the user: no new tool, guidance and descriptions only): the tools take joined queries as Stroom does, each joined data source checked as the first is; a classic dashboard refuses a query that needs join support; a StroomQL join when both sides are Stroom data sources, the table tool's join for tool results, attachments and values in no index. Sequences are left to a sequence lane. | Reading Stroom's data |
| 2026-11-20 | From a review of the catalogue work and the user's decisions: a re-shown set labels its event types changed since the user last saw it `changed since shown` (whoever changed them); the source notes' Event types tables get Translated as back; a kept mapping older than its XSLT's last save gives way to the XSLT's; a catalogue's origin (`made_by`) is kept through a hand edit read back, so the catch-all guard holds; an ended MCP session is never put back in the transport; a form is taken as unanswered only when its own send failed; progress is sent off the shared timer; the catalogue's outlined summary is cut by lines; a build_translation_xslt save naming only the XSLT's uuid is checked against its build's catalogue (confirmed event types, vendor's code, catch-all) as a save by build is. | Event type catalogue; /mcp |
| 2026-11-20 | catalogue_event_types runs each pair regex once a text for the whole call (decided by the user, after the translation tools' speed-ups; seen in eval case 36 on Haiku: 60 pair regexes over 1,000 records run three times a call, on records read separately by the draft's pairs, the check's record index and the records listed with their held fields): one `PairMatches` made for the call and passed explicitly (not ambient) through `DraftMapping.draft`/`withPairs`, `CatalogueSample` (each `RecordIndex` of its checks) and `HeldKindRecords.unpacked`, keeping each regex's first match by its regex, flags and text, so a text that differs is matched afresh; draft_translation_mapping's draft shares one between its pairs and the catalogue's ways (`WayCheck`). Bounded (250,000 matches, 16 million characters a call; past either, matched without keeping). One evaluator still: results unchanged. Case 36 replay: catalogue_event_types 3.4-3.8 s to 1.5-1.8 s a call, draft_translation_mapping 3.8 s to 2.8 s. | Event type catalogue |
| 2026-11-20 | The translation tools are faster with the same results (decided by the user, after profiling eval case 36 on Haiku: build_translation_xslt 126 s, draft_translation_mapping 33.5 s): one evaluator still, with what it works out kept where it can't change. A mapping's facts the conditions need (extracted fields, each field's unescape, nil values as literals, rules in order) are worked out once (`MappingConditions`); a sample check reads each record once for all its parts, its extracted values, rule and each way's verdict shared (`CheckedRecords`, also by `CatalogueKept.taken` for every way on its own); the check again after the domain split or stand-ins answers reuses each part only where what it depends on is unchanged (`CheckedRecords.forMapping`, `MappingSampleCheck.Earlier`: a split keeps records, extractions, rules and verdicts; nil_values can change a rule, so rules and verdicts are told again over the same extracted values); the draft's `WayCheck` extracts a record once by its texts for every way. Measured on the replay: build 126 s to 10 s, draft 33.5 s to 3.8 s; catalogue_event_types unchanged at about 3.3 s (its draft, record index and held-field records each still extract the records). | Translation |
| 2026-11-20 | build_translation_xslt asks its forms before the sample check where they don't depend on it (decided by the user; seen in eval case 36 on Haiku over Claude Code: the check of a 1,000-record sample ran 61 s before the first form, and Claude Code gives up on a call after 60 s with no response or progress notification on it): where a new source type group's Events go is asked before the check (kept for the next call should this one save nothing); the forms on what the check found (domain split, stand-ins for none, confirmed event types translated otherwise, rules kept as Unknown) follow it; while the check runs the client is told it is still going every 5 s (`CallProgress.whileWorking`), which resets Claude Code's idle clock. | Translation |
| 2026-11-20 | A call the client cancelled over `/mcp` gets no answer, as the MCP spec says (decided by the user; MCP SDK 2.0.1 sent one): what it did stays done, and the session's next tool call result says, one line a call, what it completed. | The /mcp endpoint |
| 2026-11-20 | A build's draft translation mapping (and every mapping sent for a build's XSLT) is kept with the build, for the user, in the user's own workspace, so a new MCP session of the same user picks it up (decided; seen in eval case 36: a client that started a new session lost its draft); the newest wins, a result built on one from an earlier session says when it was drafted, and another user never gets it. A draft made with no build stays with its session. | Translation |
| 2026-11-20 | Large results for a client outside Stroom (decided by the user: "outline + saved file, all"; seen in the Haiku evals, results of 50k–110k characters saved by Claude Code where the agent can't read them): one mechanism (`LargeResults`) saves the whole to the workspace and outlines the large parts of survey_feed, catalogue_event_types, draft_translation_mapping, build_translation_xslt and write_documentation; step_records takes `locations_from`. | Translation (Large results, outside Stroom) |
| 2026-11-20 | From the Haiku eval runs of the event type catalogue (decided by the user): draft_translation_mapping outlines a draft over 40,000 characters for a client outside Stroom (saved to `/outputs/drafts/<build>.json`, read a rule at a time, built with `changes=`; `changes={}` builds it as it stands), and build_translation_xslt counts each rule's Data in such a result; the draft reads the items of a repeated group as records where the catalogue does (`for_each`), the reading an earlier catalogue_event_types call gave winning over the latest mapping's; a JSON list of values is one Data a value; a declined catch-all is asked about in the chat (another event, `catch_all.translation`, or event types for those records) and build_translation_xslt refuses while it is unconfirmed; a confirmed event type's lost vendor-code Data is warned of; a promoted catalogue is carried in before copy_pipeline; the check refuses an `equals` or `one_of` on a value that differs from 3 or more of its field's values only in a part that varies, and suggests `starts_with` or a named group (a code is never refused); a description is optional, and eval cases score a Description on every event only where the records say what happened; a feed is taken to name its event fields one way (case 67 kept for the reference run only). | Translation (Event type catalogue) |
| 2026-11-19 | The event type catalogue replaces classify_kinds and kind fields (seen in user testing: a Pega feed's only telling field was its logger, and one logger writes several event types; one field rarely tells a source's event types apart). `catalogue_event_types`: the tools give evidence (telling fields, shapes, examples, the draft's rules as a seed for the agent to correct, never the user's); the agent proposes event types by TypeId (add, change, remove), each recognised by ANDs of conditions (with `not`, `starts_with` and `contains`; no OR across fields; never the source type field); every proposal is checked against every sampled record read as processing reads it (counts, overlaps refused with telling fields, uncatalogued records by shape, unparsed, may be several, not checked, a regex guard, the string cut); the user confirms a set at a time in short forms (only in the form), then a catch-all for uncatalogued records, always, not an event type. Decided by the user: one set of words (source type, event type, record, recognised by, uncatalogued records), never "kind"; Verb-Object TypeIds for every source with the vendor's code as Data; Description from the record's message, else the documentation, else the agent's fixed text; a sole event type may take every record; nothing migrated; the lifecycle in scope (uncatalogued records become proposals, the catalogue carried into a next version, hand edits read back, a hand-written catch-all writing a real event read back as the catch-all); record_source_notes keeps fields and documents only; eval cases rescored and run on Haiku, the eval user deciding the catalogue form. | Translation (Event type catalogue) |
| 2026-11-19 | Kind fields by shape, not length (seen in testing: a Pega feed's `event.logger_name`, Java class names past 80 characters, refused as "whole messages", while `source_host`, `nodeId` and `level` were offered, so the user could only choose one kind; a SOAP-only `operation` on a third of the records then settled the choice unasked). (1) A qualified name (three or more identifiers joined by `.`, `::`, `/` or `$`, no whitespace, up to 200 characters) is a code in `KindFields`' value checks and in the draft's; digit-led parts, so addresses and versions, are not. (2) Fields named for where a record was handled (hosts and nodes, severities, a shipper's own fields), by their own and their parent's name, are never offered; the user may still name one. (3) `KindFields.Concern` splits hard reasons (no field, no value, a value a record) from the values' shape (messages, addresses or times, too many values): a `kind_field` with only a shape concern is put to the user in the confirm form, and their answer decides; without forms it is taken as said. (4) A field named like a kind field settles the choice only with a value in most records, else it is a candidate. (5) A certain choice inside a held value is kept in the notes so the draft reads it. Generic only: no product-specific names. An event catalogue of conditions will replace kind fields later. | Translation; Aggregated feeds |
| 2026-11-19 | From user testing (an OpenWebUI audit stream of 787 newline-free JSON arrays, 67 MB): a sample stream's part is read as a stream of whole events, never cut, characters (not a count) deciding how many in every format: a JSON array's items, an XML document's records written back in its own root (or fragments), or lines; each part up to its share of `ai.sampling.maxCharsPerStream` (2,000,000) characters a stream, never less than one event of `maxEventChars` (100,000), so every chosen part is read; an event over that is read through and left out, said with its length and longest string value, which still feeds the `long_strings` warning. At most 20 parts, chosen spread through the stream from its first to its last, in survey_feed too, whose coverage names the parts read; survey_feed's `max_chars_per_stream` stays each part's own budget (2026-11-08). Text cut at a read limit is said to be cut, never "isn't valid JSON"; a sample cut short by a call's time isn't cached. | Reading Stroom's data; Onboard a feed that already holds data |
| 2026-11-19 | A form put aside by a message (decided by the user after a test: the user typed a question in the chat instead of answering survey_feed's source type field form; the re-made call was told the form was closed or ran out and to call again with the same arguments, which came after the question in the agent's context, so the form was shown again and the question never answered). (1) A form of Stroom's own tools put aside by a message is its own outcome: `McpElicitations` gives the tool a cancel carrying what the user sent (`sentInstead`, the first steer stored after the form); an MCP server still gets a plain cancel. (2) Every `Consent` form helper, and `ask_user`, tells the agent, as the call's result, that the user sent a message instead, quoting it: reply to it first, don't call the tool again until they've said what they want (`McpElicitations.sentInsteadText`). (3) A question or choice put aside is answered in the chat from then on (kept for the session by tool and question, as a form that couldn't be shown is: `takesChatAnswer`, `whyInChat`): a later call takes its argument as the user's answer, and one without it is told to pass it, the form never shown again. A confirmation or approval is never taken from the chat: it is asked in its form again on a later call. (4) Words in a form whose answer must be an option or a field's name are taken only when they are one whole, ignoring case (`Consent.exactly`); anything else (a question, say) is put to the agent to answer first and the question is answered in the chat from then on (`Consent.wroteInstead`): survey_feed's source type field, kind field and go-ahead forms, record_source_types' patterns or list items, classify_kinds' kind field. | Summary; The chat run loop |
| 2026-11-19 | From the agent eval (case 36 on Haiku): build_translation_xslt's extraction check reads an XML sample's xpath sources from the first 200 record documents, then, for a regex matching none of them, from all of them before calling it a problem (a warning if the check's time runs out first). The keys of records after the 200th were refused as matching nothing, and the agent saved with an empty sample to get past them. | Translation |
| 2026-11-19 | The draft's `unescape_quotes` for a quoted delimited spec's doubled quotes (a CSV's `""`) applies wherever the splitter spec nests the delimited spec (a syslog header's body, an alternatives part, a part's body), as `unescape_backslashes` does for key_value (`EscapedQuotes.undouble`); a header's fields and the body's text it was read from are left as written. Before, only a top-level delimited spec was read. | Translation |
| 2026-11-19 | From the agent eval (case 36 on Haiku): build_translation_xslt never saves unchecked. `sample: []` is no sample; a save (`build` or `uuid`) given neither `sample` nor `stream_ids` is checked against the build's own sample streams (the newest five), else the newest five its survey read, and is refused, asking for `stream_ids` or `sample`, only when the build has neither; a save whose check read no record is a problem, not ok (seen: `"sample": []` checked 0 records, returned ok, and the domain split, placeholder, confirmed-kinds and Unknown forms were all skipped). | Translation |
| 2026-11-18 | From the agent eval (case 25 on Haiku): the draft's `unescape_backslashes` for key=value values with a backslash-escaped quote applies wherever the splitter spec nests the quoted key_value spec (a syslog header's body, an alternatives part, a part's body), not only a top-level one; a header's fields and the body's text it was read from are left as written. | Translation |
| 2026-11-18 | From the agent eval (cases 60 and 65 on Haiku): classify_kinds refuses an `action` its action element's Action enumeration doesn't hold (e.g. "Add member to role" as Authorise, which takes only Request or Modify; "MFA" as Authenticate), naming the values allowed, and corrects one differing only in case. build_translation_xslt's confirmed-kinds check doesn't count a rule writing an allowed Action as translating a kind otherwise when the confirmed Action is one the schema doesn't allow: following it would fail validation (seen: the mapping's Modify refused as not confirmed, asked once, then "not asked again", and the run ended with the kinds Unknown). | Translation |
| 2026-11-18 | From eval case 61 (a source type joining its promoted group as V1.1): never two filters handed over indexing the same Events into the same index: a follow-on writing to the index a promoted pipeline already indexes the new version's Events into is passed over and said (`follow_on_filters_passed_over`); `create_indexing_pipeline` refuses a production index lacking the plan's fields before it makes the pipeline (before, the pipeline was left behind, the agent's `copy_pipeline` of the production one was refused under its name, and the build's pipeline was no new version of it). | Builds and onboarding |
| 2026-11-19 | From eval case 61: a production Lucene index is never put up for emptying at promotion, as an Elasticsearch one is never put up for dropping. Only an index doc the promotion moved out of the build (the build's own, holding its sample) has its shards deleted first; for any other, `before_enabling` says the filter indexes only the new version's Events, none of which it holds, and that history the new version translates again would be indexed again, the user's to decide. | Builds and onboarding |
| 2026-11-18 | From eval case 61 (a source type joining its promoted group as V1.1). (1) Never two filters handed over indexing the same Events into the same index: a follow-on writing to the index a promoted pipeline already indexes the new version's Events into is passed over and said (`follow_on_filters_passed_over`); `create_indexing_pipeline` refuses a production index lacking the plan's fields before it makes the pipeline (before, the pipeline was left behind, the agent's `copy_pipeline` of the production one was refused under its name, and the build's pipeline was no new version of it). (2) A sample filter whose streams are all deleted reads nothing, so an earlier build's left on a promoted pipeline no longer keeps a later build's same-named test feed from the tidy-up. (3) `copy_pipeline` of a pipeline writing to a production Lucene index points the copy at the build's test index at once (`test_index`); an index the agent made to test with (a word `TEST` in its name) that nothing promoted writes to and no plan or registry names stays in the build and is tidied up, with its `-VERIFY` dashboards. | Builds and onboarding |
| 2026-11-18 | Kinds within source types (decided by the user after an aggregated feed of 65 source types, read by a held reading `event>logger_name`, was asked "Which field tells the kinds of event apart?" with only `time`, epoch milliseconds, and `fields.orig_rt`, epoch nanoseconds: a held reading set nothing aside and the kind field was chosen over every source type's records together). (1) survey_feed asks no kind field and infers none feed-wide once a source type field is set (any reading): `kind_fields` is `{fields: [], by: "source_types", within}` (`SurveyDoc.kindsWithinSourceTypes`), the parts aren't signed as one kind by it, and the survey doc says so; a kind field the user names is still kept, as the user's word (classify_kinds still checks it over the scope's records and falls back where it doesn't tell kinds apart). (2) classify_kinds judges its candidates over the build's scope's records with the fields inside held values as the draft reads them (`HeldKindRecords`: `event.logger_name`, `event/Header/Op`, extracted pairs), so the field chosen is one the draft's rules and the XSLT read; `event>logger_name` is spelt as the draft reads it; a held element named like a kind field (`message/Event/Action`) is taken by name, as the draft takes it. (3) `KindFields` never offers a time-named field nor one of epoch times (`TimePatterns`, scientific notation read as the whole number), and refuses epoch times as a given kind field. | Aggregated feeds; Translation |
| 2026-11-18 | Forms: split, then chat (decided by the user after a real run of 65 source types, whose scope form, a yes/no field each, couldn't be shown, the tool told the agent to ask in the chat and call with `scope=`, and refused that `scope=` because the client shows forms, so the run never completed). Tools build forms that fit; one that still can't be shown has the user's chat answer honoured on the next call, never a loop or a dead end. (1) A form not shown (too large, or the client answered it with an error) is kept for the session by tool and question (`Consent.takesChatAnswer`, two hours), and every chat answer gated on "no form can be shown" is gated on it (record_source_types' `scope`, `patterns`, build_translation_xslt's `own_output_feed`, read before the form is asked, survey_feed's `accept_as_is`, get_field_conventions' `backend`, classify_kinds' `kind_field`); hints say the form was too large to show, or the client couldn't show it, and which argument takes the answer (`whyInChat`). (2) The scope is one multi-select (`Consent.pick`, each source type's share and formats under it, none ticked) and the group's name. (3) A list in a message is its first five lines and "And N more (where)" (`Consent.firstLines`), the whole in the chat or the reply: patterns and list items, streams read in part, accept_as_is's streams, index clashes, a placement's source types, a domain split's fields. (4) Index clashes past 20 are asked 19 one by one and one for the others; their chat answers go by `changes=`, a new version by `index_name` and `change_shared=true`. (5) `Consent.require` checks its form first (a yes/no field's description cut to 300); values to edit too many for one form are shown in the chat and confirmed in one short form bound to them (`shown_id`); a confirmation that still can't be shown is refused, saying why: confirmations are given only in a form, never in the chat, so the model can't approve for the user (decided by the user, 2026-11-18). Both arguments are kept by the call guard for every tool. (6) accept_as_is `true` is the user's yes once the agent was told to ask them. (7) ElicitationSchema refuses a text default longer than an answer may be; the MCP error names the 16,000-character schema limit; a form that can never be shown asked in a call with no id is refused as the tool's fault, not declined. A new version's names (copy_pipeline, a field each) rarely pass 19 (a group's pipeline owns its XSLT, perhaps a converter, and an Elasticsearch index doc or two), so the shown-then-confirmed path is for the exceptional pipeline. | Summary; The chat run loop; Aggregated feeds |
| 2026-11-18 | Promotion fixes from a user test. (1) A role's root that is the feed's own folder is the feed's own location (`PromotionLayout.ownRoot`): the feed in a folder named after it, its own folder given back for "the folder holding the feed's Events folders" (as the question put it) gave `<feed>/<feed>/V1.0`, every role together with no role folders; the question now asks for the folder holding the feed's folder. (2) Only what the build's pipelines use is promoted (the user): an older Data Splitter the build had replaced was promoted with the rest. `PromotionUses` walks from pipelines (and the parents they inherit from), feeds, working copies and modules through elements' documents, reference lookups, XSLT imports and dictionary lookups, and dictionary imports; an XSLT, text converter or dictionary nothing reaches, with its documentation, stays in the build untouched, listed in the review and the approval (indexes and an indexing XSLT holding its plan are always promoted); a folder given by its UUID promotes it; unsure (no pipeline in the build, an unreadable build pipeline, a name pattern), nothing is left out. (3) A form that can't be shown is never a dead end (the user): a changed original's question is refused with what to ask in the chat, and the answer is honoured on the next call (`changed_originals`). (4) Later the same day (the user): no question of its own for a changed original. Write-back is for non-code documents only (code working copies are refused), so a production original changed since it was copied is always overwritten after its backup, and the promotion's approval says so per original (who changed it, when, where the backup goes); the separate form, `changed_originals` and the recorded `original_choice` are removed. A write-back whose backup isn't made now stops before the original is overwritten (before, it went ahead). | Builds and onboarding |
| 2026-11-18 | Awkward characters in the tests' samples (asked for by the user after chat 181, whose form feed no sample had held): a fixture of awkward values, each with why it is there (`AwkwardValues`, in the e2e package and in stroom-ai-impl's tests: C0 and C1 controls, NUL, DEL, U+2028 and U+2029, a BOM mid-text, astral, combining and right-to-left text, zero-width characters, tabs, CR and CRLF in values, quotes and backslashes, XML's specials and entity-like text, JSON escapes, key=value and CSV specials, a value past 10,000 characters, bytes that aren't UTF-8), taken through JSON lines, XML 1.1, key=value, CSV and raw bytes, a held source type, Lucene and Elasticsearch (`TestE2eAwkwardCharacters`), and through the source type parity tests. Found and fixed: (1) XML 1.1 samples and an Elasticsearch indexing XSLT's output were read with their declaration taken off, so as XML 1.0 (build_translation_xslt's sample check read no records; verify_index's trace of a hit holding `&#xc;` found "no document"): an XML 1.1 declaration's version is kept (`XmlTree.withoutDeclaration`); (2) a source type value holding a control character was written as it was into its group's XSLT, which wasn't well-formed: a value read is stripped of control characters (and U+FFFD, which `parse-json()` reads them as) by the tools and the XSLT alike, and an XPath literal never holds one; (3) the JSON parser's cut of a long string was a benign Warning, so stepping was clean and the value lost: it is for review, with `stringTruncateLength` to raise; (4) the declared schema was read past its attribute's quote in Events with no white space whose Description held compact JSON (check_events: "Stroom has no XML schema"); (5) quoted key=value values kept their backslash escapes: `transform: unescape_backslashes`, drafted where the sample has them (`EscapedQuotes`). Stroom core, asserted as it is: the Data Splitter drops control characters but tab and new line (CR among them) and trims values (`DS3Reader`, `DS3Parser.normaliseBuffer`); the JSON parser cuts strings at 10,000 by default, so a longer held field reads differently in a group's pipeline unless the property is raised; the XML writer drops NUL (and its escaping switch, known since chat 177); search results cut strings at 1,000 (`maxStringFieldLength`). | Testing, Translation, Aggregated feeds |
| 2026-11-18 | Events are read as the XML version their stream declares (seen in chat 181: a Teams message held a form feed, bell and escape, which Stroom wrote as `&#xc;`, `&#x7;`, `&#x1b;` in its XML 1.1 Events stream; its schema filter passed the stream, but check_events refused it, "Character reference "&#xc" is an invalid XML character. (line 1)", as `EventStreams` wrote the merged events with no declaration, so XML 1.0, and the agent spent about 30 calls looking). (1) `EventStreams` keeps XML 1.1, with its declaration, when any record declares it (`XmlTrees.serialise(node, version)`; both the JDK serialiser and Saxon write C0 controls as character references); an `events_xml` with a 1.1 declaration is read as 1.1; a 1.0 document holding `&#xc;` is still refused, as it is not well-formed. (2) A well-formedness refusal says where (`WellFormedFaults`): line and column (`NotWellFormedException` keeps the column), the Event it is in (the Nth `<Event>`, or for `stream_ids` the stream and event number), the text near it with control characters shown as `\u000c`, and, for a C0 character reference, that XML 1.1 allows it, that the value is the source's, and that strip_control is only needed for XML 1.0 output. (3) The fetch_events file is always XML 1.1 (`EventsFile.start`), so an event well-formed in its own version is kept as XML, `&#xc;` as stored, where it had been escaped text (`&amp;#xc;`) no grep for `&#xc;` found; an event of another version has its C1 controls, DEL and U+2028 (read differently by 1.1) written as character references, so its values read the same; a text record has its control characters (other than tab, LF and CR, and with NEL and U+2028) written as references rather than left out. Always 1.1 rather than the first event's version: the file is written as it is read, before every event is seen, and Stroom writes all its Events streams as 1.1. | Translation |
| 2026-11-18 | Review fixes to promotion, versions, index claims and held-value parity (a review of 634da95ae4^..2ae8c88afc). (1) The tidy-up checks what uses each item again once the build is promoted, before its first step: a promoted document using it now keeps it (`skipped`, its later steps not run); a promoted pipeline's own processor filters, made in the build, don't; the plan already says a dependant it moves to production other than a pipeline (whose names promotion may rewrite). (2) A production pipeline's `{feed}` index claim takes its filters' feeds only where every filter's can be listed in full (positive Feed selections, a sample stream, an upstream listed in full, through AND or every branch of OR); a Type-only filter, NOT, `NOT_EQUALS`, a wildcard or anything unreadable makes it a wildcard; `NOT_EQUALS` is never a feed read. (3) A meta attribute is refused among readings tried in turn and in a combination's part (the group's XSLT can't read it); alone it reads as before. (4) Held JSON is read as JSON itself in the tools (`ToolJson.loadsStrict`): numbers as written (`2.10`, `1e10`, as `json-to-xml`), `NaN`/`Infinity` not JSON. (5) A held value holding `<!DOCTYPE` is no XML on both sides. (6) A version token inside the name of a feed the build works from, or the group's, is not the pipeline's version (copy_pipeline's proposals, the layout, a group pipeline's default name, a group XSLT's new version, the index-name proposals); with no other, the name is unversioned (V1.0, next -V1.1); `Azure-Audit-V1.0-EVENTS M365 Messaging` is now given ` V1.0`. (7) A token with a number of more than 9 digits is no version (no overflow). (8) The approval and review id are bound to the tidy-up's items (identity, kind, action), not live counts; counts are shown, as of the review, and only another set of items is reviewed again. | Promotion; Indexing; Aggregated feeds; Next version, working copy, or a fix |
| 2026-11-18 | Source types told by a combination of readings (decided by the user 2026-11-17, from external testing: the wrapper's `system` and, inside the held `event`, `logger_name` together tell the source). The field is the parts' readings joined by ` + ` (one text, as before; at most four parts), its value a key of the parts' values joined by ` ‖ `; rows match a key part by part (`match: tuple`, `= Teams + *`), each part `=`, `~`, `∈` or `*`, a part with no value only by `*`, else the `(no value)` row. Refused: parts not the combination's, an unknown operator, `*` in every part, a row an earlier row covers part by part. A pair is inferred only where no single candidate offered is unsplit and each part splits a value of the other into families (values with shapes of their own, several shapes each, so never a kind), offered first with the evidence and rows proposed (the next part's values collapsing to `*` where they share their shapes); three or more parts only as the user names them; kind-named, free-text and plain-text never parts. The group's XSLT reads a value function a part and the key, and tests rows on the key split as the tools split it; parity tested over tuples, and a single reading's XSLT tested byte-identical to before. A registry's `(no value)` row given back by a review (`(no value) no value`) was refused: rows are now given back as they are written. | Aggregated feeds |
| 2026-11-18 | Source types read inside held values (decided by the user 2026-11-17, from external testing: `event` held escaped JSON with `logger_name`, its format varying per record). A source type field may be a reading (`event>logger_name`, `>` into a held value's JSON, XML, syslog header or key=value pairs, told per record; `.` into objects and elements; three held values deep; ` \| ` readings tried in turn, a step naming one format with `xml:`, `json:`, `kv:`, `syslog:`), kept as the registry's `field` text, so an old registry naming a field still reads. Plain text is never read: its records are the `(no value)` row's (`match: none`), offered wherever the survey read records with no value. Candidates come from inside held values too, judged by shapes as fields are, a reading joining a held field's formats offered first; the held format alone (`#format`) only on the user's word; a field named for kinds of event never. The group's XSLT reads the reading by the tools' rules, tested for parity over the records the tools classified. Combinations of fields are a later phase: pairs inferred only when shape-justified, three or more only as the user names them, rows matching tuples with `=`, `~`, `∈`, `*`. | Aggregated feeds |
| 2026-11-18 | A name with no version token is taken as V1.0, as promotion files it: its next version is `-V1.1` (`-V2.0` the major choice), not `-V2`, so the new version goes in `V1.1` beside its predecessor's `V1.0` (found in part B, pinned by e2e). An index name with none still gets `-v2` (index versions are whole numbers). TestE2eElasticNewVersion walks a new version of a promoted Elasticsearch indexing pipeline on a live cluster: names proposed (V1.1, `-v2`), the candidate refused while `-v2` exists (`-v3` proposed), the exact template pattern, indexing and verify_index in `-v2`, the production `-v1`'s count and mapping unchanged and never named for dropping, the role-first layout, and a later new events version giving both promoted indexing versions a new disabled filter, the old ones left as they were (enabled or not) and named in `next_steps`. | Next version, working copy, or a fix; Promotion |
| 2026-11-17 | Tidy-up at promotion (the user): on by default, a choice in the approval form ticked to start (`tidy_up=false` without forms). After promotion, each test feed's streams are marked deleted as the Data screen does (logical, retention purges them), each Lucene test index's shards deleted as the Index Shards screen does, then the test docs deleted: `-VERIFY` dashboards on test indexes, test index docs (never an Elasticsearch index on the cluster), test feeds. Streams, shards, docs strictly in order per item; a failure skips that item's later steps, never fails the promotion. Only what the build's record or workspace proves it made, in its workspace, tagged as the tools', not a source feed, used by nothing outside the build (dependencies, processor filters). The review lists every item (streams and size, shards, docs) in the tree the approval is bound to; the result reports each. | Promotion |
| 2026-11-17 | Role-first versioned layout and follow-on filters (the user). Promotion puts each role's documents in `<root>/<feed>/<Role>/V<x.y>` (role folders always; the version from the pipeline's name, V1.0 with a warning when it has none), or `<roleRoot>/<feed>/V<x.y>` for a role whose root is elsewhere; each role's root chosen per role: where the sibling feeds' pipelines of that role are (proposed), the feed's own location, or a folder the user types (one form; without forms `role_locations` and destinations keyed by role), a new version's defaulting to its predecessor's; the tree lists them, so the approval's digest covers them. A new version goes in a sibling version folder of its predecessor's, whatever older shape that has (never moved). Shared modules as roles `Common` and `Helpers` under the feed; a group's documents in `<feed>/<group>/<Role>/V<x.y>`. A group pipeline's default name has ` V1.0` where neither feed nor group holds a version; tool descriptions ask for the version in a name. Promoting a new events (or records) version gives each promoted pipeline reading the predecessor's Events a new filter, disabled, reading the new version's (listed in the approval); existing filters are never changed, and the buttons disabling the predecessor's are gone: `next_steps` say what to enable, then what the admin disables or removes. `build_status` points those follow-ons at `review_coverage changed_pipeline_uuid=`. | Promotion; Next version, working copy, or a fix; Aggregated feeds |
| 2026-11-17 | Index names filled in and exact template patterns. Production claims compare index names with the variables filled in that Stroom's ElasticIndexingFilter would fill from what the indexing XSLT writes (a fixed text, or `stroom:feed-name()`, once per feed the pipeline processes; anything else stays a wildcard), and a child inheriting a template's index name claims it (a new version's candidate name is filled in the same way, with the build's feeds), so children of a `{feed}-events` template tell feeds apart and a build pipeline for a feed with one is claimed. Generated index templates cover the exact index name, a variable a `*`, not `<index>*` (asked for by the user: `v1*` also covered `v10`); check_index_template warns, not blocking, of a pattern ending in a digit then `*` and of another agreed template covering the index at the same priority. | Indexing |
| 2026-11-17 | Shared modules new-version-only (the user): a build changing an aggregated feed's promoted common module or helpers makes a new version of it (`<feed> common V1.1`: no token is V1.0; the next after the highest the feed knows), imported only by the build's group; the other groups keep their versions and nothing promoted is rewritten. A helpers' new version brings a common version importing it (the chain is by UUID). What a group imports is read from its XSLT's imports. Promotion places a module's new version in a version folder beside its predecessor that no other document joins, and refuses a module working copy from an older build. `build_status` and `review_coverage` say when groups import different versions (`module_versions`). A group's new XSLT is named for its pipeline's new version; copy_pipeline refuses a build's earlier version under the original's name. | Aggregated feeds; Builds and onboarding |
| 2026-11-17 | New version only (the user): a promoted pipeline and the code it runs are never changed in place. copy_pipeline always makes a new version (names proposed and confirmed; `needs_names` without forms; `working_copy=true` refused), a source type group's change goes to a new version of its XSLT without asking, and promotion refuses an older build's working copies of a pipeline's code. Documentation keeps its working copies; an aggregated feed's shared modules too, for now. | Builds and onboarding |
| 2026-11-17 | From a user's test (a promoted feed changed: its pipelines copied under the same names, the user asked to delete the production Elasticsearch index, and did): a production index is decided by its name (written by a pipeline, or named by an Elastic Index doc, outside the build), refused for every build pipeline before any lookup, drop or form, and never named for dropping (`ProductionIndexes`). copy_pipeline of any promoted pipeline asks change in place or new version once per build, proposes a new version's names (`VersionNames`: V1.0 to V1.1, V2.0 offered; index -v1 to -v2, a new Elastic Index doc beside the old), editable, never the original's, and checks the new index name free on the cluster and in Stroom first (even an empty index, or an unknown lookup, refuses), again on its first processing run. | Builds and onboarding; Indexing |
| 2026-11-17 | Text inside a key's quoted value is that value, not pairs of the text holding it (seen in testing: a mail gateway's syslog, `subject="[EXT] Invoice: due"` and `subject="ref=123 status=paid"`, made its key=value body look unread by the splitter, so the draft read it again for pairs, and the subjects' words were listed by classify_kinds as fields its send events read). The draft's pair reading empties quoted values before looking for keys, except a key whose quoted values hold two or more key=value pairs in most records (auditd's `msg`). No backstop in classify_kinds' Reads: the fix covers both ways in. | Builds and onboarding |
| 2026-11-15 | Group pipelines no longer log passed-over records (an INFO line made an Error stream per raw stream per group in production): stepping and review_coverage work them out from the feed's registry. The unreadable-survey note is kept in the build record (a restart or another node had lost it). The survey cleans its input as Stroom does, so raw control characters in JSON lines no longer make a feed unreadable. A form answered while its run was still unwinding to waiting is no longer refused (the wide-sample race). step_sample and step_records step a stream's Context child (`child_type`), so a context loader can be stepped. | Builds and onboarding, Processing, stepping and documentation |
| 2026-11-15 | Constant index fields, only on the user's request (`type: constant`, a value, no source): Elasticsearch maps `constant_keyword` and the XSLT doesn't write it; Lucene a keyword written on every document; an example template's `constant_keyword` fields kept. Generated documentation escapes HTML: values from the data as code spans or escaped text, and raw tags in the written markdown outside code (Documentation renders unsanitised HTML; the tools' own comments and `<br>` kept). describe_data_source `field=` finds one field however the user words it (`FieldMatches`: words in any order, misspellings, descriptions), several close ones ranked, never a silent guess. | Indexing, Processing, stepping and documentation |
| 2026-11-15 | From chat 179 (a small model, ES\|QL questions): esql_query passes on Elasticsearch's warnings (headers, collected with the client's `onWarnings`), with what to do for a multi-valued field (seen: `WHERE ... IN`, `STARTS_WITH` and `LIKE` on a list of recipients gave no rows, and about ten calls went on guessing why); `MV EXPAND` is refused saying it is written MV_EXPAND; a backslash Elasticsearch refuses in a "..." string is explained (double it, or triple quotes); refusals end with one full stop. The tool call guard unfolds arguments written inside a list or object argument's text (seen: the rest of a table call inside eval's text, refused five times for no path). table expressions that write and, or, not, like or == between values are told the function forms (seen: seven refusals saying only "Unexpected token without joining operator"). The chat guidance and esql_query's description say to use run_stroomql (a Stroom search) when the user needs figures that match a dashboard or Stroom search exactly, as esql_query counts the documents of every stream. | Further use cases |
| 2026-11-15 | No stream visibility filter on esql_query, the user's choice for speed: the per-query lookup of the documents' streams (a composite aggregation of StreamIds, a meta lookup, the ones not found as must_not terms) was built and removed, as agents ask many queries in turn. The description says so (results carry no note of it, the user's choice): counts and sums come straight from Elasticsearch and may include documents from streams the user can't see or that have been deleted, so they can differ from run_stroomql and dashboards. Use on the index doc is still checked, and the query audited. | Further use cases |
| 2026-11-15 | ES\|QL for aggregation questions on Elasticsearch (asked for by the user): esql_query, over a core `ElasticEsqlService` (Use checked, the cluster's connection), takes only the commands after FROM (an allow-list, read by a lexer, not a regex), Stroom's filter as Query DSL, rows capped (1,000 default, 10,000 most), cancelled after its time limit, refused before 8.14; a truncated grouped answer counts its groups with a second query. Stroom AI only: StroomQL and dashboards unchanged. | Further use cases |
| 2026-11-15 | From chat 178: once a build's scope is recorded, record_source_types doesn't ask it again for a call that leaves the source types and rows as they are: settings (environment, system names) are written without a form, a different group name for the same source types is a rename with a one-line confirm (refused for a group already built or promoted, whose documents carry its name); changing source types or rows still asks. ECS `event.action` falls back to `EventDetail/TypeId` where an event has no Action (the user's choice: the action elements used had none, so the field was empty in every event); the mostly-empty core field finding also reports a core field no event writes, or the index doesn't list. An aggregated feed's build is promoted to `<base>/<feed>/<group>/<role>` (the user's default): the group's XSLT with its pipeline, the registry, common, helpers and source notes beside the feed. | Builds and onboarding, Indexing |
| 2026-11-15 | A sample value in a documentation table is shown on one line as code: white space run together, backticks as quotes, cut with an ellipsis (seen: a mail body's HTML and CRLF line ends broke the table's rows). Inside a code span nothing else is escaped: showdown escapes it. | Processing, stepping and documentation |
| 2026-11-15 | From eval case 61: a source type group's save takes its kept source types plus those the build's scope joins to it (seen: the promoted XSLT's two, OneDrive left out, so the sample, the XSLT's test, the registry and the passed-over set all missed it); `source_types` given that leave out one the scope puts in the group are refused. A call with no changes starts from the mapping a refused call left (marked unsaved), not the saved one (seen: the OneDrive rules dropped). A save naming the promoted group XSLT goes to the build's working copy of it. | Translation, Builds and onboarding |
| 2026-11-15 | From eval case 61: the choice between changing a promoted source type group's pipeline and making a new version is the user's, recorded in the build record (`group_pipeline_choices`), and asked by whichever tool reaches it first, build_translation_xslt or copy_pipeline (seen: the agent's `copy_pipeline working_copy=true` made the choice, the user shown only "working copy: True"); without forms, copy_pipeline takes `pipeline=change|new_version`. write_documentation doesn't put an error already recorded as benign to the user again. | Builds and onboarding |
| 2026-11-15 | From the re-run of eval cases 60–61: record_source_types ignores a `scope` the agent gives where a form can be shown, and asks the user (seen: scope=["OneDrive"] wrote the group unasked; `scope` is only for clients without forms). A field the sample has, empty in every record, is said to be empty rather than missing (it had been offered back to itself as "did you mean"). An unchanged working copy is decided when the promotion plan is made, so the layout and updated_in_place no longer call it updated while it is discarded. | Builds and onboarding |
| 2026-11-15 | From the eval cases 60–61 (later builds on a promoted aggregated feed): a build never writes into a production index: a pipeline of the build naming a Lucene index outside it is pointed at a test index in the build (`<INDEX>-MCP-TEST`, the production index's fields and the plan's), verify_index searches it, and processing a copy of an Elasticsearch indexing pipeline writing to a production index is refused (step it clean); promotion adds an indexing plan's missing fields to the production Lucene index for any build (before, only for an aggregated feed's group index, so a working copy's new fields were dropped). A scope written before the survey is kept, and a later survey of the build is scoped to it. A group pipeline's verdict ignores warnings on records it passes over (errors still count). The domain split is one answer for an aggregated feed's groups, applied unasked when the promoted groups agree, and the user's latest answer wins (`domain_split`). | Indexing, Builds and onboarding |
| 2026-11-14 | From the aggregated-feed agent evals (cases 56–59 on Haiku): fetch_events reads each part's Meta Data or Context child (it had read part 0's for every part), and stream_meta's per-part attributes read (a part counted from zero failed); record_source_types' reply renders list-member and pattern rows as the registry does (`∈`, `~`); every events build with sample streams has a survey step before classification and classify_kinds waits for it (an aggregated feed had gone unrecognised when the agent never surveyed), the unreadable-survey escape kept; the "kinds you confirmed otherwise" form remembers its answer per table and never asks the same form again for an unchanged mapping, and compares only the build's scope (kinds confirmed for parked source types had raised it). | Builds and onboarding |
| 2026-11-14 | From chat 177 (aggregated feeds and promotion): records a group pipeline passes over aren't records with errors in step_sample and step_records, nor in their verdict, and are counted apart by source type (seen: 304 of 500 "with errors"); survey shapes and locations carry their source types, and the build plan's examples keep only the group's; promotion never offers the build's test feed, and where the source feed's siblings are folders of their own puts the build's documents in a folder of the source's (not shared Events and Indexing folders), each Documentation beside what it documents; write_documentation asks consent once per document a session. | Builds and onboarding |
| 2026-11-14 | From chat 177 (indexing): verify_index counts each check's expected value from the Events through the kept index plan, so a check passes only when the index matches them (seen: counts taken from the index itself, a verification that couldn't fail); a count the agent gives that disagrees is its own error, and a check the Events can't count isn't counted as passed. Core fields of the convention empty in most events are reported (seen: event.action empty in 2,233 of 2,457). create_index_doc tests the cluster before the form and moves the build's own doc to another cluster; the verification dashboard is named from the index doc and reused; workspace paths that are directories say so. The indexing guide and generated docs say how reprocessing works (no _id is set; purge on reprocess), after the agent wrote that the _id was StreamId-EventId. Acted-on users get no ECS user.target.* default, and an indexing filter isn't moved to a group pipeline's new version (the agent tells the user): the user's choices. | Indexing |
| 2026-11-14 | From chat 177: a JSON sample's string values over Stroom's JSON parser `stringTruncateLength` (10,000) are reported before processing (`JsonStringValues`, in profile_sample and the draft's notes), for the user to choose between raising the property and capping the field; the JSON input guide tells the two parser limits apart (truncate and warn vs `maxStringLength`, an error, never lowered). Values holding a NUL are reported too: a NUL from data switches off escaping in Stroom's XML writer (`MyXmlEmitter`), a core bug written up for upstream, its repro tests in stroom-pipeline kept `@Disabled`; `transform: strip_control` is the workaround. | Translation |
| 2026-11-14 | From chat 177: write_documentation gives a link by UUID alone its document's type (the chat lets the model leave the type out, but a saved doc's link opened nothing) and refuses an unknown UUID; it refuses descriptions sent with no pipeline or index plainly (a NullPointerException). The chat shows a step offered again later in a turn once. The xpath tool reads a file with white space before its XML declaration, and names a DOCTYPE only when one is the reason. | Builds and onboarding |
| 2026-11-14 | Each source type group has an index of its own by default, even with its Events in the same feed as other groups' (asked for by the user, from a chat): its indexing pipeline's processor filter selects the Events its group pipeline wrote, so nothing asks same or different index. An index is shared only at the user's word (`draft_index_mapping share_index_with=<group or index>`), and only then are fields merged and clashes checked; promotion refuses another group's index unless the draft recorded it shared. get_field_conventions suggests the group's own index name. The placement form reads "Into the same feed" or "To an output feed of its own", with nothing about indexes. A sample filter naming a group pipeline's working copy is rewritten to its original at promotion. Open: after a new version of a group pipeline, its indexing filter still names the old version. | Indexing, Builds and onboarding |
| 2026-11-14 | Context data may be JSON as well as XML (asked for by the user): told by its first character; an array of entries, JSON lines, an object wrapping them (`entries`, else the largest array of objects), or one entry; parts laid out differently are refused, as one loader reads them all. The loader reads JSON (`input: json`, the CombinedParser's type JSON), and copies a table in no namespace: Stroom's reference store couldn't read back a copy of its JSON elements (fastInfoset: duplicate namespace attribute), worked round in the generated loader, core unchanged. `mask_names` reads a table as an array of mask and name objects or an object keyed by mask, from XML or JSON alike. Text context isn't supported (not asked for). | Translation |
| 2026-11-14 | Context enrichment, only when the user asks (the survey never reads context): a reference may be `stream_type: Context` (Stroom looks up the current part's own Context child; its feed, the one the build reads unless given, is only named in Stroom's lookup logs but always set, since those logs expect one), skipped by the stepping wait; upload_sample takes `context` (or `parts`), sent as a zip of `.dat`/`.ctx` pairs. Lookups take simple or composite keys (`key_fields`), one definition (`LookupKeys`: each part normalised, joined by U+241F) shared by the lookup and build_reference_xslt's loader, so they can't drift. Two generic mapping keys: `fill_template` (numbered placeholders, pattern given, filled from ordered values; unfilled ones left and logged) and `mask_names` (an unsigned 64-bit mask, decimal or hex, to names from a static or looked-up table, by integer arithmetic; unnamed bits logged). `propose_context_lookup` works the details out from the user's broad words (the key from value matching, per part; each output's source and transform), previews records before and after, and confirms in a form. Nothing in the code names a product. Core: two log lines in `ReferenceData` read a reference's feed null-safely. | Translation, Builds and onboarding |
| 2026-11-14 | A source type field may be a part's meta attribute (`source_type_field=meta:<Attribute>`), used only when the user names one: the survey never looks for meta candidates (the user's choice). Each part's value counts for its records. A group on a meta field reads the attribute once a part and passes over a part not its own whole, before any rule, so a high-volume feed is culled as early as Stroom allows (processor filters can't query header attributes); a group on a record field still judges each record, and a feed's registry has one field, so the two never mix in a group (the user's caution). Registry rows gain a list-member form, `name ∈ item` (ASCII `name in item`), for values that are lists: the separator inferred from the values (`,` `;` `|`), items stripped and compared exactly; list values are proposed as a row per item, rarest first. | Builds and onboarding |
| 2026-11-14 | A source type the user names before the sample holds it (a registry row with no records read) can be found (agreed with the user): record_source_types offers two ways, a stream the user knows (`survey_feed stream_ids=[…] find=<row>`) or a search (`find=<row>`: the feed's streams newest first, those the build surveyed skipped, up to 500 a call within the survey's time, stopping once the row has its examples; first matching row wins). What it reads counts into the build's survey, so the row's profile fills in; named streams that hold none of it say so, with the values they did hold. A row still unseen in a group takes its records through the group's catch-all, which logs them (`Caught by rule`). Records no group takes are left to a discovery index (the user's choice), not a new check. | Builds and onboarding |
| 2026-11-14 | From chat 176 (an Azure audit feed whose JSON strings held `\u2028`): the tools split lines as Stroom does, at `\n` only, a CR removed (`DS3Reader` drops every `\r`), not at the other boundaries Python's `splitlines` knows (`\u2028`, `\u2029`, `\u0085`, VT, FF), which had made the survey read nothing, the profile call JSON lines malformed and the dry run disagree with Stroom. Generated and recommended Data Splitter regexes read a record's rest with `[^\n]*`, not `.*` (Java's `.` stops at those characters, so Stroom failed with unmatched content), and the guide says so. survey_feed's refusal for nothing readable says why, per stream (at most five). classify_kinds on a build working from existing feeds waits for survey_feed, which alone finds a source type field (the agent had classified from profile_sample and the feed's source types were never found); a survey refused for nothing readable lets it go on, saying source types weren't looked for. A survey of a feed with a registry takes the registry's source type field unasked, unless the user gives one. | Builds and onboarding, Sample analysis |
| 2026-11-12 | From external test notes (a mail gateway's syslog: `msw <date> <time> [pid] [level] [SEGTrap] id="..."; ...`). Kinds and kind fields: bracketed words before a body's pairs are fields of their own (up to eight prefix words; a date and time of day one `time`, named `message_time` beside a syslog header's); survey shapes differing in a bracketed label (`[SEGTrap]`, `[SEGDeliver]`) aren't merged; a bare bracketed label isn't RFC 5424 structured data (structured data has a parameter or an enterprise's id), so such a message isn't read as a held syslog header. Kind fields are checked by their values wherever they come from: a field of whole messages, or of values holding addresses or times, is no kind field (codes are, whatever they look like); a `kind_field` given that fails is refused with why and the fields that could, never replaced silently; one the agent gives is confirmed by the user in a short form where forms can be shown, not again once they chose it in one; kept or surveyed kind fields the records (as the build's splitter reads them) lack or that fail are passed over. Where the draft's kinds leave most records in none, the fields that could tell them apart are put to the user, and their choice listed at once; with none to offer, the listing isn't recorded as classified, so the plan doesn't go on to the draft. | Sample analysis, Builds |
| 2026-11-12 | From the same notes. Syslog is read deeper in the survey, as other line formats are (its 30,000-line streams could only be stopped at); a stream that still can't be read further is put to the user with how many of its records were read and why, not a name from the agent's result. Field descriptions given in batches are kept, their earlier batches no longer asked for again against old sources; an existing index's doc keeps them between calls too; a field documented from a hand-edited XSLT as it runs keeps the description given with its known source, both ways (a translation edited by hand and rebuilt by turns asked for all ~150 again each turn). | Sample analysis, Documentation |
| 2026-11-12 | From chat 173 (an events doc with 94 "(not in the sample)"). A translation's documentation is stepped over the build survey's examples beyond the sample's first 200 records, so each kind the survey found has its own values; the stepped records are kept for the session, keyed by the versions of everything stepping runs, so the rounds of field descriptions step once (some 20 rounds re-stepped the same 200 records before). An empty Sample values cell says whether no sampled record reached the rule or its sampled events held no value. | Documentation |
| 2026-11-11 | From chat 172. A catalogue (classified) rule carries as Data only the leftover fields its own records hold, as the draft's own rules do (seen: every NetScaler rule given every key any NetScaler message held, and the events doc listing some 200 of them "(not in the sample)"); all of them where the sample has none of its records. get_field_conventions asks the user the backend in a form wherever both can be used and none is chosen, whatever backend the agent passes (seen: backend=lucene passed unasked, and the reply said the user had chosen it); without forms, the agent's backend is what the user said. | Translation, Indexing |
| 2026-11-11 | From chat 171 (NetScaler classifications without the fields their records hold). classify_kinds applies the draft's extractions on their own, not by parsing the whole draft, which a time still to choose (or any other unfinished part) made it refuse, losing every field read from a message. A kind told by a value is shown with `Told by` and `Reads`, as a split's kind is. The draft reads `key = value` with spaces (`spaced_equals`), only in a text of pairs by its other styles; the quoted-value dashed body and joined `k1:k2 v1:v2` stay the agent's (the user's choice). | Translation |
| 2026-11-11 | Fields carried as Data go to the schema element that means them by default, in EventSource as well as the action element (asked for by the user: Netskope Network/Connect's city, coordinates, rule, URL, method and status code stayed Data until the user asked, then the agent mapped them well). By guidance and a nudge, not code: the mapping guide's rule, and the draft's `data_placement` listing each rule's Data entries beside the schema's elements; no field names matched in code (generic draft logic). | Translation |
| 2026-11-11 | The survey gate, from external test notes (a survey that couldn't be covered: big streams no call could read whole, the user's "stop and accept" with nowhere to go, the agent told to raise max_chars_per_stream, the user's "go ahead with a limited sample" ignored, and the survey record deleted to get past the gate). The user can accept the survey as it is (`accept_as_is`, confirmed); every stream read only in part can be settled (stop and accept, or step records further in), and a stop is kept; no read-more hint after either; a filter over stream_ids the survey read whole goes ahead uncovered; a build on an existing feed without a survey record is still to survey. Streams that arrive after a covered survey are left to review_coverage (the user's choice). | Builds |
| 2026-11-11 | One kind of event is classified like any other (asked for by the user: classify_kinds said "nothing to classify" for one kind, so the user was never asked what the events were and the draft left them Unknown). None told apart, the records are listed as one kind told by a field every record shares; the draft makes that kind's rule the rule for every record, without a condition, so a production value the sample lacked isn't left to the catch-all. | Builds |
| 2026-11-11 | From external test notes (a CSV mail log whose kind column was `msg_act`, a name nothing knew: the survey chose its columns afresh in each part and was never covered; the draft made one 'other' rule, so nothing was classified and records went to the catch-all as Unknown). One rule for the fields that tell structured records' kinds apart, `KindFields`, shared by survey_feed and classify_kinds: chosen by values (a few short values that repeat, not one a record, not addresses or times; a field with a home such as a host or user is never one), a kind field's name only a preference and only when its values pass (a message id named `msg_id` doesn't). Sure (a named field passes, or none could be one): chosen unasked. Unsure: the candidates are put to the user, who decides (or names another field, or "all one kind"). Chosen once per survey and kept in its state, every part signed by it; kept in the source notes for the draft, which follows the user's choice and never takes a field by its values alone. | Sample analysis, Builds |
| 2026-11-10 | From external test notes (indexing). propose_dashboard is refused while the session's build has an indexing pipeline whose indexing isn't verified (`BuildProgress`, bound by stroom-mcp-impl), naming the plan's next step: verify_index makes the build's dashboard over the data's real time window (seen: the steps skipped, and a dashboard over the last 24 hours showed none of the sample). Telling the user a data source's time range when a dashboard's window matches nothing was not done: the tool runs no search, and there is no cheap way. draft_index_mapping shows the plan's fields as a `needs_showing` table, and create_index_doc's form refers to it (seen: an index approved whose fields were never shown). A passed verification keeps the streams it searched (`indexed_streams`); `indexed` is done only while none of them has been deleted since or left out of the build's current Events (not "all among the newest Events listed": on a busy feed the streams verified fall out of that list), so after an Events reprocess the plan leads to a new indexing filter on the new Events; records without them still count; reprocess_streams' hint offers reindexing when the build has a verified index. An index template under review (`needs_review`, `dev_tools`) is shown by Stroom AI's chat itself, as a JSON code block with its notes, and replaced in the model's copy (seen: the agent called again before printing it, and the form asked the user to confirm a template never shown). | Builds and onboarding |
| 2026-11-10 | From an external test. Stand-ins: the destination decides whether a misfit is asked (see "Stand-ins for missing values"); browser versions, post codes and an id among numbers are no longer asked. Dashed pairs: a quote opens a quoted value only where it closes inside its own pair (its closing quote followed by a spaced dash or the end); otherwise the value runs to the next spaced dash, and a quoted reading that comes out empty or runs past another key falls back to that. XML held in text: the profile types it `embedded xml` (or `embedded xml after prefix`) with a note to keep it one field and read it in the translation; the draft looks for it again once a syslog line is read into its parts (a message holding XML), and reads XML after words of its own through an extract (`<field>.xml`) and xml_fields; create_pipeline refuses a second parser, as a pipeline has one, reading the raw stream. Key=value lists (repro tests first): a whitespace-delimited value ending in `,` or `;` runs past the space while what follows isn't a key (`rcpt=a@x; b@x`, which went into words); a pairs value that is a list is the `listed` style (`a@x,b@x`, which was read as its first); a text the splitter already read its pairs from (a syslog message) isn't read for them again (every key had been drafted twice); a key a line gives more than once gets `repeat: true` on its Data entry. | Translation |
| 2026-11-10 | A failure part way through a turn (a model timeout, or any error answering) fails the run, with its reason, so it can be resumed with the turn's tool steps kept; the error offers Continue first and Retry from scratch second (confirmed when the turn took tool steps). Before, the run ended DONE and Retry was the only way on, losing the turn's work. | Runs |
| 2026-11-10 | ask_user refuses an option label over 120 characters (the model is asked for under 80, with detail in the option's description) or a description over 500, rather than cutting them: a cut label read wrongly and no longer matched `recommended`. The chat wraps long options. | Tools |
| 2026-11-10 | A schema_version naming the variant (namespace) of the version already chosen for the build is given that version, not asked again; the agent is told to give the version or document UUID from then on, and the build record keeps the variant. | Event-logging versions |
| 2026-11-10 | A field named `subject` is the event's user (EventSource/User/Id) only when its values read as identifiers, four in five one token each (`FieldHomes.USER_BY_VALUE`, `readsAsIdentifiers`): in an access log it is who acted, but a mail's or a certificate's subject is text (seen in testing: a mail log's subject line drafted as the user). It is no longer in the user home's name pattern, so a Data entry so named isn't said to have a home. | Translation |
| 2026-11-10 | The draft's kinds field: a naming field whose values repeat is taken before one with a different value in every record (seen in testing: a mail log's msgid, each message's own id, drafted as EventDetail/TypeId over its action). Only a preference: a short excerpt may show each kind once (an event id each once), so such a field is still taken when no other names kinds. | Translation |
| 2026-11-10 | An Events reprocess in a build with a verified index tells the user, in its approval, and the agent, in its hint, that searches of the index won't show the replaced streams' events until the new Events are indexed: a search looks up each hit's stream, and the reprocess deletes the Events it replaces (seen in testing: the agent didn't know why the index's events had gone from search). The indexing guide says so too. | Builds and onboarding |
| 2026-11-09 | Encapsulated syslog (asked for by the user, after a test run whose records were syslog read into JSON keys by a shipper): syslog within syslog, a collector's words before syslog, a syslog line (or the end of an RFC 5424 header after the host) in a JSON field, and JSON encoded twice. Each is told by its format alone; no product's fields are special-cased (the user's rule). Inferred as format-level inference for published formats (RFC 3164, RFC 5424), as CEF and LEEF are. The relay's names take the prefix (`relay_time`, `relay_host`), so the source's keep the names homes and time ranking know. Pairs in a syslog message are still read again by the draft's pairs extracts (needed where a pair is named as a header field, `time`), except in a relay's whole-line text. Relayed and direct lines in one stream (asked for by the user) are one regex with an optional relay header, not a part each: found end to end, two parts made a login relayed and a login sent directly two rules sharing a TypeId, which the mapping's check refused, and would have put each kind to the user twice. Not inferred: a collector's words in mixed lines, a relay of a relay. | Builds and onboarding |
| 2026-11-09 | classify_kinds keeps a form's answer however long the user takes (seen in testing: an answer given five minutes after the table was shown was dropped, the table shown again and the user asked twice). In the chat a form stops the run and the same call is made again with the answer; the shown set's mark is stamped with the call that asks its form (`<when>@<call id>`), and that call's re-run takes it as fresh. Another, later call still shows a table older than 90 seconds again before its form. | Sessions |
| 2026-11-09 | From an external test (six notes, the user's decisions). A number of eight or fourteen digits is a date only where it is one (year 1990-2099, a real month, day and time of day), and digits alone among numbers are a number, so a file size isn't put to the user as a stand-in for none. A stand-in in the only fields a required element is written from (`RequiredSources`) isn't offered "Leave out": for EventSource/Device the options are "Keep as written" (first) and "Leave out, Device from the sender's address", which adds `meta_fallback` (`RemoteHost`, `RemoteAddress`; a new entry key, the stream's meta attributes tried in order for a record whose input gives none) to the Device entries; another required element's stand-in is kept as written and the reply says why. The draft lists in `ignored_fields` the time fields that only repeat the event's time in every record (the same instant or a whole zone offset away; a date and a time of day joined), not one named as a start or a creation; the `unmapped` step says Error streams already written keep their lines until reprocessed. classify_kinds: an amended or declined set is kept as `amended` until it comes back as the user's (`from_user`), meanwhile not listed (status `awaiting_amendments`, so no plan step) nor taken as fresh proposals; those of it not sent back are recorded `rejected`, and the next `confirm` takes any left as rejected; a form closed unanswered is not a refusal (`Consent.answer` says so, and declining is `Consent.Declined`); listing keeps proposals still to confirm; confirmed events in the notes are merged by what tells their records (field and value, or pattern and kind), not their name. draft_index_mapping: `extra_fields` go in before the tool's own fields (a path one reads alone gets no field of the tool's; one named as a planned field replaces it, said in `draft_notes`), a union of paths in an extra field takes none of them (a field of every user beside one of each is wanted), a union source is several values each written once (`distinct-values`), the tool's own field that clashes as a value and an object is renamed (`name.value`, or joined at the clash, `user_id`) and the draft kept, a clash between fields given or the convention's is refused naming where each came from, a field of objects is an object in the clash check, and a tool field whose path ends like one a planned field reads is put to the user (merge, keep, or both), never merged. get_field_conventions records the backend and naming chosen in its forms with the build (`indexing_choices` in the build record), and gives them back as settled rather than asking again; write_documentation asks for field descriptions 25 at a time. | Builds and onboarding |
| 2026-11-09 | A survey is complete only once every stream it read in part is settled (read to its end, or the user chose to stop): the streams read in part are kept in the survey doc, and lines of mixed formats are read further in like any one-record-a-line format, so their depth is put to the user. A mapping refused as not a mapping is not kept as the base for `changes`; a value map none of whose keys the sample holds is warned of. The XSLT build's sample check also checks the records the survey found past where the sample is read to (records a line each). | Builds and onboarding |
| 2026-11-03 | The server instructions hold only what the agent needs throughout a build and no tool enforces: rules the tools enforce (processor filters, reprocessing, accept_errors, placeholders, Elasticsearch only through the pipeline) are left to their forms and replies, and stage detail (parsing, Data Splitters, mappings, discovery) moved to the guides, which the plan's steps name. 20,675 characters (past the chat's 20,000, so the last rules were cut silently) down to 12,934, held under the limit by a test rather than a higher cap. | Bundled knowledge |
| 2026-11-03 | No sub-agents for building: the server instructions are already about building only, and onboarding is a conversation with forms and questions mid-task (decided by the user). | Bundled knowledge |
| 2026-11-03 | A table a tool writes (`table`, `search_events`, `stream_meta`, `processor_tasks`, `server_tasks`) is in the format its file's name gives (`.md` Markdown, `.tsv` TSV, otherwise CSV), as `table` and `fetch_events` read it back: CSV written to a `.md` file was read as one column, and `fetch_events` said it had no `StreamId` and `EventId` (chat 141). `table`'s `where` takes `in` and `not_in` (values as a list or separated by commas), after a refused `in` was rewritten as a regular expression too long to be allowed. | Chat-only workflows |
| 2026-11-03 | Whether to look into the events behind an attached table stays the model's judgement: no nudge to answer from the table first. Tried on chat 141 (events fetched unasked, most of a turn), it saved the calls (chat 142) but the model then said where a value came from without looking, wrongly (quoted secret names put down to the translation, though the source log has them). | Sessions, workspace, memory and context |
| 2026-11-03 | `table` reads loosely shaped arguments as meant (a list as JSON text, whitespace and one trailing comma ignored; a single object as a list of one; `orderBy` items as column names, `-` for descending unless a result column has that exact name) and otherwise refuses quoting what was given; argument-shape errors are refused before the query runs, so only failures of a readable query count towards the column-summary fallback (seen in chat 140). `current_results` uses a tab's only table when the name given matches nothing, with a note; with several tables it refuses, listing them. | Chat-only workflows |
| 2026-11-03 | A model with tools is given a small attached table (at most 200 rows and 20,000 characters) in full with its path, not only its profile, so a question about it needs no tool call first; larger tables are unchanged. An attached tab's note no longer points at `searches.json` for rows (it holds only the search requests, and no search is run at question time): it says to call `current_results`. The `table` tool's description names the tables `current_results` writes (`/tabs/results/`). | Sessions, workspace, memory and context |
| 2026-11-02 | The environment's error triage rules stay in config (`stroom.ai.errorTriage.rules`), not AGENTS: only administrators change them, and a rule marking errors benign could otherwise hide them from the build gates. Each rule is a structured value (`ErrorTriageRuleConfig`): a YAML list of mappings in `config.yml`, a JSON array in the Properties screen, with the bundled rules' fields including `cause` (asked for by the user). | Error triage |
| 2026-11-02 | The replies a run carries on from (cut off, or only saying what comes next) are counted in a row, starting again at each step that calls a tool; announcements with no "I" are recognised. `chatWithTools` split into a method per part of a step, over a per-run `Run`. | Agent loop |
| 2026-11-02 | The pipeline stage defaults are the standard template-pipelines content pack's only (indexing: `System/Template Pipelines`, `Indexing`; discovery: none); an environment's own templates (e.g. Elasticsearch) are configured. | Pipeline stages |
| 2026-11-02 | On Elasticsearch, IS_NOT_NULL on a string field is searched as MATCHES_REGEX `.+`, not EQUALS `*`: Stroom searches EQUALS `*` as `exists`, which an empty string meets, so it couldn't show a field is populated. | Indexing |
| 2026-11-02 | An event-logging version held in more than one XML schema document (seen: imported twice, with different UUIDs) is a question: the user picks the document (form, or `schema_version=` its UUID), kept with the build's version and with a translation's kept mapping (`schema_uuid`, so regenerating, rebuilding and documenting it read that document); the checks read it, `evaluate_pipeline` validates with the document its pipeline's schema group names, and the translation pipeline's schema filter is given its schema group, since Stroom otherwise validates with whichever it lists first. Copies of identical content need no group; differing ones Stroom can't tell apart by group are refused until the user removes or regroups one. | Event-logging versions |
| 2026-11-02 | A Data Splitter is checked against the `data-splitter:3` schema Stroom holds, as the DSParser checks it, in `save_text_converter` and `build_data_splitter`'s `stroom_check`; with none held none is saved (no Data Splitter can run). `save_text_converter` runs it through Stroom's parser on the build's sample streams before saving. | Builds |
| 2026-11-02 | Stepping checks an XSLT's records:2, reference-data:2 and kafka-records:1 output against the schema Stroom holds where no schema filter in the pipeline does, a failure blocking a clean step: the elements reading that output drop what doesn't fit silently, and Stroom's Indexing template has no schema filter (asked for by the user, after the Data Splitter schema gap). | Builds |
| 2026-11-03 | MCP `destructiveHint` comes from `StroomTool.isDestructive()`, true for any tool that writes: a tool with some read-only calls was advertised as not destructive, though its writes may overwrite (e.g. `build_translation_xslt` by uuid). `title` and `idempotentHint` stay unset: `title` is cosmetic, and whether a write repeats safely depends on the call. | MCP endpoint |
| 2026-11-03 | Where a fork is held and nothing settles which schema a translation writes, the user is asked the variant first (by namespace: `event-logging:3` or each fork's, with the versions each holds), then the version within it. A fork's versions are its own, and may match event-logging's numbers (seen: a reference environment's fork at 4.1.0, its namespace as its system id), so a bare version can't say which schema; given before the variant is settled, the variant is asked first. `schema_version` takes a namespace too; the variant chosen is kept for the session. The test fork now mirrors such an environment: event-logging 4.1.0 with `event-logging:3` replaced by its namespace (version and id kept), plus Charge; a self-versioned fork stays covered in unit tests. Template inference walks the translation-template candidates in rank order, passing over any whose XSLTs write no Events: the configured standard template (no XSLT) had outranked the environment's own, so nothing was inferred, hidden in the e2e test until now by the form's default answer picking the fork. | Event-logging versions |
| 2026-11-03 | From widening the forked schema's e2e coverage (a client without forms; every reader of processed forked Events; a CEF pipeline stepped; a fork held in two versions; live Elasticsearch): `build_translation_xslt` reports `schema_version_settled` even for a version the agent gave when the user chose the variant in a form the agent never saw; and `create_pipeline` doesn't check the build's raw sample against the parser of a pipeline fed the build's Events (an XSLT it sets reads an Events namespace: `event-logging:3` or a fork's), as a CEF pipeline in the same build as a JSON feed was refused, with only `accept_parser_mismatch` (meant for a user insisting on a template) to get past it. | Event-logging versions |
| 2026-11-03 | A repeated entry's guard is wrapped in `exists()`: seen in testing (a Netskope group list split with `tokenize()` and repeated under `EventSource/User`), the bare string sequence the Python server writes failed every record with two groups (no effective boolean value). The user chose to fix it in the port only and record the departure, rather than fix the Python server too or wait for it. | Translation |
| 2026-11-03 | A saved XSLT changed or regenerated by `uuid` with no `schema_version` is generated against the XML schema document kept with it (`schema_uuid`), the session's remembered choice only where none is kept. Seen in testing: a new session remembered no choice, so a change to a fork's translation fell back to event-logging's document of the version and moved it into `event-logging:3`. The guides now say a delimited text list is one value, split with an `xpath` using `tokenize()` and `repeat`. | Event-logging versions |
| 2026-11-04 | An entry without `repeat` writes its first value with text, in every kind of entry (plain, `default`, `data`, `data_parent`, maps and their keys, times), and a condition holds when any value passes. Seen: plain values joined several values with spaces while transformed ones took the first. A test of presence keeps the predicate form, as `normalize-space()` over a key given twice failed every such record. Held by `TestXsltGeneratorMultiValues`: each kind of entry and condition fed none, one and two values from a field given twice, an xpath selecting both, and an xpath splitting a delimited text, run with Saxon (a `stroom:format-date` stand-in added to the test harness) and validated. The user chose the first value over joining. | Translation |
| 2026-11-04 | An entry with an `xpath` of its own and no `repeat` logs a warning when it reads several values (`stroom:log` WARN, triaged as review with the fix: `repeat: true`). A field gives one value per name and lookups, joins and `any_of` read one, so they don't. The user chose the warning in the generated XSLT over a check of the sample in Java, which can't run xpaths or see a key given twice. | Translation |
| 2026-11-04 | `verify_index` starts the dashboard's time range at the sample's earliest event, found by a search sorted oldest first. Seen in testing: it read the dashboard's own table, newest first, and the window (2026-10-04) hid a third of a sample reaching back to 2026-08-08. | Indexing |
| 2026-11-04 | Records before formats, and streams of several formats. Seen in testing: a stream of syslog, key=value and plain log lines read as text line by line, its splitter splitting lines and passing the rest through, and the agent hand-wrote the XSLT over many turns; stack traces outnumbering their entries kept any format from its share. Lines that continue an entry are grouped with it first (one regex, `LineFormats.RECORD_LINE_START`, used by the profile, the dry run and the converter); a stream of two or more formats each with a tenth of the records (the user's threshold; one format reaching its own share stays that format) is `mixed lines`, read by an `alternatives` spec (a part for every format it holds, timestamped text a part per shape of its time), each record's `variant` written for the mapping's rules; the draft drafts each variant's records on their own (`VariantDrafts`: its own time and format) and joins them, rules `when` the variant equals theirs. Found with a long fixture of many formats and quoting (`mixed-lines-generator.py`): CEF's escaped `\=` was taken for a key, the dry run kept spaces Stroom trims from a regex's values, and the generator left EventDetail/Unknown out when all its Data were empty (the Event then invalid: the schema requires an action element, and Unknown's content is all optional), so Unknown is no longer guarded; all fixed, the last departing from the Python server. The exception a trace starts with and its message are fields, not a kind of event; how much of each trace the Events keep is the user's choice, all of it by default. Departs from the Python server, which has neither. | Builds |
| 2026-11-04 | Incomplete timestamps, the user deciding where the rest comes from. Stroom's own completion of a dateless time is from the stream's create time and moves a later time back a month (`FormatDate`), so it is never relied on. A header line's date is carried by the splitter onto the lines after it (a part's `carry`: a Data Splitter var read as `$carryN$1[0]`), not by `stroom:put`, as stepping scopes put and get to one record and stepping is how a translation is checked; it is joined with each dateless time; `rollover` adds a day each time a time goes back past the previous one on the same date, its state one value read before and written after (Saxon's lazy evaluation can't reorder it); a new header's date starts again; in stepping (one record at a time) a time past midnight shows the day before, and processing rolls it over. With no header, the draft asks: the received or created date, or one in `RemoteFile`. Records with no time: received or created time, asked, labelled approximations; never the processing time. Times in other layouts are named before saving; `time_fallback` (only as the user agreed) writes a stream meta time for a record whose time won't parse, with a warning naming it, instead of an empty time. The Meta check now skips what `stroom:meta()` computes and says why a re-uploaded sample lacks its headers. Interleaved lines of one event are not supported (the user's decision): the profile warns. | Translation |
| 2026-11-04 | A time with no zone or offset is never assumed to be UTC (asked for by the user: sources write local time). The draft sets no `timezone` and asks which zone the source writes in, offering UTC, any zone a field names, and an offset guessed from the sample's latest time against its `ReceivedTime` (labelled a guess: a sample sent long after its events says nothing); `timezone=` answers it. `build_translation_xslt` warns of a zone-less time still without one. Departs from the Python server, which drafts UTC with a note. | Translation |
| 2026-11-04 | Lines tied into records by a key each holds (asked for by the user: auditd, whose events are several lines sharing a `msg=audit(...)` envelope), kept provider-agnostic (the user's requirement). The profile suggests a key=value field on nearly every line whose value holds over runs of consecutive lines of different kinds, and isn't a time (same-second lines aren't events); the line name is the name-like field that differs within a record, wherever it sits (an audispd `node=` prefix is kept). The spec's `record_key` groups consecutive lines by a backreference in the record regex, `line_name` nests each line's fields under its name (`SYSCALL/exe`), `skip_lines` passes over separators (ausearch's `----`, `time->`), `single_quotes` reads single-quoted values and pairs inside them (`msg='op=login res=success'`). The draft times a record by an epoch in its key, else a line's time field, and leaves the key's copies out. Works for any line kind: a regex spec keyed by a bracketed request id agrees with Stroom; only the suggestion is limited to key=value lines. Interleaved lines are not put back together (the user's decision: Stroom's translation reads records in chunks): the profile warns, from a count its detection needs anyway. Characters XML 1.0 doesn't allow are taken out by Stroom's parser before the Data Splitter (`CombinedParser`); the dry run and profile now do the same and name them, advising a FindReplaceFilter where they separate fields (auditd ENRICHED's `\x1d`). `ausearch -i` (interpreted) output is not key=value and not supported. Departs from the Python server, which has none of it. | Builds |
| 2026-11-04 | Keys on marker lines only (asked for by the user, in the general case: ModSecurity's serial audit log, `--id-A--` ... `--id-Z--`). `join_unkeyed` lets a line holding no key join the record before it, and with `line_name` each marker and the lines after it are a section read whole under the marker's name; the profile finds markers by shape (no white space, word tokens between punctuation at both ends), the key and name columns as for key=value lines. Tested with a generated ModSecurity log and a made-up `[[job-ID:STEP]]` style, both agreed by Stroom's parser, ModSecurity end to end. A formats shortlist (formats-shortlist-generator.py: Check Point, iptables, LEEF 1.0/2.0, Postfix, OpenLDAP, Cisco ISE, PostgreSQL, ModSecurity) was profiled against Stroom: the gaps it found are in TOOLS.md's open items. | Builds |
| 2026-11-05 | The plan's Events streams are those showing what the build's translation writes now: not made from a raw stream since deleted, and, where the build's translation pipelines made any, theirs made since the pipeline's XSLT was last saved; the rest are listed in `build_status` (`events_streams_left_out`) and not used. Seen in testing (chat 149): the documentation step named the Events of an earlier run, whose raw stream had been deleted. | Builds |
| 2026-11-06 | An index plan's field whose source no event read has, but which the translation that wrote the Events writes (read from its XSLT: the element, or the Data entry's Name), is `fields_rare` and kept, not `fields_not_in_sample`; that list's hint now has the user choose to leave the field out, have the translation write it, or keep it. A sample can say how often a path is populated, never that it isn't. Seen in testing (a web proxy): a byte count the Events held early in their stream was said to be one the index would never get, to leave out. The documentation's section is "Not seen in the sample", saying only part of each stream is read. | Indexing |
| 2026-11-06 | An e2e test of features planted where sampling passes them by (TestE2ePlantedFeatures, PlantedFeed: a mail gateway's 20,000-record stream with a field only near its head, a kind of record only near its end, a field mid-stream in 2 records, 168-recipient quoted lists, stand-ins, and a field only in a stream sent later): each is found, mapped and never called absent, or reported by processing by name. It found three more: the survey's windows were read in order until the record budget ran out, so the last (the stream's end) never was (now each an equal share); a head holding more records than the budget was read from its start (now RecordPicks); and an Error stream's first 1,000 markers were all INFO (kept-Unknown lines), hiding the warning further in (now warnings and errors are kept first). | Sampling |
| 2026-11-06 | Sampling reads a block at a stream's head and spreads the rest over what follows (RecordPicks: a quarter at the head), for the Events checks and summaries; the survey's head takes at most half a part's record budget when the part is bigger than its head, the windows spread to its end the rest. Seen in testing: head alone missed kinds of event further in (the change of 2026-11-05), spread alone missed a field only events early in the stream had, and the survey's head filled its whole budget so no window was read and a kind of record near the end was never seen. The survey's coverage says "only part of" a stream was read, not "only the start". | Sampling |
| 2026-11-07 | The draft holds no one source's event codes (asked for by the user: no source-specific handling in the tools): the table of seven Windows logon event ids drafted as Authenticate is gone. A Windows event id is drafted as any kind of event is, a rule each with EventDetail/Unknown; what it means comes from the agent, the user's documentation (source notes, which the draft already follows) and the user. | Translation |
| 2026-11-07 | A CEF line after rsyslog's RFC 3339 header (an ISO time, the host, any tag: its high-precision file format) is read with its time, host and tag as fields, not the whole header as one `prefix`. Seen in testing (chat 152, a relay's NetScaler App Firewall lines): the draft found no time in the CEF records, asked the user what time to give events that had one, and mapped EventTime/TimeCreated to when Stroom received the stream. | Translation |
| 2026-11-07 | A build's plan has an `unmapped` step after processing (asked for by the user): the fields its processing reported as read by no rule (the Error streams its translation pipelines wrote for the raw streams its current Events were made from) that its translation XSLT doesn't name now are `unmapped_fields` in build_status, and the step stays to do until each is mapped (then the streams holding it reprocessed) or left out (ignored_fields), as the user decides. Not a gate failure: a decision for the user, made once a field, and it ends, as a decided field isn't reported again. The raw streams are the build's current Events streams' parents, so a build working from an existing feed (its Events in a test feed) is covered as one with its own samples. | Builds |
| 2026-11-07 | A CEF or LEEF draft's kinds are its header's event name (`cef_name`, else `cef_signature_id`, `leef_event_id`: the field of the three with the most values, more than one), taken before a field whose name only looks like a kind's (seen in testing, chat 152: NetScaler's CEF split by `act`, blocked or not, rather than APPFW_SQL...). Format-level knowledge: the CEF and LEEF headers' own fields. A name the same in every record leaves the kind to another field. | Translation |
| 2026-11-07 | Which time is the event's (asked for by the user, work package B): timestamp fields are ranked by name (an event's; one that may be, `created_at`, `start`, `end`, `date`; one whose name says nothing; an object's, `expires`, `valid_*`, `last*`, `*modified*`, CEF's `file*Time`, never, kept as Data), the record's own before its container's (a syslog header's, by the spec's structure), the container's as the fallback record by record (`any_of` with one `[A][B]` format checked on both; an epoch number beside a pattern can't combine, so the container's for all, with a note). A kind lacking the common time gets its own; two times alike (same rank and side, 90% of the records, different values) are put to the agent as `time_candidates`, with each one's share, format, rank and median distance from the others (never from the clock: a source may send old events). A note lists every timestamp field. A combined format is zoneless where any section is, so the user is still asked the zone. Tested by the matrix T1-T16 (`TestDraftEventTime`, `TestE2eEventTime`). | Translation |
| 2026-11-07 | Numeric times by range, not a leading 1 (asked for by the user): epoch seconds to nanoseconds are times from 1990 to 2100 (until now only Sep 2001 to May 2033); a digit narrower (before Sep 2001) only in a field named as a time, as such widths are often counts and ids. Windows FILETIME (100 ns ticks since 1601, also Active Directory's lastLogon) is `windows_filetime`, known only in a field named as a time (no epoch unit in range overlaps it), written as `floor(value div 10000 - 11644473600000)` epoch ms. | Translation |
| 2026-11-07 | What onboarding a domain controller's Security log needs, in general terms (asked for by the user, work package E; no Windows knowledge in the tools, the log is only test data, `DomainControllerLog`): a kinds field may have up to 64 values, each with a rule (until now 12: 40 event ids were drafted as no kinds); kind names are matched with their parent's too (Winlogbeat's `event.code`); several user fields in one record are listed with their role by generic prefixes (subject, source, actor, by_... acting; target, member, object... acted on), the actor's drafted as EventSource/User and the agent asked to decide kind by kind; a correlation id shared by records (one change written as several) is noted, each record mapped alone; FILETIME's seven digits of a second are read. | Translation |
| 2026-11-07 | Source notes may hold the agent's own knowledge of a source (asked for by the user, work package E7), each such note `basis: agent_knowledge` with a `confidence` (high, medium, low; required), beside the user's documentation (the default, no basis kept). The notes doc shows each note's basis; the result's `to_review` lists the low-confidence ones for the user first; field documentation says a meaning is the agent's knowledge, never passing it off as the vendor's. Still never notes guessed from the sample's values. | Translation |
| 2026-11-07 | `survey_feed` shows up to two more of a shape's records where their text differs (`more_examples`, 300 characters each, for the first 20 shapes), so the agent classifies a kind from several of its records, not one (work package E9). | Translation |
| 2026-11-07 | A time the draft puts to the agent (`time_candidates`) can't be left unchosen (asked for by the user; seen in the agent eval: Haiku kept a session's start, the draft's first, without a word, in two of six runs): the drafted time entry carries `choose_from` (the fields), which a mapping may not carry, so `build_translation_xslt` refuses it, saying how to choose, until the agent sends the entry without it; the draft's own schema check reads it without. | Translation |
| 2026-11-07 | `classify_kinds` (work package E8, every decision the user's): before the draft, the agent classifies each kind of event the documentation doesn't cover and the user confirms them in one form. A new tool (not part of record_source_notes or the draft); the kinds found as the draft finds them; the form shows every proposal as a table (in the block checkbox's description, the message being limited to 2,000 characters), accepts high and medium together, asks each low one (up to 10) on its own, and takes free-text corrections; confirmed ones recorded `basis: user_confirmed`; rejected ones left for the agent to ask about (the draft keeps them Unknown); corrections sent back by the agent as `from_user`, recorded without another form; without forms, the table for the chat. A required plan step `classify` before the translation, done when nothing is pending, not recorded once a translation is written. | Builds |
| 2026-11-07 | Who acted and what was acted on, kind by kind (asked for by the user, the gaps left by `classify_kinds`): a catalogue event's `actor` is its rule's EventSource/User/Id (the rule's entry wins over the common one); its `affected` field goes in its action element's object, named by `affected_as` (User, File, Document, Group...), checked against the schema when recorded and written out to its leaf (`User` as `User/Id`, else Name, Path or Title), so a Delete or Create isn't drafted empty. What a rule's action element still needs is said at the draft (`schema_check.unfilled`, beside the problems naming it), not invented. | Translation |
| 2026-11-07 | From the agent eval of classify_kinds (Haiku 37/55, Sonnet 3/6 on the many-kinds cases): a catalogue rule now starts from the sample's own rule for its records (its fields kept, Data under another element moved to the catalogue's) and lays the catalogue over it, the catalogue's description only where the records carry no message of their own (seen: one fixed description written over each record's message, and severities, names and addresses lost); `actor` and `affected` are optional, must be fields of the records (classify_kinds refuses others, listing `record_fields` and `user_fields`), and an actor holding addresses is never the event's user (seen: a firewall's source address given for records naming no user); the draft notes what it couldn't use; an `affected_as` without a simple leaf is refused naming the leaves below it. | Translation |
| 2026-11-08 | No Markdown in a form (asked for by the user; seen in chat 153: classify_kinds' proposal table, in a checkbox's description, shown as raw pipes): the chat renders Markdown, a form's titles and descriptions are plain text. classify_kinds gives the table back for the agent to show in the chat, keeps the proposals in the notes, and asks with `confirm: true` in a short plain form. The shared confirmation forms keep their details in the message, which the chat renders as Markdown. | Sessions |
| 2026-11-08 | classify_kinds' proposals are shown one after another (asked for by the user: one wide table of long descriptions was hard to read): a numbered heading `[product] title` from two short proposal fields, the kind's sample record preformatted (a code block, so above the table: a cell can't hold one), then a two-column table, a row only where the proposal has a value. | Builds |
| 2026-11-08 | classify_kinds for many kinds (asked for by the user, for a source of a hundred event types): rounds of 18 kinds (a form's 20 fields); each round first shows the high-confidence proposals as one table (`# | Rule | Kind | Mapping`), accepted together or amended in a short form, then the others in detail grouped under Medium- and Low-confidence headings (no Kind or Confidence row), each confirmed on its own; rejected kinds stay out of later rounds; a kinds field may have up to 200 values (was 64). | Builds |
| 2026-11-08 | One source notes doc a build (seen in chat 156: a notes doc named for the build and a second named for the source, classify_kinds writing its proposals to one and reading the other, so `confirm` found nothing and no form came): the notes doc named for the source, else the one the build has, else a new one. `confirm: true` sent with proposals is not taken (the user hasn't seen the table yet); a correction from the user between the rounds keeps the others to confirm; `from_user` is only for what the user said. | Builds |
| 2026-11-08 | Catch-all kinds at most medium (asked for by the user; seen: catch-alls rated high, so never shown on their own): a kind told apart by its format alone is marked `catch_all`, and a high proposal for it is rated medium. A format's `other` rule is listed with only the records its format's own rules leave, and not at all when they leave none (as a single format's fallback rule never was). A catch-all prompts the agent to refine the splitter when its records name their event, so the user confirms each kind. | Builds |
| 2026-11-08 | classify_kinds puts its proposals to the user a set at a time (asked for by the user: a yes/no box beside a free-text box let them both accept and amend; then one question a kind was too many): up to ten of one confidence, high first, then medium, then low, each set numbered from 1 under a heading naming its range (`## Medium-confidence classifications (1-10 of 21)`), and one question a set (`Consent.answer`: a string field with `examples`, which the chat shows as a button with a box for the user's own words, a server's form asked as questions when every field suggests its answers): `Accept all N`, or amendments in words (nothing recorded; the agent sends the set again as `from_user`). The agent shows only the table it is given. The high-confidence table's Mapping shows the outcome (seen: failed and successful logons both `Authenticate: Logon`). | Sessions |
| 2026-11-08 | From chat 160 (asked for by the user): a medium- or low-confidence proposal shows its record as the sample has it, whole (the sample's line holding most of the record's values; else its fields, but its format and time), not its fields cut short, and what it says under subheadings, not a table. A catch-all kind proposed as Unknown is refused (seen: two catch-all formats proposed as Unknown, the logons and sudo commands in them never put to the user): refine the splitter, or classify it as the one kind it is. An amended set leaves the proposals at once (found in review: a kind the user rejected, left out by the agent, was put to them again in the next set). | Builds |
| 2026-11-08 | From chat 161: the agent retyped classify_kinds' tables, shortened and restyled (a set over the chat's 4,000-character result limit fetched back from the workspace; a short one retyped anyway), and once never showed a set the user then accepted. A result whose content is for the user as it is now has status `needs_showing` (given to the agent in full, as a review is, up to 64,000 characters); Stroom AI's chat shows its `table` itself, as Markdown after the call, and the hint tells the agent not to repeat it; another MCP client's agent is told to show it as it is. A kind told by its format alone is a catch-all only when it is a format's leftovers, or its records say what happened in free text (a field of varied text of four or more words, not a time); a variant the splitter reads into one event's fields (sshd_failed_password) is a kind. A refusal names the proposals with unknown actor or affected fields once, and lists the fields once. Code blocks in the chat have a Wrap button beside Copy (asked for by the user). | Builds |
| 2026-11-08 | From chat 162: a splitter reading only timestamp, host and message told no kinds apart, so classify_kinds said "nothing to classify", the plan marked the step done, and the agent wrote some 25 rules by hand, none put to the user. Records not told apart whose text says what happened (a field of varied free text) are now put back to the agent to refine the splitter, nothing recorded (the step stays to do); with `one_kind: true` the user confirms in a form that they are one kind of event, or says what kinds they hold. | Builds |
| 2026-11-08 | A medium- or low-confidence proposal's classification is a two-column table again, Element and Value, a row only where it has a value (asked for by the user, in place of the subheadings); the action element's row is named Schema action, not to repeat "element". | Builds |
| 2026-11-08 | set_shape_handling shows the kinds as a table before its form (asked for by the user; seen: the kinds run together in the form's message, cut short): its first call gives back `# | Kind of event | Records | Share` as `needs_showing` (shown by Stroom AI's chat itself), and `confirm: true` asks in a short form that refers to it. | Builds |
| 2026-11-08 | From a finished build (asked for by the user): the check of fields no rule reads (`mcp_unread_fields`) is called once before the rules' `xsl:choose`, guarded so records a drop rule takes aren't checked, not in every rule's branch (unsightly, and a branch added by hand would miss it); a record no rule matches is checked too (its fields are read by no rule). A kept-Unknown rule's records are logged by a named template (`mcp_kept_unknown`) once a stream for each kind, the rule and the values the rules test, not a line a record that filled the Error stream; the line logged is the first record's, as before, never records run together, so no line is longer than a record's. review_coverage counts such a kind's streams, not its records, and tells the user its kinds apart from the unmatched ones. The XSLT reader skips both generator calls. | Translation |
| 2026-11-08 | survey_feed reads deeper only as the user says (asked for by the user, from the chat 163 review: a 25,000-record stream surveyed to its 10,000th record, its two rarest kinds near its end never seen nor classified). Each part of a stream has its own budget of records, not one shared by the parts (different data can go to different parts), read breadth first; a part of a stream to be read whole is read in order from its start, its windows a first look further in; one left in part is put to the user in a short form (stop here, read N more, to the end while affordable, or their own words), read on from where it stopped skipping what its windows read, and its depth and the user's choice kept in the survey doc, so a stopped part isn't asked about again and one a call's time cut short is read on by the next call. Covered once every such part is read whole or the user chose to stop it. | Builds |
| 2026-11-08 | An existing feed's build isn't processed until its survey is covered (asked for by the user: seen in chat 163, a feed processed and called complete while its survey said NOT COVERED): create_processor_filter refuses while the plan's coverage step is to do (BuildPlan.uncovered), saying to survey on, the user asked whether to read deeper or choosing to stop. Found on the way: the survey's windows read as many bytes as their characters could take, past the next windows' starts, so the part's tail (the last window) was never read; a window now stops at the next one's start, and the tail window's last records are the ones read. | Builds |
| 2026-11-08 | A catch-all rule logs the kinds it takes (asked for by the user: seen in chat 163, two kinds of event no one had seen went through a catch-all rule into Alerts, and nothing said so). A rule is a catch-all when it takes what earlier rules leave: the rule with no conditions after rules with them, or one whose conditions are fewer than an earlier rule's and all of them that rule's. Its records are logged as a kept-Unknown rule's are, once a stream for each kind (`Caught by rule 'r': record N (...)`), by the one named template both now share (`mcp_log_kind`; the reader also skips the earlier name, `mcp_kept_unknown`). review_coverage reports caught kinds apart, for the agent to check against the kinds classified and put a new one to the user. | Translation |
| 2026-11-08 | classify_kinds, from the chat 163 review: without `splitter` it reads the records with the build's saved Data Splitter (seen: called without one six times, two giant catch-alls each, then again with the spec); a kind the user says to leave untranslated is sent as theirs with `drop: true`, kept as settled (`dropped` in the notes) and left out of later rounds (seen: the USB lines put to the user four times); a proposal's Action and outcome are checked against its action element (record_source_notes too), so the user never confirms what the schema won't take (seen: Alert with an outcome and an Action, confirmed, then failing the draft); and a catch-all kind's table says what it covers, every record of its format no other kind takes, with their count (seen: 200 records confirmed from one line as one kind). | Builds |
| 2026-11-08 | classify_kinds reads records as the draft does (seen in testing: kinds told apart inside a JSON record's message field listed with no records or sample, and no user field to name): the keys of JSON text (`json_fields`), the elements of XML text (`xml_fields`, not their `//` aliases) and the values the draft's extractions take from text are record fields, so a kind inside an inner message has its records, sample and actor. Covered for JSON lines, nested JSON, a JSON array, a wrapped JSON object, XML fragments and documents, and key/value, JSON and XML inner messages (unit), and four of them through Stroom to the draft (e2e). | Builds |
| 2026-11-08 | draft_translation_mapping, from the chat 163 review: a kind the user confirmed by field=value goes only into the rules of the variants whose records hold the value (one no variant holds, to the first whose records have the field), ending cross-product rules such as `linux_icastart`; bodies of `Key value` parts separated by ` - ` (NetScaler-style; a format-level rule, approved by the user) are read as pairs, keys with brackets (`Group(s)`) escaped; System Name and Environment, given with a build, are kept in its record as the user's answers, used when left out, and another refused unless `user_changed` (seen: Test answered, Prod sent). | Translation |
| 2026-11-08 | A confirmed classification can't be lost quietly (the user's decision: ask in a form; seen in the chat 163 review, confirmed logoffs went to Unknown and a confirmed Action Other became Logon): build_translation_xslt checks each `user_confirmed` kind's sample records against the rule they now go to (none, dropped, another action element or Action), warns on every build, and on saving shows a table and asks to keep the change (kept with the XSLT, asked once) or follow the confirmation (nothing saved). The Unknown review lists the confirmed kinds among a rule's records, so a rule isn't agreed to by its reason alone. After a failed build the result says what the next `changes=` start from. | Translation |
| 2026-11-08 | review_coverage, from the chat 163 review: examples read with the pipeline's own Data Splitter (an inferred spec split them otherwise); kinds kept as Unknown, as the user agreed, need no rule (it had told the agent to add rules for them); Error streams holding as many log lines of a severity as Stroom writes (1,000, `RecordErrorReceiver`) are named in `counts_capped`, their counts short (seen: 1,000 lines for 2,003 records). check_events flags identifiers with punctuation at an end (`frank.`) and values that run on into the next field (`"IdleTimeout" - Group(s) "Staff"`); save_text_converter given JSON says so; the processor filter's form is plain words (it had told the user to "have the agent create_feed test_feed=true"). The server instructions say to reuse recorded answers, to change the draft rather than write a mapping by hand, and never to claim more coverage than the survey's. Error triage knows the catch-all's own "Caught by rule" lines (benign, theirs to check against the kinds classified; they had been triaged as an inherited element's info). | Translation |
| 2026-11-09 | From chat 165 (only three kinds put to the user): classify_kinds read the build's saved Data Splitter, whose formats' field was the agent's own (`srcfmt`), and the draft took all ~4,000 records as one format, its kinds the three CEF names, the rest one catch-all no one was asked about; "every kind is classified" followed. A saved converter's formats are now read from its XML (the field written with a value of its own in each part, `SplitterSpec.converterVariants`), and the draft drafts each format on its own as from a spec; classify_kinds takes the formats' field from the draft's rules; records in no kind listed are counted and said (`unlisted_records`, in the hint), never taken as covered. | Builds |
| 2026-11-09 | Events said in free text are told apart by patterns (asked for by the user after chat 166, where the agent made a Data Splitter part for each wording of sshd's, logind's and the kernel's messages, some 15 parts, because classify_kinds' hint said to refine the splitter until a field named the event; an inferred event-phrase field was built first and dropped as too fragile: it merged 'Login failed' with 'Login succeeded'). A splitter part is a line format. classify_kinds takes a proposal with `matches` (an XPath regex its field matches), `within` (the listed kind it splits; `*` when none is told apart) and `names` (its capture groups' fields), checked against that kind's records (compiles in XPath's dialect, matches some, overlaps no other, names its own), what the patterns leave said; confirmed, they are catalogue events with `matches`, and the kind is listed again with what they leave, settled when none. The draft makes each a rule testing the field with `matches`, before the value kinds' rules, its groups an extract entry; variants route it by their records; the confirmed-kinds check and the catalogue check know patterns. | Builds |
| 2026-11-09 | From chat 169: a later set of a confidence goes on numbering from the one before (asked for by the user: '11-14 of 14' had been numbered 1 to 4), so the rows match the heading's range; amendments name those numbers. The table Stroom AI's chat shows the user (`needs_showing`) is replaced in the model's copy of the result by a note that it was shown (`ToolOutputs.forModel`), as the agent retyped it despite the hint (chats 168, 169); other MCP clients' agents, which show it themselves, get it whole. | Builds |
| 2026-11-06 | Fields no rule reads are reported by processing: a Data Splitter or JSON translation logs (WARN, once a stream, by name, with stroom:put/get; error triage reports it, benign, saying to map it and reprocess, or list it in ignored_fields) each non-blank field a record has that no rule reads, unless the mapping's new `ignored_fields` lists it. Sampling can't promise every field; processing sees all records, so a field the sample lacked, or one a source adds later, is found and mapped. The user decided against reading every record (streams of 100,000+ lines). WARN, classed benign by error triage (and not raised as "occurs for every record", which stepping makes it, keeping no value from record to record), so stepping stays clean: tried at INFO, a stream's kept-Unknown lines (INFO, one a record) used up the 1,000 lines of each severity Stroom writes to an Error stream, and a field first seen later went unreported. Turned off by the XSLT's own variable log_unmapped_fields (the mapping's key of that name; set false() in Stroom's editor, a save from the tools keeps it), asked for by the user. Written by a named template the rules that translate call, not for records left untranslated on purpose. | Translation |
| 2026-11-06 | From testing (an external build): EventSource/System/Name is no longer drafted from the source's name, and a save is refused while System/Name or Environment is still a TODO placeholder (the user's to give, or a standing instruction's); a stand-in or domain-split answer given before is applied on every save, including one refused for other problems (the user was asked again on each round of fixes); an index plan's ecs_check now tells the agent to ask the user about each name outside ECS (decided: warn and ask, not refuse). | Translation |
| 2026-11-06 | The regexes the tools write for reading records take a quoted value (key=value), a CEF header field, a CEF extension value and a LEEF header field as runs taken whole, joined by escapes (`[^"\\]*+(?:\\.[^"\\]*+)*+`, ToolText.escapedRun), not `(?:\\.|[^"\\])*`, which Java's regex recursed over once a character. Seen in testing (a Secure Email Gateway): a quoted list of 168 recipients, about 5,000 characters, overflowed the stack once the build's splitter was saved; the same regex is in the Data Splitter written, so Stroom's processing would have failed too. A stack overflow inside a tool call (ToolCallGuard) is now the call's error, saying where to look, not the chat run's failure. | Translation |
| 2026-11-06 | A Sankey diagram's selected link is outlined as a network's is (asked for by the user), in the ECharts adapter too: its edge drawn solid LINK_OUTLINE beyond the band's, and the band tinted a quarter with the selection colour (BAND_TINT), in both adapters: filled solid under the see-through band, a node's label over it couldn't be read (seen in testing). Checked in headless Chromium. | Visualisations |
| 2026-11-06 | A network's legend item hovered fades every node and link but its group's or cluster's (a link both of whose ends are in it), as ECharts' focus does; leaving the legend shows them all again. Seen in testing: ECharts' own legend hover highlighted the node whose index was the category's, with its neighbours, whichever item was hovered, so it is turned off (legendHoverLink) and the ECharts adapter fades the items itself (by opacity, as ECharts gives them no blur state to put them in). Checked in headless Chromium. | Visualisations |
| 2026-11-05 | A selected network link's outline (the solid line drawn either side of it) is a quarter as thick a side as a selected node's border, 0.75px a side against 3px, so together half as thick as it, in both adapters; the selected link stays see-through, as others are (asked for by the user). | Visualisations |
| 2026-11-05 | A chart's legend filters the dashboard as a click does (asked for by the user), in both adapters (ECharts and D3) and every chart with a legend: while it shows only some items and nothing is clicked, the chart's selection is one per item shown (a series by series, a pie's slice by name, a network's group by sourceGroup and targetGroup, a cluster by its nodes, up to 200; a combined Other by none), so add_selection_filter terms on those keys narrow the query or linked tables. A narrowed legend stays so across a refresh (it may filter the chart's own query, which would otherwise undo it); Show All, or other settings, widen it and clear the filter. The D3 adapter's legend gained Legend Click show only too, and its network graph Max Categories and the Node Size and Link Width scales, so the two adapters draw alike. Checked in headless Chromium for both. | Visualisations |
| 2026-11-05 | From chat 149 (the NetScaler sample on the new code): the build's own Data Splitter is found from the XSLT's folder when a call names only its uuid (the sample was read with a guessed spec again); and a rule or extract entry removed that the mapping from before had (the saved XSLT's, else the draft) but the last sent one lacks is said in `changes_applied` as removed by an earlier call, not refused, as changes build on the mapping last sent, even by a refused call (four calls were refused for removals an earlier call had made); a name the mapping never had is still refused, so a wrong name isn't passed over. A Data entry removed without its data_name is still refused, now naming the entries its path has. | Translation |
| 2026-11-05 | Charts' legends and network graph sizes, asked for by the user: Legend Click (default show only: a click in a fully shown legend shows only that item, later clicks add items, hiding the last shows all again; or hide, as before) for every chart with a legend; a network's Max Categories (default 12) caps the groups or clusters given their own colour, the rest combined grey as Other groups / Other clusters; Node Size Scale and Link Width Scale (sqrt as before, log, linear). | Visualisations |
| 2026-11-05 | The ECharts adapter draws and resizes nothing while its element has no size, catching up on the next resize (or a check every 100ms for up to 10s). Seen in testing: a network graph moved between a widget's full screen and normal size failed inside ECharts ("Cannot read properties of null (reading '0')"): at 0 by 0 its view's transform can't be inverted. The chart follows its element's own size (a ResizeObserver): Stroom calls resize before a widget's new size is laid out, so the chart stayed a size behind, drawn in a corner of full screen and at full screen's size back in the widget (reproduced in headless Chromium). A redraw (Stroom sends the data again as the widget changes mode) is drawn at the element's size now, ECharts told of it, and a network's nodes are moved with the chart's middle as a resize moves them; before, they were placed where they were at the old size, out of view after leaving full screen. Every generated chart is served the bundled adapter, so none needs generating again. | Visualisations |
| 2026-11-05 | Chat message times ("just now", "5 minutes ago") are brought up to date on every status poll (15 s while the page shows, 60 s hidden): they were worked out once, as each message was drawn. | Chat |
| 2026-11-05 | Extraction pipelines the tools make are tagged `extraction`, as the dashboard, view and index pipeline pickers list only those. Seen in testing: a column's new extraction pipeline didn't show in the table's settings. | Dashboards |
| 2026-11-05 | `changes.extract` merges entry by entry, by the fields each extracts (`names`), with `remove: true` to drop one; it replaced the whole list before. Seen in testing: an agent's few new entries wiped the rest twice (26 cut to 2), and every record fell to the rule for the rest. | Translation |
| 2026-11-05 | Checks say what they didn't cover: `check_events` and `summarise_streams` read events spread over a stream that holds more than they read, not its start, and the sample check names the rules none of its records reached. Seen in testing: 500 and 2,000 of 6,000 events, mostly one kind, taken to cover the rest. | Builds |
| 2026-11-05 | Without a `splitter`, `build_translation_xslt` reads the sample with the build's own Data Splitter (when it has one), through Stroom's own parser (`SplitterSpec.ofConverter`), as processing reads it; it guessed a spec from the sample's first format before. Covers converters made from a spec and by hand alike. Seen in testing: a two-format stream read as one, so the Unknown gate had no records to show and the agent concluded specs read one pattern only. | Translation |
| 2026-11-05 | Time formats are checked with a parser built as `stroom:format-date` builds its own (lenient, case-insensitive), not a regex copy of it: optional sections (`[.SSSSSS]`), alternatives (`[A][B]`) and quoted literals read as Stroom reads them. Where values fit one pattern with an optional part, the check suggests it. No more formats are recognised automatically: past common shapes the model writes the pattern, and the check now judges it as Stroom does. Seen in testing: the agent's correct `[.SSSSSS]` was refused, and it stripped the fraction with an xpath. | Translation |
| 2026-11-05 | A build's survey drops streams gone since it read them (deleted, or no longer there): not counted as read, their examples no longer locations, and shapes seen only in them surveyed again. Seen in testing: a feed's streams deleted mid-build and uploaded again; known shapes kept locations only in deleted streams and couldn't be stepped. | Builds |
| 2026-11-05 | Every part of a stream is read: sample reads (each part its own text, the stream's characters shared between them) and `survey_feed` (every part, up to 20, for `stream_ids` and a feed's last streams). Seen in testing: a feed's five latest streams uploaded again as one stream of five parts; the checks read the first part only, and the survey three. | Builds |
| 2026-11-05 | Streams created before their feed are no longer refused or left out: a feed deleted and made again owns them, as Stroom files streams by feed name and shows them in its Data tab (we had recorded that it didn't). Sampling, stepping, `create_processor_filter` and `reprocess_streams` take them, the build's stream lists include them, and a feed-wide filter's start is no longer raised to the feed's creation. `create_feed` still notes them, in case the user meant to start afresh. Seen in testing: an accidental delete and re-create left the feed unusable for onboarding. | Builds |
| 2026-11-05 | Something the user attaches while a run works reaches the model at its next step, not only with the next question: a document as the reference note a question's attachment gets (name, uuid, path, the tools to read it), anything else named, as it is given in full with the next question. Seen in testing (chat 146): a vendor doc attached just after "onboard this feed" never reached the run, so the model said nothing was attached and found the doc nine calls later by searching Stroom. | Chat |
| 2026-11-04 | write_documentation keeps, for the session, the field descriptions and markdown of calls that wrote nothing (`PendingDocumentation`), so each round asks only for fields still undescribed and a call may give only descriptions; given keys are normalised (a Data value's `/@Value` added, double quotes) and those matching no field returned (`unmatched`); the needs_descriptions round says `written: false`, leads with a short hint starting NOT WRITTEN, and cuts each schema's words. Seen in testing (chat 144): nine calls over ten minutes, the markdown sent whole each time, batches of descriptions lost, keys without `/@Value` dropped unsaid, and a 28,000-character reply moved to a file. | Builds |
| 2026-11-04 | A doc write_documentation asked descriptions for and didn't write holds the next stage: get_field_conventions and promote_build refuse with the pipeline's name, and build_status says `documentation_pending`. Seen in testing (chat 144): its reply moved to a file, the agent told the user "Documentation is done" and was asking for the indexing backend with nothing written. | Builds |
| 2026-11-04 | For a stream of several formats (variants), with no single system_name given, each rule gets its own EventSource/System/Name (a placeholder naming its variant) and the draft says to ask the user whether it's one system or one per product; system_name may be a JSON object of each variant's. Seen in testing (chat 144): five products, the user asked for each product's name "from the log documentation", and one name was given to every event. | Translation |
| 2026-11-04 | A stage the user says the build is not to do now is recorded (`build_status skip_stage=indexing` or `cef_output`, kept in the node's memory by build; in the build record since 2026-12-01) and its steps skipped, so next goes on past it; the index step's next says so. Seen in testing (chat 144): told "no indexing at this stage", next still said to go straight on to indexing. | Builds |
| 2026-11-04 | record_source_notes records what is valid and returns the events whose action element the schema lacks (`event_problems`) to send again corrected, instead of refusing everything; events a record can't tell apart still refuse the catalogue. Seen in testing (chat 144): 10,500 characters refused for three events, then sent whole again. | Builds |
| 2026-11-04 | A time's zone may be read record by record from a field or a stream meta attribute (asked for by the user), `timezone` given as `{field|meta, map, default}`. Its values come in many forms and Stroom reads a zone with `ZoneId.of` (`DateFormatterCache.getZoneId`), warning and reading UTC for one it can't, a wrong time unseen: so the sample's zones are checked with Stroom's own reader before saving and those it can't read named; offsets whose meaning is plain (`+5:30`, `+10.5`) are written as it reads them by the generated `mcp:zone`; abbreviations are mapped only as the user says (`IST`, `CST` name several zones); `default` (the user's) covers a record with none. A zone unreadable in processing can't be told in XSLT, so it stays Stroom's warning. | Translation |
| 2026-11-04 | The shortlist's gaps fixed as general rules (2eb4884116 text around pairs, 5c0444370e ", "/"; " delimiters and keys holding spaces, 345287b89b key:"value" pairs and syslog structured data, e34340ac98 LEEF), every format then read by Stroom without errors. The fifth, tying text lines by a key (a PostgreSQL session id, an ISE message id), is not inferred (the user's decision): guessing which token of free text ties lines would be guesswork, so the data-splitter guide shows the agent giving `record_key` and `line_name` itself, a tested example. Inference covers common shapes; past them the model writes the spec (or the converter, `save_text_converter`), checked against the sample and Stroom's parser. The user asked that new edge cases go that way rather than into more inference. | Builds |
| 2026-11-04 | A translation XSLT written by hand gets its Field mapping generated from the Events it writes, by event type (`WrittenEventDocs`), replacing any the agent wrote; so does one edited by hand, by the mapping's rules, or by event type where most of its events are no longer the mapping's. Seen in testing: the agent's own section for a hand-written XSLT had the common fields and no event type's own. The user chose always generated; the instructions for writing one by hand went. | Builds |
| 2026-11-04 | `write_documentation` refuses a link to a document (`?action=open-doc&docType=&docUuid=`) that names no document of that type the user can open. Seen in testing: a feed's UUID typed by hand with a digit doubled, its link broken in documentation bound for production. | Builds |
| 2026-10-31 | A CEF pipeline writing its lines as text (to a file or stream) is stage `forwarding`, backend `file`, told by its XSLTs and those they import (a CEF plan kept, or a CEF header literal, `CEF:0` or `CEF:1` and a bar), not by its writer; `write_documentation` and `evaluate_pipeline` treat it as they treat one to Kafka. | CEF output |
| 2026-10-31 | Evaluating a pipeline has a tool of its own, `evaluate_pipeline`, the same sections every time for the pipeline's stage (events, indexing, CEF, reference, other) and the report's outline; it gathers facts, runs no follow-on checks, and saves nothing. `write_documentation` generates a Reference maps section for reference data pipelines from the same facts. | Further use cases |
| 2026-10-31 | Promotion asks before writing a working copy over a production document changed since it was copied: who changed it and when, and how production differs from the copy; the user overwrites production (the change then only in the backup) or keeps it (the copy stays in the build). The user chose asking, with the difference explained, over refusing. | Builds |
| 2026-10-31 | `reprocess_streams` needs a clean step of the pipeline's current code, as `create_processor_filter` does (asked for by the user). | Processing |
| 2026-10-31 | Fixes from reviewing the tools against the docs: `xslt_lookups` works over `/mcp` (XSLTs as saved), and `preview_extraction` and `propose_extraction_pipeline` are chat only; `run_stroomql` and `search_events` read a Lucene index's analyzers (`LuceneTextFields`), so CONTAINS on a keyword field and a range on a text field are refused; `document_documentation` leaves out the build tools' hidden blocks; `start_build` remembers its build; `list_visualisations` and `propose_visualisation` declare the permissions they check; tool text says "the agent created", not "this server"; `draft_index_mapping` no longer promises an indexing XSLT; `create_processor_filter` states its feed filters' 2 tasks; `save_xslt`, `save_text_converter` and `save_dictionary` no longer require `build` and `name`; `build_reference_xslt` takes the highest reference-data schema version; the workspace folder setting no longer mentions the retired MCP server. | Architecture, Processing, Builds |
| 2026-10-31 | `propose_instructions`: a typed-section line naming nothing the tools know is pointed out, not refused (a `- note:` bullet is legitimate); a new doc is created with the parts kept and saved on apply, then opened; the nudge at promotion is in the chat only. | Standing instructions |
| 2026-10-31 | AGENTS suggestions descoped from `/mcp`: evidence is the user's own Stroom AI chats only, read from their stored messages; no new table. Window and threshold configurable (`evidenceWindow` 90 days, `minChats` 2). Not refused in a tainted chat: the evidence tool counts as reading untrusted content, and nothing changes until the user applies the review. | Standing instructions |
| 2026-10-31 | AGENTS suggestions: own sessions only; a choice repeated in two or more sessions in 90 days and never contradicted; reviewed like `propose_documentation_change` (needs Edit); create on apply where there is no AGENTS doc (needs Create); one user's preference to memory, an environment convention to AGENTS; on request plus one nudge at promotion. (Evidence and taint superseded the same day, above.) | Standing instructions |
| 2026-10-31 | This design doc lives in the repo and is self-contained, replacing the port-era note, so the original MCP server repo can be retired. User and admin how-to stays in stroom-docs. | Summary |
| 2026-10-31 | Shared imports: pre-fill `shared` entries at drafting from sibling pipelines (two or more, one element, no parameters); warn at saving; warn when a required import is imported but none of its templates is called. | Standing instructions |
| 2026-10-31 | An edit no mapping can hold (`xsl:iterate`, inline or in a variable) is the user's to keep or drop; the gate says so rather than offering to carry it into the mapping. | Translation |
| 2026-10-31 | A hand-edited XSLT is documented as it runs; rule markers become processing instructions. | Translation |
| 2026-10-31 | Users aggregate: object fields with `items` and `distinct_by`, mapped as an object; repeated objects in translations "not now". | Indexing |
| 2026-10-31 | Any save with a mapping is what the next `changes=` start from. | Translation |
| 2026-10-31 | XPath Saxon-HE 9.9 can't run is a problem at build; `rebuild_mapping` refuses to lose unread XSLT inside an event without `accept_unread`. | Translation |
| 2026-10-31 | Netskope stress fixes: record numbers read once per record; Data Splitter half-buffer rule stated; survey windows; no CSV field limit; unread error streams not called clean; JSON given to text arguments passed as JSON. Not changed: the quote-container default (a stray quote would merge records silently). | Builds, Translation, Processing |
| 2026-10-30 | Forms too large to show are left to the agent to ask, not declined; list forms cap at 19 fields plus "the other N"; choices kept as soon as chosen; the turn summary is put back after a form. | Sessions |
| 2026-10-30 | `volumes` and `explain_retention` added, and a volumes check in `explain_processing`, after the agent said Stroom deletes old streams when volumes fill. | Further use cases |
| 2026-10-30 | The system prompt says to describe Stroom only from tool results, Stroom's documents and the conversation, never from other products. | Architecture |
| 2026-10-30 | Equal-priority filters ordered as Stroom orders them (the tracker furthest behind first). | Processing |
| 2026-10-30 | A summary of truncated table data says it covers only the first N rows. | Sessions |
| 2026-10-29 | Fix context management before any compensatory logic: tool groups, streamed summaries, reference results kept. | Sessions |
| 2026-10-29 | No log-type vocabulary in the drafter (it would degrade adapting to unseen data); improve what the agent sees instead. | Summary |
| 2026-10-28 | `explain_processing` built; overnight profile periods warned about, the Stroom bug written up separately; the disabled-node claim left out until tested. | Processing |
| 2026-10-28 | Stand-ins detected by rules and asked in one form; no model call. Agent-added and dismissed candidates parked. | Builds |
| 2026-10-28 | A reply that only announces more work is not the answer; the next question gets an unfinished question's steps in full. | Architecture |
| 2026-10-28 | An MCP form waits until its run is marked waiting, so an answer given at once is taken. | Architecture |
| 2026-10-27 | A reference build is recognised both ways (explicit kind, or detected); discovery offered from the start; standalone fallbacks are a last resort, confirmed in a form; no workflow prompts. | Builds, Indexing |
| 2026-10-27 | Any template's parser may be replaced when none reads the sample; an events pipeline of its own only when Stroom has no translation template. | Builds |
| 2026-10-27 | Data Splitters checked with Stroom's own parser; buffer sized from the longest record. | Builds |
| 2026-10-27 | `get_field_conventions` holds the backend question until the build has Events. | Indexing |
| 2026-10-27 | Extraction pipelines from the dashboard: Search Extraction template child, in place first, preview 10 (max 50); creating it is the confirmation; a change in place is reviewed as a diff. | Dashboards |
| 2026-10-27 | Chart adapters served from the release; no startup work for charts; adapters only add settings. | Dashboards |
| 2026-10-27 | Chart analytics: trends over the whole range; Leiden clusters. | Dashboards |
| 2026-10-26 | Remove and move dashboard components parked. | Parked |
| 2026-10-25 | ECharts recognised by content, not by hash; ECharts 6 or later; no chart titles; replace-or-add for a changed chart. | Dashboards |
| 2026-10-25 | Domain-qualified user ids split only on the user's answer in a form, remembered with the XSLT. | Translation |
| 2026-10-25 | Version rows name the chat's model, not "Stroom AI chat"; several changes in a row are one bullet each. | Documentation |
| 2026-10-25 | `get_field_conventions` says what is settled, so the backend and naming aren't asked again. | Indexing |
| 2026-10-25 | A long question's earlier steps are summarised when its context fills, rather than only shortened. | Sessions |
| 2026-10-24 | No model-written JavaScript; ECharts with Stroom's adapter, or the content pack's D3 visualisations. | Dashboards |
| 2026-10-24 | Build tools that only change their build aren't approved per call (`changesOnlyItsBuild`); promotion asks. | Security |
| 2026-10-24 | The agent goes on through a build's next steps rather than stopping at each stage; it looks into every warning. | Builds |
| 2026-10-24 | `wait_for_processing` waits until outputs are written and unlocked, and triages the Error streams beside them. | Processing |
| 2026-10-24 | Times finer than a millisecond are cut, not rounded. | Translation |
| 2026-10-24 | The agent evaluation over `/mcp` with a real model is shelved, out of CI. | Parked |
| 2026-10-23 | The port keeps established behaviour; fixtures stay; only porting defects are fixed. | Testing |
| 2026-10-23 | Chat write tools ask once the chat is tainted; taint comes only from tools that read untrusted content, and from attachments. | Security |
| 2026-10-23 | `/mcp` writes require forms; no approval ids. | Security |
| 2026-10-23 | Agent XSLT may use `host-name` and `host-address` once the user agrees in a form; `http-call`, `fetch-json`, `ask-ai` refused. | Security |
| 2026-10-23 | Pending sample uploads held in the database, so any node takes them. | Architecture |
| 2026-10-23 | Tool policies grant each category read-only or read and write. | Security |
| 2026-10-23 | Hardening after review: no reaching outside Stroom from agent XSLT, time-limited regexes, View Data for stream text, sessions owned by their user, limits on sessions, uploads and forms. | Security |
| 2026-10-23 | A pipeline's next version may have its translation written anew (`create_pipeline version_of=`), keeping reference data on the user's choice. | Further use cases |
| 2026-10-22 | One release with every tool in Stroom; new `stroom-mcp-impl` module; guides and ECS conventions as its resources. | Architecture |
| 2026-10-22 | Tool policies for `/mcp` and the chat alike; six categories; read-only or read-write; union; deny by default; a read-only policy for everyone on upgrade. | Security |
| 2026-10-22 | _Use MCP Tools_ and _Manage MCP Tool Policies_ permissions; API keys for Stroom's internal identity provider; `/mcp` a servlet, not in Swagger. | Security |
| 2026-10-22 | A workspace per MCP session; a separate form limit; heavy calls take run slots; a merged tool keeps the built-in tool's name. | Sessions |
| 2026-10-22 | Session affinity by client IP, not by session id. | Sessions |
| 2026-10-22 | The draft mapping is kept in the session workspace, falling back to the mapping kept with the XSLT. | Translation |
| 2026-10-21 | Only read-only built-in calls run while the user is away. | Security |
| 2026-10-20 | No log analysis in Stroom: failed tasks give node and time only. | Security |
| 2026-10-20 | Models per task parked. | Parked |
| 2026-10-19 | Attaching a tab is deliberate; _Apply to query_ without a review dialog; editing a question uses the attached tab as it is now. | Sessions, Security |
| 2026-10-19 | AGENTS docs read by the built-in tools, with a new `## Ignore` section. | Standing instructions |
| 2026-10-19 | A proposed code change is stepped before it is offered, and refused if it adds errors unless the user accepts them. | Workflows |
| 2026-10-18 | Code the agent proposes is copy only, except stepping (diff review, apply unsaved) and dashboards (apply unsaved). | Security |
| 2026-10-18 | Every tool enforces the user's permissions and logs access; losing access to a workspace file's source refuses the file, never deletes it. | Security |
| 2026-10-18 | An MCP tool call's token outlasts the call. | Security |
| 2026-10-17 | Up to 100 steps per question (`maxToolIterations`), the model told on its last step. | Architecture |
| 2026-10-16 | Only an untrusted MCP server's output makes a trusted server's modifying tools ask. | Security |
| 2026-10-16 | Ask and Plan modes offer only read-only tools; the model is told the mode in every mode. | Architecture |
| 2026-10-14 | A run never outlives its session; unattended runs read only; run limits and maximum duration. | Architecture |


## Parked and open items

| Item | Status | Notes |
| --- | --- | --- |
| Audit additions (run context on every event, tool-call ids and model, approvals as linked events, untrusted content, `/mcp` sessions) | Priority, proposed (2026-11-30) | The next build in this area. See [Audit](#audit), "Audit additions". Decisions open there. |
| AGENTS suggestions from chats | Built; to try in a browser | The review and apply on an AGENTS doc, and creating one from the button, are tested on the server and compile under GWT, but haven't been used in a browser yet. See [Suggestions from chat sessions](#suggestions-from-chat-sessions-built-2026-10-31). |
| Repeated objects in translations (arrays of users in an Event) | Parked | "Not now" (2026-10-31). Indexing aggregates users already. |
| Models per task | Parked (2026-10-20) | Recommended: a utility model for side calls; choose the model per question at the start; delegation tools. Open: one endpoint or several; whether they override the user's choice. |
| Remove and move dashboard components | Parked (2026-10-26) | `DashboardChanges` operations; undo by layout snapshot. |
| UI map (`describe_ui` from the GWT source) | Parked (2026-10-27) | Pending a cost discussion. Open: how the map is produced, admin screens, chat only or `/mcp` too. |
| Agent-added and dismissed stand-in candidates | Parked (2026-10-28) | Revisit if testing shows too many misses or false positives. |
| Agent evaluation over `/mcp` with a real model | Parked (2026-10-24) | Kept out of CI. Last run: 35 of 53 cases on a small model, about 2.3 hours. |
| Other chart libraries (Chart.js, Highcharts); sandboxing the visualisation frame | Parked | |
| Network drilldown: double-click a node for its further links | Parked (2026-11-05) | The chart asks the dashboard to expand a node (a new message: today it can only send a selection); the dashboard runs the graph's own query again for links touching it, capped (e.g. 200), and sends them as an addition; the chart merges them beside the node, marked by distance, a second double-click collapsing them; a Drilldown setting, on by default. The dashboard side is the risk. See the README's roadmap. |
| Second- and third-order connections | Proposed (2026-11-05) | In the chart: the 1 to 3 hop neighbourhood of a node, from the links loaded (bounded by Max Rows). By the agent: hop-by-hop queries from a starting node, each hop capped, into one table of links with a `hop` column, coloured by hop. Drilldown above is the interactive form. |
| Fit a network to its view once its layout settles | Proposed (2026-11-05) | A network's force layout spreads wider than a small widget (half of a 60-node sample outside 600×400). |
| Other dashboard widgets (inputs, table filter, embedded query) | Planned | See the README's roadmap. |
| Document settings in configuration answers | Planned | See the README's roadmap. |
| CEF: an AGENTS `vendor:` line isn't applied to the header | Open | Read and echoed only (`CefInstructions.VENDOR`). |
| `create_pipeline standalone='kafka'` isn't refused while a forwarding template exists | Open | The `events` and `discovery` fallbacks are. |
| Large results over `/mcp` | Open | See [Open questions](#open-questions). |
| Netskope testing: domain split asked twice; a false "saved" claim; Network vs View; schemas by namespace | Open | Held for the product owner's re-test with a synthetic sample (2026-10-29). The domain split asked again was fixed on 2026-10-30. |
| Stepping: Refresh not showing an applied unsaved change | Open | On hold until the product owner confirms it's real. |
| Elasticsearch wildcard fields get `query_string` | Open | A core Stroom bug (`SearchExpressionQueryBuilder`), outside these tools. |
| Data Splitter `blankLine` regex cost with large buffers; quote-container default | Open | Core, or unsafe to change (a stray quote would merge records silently). |
| A disabled node still processes data | Open | Written up for the product owner's choice of fix; `explain_processing` doesn't claim it yet. |
| Extraction: a table given a pipeline between proposal and confirmation is replaced without warning | Open | Known gap. |
| XML fragments drafted from several streams have no record element | Open | Known gap. Several samples are profiled per file (`SampleProfiling.profileAll`), so the record element is kept per file only, and `DraftMapping` reads it from the top level. The draft's mapping has no `record`, its own schema check fails ("xml_fragments input needs record"), and the agent has to add it. Pinned as it is by `TestE2eExistingFeed`. |
| Extracted Elasticsearch KEYWORD and IPV4 values come out blank | Open | Being fixed separately in core (`FieldValueExtractor`). |
| A feed whose format changes: find when, update the translation | Shelved (2026-11-14) | For the complexity it risks adding. See [A feed whose format changes](#a-feed-whose-format-changes-shelved-2026-11-14). |
| Explorer name search stale after a create or delete in another session (core) | Open, for the Stroom devs | `ExplorerServiceImpl.find()` (behind `folder_contents name=`) always uses `ExplorerTreeModel.getModel()`, so for about 2 s after another session creates or deletes a document it lists a deleted one or misses a new one; `getData()` has the Reload button's `refresh` path (`rebuildAndGetModel()`, 9097bfa45a), `find()` doesn't. Found by the ES\|QL evals (2026-11-15); low impact (the agent retries, or `list_data_sources` reads the database), so not worked round in the tools. |
| The AI end-to-end suite runs in every `./gradlew build` | Open | Recommended: tag it out of the default build, and split the reference evaluation across forks. |
| An Elasticsearch TLS node in CI | Open | The TLS tests skip without one. |
| HTML bodies to plain text (`html_text` transform) | Future (2026-11-23) | See [HTML bodies to plain text](#html-bodies-to-plain-text-future-2026-11-23). |
| Skills run by analytic rules (per detection or scheduled; typed parameters, declared output) | Future (2026-11-24) | See [Skills run by analytic rules](#skills-run-by-analytic-rules-future-2026-11-24). |
| Insider risk: comparison across windows | Built (2026-11-24) | `compare_activity`; reference data context dropped (the question, skill or AGENTS doc give it). See [Insider risk](#insider-risk-patterns-anomalies-and-a-record-per-person-built-2026-11-24), "As built". |
| Insider risk: what was done to the person (the person as target) | Built (2026-11-24) | `includeTargets` in `activity_timeline` and `compare_activity`, `role: target` in `sequence_query`. Open: the dev node's cloud translation doesn't map the raw files' `ObjectId` to a target (the e2e indexes are written straight); Approval's Subject and Authenticate's User aren't in the ECS convention (a site names them in `## Fields`); a StroomQL index gets no source-wide check of what was done to them; the timeline needs some of the person's own events to run. See [Insider risk](#insider-risk-patterns-anomalies-and-a-record-per-person-built-2026-11-24), "Done to them". |
| Insider risk: the record per person (findings ledger, risk score, exceptions and verdicts, annotation cases) | Parked (2026-11-24) | Still parked after the comparison was built. See [Insider risk](#insider-risk-patterns-anomalies-and-a-record-per-person-built-2026-11-24), "The record per person". |
| Insider risk: account flags (renames, new, shared, linked secondary accounts such as `john.smith_a`) | Parked (2026-11-24); linked, shared and orphan privileged accounts built 2026-11-27 (`## Accounts`, the identity source), renames and new accounts still parked | Logon ids taken as normalised, person ids as stable. Design notes in [Insider risk](#insider-risk-patterns-anomalies-and-a-record-per-person-built-2026-11-24), "Fallback: a logon id". |
| Insider risk: a `check_skill` rule against stating intent or guilt | Open (2026-11-24) | The safeguard names the guide and `check_skill`; only the tool's wording and the skill templates say it so far. |
| Insider risk: a tool policy of its own for these tools | Open (2026-11-24) | The safeguard: granted to the insider risk team. Today the general tool policies decide who may run `compare_activity` and the timelines. |
| `compare_activity`'s CSVs to a dashboard | Open (2026-11-24) | `propose_timeline_dashboard` takes the timeline's tables only; charting `profile.csv`, `monthly.csv` and `findings.csv` needs it extended. |
| Impossible travel by speed on non-Elastic indexes | Open (2026-11-24) | From numeric latitude and longitude fields; today a geo point only on an Elastic Index (`ST_CENTROID_AGG`), else countries only (two within 2 hours). |
| Characterisation quality on generated data | Open (2026-11-24) | On the insider dataset the activities cluster weakly (e.g. "Chrome"): the existing behaviour, seen, not changed. |
