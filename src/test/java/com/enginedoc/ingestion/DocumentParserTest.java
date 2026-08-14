package com.enginedoc.ingestion;

import com.enginedoc.dto.ParsedDocument.BlockType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class DocumentParserTest {

    private final DocumentParser parser = new DocumentParser();

    @Test
    @DisplayName("recognises markdown headings and assigns section paths")
    void parsesHeadings() {
        String md = "# Overview\nSome prose here.\n\n## Retry Policy\nFour attempts maximum.";
        var doc = parser.parse("file://x.md", md.getBytes(StandardCharsets.UTF_8), "x");

        long headings = doc.blocks().stream().filter(b -> b.type() == BlockType.HEADING).count();
        assertEquals(2, headings);

        var prose = doc.blocks().stream()
                .filter(b -> b.type() == BlockType.PARAGRAPH)
                .filter(b -> b.text().contains("Four attempts"))
                .findFirst().orElseThrow();
        assertEquals("Retry Policy", prose.sectionPath(),
                "prose must inherit the section it sits under");
    }

    @Test
    @DisplayName("groups consecutive pipe rows into a single table block")
    void parsesTables() {
        String md = "# Data\n\n| a | b |\n| 1 | 2 |\n| 3 | 4 |\n\nAfter the table.";
        var doc = parser.parse("file://x.md", md.getBytes(StandardCharsets.UTF_8), "x");

        var table = doc.blocks().stream()
                .filter(b -> b.type() == BlockType.TABLE)
                .findFirst().orElseThrow();
        assertTrue(table.text().contains("| 1 | 2 |"));
        assertTrue(table.text().contains("| 3 | 4 |"));
    }

    @Test
    @DisplayName("recognises numbered section headings")
    void parsesNumberedHeadings() {
        String md = "1 Overview\nProse follows.\n\n2.1 Retry Policy\nMore prose.";
        var doc = parser.parse("file://x.md", md.getBytes(StandardCharsets.UTF_8), "x");
        assertTrue(doc.blocks().stream()
                .anyMatch(b -> b.type() == BlockType.HEADING && b.text().contains("Retry Policy")));
    }

    @Test
    @DisplayName("content hash is stable for identical input")
    void hashIsDeterministic() {
        byte[] content = "# A\nsame".getBytes(StandardCharsets.UTF_8);
        var a = parser.parse("file://x.md", content, "x");
        var b = parser.parse("file://x.md", content, "x");
        assertEquals(a.contentHash(), b.contentHash());
    }

    @Test
    @DisplayName("list items are separate blocks")
    void parsesListItems() {
        String md = "# L\n- first item\n- second item";
        var doc = parser.parse("file://x.md", md.getBytes(StandardCharsets.UTF_8), "x");
        assertEquals(2, doc.blocks().stream().filter(b -> b.type() == BlockType.LIST_ITEM).count());
    }
}
