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

SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0;

DROP PROCEDURE IF EXISTS V07_14_00_040;

DELIMITER $$

CREATE PROCEDURE V07_14_00_040 ()
BEGIN
    DECLARE object_count integer;

    SELECT COUNT(1)
    INTO object_count
    FROM information_schema.columns
    WHERE table_schema = database()
      AND table_name = 'fs_orphaned_meta_tracker'
      AND column_name = 'volume_type';

    IF object_count = 0 THEN
        ALTER TABLE fs_orphaned_meta_tracker ADD COLUMN volume_type int;
        UPDATE fs_orphaned_meta_tracker SET volume_type = 0 WHERE id = 1;
        ALTER TABLE fs_orphaned_meta_tracker MODIFY volume_type int NOT NULL;
        ALTER TABLE fs_orphaned_meta_tracker DROP PRIMARY KEY;
        ALTER TABLE fs_orphaned_meta_tracker ADD PRIMARY KEY (id, volume_type);
    END IF;
END $$

DELIMITER ;

CALL V07_14_00_040;

DROP PROCEDURE IF EXISTS V07_14_00_040;

SET SQL_NOTES=@OLD_SQL_NOTES;

-- vim: set shiftwidth=4 tabstop=4 expandtab:
