/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.mcp.impl.tools;

import stroom.annotation.shared.Annotation;
import stroom.annotation.shared.AnnotationTag;
import stroom.annotation.shared.EventId;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.UserRef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/// A change to an annotation (Stroom's case) put to the user: a new annotation, or one that exists with what is
/// added to it and changed, as one summary shown in the chat and one approval. Nothing of it is written until the
/// user approves it.
///
/// @param existing      The annotation changed, or null for a new one.
/// @param title         A new annotation's title, or an existing one's new title, or null for no change.
/// @param subject       Its subject, or new subject, or null.
/// @param status        Its status, or new status, or null.
/// @param assignee      Who it is assigned to, or newly assigned to, or null.
/// @param description   Its description, or new description, or null.
/// @param addTags       The labels and collections it is added to.
/// @param removeTags    Those it is taken out of.
/// @param rows          The rows added as a table entry, or null.
/// @param toLink        The events linked, those already linked left out.
/// @param alreadyLinked How many of the rows' events are linked already, and so skipped.
/// @param comment       The comment added, as it will be written, or null.
/// @param edits         The user's own comments edited.
record AnnotationProposal(Annotation existing,
                          String title,
                          String subject,
                          AnnotationTag status,
                          UserRef assignee,
                          String description,
                          List<AnnotationTag> addTags,
                          List<AnnotationTag> removeTags,
                          AnnotationRows.Picked rows,
                          List<EventId> toLink,
                          int alreadyLinked,
                          String comment,
                          List<CommentEdit> edits) {

    /// The most rows the summary shows; every row picked is added.
    static final int ROWS_SHOWN = 50;

    AnnotationProposal {
        addTags = List.copyOf(NullSafe.list(addTags));
        removeTags = List.copyOf(NullSafe.list(removeTags));
        toLink = List.copyOf(NullSafe.list(toLink));
        edits = List.copyOf(NullSafe.list(edits));
    }

    /// @return True if it adds or changes nothing.
    boolean isEmpty() {
        return existing != null && title == null && subject == null && status == null && assignee == null
               && description == null && addTags.isEmpty() && removeTags.isEmpty() && rows == null
               && toLink.isEmpty() && comment == null && edits.isEmpty();
    }

    /// @return The annotation as the user knows it, e.g. `annotation #2147 'jsmith leaver' (Open)`, or `a new
    /// annotation 'jsmith leaver'`.
    String named() {
        if (existing == null) {
            return "a new annotation '" + title + "'";
        }
        final String statusName = NullSafe.get(existing.getStatus(), AnnotationTag::getName);
        return "annotation #" + existing.getId() + " '" + existing.getName() + "'" + (statusName == null
                ? ""
                : " (" + statusName + ")");
    }

    /// @return What the form asks the user to approve, in a line, e.g. "Add 6 rows, link 37 events and add 1
    /// comment to annotation #2147 'jsmith leaver' (Open), as shown in the chat?"
    String formLine() {
        return what() + ", as shown in the chat?";
    }

    /// @return What is proposed, in a line, e.g. "Add 6 rows, link 37 events and add 1 comment to annotation #2147
    /// 'jsmith leaver' (Open)".
    String what() {
        final int changes = changeCount();
        if (existing == null) {
            final List<String> with = new ArrayList<>();
            if (rows != null) {
                with.add(counted(rows.rows().size(), "row"));
            }
            if (!toLink.isEmpty()) {
                with.add(counted(toLink.size(), "event") + " linked");
            }
            if (comment != null) {
                with.add("1 comment");
            }
            return "Create " + named() + (with.isEmpty()
                    ? ""
                    : " with " + joined(with));
        }
        final List<String> verbs = new ArrayList<>();
        if (rows != null) {
            verbs.add("add " + counted(rows.rows().size(), "row"));
        }
        if (!toLink.isEmpty()) {
            verbs.add("link " + counted(toLink.size(), "event"));
        }
        if (comment != null) {
            verbs.add("add 1 comment");
        }
        if (!edits.isEmpty()) {
            verbs.add("edit " + counted(edits.size(), "comment") + " of yours");
        }
        if (changes > 0) {
            verbs.add("make " + counted(changes, "change"));
        }
        final String said = joined(verbs);
        final boolean adds = rows != null || !toLink.isEmpty() || comment != null;
        return Character.toUpperCase(said.charAt(0)) + said.substring(1) + (adds
                ? " to "
                : " in ") + named();
    }

    /// The summary shown in the chat before the form: the annotation, the rows as a table, the events to link (those
    /// already linked counted apart), the comment as it will be written, the comments edited (old beside new), and
    /// the changes.
    ///
    /// @param times How the user sees times (said once, at the end).
    /// @return The summary, as Markdown.
    String summary(final AnnotationTimes times) {
        final StringBuilder sb = new StringBuilder();
        sb.append("## ").append(existing == null
                ? "New annotation: '" + title + "'"
                : "Annotation #" + existing.getId() + " '" + existing.getName() + "'").append("\n\n");
        if (existing == null) {
            line(sb, "Subject", subject);
            line(sb, "Status", NullSafe.get(status, AnnotationTag::getName));
            line(sb, "Assigned to", NullSafe.get(assignee, UserRef::toDisplayString));
            line(sb, "Description", description);
        } else {
            line(sb, "Status", NullSafe.get(existing.getStatus(), AnnotationTag::getName));
            line(sb, "Assigned to", NullSafe.get(existing.getAssignedTo(), UserRef::toDisplayString));
        }
        if (!addTags.isEmpty()) {
            line(sb, "Added to", String.join(", ", addTags.stream().map(AnnotationProposal::tagNamed).toList()));
        }
        if (!removeTags.isEmpty()) {
            line(sb, "Taken out of", String.join(", ", removeTags.stream().map(AnnotationProposal::tagNamed)
                    .toList()));
        }
        if (existing != null && changeCount() > 0) {
            sb.append("\n### Changes\n\n");
            change(sb, "Title", existing.getName(), title);
            change(sb, "Subject", existing.getSubject(), subject);
            change(sb, "Status", NullSafe.get(existing.getStatus(), AnnotationTag::getName),
                    NullSafe.get(status, AnnotationTag::getName));
            change(sb, "Assigned to", NullSafe.get(existing.getAssignedTo(), UserRef::toDisplayString),
                    NullSafe.get(assignee, UserRef::toDisplayString));
            change(sb, "Description", existing.getDescription(), description);
        }
        if (rows != null) {
            rowsSection(sb);
        }
        if (rows != null || !toLink.isEmpty()) {
            eventsSection(sb);
        }
        if (comment != null) {
            sb.append("\n### Comment, as it will be written\n\n").append(quoted(comment)).append("\n");
        }
        for (final CommentEdit edit : edits) {
            sb.append("\n### Your comment (entry ").append(edit.entry()).append(") edited\n\nNow:\n\n")
                    .append(quoted(edit.old())).append("\n\nAfter:\n\n").append(quoted(edit.text())).append("\n");
        }
        sb.append("\n").append(times.said()).append(" Nothing is written until the user approves.");
        return sb.toString();
    }

    /// @param shown The summary shown.
    /// @return What the user's approval is bound to: the summary, and every row, event and text written (the
    /// summary shows only the first [#ROWS_SHOWN] rows).
    String binding(final String shown) {
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("annotation", NullSafe.get(existing, Annotation::getId));
        written.put("rows", NullSafe.get(rows, AnnotationRows.Picked::rows));
        written.put("columns", NullSafe.get(rows, AnnotationRows.Picked::columns));
        written.put("events", toLink.stream().map(EventId::toString).toList());
        written.put("comment", comment);
        written.put("edits", edits.stream().map(edit -> edit.entry() + ":" + edit.text()).toList());
        return shown + "\n" + JsonUtil.writeValueAsString(written, false);
    }

    private void rowsSection(final StringBuilder sb) {
        sb.append("\n### Rows: ").append(rows.rows().size()).append(" (of ").append(rows.matched())
                .append(" matching in ").append(rows.path()).append(")\n\n");
        sb.append(markdownRow(rows.columns())).append(markdownRow(rows.columns().stream().map(column -> "---")
                .toList()));
        rows.rows().stream().limit(ROWS_SHOWN).forEach(row -> sb.append(markdownRow(row)));
        if (rows.rows().size() > ROWS_SHOWN) {
            sb.append("\n… and ").append(rows.rows().size() - ROWS_SHOWN).append(" more row(s), every one added.\n");
        }
        if (rows.rowsCut() > 0) {
            sb.append("\n").append(rows.rowsCut()).append(" more matching row(s) not added: a table entry holds at "
                                                         + "most ").append(AnnotationRows.MAX_ROWS)
                    .append(" rows, or the limit given.\n");
        }
        if (rows.columnsCut() > 0) {
            sb.append("\n").append(rows.columnsCut()).append(" column(s) not added: a table entry holds at most ")
                    .append(AnnotationRows.MAX_COLUMNS).append(" columns.\n");
        }
    }

    private void eventsSection(final StringBuilder sb) {
        sb.append("\n### Events to link: ").append(toLink.size()).append("\n\n");
        final List<String> notes = new ArrayList<>();
        if (alreadyLinked > 0) {
            notes.add(counted(alreadyLinked, "event") + " already linked, skipped");
        }
        if (rows != null && !rows.hasEventColumns()) {
            notes.add("the table has no StreamId and EventId columns (nor an evidence or EventIdList column), so "
                      + "its rows give no events");
        } else if (rows != null && rows.withoutEvents() > 0) {
            notes.add(counted(rows.withoutEvents(), "row") + (rows.withoutEvents() == 1
                    ? " gives"
                    : " give") + " no event");
        }
        if (rows != null && rows.eventsCut() > 0) {
            notes.add(counted(rows.eventsCut(), "more event") + " not linked: at most "
                      + AnnotationRows.MAX_EVENTS + " are linked a call");
        }
        if (!notes.isEmpty()) {
            sb.append(Character.toUpperCase(notes.getFirst().charAt(0))).append(String.join("; ", notes).substring(1))
                    .append(".\n");
        }
    }

    private int changeCount() {
        if (existing == null) {
            return 0;
        }
        int count = 0;
        for (final Object value : new Object[]{title, subject, status, assignee, description}) {
            if (value != null) {
                count++;
            }
        }
        return count + addTags.size() + removeTags.size();
    }

    private static void line(final StringBuilder sb, final String name, final String value) {
        if (NullSafe.isNonBlankString(value)) {
            sb.append("- ").append(name).append(": ").append(value.strip()).append("\n");
        }
    }

    private static void change(final StringBuilder sb, final String name, final String now, final String after) {
        if (after != null) {
            sb.append("- ").append(name).append(": ").append(NullSafe.isBlankString(now)
                    ? "(none)"
                    : "'" + now + "'").append(" → '").append(after).append("'\n");
        }
    }

    private static String tagNamed(final AnnotationTag tag) {
        return tag.getType().getDisplayValue().toLowerCase(Locale.ROOT) + " '" + tag.getName() + "'";
    }

    private static String quoted(final String text) {
        return String.join("\n", NullSafe.string(text).lines().map(line -> "> " + line).toList());
    }

    private static String markdownRow(final List<String> cells) {
        return "| " + String.join(" | ", cells.stream()
                .map(cell -> NullSafe.string(cell).replace("|", "\\|").replace("\n", " ").replace("\r", " "))
                .toList()) + " |\n";
    }

    private static String counted(final int count, final String noun) {
        return count + " " + noun + (count == 1
                ? ""
                : "s");
    }

    private static String joined(final List<String> parts) {
        if (parts.size() <= 1) {
            return String.join("", parts);
        }
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.getLast();
    }


    // --------------------------------------------------------------------------------


    /// One of the user's own comments, edited.
    ///
    /// @param entry The comment's entry id.
    /// @param old   Its text now.
    /// @param text  Its new text, as it will be written.
    record CommentEdit(long entry, String old, String text) {

    }
}
