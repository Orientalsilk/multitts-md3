package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BookTitleExtractionPolicyTest {

    @Test
    public void prefersBracketBookAndExplicitReadingPrefixAcrossFields() {
        assertTrue(BookTitleExtractionPolicy.hasBracketBook("正在朗读《三体》"));
        assertFalse(BookTitleExtractionPolicy.hasBracketBook(null));
        assertEquals("三体", BookTitleExtractionPolicy.extractCleanBookTitle(
                false, "", "正在听书：三体", "", ""));
        assertEquals("三体", BookTitleExtractionPolicy.extractCleanBookTitle(
                false, "第1章 科学边界", "正在朗读: 三体", "", ""));
        assertEquals("贞观大闲人", BookTitleExtractionPolicy.extractCleanBookTitle(
                false, "", "", "《贞观大闲人》 完结", ""));
    }

    @Test
    public void moonReaderReadsTextBeforeTitleAndAlbum() {
        String text = "正在朗读: 三体";
        String title = "第1章 科学边界";
        assertEquals("三体", BookTitleExtractionPolicy.extractCleanBookTitle(true, title, text, "", "刘慈欣"));
        assertEquals("刘慈欣", BookTitleExtractionPolicy.extractCleanBookTitle(false, title, "", "", "刘慈欣"));
    }

    @Test
    public void sanitizesStatusChapterMetaAndRejectsGenericOrInvalid() {
        assertEquals("三体", BookTitleExtractionPolicy.sanitizeCandidate("正在朗读：三体"));
        assertEquals("三体", BookTitleExtractionPolicy.sanitizeCandidate("三体（已暂停）"));
        assertEquals("三体", BookTitleExtractionPolicy.sanitizeCandidate("三体（完结）"));
        assertEquals("三体", BookTitleExtractionPolicy.sanitizeCandidate("三体 - 第1章 科学边界"));
        assertEquals("三体", BookTitleExtractionPolicy.sanitizeCandidate("阅读 · 三体"));
        assertEquals("", BookTitleExtractionPolicy.sanitizeCandidate("TTS"));
        assertEquals("", BookTitleExtractionPolicy.sanitizeCandidate("第1章 科学边界"));
        assertEquals("", BookTitleExtractionPolicy.sanitizeCandidate("123 ---"));
        assertEquals("", BookTitleExtractionPolicy.sanitizeCandidate("短"));
        assertEquals("", BookTitleExtractionPolicy.sanitizeCandidate("书".repeat(37)));
        assertEquals("", BookTitleExtractionPolicy.sanitizeCandidate(null));
    }
}
