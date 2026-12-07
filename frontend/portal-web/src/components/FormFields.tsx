import React from "react";
import { FormFieldDef, FormFieldValues } from "../context/GroupwareContext";
import { RichTextEditor } from "./RichTextEditor";

type Range = { from?: string; to?: string; days?: number };

/** 반차 항목이 골라졌는지 (반차면 시작일 하루, 0.5일) */
const isHalfDay = (def: FormFieldDef, values: FormFieldValues) =>
  !!def.halfDayField && (def.halfDayOptions ?? []).includes(String(values[def.halfDayField] ?? ""));

/**
 * 사용일수 미리보기: 시작~종료(포함)의 평일 수, 반차 0.5. 저장되는 값은 서버가 같은 규칙으로 다시 센다.
 * shortcut: 공휴일은 빼지 않는다, 사내 휴일 달력이 생기면 서버와 함께 바꾼다.
 */
export const countLeaveDays = (from?: string, to?: string, halfDay = false): number | null => {
  if (!from) return null;
  if (halfDay) return 0.5;
  const start = new Date(`${from}T00:00:00Z`);
  const end = new Date(`${to || from}T00:00:00Z`);
  if (Number.isNaN(start.getTime()) || Number.isNaN(end.getTime()) || end < start) return null;
  let days = 0;
  for (const d = new Date(start); d <= end; d.setUTCDate(d.getUTCDate() + 1)) {
    const wd = d.getUTCDay();
    if (wd !== 0 && wd !== 6) days++;
  }
  return days;
};

type FieldValue = FormFieldValues[string];
type Grid = Record<string, Record<string, string>>;

/** 연속된 inline 항목은 한 묶음(가로 표 한 줄)으로 */
const toBlocks = (defs: FormFieldDef[]): FormFieldDef[][] =>
  defs.reduce<FormFieldDef[][]>((acc, d) => {
    const last = acc[acc.length - 1];
    if (d.inline && last && last[0].inline) last.push(d); else acc.push([d]);
    return acc;
  }, []);

/** 연결 목록: 레벨마다 select 하나, 고른 경로 아래 자식만 보여 준다 */
const cascadeSelects = (def: FormFieldDef, v: FieldValue | undefined, set: (v: string[]) => void) => {
  const path = Array.isArray(v) ? v : [];
  let nodes = def.tree ?? [];
  return (def.levels ?? []).map((level, i) => {
    const options = nodes.map((n) => n.label);
    nodes = nodes.find((n) => n.label === path[i])?.children ?? [];
    return (
      <select key={level} aria-label={level} value={path[i] ?? ""} disabled={i > path.length}
        onChange={(e) => set(e.target.value ? [...path.slice(0, i), e.target.value] : path.slice(0, i))}>
        <option value="">선택</option>
        {options.map((o) => <option key={o} value={o}>{o}</option>)}
      </select>
    );
  });
};

const gridTable = (def: FormFieldDef, v: FieldValue | undefined, set?: (g: Grid) => void) => {
  const grid = (v && typeof v === "object" && !Array.isArray(v) ? v : {}) as Grid;
  return (
    <table className="form-grid-table">
      <thead>
        <tr><th aria-hidden="true" />{(def.columns ?? []).map((c) => <th key={c}>{c}</th>)}</tr>
      </thead>
      <tbody>
        {(def.rows ?? []).map((r, ri) => (
          <tr key={r}>
            <th scope="row">{r}</th>
            {(def.columns ?? []).map((c, ci) => (
              <td key={c}>
                {set
                  ? <input aria-label={`${r} ${c}`} value={grid[ri]?.[ci] ?? ""}
                      onChange={(e) => set({ ...grid, [ri]: { ...grid[ri], [ci]: e.target.value } })} />
                  : (grid[ri]?.[ci] ?? "")}
              </td>
            ))}
          </tr>
        ))}
      </tbody>
    </table>
  );
};

const rangeText = (r: Range) => `${r.from ?? ""} ~ ${r.to ?? ""}${r.days != null ? ` (사용일수 ${r.days}일)` : ""}`;

/** 구조화 양식 입력 (운영 휴가신청서처럼 항목 이름 | 입력칸 표) */
export const FormFieldsInput: React.FC<{
  defs: FormFieldDef[];
  values: FormFieldValues;
  onChange: (next: FormFieldValues) => void;
}> = ({ defs, values, onChange }) => {
  const set = (key: string, v: FieldValue) => onChange({ ...values, [key]: v });
  /** 항목 하나의 입력칸들 (연결 목록은 레벨 수만큼, 나머지는 하나) */
  const controls = (def: FormFieldDef): React.ReactNode[] => {
    const id = `ff-${def.key}`;
    const v = values[def.key];
    const str = typeof v === "string" ? v : "";
    const range = (v && typeof v === "object" && !Array.isArray(v) ? v : {}) as Range;
    const half = isHalfDay(def, values);
    // 같은 줄(inline) 묶음은 <label> 없이 표 머리글만 있으므로 입력칸마다 aria-label 로 이름을 붙인다
    switch (def.type) {
      case "select":
        return [(
          <select id={id} aria-label={def.label} value={str} onChange={(e) => set(def.key, e.target.value)}>
            <option value="">선택</option>
            {(def.options ?? []).map((o) => <option key={o} value={o}>{o}</option>)}
          </select>
        )];
      case "textarea":
        return [<textarea id={id} aria-label={def.label} value={str} onChange={(e) => set(def.key, e.target.value)} />];
      case "text":
        return [<input id={id} aria-label={def.label} value={str} onChange={(e) => set(def.key, e.target.value)} />];
      case "richtext":
        return [<RichTextEditor label={def.label} value={str} onChange={(html) => set(def.key, html)} />];
      case "grid":
        return [gridTable(def, v, (g) => set(def.key, g))];
      case "cascade":
        return cascadeSelects(def, v, (p) => set(def.key, p));
      case "dateRange":
        return [(
          <div style={{ display: "flex", gap: 6, alignItems: "center", flexWrap: "wrap" }}>
            <input id={id} type="date" aria-label={`${def.label} 시작일`} value={range.from ?? ""}
              onChange={(e) => set(def.key, { ...range, from: e.target.value })} />
            <span>~</span>
            <input type="date" aria-label={`${def.label} 종료일`} value={half ? range.from ?? "" : range.to ?? ""} disabled={half}
              min={range.from} onChange={(e) => set(def.key, { ...range, to: e.target.value })} />
            {def.countDays && (
              <span style={{ marginLeft: 8 }}>
                <b>사용일수:</b> {countLeaveDays(range.from, range.to, half) ?? "-"}일
              </span>
            )}
          </div>
        )];
      default:
        return [];
    }
  };
  const labelOf = (def: FormFieldDef) => <>{def.required && <span className="req">* </span>}{def.label}</>;
  return (
    <table className="form-fields">
      <tbody>
        {toBlocks(defs).map((block) => block[0].inline ? (
          <tr key={block[0].key}>
            <td colSpan={2} className="form-inline-cell">
              <table className="form-inline-table">
                <thead>
                  <tr>{block.flatMap((d) => d.type === "cascade"
                    ? (d.levels ?? []).map((l) => <th key={`${d.key}-${l}`}>{d.required && <span className="req">* </span>}{l}</th>)
                    : [<th key={d.key}><label htmlFor={`ff-${d.key}`}>{labelOf(d)}</label></th>])}</tr>
                </thead>
                <tbody>
                  <tr>{block.flatMap((d) => controls(d).map((c, i) => <td key={`${d.key}-${i}`}>{c}</td>))}</tr>
                </tbody>
              </table>
            </td>
          </tr>
        ) : (
          <tr key={block[0].key}>
            <th>
              {["richtext", "grid", "cascade"].includes(block[0].type)
                ? <span>{labelOf(block[0])}</span>
                : <label htmlFor={`ff-${block[0].key}`}>{labelOf(block[0])}</label>}
            </th>
            <td>{block[0].type === "cascade" ? <div className="form-cascade">{controls(block[0])}</div> : controls(block[0])}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
};

/** 값 하나의 읽기 표시. richtext 는 서버에서 받아 정화된 HTML 만 들어온다 */
const viewValue = (def: FormFieldDef, v: FieldValue | undefined): React.ReactNode => {
  if (def.type === "richtext") {
    // 서버가 저장할 때 정화한 HTML 이므로 안전하다. 화면에서 입력 중인 값에는 쓰지 않는다.
    return typeof v === "string" && v ? <div className="rte-view" dangerouslySetInnerHTML={{ __html: v }} /> : "-";
  }
  if (def.type === "grid") return gridTable(def, v);
  if (def.type === "cascade") return Array.isArray(v) && v.length ? v.join(" > ") : "-";
  if (v && typeof v === "object" && !Array.isArray(v)) return rangeText(v as Range);
  return typeof v === "string" && v ? v : "-";
};

/** 구조화 양식 값 보기 (문서 상세) */
export const FormFieldsView: React.FC<{ defs: FormFieldDef[]; values: FormFieldValues }> = ({ defs, values }) => (
  <table className="form-fields">
    <tbody>
      {toBlocks(defs).map((block) => block[0].inline ? (
        <tr key={block[0].key}>
          <td colSpan={2} className="form-inline-cell">
            <table className="form-inline-table">
              <thead><tr>{block.map((d) => <th key={d.key}>{d.label}</th>)}</tr></thead>
              <tbody><tr>{block.map((d) => <td key={d.key}>{viewValue(d, values[d.key])}</td>)}</tr></tbody>
            </table>
          </td>
        </tr>
      ) : (
        <tr key={block[0].key}>
          <th>{block[0].label}</th>
          <td style={{ whiteSpace: block[0].type === "richtext" || block[0].type === "grid" ? undefined : "pre-wrap" }}>
            {viewValue(block[0], values[block[0].key])}
          </td>
        </tr>
      ))}
    </tbody>
  </table>
);

const plainText = (html: string) => new DOMParser().parseFromString(html, "text/html").body.textContent?.trim() ?? "";

/** 상신 전 필수 항목 확인 (서버도 같은 검사를 한다). 빠진 첫 항목 이름, 다 채웠으면 null */
export const missingRequired = (defs: FormFieldDef[], values: FormFieldValues): string | null => {
  for (const def of defs) {
    if (!def.required) continue;
    const v = values[def.key];
    let filled: boolean;
    if (def.type === "grid") {
      filled = Object.values((v && typeof v === "object" && !Array.isArray(v) ? v : {}) as Grid).some((row) => Object.values(row ?? {}).some((c) => c.trim() !== ""));
    } else if (def.type === "cascade") {
      filled = Array.isArray(v) && v.length === (def.levels ?? []).length;
    } else if (def.type === "richtext") {
      filled = typeof v === "string" && plainText(v) !== "";
    } else if (def.type === "dateRange") {
      filled = !!(v && typeof v === "object" && !Array.isArray(v) && v.from);
    } else {
      filled = typeof v === "string" && v.trim() !== "";
    }
    if (!filled) return def.label;
  }
  return null;
};
