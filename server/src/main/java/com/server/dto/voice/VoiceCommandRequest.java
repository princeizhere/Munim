package com.server.dto.voice;

import com.server.service.CommandParserService;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.util.List;

/** A spoken command: a few items at a time (CommandParserService#MAX_COMMAND_CHARS). */
@Data
public class VoiceCommandRequest {

    @Size(max = CommandParserService.MAX_COMMAND_CHARS, message = "That's too long. Say a few items at a time.")
    private String text;

    @Size(max = 10, message = "Too many alternatives")
    private List<@Size(max = CommandParserService.MAX_COMMAND_CHARS, message = "That's too long. Say a few items at a time.") String> alternatives;
}
