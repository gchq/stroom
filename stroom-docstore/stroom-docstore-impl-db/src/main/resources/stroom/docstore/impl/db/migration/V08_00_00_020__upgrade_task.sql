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
-- The tasks that are due to run once after an upgrade, such as fixing what is
-- saved when the rules that read it change. A migration adds a row for each
-- task that is due, and the task deletes its row when it has run, so it runs
-- once on the first node to start.
-- ============================================================================

-- stop note level warnings about objects (not)? existing
SET @old_sql_notes=@@sql_notes, sql_notes=0;

CREATE TABLE IF NOT EXISTS upgrade_task (
    name        VARCHAR(255) NOT NULL,
    PRIMARY KEY (name)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

-- The fixes of the StroomQL checker, for the rules of types and comparisons.
INSERT IGNORE INTO upgrade_task (name) VALUES ('stroomql-fix');

-- Reset to the original value
SET sql_notes=@old_sql_notes;
