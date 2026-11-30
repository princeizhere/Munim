package com.server.importing.read;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Writes the reader fixtures ({@link UniversalFixtures}) into the folder named by the system
 * property {@code writeFixtures} (the repo's {@code server/src/test/resources/imports/universal}).
 * Skipped unless it is set: the files are made once, and the tests read them as written.
 */
class UniversalFixturesWriterTest {

    @Test
    void writeFixtures() throws Exception {
        String dir = System.getProperty("writeFixtures");
        assumeTrue(dir != null && !dir.isBlank(), "-DwriteFixtures=<folder> not set");
        UniversalFixtures.writeAll(Path.of(dir));
    }
}
