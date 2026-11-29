package com.termux.app.features.theme;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

public class ThemeManagerLogicTest {

    private static final long MAX_BYTES = TermuxThemeManager.MAX_BACKGROUND_BITMAP_BYTES;

    private static long bytes(int width, int height, int sample) {
        return (long) (width / sample) * (height / sample) * 4;
    }

    @Test
    public void smallImagesAreNotSampled() {
        assertEquals(1, TermuxThemeManager.sampleSize(1080, 2400, 1080, 2400, MAX_BYTES));
        assertEquals(1, TermuxThemeManager.sampleSize(2000, 3000, 1080, 2400, MAX_BYTES));
    }

    @Test
    public void largePhotosFitTheByteBudget() {
        // These were decoded at 108 MB and about 200 MB before, which can't be drawn.
        int[][] images = {{12000, 9000}, {15000, 3500}, {8160, 6120}, {3500, 15000}, {30000, 30000}};
        for (int[] image : images) {
            int sample = TermuxThemeManager.sampleSize(image[0], image[1], 1080, 2400, MAX_BYTES);
            assertTrue(image[0] + "x" + image[1] + " at 1/" + sample, bytes(image[0], image[1], sample) <= MAX_BYTES);
            assertTrue(image[0] / sample <= 2 * 1080 && image[1] / sample <= 2 * 2400);
        }
    }

    @Test
    public void sampleSizeHandlesBadSizes() {
        assertTrue(TermuxThemeManager.sampleSize(100, 100, 0, 0, MAX_BYTES) >= 1);
        assertTrue(TermuxThemeManager.sampleSize(Integer.MAX_VALUE, Integer.MAX_VALUE, 1, 1, MAX_BYTES) <= 1 << 12);
    }

    @Test
    public void editPropertiesKeepsOtherLines() {
        Map<String, String> changes = new LinkedHashMap<>();
        changes.put("terminal-cursor-style", "bar");
        changes.put("terminal-cursor-blink-rate", "530");
        String original = "# my settings\nextra-keys = [['ESC']]\n  terminal-cursor-style : block\nbell-character=ignore\n";
        assertEquals("# my settings\nextra-keys = [['ESC']]\nterminal-cursor-style=bar\nbell-character=ignore\n"
            + "terminal-cursor-blink-rate=530\n", TermuxThemeManager.editProperties(original, changes));
    }

    @Test
    public void editPropertiesReplacesTheLastActiveLineOnly() {
        Map<String, String> changes = new LinkedHashMap<>();
        changes.put("terminal-cursor-style", "underline");
        // The last one wins when the file is loaded, and comments are not settings.
        String original = "terminal-cursor-style=block\n# terminal-cursor-style=bar\nterminal-cursor-style=bar";
        assertEquals("terminal-cursor-style=block\n# terminal-cursor-style=bar\nterminal-cursor-style=underline\n",
            TermuxThemeManager.editProperties(original, changes));
        assertEquals("terminal-cursor-style=underline\n", TermuxThemeManager.editProperties("", changes));
        // A key that only starts with the same text is another setting.
        assertEquals("terminal-cursor-style-x=1\nterminal-cursor-style=underline\n",
            TermuxThemeManager.editProperties("terminal-cursor-style-x=1\n", changes));
    }

    @Test
    public void fontHeaders() {
        assertTrue(TermuxTheme.isFontHeader(new byte[]{0, 1, 0, 0}));
        assertTrue(TermuxTheme.isFontHeader("OTTO".getBytes()));
        assertTrue(TermuxTheme.isFontHeader("true".getBytes()));
        assertTrue(TermuxTheme.isFontHeader("ttcf".getBytes()));
        assertFalse(TermuxTheme.isFontHeader("%PDF".getBytes()));
        assertFalse(TermuxTheme.isFontHeader(new byte[]{(byte) 0x89, 'P', 'N', 'G'}));
        assertFalse(TermuxTheme.isFontHeader(new byte[]{0, 1}));
    }
}
