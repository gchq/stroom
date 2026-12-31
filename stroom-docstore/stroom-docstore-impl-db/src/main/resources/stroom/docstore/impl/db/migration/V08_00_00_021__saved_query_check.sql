--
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
--

-- ============================================================================
-- The last result of the check of what is saved for StroomQL, which the Saved
-- Query Problems screen shows, and the check or fix that is running, if one
-- is. It has one row, which each check replaces.
-- ============================================================================

-- stop note level warnings about objects (not)? existing
SET @old_sql_notes=@@sql_notes, sql_notes=0;

CREATE TABLE IF NOT EXISTS saved_query_check (
    id                  TINYINT NOT NULL,
    result              LONGTEXT DEFAULT NULL,
    running_user        VARCHAR(255) DEFAULT NULL,
    running_start_ms    BIGINT DEFAULT NULL,
    running_info        VARCHAR(1000) DEFAULT NULL,
    running_update_ms   BIGINT DEFAULT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

INSERT IGNORE INTO saved_query_check (id) VALUES (1);

-- Reset to the original value
SET sql_notes=@old_sql_notes;
