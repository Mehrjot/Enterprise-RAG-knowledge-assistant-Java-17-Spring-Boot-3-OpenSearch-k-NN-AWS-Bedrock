package com.enginedoc.dto;

import java.util.List;

public record ParsedDocument(
        String documentId,
        String sourceUri,
        String contentHash,
        List<DocumentBlock> blocks
) {
    /** A structural unit from the parser: a heading, paragraph, table or list item. */
    public record DocumentBlock(
            BlockType type,
            String text,
            String sectionPath,
            int pageNumber
    ) {}

    public enum BlockType { HEADING, PARAGRAPH, TABLE, LIST_ITEM }
}
