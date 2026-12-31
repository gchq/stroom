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

DROP PROCEDURE IF EXISTS V08_00_00_030;

DELIMITER $$

CREATE PROCEDURE V08_00_00_030 ()
BEGIN
    DECLARE object_count integer;

    -- Each node looks for shards whose replaced commits are due to be pruned once a minute. Almost every row
    -- has no prune time, so the index keeps that from reading the whole table.
    SELECT COUNT(1)
    INTO object_count
    FROM information_schema.statistics
    WHERE table_schema = database()
    AND table_name = 'index_shard'
    AND index_name = 'index_shard_prune_commits_after_ms';

    IF object_count = 0 THEN
        CREATE INDEX index_shard_prune_commits_after_ms ON index_shard (prune_commits_after_ms);
    END IF;

END $$

DELIMITER ;

CALL V08_00_00_030;

DROP PROCEDURE IF EXISTS V08_00_00_030;

SET SQL_NOTES=@OLD_SQL_NOTES;

-- vim: set shiftwidth=4 tabstop=4 expandtab:
