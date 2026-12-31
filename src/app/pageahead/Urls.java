/*
 * Changelog
 * 0.4.0  Chapter number from page titles; local addresses for imported pages.
 * 0.2.0  New file. URL, chapter and folder-name rules moved out of MainActivity.
 */
package app.pageahead;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure Java (no Android imports) so it can be tested on a desktop JVM. */
final class Urls {
    private Urls() { }

    private static final Pattern CHAPTER_SEG = Pattern.compile(
            "(?i)^(?:chapter|chap|ch|episode|ep)[-_.]?(\\d+)(?:[-_.](\\d+))?(?:$|[-_.].*)");
    private static final Pattern CHAPTER_IN_SLUG = Pattern.compile(
            "(?i)^(.+?)[-_](?:chapter|chap|episode)[-_]?(\\d+)(?:[-_.](\\d+))?(?:$|[-_.].*)");
    private static final String MARKERS =
            "|webtoon|manga|manhwa|manhua|comic|comics|series|title|book|novel|read|";

    static URI parse(String url) {
        if (url == null) return null;
        String u = url.trim().replace(" ", "%20").replace("|", "%7C");
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        try {
            URI uri = new URI(u);
            return uri.getScheme() == null || uri.getHost() == null ? null : uri;
        } catch (Exception e) {
            return null;
        }
    }

    static String host(String url) {
        URI u = parse(url);
        if (u == null) return "";
        String h = u.getHost().toLowerCase(Locale.US);
        return h.startsWith("www.") ? h.substring(4) : h;
    }

    private static List<String> segments(URI u) {
        List<String> out = new ArrayList<String>();
        if (u.getRawPath() != null) {
            for (String s : u.getRawPath().split("/")) if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static String cleanQuery(URI u) {
        if (u.getRawQuery() == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String part : u.getRawQuery().split("&")) {
            if (part.isEmpty() || part.startsWith("__cf_")) continue;
            sb.append(sb.length() == 0 ? '?' : '&').append(part);
        }
        return sb.toString();
    }

    /** Lookup key only. Never load this: sites may redirect it back and loop. */
    static String key(String url) {
        URI u = parse(url);
        if (u == null) return url == null ? "" : url.trim();
        StringBuilder sb = new StringBuilder("https://").append(host(url));
        for (String s : segments(u)) sb.append('/').append(s);
        return sb.append(cleanQuery(u)).toString();
    }

    private static String label(Matcher m, int a, int b) {
        return m.group(b) == null ? m.group(a) : m.group(a) + "." + m.group(b);
    }

    /** "chapter-24-5" gives "24.5"; null when the URL is not a chapter. */
    static String chapter(String url) {
        URI u = parse(url);
        if (u == null) return null;
        List<String> seg = segments(u);
        for (int i = seg.size() - 1; i >= 0; i--) {
            Matcher m = CHAPTER_SEG.matcher(seg.get(i));
            if (m.matches()) return label(m, 1, 2);
            m = CHAPTER_IN_SLUG.matcher(seg.get(i));
            if (m.matches()) return label(m, 2, 3);
            if (i > 0 && seg.get(i - 1).equalsIgnoreCase("chapter")
                    && seg.get(i).matches("\\d+(\\.\\d+)?")) return seg.get(i);
        }
        return null;
    }

    /** Identity of the title folder: host plus the series part of the path. */
    static String seriesKey(String url) {
        URI u = parse(url);
        if (u == null) return "";
        List<String> seg = segments(u);
        int end = -1;
        String last = null;
        for (int i = 0; i + 1 < seg.size() && end < 0; i++) {
            if (MARKERS.contains("|" + seg.get(i).toLowerCase(Locale.US) + "|")) end = i + 2;
        }
        for (int i = 0; i < seg.size() && end < 0; i++) {
            Matcher m = CHAPTER_IN_SLUG.matcher(seg.get(i));
            if (CHAPTER_SEG.matcher(seg.get(i)).matches()
                    || (seg.get(i).equalsIgnoreCase("chapter") && i + 1 < seg.size())) {
                end = i;
            } else if (m.matches()) {
                end = i;
                last = m.group(1);
            }
        }
        if (end < 0) end = seg.size();
        StringBuilder sb = new StringBuilder(host(url));
        for (int i = 0; i < end; i++) sb.append('/').append(seg.get(i).toLowerCase(Locale.US));
        if (last != null) sb.append('/').append(last.toLowerCase(Locale.US));
        return sb.toString();
    }

    /** Fallback name from the slug, used only when the page gives no title. */
    static String nameFromKey(String seriesKey) {
        String slug = seriesKey.substring(seriesKey.lastIndexOf('/') + 1);
        StringBuilder sb = new StringBuilder();
        for (String w : slug.replace('-', ' ').replace('_', ' ').trim().split("\\s+")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.length() == 0 ? slug : sb.toString();
    }

    static String cleanTitle(String pageTitle, String url) {
        if (pageTitle == null) return "";
        String site = host(url);
        if (site.indexOf('.') > 0) site = site.substring(0, site.indexOf('.'));
        String s = pageTitle.trim().split("\\s*[|\\u2013\\u2014]\\s*")[0];
        s = s.replaceAll("(?i)^read\\s+", "");
        s = s.replaceAll("(?i)[\\s\\-:,]*\\b(chapter|episode|ch\\.)\\s*\\d.*$", "");
        if (!site.isEmpty()) s = s.replaceAll("(?i)\\s+-\\s+" + Pattern.quote(site) + "\\b.*$", "");
        s = s.replaceAll("(?i)(\\s+(online|free|manhwa|manga|manhua|webtoon))+$", "");
        return s.trim();
    }

    /** Host used for imported pages that carry no web address. Never loaded. */
    static final String LOCAL = "local.invalid";

    static String chapterInTitle(String title) {
        Matcher m = Pattern.compile("(?i)\\b(?:chapter|chap|episode|ch\\.?)[\\s._-]*(\\d+(?:\\.\\d+)?)")
                .matcher(title);
        return m.find() ? m.group(1) : null;
    }

    /** Letters and digits only, for matching the same title written differently. */
    static String norm(String title) {
        return title.toLowerCase(Locale.US).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    static String localUrl(String name, String chapter, String fileName) {
        String slug = name.toLowerCase(Locale.US).replaceAll("[^\\p{L}\\p{N}]+", "-")
                .replaceAll("^-+|-+$", "");
        String last = chapter != null ? "chapter-" + chapter.replace('.', '-')
                : "page-" + Integer.toHexString(fileName.hashCode());
        return "https://" + LOCAL + "/series/" + (slug.isEmpty() ? "imported" : slug) + "/" + last;
    }

    static String folderName(String title) {
        String s = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ")
                .replaceAll("\\s+", " ").trim().replaceAll("^\\.+", "");
        if (s.length() > 60) s = s.substring(0, 60).trim();
        return s.isEmpty() ? "Untitled" : s;
    }

    static String guessNext(String url) {
        Matcher m = Pattern.compile("(?i)(chapter[-_/])(\\d+)(?![-_.]?\\d)").matcher(url);
        if (!m.find()) return "";
        return url.substring(0, m.start()) + m.group(1)
                + (Long.parseLong(m.group(2)) + 1) + url.substring(m.end());
    }
}
