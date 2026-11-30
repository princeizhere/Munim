package com.server.controller;

import com.server.ai.AiUsage;
import com.server.ai.SpeechToText;
import com.server.dto.voice.VoiceCommandRequest;
import com.server.dto.voice.VoiceCommandResponse;
import com.server.exception.BadRequestException;
import com.server.security.UserPrincipal;
import com.server.service.CommandParserService;
import com.server.util.FileBytes;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/v1/voice")
@RequiredArgsConstructor
public class VoiceController {

    private final CommandParserService commandParserService;
    /** Sarvam's or OpenAI's, by the voice job's provider (AI_VOICE_PROVIDER, else AI_PROVIDER). */
    private final SpeechToText speechToText;
    /** How many paid calls run at once. */
    private final AiUsage usage;

    @PostMapping("/parse-command")
    public ResponseEntity<List<VoiceCommandResponse>> parseCommand(
            @Valid @RequestBody VoiceCommandRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        List<VoiceCommandResponse> responses = commandParserService.parseCommandWithAlternatives(
                request.getText(), request.getAlternatives(), principal.getShopId());

        return ResponseEntity.ok(responses);
    }

    /**
     * One recorded clip. What it is comes from its bytes (util/FileBytes), never the type or name the
     * browser sent: anything else is refused before a paid call, and the provider is sent a name made
     * from what it is.
     */
    @PostMapping(value = "/transcribe-and-parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<List<VoiceCommandResponse>> transcribeAndParse(
            @RequestParam("audio") MultipartFile audio,
            @AuthenticationPrincipal UserPrincipal principal) throws IOException {

        byte[] clip = audio.getBytes();
        FileBytes.Audio kind = FileBytes.audio(clip);
        if (kind == null) {
            throw new BadRequestException(clip.length == 0 ? "The recording is empty." : FileBytes.NOT_A_RECORDING);
        }
        String transcript = usage.call(() -> speechToText.transcribe(clip, "clip." + kind.extension));

        if (transcript == null || transcript.isBlank()) {
            return ResponseEntity.ok(List.of(VoiceCommandResponse.builder()
                    .action("UNKNOWN").originalText("").matched(false)
                    .message("Could not transcribe audio").build()));
        }

        List<VoiceCommandResponse> responses = commandParserService.parseCommandWithAlternatives(
                transcript, null, principal.getShopId());

        return ResponseEntity.ok(responses);
    }
}
