/*
 * Changelog
 * 0.4.0  New file. Reads address, title and Next/Prev links from saved MHTML
 *        pages, with or without a file extension.
 */
package app.pageahead;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure Java so it can be tested on a desktop JVM. */
final class Mhtml {
    String url = "";
    String title = "";
    String next = "";
    String prev = "";

    private static final int HEAD_LIMIT = 3 * 1024 * 1024; // headers and HTML part

    /** Null when the file is not an MHTML page. */
    static Mhtml read(File f) throws IOException {
        byte[] buf = new byte[(int) Math.min(f.length(), HEAD_LIMIT)];
        int off = 0, n;
        try (FileInputStream in = new FileInputStream(f)) {
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
        }
        return parse(new String(buf, 0, off, "ISO-8859-1"));
    }

    static Mhtml parse(String raw) throws IOException {
        String s = raw.replace("\r\n", "\n");
        int end = s.indexOf("\n\n");
        if (end < 0) return null;
        String head = s.substring(0, end).replaceAll("\n[ \t]+", " ");
        String lower = head.toLowerCase(Locale.US);
        if (!lower.contains("mime-version:") || !lower.contains("multipart/related")) return null;
        Mhtml m = new Mhtml();
        m.url = header(head, "Snapshot-Content-Location");
        m.title = decodeWords(header(head, "Subject"));

        Matcher b = Pattern.compile("(?i)boundary=\"?([^\";\n]+)").matcher(head);
        if (!b.find()) return m;
        for (String part : s.substring(end).split(Pattern.quote("--" + b.group(1)))) {
            String p = part.startsWith("\n") ? part.substring(1) : part;
            int split = p.indexOf("\n\n");
            if (split < 0) continue;
            String ph = p.substring(0, split);
            if (!ph.toLowerCase(Locale.US).contains("content-type: text/html")) continue;
            if (m.url.isEmpty()) m.url = header(ph, "Content-Location");
            String body = p.substring(split + 2);
            String enc = header(ph, "Content-Transfer-Encoding").toLowerCase(Locale.US);
            byte[] bytes = enc.equals("quoted-printable") ? quotedPrintable(body)
                    : enc.equals("base64") ? base64(body) : body.getBytes("ISO-8859-1");
            m.readHtml(new String(bytes, "UTF-8"));
            break;
        }
        return m;
    }

    private static String header(String head, String name) {
        Matcher m = Pattern.compile("(?im)^" + name + ":[ \t]*(.*)$").matcher(head);
        return m.find() ? m.group(1).trim() : "";
    }

    private void readHtml(String html) {
        if (title.isEmpty()) {
            Matcher t = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(html);
            if (t.find()) title = entities(t.group(1)).trim();
        }
        Matcher a = Pattern.compile("(?is)<(a|link)\\b([^>]*)>(?:([^<]{0,40})<)?").matcher(html);
        while (a.find()) {
            String attrs = a.group(2);
            String href = attr(attrs, "href");
            if (!href.startsWith("http")) continue;
            String marks = (attr(attrs, "rel") + " " + attr(attrs, "class") + " "
                    + (a.group(3) == null ? "" : a.group(3).trim())).toLowerCase(Locale.US);
            if (next.isEmpty() && marks.matches("(?s).*(^|\\s)(next|next_page)(\\s|$).*")) {
                next = href;
            }
            if (prev.isEmpty()
                    && marks.matches("(?s).*(^|\\s)(prev|previous|prev_page)(\\s|$).*")) {
                prev = href;
            }
        }
    }

    private static String attr(String attrs, String name) {
        Matcher m = Pattern.compile("(?is)(?:^|\\s)" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
                .matcher(attrs);
        if (!m.find()) return "";
        return entities(m.group(1) != null ? m.group(1) : m.group(2));
    }

    static String entities(String s) {
        Matcher m = Pattern.compile("&#(x?)([0-9a-fA-F]{1,6});").matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String ch = m.group();
            try {
                ch = new String(Character.toChars(
                        Integer.parseInt(m.group(2), m.group(1).isEmpty() ? 10 : 16)));
            } catch (Exception ignored) { }
            m.appendReplacement(out, Matcher.quoteReplacement(ch));
        }
        m.appendTail(out);
        return out.toString().replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    /** RFC 2047 header words, e.g. =?utf-8?Q?I=E2=80=99m?= */
    static String decodeWords(String s) throws IOException {
        Matcher m = Pattern.compile("=\\?([^?]+)\\?([bBqQ])\\?([^?]*)\\?=").matcher(s);
        StringBuilder out = new StringBuilder();
        ByteArrayOutputStream run = new ByteArrayOutputStream(); // one character may span words
        String charset = "UTF-8";
        int last = 0;
        while (m.find()) {
            String gap = s.substring(last, m.start());
            if (!gap.trim().isEmpty() || (last == 0 && !gap.isEmpty())) {
                out.append(run.toString(charset)).append(gap);
                run.reset();
            }
            charset = m.group(1);
            run.write(m.group(2).equalsIgnoreCase("B") ? base64(m.group(3))
                    : quotedPrintable(m.group(3).replace('_', ' ')));
            last = m.end();
        }
        return out.append(run.toString(charset)).append(s.substring(last)).toString().trim();
    }

    static byte[] quotedPrintable(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=' && i + 1 < s.length() && s.charAt(i + 1) == '\n') { i++; continue; }
            if (c == '=' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) { out.write(hi * 16 + lo); i += 2; continue; }
            }
            out.write(c);
        }
        return out.toByteArray();
    }

    /** Own decoder: java.util.Base64 is missing from the Android jar used to build. */
    static byte[] base64(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int bits = 0, count = 0;
        for (int i = 0; i < s.length(); i++) {
            int v = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
                    .indexOf(s.charAt(i));
            if (v < 0) continue;
            bits = (bits << 6) | v;
            count += 6;
            if (count >= 8) { count -= 8; out.write((bits >> count) & 0xFF); }
        }
        return out.toByteArray();
    }
}
