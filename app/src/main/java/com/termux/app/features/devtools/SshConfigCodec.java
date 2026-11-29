package com.termux.app.features.devtools;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Parses OpenSSH client config files ({@code ~/.ssh/config}) and renders the managed block that
 * the SSH connection manager syncs.
 *
 * <p>Pure Java, no Android dependencies, so it is unit tested on the JVM.
 */
public final class SshConfigCodec {

    /** First line of the block managed by the SSH connection manager. */
    public static final String MANAGED_BEGIN = "# >>> termux-re ssh manager (managed entries, do not edit) >>>";
    /** Last line of the block managed by the SSH connection manager. */
    public static final String MANAGED_END = "# <<< termux-re ssh manager <<<";

    /**
     * A label becomes the pattern of a {@code Host} line, so it must be one pattern without
     * wildcards: a {@code *} or {@code ?} would make the block apply to other hosts too. It can't
     * start with "-", since {@code ssh <label>} would then take it as options.
     */
    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9._][A-Za-z0-9._-]*");
    private static final Pattern KEYWORD = Pattern.compile("[A-Za-z0-9]+");

    private SshConfigCodec() {}

    /**
     * The managed block markers are damaged: only one of them is there, one is there more than
     * once, or the end comes before the start. The end of the block is then not known, so the
     * file must not be rewritten.
     */
    public static final class DamagedMarkersException extends Exception {
        DamagedMarkersException() {
            super("The managed block markers in the ssh config are damaged");
        }
    }

    /** Whether {@code label} can be the name of a managed {@code Host} block. */
    public static boolean isValidLabel(String label) {
        return label != null && LABEL.matcher(label).matches();
    }

    /**
     * Whether {@code value} can be written as one option value: no line breaks or other control
     * characters, which would end the line, and no double quote, which can't be escaped.
     */
    public static boolean isValidValue(String value) {
        if (value == null) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || Character.isISOControl(c)) return false;
        }
        return true;
    }

    /** Whether {@code jumpHost} can be used: empty, or like a destination and without a double quote. */
    public static boolean isValidJumpHost(String jumpHost) {
        return jumpHost != null && (jumpHost.isEmpty() ||
            (SshCommandBuilder.isValidDestinationPart(jumpHost) && isValidValue(jumpHost)));
    }

    /**
     * Whether every line of {@code extraOptions} is a comment or a {@code Keyword value} option.
     * {@code Host} and {@code Match} lines are refused, since they would start a new block.
     */
    public static boolean isValidExtraOptions(String extraOptions) {
        if (extraOptions == null || extraOptions.isEmpty()) return true;
        for (String line : extraOptions.split("\n", -1)) {
            if (parseOptionLine(line) == null && !isBlankOrComment(line)) return false;
        }
        return true;
    }

    /** Whether all values of {@code c} can be written to a {@code Host} block. */
    public static boolean isSyncable(SshConnection c) {
        return c != null && isValidLabel(c.label)
            && SshCommandBuilder.isValidDestinationPart(c.host) && isValidValue(c.host)
            && (c.user.isEmpty() || (SshCommandBuilder.isValidDestinationPart(c.user) && isValidValue(c.user)))
            && isValidValue(c.identityFile)
            && isValidJumpHost(c.jumpHost)
            && isValidExtraOptions(c.extraOptions);
    }

    /** An option value as written to the config: in double quotes if it has whitespace. */
    static String configValue(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) return "\"" + value + "\"";
        }
        return value;
    }

    /** Split an option line into {keyword, value}, or null if it is blank, a comment, or not an option. */
    private static String[] parseOptionLine(String rawLine) {
        String line = rawLine.trim();
        if (line.isEmpty() || line.startsWith("#")) return null;
        for (int i = 0; i < line.length(); i++) {
            if (Character.isISOControl(line.charAt(i)) && line.charAt(i) != '\t') return null;
        }
        String[] parts = line.split("[ \t=]+", 2);
        if (parts.length != 2 || parts[1].trim().isEmpty() || !KEYWORD.matcher(parts[0]).matches()) return null;
        String keyword = parts[0].toLowerCase(Locale.US);
        if (keyword.equals("host") || keyword.equals("match")) return null;
        return new String[]{parts[0], parts[1].trim()};
    }

    private static boolean isBlankOrComment(String rawLine) {
        String line = rawLine.trim();
        return line.isEmpty() || line.startsWith("#");
    }

    /** One {@code Host} block of an ssh config file. */
    public static final class HostEntry {
        /** The patterns from the {@code Host} line, in order. */
        public final List<String> patterns = new ArrayList<>();
        /** Option keyword (lower-cased) to raw value, in file order. */
        public final LinkedHashMap<String, String> options = new LinkedHashMap<>();

        /** The value of an option, or {@code null}. The keyword match is case-insensitive. */
        public String getOption(String keyword) {
            return options.get(keyword.toLowerCase(java.util.Locale.US));
        }
    }

    /**
     * Parse the {@code Host} blocks of {@code text}. {@code Match} blocks end host-block parsing
     * until the next {@code Host} line; global options before the first {@code Host} line are
     * ignored. Never throws: malformed lines are skipped.
     */
    public static List<HostEntry> parse(String text) {
        List<HostEntry> entries = new ArrayList<>();
        if (text == null || text.isEmpty()) return entries;
        HostEntry current = null;
        boolean inMatch = false;
        for (String rawLine : text.split("\n", -1)) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String keyword;
            String value;
            int eq = line.indexOf('=');
            int sp = indexOfWhitespace(line);
            if (eq != -1 && (sp == -1 || eq < sp)) {
                keyword = line.substring(0, eq).trim();
                value = line.substring(eq + 1).trim();
            } else if (sp != -1) {
                keyword = line.substring(0, sp);
                value = line.substring(sp + 1).trim();
            } else {
                continue;
            }
            if (keyword.equalsIgnoreCase("Host")) {
                inMatch = false;
                current = new HostEntry();
                for (String pattern : value.split("\\s+")) {
                    if (!pattern.isEmpty()) current.patterns.add(pattern);
                }
                if (!current.patterns.isEmpty()) entries.add(current);
                else current = null;
            } else if (keyword.equalsIgnoreCase("Match")) {
                current = null;
                inMatch = true;
            } else if (current != null && !inMatch && !value.isEmpty()) {
                current.options.putIfAbsent(keyword.toLowerCase(java.util.Locale.US), stripQuotes(value));
            }
        }
        return entries;
    }

    /**
     * Convert parsed {@code Host} entries to connections. Entries whose first pattern is not a
     * valid label (like one with a wildcard), or whose values can't be kept, are skipped.
     */
    public static List<SshConnection> toConnections(List<HostEntry> entries) {
        List<SshConnection> connections = new ArrayList<>();
        for (HostEntry entry : entries) {
            if (entry.patterns.isEmpty()) continue;
            String alias = entry.patterns.get(0);
            if (!isValidLabel(alias)) continue;
            String hostName = entry.getOption("hostname");
            if (hostName == null || hostName.isEmpty()) hostName = alias;
            SshConnection connection = new SshConnection();
            connection.label = alias;
            connection.host = hostName;
            connection.user = orEmpty(entry.getOption("user"));
            connection.port = parsePort(entry.getOption("port"));
            // The quotes of a path with spaces were removed by parse().
            connection.identityFile = orEmpty(entry.getOption("identityfile")).trim();
            connection.jumpHost = orEmpty(entry.getOption("proxyjump"));
            connection.syncToConfig = true;
            if (isSyncable(connection)) connections.add(connection);
        }
        return connections;
    }

    /** Render the managed block (including the marker lines) for the synced connections. */
    public static String renderManagedBlock(List<SshConnection> connections) {
        StringBuilder out = new StringBuilder();
        out.append(MANAGED_BEGIN).append('\n');
        boolean any = false;
        for (SshConnection c : connections) {
            // A value that can't be written safely would break every ssh command, so such a
            // connection is left out; the dialog refuses to save one.
            if (!c.syncToConfig || !isSyncable(c)) continue;
            any = true;
            out.append("Host ").append(c.label).append('\n');
            out.append("    HostName ").append(c.host).append('\n');
            if (!c.user.isEmpty()) out.append("    User ").append(c.user).append('\n');
            if (c.port > 0 && c.port != 22) out.append("    Port ").append(c.port).append('\n');
            if (!c.identityFile.isEmpty()) out.append("    IdentityFile ").append(configValue(c.identityFile)).append('\n');
            if (!c.jumpHost.isEmpty()) out.append("    ProxyJump ").append(c.jumpHost).append('\n');
            if (!c.extraOptions.isEmpty()) {
                for (String optionLine : c.extraOptions.split("\n")) {
                    String[] option = parseOptionLine(optionLine);
                    if (option != null) out.append("    ").append(option[0]).append(' ').append(option[1]).append('\n');
                }
            }
        }
        if (!any) out.append("# (no synced connections)\n");
        out.append(MANAGED_END).append('\n');
        return out.toString();
    }

    /**
     * Replace the managed block in {@code existing} config text with the block rendered from
     * {@code connections}, or append it when there is none. All text outside the markers is left
     * untouched, so manual edits are never clobbered.
     *
     * @throws DamagedMarkersException if a marker is there more than once, only one of them is
     *     there, or the end comes before the start, since then the end of the block is not known.
     */
    public static String spliceManagedBlock(String existing, List<SshConnection> connections) throws DamagedMarkersException {
        String block = renderManagedBlock(connections);
        if (existing == null || existing.isEmpty()) return block;
        int begin = existing.indexOf(MANAGED_BEGIN);
        int end = existing.indexOf(MANAGED_END);
        if (begin == -1 && end == -1) {
            String trimmed = existing.endsWith("\n") ? existing : existing + "\n";
            return trimmed + "\n" + block;
        }
        if (begin == -1 || end == -1 || end < begin
            || existing.indexOf(MANAGED_BEGIN, begin + 1) != -1 || existing.indexOf(MANAGED_END, end + 1) != -1) {
            throw new DamagedMarkersException();
        }
        int endOfLine = existing.indexOf('\n', end);
        String after = endOfLine == -1 ? "" : existing.substring(endOfLine + 1);
        String before = existing.substring(0, begin);
        if (!before.isEmpty() && !before.endsWith("\n")) before += "\n";
        String result = before + block + after;
        if (!result.endsWith("\n")) result += "\n";
        return result;
    }

    /**
     * Get the new config text for {@code connections}, or {@code null} if the file does not need
     * to be written: the text would not change, or no connection is synced and the file has no
     * managed block to update.
     *
     * @param existing The current text of the file, or {@code null} if there is no file.
     */
    public static String updatedConfig(String existing, List<SshConnection> connections) throws DamagedMarkersException {
        boolean anySynced = false;
        for (SshConnection c : connections) {
            if (c.syncToConfig && isSyncable(c)) {
                anySynced = true;
                break;
            }
        }
        boolean hasBlock = existing != null && (existing.contains(MANAGED_BEGIN) || existing.contains(MANAGED_END));
        if (!anySynced && !hasBlock) return null;
        String updated = spliceManagedBlock(existing == null ? "" : existing, connections);
        return updated.equals(existing) ? null : updated;
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t') return i;
        }
        return -1;
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private static int parsePort(String value) {
        if (value == null) return 0;
        try {
            int port = Integer.parseInt(value.trim());
            return port > 0 && port <= 65535 ? port : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Get an unmodifiable view hook for callers that need the map type; kept for tests. */
    static Map<String, String> optionsOf(HostEntry entry) {
        return Collections.unmodifiableMap(entry.options);
    }
}
