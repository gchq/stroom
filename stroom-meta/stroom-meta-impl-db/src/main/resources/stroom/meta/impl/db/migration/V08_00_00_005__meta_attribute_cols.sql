-- ------------------------------------------------------------------------
-- Copyright 2026 Crown Copyright
--
-- Licensed under the Apache License, Version 2.0 (the "License");
-- you may not use this file except in compliance with the License.
-- You may obtain a copy of the License at
--
--     http://www.apache.org/licenses/LICENSE-2.0
--
-- Unless required by applicable law or agreed to in writing, software
-- distributed under the License is distributed on an "AS IS" BASIS,
-- WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
-- See the License for the specific language governing permissions and
-- limitations under the License.
-- ------------------------------------------------------------------------

-- Stop NOTE level warnings about objects (not)? existing
SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0;

--
-- The stream attributes held as one meta_val row per stream and meta_key become columns on meta, then meta_val and
-- meta_key are dropped. Each step can be run again. If an upgrade fails part way through, Flyway records the
-- failure in meta_schema_history; once that row is removed, the next start runs this script again from the top.
--

DROP PROCEDURE IF EXISTS meta_attribute_cols_add_columns;
DROP PROCEDURE IF EXISTS meta_attribute_cols_copy_values;

DELIMITER $$

-- Adds all the columns in one statement. INSTANT is named so that MySQL fails rather than copying the whole of meta
-- if it cannot add them in place.
CREATE PROCEDURE meta_attribute_cols_add_columns ()
BEGIN
    DECLARE v_column_count integer;

    SELECT COUNT(1)
    INTO v_column_count
    FROM information_schema.columns
    WHERE table_schema = database()
    AND table_name = 'meta'
    AND column_name IN (
        'rec_read',
        'rec_write',
        'rec_info',
        'rec_warn',
        'rec_error',
        'rec_fatal',
        'duration',
        'file_size',
        'raw_size');

    IF v_column_count = 0 THEN
        ALTER TABLE meta
            -- Record counts
            ADD COLUMN rec_read bigint DEFAULT NULL,
            ADD COLUMN rec_write bigint DEFAULT NULL,
            ADD COLUMN rec_info bigint DEFAULT NULL,
            ADD COLUMN rec_warn bigint DEFAULT NULL,
            ADD COLUMN rec_error bigint DEFAULT NULL,
            ADD COLUMN rec_fatal bigint DEFAULT NULL,
            -- Milliseconds
            ADD COLUMN duration bigint DEFAULT NULL,
            -- Bytes
            ADD COLUMN file_size bigint DEFAULT NULL,
            ADD COLUMN raw_size bigint DEFAULT NULL,
            ALGORITHM=INSTANT;
    ELSEIF v_column_count <> 9 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'meta has some but not all of the stream attribute columns';
    END IF;
END $$

-- Walks meta_val by stream, committing each batch of streams, so that a large meta_val does not need one very large
-- transaction. Only the keys Stroom has ever written are copied, matched by meta_key.name. Values for any other key
-- go when meta_val does. Copying again writes the same values, so it can be run again if it is interrupted.
CREATE PROCEDURE meta_attribute_cols_copy_values (
    p_batch_size integer
)
BEGIN
    DECLARE v_table_count integer;
    DECLARE v_last_meta_id bigint DEFAULT 0;
    DECLARE v_max_meta_id bigint;

    SELECT COUNT(1)
    INTO v_table_count
    FROM information_schema.tables
    WHERE table_schema = database()
    AND table_name IN ('meta_val', 'meta_key');

    IF v_table_count = 2 THEN
        batches: LOOP
            -- Uses the unique (meta_id, meta_key_id) index.
            SELECT MAX(meta_id)
            INTO v_max_meta_id
            FROM (
                SELECT DISTINCT meta_id
                FROM meta_val
                WHERE meta_id > v_last_meta_id
                ORDER BY meta_id
                LIMIT p_batch_size) batch;

            IF v_max_meta_id IS NULL THEN
                LEAVE batches;
            END IF;

            -- There is only one row for each stream and key, so MAX just picks it out. A stream no longer in meta
            -- matches nothing.
            UPDATE meta m
            JOIN (
                SELECT
                    mv.meta_id,
                    MAX(CASE WHEN mk.name = 'Read Count' THEN mv.val END) AS rec_read,
                    MAX(CASE WHEN mk.name = 'Write Count' THEN mv.val END) AS rec_write,
                    MAX(CASE WHEN mk.name = 'Info Count' THEN mv.val END) AS rec_info,
                    MAX(CASE WHEN mk.name = 'Warning Count' THEN mv.val END) AS rec_warn,
                    MAX(CASE WHEN mk.name = 'Error Count' THEN mv.val END) AS rec_error,
                    MAX(CASE WHEN mk.name = 'Fatal Error Count' THEN mv.val END) AS rec_fatal,
                    MAX(CASE WHEN mk.name = 'Duration' THEN mv.val END) AS duration,
                    MAX(CASE WHEN mk.name = 'File Size' THEN mv.val END) AS file_size,
                    MAX(CASE WHEN mk.name = 'Raw Size' THEN mv.val END) AS raw_size
                FROM meta_val mv
                JOIN meta_key mk ON mk.id = mv.meta_key_id
                WHERE mv.meta_id > v_last_meta_id
                AND mv.meta_id <= v_max_meta_id
                GROUP BY mv.meta_id) attr ON attr.meta_id = m.id
            SET
                m.rec_read = attr.rec_read,
                m.rec_write = attr.rec_write,
                m.rec_info = attr.rec_info,
                m.rec_warn = attr.rec_warn,
                m.rec_error = attr.rec_error,
                m.rec_fatal = attr.rec_fatal,
                m.duration = attr.duration,
                m.file_size = attr.file_size,
                m.raw_size = attr.raw_size;

            COMMIT;

            SET v_last_meta_id = v_max_meta_id;
        END LOOP;
    END IF;
END $$

DELIMITER ;

CALL meta_attribute_cols_add_columns();

CALL meta_attribute_cols_copy_values(10000);

-- Nothing uses these now that the values are on meta. Neither has foreign keys.
DROP TABLE IF EXISTS meta_val;
DROP TABLE IF EXISTS meta_key;

DROP PROCEDURE IF EXISTS meta_attribute_cols_add_columns;
DROP PROCEDURE IF EXISTS meta_attribute_cols_copy_values;

SET SQL_NOTES=@OLD_SQL_NOTES;

-- vim: set shiftwidth=4 tabstop=4 expandtab:
