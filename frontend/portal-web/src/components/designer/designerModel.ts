/**
 * S03 양식 디자이너 상태 모델 (순수 함수만, 화면 없음).
 * 상태는 schemaVersion 2 양식 정의 JSON 하나이고, 캔버스·속성 패널·권한 표가 모두 이 함수들로만 고친다.
 * 클라이언트 검증은 편의용이고 최종 판정은 서버(ApprovalFormFields·ApprovalFormAccess)가 한다.
 * Node 로 바로 돌리는 자체 점검(scripts/designer-selfcheck.ts)이 있으므로 여기서는 type import 만 쓴다.
 */
import type { FormDesignPayload, FormFieldDef, FormLayout, FormPermission } from "../../context/GroupwareContext";

export type Schema = NonNullable<FormDesignPayload["schema"]>;
export type Section = NonNullable<FormLayout["sections"]>[number];
export type Cell = Section["rows"][number][number];
export type Access = FormPermission["access"];
/** 캔버스 위치: 구역 s, 줄 r(= 줄 수면 새 줄), 줄 안 순서 c */
export interface Pos { s: number; r: number; c: number }

export const KEY_RE = /^[a-zA-Z][a-zA-Z0-9_]{0,49}$/;
export const MAX_FIELDS = 200;
export const HISTORY_LIMIT = 50;

export const TYPE_LABEL: Record<FormFieldDef["type"], string> = {
  text: "한 줄 글", textarea: "여러 줄 글", number: "숫자", date: "날짜", dateRange: "기간", select: "선택 목록",
  grid: "표", cascade: "연결 목록", user: "사원 선택", dept: "부서 선택", file: "첨부 선택",
  app_lookup: "다른 문서 조회", label: "안내 글", richtext: "서식 있는 글",
};

/** 권한 표의 단계 (계약 permissionRule.stage). STEP:n 규칙은 화면에서 다루지 않고 그대로 보존한다 */
export const STAGES: [string, string][] = [["DRAFT", "기안"], ["APPROVAL", "결재"], ["AGREEMENT", "합의"], ["REFERENCE", "참조"], ["VIEWER", "열람"]];
export const ROLES: [string, string][] = [["DEPT_HEAD", "부서장"], ["ENTITY_HEAD", "법인장"], ["GA_TEAM", "총무팀"]];

const sectionsOf = (s: Schema): Section[] => s.layout?.sections ?? [];
const width = (row: Cell[]) => row.reduce((n, c) => n + (c.span ?? 1), 0);
export const colsOf = (sec: Section) => sec.columns ?? 2;
const withSections = (s: Schema, sections: Section[]): Schema => ({ ...s, layout: { ...s.layout, sections } });
const cloneSections = (s: Schema) => sectionsOf(s).map((sec) => ({ ...sec, rows: sec.rows.map((r) => [...r]) }));

/** 항목 위치 (없으면 null) */
export const findCell = (s: Schema, key: string): Pos | null => {
  const secs = sectionsOf(s);
  for (let si = 0; si < secs.length; si++)
    for (let ri = 0; ri < secs[si].rows.length; ri++) {
      const ci = secs[si].rows[ri].findIndex((c) => c.field === key);
      if (ci >= 0) return { s: si, r: ri, c: ci };
    }
  return null;
};

/** v1(또는 배치 없는) 정의 → v2. 배치에 없는 항목은 마지막 구역에 한 줄씩 붙인다 (서버는 빠진 항목을 400 으로 거부) */
export const toV2 = (schema: Schema): Schema => {
  const sections: Section[] = sectionsOf(schema).length
    ? sectionsOf(schema).map((sec) => ({ ...sec, rows: sec.rows.map((r) => r.map((c) => ({ ...c }))) }))
    : [{ columns: 1, rows: [] }];
  const placed = new Set(sections.flatMap((sec) => sec.rows.flat().map((c) => c.field)));
  const last = sections[sections.length - 1];
  for (const f of schema.fields) if (!placed.has(f.key)) last.rows.push([{ field: f.key, span: colsOf(last) }]);
  return { ...schema, schemaVersion: 2, layout: { paper: "A4", ...schema.layout, sections } };
};

