import React, { useState } from "react";
import { ApprovalDocument, FieldRef, FormFieldDef, FormFieldValues, GridColumn, useGroupware } from "../context/GroupwareContext";
import { RichTextEditor } from "./RichTextEditor";

type Range = { from?: string; to?: string; days?: number };
type Attachment = ApprovalDocument["attachments"][number];
/** 항목을 그릴 때 필요한 문서 정보: file 항목이 고를 수 있는 이 문서의 첨부 */
export interface FieldCtx { files?: Attachment[] }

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

const isRef = (x: unknown): x is FieldRef => !!x && typeof x === "object" && !Array.isArray(x) && "id" in x;
/** user·dept·app_lookup 값 → 고른 항목 목록 (하나든 여럿이든) */
const refsOf = (v: FieldValue | undefined): FieldRef[] =>
  Array.isArray(v) ? (v as unknown[]).filter(isRef) : isRef(v) ? [v] : [];
const LOOKUP_TYPES = ["user", "dept", "app_lookup"];

/** 연속된 inline 항목은 한 묶음(가로 표 한 줄)으로 */
const toBlocks = (defs: FormFieldDef[]): FormFieldDef[][] =>
  defs.reduce<FormFieldDef[][]>((acc, d) => {
    const last = acc[acc.length - 1];
    if (d.inline && last && last[0].inline) last.push(d); else acc.push([d]);
    return acc;
  }, []);

/** 연결 목록: 레벨마다 select 하나, 고른 경로 아래 자식만 보여 준다 */
const cascadeSelects = (def: FormFieldDef, v: FieldValue | undefined, set: (v: string[]) => void) => {
  const path = Array.isArray(v) ? (v as string[]) : [];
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

const colLabel = (c: string | GridColumn) => (typeof c === "string" ? c : c.label);

/** 표 행 이름: v1 은 정의된 행 이름, v2 는 행 번호 (행 수 0 = 자유 입력, 입력 중에는 빈 행 하나를 더 보여 준다. 최대 100행) */
const gridRows = (def: FormFieldDef, grid: Grid, editing: boolean): string[] => {
  if (Array.isArray(def.rows)) return def.rows;
  const used = Object.keys(grid).reduce((m, k) => Math.max(m, Number(k) + 1), 0);
  const n = typeof def.rows === "number" && def.rows > 0 ? def.rows : Math.min(100, used + (editing ? 1 : 0));
  return Array.from({ length: n }, (_, i) => String(i + 1));
};

const gridTable = (def: FormFieldDef, v: FieldValue | undefined, set?: (g: Grid) => void) => {
  const grid = (v && typeof v === "object" && !Array.isArray(v) ? v : {}) as Grid;
  const cols = def.columns ?? [];
  return (
    <table className="form-grid-table">
      <thead>
        <tr><th aria-hidden="true" />{cols.map((c, ci) => <th key={ci}>{colLabel(c)}</th>)}</tr>
      </thead>
      <tbody>
        {gridRows(def, grid, !!set).map((r, ri) => (
          <tr key={ri}>
            <th scope="row">{r}</th>
            {cols.map((c, ci) => {
              const val = grid[ri]?.[ci] ?? "";
              if (!set) return <td key={ci}>{val}</td>;
              const onCell = (x: string) => set({ ...grid, [ri]: { ...grid[ri], [ci]: x } });
              const name = `${r} ${colLabel(c)}`;
              // v2 열 형식(number·date·select)에 맞는 입력칸. 값 검사는 서버가 열 형식대로 다시 한다
              return (
                <td key={ci}>
                  {typeof c === "object" && c.type === "select"
                    ? (
                      <select aria-label={name} value={val} onChange={(e) => onCell(e.target.value)}>
                        <option value="">선택</option>
                        {(c.options ?? []).map((o) => <option key={o} value={o}>{o}</option>)}
                      </select>
                    )
                    : <input aria-label={name} type={typeof c === "object" && (c.type === "number" || c.type === "date") ? c.type : "text"}
                        value={val} onChange={(e) => onCell(e.target.value)} />}
                </td>
              );
            })}
          </tr>
        ))}
      </tbody>
    </table>
  );
};

/**
 * 조회 항목 선택 (user=사원, dept=부서, app_lookup=양식이 정한 원본). 검색은 서버 허용 목록 쿼리만 쓰고,
 * 저장할 때 서버가 id 로 다시 조회해 같은 법인·조회 권한과 표시 이름을 확인한다 (화면의 display 는 믿지 않음).
 */
const LookupPicker: React.FC<{ def: FormFieldDef; value: FieldValue | undefined; onChange: (v: FieldValue) => void }> = ({ def, value, onChange }) => {
  const { searchLookup } = useGroupware();
  const source = def.type === "user" ? "erp_user" : def.type === "dept" ? "erp_department" : def.lookup?.source ?? "";
  const multiple = def.type === "app_lookup" && !!def.lookup?.multiple;
  const picked = refsOf(value);
  const [q, setQ] = useState("");
  const [hits, setHits] = useState<FieldRef[] | null>(null);
  const [error, setError] = useState("");
  const search = async () => {
    setError("");
    try { setHits(await searchLookup(source, q.trim(), def.lookup?.filter)); }
    catch (e) { setHits(null); setError(e instanceof Error ? e.message : String(e)); }
  };
  // shortcut: copyFields(고른 레코드 값을 다른 항목으로 복사)는 아직 화면에서 채우지 않는다, S03 디자이너와 함께 연다
  const pick = (r: FieldRef) => {
    onChange(multiple ? [...picked.filter((p) => p.id !== r.id), r] : r);
    setHits(null);
    setQ("");
  };
  const remove = (id: string) => {
    const rest = picked.filter((p) => p.id !== id);
    onChange(multiple ? rest : "");
  };
  return (
    <div className="form-lookup">
      {picked.map((p) => (
        <span key={p.id} className="badge badge-slate">
          {p.display ?? p.id}
          <button type="button" className="form-lookup-remove" aria-label={`${p.display ?? p.id} 선택 해제`} onClick={() => remove(p.id)}>×</button>
        </span>
      ))}
      {(multiple || picked.length === 0) && (
        <span className="form-lookup-search">
          <input id={`ff-${def.key}`} aria-label={`${def.label} 검색`} value={q} placeholder={def.placeholder ?? "이름 또는 번호로 검색"}
            onChange={(e) => setQ(e.target.value)}
            // 기안 화면은 <form> 안이므로 Enter 가 상신으로 넘어가지 않게 검색으로 돌린다
            onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); void search(); } }} />
          <button type="button" className="btn btn-sm" onClick={() => void search()}>검색</button>
        </span>
      )}
      {error && <div role="alert" className="field-error">{error}</div>}
      {hits && (
        <ul className="form-lookup-hits">
          {hits.length === 0 && <li>검색 결과가 없습니다.</li>}
          {hits.map((h) => (
            <li key={h.id}><button type="button" className="btn btn-sm" onClick={() => pick(h)}>{h.display}</button></li>
          ))}
        </ul>
      )}
    </div>
  );
};

