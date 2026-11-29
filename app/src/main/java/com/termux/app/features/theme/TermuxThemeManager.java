package com.termux.app.features.theme;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;


import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Stable theme-id API for other areas (e.g. terminal profiles): {@link #applyThemeById(Context, String)}
 * applies a bundled or user theme to the current session without restarting the activity.
 * Applying writes ~/.termux/colors.properties and ~/.termux/font.ttf (backing up existing files to
 * colors.properties.bak / font.ttf.bak), updates the cursor/font properties, then broadcasts a style reload.
 */
public final class TermuxThemeManager {

    private static final String PREFS = "termux_theme_studio";
    private static final String KEY_CURRENT_ID = "current_theme_id";
    private static final String KEY_BG_ALPHA = "bg_alpha"; // 0..100, 100 = opaque background (no image effect)
    private static final String KEY_BG_BLUR = "bg_blur";   // 0..25
    public static final String BG_IMAGE_NAME = "theme-background.png";
    /** How colors.properties files written by {@link TermuxTheme#toColorsProperties()} start. */
    static final String THEME_FILE_HEADER = "# Termux RE theme:";

    private TermuxThemeManager() {}

    @NonNull public static List<TermuxTheme> getThemes(@NonNull Context context) {
        List<TermuxTheme> all = new ArrayList<>(BundledThemes.all());
        File dir = userThemesDir(context);
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (files != null) {
            java.util.Arrays.sort(files);
            for (File f : files) {
                try { all.add(TermuxTheme.fromJson(readText(f))); } catch (Exception ignored) {}
            }
        }
        return all;
    }

    @Nullable public static TermuxTheme getThemeById(@NonNull Context context, @NonNull String id) {
        for (TermuxTheme t : getThemes(context)) if (t.id.equals(id)) return t;
        return null;
    }

    @NonNull public static String getCurrentThemeId(@NonNull Context context) {
        return prefs(context).getString(KEY_CURRENT_ID, BundledThemes.defaultTheme().id);
    }

    /** The theme currently in effect, reconstructed from ~/.termux/colors.properties when present. */
    @NonNull public static TermuxTheme getCurrentTheme(@NonNull Context context) {
        TermuxTheme saved = getThemeById(context, getCurrentThemeId(context));
        TermuxTheme fallback = saved != null ? saved : BundledThemes.defaultTheme();
        File colors = TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE;
        if (colors.isFile()) {
            Properties p = new Properties();
            try (InputStream in = new FileInputStream(colors)) { p.load(in); } catch (IOException ignored) {}
            if (!p.isEmpty()) return TermuxTheme.fromProperties(fallback.id, fallback.name, p, fallback);
        }
        return fallback;
    }

    public static void saveUserTheme(@NonNull Context context, @NonNull TermuxTheme theme) throws IOException {
        File dir = userThemesDir(context);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        writeText(new File(dir, theme.id + ".json"), themeJson(theme));
    }

    public static void deleteUserTheme(@NonNull Context context, @NonNull String id) {
        new File(userThemesDir(context), id + ".json").delete();
    }

    public static boolean isBundled(@NonNull String id) {
        for (TermuxTheme t : BundledThemes.all()) if (t.id.equals(id)) return true;
        return false;
    }

    /** Apply a bundled/user theme by its stable id. Returns false when the id is unknown. */
    public static boolean applyThemeById(@NonNull Context context, @NonNull String id) {
        TermuxTheme t = getThemeById(context, id);
        if (t == null) return false;
        try { applyTheme(context, t, null, 0, null, false); return true; } catch (IOException e) { return false; }
    }

    /**
     * Apply a theme now. {@code fontTtf} (nullable) is copied to ~/.termux/font.ttf. With a
     * {@code cursorStyle}, the cursor style and blinking are written to termux.properties. A
     * {@code fontSizePx} above 0 is saved as the terminal font size.
     */
    public static void applyTheme(@NonNull Context context, @NonNull TermuxTheme theme,
                                  @Nullable File fontTtf, int fontSizePx,
                                  @Nullable String cursorStyle, boolean cursorBlink) throws IOException {
        File home = new File(TermuxConstants.TERMUX_DATA_HOME_DIR_PATH);
        if (!home.exists() && !home.mkdirs()) throw new IOException("Cannot create " + home);
        File colors = TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE;
        // Keep a copy of colors the user wrote by hand, but don't replace it with a theme applied
        // here before, or the original would be lost with the second Apply.
        if (colors.isFile() && !readText(colors).startsWith(THEME_FILE_HEADER)) backup(colors);
        com.termux.app.features.input.InputFiles.replace(colors, theme.toColorsProperties(), false);
        File font = TermuxConstants.TERMUX_FONT_FILE;
        if (fontTtf != null && !sameContent(fontTtf, font)) {
            backup(font);
            File temp = new File(font.getParentFile(), font.getName() + ".tmp");
            copy(fontTtf, temp);
            if (!temp.renameTo(font)) { temp.delete(); throw new IOException("Cannot replace " + font); }
        }
        if (cursorStyle != null) setCursorProperties(cursorStyle, cursorBlink);
        if (fontSizePx > 0) {
            com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences prefs =
                com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences.build(context, false);
            if (prefs != null) prefs.setFontSize(fontSizePx);
        }
        prefs(context).edit().putString(KEY_CURRENT_ID, theme.id).apply();
        TermuxActivity.updateTermuxActivityStyling(context, false);
    }

    @NonNull public static String themeJson(@NonNull TermuxTheme theme) { return theme.toJson(); }

    @NonNull public static String exportTheme(@NonNull Context context, @NonNull String id) {
        TermuxTheme t = getThemeById(context, id);
        return t == null ? "" : themeJson(t);
    }

    /** Import a theme from JSON text or colors.properties text. Saves it as a user theme and returns it. */
    @NonNull public static TermuxTheme importTheme(@NonNull Context context, @NonNull String text) throws Exception {
        String trimmed = text.trim();
        TermuxTheme theme;
        if (trimmed.startsWith("{")) {
            theme = TermuxTheme.fromJson(trimmed);
            if (isBundled(theme.id) || getThemeById(context, theme.id) != null)
                theme = theme.copy(theme.id + "-imported", theme.name);
        } else {
            Properties p = new Properties();
            p.load(new java.io.StringReader(trimmed));
            String name = "Imported " + System.currentTimeMillis();
            theme = TermuxTheme.fromProperties("user-" + TermuxTheme.slugify(name), name, p, BundledThemes.defaultTheme());
        }
        saveUserTheme(context, theme);
        return theme;
    }

    /** Larger picked files are refused instead of being copied into the app's storage. */
    static final long MAX_BACKGROUND_SOURCE_BYTES = 64L * 1024 * 1024;
    /** The stored background image is scaled down so its longer side is at most this. */
    static final int MAX_BACKGROUND_SIDE = 2560;
    /** Bitmaps above this size can't be drawn (Android refuses above about 100 MB) and waste memory. */
    static final long MAX_BACKGROUND_BITMAP_BYTES = 48L * 1024 * 1024;

    /**
     * Set the terminal background image (or remove it with a {@code null} {@code imageUri}). The image
     * is scaled down and stored as a JPEG, so a huge photo can't fill the storage or crash the
     * terminal when it is drawn. The old image is kept if the new one can't be read.
     *
     * Reads the whole image, so it must not be called on the main thread with an {@code imageUri}.
     */
    public static void setBackground(@NonNull Context context, @Nullable Uri imageUri, int alphaPercent, int blur) throws IOException {
        if (imageUri == null) {
            clearBackground(context);
            return;
        }
        File target = backgroundFile(context);
        File source = new File(context.getCacheDir(), "theme-background.import");
        File scaled = new File(target.getParentFile(), target.getName() + ".tmp");
        try {
            try (InputStream in = context.getContentResolver().openInputStream(imageUri);
                 OutputStream out = new FileOutputStream(source)) {
                if (in == null) throw new IOException("Cannot open image");
                byte[] buf = new byte[64 * 1024]; int n; long total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_BACKGROUND_SOURCE_BYTES) throw new IOException("Image file is too large");
                    out.write(buf, 0, n);
                }
            }
            android.graphics.Bitmap bitmap = decodeScaled(source, MAX_BACKGROUND_SIDE, MAX_BACKGROUND_SIDE);
            if (bitmap == null) throw new IOException("Not an image that can be shown");
            try (OutputStream out = new FileOutputStream(scaled)) {
                if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out))
                    throw new IOException("Cannot save image");
            } finally {
                bitmap.recycle();
            }
            if (!scaled.renameTo(target)) throw new IOException("Cannot replace " + target);
        } finally {
            source.delete();
            scaled.delete();
        }
        prefs(context).edit().putInt(KEY_BG_ALPHA, alphaPercent).putInt(KEY_BG_BLUR, blur).apply();
        // The terminal loads the background image when it reloads its styling.
        TermuxActivity.updateTermuxActivityStyling(context, false);
    }

    /** Remove the terminal background image. Only deletes a file, so it can run on the main thread. */
    public static void clearBackground(@NonNull Context context) {
        backgroundFile(context).delete();
        prefs(context).edit().putInt(KEY_BG_ALPHA, 100).putInt(KEY_BG_BLUR, 0).apply();
        TermuxActivity.updateTermuxActivityStyling(context, false);
    }

    @NonNull public static File backgroundFile(@NonNull Context context) {
        return new File(context.getFilesDir(), BG_IMAGE_NAME);
    }

    /**
     * Load the background image scaled down to about {@code maxWidth} x {@code maxHeight} with the
     * configured blur applied, or {@code null} if no background image is set or it can't be
     * decoded, also when there is not enough memory for it.
     */
    @Nullable
    public static android.graphics.Bitmap loadBackgroundBitmap(@NonNull Context context, int maxWidth, int maxHeight) {
        File file = backgroundFile(context);
        if (!file.isFile()) return null;
        try {
            android.graphics.Bitmap bitmap = decodeScaled(file, maxWidth, maxHeight);
            if (bitmap == null) return null;
            int blur = getBackgroundBlur(context);
            if (blur > 0) { // Cheap blur: scale down, then back up with filtering.
                int w = Math.max(1, bitmap.getWidth() / (blur * 2)), h = Math.max(1, bitmap.getHeight() / (blur * 2));
                bitmap = android.graphics.Bitmap.createScaledBitmap(
                    android.graphics.Bitmap.createScaledBitmap(bitmap, w, h, true), bitmap.getWidth(), bitmap.getHeight(), true);
            }
            return bitmap;
        } catch (Throwable t) {
            // An OutOfMemoryError must not crash the terminal on every start: show no image instead.
            com.termux.shared.logger.Logger.logStackTraceWithMessage("TermuxThemeManager", "Cannot load the background image", t);
            return null;
        }
    }

    /** Decode {@code file} with a sample size from {@link #sampleSize}, or return {@code null} if it is not an image. */
    @Nullable
    private static android.graphics.Bitmap decodeScaled(@NonNull File file, int maxWidth, int maxHeight) {
        android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
        options.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxWidth, maxHeight, MAX_BACKGROUND_BITMAP_BYTES);
        return android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), options);
    }

    /**
     * The power-of-two sample size to decode a {@code width} x {@code height} image with, so that
     * neither side is more than twice the wanted size and the bitmap (4 bytes per pixel) is at
     * most {@code maxBytes}. Both sides are checked: a wide panorama is small in one direction only.
     */
    static int sampleSize(int width, int height, int maxWidth, int maxHeight, long maxBytes) {
        maxWidth = Math.max(1, maxWidth);
        maxHeight = Math.max(1, maxHeight);
        int sample = 1;
        while (sample < (1 << 12)
            && (width / sample > 2L * maxWidth || height / sample > 2L * maxHeight
                || (long) (width / sample) * (height / sample) * 4 > maxBytes))
            sample *= 2;
        return sample;
    }

    public static int getBackgroundAlpha(@NonNull Context context) { return prefs(context).getInt(KEY_BG_ALPHA, 100); }
    public static int getBackgroundBlur(@NonNull Context context) { return prefs(context).getInt(KEY_BG_BLUR, 0); }

    /**
     * The termux.properties file the app loads: the first existing one of ~/.termux/termux.properties
     * and ~/.config/termux/termux.properties, or the first path if there is none yet. Writing to
     * another one than the loaded one would hide all settings of the user's file.
     */
    @NonNull
    public static File getTermuxPropertiesFile() {
        File file = com.termux.shared.settings.properties.SharedProperties.getPropertiesFileFromList(
            TermuxConstants.TERMUX_PROPERTIES_FILE_PATHS_LIST, "TermuxThemeManager");
        return file != null ? file : new File(TermuxConstants.TERMUX_PROPERTIES_PRIMARY_FILE_PATH);
    }

    /**
     * Save the cursor style, and turn blinking on or off. A blink rate the user set is kept when
     * blinking stays on. The file is only written if something changes, in one atomic write.
     */
    static void setCursorProperties(@NonNull String cursorStyle, boolean cursorBlink) throws IOException {
        File file = getTermuxPropertiesFile();
        String original = file.isFile() ? readText(file) : "";
        Properties current = new Properties();
        current.load(new java.io.StringReader(original));
        java.util.LinkedHashMap<String, String> changes = new java.util.LinkedHashMap<>();
        if (!cursorStyle.equals(current.getProperty("terminal-cursor-style", "block")))
            changes.put("terminal-cursor-style", cursorStyle);
        int blinkRate = 0;
        try {
            blinkRate = Integer.parseInt(current.getProperty("terminal-cursor-blink-rate", "0").trim());
        } catch (NumberFormatException e) {
            // Treated as not blinking, like the app does.
        }
        if (cursorBlink != (blinkRate > 0))
            changes.put("terminal-cursor-blink-rate", cursorBlink ? "530" : "0");
        if (changes.isEmpty()) return;
        com.termux.app.features.input.InputFiles.replace(file, editProperties(original, changes), true);
    }

    /**
     * Set {@code changes} in the text of a properties file: the last active line of each key is
     * replaced, missing keys are added at the end, and all other lines, like comments, are kept.
     */
    @NonNull
    static String editProperties(@NonNull String original, @NonNull java.util.Map<String, String> changes) {
        List<String> lines = new ArrayList<>(java.util.Arrays.asList(original.split("\n", -1)));
        if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) lines.remove(lines.size() - 1);
        for (java.util.Map.Entry<String, String> change : changes.entrySet()) {
            java.util.regex.Pattern keyLine = java.util.regex.Pattern.compile(
                "^\\s*" + java.util.regex.Pattern.quote(change.getKey()) + "\\s*[=:].*$");
            int index = -1;
            for (int i = 0; i < lines.size(); i++)
                if (keyLine.matcher(lines.get(i)).matches()) index = i;
            String line = change.getKey() + "=" + change.getValue();
            if (index >= 0) lines.set(index, line);
            else lines.add(line);
        }
        return String.join("\n", lines) + "\n";
    }

    private static File userThemesDir(@NonNull Context context) { return new File(context.getFilesDir(), "themes"); }
    private static SharedPreferences prefs(@NonNull Context context) { return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    private static void backup(@NonNull File file) throws IOException {
        if (file.isFile()) copy(file, new File(file.getParentFile(), file.getName() + ".bak"));
    }
    /** Whether both files exist and have the same bytes. */
    private static boolean sameContent(@NonNull File a, @NonNull File b) throws IOException {
        if (!a.isFile() || !b.isFile() || a.length() != b.length()) return false;
        try (InputStream inA = new java.io.BufferedInputStream(new FileInputStream(a));
             InputStream inB = new java.io.BufferedInputStream(new FileInputStream(b))) {
            int x;
            while ((x = inA.read()) != -1) if (x != inB.read()) return false;
            return true;
        }
    }
    private static void copy(@NonNull File from, @NonNull File to) throws IOException {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
    @NonNull private static String readText(@NonNull File file) throws IOException {
        try (InputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
    private static void writeText(@NonNull File file, @NonNull String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
    }
}
