package com.termux.app.features.devtools;

import org.junit.Assert;
import org.junit.Test;

public class TruncatedTextTest {

    @Test
    public void testShortTextIsKept() {
        TruncatedText t = TruncatedText.of("line 1\nline 2\n", 100);
        Assert.assertFalse(t.truncated);
        Assert.assertEquals("line 1\nline 2\n", t.text);
        Assert.assertFalse(TruncatedText.of(null, 10).truncated);
        Assert.assertEquals("", TruncatedText.of(null, 10).text);
    }

    @Test
    public void testCutsAtTheEndOfALine() {
        TruncatedText t = TruncatedText.of("aaaa\nbbbb\ncccc\n", 12);
        Assert.assertTrue(t.truncated);
        Assert.assertEquals("aaaa\nbbbb\n", t.text);
    }

    @Test
    public void testCutsInsideAVeryLongLine() {
        // No line ends in the second half of the limit, so the line itself is cut.
        StringBuilder text = new StringBuilder("a\n");
        for (int i = 0; i < 100; i++) text.append('x');
        TruncatedText t = TruncatedText.of(text.toString(), 50);
        Assert.assertTrue(t.truncated);
        Assert.assertEquals(50, t.text.length());
    }

    @Test
    public void testDoesNotSplitASurrogatePair() {
        // U+1F600 is two chars; a cut after the first one would leave a broken character.
        String text = "abc😀def";
        TruncatedText t = TruncatedText.of(text, 4);
        Assert.assertEquals("abc", t.text);
        Assert.assertTrue(t.truncated);
    }

    @Test
    public void testLimitIsAboutTwoHundredKilobytes() {
        StringBuilder text = new StringBuilder();
        while (text.length() < 8 * 1024 * 1024) text.append("+ a changed line of a large diff\n");
        TruncatedText t = TruncatedText.of(text.toString(), TruncatedText.MAX_DISPLAY_CHARS);
        Assert.assertTrue(t.truncated);
        Assert.assertTrue(t.text.length() <= TruncatedText.MAX_DISPLAY_CHARS);
        Assert.assertTrue(t.text.length() > TruncatedText.MAX_DISPLAY_CHARS - 100);
        Assert.assertTrue(t.text.endsWith("\n"));
    }
}
