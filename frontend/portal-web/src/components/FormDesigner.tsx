import React, { useMemo, useState } from "react";
import { CascadeNode, FormCategory, FormDesignPayload, FormFieldDef, FormFieldValues } from "../context/GroupwareContext";
import { FormFieldsInput } from "./FormFields";

const TYPE_LABEL: Record<FormFieldDef["type"], string> = {
  text: "한 줄 글", textarea: "여러 줄 글", richtext: "서식 있는 글(편집기)", select: "선택 목록",
  dateRange: "기간", grid: "표", cascade: "연결 목록",
  // S02 형식. 조회 원본(lookup)·배치·권한 설정 화면은 S03 디자이너에서 연다 (그 전에는 서버 검증 오류로 안내)
  number: "숫자", date: "날짜", user: "사원 선택", dept: "부서 선택", file: "첨부 선택", app_lookup: "다른 문서 조회", label: "안내 글(입력 없음)",
};

/** 편집 중인 항목: 줄 단위로 쓰는 값은 글 그대로 들고 있다가 저장·미리보기 때 정의로 바꾼다 */
interface DraftField {
  /** 화면에서 편집하지 않는 옛 값(반차 항목 등)은 그대로 보존 */
  base: Partial<FormFieldDef>;
  key: string; label: string; type: FormFieldDef["type"]; required: boolean; inline: boolean; countDays: boolean;
  optionsText: string; rowsText: string; columnsText: string; levelsText: string; treeText: string;
}
/** extra: 이 화면에서 편집하지 않는 v2 정의(schemaVersion·layout·permissions). 저장할 때 그대로 돌려보낸다 */
export interface FormDesign {
  categoryCode: string; retentionYears: string; notes: string; fields: DraftField[];
  extra?: Pick<NonNullable<FormDesignPayload["schema"]>, "schemaVersion" | "layout" | "permissions">;
}

const lines = (t: string) => t.split("\n").map((l) => l.trim()).filter(Boolean);

const treeToText = (nodes: CascadeNode[] = [], depth = 0): string[] =>
  nodes.flatMap((n) => [`${"  ".repeat(depth)}${n.label}`, ...treeToText(n.children, depth + 1)]);

/** 들여쓰기(2칸=한 단계) 글 → 트리. 단계를 건너뛰면 오류 */
const textToTree = (t: string): CascadeNode[] => {
  const root: CascadeNode[] = [];
  const stack: CascadeNode[][] = [root];
  for (const raw of t.split("\n")) {
    if (!raw.trim()) continue;
    const depth = Math.floor((raw.length - raw.trimStart().length) / 2);
    if (depth >= stack.length) throw new Error(`연결 목록 "${raw.trim()}" 의 들여쓰기가 한 단계보다 깊습니다.`);
    stack.length = depth + 1;
    const node: CascadeNode = { label: raw.trim() };
    stack[depth].push(node);
    const children: CascadeNode[] = [];
    node.children = children;
    stack.push(children);
  }
  // 맨 아래 단계는 children 을 두지 않는다
  const prune = (ns: CascadeNode[]) => ns.forEach((n) => { if (n.children?.length) prune(n.children); else delete n.children; });
  prune(root);
  return root;
};

export const emptyDesign = (): FormDesign => ({ categoryCode: "", retentionYears: "", notes: "", fields: [] });

export const designFromForm = (f: { fields: FormFieldDef[]; retentionYears: number | null; notes: string[] } & NonNullable<FormDesign["extra"]>, categoryCode: string): FormDesign => ({
  categoryCode, retentionYears: f.retentionYears == null ? "" : String(f.retentionYears), notes: f.notes.join("\n"),
  extra: f.schemaVersion === 2 ? { schemaVersion: 2, layout: f.layout, permissions: f.permissions } : undefined,
  fields: f.fields.map(({ key, label, type, required, inline, countDays, options, rows, columns, levels, tree, ...base }) => {
    // v2 표(행 수·열 객체)는 줄 글로 바꿀 수 없으므로 base 에 그대로 두고, 글 칸이 비어 있으면 저장할 때 원래 값을 쓴다
    const v2Grid = rows != null && !Array.isArray(rows) || (columns ?? []).some((c) => typeof c !== "string");
    return {
      base: v2Grid ? { ...base, rows, columns } : base, key, label, type, required: !!required, inline: !!inline, countDays: !!countDays,
      optionsText: (options ?? []).join("\n"), rowsText: Array.isArray(rows) ? rows.join("\n") : "",
      columnsText: v2Grid ? "" : (columns ?? []).join("\n"),
      levelsText: (levels ?? []).join("\n"), treeText: treeToText(tree).join("\n"),
    };
  }),
});

const toDef = (d: DraftField, i: number): FormFieldDef => {
  const def: FormFieldDef = { ...d.base, key: d.key.trim() || `f${i + 1}`, label: d.label.trim(), type: d.type };
  if (d.required) def.required = true;
  if (d.inline) def.inline = true;
  if (d.type === "select") def.options = lines(d.optionsText);
  if (d.type === "dateRange" && d.countDays) def.countDays = true;
  if (d.type === "grid" && (d.rowsText.trim() || d.columnsText.trim() || !d.base.columns)) { def.rows = lines(d.rowsText); def.columns = lines(d.columnsText); }
  if (d.type === "cascade") { def.levels = lines(d.levelsText); def.tree = textToTree(d.treeText); }
  return def;
};

/** 설계 → 서버로 보낼 schema·categoryCode. 항목이 하나도 없으면 schema 를 보내지 않는다(옛 자유 양식). 형식이 틀리면 오류를 던진다 */
export const designToPayload = (d: FormDesign): FormDesignPayload => {
  const payload: FormDesignPayload = {};
  if (d.categoryCode) payload.categoryCode = d.categoryCode;
  if (d.fields.length > 0) {
    const years = d.retentionYears.trim();
    payload.schema = {
      ...d.extra,
      ...(years ? { retentionYears: Number(years) } : {}),
      notes: lines(d.notes),
      fields: d.fields.map(toDef),
    };
  }
  return payload;
};