/** 항목 하나의 입력칸들 (연결 목록은 레벨 수만큼, 나머지는 하나) */
const controls = (def: FormFieldDef, values: FormFieldValues, set: (key: string, v: FieldValue) => void, ctx: FieldCtx): React.ReactNode[] => {
  const id = `ff-${def.key}`;
  const v = values[def.key];
  const str = typeof v === "string" ? v : typeof v === "number" ? String(v) : "";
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
      return [<textarea id={id} aria-label={def.label} value={str} placeholder={def.placeholder} onChange={(e) => set(def.key, e.target.value)} />];
    case "text":
      return [<input id={id} aria-label={def.label} value={str} placeholder={def.placeholder} onChange={(e) => set(def.key, e.target.value)} />];
    case "number":
      // 빈 칸은 "" (서버가 값 없음으로 읽음), 범위(min·max)는 서버가 다시 확인한다
      return [<input id={id} type="number" aria-label={def.label} value={str} min={def.min} max={def.max} placeholder={def.placeholder}
        onChange={(e) => set(def.key, e.target.value === "" ? "" : Number(e.target.value))} />];
    case "date":
      return [<input id={id} type="date" aria-label={def.label} value={str} onChange={(e) => set(def.key, e.target.value)} />];
    case "richtext":
      return [<RichTextEditor label={def.label} value={str} onChange={(html) => set(def.key, html)} />];
    case "grid":
      return [gridTable(def, v, (g) => set(def.key, g))];
    case "cascade":
      return cascadeSelects(def, v, (p) => set(def.key, p));
    case "user":
    case "dept":
    case "app_lookup":
      return [<LookupPicker def={def} value={v} onChange={(x) => set(def.key, x)} />];
    case "file": {
      // 이 문서에 이미 올린 첨부만 고른다 (업로드는 결재 첨부 = AttachmentValidator). 서버가 문서 소속을 다시 확인한다
      const chosen = Array.isArray(v) ? (v as number[]) : [];
      const max = def.file?.maxFiles ?? 10;
      if (!ctx.files?.length) return [<small className="form-help">첨부파일을 올리고 임시 저장한 뒤 고를 수 있습니다.</small>];
      return [(
        <div className="form-file-pick">
          {ctx.files.map((f) => (
            <label key={f.fileId}>
              <input type="checkbox" checked={chosen.includes(f.fileId)} disabled={!chosen.includes(f.fileId) && chosen.length >= max}
                onChange={(e) => set(def.key, e.target.checked ? [...chosen, f.fileId] : chosen.filter((x) => x !== f.fileId))} />
              {" "}{f.originalName}
            </label>
          ))}
        </div>
      )];
    }
    case "label":
      return [<span className="form-help">{def.help}</span>];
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

const rangeText = (r: Range) => `${r.from ?? ""} ~ ${r.to ?? ""}${r.days != null ? ` (사용일수 ${r.days}일)` : ""}`;

/** 값 하나의 읽기 표시. richtext 는 서버에서 받아 정화된 HTML 만 들어온다 */
export const viewValue = (def: FormFieldDef, v: FieldValue | undefined, ctx: FieldCtx = {}): React.ReactNode => {
  if (def.type === "richtext") {
    // 서버가 저장할 때 정화한 HTML 이므로 안전하다. 화면에서 입력 중인 값에는 쓰지 않는다.
    return typeof v === "string" && v ? <div className="rte-view" dangerouslySetInnerHTML={{ __html: v }} /> : "-";
  }
  if (def.type === "grid") return gridTable(def, v);
  if (def.type === "cascade") return Array.isArray(v) && v.length ? (v as string[]).join(" > ") : "-";
  if (def.type === "label") return def.help ?? "";
  if (LOOKUP_TYPES.includes(def.type)) {
    const refs = refsOf(v);
    return refs.length ? refs.map((r) => r.display ?? r.id).join(", ") : "-";
  }
  if (def.type === "file") {
    const ids = Array.isArray(v) ? (v as number[]) : [];
    if (!ids.length) return "-";
    const names = ids.map((id) => ctx.files?.find((f) => f.fileId === id)?.originalName);
    return names.every(Boolean) ? names.join(", ") : `첨부 ${ids.length}개`;
  }
  if (typeof v === "number") return String(v);
  if (v && typeof v === "object" && !Array.isArray(v)) return rangeText(v as Range);
  return typeof v === "string" && v ? v : "-";
};

/** 항목 한 칸: 고칠 수 있으면 입력칸, 아니면 읽기 표시 (단계 권한은 서버가 다시 강제한다) */
export const fieldCell = (def: FormFieldDef, values: FormFieldValues, onChange: ((next: FormFieldValues) => void) | null, ctx: FieldCtx): React.ReactNode => {
  if (!onChange) return viewValue(def, values[def.key], ctx);
  const c = controls(def, values, (key, v) => onChange({ ...values, [key]: v }), ctx);
  return (
    <>
      {def.type === "cascade" ? <div className="form-cascade">{c}</div> : c}
      {def.help && def.type !== "label" && <small className="form-help">{def.help}</small>}
    </>
  );
};

/** <label for> 를 붙일 수 없는(입력칸이 여럿이거나 없는) 형식 */
const NO_FOR = ["richtext", "grid", "cascade", "file", "label"];
export const fieldLabel = (def: FormFieldDef, editing: boolean): React.ReactNode => {
  const text = <>{editing && def.required && <span className="req">* </span>}{def.label}</>;
  return editing && !NO_FOR.includes(def.type) ? <label htmlFor={`ff-${def.key}`}>{text}</label> : <span>{text}</span>;
};

/**
 * 구조화 양식 입력 (운영 휴가신청서처럼 항목 이름 | 입력칸 표).
 * editable 이 주어지면 그 항목만 입력칸, 나머지는 읽기 표시 (결재 단계에서 일부 항목만 고칠 때)
 */
export const FormFieldsInput: React.FC<{
  defs: FormFieldDef[];
  values: FormFieldValues;
  onChange: (next: FormFieldValues) => void;
  editable?: (key: string) => boolean;
  ctx?: FieldCtx;
}> = ({ defs, values, onChange, editable = () => true, ctx = {} }) => {
  const set = (key: string, v: FieldValue) => onChange({ ...values, [key]: v });
  const labelOf = (def: FormFieldDef) => <>{def.required && editable(def.key) && <span className="req">* </span>}{def.label}</>;
  return (
    <table className="form-fields">
      <tbody>
        {toBlocks(defs).map((block) => block[0].inline ? (
          <tr key={block[0].key}>
            <td colSpan={2} className="form-inline-cell">
              <table className="form-inline-table">
                <thead>
                  <tr>{block.flatMap((d) => d.type === "cascade" && editable(d.key)
                    ? (d.levels ?? []).map((l) => <th key={`${d.key}-${l}`}>{d.required && <span className="req">* </span>}{l}</th>)
                    : [<th key={d.key}><label htmlFor={`ff-${d.key}`}>{labelOf(d)}</label></th>])}</tr>
                </thead>
                <tbody>
                  <tr>{block.flatMap((d) => editable(d.key)
                    ? controls(d, values, set, ctx).map((c, i) => <td key={`${d.key}-${i}`}>{c}</td>)
                    : [<td key={d.key}>{viewValue(d, values[d.key], ctx)}</td>])}</tr>
                </tbody>
              </table>
            </td>
          </tr>
        ) : (
          <tr key={block[0].key}>
            <th>{fieldLabel(block[0], editable(block[0].key))}</th>
            <td>{fieldCell(block[0], values, editable(block[0].key) ? onChange : null, ctx)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
};

/** 구조화 양식 값 보기 (문서 상세) */
export const FormFieldsView: React.FC<{ defs: FormFieldDef[]; values: FormFieldValues; ctx?: FieldCtx }> = ({ defs, values, ctx = {} }) => (
  <table className="form-fields">
    <tbody>
      {toBlocks(defs).map((block) => block[0].inline ? (
        <tr key={block[0].key}>
          <td colSpan={2} className="form-inline-cell">
            <table className="form-inline-table">
              <thead><tr>{block.map((d) => <th key={d.key}>{d.label}</th>)}</tr></thead>
              <tbody><tr>{block.map((d) => <td key={d.key}>{viewValue(d, values[d.key], ctx)}</td>)}</tr></tbody>
            </table>
          </td>
        </tr>
      ) : (
        <tr key={block[0].key}>
          <th>{block[0].label}</th>
          <td style={{ whiteSpace: block[0].type === "richtext" || block[0].type === "grid" ? undefined : "pre-wrap" }}>
            {viewValue(block[0], values[block[0].key], ctx)}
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
    if (!def.required || def.type === "label") continue;
    const v = values[def.key];
    let filled: boolean;
    if (def.type === "grid") {
      filled = Object.values((v && typeof v === "object" && !Array.isArray(v) ? v : {}) as Grid).some((row) => Object.values(row ?? {}).some((c) => c.trim() !== ""));
    } else if (def.type === "cascade") {
      filled = Array.isArray(v) && v.length === (def.levels ?? []).length;
    } else if (def.type === "richtext") {
      filled = typeof v === "string" && plainText(v) !== "";
    } else if (def.type === "dateRange") {
      filled = !!(v && typeof v === "object" && !Array.isArray(v) && (v as Range).from);
    } else if (LOOKUP_TYPES.includes(def.type)) {
      filled = refsOf(v).length > 0;
    } else if (def.type === "file") {
      filled = Array.isArray(v) && v.length > 0;
    } else if (typeof v === "number") {
      filled = true;
    } else {
      filled = typeof v === "string" && v.trim() !== "";
    }
    if (!filled) return def.label;
  }
  return null;
};
