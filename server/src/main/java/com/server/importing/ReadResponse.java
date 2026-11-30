package com.server.importing;

import java.util.UUID;

/**
 * The answer of {@code POST /api/v1/imports/read?target=}: the upload kept for 30 minutes
 * ({@code import_uploads}, this firm only), its first preview, and the import or purchase it matches
 * when it looks already imported (null when not).
 */
public record ReadResponse(UUID uploadId, ReadResult preview, AlreadyImported alreadyImported) {}
