package com.server.importing.read;

import com.server.importing.FileReader;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The server's one {@link FileReader} is Stage 1's real reader: the Phase 0 stub
 * (ImportingStubs, made only while no reader is) drops out.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ReaderWiringTest {

    @Autowired private FileReader reader;
    @Autowired private Map<String, FileReader> readers;

    @Test
    void theFileReaderBean_isTheUniversalReader_andTheOnlyOne() {
        assertThat(reader).isInstanceOf(UniversalFileReader.class);
        assertThat(readers).hasSize(1);
    }
}
