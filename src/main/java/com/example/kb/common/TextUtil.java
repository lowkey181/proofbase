package com.example.kb.common;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TextUtil {

    private static final Pattern CJK = Pattern.compile("[\\u4e00-\\u9fff]");
    private static final Pattern ASCII_WORD = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.\\-]*");
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[。！？!?；;\\n])");

    private TextUtil() {
    }

    /** 全角转半角、去首尾空白、合并连续空白。 */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c == '\u3000') {
                sb.append(' ');
            } else if (c >= '\uFF01' && c <= '\uFF5E') {
                sb.append((char) (c - 0xFEE0));
            } else {
                sb.append(c);
            }
        }
        return sb.toString().trim().replaceAll("\\s+", " ");
    }

    public static String normalizeLower(String text) {
        return normalize(text).toLowerCase();
    }

    /** token 估算：每个中文字符算 1 个 token，英文约 4 个字符算 1 个 token。 */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                cjk++;
            } else if (!Character.isWhitespace(c)) {
                other++;
            }
        }
        return cjk + (int) Math.ceil(other / 4.0);
    }

    public static int cjkCount(String text) {
        if (text == null) {
            return 0;
        }
        Matcher m = CJK.matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    /** 词法打分用的词项：小写英文单词 + 中文二元组（单字片段则取单字）。 */
    public static List<String> terms(String text) {
        String norm = normalizeLower(text);
        Set<String> out = new LinkedHashSet<>();
        Matcher m = ASCII_WORD.matcher(norm);
        while (m.find()) {
            out.add(m.group());
        }
        StringBuilder cjkRun = new StringBuilder();
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                cjkRun.append(c);
            } else {
                addCjkTerms(cjkRun, out);
                cjkRun.setLength(0);
            }
        }
        addCjkTerms(cjkRun, out);
        return new ArrayList<>(out);
    }

    private static void addCjkTerms(StringBuilder run, Set<String> out) {
        int n = run.length();
        if (n == 0) {
            return;
        }
        if (n == 1) {
            out.add(run.toString());
            return;
        }
        for (int i = 0; i < n - 1; i++) {
            out.add(run.substring(i, i + 2));
        }
    }

    public static List<String> splitSentences(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        for (String part : SENTENCE_SPLIT.split(text)) {
            String s = part.trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    public static String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, Math.max(0, maxChars)) + "…";
    }

    public static boolean containsIgnoreCase(String haystack, String needle) {
        if (haystack == null || needle == null || needle.isEmpty()) {
            return false;
        }
        return haystack.toLowerCase().contains(needle.toLowerCase());
    }

    /** 内容对查询中不同中文实词（去掉虚词）的覆盖率。 */
    public static double unigramCoverage(String query, String content) {
        String q = normalizeLower(query);
        String c = content == null ? "" : content.toLowerCase();
        java.util.Set<Character> chars = new LinkedHashSet<>();
        for (int i = 0; i < q.length(); i++) {
            char ch = q.charAt(i);
            if (ch >= '\u4e00' && ch <= '\u9fff' && STOP_CHARS.indexOf(ch) < 0) {
                chars.add(ch);
            }
        }
        if (chars.isEmpty()) {
            return 0.0;
        }
        int hit = 0;
        for (char ch : chars) {
            if (c.indexOf(ch) >= 0) {
                hit++;
            }
        }
        return (double) hit / chars.size();
    }

    private static final String STOP_CHARS = "的了吗呢么怎什哪谁几多少请分别和与及是在有能可会要对把被为以于之其这那哪个们时候";

    public static double lexicalCoverage(String query, String content) {
        List<String> q = terms(query);
        if (q.isEmpty()) {
            return 0.0;
        }
        String lower = content == null ? "" : content.toLowerCase();
        int hit = 0;
        for (String t : q) {
            if (lower.contains(t)) {
                hit++;
            }
        }
        return (double) hit / q.size();
    }
}
