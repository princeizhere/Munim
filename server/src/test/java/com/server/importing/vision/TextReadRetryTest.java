package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.TextModel;
import com.server.ai.VisionModel;
import com.server.importing.ImportFileException;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.RawTable;
import com.server.importing.VisionRead;
import com.server.repository.AiReadRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The AI text read's batches under a failing or busy provider: a batch lost on the way (dropped
 * connection, timeout, 502/503/504) is tried again, a 4xx or a wrong answer isn't, and every read
 * running shares the provider's calls-at-once.
 */
class TextReadRetryTest {

    private final TextModel model = mock(TextModel.class);
    private final AiReadRepository reads = mock(AiReadRepository.class);
    private final AiUsage usage = mock(AiUsage.class);
    private VisionDocuments vision;

    @BeforeEach
    void setUp() throws Exception {
        when(model.configured()).thenReturn(true);
        when(model.importModel()).thenReturn("stub");
        when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenReturn(Optional.empty());
        vision = documents();
    }

    /** 100 rows a call, 4 calls at once unless the model says its own. */
    private VisionDocuments documents() {
        VisionDocuments v = new VisionDocuments(mock(VisionModel.class), reads, usage, 12000, 5, model, 100, 4, 16000, 5000);
        v.busyBackoffMs = new long[]{1, 1};
        return v;
    }

    /** A products CSV of {@code n} rows: Item N, MRP 100+N, Rate 80+N, Qty N. */
    private static RawDocument csv(int n, String sha) {
        List<List<String>> cells = new ArrayList<>();
        cells.add(List.of("Item", "M.R.P.", "Rate", "Qty"));
        for (int i = 1; i <= n; i++) cells.add(List.of("Item " + i, "₹ " + (100 + i) + ".00", (80 + i) + "/-", String.valueOf(i)));
        return new RawDocument("p.csv", sha, RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1,
                List.of(RawTable.of("p.csv", cells)), "", List.of(), List.of());
    }

    /** Each "Item N" line of the batch read back whole. */
    private static String answer(String user) {
        Matcher m = Pattern.compile("Item (\\d+) \\| ").matcher(user);
        StringBuilder rows = new StringBuilder();
        while (m.find()) {
            int i = Integer.parseInt(m.group(1));
            if (!rows.isEmpty()) rows.append(',');
            rows.append("{\"name\":\"Item ").append(i).append("\",\"mrp\":").append(100 + i).append(",\"sale_price\":")
                    .append(80 + i).append(",\"qty\":").append(i).append('}');
        }
        return "{\"rows\":[" + rows + "],\"doc_kind\":\"price_list\",\"headings_seen\":[\"Item\",\"M.R.P.\",\"Rate\",\"Qty\"]}";
    }

    @Test
    void aBatchLostOnTheWayIsTriedAgainAndEveryRowIsRead() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 1) throw new IOException("Connection reset");
            return answer(inv.getArgument(1));
        });
        VisionRead read = vision.readText(csv(250, "sha-io"), ImportTarget.PRODUCTS, 1L);

        assertThat(read.table().cells()).hasSize(250);
        assertThat(calls.get()).isEqualTo(4); // 3 batches, one tried again
    }

    @Test
    void aTimeoutAndA503AreTriedAgainToo() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            int n = calls.incrementAndGet();
            if (n == 1) throw new HttpTimeoutException("request timed out");
            if (n == 2) throw new RuntimeException("Sarvam API returned 503");
            return answer(inv.getArgument(1));
        });
        VisionRead read = vision.readText(csv(250, "sha-503"), ImportTarget.PRODUCTS, 1L);

        assertThat(read.table().cells()).hasSize(250);
        assertThat(calls.get()).isEqualTo(5);
    }

    @Test
    void aNetworkErrorThreeTimesFailsTheRead() throws Exception {
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenThrow(new IOException("Connection reset"));
        assertThatThrownBy(() -> vision.readText(csv(1, "sha-down"), ImportTarget.PRODUCTS, 1L))
                .isInstanceOf(ImportFileException.class);
        verify(model, times(3)).importChat(anyString(), anyString(), anyInt(), any(), any());
    }

    @Test
    void aBadRequestAnAuthErrorOrAWrongAnswerIsNotTriedAgain() throws Exception {
        for (Exception refused : List.of(new RuntimeException("OpenAI API returned 400"),
                new RuntimeException("Sarvam API returned 401"), new RuntimeException("OpenAI API returned 403"),
                new RuntimeException("Sarvam API returned 500"), new IllegalStateException("Sarvam API key not configured"),
                new IllegalStateException("Sarvam's answer wasn't the JSON asked for"),
                new RuntimeException("OpenAI refused to answer"))) {
            reset(model);
            when(model.configured()).thenReturn(true);
            when(model.importModel()).thenReturn("stub");
            when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenThrow(refused);
            assertThatThrownBy(() -> vision.readText(csv(1, "sha-" + refused.getMessage()), ImportTarget.PRODUCTS, 1L))
                    .as(refused.getMessage()).isInstanceOf(ImportFileException.class);
            verify(model, times(1)).importChat(anyString(), anyString(), anyInt(), any(), any());
            clearInvocations(model);
        }
    }

    @Test
    void twoReadsAtOnceShareTheProvidersCallsAtOnce() throws Exception {
        when(model.importCallsAtOnce()).thenReturn(3);
        VisionDocuments shared = documents();
        AtomicInteger now = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            calls.incrementAndGet();
            most.accumulateAndGet(now.incrementAndGet(), Math::max);
            try {
                Thread.sleep(30);
                return answer(inv.getArgument(1));
            } finally {
                now.decrementAndGet();
            }
        });
        ExecutorService two = Executors.newFixedThreadPool(2);
        try {
            Future<VisionRead> first = two.submit(() -> shared.readText(csv(1000, "sha-a"), ImportTarget.PRODUCTS, 1L));
            Future<VisionRead> second = two.submit(() -> shared.readText(csv(1000, "sha-b"), ImportTarget.PRODUCTS, 2L));
            assertThat(first.get(30, TimeUnit.SECONDS).table().cells()).hasSize(1000);
            assertThat(second.get(30, TimeUnit.SECONDS).table().cells()).hasSize(1000);
        } finally {
            two.shutdownNow();
        }
        assertThat(calls.get()).isEqualTo(20); // 10 batches each
        assertThat(most.get()).isLessThanOrEqualTo(3).isGreaterThan(1);
    }

    @Test
    void aPhotoPageThatTimesOut_isReadOnce_andSaysTakeItInTwoPhotos() throws Exception {
        // 14 Nov 2026: a sideways 22-line bill timed out; three 5-minute tries would pass the page's 10-minute wait.
        VisionModel photos = mock(VisionModel.class);
        when(photos.configured()).thenReturn(true);
        when(photos.read(any(), anyString(), anyString(), anyString(), anyInt(), any()))
                .thenThrow(new HttpTimeoutException("request timed out"));
        VisionDocuments v = new VisionDocuments(photos, reads, usage, 12000, 5, model, 100, 4, 16000, 5000);
        v.busyBackoffMs = new long[]{1, 1};
        RawDocument photo = new RawDocument("bill.jpg", "timeout-sha", RawDocument.Format.JPEG, RawDocument.Kind.IMAGE, 1,
                List.of(), "", List.of(new RawDocument.PageImage(1, new byte[]{1, 2, 3}, "image/jpeg", 1000, 800)), List.of());

        assertThatThrownBy(() -> v.read(photo, ImportTarget.PURCHASE_LINES, 7L))
                .isInstanceOf(ImportFileException.class)
                .hasMessage("This page took too long to read. Take it in two photos, or upright, and try again.");
        verify(photos, times(1)).read(any(), anyString(), anyString(), anyString(), anyInt(), any());
    }
}
