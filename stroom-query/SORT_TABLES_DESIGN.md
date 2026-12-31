# Sort tables in LMDB: design

This is the design for sorting results held in LMDB. It is not built. The rules that bind it are in
[types-and-comparisons.md](stroom-query-language/docs/types-and-comparisons.md), under "Sorts, grouping and joins";
where this design and those rules disagree, the rules win. The design can change once its benchmark has run.

Sorting in LMDB is an issue of its own, as it needs testing and profiling. Every rule below is what was decided for
that issue. Until it is built, every result is sorted in memory: one held in LMDB reads every row of a group at each
fetch and keeps at most `maxSortedItems` of them.

The results table holds rows in no order, with values in their stored form. A sort is a table of its own, written
when the sort is asked for, so the sort can be changed after the results are collected and the results are never
written again. A page of sorted rows is a range of the sort table.

- **Only a result that is held in LMDB has sort tables.** A result held in memory is sorted in memory.
- **Each sorted column has a table of its own.** A sort on several columns reads its first column's table and puts
  runs of equal values in order by the others in memory. A table is used by any sort that starts with its column.
  Two tables differ by their column, its direction, how it treats case, where its nulls go and its format.
- **Its key** is the group, then the time where rows are keyed by time, then the column in a form whose bytes sort
  as its values do, and then the key of the row in the results.
- **The column has its full width**, by its type: 9 bytes for a datetime, 10 for a duration, 8 for a long or a
  double, and so on. In a column of `any`, numbers have one form in common.
- **Text** has no greatest length, so can't have a full width. It is followed by a mark that sorts before any
  character. An LMDB key is limited to 511 bytes by default, so long text is cut short, and rows whose keys are
  then the same are put in order from their values in the results.
- The column's first byte is the place of nulls, and of the type in a column of `any`. The bytes of a descending
  column are inverted.
- A column's format is applied when the key is made.
- A table is never read backwards for the opposite direction, as errors are always last and nulls can be put first
  or last.
- **When it is written.** A table is written when a request needs it, while results arrive as well as after, and
  is written again at a request if rows have been written since.
- **A read of a time range**, as of a fetch with a time filter or of hopping windows, merges the table's runs for
  the times in it, so a small part of a large store reads only its rows. One with more than 1,000 runs, as an
  ungrouped analytic table can have, is sorted in memory.
- **A column whose value comes from other rows**, as a group's `first()`, `last()` or `nth()` of its children, or
  a function of a window that reads other windows, is sorted in memory.
- **A table that asks for annotation fields**, whose values are filled in as rows are read and can change at any
  time, has its sorts made in memory.
- **Where they are.** The tables are in an LMDB environment of their own, in a `sort` folder in the folder of the
  results, as the results' only write transaction is held while results arrive. It is opened at the first sorted
  fetch and deleted with the results. A fetch makes and reads its tables in one read of the results.
- **How many.** The latest 4 are kept for a set of results by default, by a setting of the result store, and the
  one that was used longest ago is dropped.
- **A benchmark** in JMH compares tables with sorting in memory, by time to the first and a later page, time to
  make a table and heap allocated, for 10k, 100k and 1M rows, grouped and not, of text and of numbers. It is run
  when asked for, and not in the build.

