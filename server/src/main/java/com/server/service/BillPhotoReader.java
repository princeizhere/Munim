package com.server.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import com.server.ai.AnswerSchema;
import com.server.ai.VisionModel;
import com.server.exception.BadRequestException;
import com.server.service.SarvamLlmParserService.ParsedItem;
import com.server.util.Amounts;
import com.server.util.FileBytes;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Extracts the line items from a photograph of a paper bill / receipt, with the vision model that
 * reads photos ({@link VisionModel}: AI_PROVIDER's) and its own prompt
 * (prompts/bill-image-prompt.txt) and answer shape (prompts/bill-image-schema.json).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class BillPhotoReader {

    private final VisionModel vision;

    @Value("${sarvam.vision.max.tokens:1024}")
    private int maxTokens;

    @Value("${sarvam.vision.prompt.path:classpath:prompts/bill-image-prompt.txt}")
    private Resource promptResource;

    private String systemPrompt;

    @PostConstruct
    public void init() {
        try {
            systemPrompt = promptResource.getContentAsString(StandardCharsets.UTF_8);
            log.info("[BillImageParser] Loaded system prompt ({} chars)", systemPrompt.length());
        } catch (Exception e) {
            log.error("[BillImageParser] Failed to load prompt file: {}", e.getMessage());
            systemPrompt = "";
        }
    }

    public List<ParsedItem> parse(MultipartFile file) throws Exception {
        if (!vision.configured()) {
            throw new BadRequestException(VisionModel.NOT_SET_UP);
        }
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Empty file");
        }

        // What the photo is comes from its bytes, never the type the browser declared.
        byte[] bytes = file.getBytes();
        FileBytes.Photo photo = FileBytes.photo(bytes);
        if (photo == null) {
            throw new BadRequestException(FileBytes.photoRefusal(bytes));
        }

        String content = vision.read(bytes, photo.type, systemPrompt,
                "Extract every product line item from this bill. Return only the JSON array.", maxTokens,
                AnswerSchema.BILL_PHOTO);

        List<ParsedItem> items;
        try {
            // The bare array or {"items": [...]}, as the voice parser reads it.
            items = SarvamLlmParserService.items(content);
        } catch (Exception parseErr) {
            log.error("[BillImageParser] Failed to parse JSON from model: {}", parseErr.getMessage());
            throw new RuntimeException("Could not parse the bill image. The model returned an invalid response.");
        }
        netOfDiscount(content, items);
        return items;
    }

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /**
     * A discounted line's price as paid for one unit: the prompt asks for the rate as printed, before
     * the discount (so the universal import can check qty × rate less the discount against the
     * amount), but a bill line made from a photo is recorded at what one unit cost. So with a
     * discount on the line, the price is the amount ÷ the quantity (or the rate less the discount
     * when no amount was read). Lines without a discount are as the model read them.
     */
    static void netOfDiscount(String content, List<ParsedItem> items) {
        ArrayNode lines;
        try {
            lines = AnswerSchema.BILL_PHOTO.read(content);
        } catch (IllegalArgumentException e) {
            return;
        }
        if (lines.size() != items.size()) return; // lines can't be paired up: left as read
        for (int i = 0; i < items.size(); i++) {
            ParsedItem item = items.get(i);
            BigDecimal discount = number(lines.get(i).get("discount_percent"));
            if (discount == null || discount.signum() <= 0 || discount.compareTo(HUNDRED) >= 0) continue;
            BigDecimal amount = number(lines.get(i).get("amount"));
            BigDecimal qty = item.getQuantity();
            if (amount != null && amount.signum() > 0 && qty != null && qty.signum() > 0) {
                item.setPrice(amount.divide(qty, 2, RoundingMode.HALF_UP));
            } else if (item.getPrice() != null) {
                item.setPrice(item.getPrice().multiply(HUNDRED.subtract(discount)).divide(HUNDRED, 2, RoundingMode.HALF_UP));
            }
            item.tidyPrice();
        }
    }

    /** A model's number, within {@link Amounts#withinModelBounds}; null otherwise. */
    private static BigDecimal number(JsonNode v) {
        if (v == null || !v.isNumber()) return null;
        if ((v.isDouble() || v.isFloat()) && !Double.isFinite(v.doubleValue())) return null; // "1e600000000"
        BigDecimal n = v.decimalValue();
        return Amounts.withinModelBounds(n) ? n : null;
    }
}
