import React, { useEffect, useRef } from "react";
import type { FormFieldDef, FormFieldValues, TemplateStep } from "../../context/GroupwareContext";
import { CellProps, FormRenderer } from "../FormRenderer";
import { DND_FIELD, DND_TYPE } from "./Palette";
import {
  Pos, ROLES, Schema, addField, colsOf, duplicateField, findCell, moveSection, nudge, place, removeField, removeSection, setSpan, updateSection,
} from "./designerModel";

const ARROWS: Record<string, "left" | "right" | "up" | "down"> = { ArrowLeft: "left", ArrowRight: "right", ArrowUp: "up", ArrowDown: "down" };
const roleName = (r?: string) => ROLES.find(([k]) => k === r)?.[1];
const isOurDrag = (e: React.DragEvent) => e.dataTransfer.types.includes(DND_FIELD) || e.dataTransfer.types.includes(DND_TYPE);

/**
 * 가운데 캔버스: A4 종이 모양 (머리글·결재란·문서번호 자리 + 구역별 1~4열 격자).
 * 구역 표는 S02 FormRenderer(edit) 를 그대로 써서 실제 기안 화면과 같은 모양이고, 칸마다 cellProps 로 끌어 놓기·선택을 붙인다.
 * 캔버스는 디자이너에게 모든 항목을 보여 준다 (권한 숨김은 미리보기에서 확인).
 */