/** 겹치지 않는 새 key: 이름 바탕 + 번호 */
export const newKey = (s: Schema, base: string): string => {
  const stem = (base.replace(/[^a-zA-Z0-9_]/g, "").replace(/^[^a-zA-Z]+/, "") || "f").slice(0, 45);
  const used = new Set(s.fields.map((f) => f.key));
  for (let i = 1; ; i++) if (!used.has(`${stem}${i}`)) return `${stem}${i}`;
};

/** 팔레트에서 새로 만든 항목의 기본 정의 (서버 필수 속성을 채워 바로 저장 가능하게) */
export const defaultField = (type: FormFieldDef["type"], key: string): FormFieldDef => {
  const d: FormFieldDef = { key, label: TYPE_LABEL[type], type };
  if (type === "select") d.options = ["선택 1", "선택 2"];
  if (type === "grid") { d.columns = [{ key: "c1", label: "항목" }, { key: "c2", label: "내용" }]; d.rows = 3; }
  if (type === "cascade") { d.levels = ["대분류", "소분류"]; d.tree = [{ label: "항목", children: [{ label: "세부 항목" }] }]; }
  if (type === "app_lookup") d.lookup = { source: "approval_document" };
  if (type === "label") d.help = "안내 문구를 입력하세요.";
  return d;
};

/** 줄에서 항목 하나를 빼고, 빈 줄은 지운다 */
const removeCell = (sections: Section[], key: string): Section[] =>
  sections.map((sec) => ({ ...sec, rows: sec.rows.map((r) => r.filter((c) => c.field !== key)).filter((r) => r.length > 0) }));

/**
 * 항목을 위치 at 에 놓는다 (이미 있으면 옮김). at 은 옮기기 전 기준 위치.
 * 그 줄에 자리가 모자라면 span 을 남은 칸으로 줄이고, 남은 칸이 없으면 그 줄 바로 아래 새 줄로 놓는다.
 */
export const place = (s: Schema, key: string, at: Pos, span?: number): Schema => {
  const from = findCell(s, key);
  const oldSpan = from ? sectionsOf(s)[from.s].rows[from.r][from.c].span ?? 1 : 1;
  let { r: ri, c: ci } = at;
  // 옮기기 전 위치 기준 → 뺀 뒤 위치로 보정 (같은 구역 안에서만 어긋난다)
  if (from && from.s === at.s) {
    if (from.r === ri && from.c < ci) ci -= 1;
    else if (from.r < ri && sectionsOf(s)[from.s].rows[from.r].length === 1) ri -= 1;
  }
  const sections = removeCell(sectionsOf(s), key);
  const sec = sections[at.s];
  if (!sec) return s;
  const want = Math.max(1, Math.min(span ?? oldSpan, colsOf(sec)));
  const rows = sec.rows.map((r) => [...r]);
  const row = rows[ri];
  if (!row) {
    rows.splice(Math.min(ri, rows.length), 0, [{ field: key, span: want }]);
  } else {
    const room = colsOf(sec) - width(row);
    if (room <= 0) rows.splice(ri + 1, 0, [{ field: key, span: want }]);
    else row.splice(Math.max(0, Math.min(ci, row.length)), 0, { field: key, span: Math.min(want, room) });
  }
  sections[at.s] = { ...sec, rows };
  return withSections(s, sections);
};

/** 팔레트 항목 추가: at 이 없으면 마지막 구역 끝 새 줄. 새 항목은 구역 전체 너비로 시작 */
export const addField = (s: Schema, type: FormFieldDef["type"], at?: Pos): { schema: Schema; key: string } => {
  const base = toV2(s);
  const key = newKey(base, type === "app_lookup" ? "lookup" : type);
  const secs = sectionsOf(base);
  const pos = at ?? { s: secs.length - 1, r: secs[secs.length - 1].rows.length, c: 0 };
  const withField = { ...base, fields: [...base.fields, defaultField(type, key)] };
  return { schema: place(withField, key, pos, colsOf(secs[pos.s] ?? secs[0])), key };
};

