package com.server.ai;

import com.server.service.SarvamLlmParserService.ParsedItem;

import java.util.List;

/**
 * Reads the products, quantities and prices of a spoken order with a chat model. Every provider
 * sends the same prompt (prompts/voice-parser-prompt.txt, plus the shop's catalogue shortlist) and
 * reads the answer the same way (SarvamLlmParserService#catalogSection and #items).
 */
public interface VoiceLlm {

    /** Throws when the model can't be used or answers nonsense; the voice socket then falls back to the regex parser. */
    List<ParsedItem> parse(String transcript, Long shopId) throws Exception;
}