/** 결재 양식 항목 설계 패널 (분류, 보존연한, 안내문, 항목 표, 미리보기) */
export const FormDesigner: React.FC<{ value: FormDesign; onChange: (d: FormDesign) => void; categories: FormCategory[] }> = ({ value, onChange, categories }) => {
  const [previewValues, setPreviewValues] = useState<FormFieldValues>({});
  const set = (patch: Partial<FormDesign>) => onChange({ ...value, ...patch });
  const setField = (i: number, patch: Partial<DraftField>) => set({ fields: value.fields.map((f, j) => (j === i ? { ...f, ...patch } : f)) });
  const move = (i: number, dir: -1 | 1) => {
    const j = i + dir;
    if (j < 0 || j >= value.fields.length) return;
    const next = [...value.fields];
    [next[i], next[j]] = [next[j], next[i]];
    set({ fields: next });
  };
  const add = () => set({ fields: [...value.fields, {
    base: {}, key: "", label: "", type: "text", required: false, inline: false, countDays: false,
    optionsText: "", rowsText: "", columnsText: "", levelsText: "", treeText: "",
  }] });
  const preview = useMemo(() => {
    try { return { defs: value.fields.map(toDef), error: "" }; }
    catch (e) { return { defs: [] as FormFieldDef[], error: e instanceof Error ? e.message : String(e) }; }
  }, [value.fields]);

  return (
    <div className="designer">
      <div className="form-grid">
        <div className="field">
          <label htmlFor="fd-cat">카테고리</label>
          <select id="fd-cat" value={value.categoryCode} onChange={(e) => set({ categoryCode: e.target.value })}>
            <option value="">(선택 안 함)</option>
            {categories.map((c) => <option key={c.categoryCode} value={c.categoryCode}>{c.categoryName}</option>)}
          </select>
        </div>
        <div className="field">
          <label htmlFor="fd-ret">보존연한 (년, 1~99)</label>
          <input id="fd-ret" type="number" min={1} max={99} value={value.retentionYears} onChange={(e) => set({ retentionYears: e.target.value })} />
        </div>
      </div>
      <div className="field">
        <label htmlFor="fd-notes">양식 아래 안내문 (한 줄에 하나)</label>
        <textarea id="fd-notes" rows={3} value={value.notes} onChange={(e) => set({ notes: e.target.value })} />
      </div>

      {value.fields.map((f, i) => (
        <fieldset key={i} className="designer-field">
          <legend>항목 {i + 1}</legend>
          <div className="designer-row">
            <input aria-label="항목 이름" placeholder="항목 이름" value={f.label} onChange={(e) => setField(i, { label: e.target.value })} />
            <input aria-label="항목 키" placeholder={`키 (비우면 f${i + 1})`} value={f.key} onChange={(e) => setField(i, { key: e.target.value })} />
            <select aria-label="항목 종류" value={f.type} onChange={(e) => setField(i, { type: e.target.value as FormFieldDef["type"] })}>
              {Object.entries(TYPE_LABEL).map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
            <label><input type="checkbox" checked={f.required} onChange={(e) => setField(i, { required: e.target.checked })} /> 필수</label>
            <label><input type="checkbox" checked={f.inline} onChange={(e) => setField(i, { inline: e.target.checked })} /> 같은 줄</label>
            <button type="button" className="btn btn-sm" aria-label="위로" disabled={i === 0} onClick={() => move(i, -1)}>↑</button>
            <button type="button" className="btn btn-sm" aria-label="아래로" disabled={i === value.fields.length - 1} onClick={() => move(i, 1)}>↓</button>
            <button type="button" className="btn btn-sm" aria-label="삭제" onClick={() => set({ fields: value.fields.filter((_, j) => j !== i) })}>✕</button>
          </div>
          {f.type === "select" && (
            <textarea aria-label="선택지 (한 줄에 하나)" placeholder="선택지 (한 줄에 하나)" rows={3} value={f.optionsText} onChange={(e) => setField(i, { optionsText: e.target.value })} />
          )}
          {f.type === "dateRange" && (
            <label><input type="checkbox" checked={f.countDays} onChange={(e) => setField(i, { countDays: e.target.checked })} /> 사용일수 계산</label>
          )}
          {f.type === "grid" && (
            <div className="designer-row">
              <textarea aria-label="행 이름 (한 줄에 하나)" placeholder="행 이름 (한 줄에 하나)" rows={4} value={f.rowsText} onChange={(e) => setField(i, { rowsText: e.target.value })} />
              <textarea aria-label="열 이름 (한 줄에 하나)" placeholder="열 이름 (한 줄에 하나)" rows={4} value={f.columnsText} onChange={(e) => setField(i, { columnsText: e.target.value })} />
            </div>
          )}
          {f.type === "cascade" && (
            <div className="designer-row">
              <textarea aria-label="단계 이름 (한 줄에 하나, 2~4개)" placeholder="단계 이름 (한 줄에 하나, 2~4개)" rows={4} value={f.levelsText} onChange={(e) => setField(i, { levelsText: e.target.value })} />
              <textarea aria-label="목록 트리 (들여쓰기 2칸이 한 단계)" placeholder={"목록 트리 (들여쓰기 2칸이 한 단계)\n제어계측\n  온도조절계\n    TH500 SERIES"} rows={6}
                value={f.treeText} onChange={(e) => setField(i, { treeText: e.target.value })} />
            </div>
          )}
        </fieldset>
      ))}
      <button type="button" className="btn btn-sm" disabled={value.fields.length >= 40} onClick={add}>+ 항목 추가</button>

      <div className="designer-preview">
        <strong style={{ fontSize: 12.5 }}>미리보기</strong>
        {preview.error ? <div role="alert" className="designer-error">{preview.error}</div>
          : preview.defs.length > 0 && <FormFieldsInput defs={preview.defs} values={previewValues} onChange={setPreviewValues} />}
      </div>
    </div>
  );
};
