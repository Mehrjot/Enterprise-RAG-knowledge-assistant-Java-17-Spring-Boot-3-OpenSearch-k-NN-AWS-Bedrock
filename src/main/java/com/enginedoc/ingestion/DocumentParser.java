package com.enginedoc.ingestion;

import com.enginedoc.dto.ParsedDocument;
import com.enginedoc.dto.ParsedDocument.BlockType;
import com.enginedoc.dto.ParsedDocument.DocumentBlock;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns raw bytes into structural blocks.
 *
 * <p>The parser's job is to recover document structure, because structure is what
 * the chunker needs to avoid cutting in the wrong places. Failures here are
 * silent and poison everything downstream — a PDF table that parses into
 * scrambled text produces chunks that look fine and retrieve badly, with nothing
 * in the logs to say so. That is why block type is explicit rather than inferred
 * later.
 */
@Component
public class DocumentParser {

    private static final Logger log = LoggerFactory.getLogger(DocumentParser.class);

    private static final Pattern MD_HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern NUMBERED_HEADING = Pattern.compile("^(\\d+(\\.\\d+)*)\\s+([A-Z].{0,80})$");
    private static final Pattern LIST_ITEM = Pattern.compile("^\\s*([-*•]|\\d+[.)])\\s+.*$");
    private static final Pattern TABLE_ROW = Pattern.compile("^\\s*\\|.*\\|\\s*$");

    public ParsedDocument parse(String sourceUri, byte[] content, String documentId) {
        String text = sourceUri.toLowerCase().endsWith(".pdf")
                ? extractPdf(content)
                : new String(content, java.nio.charset.StandardCharsets.UTF_8);

        String hash = CachingEmbeddingService.sha256(text);
        List<DocumentBlock> blocks = toBlocks(text);
        log.info("Parsed {} — {} blocks ({} headings, {} tables)",
                sourceUri, blocks.size(),
                blocks.stream().filter(b -> b.type() == BlockType.HEADING).count(),
                blocks.stream().filter(b -> b.type() == BlockType.TABLE).count());
        return new ParsedDocument(documentId, sourceUri, hash, blocks);
    }

    private String extractPdf(byte[] content) {
        try (PDDocument doc = Loader.loadPDF(content)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        } catch (Exception e) {
            throw new ParseException("PDF extraction failed", e);
        }
    }

    private List<DocumentBlock> toBlocks(String text) {
        List<DocumentBlock> blocks = new ArrayList<>();
        String sectionPath = "";
        StringBuilder paragraph = new StringBuilder();
        StringBuilder table = new StringBuilder();
        int page = 1;

        for (String rawLine : text.split("\\R")) {
            String line = rawLine.strip();

            if (line.contains("\f")) page++;

            // Table rows accumulate until the run ends — a table is never split.
            if (TABLE_ROW.matcher(line).matches()) {
                flushParagraph(blocks, paragraph, sectionPath, page);
                if (table.length() > 0) table.append('\n');
                table.append(line);
                continue;
            }
            if (table.length() > 0) {
                blocks.add(new DocumentBlock(BlockType.TABLE, table.toString(), sectionPath, page));
                table.setLength(0);
            }

            if (line.isEmpty()) {
                flushParagraph(blocks, paragraph, sectionPath, page);
                continue;
            }

            var md = MD_HEADING.matcher(line);
            var numbered = NUMBERED_HEADING.matcher(line);
            if (md.matches()) {
                flushParagraph(blocks, paragraph, sectionPath, page);
                sectionPath = md.group(2).strip();
                blocks.add(new DocumentBlock(BlockType.HEADING, sectionPath, sectionPath, page));
                continue;
            }
            if (numbered.matches()) {
                flushParagraph(blocks, paragraph, sectionPath, page);
                sectionPath = numbered.group(1) + " " + numbered.group(3).strip();
                blocks.add(new DocumentBlock(BlockType.HEADING, sectionPath, sectionPath, page));
                continue;
            }
            if (LIST_ITEM.matcher(line).matches()) {
                flushParagraph(blocks, paragraph, sectionPath, page);
                blocks.add(new DocumentBlock(BlockType.LIST_ITEM, line, sectionPath, page));
                continue;
            }

            if (paragraph.length() > 0) paragraph.append(' ');
            paragraph.append(line);
        }

        flushParagraph(blocks, paragraph, sectionPath, page);
        if (table.length() > 0) {
            blocks.add(new DocumentBlock(BlockType.TABLE, table.toString(), sectionPath, page));
        }
        return blocks;
    }

    private void flushParagraph(List<DocumentBlock> blocks, StringBuilder buf, String section, int page) {
        if (buf.length() == 0) return;
        blocks.add(new DocumentBlock(BlockType.PARAGRAPH, buf.toString(), section, page));
        buf.setLength(0);
    }

    public static class ParseException extends RuntimeException {
        public ParseException(String m, Throwable c) { super(m, c); }
    }
}
