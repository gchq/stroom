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

DROP PROCEDURE IF EXISTS V08_00_00_025;

DELIMITER $$

CREATE PROCEDURE V08_00_00_025 ()
BEGIN
    DECLARE object_count integer;

    -- Choosing a partition's shards finds them by index and partition, about once a minute for each partition
    -- being written to, so that it doesn't read every shard of the index.
    SELECT COUNT(1)
    INTO object_count
    FROM information_schema.statistics
    WHERE table_schema = database()
    AND table_name = 'index_shard'
    AND index_name = 'index_shard_index_uuid_partition_name';

    IF object_count = 0 THEN
        CREATE INDEX index_shard_index_uuid_partition_name ON index_shard (index_uuid, partition_name);
    END IF;

END $$

DELIMITER ;

CALL V08_00_00_025;

DROP PROCEDURE IF EXISTS V08_00_00_025;

SET SQL_NOTES=@OLD_SQL_NOTES;

-- vim: set shiftwidth=4 tabstop=4 expandtab:
