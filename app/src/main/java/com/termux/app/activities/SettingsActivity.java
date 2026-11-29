package com.termux.app.activities;

import android.content.Context;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SwitchPreferenceCompat;

import com.termux.BuildConfig;
import com.termux.R;
import com.termux.app.update.AppUpdateChecker;
import com.termux.shared.activities.ReportActivity;
import com.termux.shared.file.FileUtils;
import com.termux.shared.models.ReportInfo;
import com.termux.app.models.UserAction;
import com.termux.shared.interact.ShareUtils;
import com.termux.shared.android.PackageUtils;
import com.termux.shared.termux.settings.preferences.TermuxAPIAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxFloatAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxTaskerAppSharedPreferences;
import com.termux.shared.termux.settings.preferences.TermuxWidgetAppSharedPreferences;
import com.termux.shared.android.AndroidUtils;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.TermuxUtils;
import com.termux.shared.activity.media.AppCompatActivityUtils;
import com.termux.shared.theme.NightMode;

public class SettingsActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        AppCompatActivityUtils.setNightMode(this, NightMode.getAppNightMode().getName(), true);

        setContentView(R.layout.activity_settings);
        if (savedInstanceState == null) {
            getSupportFragmentManager()
                .beginTransaction()
                .replace(R.id.settings, new RootPreferencesFragment())
                .commit();
        }

        AppCompatActivityUtils.setToolbar(this, com.termux.shared.R.id.toolbar);
        AppCompatActivityUtils.setShowBackButtonInActionBar(this, true);

        android.widget.EditText search = findViewById(R.id.settings_search);
        if (search != null) {
            search.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                    androidx.fragment.app.Fragment f = getSupportFragmentManager().findFragmentById(R.id.settings);
                    if (f instanceof RootPreferencesFragment)
                        ((RootPreferencesFragment) f).filterSettings(s.toString());
                }
                @Override public void afterTextChanged(android.text.Editable s) {}
            });
        }
    }

    @Override
    public boolean onSupportNavigateUp() {
        onBackPressed();
        return true;
    }

    public static class RootPreferencesFragment extends PreferenceFragmentCompat {

        private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

        /**
         * Which preferences were visible before searching. Taken once the preferences that are
         * only shown for installed plugins and some builds were set, see {@link #onConfigured()}.
         */
        private final java.util.Map<String, Boolean> mVisibilitySnapshot = new java.util.HashMap<>();
        private boolean mConfigured;
        private String mQuery = "";

        /** Root-level search: show only preferences (and categories) whose title/summary matches. */
        public void filterSettings(@NonNull String rawQuery) {
            mQuery = rawQuery.trim().toLowerCase(java.util.Locale.US);
            // Until the configuration finishes, the visibility is not known yet. It filters then.
            if (mConfigured) applyFilter();
        }

        /** Called on the main thread when the visibility of all preferences was set. */
        private void onConfigured() {
            androidx.preference.PreferenceScreen screen = getPreferenceScreen();
            if (screen == null) return;
            mConfigured = true;
            snapshotVisibility(screen);
            // Like a query restored after a rotation, typed before the configuration finished.
            applyFilter();
        }

        private void applyFilter() {
            androidx.preference.PreferenceScreen screen = getPreferenceScreen();
            if (screen == null) return;
            if (mQuery.isEmpty()) restoreVisibility(screen);
            else filterGroup(screen, mQuery, false);
        }

        private void snapshotVisibility(androidx.preference.PreferenceGroup group) {
            for (int i = 0; i < group.getPreferenceCount(); i++) {
                Preference p = group.getPreference(i);
                if (p.getKey() != null) mVisibilitySnapshot.put(p.getKey(), p.isVisible());
                if (p instanceof androidx.preference.PreferenceGroup) snapshotVisibility((androidx.preference.PreferenceGroup) p);
            }
        }

        private void restoreVisibility(androidx.preference.PreferenceGroup group) {
            for (int i = 0; i < group.getPreferenceCount(); i++) {
                Preference p = group.getPreference(i);
                Boolean v = p.getKey() == null ? null : mVisibilitySnapshot.get(p.getKey());
                p.setVisible(v == null || v);
                if (p instanceof androidx.preference.PreferenceGroup) restoreVisibility((androidx.preference.PreferenceGroup) p);
            }
        }

        /**
         * Show the preferences of {@code group} that match {@code query}, or all of them with
         * {@code showAll}, like when the title of the category matches. Return whether any is shown.
         */
        private boolean filterGroup(androidx.preference.PreferenceGroup group, String query, boolean showAll) {
            boolean anyMatch = false;
            for (int i = 0; i < group.getPreferenceCount(); i++) {
                Preference p = group.getPreference(i);
                // Never surface preferences hidden for other reasons (e.g. uninstalled plugins).
                Boolean snap = p.getKey() == null ? null : mVisibilitySnapshot.get(p.getKey());
                boolean match;
                if (snap != null && !snap) {
                    match = false;
                } else if (p instanceof androidx.preference.PreferenceGroup) {
                    // A category is shown with the rows it shows, never as a bare header.
                    match = filterGroup((androidx.preference.PreferenceGroup) p, query, showAll || matches(p, query));
                } else {
                    match = showAll || matches(p, query);
                }
                p.setVisible(match);
                anyMatch = anyMatch || match;
            }
            return anyMatch;
        }

        private boolean matches(Preference p, String query) {
            CharSequence title = p.getTitle();
            CharSequence summary = p.getSummary();
            return (title != null && title.toString().toLowerCase(java.util.Locale.US).contains(query))
                || (summary != null && summary.toString().toLowerCase(java.util.Locale.US).contains(query));
        }

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            Context context = getContext();
            if (context == null) return;

            setPreferencesFromResource(R.xml.root_preferences, rootKey);

            configureThemeStudioPreference(context);
            configureUpdatePreferences(context);
            configureFeatureLinks(context);

            configureAboutPreference(context);

            new Thread() {
                @Override
                public void run() {
                    // Looking up the plugins and the signing certificate is slow, so it is done
                    // here, and the preferences are changed on the main thread.
                    // If failed to get app preferences, then likely app is not installed, so do not show its preference
                    boolean termuxAPIInstalled = TermuxAPIAppSharedPreferences.build(context, false) != null;
                    boolean termuxFloatInstalled = TermuxFloatAppSharedPreferences.build(context, false) != null;
                    boolean termuxTaskerInstalled = TermuxTaskerAppSharedPreferences.build(context, false) != null;
                    boolean termuxWidgetInstalled = TermuxWidgetAppSharedPreferences.build(context, false) != null;
                    Boolean showDonate = shouldShowDonatePreference(context);
                    MAIN_HANDLER.post(() -> {
                        setPreferenceVisible("termux_api", termuxAPIInstalled);
                        setPreferenceVisible("termux_float", termuxFloatInstalled);
                        setPreferenceVisible("termux_tasker", termuxTaskerInstalled);
                        setPreferenceVisible("termux_widget", termuxWidgetInstalled);
                        configureDonatePreference(context, showDonate);
                        onConfigured();
                    });
                }
            }.start();
        }

        /** Links to the settings and screens of the features, so all of them can be found here. */
        private void configureFeatureLinks(@NonNull Context context) {
            setPreferenceClick("open_session_settings", () ->
                com.termux.app.features.sessions.SessionSettingsActivity.start(context, null));
            setPreferenceClick("open_terminal_profiles", () ->
                com.termux.app.features.sessions.ProfilesActivity.start(context));
            // These need the terminal, which opens them when it is shown.
            setPreferenceClick("open_package_manager", () ->
                startActivity(com.termux.app.TermuxActivity.newOpenFeatureIntent(context, "package_manager")));
            setPreferenceClick("open_package_repositories", () ->
                startActivity(com.termux.app.TermuxActivity.newOpenFeatureIntent(context, "package_repositories")));
            setPreferenceClick("open_all_tools", () ->
                startActivity(com.termux.app.TermuxActivity.newOpenFeatureIntent(context, com.termux.app.TermuxActivity.OPEN_FEATURE_TOOLS)));
        }

        private void setPreferenceClick(@NonNull String key, @NonNull Runnable action) {
            Preference preference = findPreference(key);
            if (preference == null) return;
            preference.setOnPreferenceClickListener(p -> {
                action.run();
                return true;
            });
        }

        private void configureThemeStudioPreference(@NonNull Context context) {
            Preference themeStudioPreference = findPreference("theme_studio");
            if (themeStudioPreference != null) {
                TermuxAppSharedPreferences prefs = TermuxAppSharedPreferences.build(context, false);
                // The preference is in pixels, show it in dp like Theme Studio.
                int fontSizePx = prefs != null ? prefs.getFontSize() : TermuxAppSharedPreferences.getDefaultFontSizes(context)[0];
                int fontSize = Math.round(fontSizePx / context.getResources().getDisplayMetrics().density);
                String themeName = com.termux.app.features.theme.TermuxThemeManager.getCurrentTheme(context).name;
                themeStudioPreference.setSummary(context.getString(R.string.feature_theme_settings_appearance_summary, themeName, fontSize));
                themeStudioPreference.setOnPreferenceClickListener(preference -> {
                    startActivity(new android.content.Intent(context, com.termux.app.features.theme.ThemeStudioActivity.class));
                    return true;
                });
            }
        }

        private void setPreferenceVisible(@NonNull String key, boolean visible) {
            Preference preference = findPreference(key);
            if (preference != null) preference.setVisible(visible);
        }

        private void configureUpdatePreferences(@NonNull Context context) {
            TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(context, false);

            SwitchPreferenceCompat updateCheckPreference = findPreference("update_check_enabled");
            if (updateCheckPreference != null) {
                updateCheckPreference.setVisible(preferences != null);
                if (preferences != null) {
                    updateCheckPreference.setChecked(preferences.isUpdateCheckEnabled());
                    updateCheckPreference.setOnPreferenceChangeListener((preference, newValue) -> {
                        preferences.setUpdateCheckEnabled((Boolean) newValue);
                        return true;
                    });
                }
            }

            Preference updateCheckNowPreference = findPreference("update_check_now");
            if (updateCheckNowPreference != null) {
                updateCheckNowPreference.setSummary(context.getString(R.string.update_check_now_preference_summary, BuildConfig.VERSION_NAME));
                updateCheckNowPreference.setOnPreferenceClickListener(preference -> {
                    if (getActivity() != null)
                        AppUpdateChecker.checkForUpdateNow(getActivity());
                    return true;
                });
            }
        }

        private void configureAboutPreference(@NonNull Context context) {
            Preference aboutPreference = findPreference("about");
            if (aboutPreference != null) {
                aboutPreference.setOnPreferenceClickListener(preference -> {
                    new Thread() {
                        @Override
                        public void run() {
                            String title = "About";

                            StringBuilder aboutString = new StringBuilder();
                            aboutString.append(TermuxUtils.getAppInfoMarkdownString(context, TermuxUtils.AppInfoMode.TERMUX_AND_PLUGIN_PACKAGES));
                            aboutString.append("\n\n").append(AndroidUtils.getDeviceInfoMarkdownString(context, true));
                            aboutString.append("\n\n").append(TermuxUtils.getImportantLinksMarkdownString(context));

                            String userActionName = UserAction.ABOUT.getName();

                            ReportInfo reportInfo = new ReportInfo(userActionName,
                                TermuxConstants.TERMUX_APP.TERMUX_SETTINGS_ACTIVITY_NAME, title);
                            reportInfo.setReportString(aboutString.toString());
                            reportInfo.setReportSaveFileLabelAndPath(userActionName,
                                Environment.getExternalStorageDirectory() + "/" +
                                    FileUtils.sanitizeFileName(TermuxConstants.TERMUX_APP_NAME + "-" + userActionName + ".log", true, true));

                            ReportActivity.startReportActivity(context, reportInfo);
                        }
                    }.start();

                    return true;
                });
            }
        }

        /**
         * Whether to show the donation link, or {@code null} to keep its visibility if the signing
         * certificate is not known.
         */
        @androidx.annotation.Nullable
        private static Boolean shouldShowDonatePreference(@NonNull Context context) {
            String signingCertificateSHA256Digest = PackageUtils.getSigningCertificateSHA256DigestForPackage(context);
            if (signingCertificateSHA256Digest == null) return null;
            // If APK is a Google Playstore release, then do not show the donation link
            // since Termux isn't exempted from the playstore policy donation links restriction
            // Check Fund solicitations: https://pay.google.com/intl/en_in/about/policy/
            String apkRelease = TermuxUtils.getAPKRelease(signingCertificateSHA256Digest);
            return !(apkRelease == null || apkRelease.equals(TermuxConstants.APK_RELEASE_GOOGLE_PLAYSTORE_SIGNING_CERTIFICATE_SHA256_DIGEST));
        }

        private void configureDonatePreference(@NonNull Context context, @androidx.annotation.Nullable Boolean showDonate) {
            Preference donatePreference = findPreference("donate");
            if (donatePreference != null) {
                if (showDonate != null) {
                    donatePreference.setVisible(showDonate);
                    if (!showDonate) return;
                }

                donatePreference.setOnPreferenceClickListener(preference -> {
                    ShareUtils.openUrl(context, TermuxConstants.TERMUX_DONATE_URL);
                    return true;
                });
            }
        }
    }

}
