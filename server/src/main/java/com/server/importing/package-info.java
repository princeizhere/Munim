/**
 * Universal import (plan: docs/reports/universal-import-plan.md; contract:
 * docs/reports/universal-import-contract.md). One pipeline for every import button and photo flow:
 * <pre>
 * file → Stage 1 {@link com.server.importing.FileReader} → {@link com.server.importing.RawDocument}
 *          TALLY_XML → the exact Tally reader (ImportService)
 *          TEXT, IMAGE, SCANNED → the AI, {@link com.server.importing.DocumentVision} → {@link com.server.importing.VisionRead}
 *        → Stage 4 {@link com.server.importing.RowInterpreter} → {@link com.server.importing.ImportRow}s
 *        → Stage 5 {@link com.server.importing.ReadResult} (preview) → /start → the existing savers in ImportJobs
 * </pre>
 * This package holds only the contract (Phase 0): types, interfaces and {@link
 * com.server.importing.ImportingStubs}. Each stage lives in its own sub-package, owned by one task:
 * {@code read} (A), {@code rows} and {@code vision} (C); the orchestrator and API are
 * Task D's ({@code service/UniversalImportService}, {@code controller/ImportController}).
 */
package com.server.importing;
