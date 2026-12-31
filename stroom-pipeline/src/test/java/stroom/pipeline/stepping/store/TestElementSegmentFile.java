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

package stroom.pipeline.stepping.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class TestElementSegmentFile {

    // Enough records that a scan of every record held, made for each record appended, takes minutes.
    private static final int RECORDS = 150_000;
    // Far more than appending the records takes without the scan, far less than with it.
    private static final Duration LIMIT = Duration.ofSeconds(20);

    @Test
    void theLowestAndHighestRecordFollowRecordsWrittenInAnyOrder(@TempDir final Path tempDir) throws IOException {
        final ElementSegmentFile file = new ElementSegmentFile(tempDir.resolve("test.dat"));
        assertThat(file.minRecordIndex()).isEqualTo(-1);
        assertThat(file.maxRecordIndex()).isEqualTo(-1);

        file.append(50, new byte[]{1});
        file.append(10, new byte[]{2});
        file.append(30, new byte[]{3});

        assertThat(file.minRecordIndex()).isEqualTo(10);
        assertThat(file.maxRecordIndex()).isEqualTo(50);
        assertThat(file.isContiguouslyWritten()).as("gaps between the records held").isFalse();
    }

    @Test
    void aRecordsCaptureDoesNotSlowWithTheRecordsAlreadyHeld(@TempDir final Path tempDir) throws IOException {
        // gh-6259: StepDataStore.putRecord asks isContiguouslyWritten() of a file for each record it appends, which
        // found the highest record by scanning every record the file held, so capturing a part was quadratic in
        // its records.
        final ElementSegmentFile file = new ElementSegmentFile(tempDir.resolve("test.dat"));
        final byte[] bytes = new byte[]{1};

        // As StepDataStore.putRecord does: asked before each record is appended.
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            final Future<?> appending = executor.submit(() -> {
                for (int record = 0; record < RECORDS; record++) {
                    if (file.recordCount() > 0 && !file.isContiguouslyWritten()) {
                        throw new IllegalStateException("Not contiguous before record " + record);
                    }
                    file.append(record, bytes);
                }
            });
            assertThatCode(() -> appending.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                    .as("%s records appended within %s", RECORDS, LIMIT)
                    .doesNotThrowAnyException();
        } finally {
            executor.shutdownNow();
        }

        assertThat(file.recordCount()).isEqualTo(RECORDS);
        assertThat(file.maxRecordIndex()).isEqualTo(RECORDS - 1);
        assertThat(file.isContiguouslyWritten()).isTrue();
    }
}
