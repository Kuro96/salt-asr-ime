package app.salt.asr;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.List;

/** One recording's raw transcript. Only the decode worker advances the window. */
final class SpeechWindow {
    private static final int RATE = DictationSession.SAMPLE_RATE;
    private static final int FRAME = DictationSession.WINDOW;
    private static final int MAX_OVERLAP = RATE * 3;
    private static final Pattern UNIT = Pattern.compile("[\\p{IsLatin}\\p{N}]+|[\\p{L}\\p{M}]");
    private static final Pattern INCOMPLETE = Pattern.compile("(?:[，、,:：;；]|因为|如果|然后|但是|还有|或者|\\b(?:and|but|because|or|if))$", Pattern.CASE_INSENSITIVE);

    private DictationPrefs.Options options;
    private final boolean[] sound = new boolean[DictationSession.LIMIT_SECONDS * RATE / FRAME];
    private int firstFrame;
    private String prefix = "";
    private boolean unaligned;
    private volatile String text = "";
    private int end;
    private int overlapStart;

    // The detector only marks new frames. The worker reads frames up to its snapshot.
    void markSound(int offset) {
        sound[offset / FRAME] = true;
    }

    boolean unfinished() {
        return INCOMPLETE.matcher(text).find();
    }

    void streamingPreview(String preview) {
        text = preview;
    }

    int start(DictationPrefs.Options current, int first, int confirmed, int until, int span) {
        if (current != options) {
            options = current;
            text = prefix = "";
            unaligned = false;
            firstFrame = end = first;
        }
        // The detector can confirm the pause after the preview has already returned.
        if (end == confirmed && !unfinished()) {
            firstFrame = end;
            prefix = text;
        }
        if (canExtend(firstFrame, end)) {
            if (unaligned) return end - MAX_OVERLAP;
            // Don't truncate the overlap when the worker missed a preview.
            if (until - end > span - RATE * 3 / 2) return overlapStart;
            return Math.max(overlapStart, until - span);
        }
        return firstFrame;
    }

    static boolean canExtend(int first, int end) {
        return end - first >= MAX_OVERLAP;
    }

    int firstFrame() { return firstFrame; }

    String reuse(float[] audio, int until) {
        if (until <= end) return text;
        // A manual stop may include digital silence after the last decoded frame.
        for (int i = end; i < until; i++) {
            if (audio[i] != 0) return "";
        }
        return text;
    }

    String merge(int from, int until, String words) {
        words = words.trim();
        if (words.isEmpty()) return "";
        String next;
        if (from == firstFrame) {
            next = join(prefix, words);
        } else {
            next = stitch(text, words);
        }
        unaligned = next.isEmpty();
        if (next.isEmpty()) return "";
        // Leave about six units for a three-unit match plus uncertain words at the edges.
        Matcher units = UNIT.matcher(words);
        int count = 0;
        while (units.find()) count++;
        int needed = Math.max(RATE * 3 / 2, Math.min(RATE * 2, (until - from) * 6 / Math.max(1, count)));
        // A pause contributes no words to the match. Reach past it, within a bounded window.
        overlapStart = until / FRAME * FRAME;
        while (needed > 0 && overlapStart - FRAME >= Math.max(firstFrame, until - MAX_OVERLAP)) {
            overlapStart -= FRAME;
            if (sound[overlapStart / FRAME]) needed -= FRAME;
        }
        end = until;
        text = next;
        return next;
    }

    // Preserve word boundaries across pauses, including Latin/CJK transitions.
    private static String join(String left, String right) {
        if (left.isEmpty()) return right;
        int a = left.codePointBefore(left.length()), b = right.codePointAt(0);
        boolean space = Character.isLetterOrDigit(b) && (".,!?;:".indexOf(a) >= 0
                || Character.isLetterOrDigit(a) && !(cjk(a) && cjk(b)));
        return left + (space ? " " : "") + right;
    }

    private static boolean cjk(int point) {
        return switch (Character.UnicodeScript.of(point)) {
            case HAN, HIRAGANA, KATAKANA -> true;
            default -> false;
        };
    }

    // Compare complete words / CJK characters. Retain the newer punctuation at the seam.
    // A weak or ambiguous match requests a wider decode rather than guessing a cut.
    static String stitch(String previous, String next) {
        List<String> left = new ArrayList<>(), right = new ArrayList<>();
        List<Integer> before = new ArrayList<>(), after = new ArrayList<>();
        Matcher a = UNIT.matcher(previous), b = UNIT.matcher(next);
        while (a.find()) { left.add(a.group()); before.add(a.start()); }
        while (b.find()) { right.add(b.group()); after.add(b.start()); }
        int best = 2;
        String result = "";
        for (int i = Math.max(0, left.size() - 20); i <= left.size() - 3; i++) {
            for (int j = 0; j < Math.min(4, right.size()); j++) {
                int n = 0;
                while (i + n < left.size() && j + n < right.size()
                        && left.get(i + n).equalsIgnoreCase(right.get(j + n))) n++;
                if (n < best || i + n < left.size() - 2) continue;
                if (j + n == right.size() && i + n != left.size()) continue;
                String merged = previous.substring(0, before.get(i + n - 1)) + next.substring(after.get(j + n - 1));
                if (n > best) {
                    best = n;
                    result = merged;
                } else if (!result.equals(merged)) result = "";
            }
        }
        return result;
    }
}
