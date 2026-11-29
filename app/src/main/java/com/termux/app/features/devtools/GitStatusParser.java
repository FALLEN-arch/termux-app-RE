package com.termux.app.features.devtools;

import java.util.ArrayList;
import java.util.List;

/**
 * Parses {@code git status --porcelain=v2 -b -z} output, see {@link GitCommands#status(String)}.
 * With {@code -z} the records end with NUL and paths are not quoted, so names with spaces,
 * newlines or non-ASCII characters come through as they are.
 *
 * <p>Pure Java, no Android dependencies, so it is unit tested on the JVM.
 */
public final class GitStatusParser {

    private GitStatusParser() {}

    /** One changed path. */
    public static final class Entry {
        /** Raw two-letter status: X (index) + Y (worktree), e.g. {@code "M."}, {@code ".M"}, {@code "??"}, {@code "UU"}. */
        public final String xy;
        /** Path, relative to the repository root. */
        public final String path;
        /** Original path for renames/copies, or {@code null}. */
        public final String origPath;
        /** Whether the path has a merge conflict that still has to be resolved. */
        public final boolean conflict;

        Entry(String xy, String path, String origPath) {
            this(xy, path, origPath, false);
        }

        Entry(String xy, String path, String origPath, boolean conflict) {
            this.xy = xy;
            this.path = path;
            this.origPath = origPath;
            this.conflict = conflict;
        }

        /** Whether the index (staged) side differs from HEAD. Never true for a conflict. */
        public boolean isStaged() {
            return !conflict && !xy.isEmpty() && xy.charAt(0) != '.' && xy.charAt(0) != ' ' && xy.charAt(0) != '?' && xy.charAt(0) != '!';
        }

        /** Whether the worktree (unstaged) side differs from the index. Never true for a conflict. */
        public boolean isUnstaged() {
            if (conflict || xy.length() < 2) return false;
            char worktree = xy.charAt(1);
            return worktree != '.' && worktree != ' ' && worktree != '?' && worktree != '!';
        }

        public boolean isUntracked() {
            return xy.equals("??");
        }

        @Override
        public String toString() {
            return xy + " " + path + (origPath != null ? " <- " + origPath : "");
        }
    }

    /** Parsed status of one repository. */
    public static final class Status {
        /** Commit HEAD points at, or {@code "(initial)"} with no commits. */
        public String branchOid = "";
        /** Branch name, or {@code "(detached)"}. */
        public String branchHead = "";
        /** Upstream branch, or empty. */
        public String upstream = "";
        public int ahead;
        public int behind;
        public final List<Entry> entries = new ArrayList<>();

        public List<Entry> staged() {
            return filter(true);
        }

        public List<Entry> unstaged() {
            return filter(false);
        }

        private List<Entry> filter(boolean wantStaged) {
            List<Entry> out = new ArrayList<>();
            for (Entry e : entries) {
                if (e.isUntracked() || e.conflict) continue;
                if (wantStaged ? e.isStaged() : e.isUnstaged()) out.add(e);
            }
            return out;
        }

        public List<Entry> untracked() {
            List<Entry> out = new ArrayList<>();
            for (Entry e : entries) {
                if (e.isUntracked()) out.add(e);
            }
            return out;
        }

        /** Paths with an unresolved merge conflict. */
        public List<Entry> conflicted() {
            List<Entry> out = new ArrayList<>();
            for (Entry e : entries) {
                if (e.conflict) out.add(e);
            }
            return out;
        }

        /** Short branch description, like {@code "main ↑2 ↓1"} or {@code "main"}. */
        public String describeBranch() {
            StringBuilder out = new StringBuilder(branchHead);
            if (ahead > 0 || behind > 0) {
                out.append(" \u2191").append(ahead).append(" \u2193").append(behind);
            }
            return out.toString();
        }
    }

    /** Parse porcelain v2 {@code -z} output. Never throws: malformed records are skipped. */
    public static Status parse(String output) {
        Status status = new Status();
        if (output == null || output.isEmpty()) return status;
        String[] records = output.split("\0", -1);
        for (int i = 0; i < records.length; i++) {
            String record = records[i];
            if (record.startsWith("# branch.oid ")) {
                status.branchOid = record.substring("# branch.oid ".length()).trim();
            } else if (record.startsWith("# branch.head ")) {
                status.branchHead = record.substring("# branch.head ".length()).trim();
            } else if (record.startsWith("# branch.upstream ")) {
                status.upstream = record.substring("# branch.upstream ".length()).trim();
            } else if (record.startsWith("# branch.ab ")) {
                int[] ab = parseAheadBehind(record.substring("# branch.ab ".length()).trim());
                status.ahead = ab[0];
                status.behind = ab[1];
            } else if (record.startsWith("1 ")) {
                // 1 XY sub mH mI mW hH hI path
                String[] fields = record.split(" ", 9);
                if (fields.length == 9 && fields[1].length() == 2 && !fields[8].isEmpty()) {
                    status.entries.add(new Entry(fields[1], fields[8], null));
                }
            } else if (record.startsWith("2 ")) {
                // 2 XY sub mH mI mW hH hI Xscore path, then the original path as the next record.
                String[] fields = record.split(" ", 10);
                String orig = i + 1 < records.length ? records[++i] : null;
                if (fields.length == 10 && fields[1].length() == 2 && !fields[9].isEmpty()) {
                    status.entries.add(new Entry(fields[1], fields[9], orig == null || orig.isEmpty() ? null : orig));
                }
            } else if (record.startsWith("u ")) {
                // u XY sub m1 m2 m3 mW h1 h2 h3 path
                String[] fields = record.split(" ", 11);
                if (fields.length == 11 && fields[1].length() == 2 && !fields[10].isEmpty()) {
                    status.entries.add(new Entry(fields[1], fields[10], null, true));
                }
            } else if ((record.startsWith("? ") || record.startsWith("! ")) && record.length() > 2) {
                status.entries.add(new Entry(record.substring(0, 1) + record.substring(0, 1), record.substring(2), null));
            }
        }
        return status;
    }

    private static int[] parseAheadBehind(String value) {
        // Like "+2 -1".
        int ahead = 0;
        int behind = 0;
        for (String token : value.split("\\s+")) {
            try {
                if (token.startsWith("+")) ahead = Integer.parseInt(token.substring(1));
                else if (token.startsWith("-")) behind = Integer.parseInt(token.substring(1));
            } catch (NumberFormatException e) {
                // Keep what was parsed so far.
            }
        }
        return new int[]{ahead, behind};
    }
}
