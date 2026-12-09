import React from "react";
import { FormFieldDef, FormFieldValues, FormLayout, FormPermission } from "../context/GroupwareContext";
import { FieldCtx, FormFieldsInput, FormFieldsView, fieldCell, fieldLabel } from "./FormFields";
import { stageAccess } from "./designer/designerModel";

/**
 * 기안 단계(DRAFT) 항목 권한: 역할 없는 DRAFT 규칙 중 가장 좁은 것 (hidden > readonly > editable), 규칙이 없으면 editable.
 * 화면 표시용일 뿐이고 서버가 같은 규칙으로 다시 강제한다 (고칠 수 없는 항목을 보내면 403).
 * shortcut: 역할(role) 붙은 DRAFT 규칙은 화면에서 따지지 않는다, 그런 양식이 생기면 서버가 판정한 값을 내려받아 쓴다.
 */
export const draftAccess = (permissions: FormPermission[] | undefined, key: string): FormPermission["access"] =>
  stageAccess(permissions, key, "DRAFT");

/** 디자이너 캔버스용: 칸마다 붙일 속성 (끌어 놓기·선택). part = 이름 칸 / 값 칸 / 줄 끝 빈 칸 */
export type CellProps = (at: { r: number; c: number }, key: string | null, part: "label" | "value" | "empty") => React.TdHTMLAttributes<HTMLTableCellElement>;

/** 기안자가 입력하는 항목 (필수 확인·상신 대상) */
export const draftDefs = (defs: FormFieldDef[], permissions?: FormPermission[]) =>
  defs.filter((d) => draftAccess(permissions, d.key) === "editable");

/**
 * 양식 렌더러 (S02): schemaVersion 1·2 공용.
 * - mode: edit(기안 입력) / view(문서 상세) / print(인쇄용, view 와 같고 인쇄 CSS 대상)
 * - layout 이 없으면 기존 표(v1 화면과 같은 결과), 있으면 구역·열 배치로 종이 양식처럼 그린다.
 * - edit: permissions 의 기안 단계 hidden 항목은 빼고, readonly 는 읽기 표시.
 * - view 에서 editable 키를 주면 그 항목만 입력칸 (결재 단계에서 서버가 허용한 항목. 서버가 다시 확인한다)
 */
export const FormRenderer: React.FC<{
  mode: "edit" | "view" | "print";
  defs: FormFieldDef[];
  layout?: FormLayout;
  permissions?: FormPermission[];
  values: FormFieldValues;
  onChange?: (next: FormFieldValues) => void;
  editable?: string[];
  ctx?: FieldCtx;
  /** 디자이너 캔버스만 쓴다 (없으면 기존 화면과 같다) */
  cellProps?: CellProps;
}> = ({ mode, defs, layout, permissions, values, onChange, editable, ctx = {}, cellProps }) => {
  const shown = mode === "edit" ? defs.filter((d) => draftAccess(permissions, d.key) !== "hidden") : defs;
  const canEdit = (key: string) => !!onChange && (mode === "edit" ? draftAccess(permissions, key) === "editable" : !!editable?.includes(key));
  const anyEditable = shown.some((d) => canEdit(d.key));

  if (!layout?.sections?.length) {
    return anyEditable && onChange
      ? <FormFieldsInput defs={shown} values={values} onChange={onChange} editable={canEdit} ctx={ctx} />
      : <FormFieldsView defs={shown} values={values} ctx={ctx} />;
  }

  const byKey = new Map(shown.map((d) => [d.key, d]));
  return (
    <div className={mode === "print" ? "form-layout form-print" : "form-layout"}>
      {layout.sections.map((sec, si) => {
        const columns = Math.max(1, sec.columns ?? 2);
        return (
          <section key={si} className="form-section">
            {sec.title && <h4 className="form-section-title">{sec.title}</h4>}
            {/* 열 하나 = 이름 칸 + 값 칸, span 이면 값 칸이 오른쪽 열까지 넓어진다 */}
            <table className="form-fields form-layout-table">
              <tbody>
                {sec.rows.map((row, ri) => {
                  // 줄의 모든 항목이 이 사용자에게 숨김이면 빈 줄을 남기지 않는다 (일부만 숨김이면 자리를 지킨다)
                  if (row.every((c) => !byKey.has(c.field))) return null;
                  const used = row.reduce((n, c) => n + Math.max(1, c.span ?? 1), 0);
                  return (
                    <tr key={ri}>
                      {row.map((c, ci) => {
                        const span = Math.max(1, c.span ?? 1);
                        const d = byKey.get(c.field);
                        // 이 사용자에게 숨김인 항목(서버가 정의째 뺌)은 빈 칸으로 자리만 지킨다
                        if (!d) return <td key={c.field} colSpan={span * 2} />;
                        const edit = canEdit(d.key);
                        return (
                          <React.Fragment key={c.field}>
                            <th {...cellProps?.({ r: ri, c: ci }, d.key, "label")}>{fieldLabel(d, edit)}</th>
                            <td {...cellProps?.({ r: ri, c: ci }, d.key, "value")} colSpan={span * 2 - 1} style={{ whiteSpace: edit || d.type === "richtext" || d.type === "grid" ? undefined : "pre-wrap" }}>
                              {fieldCell(d, values, edit ? onChange ?? null : null, ctx)}
                            </td>
                          </React.Fragment>
                        );
                      })}
                      {used < columns && <td {...cellProps?.({ r: ri, c: row.length }, null, "empty")} colSpan={(columns - used) * 2} />}
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </section>
        );
      })}
    </div>
  );
};
