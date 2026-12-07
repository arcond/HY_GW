package com.groupware.runtime.approval;

import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;

/** 서식 있는 글(richtext) 서버측 정리: 허용 태그·속성만 남기고 style 은 color/background-color/text-align 만 다시 만든다 */
final class RichTextSanitizer {

    private static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{3,6}$|^rgb\\(\\s*\\d{1,3}\\s*,\\s*\\d{1,3}\\s*,\\s*\\d{1,3}\\s*\\)$");
    private static final Pattern ALIGN = Pattern.compile("^(left|center|right|justify)$");
    private static final String[] STYLED = {"span", "p", "td", "th", "h1", "h2", "h3", "h4"};
    private static final Safelist SAFELIST = build();

    private RichTextSanitizer() {}

    private static Safelist build() {
        Safelist s = Safelist.none()
            .addTags("p", "br", "strong", "b", "em", "i", "u", "s", "strike", "sub", "sup", "span", "h1", "h2", "h3", "h4",
                "ul", "ol", "li", "blockquote", "hr", "table", "thead", "tbody", "tr", "th", "td", "a")
            .addAttributes("td", "colspan", "rowspan")
            .addAttributes("th", "colspan", "rowspan")
            .addAttributes("a", "href")
            .addProtocols("a", "href", "http", "https", "mailto")
            .addEnforcedAttribute("a", "rel", "noopener noreferrer");
        for (String t : STYLED) s.addAttributes(t, "style");
        return s;
    }

    static String sanitize(String html) {
        Document clean = new Cleaner(SAFELIST).clean(Jsoup.parseBodyFragment(html == null ? "" : html));
        for (Element e : clean.select("[style]")) {
            StringBuilder sb = new StringBuilder();
            for (String decl : e.attr("style").split(";")) {
                int i = decl.indexOf(':');
                if (i < 0) continue;
                String name = decl.substring(0, i).trim().toLowerCase(java.util.Locale.ROOT);
                String value = decl.substring(i + 1).trim();
                boolean ok = ("color".equals(name) || "background-color".equals(name)) ? COLOR.matcher(value).matches()
                    : "text-align".equals(name) && ALIGN.matcher(value.toLowerCase(java.util.Locale.ROOT)).matches();
                if (ok) sb.append(name).append(": ").append(value).append("; ");
            }
            if (sb.length() == 0) e.removeAttr("style"); else e.attr("style", sb.toString().trim());
        }
        clean.outputSettings().prettyPrint(false);
        return clean.body().html();
    }

    /** 메일·PDF 용 평문 (태그 제거) */
    static String plainText(String html) {
        return html == null ? "" : Jsoup.parse(html).text();
    }
}
