package app.salt.asr;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DictationPrefs {
    static final String HOTWORDS = "hotwords";
    static final String CORRECTIONS = "corrections";
    static final String LANGUAGE = "language";
    static final String PUNCTUATION = "punctuation";
    static final String PUNCTUATION_MODE = "punctuation_mode";
    static final String AUTO_STOP = "auto_stop";
    static final String BLUETOOTH_MIC = "bluetooth_mic";
    static final String FIRST_SPEAKER = "first_speaker";
    static final String AUTO_START = "auto_start";
    static final String RETURN_TO_KEYBOARD = "return_to_keyboard";
    static final String AUTO_LEARN = "auto_learn_on_commit";
    static final String PERSONAL = "personal";
    private static Options cached;

    private static final String[] LANGUAGES = {
            "zh:Chinese", "yue:Cantonese", "en:English", "ja:Japanese", "ko:Korean", "vi:Vietnamese",
            "ar:Arabic", "cs:Czech", "da:Danish", "de:German", "el:Greek", "es:Spanish", "fa:Persian",
            "fi:Finnish", "fil:Filipino", "fr:French", "hi:Hindi", "hu:Hungarian", "id:Indonesian",
            "it:Italian", "mk:Macedonian", "ms:Malay", "nl:Dutch", "pl:Polish", "pt:Portuguese",
            "ro:Romanian", "ru:Russian", "sv:Swedish", "th:Thai", "tr:Turkish"
    };
    private static final Pattern TERMINAL_PUNCTUATION =
            Pattern.compile("(?<![\\p{IsLatin}\\p{N}])[.!?,;:]+|[.!?,;:]+(?![\\p{IsLatin}\\p{N}])|[，。！？；：、…]");
    private static final Pattern LATIN = Pattern.compile("[\\p{IsLatin}\\p{N}_]");

    record Language(String tag, String modelName, String title) {}
    private record Correction(String heard, String replacement, Pattern pattern) {}
    enum Punctuation {
        KEEP("保留标点"), TRIM_END("末尾不加标点"), NONE("不保留标点");
        final String title;
        Punctuation(String title) { this.title = title; }
    }

    private static final Pattern ENDING = Pattern.compile("[，。！？；：、…,.!?;:؟۔।]+$");

    static String withoutEnding(String text) { return ENDING.matcher(text).replaceFirst(""); }

    record Output(String original, String corrected, String ending) {
        Output(String original, String corrected) { this(original, corrected, ""); }
    }
    record Options(String language, String hotwords, boolean autoStop, boolean firstSpeaker,
                   boolean bluetoothMic, Punctuation punctuation, List<Correction> corrections) {
        Output format(String text) {
            String original = text.trim();
            String corrected = applyCorrections(original, corrections).trim();
            if (corrected.contains("点") || corrected.contains(".")) {
                corrected = normalizeVersions(corrected, hotwords);
            }
            if (punctuation == Punctuation.NONE) {
                corrected = TERMINAL_PUNCTUATION.matcher(corrected).replaceAll("").trim();
            } else if (punctuation == Punctuation.TRIM_END) {
                Matcher ending = ENDING.matcher(corrected);
                if (ending.find() && original.endsWith(ending.group())) {
                    return new Output(original, corrected.substring(0, ending.start()).trim(), ending.group());
                }
            }
            return new Output(original, corrected);
        }

        Options withLanguage(String override) {
            return new Options(override, hotwords, autoStop, firstSpeaker, bluetoothMic, punctuation, corrections);
        }
    }

    static SharedPreferences get(Context context) {
        return context.getSharedPreferences("dictation", Context.MODE_PRIVATE);
    }

    static List<Language> languages() {
        // Language names follow the model prompt; visible labels follow the UI locale.
        List<Language> languages = new ArrayList<>();
        languages.add(new Language("", "", "自动检测"));
        for (String entry : LANGUAGES) {
            String[] fields = entry.split(":");
            String title = switch (fields[0]) {
                case "zh" -> "普通话";
                case "yue" -> "粤语";
                default -> Locale.forLanguageTag(fields[0]).getDisplayLanguage(Locale.SIMPLIFIED_CHINESE);
            };
            languages.add(new Language(fields[0], fields[1], title));
        }
        return languages;
    }

    static Language languageForTag(String tag) {
        List<Language> languages = languages();
        if (tag == null || tag.isEmpty()) return languages.get(0);
        Locale locale = Locale.forLanguageTag(tag.replace('_', '-'));
        String code = locale.getLanguage();
        if ("cmn".equals(code)) code = "zh";
        for (Language language : languages) {
            if (language.tag().equals(code)) return language;
        }
        return languages.get(0);
    }

    static Options options(Context context) {
        SharedPreferences prefs = SharedConfig.active(context);
        if (cached == null) {
            SharedPreferences local = get(context);
            // Keep previously disabled manual words inactive until the user opts in.
            String personal = local.getBoolean("learn", true) || local.getBoolean(AUTO_LEARN, false)
                    ? local.getString(PERSONAL, "") : "";
            cached = new Options(languageForTag(prefs.getString(LANGUAGE, "")).modelName(),
                    hotwordsCsv(prefs.getString(HOTWORDS, "") + "\n" + personal),
                    prefs.getBoolean(AUTO_STOP, true), local.getBoolean(FIRST_SPEAKER, false),
                    local.getBoolean(BLUETOOTH_MIC, false), punctuation(prefs),
                    parseCorrections(prefs.getString(CORRECTIONS, "")));
        }
        return cached;
    }

    static void invalidate() {
        cached = null;
    }

    static void remember(Context context, List<String> corrections) {
        if (corrections.isEmpty()) return;
        SharedPreferences prefs = get(context);
        if (!prefs.getBoolean(AUTO_LEARN, false)) return;
        Set<String> words = new LinkedHashSet<>();
        for (int i = corrections.size() - 1; i >= 0 && words.size() < 16; i--) {
            words.add(corrections.get(i));
        }
        for (String old : prefs.getString(PERSONAL, "").split("\\R")) {
            if (words.size() == 16) break;
            if (!old.isEmpty()) words.add(old);
        }
        prefs.edit().putString(PERSONAL, String.join("\n", words)).remove("learn").apply();
        invalidate();
    }

    static Punctuation punctuation(SharedPreferences prefs) {
        Punctuation fallback = prefs.getBoolean(PUNCTUATION, true) ? Punctuation.KEEP : Punctuation.NONE;
        return Punctuation.valueOf(prefs.getString(PUNCTUATION_MODE, fallback.name()));
    }

    static String hotwordsCsv(String input) {
        Set<String> words = new LinkedHashSet<>();
        int characters = 0;
        String[] lines = input.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String word = lines[i].trim();
            if (word.isEmpty() || words.contains(word)) continue;
            if (word.contains(",") || word.contains("<") || word.contains(">") || word.length() > 32) {
                throw new IllegalArgumentException("hotwords.txt 第 " + (i + 1) + " 行：最多 32 个字符，不能含英文逗号或尖括号。");
            }
            if (words.size() >= 16 || characters + word.length() > 160) continue;
            words.add(word);
            characters += word.length();
        }
        return String.join(",", words);
    }

    static void validateCorrections(String input) {
        parseCorrections(input);
    }

    private static final Pattern VERSION = Pattern.compile("([A-Za-z][A-Za-z0-9]*[ -]?)([0-9]+(?:\\.[0-9]+)+)");

    // Require a named, configured product. Standalone numbers and times stay literal.
    private static String normalizeVersions(String text, String csv) {
        for (String word : csv.split(",")) {
            Matcher version = VERSION.matcher(word);
            if (!version.matches()) continue;
            String name = version.group(1).replaceAll("[ -]$", "");
            StringBuilder expression = new StringBuilder("(?i)(?<![a-z0-9])")
                    .append(Pattern.quote(name)).append("[ -]?");
            for (char c : version.group(2).toCharArray()) {
                if (c == '.') expression.append("[.点]");
                else expression.append('[').append(c).append("零一二三四五六七八九".charAt(c - '0')).append(']');
            }
            text = text.replaceAll(expression + "(?![a-z0-9零一二三四五六七八九]|[.点][0-9零一二三四五六七八九])", word);
        }
        return text;
    }

    private static List<Correction> parseCorrections(String input) {
        Set<String> seen = new HashSet<>();
        List<Correction> rules = new ArrayList<>();
        String[] lines = input.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().isEmpty()) continue;
            String[] pair = lines[i].split("=>", 2);
            String heard = pair[0].trim();
            if (heard.isEmpty() || pair.length != 2 || !seen.add(heard.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("corrections.txt 第 " + (i + 1) + " 行无效：请填写不重复的“误识别词 => 正确词”。");
            }
            String left = LATIN.matcher(heard.substring(0, 1)).matches() ? "(?<![\\p{IsLatin}\\p{N}_])" : "";
            String right = LATIN.matcher(heard.substring(heard.length() - 1)).matches() ? "(?![\\p{IsLatin}\\p{N}_])" : "";
            Pattern pattern = Pattern.compile(left + Pattern.quote(heard) + right,
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            rules.add(new Correction(heard, pair[1].trim(), pattern));
        }
        rules.sort(Comparator.comparingInt((Correction rule) -> rule.heard().length()).reversed());
        return rules;
    }

    private static String applyCorrections(String text, List<Correction> rules) {
        if (rules.isEmpty()) return text;
        StringBuilder output = new StringBuilder(text.length());
        int start = 0;
        while (start < text.length()) {
            Correction next = null;
            int left = text.length();
            int right = left;
            for (Correction rule : rules) {
                Matcher match = rule.pattern().matcher(text);
                if (match.find(start) && match.start() < left) {
                    next = rule;
                    left = match.start();
                    right = match.end();
                }
            }
            output.append(text, start, left);
            if (next != null) output.append(next.replacement());
            start = right;
        }
        return output.toString();
    }
}
