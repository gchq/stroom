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

DROP PROCEDURE IF EXISTS V08_00_00_020;

DELIMITER $$

CREATE PROCEDURE V08_00_00_020 ()
BEGIN
    DECLARE object_count integer;

    -- When a shard was found to be unusable and marked as corrupt, in epoch milliseconds, so that a shard
    -- marked recently counts towards the most shards a partition may have. Null for a shard that is not
    -- corrupt, or was marked so by hand, which counts as marked long ago.
    SELECT COUNT(1)
    INTO object_count
    FROM information_schema.columns
    WHERE table_schema = database()
    AND table_name = 'index_shard'
    AND column_name = 'corrupt_time_ms';

    IF object_count = 0 THEN
        ALTER TABLE index_shard ADD COLUMN corrupt_time_ms bigint DEFAULT NULL;
    END IF;

END $$

DELIMITER ;

CALL V08_00_00_020;

DROP PROCEDURE IF EXISTS V08_00_00_020;

SET SQL_NOTES=@OLD_SQL_NOTES;

-- vim: set shiftwidth=4 tabstop=4 expandtab:
