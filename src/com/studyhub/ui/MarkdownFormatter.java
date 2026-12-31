package com.studyhub.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight, zero-dependency Markdown-to-Swing-HTML formatter supporting fenced code blocks,
 * inline code, **bold**, *italic*, URL highlighting, and safe Ctrl+F search hit highlighting.
 */
public final class MarkdownFormatter {

    private static final Pattern FENCED_CODE = Pattern.compile("```(?:[A-Za-z0-9_+.-]+)?\\R?([\\s\\S]*?)```");
    private static final Pattern INLINE_CODE = Pattern.compile("`([^`\\r\\n]+)`");
    private static final Pattern BOLD = Pattern.compile("\\*\\*([^*\\r\\n]+)\\*\\*");
    private static final Pattern ITALIC = Pattern.compile("(?<!\\*)\\*([^*\\r\\n]+)\\*(?!\\*)");
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[\\w\\-\\.~:/?#\\[\\]@!$&'()*+,;=%]+", Pattern.CASE_INSENSITIVE);

    private MarkdownFormatter() {}

    public static String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static String findFirstUrl(String text) {
        if (text == null) return null;
        Matcher m = URL_PATTERN.matcher(text);
        return m.find() ? m.group() : null;
    }

    public static String toHtml(String rawText, String searchQuery) {
        if (rawText == null || rawText.isEmpty()) return "";
        List<String> placeholders = new ArrayList<>();

        // 1. Pull out fenced code blocks first so inline formatting never touches code
        Matcher fenceMatcher = FENCED_CODE.matcher(rawText);
        StringBuilder stage1 = new StringBuilder();
        while (fenceMatcher.find()) {
            String code = fenceMatcher.group(1);
            String escapedCode = applyHighlight(escapeHtml(code), searchQuery).replace("\n", "<br/>");
            String html = "<div style='background-color:#1E1F22;border:1px solid #3F4147;"
                + "padding:6px 8px;margin:4px 0;font-family:Monospaced;font-size:12px;color:#D8DEE9;'>"
                + escapedCode + "</div>";
            placeholders.add(html);
            fenceMatcher.appendReplacement(stage1, Matcher.quoteReplacement("\u0000BLOCK" + (placeholders.size() - 1) + "\u0000"));
        }
        fenceMatcher.appendTail(stage1);

        // 2. Pull out inline code spans
        Matcher inlineMatcher = INLINE_CODE.matcher(stage1.toString());
        StringBuilder stage2 = new StringBuilder();
        while (inlineMatcher.find()) {
            String code = applyHighlight(escapeHtml(inlineMatcher.group(1)), searchQuery);
            String html = "<code style='background-color:#1E1F22;font-family:Monospaced;color:#E5E9F0;'>&nbsp;"
                + code + "&nbsp;</code>";
            placeholders.add(html);
            inlineMatcher.appendReplacement(stage2, Matcher.quoteReplacement("\u0000BLOCK" + (placeholders.size() - 1) + "\u0000"));
        }
        inlineMatcher.appendTail(stage2);

        // 3. Escape remaining text and format bold, italic, URLs, and line breaks
        String escaped = escapeHtml(stage2.toString());
        escaped = applyHighlight(escaped, searchQuery);

        // Protect highlight spans from being broken by URL styling
        List<String> urlPlaceholders = new ArrayList<>();
        Matcher urlMatcher = URL_PATTERN.matcher(escaped);
        StringBuilder stage3 = new StringBuilder();
        while (urlMatcher.find()) {
            String matched = urlMatcher.group();
            urlPlaceholders.add("<span style='color:#7289DA;text-decoration:underline;'>" + matched + "</span>");
            urlMatcher.appendReplacement(stage3, Matcher.quoteReplacement("\u0000URL" + (urlPlaceholders.size() - 1) + "\u0000"));
        }
        urlMatcher.appendTail(stage3);
        escaped = stage3.toString();

        escaped = BOLD.matcher(escaped).replaceAll("<b>$1</b>");
        escaped = ITALIC.matcher(escaped).replaceAll("<i>$1</i>");
        escaped = escaped.replace("\n", "<br/>");

        // Restore URLs and code blocks
        for (int i = 0; i < urlPlaceholders.size(); i++) {
            escaped = escaped.replace("\u0000URL" + i + "\u0000", urlPlaceholders.get(i));
        }
        for (int i = 0; i < placeholders.size(); i++) {
            escaped = escaped.replace("\u0000BLOCK" + i + "\u0000", placeholders.get(i));
        }
        return escaped;
    }

    private static String applyHighlight(String escapedText, String query) {
        if (query == null || query.isEmpty()) return escapedText;
        String escapedQuery = escapeHtml(query);
        return escapedText.replaceAll("(?i)" + Pattern.quote(escapedQuery),
            "<span style='background-color:#F0B232;color:#111214;'>$0</span>");
    }
}
