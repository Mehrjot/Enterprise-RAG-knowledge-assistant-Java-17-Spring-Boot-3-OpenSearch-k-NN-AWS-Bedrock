package com.enginedoc.ingestion;

import com.enginedoc.dto.Chunk;
import com.enginedoc.dto.ParsedDocument;
import com.enginedoc.dto.ParsedDocument.BlockType;
import com.enginedoc.dto.ParsedDocument.DocumentBlock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RecursiveChunkerTest {

    private final RecursiveChunker chunker = new RecursiveChunker(128, 16, 8);

    private ParsedDocument doc(List<DocumentBlock> blocks) {
        return new ParsedDocument("doc1", "file://doc1.md", "hash1", blocks);
    }

    @Test
    @DisplayName("a heading always closes the current chunk")
    void headingsCloseChunks() {
        var blocks = List.of(
                new DocumentBlock(BlockType.HEADING, "Section A", "Section A", 1),
                new DocumentBlock(BlockType.PARAGRAPH, "Alpha content here.", "Section A", 1),
                new DocumentBlock(BlockType.HEADING, "Section B", "Section B", 1),
                new DocumentBlock(BlockType.PARAGRAPH, "Beta content here.", "Section B", 1));

        List<Chunk> chunks = chunker.chunk(doc(blocks));

        assertEquals(2, chunks.size(), "each section should produce its own chunk");
        assertEquals("Section A", chunks.get(0).section());
        assertEquals("Section B", chunks.get(1).section());
        assertTrue(chunks.get(0).text().contains("Alpha"));
        assertFalse(chunks.get(0).text().contains("Beta"),
                "content must not bleed across a heading boundary");
    }

    @Test
    @DisplayName("a table is emitted whole and never split")
    void tablesAreNeverSplit() {
        String table = "| a | b |\n| 1 | 2 |\n| 3 | 4 |";
        var blocks = List.of(
                new DocumentBlock(BlockType.HEADING, "Data", "Data", 1),
                new DocumentBlock(BlockType.TABLE, table, "Data", 1));

        List<Chunk> chunks = chunker.chunk(doc(blocks));

        Chunk tableChunk = chunks.stream()
                .filter(c -> c.metadata().get("strategy").equals("table"))
                .findFirst().orElseThrow();
        assertTrue(tableChunk.text().contains("| 1 | 2 |"));
        assertTrue(tableChunk.text().contains("| 3 | 4 |"),
                "every row must survive in the same chunk");
    }

    @Test
    @DisplayName("consecutive chunks in a section share overlapping context")
    void overlapCarriesContext() {
        List<DocumentBlock> blocks = new ArrayList<>();
        blocks.add(new DocumentBlock(BlockType.HEADING, "Long", "Long", 1));
        for (int i = 0; i < 12; i++) {
            blocks.add(new DocumentBlock(BlockType.PARAGRAPH,
                    "Paragraph number " + i + " with enough words to force packing to spill over. ",
                    "Long", 1));
        }

        List<Chunk> chunks = chunker.chunk(doc(blocks));

        assertTrue(chunks.size() > 1, "content should span multiple chunks");
        String first = chunks.get(0).text();
        String second = chunks.get(1).text();
        String tailOfFirst = first.substring(Math.max(0, first.length() - 20));
        assertTrue(second.contains(tailOfFirst.strip().split("\\s+")[0]),
                "second chunk should begin with overlap from the first");
    }

    @Test
    @DisplayName("an oversized paragraph splits on sentence boundaries")
    void oversizedParagraphSplitsOnSentences() {
        String big = "This is a sentence. ".repeat(80);
        var blocks = List.of(
                new DocumentBlock(BlockType.HEADING, "Big", "Big", 1),
                new DocumentBlock(BlockType.PARAGRAPH, big, "Big", 1));

        List<Chunk> chunks = chunker.chunk(doc(blocks));

        assertTrue(chunks.size() > 1, "oversized block must be split");
        chunks.stream()
              .filter(c -> "split".equals(c.metadata().get("strategy")))
              .forEach(c -> assertTrue(c.tokenEstimate() <= 200,
                      "no split piece should greatly exceed the budget"));
    }

    @Test
    @DisplayName("every chunk carries its section path as embedding context")
    void chunksCarrySectionContext() {
        var blocks = List.of(
                new DocumentBlock(BlockType.HEADING, "Retry Policy", "Retry Policy", 3),
                new DocumentBlock(BlockType.PARAGRAPH, "Maximum four attempts.", "Retry Policy", 3));

        List<Chunk> chunks = chunker.chunk(doc(blocks));

        assertTrue(chunks.get(0).text().startsWith("[Retry Policy]"),
                "section path must prefix the text so the embedding carries hierarchy");
        assertEquals(3, chunks.get(0).pageNumber());
    }

    @Test
    @DisplayName("an empty document yields no chunks rather than throwing")
    void emptyDocumentIsSafe() {
        assertTrue(chunker.chunk(doc(List.of())).isEmpty());
    }
}
