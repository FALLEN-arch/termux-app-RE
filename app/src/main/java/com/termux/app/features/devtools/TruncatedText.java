package com.termux.app.features.devtools;

/**
 * Text cut to a length that a dialog can lay out on the main thread without freezing, for the
 * output of commands like {@code git diff}, which can be megabytes long.
 *
 * <p>Pure Java, no Android dependencies, so it is unit tested on the JVM.
 */
public final class TruncatedText {

    /** About 200 KB of text, which a TextView still lays out quickly. */
    public static final int MAX_DISPLAY_CHARS = 200 * 1024;

    /** The text to show. */
    public final String text;
    /** Whether {@link #text} is only the start of the full text. */
    public final boolean truncated;

    private TruncatedText(String text, boolean truncated) {
        this.text = text;
        this.truncated = truncated;
    }

    /**
     * Cut {@code text} to at most {@code maxChars} characters, at the end of a line if one ends
     * in the second half of the limit, and never in the middle of a surrogate pair.
     */
    public static TruncatedText of(String text, int maxChars) {
        if (text == null) return new TruncatedText("", false);
        if (text.length() <= maxChars) return new TruncatedText(text, false);
        int cut = Math.max(0, maxChars);
        if (cut > 0 && Character.isHighSurrogate(text.charAt(cut - 1))) cut--;
        int lineEnd = cut > 0 ? text.lastIndexOf('\n', cut - 1) : -1;
        if (lineEnd >= cut / 2) cut = lineEnd + 1;
        return new TruncatedText(text.substring(0, cut), true);
    }
}