export const Canvas: React.FC<{
  schema: Schema; formName: string; steps: TemplateStep[];
  selected: string | null; errorKeys: Set<string>; disabled: boolean;
  values: FormFieldValues; onValues: (v: FormFieldValues) => void;
  onSelect: (key: string | null) => void;
  onChange: (next: Schema, tag?: string) => void;
}> = ({ schema, formName, steps, selected, errorKeys, disabled, values, onValues, onSelect, onChange }) => {
  const sections = schema.layout?.sections ?? [];
  const header = schema.layout?.header ?? {};
  const focusKey = useRef<string | null>(null);

  // 키보드로 옮긴 뒤 같은 항목에 다시 초점 (줄이 바뀌면 칸이 새로 그려진다)
  useEffect(() => {
    if (!focusKey.current) return;
    document.getElementById(`dz-cell-${focusKey.current}`)?.focus();
    focusKey.current = null;
  }, [schema]);

  const drop = (pos: Pos) => (e: React.DragEvent) => {
    e.preventDefault();
    e.currentTarget.classList.remove("dz-over");
    const key = e.dataTransfer.getData(DND_FIELD);
    const type = e.dataTransfer.getData(DND_TYPE) as FormFieldDef["type"];
    if (key) onChange(place(schema, key, pos));
    else if (type) { const r = addField(schema, type, pos); onChange(r.schema); onSelect(r.key); }
  };
  const dropTarget = (pos: Pos): React.HTMLAttributes<HTMLElement> => disabled ? {} : {
    onDragOver: (e) => { if (isOurDrag(e)) { e.preventDefault(); e.currentTarget.classList.add("dz-over"); } },
    onDragLeave: (e) => e.currentTarget.classList.remove("dz-over"),
    onDrop: drop(pos),
  };

  const cellProps = (si: number): CellProps => (at, key, part) => {
    // 이름 칸에 놓으면 그 항목 앞, 값 칸에 놓으면 뒤, 빈 칸이면 줄 끝
    const pos = { s: si, r: at.r, c: part === "value" ? at.c + 1 : at.c };
    if (!key) return { ...dropTarget(pos), className: "dz-empty" };
    const cls = `dz-cell${selected === key ? " dz-selected" : ""}${errorKeys.has(key) ? " dz-error" : ""}`;
    const common = { ...dropTarget(pos), className: cls, onClick: () => onSelect(key) };
    if (part !== "label") return common;
    const label = schema.fields.find((f) => f.key === key)?.label ?? key;
    return {
      ...common,
      id: `dz-cell-${key}`,
      tabIndex: 0,
      "aria-label": `${label} 항목. Alt+방향키로 이동, Delete로 삭제`,
      draggable: !disabled,
      onDragStart: (e) => { e.dataTransfer.setData(DND_FIELD, key); e.dataTransfer.effectAllowed = "move"; },
      onKeyDown: (e) => {
        if (e.key === "Enter" || e.key === " ") { e.preventDefault(); onSelect(key); return; }
        if (disabled) return;
        if (e.altKey && ARROWS[e.key]) { e.preventDefault(); focusKey.current = key; onSelect(key); onChange(nudge(schema, key, ARROWS[e.key])); }
        else if (e.key === "Delete") { e.preventDefault(); onSelect(null); onChange(removeField(schema, key)); }
      },
    };
  };

  const at = selected ? findCell(schema, selected) : null;
  const span = at ? sections[at.s].rows[at.r][at.c].span ?? 1 : 1;
  const approvalSteps = steps.filter((s) => s.type === "APPROVAL" || s.type === "AGREEMENT");

  return (
    <div className="dz-canvas">
      {selected && at && !disabled && (
        <div className="dz-actions" role="toolbar" aria-label="고른 항목 배치">
          <span className="dz-actions-name">{schema.fields.find((f) => f.key === selected)?.label}</span>
          {(["left", "right", "up", "down"] as const).map((d) => (
            <button key={d} type="button" className="btn btn-sm" aria-label={{ left: "왼쪽으로", right: "오른쪽으로", up: "위로", down: "아래로" }[d]}
              onClick={() => onChange(nudge(schema, selected, d))}>{{ left: "←", right: "→", up: "↑", down: "↓" }[d]}</button>
          ))}
          <span className="dz-actions-sep">너비 {span}/{colsOf(sections[at.s])}</span>
          <button type="button" className="btn btn-sm" aria-label="너비 줄이기" onClick={() => onChange(setSpan(schema, selected, span - 1))}>−</button>
          <button type="button" className="btn btn-sm" aria-label="너비 늘리기" onClick={() => onChange(setSpan(schema, selected, span + 1))}>+</button>
          <button type="button" className="btn btn-sm" onClick={() => { const r = duplicateField(schema, selected); onChange(r.schema); onSelect(r.key); }}>복제</button>
          <button type="button" className="btn btn-sm btn-danger" onClick={() => { onSelect(null); onChange(removeField(schema, selected)); }}>삭제</button>
        </div>
      )}

      <div className={`dz-paper${schema.layout?.paper === "A4_LANDSCAPE" ? " dz-landscape" : ""}`} onClick={(e) => { if (e.target === e.currentTarget) onSelect(null); }}>
        <div className="dz-paper-head">
          <h3 className="dz-paper-title">{header.title || formName}</h3>
          {header.showApprovalBox !== false && (
            <table className="dz-approval-box" aria-label="결재란 자리">
              <tbody>
                <tr><th>기안</th>{approvalSteps.map((s, i) => <th key={i}>{roleName(s.role) ?? (s.type === "AGREEMENT" ? "합의" : "결재")}</th>)}</tr>
                <tr><td />{approvalSteps.map((_, i) => <td key={i} />)}</tr>
              </tbody>
            </table>
          )}
        </div>
        {header.showDocNo !== false && <div className="dz-docno">문서번호: (상신할 때 부여)</div>}

        {sections.map((sec, si) => (
          <div key={si} className="dz-section">
            <div className="dz-section-bar">
              <input aria-label={`${si + 1}번째 구역 제목`} placeholder="구역 제목 (선택)" maxLength={100} value={sec.title ?? ""} disabled={disabled}
                onChange={(e) => onChange(updateSection(schema, si, { title: e.target.value || undefined }), `sec${si}.title`)} />
              <select aria-label={`${si + 1}번째 구역 열 수`} value={colsOf(sec)} disabled={disabled}
                onChange={(e) => onChange(updateSection(schema, si, { columns: Number(e.target.value) }))}>
                {[1, 2, 3, 4].map((n) => <option key={n} value={n}>{n}열</option>)}
              </select>
              <button type="button" className="btn btn-sm" aria-label="구역 위로" disabled={disabled || si === 0} onClick={() => onChange(moveSection(schema, si, -1))}>↑</button>
              <button type="button" className="btn btn-sm" aria-label="구역 아래로" disabled={disabled || si === sections.length - 1} onClick={() => onChange(moveSection(schema, si, 1))}>↓</button>
              <button type="button" className="btn btn-sm" aria-label="구역 삭제" disabled={disabled || sections.length <= 1}
                onClick={() => { if (!sec.rows.length || confirm("구역 안의 항목도 함께 지웁니다. 지울까요?")) { onSelect(null); onChange(removeSection(schema, si)); } }}>✕</button>
            </div>
            {sec.title && <h4 className="form-section-title">{sec.title}</h4>}
            <FormRenderer mode="edit" defs={schema.fields} layout={{ sections: [{ ...sec, title: undefined }] }}
              values={values} onChange={onValues} cellProps={cellProps(si)} />
            {!disabled && <div className="dz-drop-row" {...dropTarget({ s: si, r: sec.rows.length, c: 0 })}>여기에 놓으면 새 줄</div>}
          </div>
        ))}

        {(schema.notes ?? []).length > 0 && (
          <ul className="dz-notes">{(schema.notes ?? []).map((n, i) => <li key={i}>{n}</li>)}</ul>
        )}
      </div>
    </div>
  );
};