const dropEmpty = (rules: FormPermission[]) => rules.filter((r) => r.fields.length > 0);

/** 항목 삭제: 정의·배치·권한 규칙에서 함께 뺀다 (빈 규칙은 지움) */
export const removeField = (s: Schema, key: string): Schema => ({
  ...withSections(s, removeCell(sectionsOf(s), key)),
  fields: s.fields.filter((f) => f.key !== key),
  permissions: dropEmpty((s.permissions ?? []).map((p) => ({ ...p, fields: p.fields.filter((k) => k !== key) }))),
});

/** 복제: 새 key, 라벨에 (복사), 원본 바로 뒤(자리 없으면 아래 줄). 권한 규칙도 같이 복사한다 */
export const duplicateField = (s: Schema, key: string): { schema: Schema; key: string } => {
  const src = s.fields.find((f) => f.key === key);
  const at = findCell(s, key);
  if (!src || !at) return { schema: s, key };
  const copyKey = newKey(s, key.replace(/\d+$/, ""));
  const copy: FormFieldDef = { ...structuredClone(src), key: copyKey, label: `${src.label} (복사)`.slice(0, 100) };
  const span = sectionsOf(s)[at.s].rows[at.r][at.c].span ?? 1;
  const next = place({
    ...s,
    fields: [...s.fields, copy],
    permissions: (s.permissions ?? []).map((p) => (p.fields.includes(key) ? { ...p, fields: [...p.fields, copyKey] } : p)),
  }, copyKey, { s: at.s, r: at.r, c: at.c + 1 }, span);
  return { schema: next, key: copyKey };
};

/** key 바꾸기: 배치·권한·반차 항목·조회 복사 대상까지 함께 바꾼다. 규칙에 맞지 않거나 겹치면 오류 문구 */
export const renameKey = (s: Schema, from: string, to: string): Schema | string => {
  if (from === to) return s;
  if (!KEY_RE.test(to)) return "키는 영문으로 시작하고 영문·숫자·_ 50자 이내여야 합니다.";
  if (s.fields.some((f) => f.key === to)) return `이미 있는 키입니다: ${to}`;
  const swap = (k: string) => (k === from ? to : k);
  return {
    ...withSections(s, sectionsOf(s).map((sec) => ({ ...sec, rows: sec.rows.map((r) => r.map((c) => ({ ...c, field: swap(c.field) }))) }))),
    fields: s.fields.map((f) => {
      const g: FormFieldDef = { ...f, key: swap(f.key) };
      if (g.halfDayField) g.halfDayField = swap(g.halfDayField);
      if (g.lookup?.copyFields)
        g.lookup = { ...g.lookup, copyFields: Object.fromEntries(Object.entries(g.lookup.copyFields).map(([t, v]) => [swap(t), v])) };
      return g;
    }),
    permissions: s.permissions?.map((p) => ({ ...p, fields: p.fields.map(swap) })),
  };
};

export const updateField = (s: Schema, key: string, patch: Partial<FormFieldDef>): Schema =>
  ({ ...s, fields: s.fields.map((f) => (f.key === key ? { ...f, ...patch } : f)) });

/** 칸 너비: 1 ~ (구역 열 수 − 같은 줄 다른 칸 너비) */
export const setSpan = (s: Schema, key: string, span: number): Schema => {
  const at = findCell(s, key);
  if (!at) return s;
  const sections = cloneSections(s);
  const row = sections[at.s].rows[at.r];
  const max = colsOf(sections[at.s]) - (width(row) - (row[at.c].span ?? 1));
  row[at.c] = { ...row[at.c], span: Math.max(1, Math.min(span, max)) };
  return withSections(s, sections);
};

