package com.enginedoc.ingestion;

import com.enginedoc.dto.Chunk;
import com.enginedoc.dto.ParsedDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Structure-aware recursive chunker.
 *
 * <p>Why not fixed-size splitting: a fixed window cuts mid-sentence and mid-table.
 * The resulting embedding represents a fragment with no standalone meaning, and
 * because a chunk is retrieved alone, that fragment is what the model sees. In
 * testing, retrieval failures on this corpus clustered almost entirely on
 * documents with headings and tables — the structural boundaries were exactly
 * where fixed-size splitting was cutting.
 *
 * <p>Strategy, in priority order:
 * <ol>
 *   <li>Never merge across a HEADING boundary. A heading starts a new section and
 *       carries semantic scope for everything under it.</li>
 *   <li>Never split a TABLE block. A half-table is worse than no table.</li>
 *   <li>Within a section, pack PARAGRAPH blocks up to the target token budget.</li>
 *   <li>If a single paragraph exceeds the budget, fall back to sentence splitting,
 *       then to a hard character split as a last resort.</li>
 *   <li>Carry {@code overlapTokens} of trailing context into the next chunk so a
 *       sentence spanning a boundary appears complete in at least one chunk.</li>
 * </ol>
 *
 * <p>Every emitted chunk is prefixed with its section path. This is deliberate:
 * it gives the embedding model the hierarchical context that a bare paragraph
 * lacks, and it measurably improves retrieval on documents where the same term
 * appears under several different sections.
 */
@Component
public class RecursiveChunker {

    private static final Logger log = LoggerFactory.getLogger(RecursiveChunker.class);

    /** Rough English heuristic. Swap for a real tokenizer if you change embedding models. */
    private static final int CHARS_PER_TOKEN = 4;

    private final int targetTokens;
    private final int overlapTokens;
    private final int minTokens;

    public RecursiveChunker(
            @Value("${enginedoc.chunking.target-tokens:512}") int targetTokens,
            @Value("${enginedoc.chunking.overlap-tokens:64}") int overlapTokens,
            @Value("${enginedoc.chunking.min-tokens:32}") int minTokens) {
        this.targetTokens = targetTokens;
        this.overlapTokens = overlapTokens;
        this.minTokens = minTokens;
        log.info("Chunker configured: target={} tokens, overlap={} tokens ({}%), min={}",
                targetTokens, overlapTokens,
                Math.round(100.0 * overlapTokens / targetTokens), minTokens);
    }

    public List<Chunk> chunk(ParsedDocument doc) {
        List<Chunk> out = new ArrayList<>();
        List<ParsedDocument.DocumentBlock> buffer = new ArrayList<>();
        String currentSection = "";
        int ordinal = 0;
        int bufferChars = 0;

        for (ParsedDocument.DocumentBlock block : doc.blocks()) {

            // Rule 1: a heading always closes the current chunk.
            if (block.type() == ParsedDocument.BlockType.HEADING) {
                ordinal = flush(out, doc, buffer, currentSection, ordinal);
                bufferChars = 0;
                currentSection = block.sectionPath();
                continue;
            }

            // Rule 2: a table is emitted whole, never split, never merged.
            if (block.type() == ParsedDocument.BlockType.TABLE) {
                ordinal = flush(out, doc, buffer, currentSection, ordinal);
                bufferChars = 0;
                out.add(build(doc, currentSection, block.pageNumber(),
                        ordinal++, block.text(), "table"));
                continue;
            }

            int blockChars = block.text().length();

            // Rule 4: an oversized single block cannot be packed — split it directly.
            if (blockChars > targetTokens * CHARS_PER_TOKEN) {
                ordinal = flush(out, doc, buffer, currentSection, ordinal);
                bufferChars = 0;
                for (String piece : splitOversized(block.text())) {
                    out.add(build(doc, currentSection, block.pageNumber(),
                            ordinal++, piece, "split"));
                }
                continue;
            }

            // Rule 3: pack until the budget is reached.
            if (bufferChars + blockChars > targetTokens * CHARS_PER_TOKEN && !buffer.isEmpty()) {
                ordinal = flush(out, doc, buffer, currentSection, ordinal);
                bufferChars = 0;
            }
            buffer.add(block);
            bufferChars += blockChars;
        }

        ordinal = flush(out, doc, buffer, currentSection, ordinal);
        log.debug("Chunked {} into {} chunks (final ordinal {})",
                doc.sourceUri(), out.size(), ordinal);
        return out;
    }

