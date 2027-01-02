package org.nobody.multitts.cloud.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class BackupYamlMergePolicyTest {

    @Test
    public void mergeActivateFlagKeepsEnabledIfAnySideEnabled() {
        assertEquals("1", BackupYamlMergePolicy.mergeActivateFlag("1", "0"));
        assertEquals("1", BackupYamlMergePolicy.mergeActivateFlag("0", "1"));
        assertEquals("1", BackupYamlMergePolicy.mergeActivateFlag("1", "1"));
        assertEquals("0", BackupYamlMergePolicy.mergeActivateFlag("0", "0"));
        assertEquals("0", BackupYamlMergePolicy.mergeActivateFlag(null, null));
    }

    @Test
    public void quotesOnlyWhenYamlNeedsEscapingAndDoublesSingleQuotes() {
        assertEquals("''", BackupYamlMergePolicy.quoteYamlKeyOrVal(null));
        assertEquals("''", BackupYamlMergePolicy.quoteYamlKeyOrVal(""));
        assertEquals("男性主角", BackupYamlMergePolicy.quoteYamlKeyOrVal("男性主角"));
        assertEquals("'a: b'", BackupYamlMergePolicy.quoteYamlKeyOrVal("a: b"));
        assertEquals("'a#b'", BackupYamlMergePolicy.quoteYamlKeyOrVal("a#b"));
        assertEquals("'it''s'", BackupYamlMergePolicy.quoteYamlKeyOrVal("it's"));
        assertEquals("'\"quoted\"'", BackupYamlMergePolicy.quoteYamlKeyOrVal("\"quoted\""));
        assertEquals("' lead'", BackupYamlMergePolicy.quoteYamlKeyOrVal(" lead"));
        assertEquals("'trail '", BackupYamlMergePolicy.quoteYamlKeyOrVal("trail "));
    }

    @Test
    public void stripsPairedQuotesAndTrimsInnerWhitespace() {
        assertEquals("", BackupYamlMergePolicy.stripYamlQuotes(null));
        assertEquals("a", BackupYamlMergePolicy.stripYamlQuotes("a"));
        assertEquals("abc", BackupYamlMergePolicy.stripYamlQuotes("' abc '"));
        assertEquals("abc", BackupYamlMergePolicy.stripYamlQuotes("\"abc\""));
        assertEquals("'abc", BackupYamlMergePolicy.stripYamlQuotes("'abc"));
        assertEquals("a'b", BackupYamlMergePolicy.stripYamlQuotes("a'b"));
    }
}