/** 같은 줄에서 빼서 바로 위(below=false)·아래(below=true) 새 줄로 */
const splitRow = (s: Schema, at: Pos, below: boolean): Schema => {
  const sections = cloneSections(s);
  const rows = sections[at.s].rows;
  const [cell] = rows[at.r].splice(at.c, 1);
  rows.splice(below ? at.r + 1 : at.r, 0, [cell]);
  return withSections(s, sections);
};

/**
 * 키보드 이동 (끌어 놓기 대신 쓸 수 있게).
 * 좌우: 같은 줄 안에서 자리 바꿈. 위아래: 혼자인 줄이면 이웃 줄 끝으로 합치고(맨 끝이면 이웃 구역),
 * 다른 칸과 같은 줄이면 그 줄에서 빠져 바로 위·아래 새 줄이 된다.
 */
export const nudge = (s: Schema, key: string, dir: "left" | "right" | "up" | "down"): Schema => {
  const at = findCell(s, key);
  if (!at) return s;
  const secs = sectionsOf(s);
  const row = secs[at.s].rows[at.r];
  if (dir === "left" || dir === "right") {
    const j = at.c + (dir === "left" ? -1 : 1);
    if (j < 0 || j >= row.length) return s;
    const sections = cloneSections(s);
    const r = sections[at.s].rows[at.r];
    [r[at.c], r[j]] = [r[j], r[at.c]];
    return withSections(s, sections);
  }
  if (row.length > 1) return splitRow(s, at, dir === "down");
  if (dir === "up") {
    if (at.r > 0) return place(s, key, { s: at.s, r: at.r - 1, c: 99 });
    return at.s > 0 ? place(s, key, { s: at.s - 1, r: secs[at.s - 1].rows.length, c: 0 }) : s;
  }
  if (at.r < secs[at.s].rows.length - 1) return place(s, key, { s: at.s, r: at.r + 1, c: 99 });
  return at.s < secs.length - 1 ? place(s, key, { s: at.s + 1, r: 0, c: 0 }) : s;
};

export const addSection = (s: Schema): Schema => {
  const base = toV2(s);
  return withSections(base, [...sectionsOf(base), { columns: 2, rows: [] }]);
};

/** 구역 삭제: 안의 항목도 함께 지운다 (화면에서 먼저 확인받는다) */
export const removeSection = (s: Schema, i: number): Schema => {
  const keys = sectionsOf(s)[i]?.rows.flat().map((c) => c.field) ?? [];
  const without = keys.reduce(removeField, s);
  return withSections(without, sectionsOf(without).filter((_, j) => j !== i));
};

export const moveSection = (s: Schema, i: number, dir: -1 | 1): Schema => {
  const j = i + dir;
  const secs = [...sectionsOf(s)];
  if (j < 0 || j >= secs.length) return s;
  [secs[i], secs[j]] = [secs[j], secs[i]];
  return withSections(s, secs);
};

/** 구역 제목·열 수. 열을 줄이면 넘치는 칸 너비를 줄이고, 그래도 넘치는 줄은 여러 줄로 나눈다 */
export const updateSection = (s: Schema, i: number, patch: { title?: string; columns?: number }): Schema =>
  withSections(s, sectionsOf(s).map((sec, j) => {
    if (j !== i) return sec;
    const next = { ...sec, ...patch };
    const n = colsOf(next);
    const rows: Cell[][] = [];
    for (const row of sec.rows) {
      let cur: Cell[] = [];
      for (const c of row) {
        const cell = { ...c, span: Math.min(c.span ?? 1, n) };
        if (cur.length && width(cur) + cell.span > n) { rows.push(cur); cur = []; }
        cur.push(cell);
      }
      if (cur.length) rows.push(cur);
    }
    return { ...next, rows };
  }));

/* ---------- 단계별 권한 ---------- */

const RANK: Record<Access, number> = { editable: 0, readonly: 1, hidden: 2 };
const narrower = (a: Access | null, b: Access): Access => (a == null || RANK[b] > RANK[a] ? b : a);

/** 권한 표에 적힌 값 (같은 단계·역할 규칙에 직접 지정한 것). 없으면 null = 기본값 */
export const ruleAccess = (perms: FormPermission[] | undefined, stage: string, role: string | undefined, key: string): Access | null =>
  (perms ?? []).filter((p) => p.stage === stage && (p.role ?? "") === (role ?? "") && p.fields.includes(key))
    .reduce<Access | null>((acc, p) => narrower(acc, p.access), null);

/** 권한 지정: 같은 단계·역할 규칙에서 이 항목을 빼고, access 가 있으면 같은 권한 규칙에 넣는다(없으면 새 규칙) */
export const setAccess = (perms: FormPermission[] | undefined, stage: string, role: string | undefined, key: string, access: Access | null): FormPermission[] => {
  const same = (p: FormPermission) => p.stage === stage && (p.role ?? "") === (role ?? "");
  let rules = (perms ?? []).map((p) => (same(p) ? { ...p, fields: p.fields.filter((k) => k !== key) } : p));
  if (access) {
    const hit = rules.findIndex((p) => same(p) && p.access === access);
    if (hit >= 0) rules = rules.map((p, i) => (i === hit ? { ...p, fields: [...p.fields, key] } : p));
    else rules = [...rules, { stage, ...(role ? { role } : {}), fields: [key], access }];
  }
  return dropEmpty(rules);
};

/**
 * 실제 권한 (서버 ApprovalFormAccess.access 와 같은 규칙, 미리보기·기안 화면용):
 * 역할 규칙(그 역할을 맡았다고 가정)이 일반 규칙보다 먼저, 같은 급은 가장 좁은 권한, 없으면 기안 editable·그 밖 readonly.
 */
export const stageAccess = (perms: FormPermission[] | undefined, key: string, stage: string, role?: string): Access => {
  let byRole: Access | null = null;
  let plain: Access | null = null;
  for (const p of perms ?? []) {
    if (p.stage !== stage || !p.fields.includes(key)) continue;
    const a: Access = p.access in RANK ? p.access : "hidden"; // 알 수 없는 값은 가장 좁게 (서버와 같음)
    if (p.role) { if (p.role === role) byRole = narrower(byRole, a); }
    else plain = narrower(plain, a);
  }
  return byRole ?? plain ?? (stage === "DRAFT" ? "editable" : "readonly");
};

/* ---------- 저장 전 정리·검증 ---------- */

/** 저장할 정의: v2, 항목 순서를 배치 순서에 맞추고, 빈 권한·빈 제목은 뺀다 (서버는 제목이 있으면 1~100자를 요구) */
export const normalize = (s: Schema): Schema => {
  const base = toV2(s);
  const title = base.layout?.header?.title?.trim();
  const v2 = withSections(
    { ...base, layout: { ...base.layout, ...(base.layout?.header ? { header: { ...base.layout.header, title: title || undefined } } : {}) } },
    sectionsOf(base).map(({ title: t, ...sec }) => (t?.trim() ? { ...sec, title: t.trim() } : sec)),
  );
  const order = sectionsOf(v2).flatMap((sec) => sec.rows.flat().map((c) => c.field));
  const byKey = new Map(v2.fields.map((f) => [f.key, f]));
  const { permissions, ...rest } = v2;
  const rules = dropEmpty(permissions ?? []);
  return { ...rest, fields: order.map((k) => byKey.get(k)).filter((f): f is FormFieldDef => !!f), ...(rules.length ? { permissions: rules } : {}) };
};

export interface Problem { key?: string; message: string }

