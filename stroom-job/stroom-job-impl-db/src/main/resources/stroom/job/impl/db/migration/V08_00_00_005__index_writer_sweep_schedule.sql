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

SET SQL_NOTES=@OLD_SQL_NOTES;

-- vim: set tabstop=4 shiftwidth=4 expandtab:
