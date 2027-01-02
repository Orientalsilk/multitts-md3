package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class BookNameCodecTest {

    @Test
    public void cleansBookNameStatusWhitespaceAndReservedNames() {
        assertEquals("", BookNameCodec.cleanBookName(null));
        assertEquals("初唐大地主", BookNameCodec.cleanBookName("《初唐大地主》"));
        assertEquals("我在 新乡 修手机", BookNameCodec.cleanBookName("  我在\u3000新乡\t修手机  "));
        assertEquals("我在 新乡 修手机", BookNameCodec.cleanBookName("正在朗读：我在\u00A0新乡 修手机"));
        assertEquals("", BookNameCodec.cleanBookName("通用"));
        assertEquals("", BookNameCodec.cleanBookName("未分组"));
        assertEquals("", BookNameCodec.cleanBookName("不限"));
    }

    @Test
    public void truncatesLongBookNamesWithoutSplittingSurrogatePair() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 120; i++) sb.append('书');
        sb.append('名');
        assertEquals(sb.substring(0, 120), BookNameCodec.cleanBookName(sb.toString()));

        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 119; i++) emoji.append('书');
        emoji.append("😀");
        String cleaned = BookNameCodec.cleanBookName(emoji.toString());
        assertEquals(119, cleaned.length());
    }

    @Test
    public void formatsAndExtractsBookGroupKeys() {
        assertEquals("", BookNameCodec.formatBookGroupPrefix(null));
        assertEquals("", BookNameCodec.formatBookGroupPrefix("通用"));
        assertEquals("《初唐大地主》", BookNameCodec.formatBookGroupPrefix("《初唐大地主》"));
        assertEquals("初唐大地主", BookNameCodec.extractBookNameFromPersonKey("《初唐大地主》+李德奖"));
        assertEquals("", BookNameCodec.extractBookNameFromPersonKey("李德奖"));
        assertEquals("", BookNameCodec.extractBookNameFromPersonKey("初唐大地主+李德奖"));
        assertEquals("", BookNameCodec.extractBookNameFromPersonKey(null));
    }

    @Test
    public void stripsBookPrefixAndKeepsPlainNames() {
        assertEquals("", BookNameCodec.stripBookPrefix(null));
        assertEquals("", BookNameCodec.stripBookPrefix("   "));
        assertEquals("李德奖", BookNameCodec.stripBookPrefix("《初唐大地主》+李德奖"));
        assertEquals("李德奖", BookNameCodec.stripBookPrefix("【初唐大地主】＋李德奖"));
        assertEquals("李德奖", BookNameCodec.stripBookPrefix("  《初唐大地主》 +  李德奖  "));
        assertEquals("李德奖", BookNameCodec.stripBookPrefix("李德奖"));
        assertEquals("李德奖", BookNameCodec.stripBookPrefix("旁白+李德奖"));
        assertEquals("李德奖", BookNameCodec.stripBookPrefix("甲+乙+李德奖"));
        assertEquals("李德奖+", BookNameCodec.stripBookPrefix("李德奖+"));
    }
}
