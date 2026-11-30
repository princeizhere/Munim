package com.server.multifirm;

import com.server.ai.VisionModel;
import com.server.importing.DocumentVision;
import com.server.importing.ImportFileException;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.RowInterpreter;
import com.server.importing.VisionRead;
import com.server.importing.vision.VisionDocuments;
import com.server.model.AiRead;
import com.server.repository.AiReadRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Universal import, Task C in the running server: the Stage 4 interpreters and the vision reader
 * replace the Phase 0 stand-ins (ImportingStubs), every target is read by exactly one
 * interpreter, pictures say "not set up" with no key (as the tests run), and a read is kept in the
 * real ai_reads table for its firm, so the same file isn't paid for twice.
 */
class ImportRowsAndVisionWiringTest extends MultiFirmTestBase {

    @Autowired private List<RowInterpreter> interpreters;
    @Autowired private DocumentVision documentVision;
    @Autowired private AiReadRepository aiReads;

    private VisionDocuments target;
    private Object realModel;
    private String sha;

    @AfterEach
    void putBack() {
        if (target != null) ReflectionTestUtils.setField(target, "vision", realModel);
        if (sha != null) aiReads.findAll().stream().filter(r -> sha.equals(r.getSha256())).forEach(aiReads::delete);
    }

    @Test
    void theRealInterpretersAndVisionReplaceTheStandIns() {
        Map<ImportTarget, Integer> readers = new EnumMap<>(ImportTarget.class);
        for (RowInterpreter i : interpreters) {
            assertThat(i.getClass().getName()).as("no stand-in left").doesNotContain("ImportingStubs");
            for (ImportTarget t : i.targets()) readers.merge(t, 1, Integer::sum);
        }
        for (ImportTarget t : ImportTarget.values()) assertThat(readers.get(t)).as(t.name()).isEqualTo(1);
        assertThat(AopTestUtils.<Object>getUltimateTargetObject(documentVision)).isInstanceOf(VisionDocuments.class);
    }

    @Test
    void withNoKey_picturesAreNotSetUp() {
        RawDocument photo = new RawDocument("bill.jpg", "d".repeat(64), RawDocument.Format.JPEG, RawDocument.Kind.IMAGE, 1,
                List.of(), "", List.of(new RawDocument.PageImage(1, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}, "image/jpeg", 1, 1)),
                List.of());
        assertThat(documentVision.configured()).isFalse();
        assertThatThrownBy(() -> documentVision.read(photo, ImportTarget.PURCHASE_LINES, firmA.getId()))
                .isInstanceOf(ImportFileException.class).hasMessage(DocumentVision.NOT_SET_UP);
    }

    @Test
    void aReadIsKeptInAiReads_forItsFirm_andReusedOnce() throws Exception {
        target = AopTestUtils.getUltimateTargetObject(documentVision);
        realModel = ReflectionTestUtils.getField(target, "vision");
        VisionModel model = Mockito.mock(VisionModel.class);
        when(model.configured()).thenReturn(true);
        when(model.read(any(), anyString(), anyString(), anyString(), anyInt(), any())).thenReturn(
                new ClassPathResource("imports/universal/vision/recorded/party-list-photo.json").getContentAsString(StandardCharsets.UTF_8));
        ReflectionTestUtils.setField(target, "vision", model);

        sha = ("e" + run).repeat(8).substring(0, 64);
        RawDocument photo = new RawDocument("parties.jpg", sha, RawDocument.Format.JPEG, RawDocument.Kind.IMAGE, 1,
                List.of(), "", List.of(new RawDocument.PageImage(1, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}, "image/jpeg", 1, 1)),
                List.of());
        VisionRead first = documentVision.read(photo, ImportTarget.CUSTOMERS, firmA.getId());
        VisionRead again = documentVision.read(photo, ImportTarget.CUSTOMERS, firmA.getId());
        verify(model, times(1)).read(any(), anyString(), anyString(), anyString(), anyInt(), any());
        assertThat(again.table().cells()).isEqualTo(first.table().cells()).hasSize(5);
        assertThat(again.notes()).noneMatch(n -> n.startsWith("From a saved read"));

        List<AiRead> kept = aiReads.findAll().stream().filter(r -> sha.equals(r.getSha256())).toList();
        assertThat(kept).singleElement().satisfies(r -> {
            assertThat(r.getShopId()).isEqualTo(firmA.getId());
            assertThat(r.getTarget()).isEqualTo(ImportTarget.CUSTOMERS);
            assertThat(r.getPromptVersion()).startsWith("import-parties-photo@");
        });
        // Firm B's same file is its own read.
        documentVision.read(photo, ImportTarget.CUSTOMERS, firmB.getId());
        verify(model, times(2)).read(any(), anyString(), anyString(), anyString(), anyInt(), any());
    }
}
