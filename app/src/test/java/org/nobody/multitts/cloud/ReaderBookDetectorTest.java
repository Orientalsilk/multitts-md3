package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 校验 Moon+ Reader 真机 MediaMetadata 字段下的书名提取规则。 */
public class ReaderBookDetectorTest {

    @Test
    public void recognizesMoonReaderPackages() {
        assertTrue(ReaderBookDetector.isMoonReaderPackage("com.flyersoft.moonreader"));
        assertTrue(ReaderBookDetector.isMoonReaderPackage("com.flyersoft.moonreaderp"));
        assertFalse(ReaderBookDetector.isMoonReaderPackage("io.legado.app"));
    }

    @Test
    public void moonReaderExtractsBookFromReadingPrefixOverAuthorAlbum() {
        String book = ReaderBookDetector.extractCleanBookTitle(
                "com.flyersoft.moonreaderp",
                "第 36 章 没一个省心的",
                "正在朗读: 谁让他修仙的",
                "第 36 章 没一个省心的",
                "最白的乌鸦"
        );
        assertEquals("谁让他修仙的", book);
    }

    @Test
    public void moonReaderPrefersArtistOverAlbumWhenPrefixAbsent() {
        String book = ReaderBookDetector.extractCleanBookTitle(
                "com.flyersoft.moonreaderp",
                "第 36 章 没一个省心的",
                "谁让他修仙的",
                "第 36 章 没一个省心的",
                "最白的乌鸦"
        );
        assertEquals("谁让他修仙的", book);
    }

    @Test
    public void legadoStillPrefersAlbumBookTitleOverChapterTitle() {
        String book = ReaderBookDetector.extractCleanBookTitle(
                "io.legado.app",
                "第12章 破局",
                "作者名",
                "",
                "初唐大地主"
        );
        assertEquals("初唐大地主", book);
    }
}
