package com.server.importing;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Phase 0 stand-ins (universal import contract, 3 Nov 2026), so the server starts and Task D's
 * orchestrator and Task E's screens can run before Tasks A, B and C land. Each is made only while no
 * real implementation is: a {@code @Component} implementing the interface (in {@code importing/read},
 * {@code map}, {@code rows} or {@code vision}) replaces it with no change here. Deleted on the
 * integration day. Not for production: they read only a plain UTF-8 CSV and a photo.
 */
@Configuration(proxyBeanMethods = false)
public class ImportingStubs {

    @Bean
    @ConditionalOnMissingBean(FileReader.class)
    FileReader stubFileReader() {
        return new StubFileReader();
    }

    @Bean
    @ConditionalOnMissingBean(RowInterpreter.class)
    RowInterpreter stubRowInterpreter() {
        return new StubRowInterpreter();
    }

    @Bean
    @ConditionalOnMissingBean(DocumentVision.class)
    DocumentVision stubDocumentVision() {
        return new StubDocumentVision();
    }

    /** Hex SHA-256 of bytes. */
    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A plain UTF-8 CSV (comma or tab, no quotes) as one table; a JPEG, PNG or WebP as a photo. */
    static final class StubFileReader implements FileReader {
        @Override
        public RawDocument read(byte[] bytes, String fileName, String contentType) {
            if (bytes == null || bytes.length == 0) throw new ImportFileException("This file is empty.");
            if (bytes.length > RawDocument.MAX_BYTES) throw new ImportFileException("Files up to 10 MB can be imported.");
            String sha = sha256(bytes);
            RawDocument.Format image = imageFormat(bytes);
            if (image != null) {
                String type = switch (image) {
                    case PNG -> "image/png";
                    case WEBP -> "image/webp";
                    default -> "image/jpeg";
                };
                return new RawDocument(fileName, sha, image, RawDocument.Kind.IMAGE, 1, List.of(), "",
                        List.of(new RawDocument.PageImage(1, bytes, type, 0, 0)), List.of());
            }
            if (bytes.length > 4 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F') {
                throw new ImportFileException("PDF import is being built. Use a CSV file for now.");
            }
            String text = new String(bytes, StandardCharsets.UTF_8).replace("﻿", "");
            List<List<String>> cells = new ArrayList<>();
            for (String line : text.split("\\r?\\n")) {
                if (line.isBlank()) continue;
                String sep = line.indexOf('\t') >= 0 ? "\t" : ",";
                List<String> row = new ArrayList<>();
                for (String cell : line.split(sep, -1)) row.add(cell.trim());
                cells.add(row);
            }
            return new RawDocument(fileName, sha, RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1,
                    List.of(RawTable.of(fileName, cells)), text, List.of(), List.of());
        }

        private static RawDocument.Format imageFormat(byte[] b) {
            if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return RawDocument.Format.JPEG;
            if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return RawDocument.Format.PNG;
            if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                    && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return RawDocument.Format.WEBP;
            return null;
        }
    }

    /** Each mapped cell as text; a row missing a required field is UNREAD. No checks, no filters. */
    static final class StubRowInterpreter implements RowInterpreter {
        @Override
        public Set<ImportTarget> targets() {
            return EnumSet.allOf(ImportTarget.class);
        }

        @Override
        public InterpretedRows rows(RawTable table, ColumnMapping mapping) {
            List<ImportRow> rows = new ArrayList<>();
            for (int r = mapping.firstRow(); r < mapping.endRow() && r < table.cells().size(); r++) {
                List<String> raw = table.cells().get(r);
                Map<String, Object> values = new LinkedHashMap<>();
                for (ColumnMapping.Column c : mapping.columns()) {
                    if (c.field() == null || c.index() >= raw.size() || raw.get(c.index()).isBlank()) continue;
                    if (mapping.target().field(c.field()).map(f -> f.role() == TargetField.Role.IGNORED).orElse(true)) continue;
                    values.put(c.field(), raw.get(c.index()));
                }
                rows.add(new ImportRow(r, table.page(), status(mapping.target(), values), values, raw, List.of(), null));
            }
            return new InterpretedRows(rows, null, List.of());
        }

        @Override
        public ImportRow fix(ImportTarget target, ImportRow row, Map<String, String> typed) {
            Map<String, Object> values = new LinkedHashMap<>(row.values());
            typed.forEach((k, v) -> {
                if (target.field(k).isPresent() && !v.isBlank()) values.put(k, v.trim());
            });
            return new ImportRow(row.row(), row.page(), status(target, values), values, row.raw(), row.notes(), row.match());
        }

        private static ImportRow.Status status(ImportTarget target, Map<String, Object> values) {
            return target.requiredFields().stream().allMatch(f -> values.containsKey(f.key())) ? ImportRow.Status.OK : ImportRow.Status.UNREAD;
        }
    }

    /** No vision: pictures are refused as when no model is set up. */
    static final class StubDocumentVision implements DocumentVision {
        @Override
        public boolean configured() {
            return false;
        }

        @Override
        public VisionRead read(RawDocument doc, ImportTarget target, long shopId) {
            throw new ImportFileException(DocumentVision.NOT_SET_UP);
        }
    }
}
