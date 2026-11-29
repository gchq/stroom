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

-- A chat keeps the time zone of the browser it was last asked from, as the chat
-- client sends it with each question, for the tools' 'local' time zone, so that
-- a run carried on after a restart (e.g. from a form's answer, which sends no
-- zone) still knows it. See gh-5848.

-- Stop NOTE level warnings about objects (not)? existing
SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0;

DROP PROCEDURE IF EXISTS V07_14_00_007__ai_add_column;

DELIMITER $$

CREATE PROCEDURE V07_14_00_007__ai_add_column (
    IN p_table_name varchar(64),
    IN p_column_name varchar(64),
    IN p_column_definition varchar(255))
BEGIN
    DECLARE object_count integer;

    SELECT COUNT(1)
    INTO object_count
    FROM information_schema.columns
    WHERE table_schema = database()
      AND table_name = p_table_name
      AND column_name = p_column_name;

    IF object_count = 0 THEN
        SET @sql_str = CONCAT(
            'ALTER TABLE ', p_table_name, ' ADD COLUMN ', p_column_name, ' ', p_column_definition);
        PREPARE stmt FROM @sql_str;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END $$

DELIMITER ;

-- The browser's time zone id (e.g. Australia/Sydney), or NULL if none was sent.
CALL V07_14_00_007__ai_add_column('ai_chat', 'browser_zone', 'varchar(64) NULL');

DROP PROCEDURE IF EXISTS V07_14_00_007__ai_add_column;

SET SQL_NOTES=@OLD_SQL_NOTES;
