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

-- Stop NOTE level warnings about objects (not)? existing
SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0;

-- True where a document can have more than one value of the field, which a search then gives as a list.
DROP PROCEDURE IF EXISTS V08_00_00_015_index_field_many_values;

DELIMITER $$

CREATE PROCEDURE V08_00_00_015_index_field_many_values ()
BEGIN
    IF NOT EXISTS (
            SELECT NULL
            FROM INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE()
            AND TABLE_NAME = 'index_field'
            AND COLUMN_NAME = 'many_values') THEN

        ALTER TABLE index_field ADD COLUMN many_values tinyint(1) NOT NULL DEFAULT 0;
    END IF;
END $$

DELIMITER ;

CALL V08_00_00_015_index_field_many_values;

DROP PROCEDURE IF EXISTS V08_00_00_015_index_field_many_values;

SET SQL_NOTES=@OLD_SQL_NOTES;

-- vim: set shiftwidth=4 tabstop=4 expandtab:
