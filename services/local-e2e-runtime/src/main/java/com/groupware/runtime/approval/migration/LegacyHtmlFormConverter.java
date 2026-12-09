package com.groupware.runtime.approval.migration;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeFilter;
import org.jsoup.select.NodeTraversor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * [S04] 구 그룹웨어 양식 HTML → schemaVersion 2 양식 정의 초안.
 * - 보안 의도: jsoup 으로 읽기만 한다. script·style·외부 리소스는 지우고, 값은 text()/attr() 로만 꺼내므로
 *   결과 JSON 의 라벨·안내문에는 HTML 이 들어갈 수 없다. 외부 주소는 가져오지 않는다.
 * - 결과는 초안이다. 호출자는 반드시 ApprovalFormFields.validateDefinitions 를 통과시킨 뒤 DRAFT 버전으로만 저장한다.
 * - 운영 양식 원본이 아닌 범용 규칙(table/input/select/textarea)이다. 맞지 않는 부분은 warnings 로 알리고 디자이너에서 고친다.
 */
public final class LegacyHtmlFormConverter {

    /** 변환 결과: 제목, v2 정의(검증 전), 경고 */
    public record Result(String title, ObjectNode schema, List<String> warnings, int fieldCount) {}

    static final int MAX_FIELDS = 200;
    private static final int MAX_COLUMNS = 4;
    private static final int MAX_ROWS_PER_SECTION = 100;
    private static final int MAX_SECTIONS = 30;
    private static final Pattern KEY = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]{0,49}$");
    /** 날짜 입력으로 볼 이름·class (옛 양식은 type=text + 달력 스크립트가 흔하다) */
    private static final Pattern DATEISH = Pattern.compile("(?i)(date|day|ymd|(^|[_\\-])dt($|[_\\-]))");
    private static final Pattern APPROVAL_BOX = Pattern.compile("결재|기안|검토|승인|합의");
    private static final Set<String> BLOCK = Set.of("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "form",
        "center", "fieldset", "blockquote", "dl", "dt", "dd", "section", "article", "header", "footer", "main", "table");
    private static final String CONTROL = "input, select, textarea, gw-unknown";
    /** 입력 항목이 아닌 input (값 전달·버튼) */
    private static final Set<String> IGNORED_INPUTS = Set.of("hidden", "submit", "button", "reset", "image");

    private LegacyHtmlFormConverter() {}

    public static Result convert(String html, String fallbackTitle) {
        return new Converter().run(html == null ? "" : html, fallbackTitle);
    }

    /** 배치 구역 (줄마다 항목 key 목록. 칸 너비는 마지막에 계산) */
    private static final class Section {
        final String title;
        final List<List<String>> rows = new ArrayList<>();
        Section(String title) { this.title = title; }
    }

    private static final class Converter {
        private final JsonNodeFactory f = JsonNodeFactory.instance;
        private final ArrayNode fields = f.arrayNode();
        private final List<Section> sections = new ArrayList<>();
        private final Set<String> keys = new HashSet<>();
        private final List<String> warnings = new ArrayList<>();
        private int seq;
        private int gridSeq;
        private boolean capped;
        private Section loose;
        private String pendingText;
        private String title;

        Result run(String html, String fallbackTitle) {
            Document doc = Jsoup.parse(html);
            title = clip(norm(doc.title()), 100);
            if (title.isEmpty()) {
                Element h = doc.selectFirst("h1, h2, h3");
                title = h == null ? "" : clip(norm(h.text()), 100);
            }
            if (title.isEmpty()) title = clip(norm(fallbackTitle == null ? "" : fallbackTitle), 100);
            if (title.isEmpty()) title = "가져온 양식";

            // 편집기·플러그인 자리는 표시만 남긴다 (인식 불가 → 안내 글 + 경고)
            for (Element e : doc.select("iframe, frame, frameset, object, embed, applet, canvas, [contenteditable]")) {
                if (e.root() != doc) continue; // 바깥 요소와 함께 이미 바뀜
                e.replaceWith(new Element("gw-unknown").attr("data-tag", e.tagName()));
            }
            doc.select("script, style, link, meta, base, noscript, svg, template, img, button").remove();

            walk(doc.body());
            flushPending();
            if (fields.isEmpty()) warn("인식한 입력 항목이 없습니다. 디자이너에서 직접 설계하세요.");
            return new Result(title, buildSchema(), List.copyOf(warnings), fields.size());
        }

        // ── 표 밖(문단·div) ─────────────────────────────────────

        private void walk(Element el) {
            for (Node n : new ArrayList<>(el.childNodes())) {
                if (n instanceof TextNode t) {
                    looseText(norm(t.text()));
                    continue;
                }
                if (!(n instanceof Element c)) continue;
                String tag = c.tagName();
                if ("table".equals(tag)) {
                    flushPending();
                    loose = null;
                    processTable(c);
                    for (Element inner : c.select("table")) if (inner != c) processTable(inner);
                } else if (c.is(CONTROL)) {
                    String label = pendingText;
                    pendingText = null;
                    looseRow(fieldsFromScope(c, List.of(c), label, null));
                } else if (c.selectFirst("table, " + CONTROL) != null) {
                    if (c.selectFirst("table") == null && !hasBlockChild(c)) {
                        // 한 줄짜리 입력 (예: <div>신청일: <input> ~ <input></div>)
                        flushPending();
                        looseRow(fieldsFromScope(c, controls(c, null), null, null));
                    } else {
                        walk(c);
                    }
                } else if (hasBlockChild(c)) {
                    walk(c);
                } else {
                    String s = norm(c.text());
                    if (c.is("h1, h2, h3") && s.equals(title)) continue; // 제목 중복
                    looseText(s);
                }
            }
        }

        private void looseText(String s) {
            if (s.isEmpty()) return;
            flushPending();
            pendingText = s;
        }

        private void flushPending() {
            if (pendingText == null) return;
            String s = pendingText;
            pendingText = null;
            looseRow(new ArrayList<>(Collections.singletonList(labelField(s))));
        }

        private void looseRow(List<String> row) {
            row.removeIf(k -> k == null);
            if (row.isEmpty()) return;
            if (loose == null) {
                loose = new Section(null);
                sections.add(loose);
            }
            loose.rows.add(row);
        }

        // ── 표 ────────────────────────────────────────────────

        private void processTable(Element table) {
            List<Element> rows = new ArrayList<>();
            for (Element tr : table.select("tr")) if (closestTable(tr) == table) rows.add(tr);
            if (rows.isEmpty()) return;
            if (controls(table, table).isEmpty()) {
                String all = ownText(table);
                if (all.isEmpty()) return; // 배치용 바깥 표
                if (APPROVAL_BOX.matcher(all).find() && rows.size() <= 5) {
                    warn("결재란으로 보이는 표를 건너뛰었습니다 (결재선은 기본 결재선으로 정합니다): " + clip(all, 40));
                    return;
                }
            }
            Element caption = table.selectFirst("caption");
            Section sec = new Section(caption != null && closestTable(caption) == table ? clip(norm(caption.text()), 100) : null);
            List<String> header = null;
            List<Element> first = cells(rows.get(0));
            if (first.stream().allMatch(c -> controls(c, table).isEmpty())) {
                header = first.stream().map(c -> stripMarks(ownText(c))).toList();
            }
            for (int i = 0; i < rows.size(); i++) {
                Element row = rows.get(i);
                List<Element> cs = cells(row);
                // 반복 행 표: 글자만 있는 머리 행(2칸 이상) 아래로 모든 칸이 입력인 행이 이어지면 grid
                if (cs.stream().allMatch(c -> controls(c, table).isEmpty())
                    && cs.stream().filter(c -> !ownText(c).isEmpty()).count() >= 2) {
                    int j = i + 1;
                    while (j < rows.size() && isControlRow(rows.get(j), cs.size(), table)) j++;
                    if (j > i + 1) {
                        String gk = gridField(table, cs, rows.subList(i + 1, j), sec.title);
                        if (gk != null) sec.rows.add(new ArrayList<>(List.of(gk)));
                        i = j - 1;
                        continue;
                    }
                }
                List<String> keysInRow = processRow(cs, table, header);
                if (!keysInRow.isEmpty()) sec.rows.add(keysInRow);
            }
            if (!sec.rows.isEmpty()) sections.add(sec);
        }

        private boolean isControlRow(Element row, int width, Element table) {
            List<Element> cs = cells(row);
            return cs.size() == width && cs.stream().allMatch(c -> !controls(c, table).isEmpty());
        }

        /** 라벨 칸 + 입력 칸 한 줄 → 배치 한 줄. 라벨 = 바로 앞 글자 칸 */
        private List<String> processRow(List<Element> cs, Element table, List<String> header) {
            List<String> out = new ArrayList<>();
            String pending = null;
            for (int idx = 0; idx < cs.size(); idx++) {
                Element cell = cs.get(idx);
                List<Element> ctrls = controls(cell, table);
                if (ctrls.isEmpty()) {
                    String t = stripMarks(ownText(cell));
                    if (t.isEmpty()) continue;
                    if (pending != null) out.add(labelField(pending));
                    pending = t;
                } else {
                    String colHead = header != null && idx < header.size() && !header.get(idx).isEmpty() ? header.get(idx) : null;
                    out.addAll(fieldsFromScope(cell, ctrls, pending, colHead));
                    pending = null;
                }
            }
            if (pending != null) out.add(labelField(pending));
            out.removeIf(k -> k == null);
            return out;
        }

        private String gridField(Element table, List<Element> head, List<Element> dataRows, String sectionTitle) {
            int n = head.size();
            if (n > 6) {
                warn("표의 열이 6개를 넘어 앞의 6개만 옮겼습니다: " + clip(sectionTitle == null ? "표" : sectionTitle, 40));
                n = 6;
            }
            List<Element> firstData = cells(dataRows.get(0));
            ArrayNode cols = f.arrayNode();
            for (int c = 0; c < n; c++) {
                String label = clip(stripMarks(ownText(head.get(c))), 50);
                ObjectNode col = cols.addObject();
                col.put("key", "c" + (c + 1));
                col.put("label", label.isEmpty() ? "열 " + (c + 1) : label);
                Element ctrl = controls(firstData.get(c), table).get(0);
                String type = "text";
                if (ctrl.is("select")) {
                    List<String> opts = options(ctrl);
                    if (!opts.isEmpty()) {
                        type = "select";
                        ArrayNode o = col.putArray("options");
                        opts.forEach(o::add);
                    }
                } else if (ctrl.is("input")) {
                    String t = inputType(ctrl);
                    if ("number".equals(t)) type = "number";
                    else if ("date".equals(t) || isDateish(ctrl)) type = "date";
                }
                col.put("type", type);
            }
            String label = sectionTitle != null && !sectionTitle.isEmpty() ? sectionTitle : "표 " + (++gridSeq);
            int rows = dataRows.size() > 1 ? Math.min(dataRows.size(), 100) : 0;
            return field("grid", label, null, o -> {
                o.set("columns", cols);
                o.put("rows", rows);
            });
        }

        // ── 입력 요소 → 항목 ──────────────────────────────────────

        /** 한 칸(또는 한 줄 div) 안의 입력 요소들을 항목으로 만든다. 첫 항목 라벨: 앞 칸 글자 → 같은 칸 앞 글자 → 열 머리 */
        private List<String> fieldsFromScope(Element scope, List<Element> ctrls, String pending, String colHead) {
            List<String> out = new ArrayList<>();
            if (ctrls.isEmpty()) return out;
            String base = firstNonBlank(pending, scope.is(CONTROL) ? null : textBefore(scope, ctrls.get(0)), colHead);
            Set<Element> used = Collections.newSetFromMap(new IdentityHashMap<>());

            // 날짜 2개 + "~" (또는 type=date 2개) → 기간
            List<Element> dates = ctrls.stream().filter(c -> c.is("input") && ("date".equals(inputType(c)) || isDateish(c))).toList();
            if (dates.size() >= 2 && (ownText(scope).contains("~")
                || ("date".equals(inputType(dates.get(0))) && "date".equals(inputType(dates.get(1)))))) {
                out.add(field("dateRange", labelFor(base, dates.get(0), out.size()), dates.get(0), o -> o.put("countDays", false)));
                used.add(dates.get(0));
                used.add(dates.get(1));
            }
            for (Element c : ctrls) {
                if (used.contains(c) || (c.is("input") && IGNORED_INPUTS.contains(inputType(c)))) continue;
                String label = labelFor(base, c, out.size());
                if (c.is("gw-unknown")) {
                    warn("인식할 수 없는 요소(" + c.attr("data-tag") + ")를 안내 글로 바꿨습니다: " + label);
                    out.add(field("label", label, null, o -> o.put("help", "원본 양식의 " + c.attr("data-tag") + " 요소 자리입니다. 알맞은 항목으로 바꾸세요.")));
                } else if (c.is("textarea")) {
                    out.add(field("textarea", label, c, o -> common(o, c)));
                } else if (c.is("select")) {
                    List<String> opts = options(c);
                    if (opts.isEmpty()) {
                        warn("선택 목록이 비어 있어 글 입력으로 바꿨습니다: " + label);
                        out.add(field("text", label, c, o -> common(o, c)));
                    } else {
                        out.add(field("select", label, c, o -> {
                            common(o, c);
                            ArrayNode a = o.putArray("options");
                            opts.forEach(a::add);
                        }));
                    }
                } else {
                    String type = inputType(c);
                    switch (type) {
                        case "radio", "checkbox" -> {
                            List<Element> group = new ArrayList<>();
                            String name = c.attr("name");
                            for (Element g : ctrls) {
                                if (g == c || (!name.isEmpty() && g.is("input") && type.equals(inputType(g)) && name.equals(g.attr("name")))) {
                                    group.add(g);
                                }
                            }
                            used.addAll(group);
                            List<String> opts = new ArrayList<>(new LinkedHashSet<>(group.stream().map(this::optionLabel).toList()));
                            if (group.size() == 1 && "checkbox".equals(type)) {
                                warn("단독 체크 상자를 예/아니오 선택으로 바꿨습니다: " + label);
                                opts = List.of("예", "아니오");
                            } else if ("checkbox".equals(type)) {
                                warn("여러 개 고르는 체크 상자를 하나 고르기 선택으로 바꿨습니다: " + label);
                            }
                            List<String> finalOpts = opts;
                            out.add(field("select", label, c, o -> {
                                ArrayNode a = o.putArray("options");
                                finalOpts.forEach(a::add);
                            }));
                        }
                        case "number" -> out.add(field("number", label, c, o -> {
                            common(o, c);
                            Double min = num(c.attr("min"));
                            Double max = num(c.attr("max"));
                            if (min != null && (max == null || min <= max)) o.put("min", min);
                            if (max != null && (min == null || min <= max)) o.put("max", max);
                        }));
                        case "date" -> out.add(field("date", label, c, o -> common(o, c)));
                        case "file" -> out.add(field("file", label, c, o -> o.putObject("file").put("maxFiles", 1)));
                        case "text", "search", "tel", "email", "url", "month", "time", "week", "datetime-local" ->
                            out.add(field(isDateish(c) ? "date" : "text", label, c, o -> common(o, c)));
                        default -> {
                            warn("지원하지 않는 입력 형식(type=" + clip(type, 20) + ")을 글 입력으로 바꿨습니다: " + label);
                            out.add(field("text", label, c, o -> common(o, c)));
                        }
                    }
                }
            }
            out.removeIf(k -> k == null);
            return out;
        }

        /** 입력 안내·필수 표시 */
        private void common(ObjectNode o, Element c) {
            String ph = clip(norm(c.attr("placeholder")), 200);
            if (!ph.isEmpty()) o.put("placeholder", ph);
            if (c.hasAttr("required")) o.put("required", true);
        }

        private String labelFor(String base, Element c, int index) {
            String b = base;
            if (b == null || b.isEmpty()) b = firstNonBlank(stripMarks(norm(c.attr("title"))), stripMarks(norm(c.attr("placeholder"))));
            if (b == null || b.isEmpty()) {
                String generated = "항목 " + (fields.size() + 1);
                warn("라벨을 찾지 못한 입력 칸에 '" + generated + "' 이름을 붙였습니다.");
                return generated;
            }
            return index == 0 ? b : b + " (" + (index + 1) + ")";
        }

        private String labelField(String text) {
            return field("label", text, null, o -> {
                if (text.length() > 100) o.put("help", clip(text, 500));
                if (text.length() > 500) warn("안내 글이 500자를 넘어 잘랐습니다: " + clip(text, 30));
            });
        }

        /** 항목 하나를 추가하고 key 를 돌려준다. 200개를 넘으면 null */
        private String field(String type, String label, Element src, Consumer<ObjectNode> extra) {
            if (fields.size() >= MAX_FIELDS) {
                if (!capped) warn("항목이 " + MAX_FIELDS + "개를 넘어 나머지는 옮기지 않았습니다.");
                capped = true;
                return null;
            }
            String key = keyFor(src);
            ObjectNode o = fields.addObject();
            o.put("key", key);
            if (!"label".equals(type) && label.length() > 100) warn("항목 이름이 100자를 넘어 잘랐습니다: " + clip(label, 30));
            o.put("label", clip(label, 100));
            o.put("type", type);
            extra.accept(o);
            return key;
        }

        /** name·id 가 key 규칙에 맞고 겹치지 않으면 그대로, 아니면 f1, f2 … */
        private String keyFor(Element src) {
            if (src != null) {
                for (String cand : List.of(src.attr("name"), src.attr("id"))) {
                    if (KEY.matcher(cand).matches() && keys.add(cand)) return cand;
                }
            }
            String k;
            do { k = "f" + (++seq); } while (!keys.add(k));
            return k;
        }

        private List<String> options(Element select) {
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (Element op : select.select("option")) {
                // value="" 인 첫 줄(예: "선택")은 안내용 자리라 선택지로 옮기지 않는다
                if (op.hasAttr("value") && op.attr("value").isEmpty()) continue;
                String t = norm(op.text());
                if (t.isEmpty()) t = norm(op.attr("value"));
                if (t.isEmpty()) continue;
                if (out.size() >= 100) {
                    warn("선택 목록이 100개를 넘어 잘랐습니다.");
                    break;
                }
                out.add(clip(t, 100));
            }
            return new ArrayList<>(out);
        }

        /** radio·checkbox 하나의 보이는 이름: label[for] → 감싼 label → 바로 뒤 글자 → value */
        private String optionLabel(Element in) {
            String id = in.id();
            if (!id.isEmpty()) {
                for (Element l : in.root().select("label")) {
                    if (id.equals(l.attr("for"))) {
                        String t = norm(l.text());
                        if (!t.isEmpty()) return clip(t, 100);
                    }
                }
            }
            if (in.parent() != null && in.parent().is("label")) {
                String t = norm(in.parent().text());
                if (!t.isEmpty()) return clip(t, 100);
            }
            Node next = in.nextSibling();
            if (next instanceof TextNode t && !norm(t.text()).isEmpty()) return clip(norm(t.text()), 100);
            Element nextEl = in.nextElementSibling();
            if (nextEl != null && nextEl.is("label, span, font, b")) {
                String t = norm(nextEl.text());
                if (!t.isEmpty()) return clip(t, 100);
            }
            String v = norm(in.attr("value"));
            return v.isEmpty() ? "선택" : clip(v, 100);
        }

        // ── 정의 만들기 ───────────────────────────────────────────

        private ObjectNode buildSchema() {
            ObjectNode schema = f.objectNode();
            schema.put("schemaVersion", 2);
            schema.set("fields", fields);
            ObjectNode layout = schema.putObject("layout");
            layout.put("paper", "A4");
            layout.putObject("header").put("title", title);

            // 줄은 4칸씩 나누고, 구역은 100줄씩 나눈다 (서버 배치 한도)
            List<String> titles = new ArrayList<>();
            List<List<List<String>>> chunks = new ArrayList<>();
            for (Section s : sections) {
                List<List<String>> rows = new ArrayList<>();
                for (List<String> row : s.rows) {
                    for (int i = 0; i < row.size(); i += MAX_COLUMNS) rows.add(row.subList(i, Math.min(row.size(), i + MAX_COLUMNS)));
                }
                for (int i = 0; i < rows.size(); i += MAX_ROWS_PER_SECTION) {
                    chunks.add(rows.subList(i, Math.min(rows.size(), i + MAX_ROWS_PER_SECTION)));
                    titles.add(i == 0 ? s.title : null);
                }
            }
            // 구역이 30개를 넘으면 나머지 항목을 2열 구역 하나로 모은다 (항목 200개 한도라 100줄 안에 든다)
            if (chunks.size() > MAX_SECTIONS) {
                List<String> rest = new ArrayList<>();
                for (List<List<String>> c : chunks.subList(MAX_SECTIONS - 1, chunks.size())) c.forEach(rest::addAll);
                List<List<String>> merged = new ArrayList<>();
                for (int i = 0; i < rest.size(); i += 2) merged.add(rest.subList(i, Math.min(rest.size(), i + 2)));
                chunks = new ArrayList<>(chunks.subList(0, MAX_SECTIONS - 1));
                chunks.add(merged);
                titles = new ArrayList<>(titles.subList(0, MAX_SECTIONS - 1));
                titles.add(null);
                warn("표·구역이 많아 뒤쪽 항목을 마지막 구역 하나로 모았습니다.");
            }
            ArrayNode secs = layout.putArray("sections");
            for (int s = 0; s < chunks.size(); s++) {
                List<List<String>> rows = chunks.get(s);
                int columns = Math.max(1, rows.stream().mapToInt(List::size).max().orElse(1));
                ObjectNode so = secs.addObject();
                if (titles.get(s) != null && !titles.get(s).isEmpty()) so.put("title", titles.get(s));
                so.put("columns", columns);
                ArrayNode ro = so.putArray("rows");
                for (List<String> row : rows) {
                    ArrayNode cells = ro.addArray();
                    for (int i = 0; i < row.size(); i++) {
                        // 줄의 마지막 칸이 남은 폭을 채운다
                        int span = i == row.size() - 1 ? columns - (row.size() - 1) : 1;
                        cells.addObject().put("field", row.get(i)).put("span", span);
                    }
                }
            }
            return schema;
        }

        private void warn(String w) {
            if (warnings.size() < 100 && !warnings.contains(w)) warnings.add(w);
        }
    }

    // ── 공용 도우미 ────────────────────────────────────────────

    /** 이 범위의 입력 요소 (표 범위면 안쪽 표의 것은 제외, 표 밖 범위면 표 안의 것은 제외) */
    private static List<Element> controls(Element scope, Element table) {
        List<Element> out = new ArrayList<>();
        for (Element e : scope.select(CONTROL)) if (closestTable(e) == table) out.add(e);
        return out;
    }

    private static Element closestTable(Element e) {
        for (Element p = e.parent(); p != null; p = p.parent()) if ("table".equals(p.tagName())) return p;
        return null;
    }

    private static List<Element> cells(Element row) {
        List<Element> out = new ArrayList<>();
        for (Element c : row.children()) if (c.is("td, th")) out.add(c);
        return out;
    }

    private static boolean hasBlockChild(Element e) {
        for (Element c : e.children()) if (BLOCK.contains(c.tagName())) return true;
        return false;
    }

    /** 안쪽 표·입력 요소(선택지 글자 포함)를 뺀 보이는 글자 */
    private static String ownText(Element scope) {
        Element c = scope.clone();
        for (Element e : c.select("table, select, textarea, input, gw-unknown")) if (e != c) e.remove();
        return norm(c.text());
    }

    /** 범위 안에서 첫 입력 요소 앞에 있는 글자 (같은 칸 안 라벨) */
    private static String textBefore(Element scope, Element stop) {
        StringBuilder sb = new StringBuilder();
        NodeTraversor.filter(new NodeFilter() {
            @Override
            public FilterResult head(Node node, int depth) {
                if (node == stop) return FilterResult.STOP;
                if (node != scope && node instanceof Element el && el.is("table, select, textarea")) return FilterResult.SKIP_ENTIRELY;
                if (node instanceof TextNode t) sb.append(t.text()).append(' ');
                return FilterResult.CONTINUE;
            }
        }, scope);
        return stripMarks(norm(sb.toString()));
    }

    private static String inputType(Element in) {
        String t = in.attr("type").trim().toLowerCase(Locale.ROOT);
        return t.isEmpty() ? "text" : t;
    }

    private static boolean isDateish(Element in) {
        if (!in.is("input")) return false;
        String t = inputType(in);
        if (!"text".equals(t) && !"date".equals(t)) return false;
        return DATEISH.matcher(in.attr("name")).find() || DATEISH.matcher(in.id()).find() || DATEISH.matcher(in.className()).find();
    }

    private static Double num(String s) {
        try {
            return s == null || s.isBlank() ? null : Double.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String norm(String s) {
        return s == null ? "" : s.replace(' ', ' ').replaceAll("[\\s\\u200b]+", " ").trim();
    }

    /** 라벨 앞뒤의 필수 표시(*)·쌍점을 뗀다 */
    private static String stripMarks(String s) {
        return s.replaceAll("^[*※\\s]+", "").replaceAll("[\\s:：*]+$", "").trim();
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String firstNonBlank(String... vals) {
        for (String v : vals) if (v != null && !v.isEmpty()) return v;
        return null;
    }
}
