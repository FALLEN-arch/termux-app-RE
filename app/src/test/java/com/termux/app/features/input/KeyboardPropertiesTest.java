package com.termux.app.features.input;

import static org.junit.Assert.*;

import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.json.JSONArray;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.StringReader;
import java.util.Properties;

@RunWith(RobolectricTestRunner.class)
public class KeyboardPropertiesTest {
    @Test
    public void savedKeysMacrosPopupsAndSnippetsLoadWithRuntimeParser() throws Exception {
        String json =
                "[[\"ESC\",{\"macro\":\"CTRL c\",\"display\":\"Cancel\",\"popup\":{\"key\":\"hello"
                    + " world\"}},{\"key\":\"echo \\\"hi\\\"\\n"
                    + "\"}]]";
        Properties properties = new Properties();
        properties.load(
                new StringReader(InputFiles.keyboardProperties("# My keyboard\n", json, "all")));
        ExtraKeysInfo info =
                new ExtraKeysInfo(
                        properties.getProperty("extra-keys"),
                        properties.getProperty("extra-keys-style"),
                        ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        assertEquals(3, info.getMatrix()[0].length);
        assertEquals("Cancel", info.getMatrix()[0][1].getDisplay());
        assertEquals("echo \"hi\"\n", info.getMatrix()[0][2].getKey());
    }

    @Test
    public void defaultLayoutOpensWithAllKeysAndSavesUnchanged() throws Exception {
        String original = "# No extra keys set\n";
        // What the editor loads when the file doesn't set extra-keys.
        String[] layout = InputFiles.keyboardLayout(original);
        JSONArray matrix = new JSONArray(layout[0]);
        assertEquals(2, matrix.length());
        // 8 keys per row, all plain strings (Shift added, reorganized).
        assertEquals(8, matrix.getJSONArray(0).length());
        assertEquals(8, matrix.getJSONArray(1).length());

        // Row 0: ESC, TAB, CTRL, ALT, SHIFT, /, -, HOME
        assertEquals("ESC", matrix.getJSONArray(0).getString(0));
        assertEquals("TAB", matrix.getJSONArray(0).getString(1));
        assertEquals("CTRL", matrix.getJSONArray(0).getString(2));
        assertEquals("ALT", matrix.getJSONArray(0).getString(3));
        assertEquals("SHIFT", matrix.getJSONArray(0).getString(4));
        assertEquals("/", matrix.getJSONArray(0).getString(5));
        assertEquals("-", matrix.getJSONArray(0).getString(6));
        assertEquals("HOME", matrix.getJSONArray(0).getString(7));

        // Row 1: UP, DOWN, LEFT, RIGHT, END, PGUP, PGDN, ENTER
        assertEquals("UP", matrix.getJSONArray(1).getString(0));
        assertEquals("DOWN", matrix.getJSONArray(1).getString(1));
        assertEquals("LEFT", matrix.getJSONArray(1).getString(2));
        assertEquals("RIGHT", matrix.getJSONArray(1).getString(3));
        assertEquals("END", matrix.getJSONArray(1).getString(4));
        assertEquals("PGUP", matrix.getJSONArray(1).getString(5));
        assertEquals("PGDN", matrix.getJSONArray(1).getString(6));
        assertEquals("ENTER", matrix.getJSONArray(1).getString(7));

        Properties properties = new Properties();
        properties.load(
                new StringReader(
                        InputFiles.keyboardProperties(original, matrix.toString(), layout[1])));
        ExtraKeysInfo saved =
                new ExtraKeysInfo(
                        properties.getProperty("extra-keys"),
                        properties.getProperty("extra-keys-style"),
                        ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        ExtraKeysInfo shown =
                new ExtraKeysInfo(
                        TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS,
                        TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE,
                        ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        assertEquals(shown.getMatrix().length, saved.getMatrix().length);
        for (int r = 0; r < shown.getMatrix().length; r++) {
            assertEquals(shown.getMatrix()[r].length, saved.getMatrix()[r].length);
            for (int k = 0; k < shown.getMatrix()[r].length; k++) {
                ExtraKeyButton a = shown.getMatrix()[r][k], b = saved.getMatrix()[r][k];
                assertEquals(a.getKey(), b.getKey());
                assertEquals(a.getDisplay(), b.getDisplay());
                assertEquals(a.getPopup() == null, b.getPopup() == null);
                if (a.getPopup() != null) assertEquals(a.getPopup().getKey(), b.getPopup().getKey());
            }
        }
    }
}