/** 클라이언트 편의 검증 (서버와 같은 규칙 일부). 비어 있으면 저장 요청을 보낸다 */
export const validate = (s: Schema): Problem[] => {
  const out: Problem[] = [];
  const seen = new Set<string>();
  if (s.fields.length > MAX_FIELDS) out.push({ message: `항목은 최대 ${MAX_FIELDS}개까지 만들 수 있습니다.` });
  for (const f of s.fields) {
    if (!KEY_RE.test(f.key)) out.push({ key: f.key, message: `항목 키가 올바르지 않습니다: ${f.key}` });
    if (seen.has(f.key)) out.push({ key: f.key, message: `항목 키가 중복되었습니다: ${f.key}` });
    seen.add(f.key);
    if (!f.label.trim()) out.push({ key: f.key, message: `${f.key}: 항목 이름을 입력하세요.` });
    if (f.type === "select" && !(f.options ?? []).some((o) => o.trim())) out.push({ key: f.key, message: `${f.label}: 선택지를 하나 이상 입력하세요.` });
    if (f.type === "grid" && !((f.columns ?? []).length >= 1 && (f.columns ?? []).length <= 6)) out.push({ key: f.key, message: `${f.label}: 표의 열은 1~6개여야 합니다.` });
    // 표의 선택 열은 선택지가 있어야 한다 (서버 ApprovalFormFields 와 같은 규칙)
    if (f.type === "grid" && (f.columns ?? []).some((c) => typeof c !== "string" && c.type === "select" && !(c.options ?? []).some((o) => o.trim()))) {
      out.push({ key: f.key, message: `${f.label}: 선택 열에 선택지를 하나 이상 입력하세요.` });
    }
    if (f.type === "number" && f.min != null && f.max != null && f.min > f.max) out.push({ key: f.key, message: `${f.label}: 최솟값이 최댓값보다 큽니다.` });
  }
  const placed = new Map<string, number>();
  for (const sec of sectionsOf(s))
    for (const row of sec.rows) {
      if (width(row) > colsOf(sec)) out.push({ key: row[0]?.field, message: "한 줄의 칸 너비 합이 구역의 열 수보다 큽니다." });
      for (const c of row) placed.set(c.field, (placed.get(c.field) ?? 0) + 1);
    }
  for (const f of s.fields) if (placed.get(f.key) !== 1) out.push({ key: f.key, message: `배치에 한 번만 놓여야 합니다: ${f.label}` });
  return out;
};

/** 서버 400 문구에서 문제 항목 찾기: 문구 끝 ": key" → 문구 앞 "라벨:" 순서. 못 찾으면 undefined (위쪽 경고만) */
export const errorKey = (s: Schema, message: string): string | undefined => {
  const tail = message.split(/:\s*/).pop()?.trim();
  if (tail && s.fields.some((f) => f.key === tail)) return tail;
  return s.fields.find((f) => message.startsWith(`${f.label}:`) || message.startsWith(`${f.label}을(를)`))?.key;
};

/** 게시 버전과 같은 key 인데 형식이 다른 항목 (옛 문서는 fieldDefs 스냅샷이라 영향 없음, 경고만) */
export const typeChanges = (s: Schema, published: Schema | null): string[] => {
  if (!published) return [];
  const old = new Map(published.fields.map((f) => [f.key, f.type]));
  return s.fields.filter((f) => old.has(f.key) && old.get(f.key) !== f.type).map((f) => f.label);
};

/* ---------- 되돌리기 ---------- */

export interface History { past: Schema[]; present: Schema; future: Schema[]; tag?: string; at?: number }

export const startHistory = (present: Schema): History => ({ past: [], present, future: [] });

/** 새 상태 기록. 같은 tag(같은 항목의 같은 속성 입력)가 1초 안에 이어지면 한 단계로 합친다. 최대 50단계 */
export const commit = (h: History, next: Schema, tag?: string, now = Date.now()): History => {
  if (next === h.present) return h;
  if (tag && tag === h.tag && h.at != null && now - h.at < 1000) return { ...h, present: next, future: [], at: now };
  return { past: [...h.past, h.present].slice(-HISTORY_LIMIT), present: next, future: [], tag, at: now };
};
export const undo = (h: History): History =>
  h.past.length ? { past: h.past.slice(0, -1), present: h.past[h.past.length - 1], future: [h.present, ...h.future] } : h;
export const redo = (h: History): History =>
  h.future.length ? { past: [...h.past, h.present], present: h.future[0], future: h.future.slice(1) } : h;
