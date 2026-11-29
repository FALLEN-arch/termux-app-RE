package com.termux.app.activities;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import android.widget.EditText;

import androidx.preference.Preference;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class SettingsSearchTest {

    private static boolean isVisible(SettingsActivity.RootPreferencesFragment fragment, String key) {
        Preference preference = fragment.findPreference(key);
        return preference != null && preference.isVisible();
    }

    @Test
    public void searchShowsTheRowsOfAMatchingCategoryAndNoEmptyCategories() throws Exception {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        SettingsActivity.RootPreferencesFragment fragment = (SettingsActivity.RootPreferencesFragment)
            activity.getSupportFragmentManager().findFragmentById(R.id.settings);
        EditText search = activity.findViewById(R.id.settings_search);

        // Typed before the plugins were looked up in the background, like a query restored after a
        // rotation. It is applied when the lookup finishes.
        search.setText("appearance");
        long deadline = System.currentTimeMillis() + 10000;
        while (isVisible(fragment, "cat_terminal") && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertFalse(isVisible(fragment, "cat_terminal"));
        assertTrue(isVisible(fragment, "cat_appearance"));
        // The category title matches, so its rows are shown, not only its header.
        assertTrue(isVisible(fragment, "theme_studio"));
        assertTrue(isVisible(fragment, "theme_preview"));

        // No plugin is installed, so the matching category has no rows and is not shown.
        search.setText("plugins");
        assertFalse(isVisible(fragment, "cat_plugins"));
        assertFalse(isVisible(fragment, "termux_api"));

        search.setText("");
        assertTrue(isVisible(fragment, "cat_terminal"));
        assertTrue(isVisible(fragment, "theme_studio"));
        assertTrue(isVisible(fragment, "cat_plugins"));
        assertFalse(isVisible(fragment, "termux_api"));
    }
}