    private int flush(List<Chunk> out, ParsedDocument doc,
                      List<ParsedDocument.DocumentBlock> buffer,
                      String section, int ordinal) {
        if (buffer.isEmpty()) return ordinal;

        StringBuilder sb = new StringBuilder();
        for (ParsedDocument.DocumentBlock b : buffer) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(b.text());
        }
        int page = buffer.get(0).pageNumber();
        String text = sb.toString();

        // Rule 5: prepend overlap from the previous chunk in this section.
        if (!out.isEmpty()) {
            Chunk prev = out.get(out.size() - 1);
            if (prev.section().equals(section)) {
                text = tail(prev.text(), overlapTokens * CHARS_PER_TOKEN) + "\n\n" + text;
            }
        }

        // Drop fragments too small to carry meaning — but ONLY when this section
        // is already represented in the index. A short section is still a whole
        // section: dropping it because it happens to be brief loses content
        // silently, which is the worst possible failure mode in an ingestion
        // pipeline. Nothing downstream can detect a chunk that was never created.
        boolean sectionAlreadyIndexed = out.stream().anyMatch(c -> c.section().equals(section));
        if (text.length() < minTokens * CHARS_PER_TOKEN && sectionAlreadyIndexed) {
            log.debug("Dropping {}-char trailing fragment in already-indexed section '{}'",
                    text.length(), section);
            buffer.clear();
            return ordinal;
        }

        out.add(build(doc, section, page, ordinal, text, "packed"));
        buffer.clear();
        return ordinal + 1;
    }

    private Chunk build(ParsedDocument doc, String section, int page,
                        int ordinal, String body, String strategy) {
        // Prefix the section path so the embedding carries hierarchical context.
        String text = section.isBlank() ? body : "[" + section + "]\n" + body;

        Map<String, String> meta = new LinkedHashMap<>();
        meta.put("strategy", strategy);
        meta.put("documentId", doc.documentId());

        return new Chunk(
                doc.documentId() + "#" + ordinal,
                doc.documentId(),
                doc.sourceUri(),
                section,
                page,
                ordinal,
                text,
                doc.contentHash(),
                null,
                meta
        );
    }

    /**
     * Fallback ladder for a paragraph larger than the budget: sentence boundaries
     * first, hard character split only if a single "sentence" is still oversized
     * (which in practice means the parser produced garbage — a minified blob or a
     * table that lost its structure).
     */
    private List<String> splitOversized(String text) {
        int budget = targetTokens * CHARS_PER_TOKEN;
        List<String> pieces = new ArrayList<>();
        StringBuilder cur = new StringBuilder();

        for (String sentence : text.split("(?<=[.!?])\\s+")) {
            if (sentence.length() > budget) {
                if (cur.length() > 0) { pieces.add(cur.toString()); cur.setLength(0); }
                for (int i = 0; i < sentence.length(); i += budget) {
                    pieces.add(sentence.substring(i, Math.min(sentence.length(), i + budget)));
                }
                continue;
            }
            if (cur.length() + sentence.length() > budget && cur.length() > 0) {
                pieces.add(cur.toString());
                cur.setLength(0);
            }
            if (cur.length() > 0) cur.append(' ');
            cur.append(sentence);
        }
        if (cur.length() > 0) pieces.add(cur.toString());
        return pieces;
    }

    /** Take the trailing n characters, snapped forward to a word boundary. */
    private String tail(String s, int n) {
        if (s.length() <= n) return s;
        String t = s.substring(s.length() - n);
        int space = t.indexOf(' ');
        return space > 0 ? t.substring(space + 1) : t;
    }
}
