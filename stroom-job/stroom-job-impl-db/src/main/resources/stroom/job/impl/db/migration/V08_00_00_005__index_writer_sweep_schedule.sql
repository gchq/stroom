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

-- The Index Writer Cache Sweep now does all index shard flushing, in place of the removed Index Writer
-- Flush job, so it runs every minute. A job's schedule is only set when its node is first added, so nodes
-- that still have the old default of every ten minutes are moved to the new one. A schedule that has been
-- changed from the old default is left as it is.
UPDATE job_node jn
JOIN job j ON j.id = jn.job_id
SET jn.schedule = '1m'
WHERE j.name = 'Index Writer Cache Sweep'
AND jn.schedule = '10m';

-- Without the sweep nothing flushes a node's writers, so it is enabled wherever the old Flush job was, both
-- for the job as a whole and on each node. A sweep that is enabled is never disabled.
UPDATE job sweep
JOIN job flush ON flush.name = 'Index Writer Flush'
SET sweep.enabled = 1
WHERE sweep.name = 'Index Writer Cache Sweep'
AND flush.enabled = 1;

UPDATE job_node sweep_node
JOIN job sweep ON sweep.id = sweep_node.job_id
JOIN job flush ON flush.name = 'Index Writer Flush'
JOIN job_node flush_node ON flush_node.job_id = flush.id AND flush_node.node_name = sweep_node.node_name
SET sweep_node.enabled = 1
WHERE sweep.name = 'Index Writer Cache Sweep'
AND flush_node.enabled = 1;

SET SQL_NOTES=@OLD_SQL_NOTES;

-- vim: set tabstop=4 shiftwidth=4 expandtab:
