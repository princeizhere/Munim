package com.server.astra;

import com.server.ai.SpeechToText;
import com.server.ai.VisionModel;
import com.server.controller.VoiceController;
import com.server.service.BillPhotoReader;
import com.server.service.DuesPhotoReader;
import com.server.util.FileBytes;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * Security checklist 31 Oct 2026, item 18 (upload types): bill photos, dues photos and voice clips are
 * what their bytes say, as logos and profile photos already were. A file renamed or relabelled as a
 * photo or a recording is refused with plain words and never reaches the paid AI; a real one goes with
 * the type its bytes say, whatever the browser declared. Since the universal import (3 Nov 2026) a
 * bill or dues upload that isn't a photo goes to the universal reader, which also goes by the bytes:
 * a fake PDF named .jpg gets the PDF's refusal, an iPhone photo the HEIC one, and neither reaches a model.
 */
class UploadTypesByBytesTest extends R2TestBase {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};
    private static final byte[] PDF = "%PDF-1.7\n1 0 obj".getBytes(StandardCharsets.US_ASCII);
    /** An iPhone photo: an ISO media file of brand heic. */
    private static final byte[] HEIC = {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'h', 'e', 'i', 'c', 0, 0, 0, 0};
    private static final byte[] OGG = {'O', 'g', 'g', 'S', 0, 2, 0, 0};
    /** The universal reader's words for a PDF it can't open (PdfImportText.UNREADABLE). */
    private static final String PDF_UNREADABLE = "This PDF couldn't be read. Check that it opens, or save the list as"
            + " Excel or CSV and upload that.";

    @Autowired private BillPhotoReader billReaderBean;
    @Autowired private DuesPhotoReader duesReaderBean;
    @Autowired private VoiceController voiceBean;

    @Test
    void fileBytes_sayWhatAFileIs_whateverItsName() {
        assertThat(FileBytes.photo(PNG)).isEqualTo(FileBytes.Photo.PNG);
        assertThat(FileBytes.photo(JPEG)).isEqualTo(FileBytes.Photo.JPEG);
        assertThat(FileBytes.photo("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1))).isEqualTo(FileBytes.Photo.WEBP);
        assertThat(FileBytes.photo(PDF)).isNull();
        assertThat(FileBytes.photo(HEIC)).isNull();
        assertThat(FileBytes.photo("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8))).isNull();
        assertThat(FileBytes.photo("GIF89a".getBytes(StandardCharsets.US_ASCII))).isNull();
        assertThat(FileBytes.photo(new byte[]{(byte) 0xFF, (byte) 0xD8, 1})).as("a JPEG start without its first marker").isNull();
        assertThat(FileBytes.photo(new byte[0])).isNull();
        assertThat(FileBytes.photoRefusal(HEIC)).isEqualTo(FileBytes.HEIC_PHOTO);
        assertThat(FileBytes.photoRefusal(PDF)).isEqualTo(FileBytes.NOT_A_PHOTO);

        assertThat(FileBytes.audio(new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 1})).isEqualTo(FileBytes.Audio.WEBM);
        assertThat(FileBytes.audio(OGG)).isEqualTo(FileBytes.Audio.OGG);
        assertThat(FileBytes.audio("RIFF\0\0\0\0WAVEfmt ".getBytes(StandardCharsets.ISO_8859_1))).isEqualTo(FileBytes.Audio.WAV);
        assertThat(FileBytes.audio(new byte[]{0, 0, 0, 0x1C, 'f', 't', 'y', 'p', 'M', '4', 'A', ' ', 0})).isEqualTo(FileBytes.Audio.MP4);
        assertThat(FileBytes.audio("ID3\4\0".getBytes(StandardCharsets.ISO_8859_1))).isEqualTo(FileBytes.Audio.MP3);
        assertThat(FileBytes.audio(new byte[]{(byte) 0xFF, (byte) 0xFB, (byte) 0x90, 0})).isEqualTo(FileBytes.Audio.MP3);
        assertThat(FileBytes.audio(new byte[]{(byte) 0xFF, (byte) 0xF1, 0x50, (byte) 0x80})).as("AAC's ADTS").isNull();
        assertThat(FileBytes.audio(HEIC)).as("an iPhone photo isn't a recording").isNull();
        assertThat(FileBytes.audio(JPEG)).isNull();
        assertThat(FileBytes.audio(PNG)).isNull();
        assertThat(FileBytes.audio("RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1))).isNull();
        assertThat(FileBytes.audio(PDF)).isNull();
    }

    @Test
    void billPhoto_aRenamedFileIsRefused_andARealOneGoesWithTheTypeItsBytesSay() throws Exception {
        BillPhotoReader reader = AopTestUtils.getUltimateTargetObject(billReaderBean);
        Object realVision = ReflectionTestUtils.getField(reader, "vision");
        VisionModel vision = mock(VisionModel.class);
        when(vision.configured()).thenReturn(true);
        when(vision.read(any(), anyString(), anyString(), anyString(), anyInt(), any())).thenReturn("[]");
        try {
            ReflectionTestUtils.setField(reader, "vision", vision);

            // Not a photo by its bytes: the universal reader takes it as the (broken) PDF it is.
            MvcResult pdf = upload(owner, firmA, "/api/v1/bills/parse-image", "bill.jpg", "image/jpeg", PDF);
            assertStatus(pdf, 400);
            assertThat(body(pdf).path("error").asString()).isEqualTo(PDF_UNREADABLE);

            MvcResult heic = upload(owner, firmA, "/api/v1/bills/parse-image", "IMG_0001.jpg", "image/jpeg", HEIC);
            assertStatus(heic, 400);
            assertThat(body(heic).path("error").asString()).isEqualTo(FileBytes.HEIC_PHOTO);
            verify(vision, never()).read(any(), anyString(), anyString(), anyString(), anyInt(), any());

            // A real PNG the browser called a JPEG: read, as a PNG.
            assertStatus(upload(owner, firmA, "/api/v1/bills/parse-image", "bill.jpg", "image/jpeg", PNG), 200);
            verify(vision).read(eq(PNG), eq("image/png"), anyString(), anyString(), anyInt(), any());
        } finally {
            ReflectionTestUtils.setField(reader, "vision", realVision);
        }
    }

    @Test
    void duesPhotos_aRenamedFileIsRefusedForThatPhoto_andNeverReachesTheModel() throws Exception {
        DuesPhotoReader reader = AopTestUtils.getUltimateTargetObject(duesReaderBean);
        Object realVision = ReflectionTestUtils.getField(reader, "vision");
        VisionModel vision = mock(VisionModel.class);
        when(vision.configured()).thenReturn(true);
        when(vision.read(any(), anyString(), anyString(), anyString(), anyInt(), any())).thenReturn("[]");
        try {
            ReflectionTestUtils.setField(reader, "vision", vision);
            MvcResult r = mvc.perform(multipart("/api/v1/customers/opening-dues/read")
                    .file(new MockMultipartFile("photos", "page-1.jpg", "image/jpeg", PDF))
                    .file(new MockMultipartFile("photos", "page-2.png", "image/png", HEIC))
                    .file(new MockMultipartFile("photos", "page-3.webp", "image/webp", JPEG))
                    .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
            assertStatus(r, 200);
            assertThat(body(r).path("photos").get(0).path("error").asString()).as("a fake PDF: the universal reader's words")
                    .isEqualTo(PDF_UNREADABLE);
            assertThat(body(r).path("photos").get(0).path("lines").asInt()).isZero();
            assertThat(body(r).path("photos").get(1).path("lines").asInt()).isZero();
            assertThat(body(r).path("photos").get(1).path("error").asString()).isEqualTo(FileBytes.HEIC_PHOTO);
            // The real JPEG is read; the stand-in model finds no dues on it, which it says (13 Nov 2026).
            assertThat(body(r).path("photos").get(2).path("error").asString()).as("the real JPEG is read")
                    .startsWith("No dues were found in it");
            // Only the JPEG reached the model, as a JPEG (the browser said WebP).
            verify(vision, times(1)).read(any(), anyString(), anyString(), anyString(), anyInt(), any());
            verify(vision).read(eq(JPEG), eq("image/jpeg"), anyString(), anyString(), anyInt(), any());
        } finally {
            ReflectionTestUtils.setField(reader, "vision", realVision);
        }
    }

    @Test
    void voiceClip_aRenamedFileIsRefused_andTheProviderGetsANameFromTheBytes() throws Exception {
        VoiceController controller = AopTestUtils.getUltimateTargetObject(voiceBean);
        Object realSpeech = ReflectionTestUtils.getField(controller, "speechToText");
        SpeechToText speech = mock(SpeechToText.class);
        when(speech.transcribe(any(), anyString())).thenReturn("");
        try {
            ReflectionTestUtils.setField(controller, "speechToText", speech);

            MvcResult photo = clip("command.webm", "audio/webm", JPEG);
            assertStatus(photo, 400);
            assertThat(body(photo).path("error").asString()).isEqualTo(FileBytes.NOT_A_RECORDING);
            assertStatus(clip("command.webm", "audio/webm", PDF), 400);
            MvcResult empty = clip("command.webm", "audio/webm", new byte[0]);
            assertStatus(empty, 400);
            assertThat(body(empty).path("error").asString()).isEqualTo("The recording is empty.");
            verify(speech, never()).transcribe(any(), anyString());

            // An Ogg recording named and typed as something else: sent as what it is, never under the browser's name.
            assertStatus(clip("../../evil.exe", "application/octet-stream", OGG), 200);
            verify(speech).transcribe(OGG, "clip.ogg");
        } finally {
            ReflectionTestUtils.setField(controller, "speechToText", realSpeech);
        }
    }

    private MvcResult clip(String name, String type, byte[] bytes) throws Exception {
        return mvc.perform(multipart("/api/v1/voice/transcribe-and-parse")
                .file(new MockMultipartFile("audio", name, type, bytes))
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
    }
}
