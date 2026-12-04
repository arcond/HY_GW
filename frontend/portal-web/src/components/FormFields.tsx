import React from "react";
import { FormFieldDef, FormFieldValues } from "../context/GroupwareContext";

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

/** 구조화 양식 입력 (운영 휴가신청서처럼 항목 이름 | 입력칸 표) */
export const FormFieldsInput: React.FC<{
  defs: FormFieldDef[];
  values: FormFieldValues;
  onChange: (next: FormFieldValues) => void;
}> = ({ defs, values, onChange }) => {
  const set = (key: string, v: FormFieldValues[string]) => onChange({ ...values, [key]: v });
  return (
    <table className="form-fields">
      <tbody>
        {defs.map((def) => {
          const id = `ff-${def.key}`;
          const v = values[def.key];
          const range = (typeof v === "object" ? v : {}) as Range;
          const half = isHalfDay(def, values);
          return (
            <tr key={def.key}>
              <th><label htmlFor={id}>{def.required && <span className="req">* </span>}{def.label}</label></th>
              <td>
                {def.type === "select" && (
                  <select id={id} value={typeof v === "string" ? v : ""} onChange={(e) => set(def.key, e.target.value)}>
                    <option value="">선택</option>
                    {(def.options ?? []).map((o) => <option key={o} value={o}>{o}</option>)}
                  </select>
                )}
                {def.type === "textarea" && (
                  <textarea id={id} value={typeof v === "string" ? v : ""} onChange={(e) => set(def.key, e.target.value)} />
                )}
                {def.type === "text" && (
                  <input id={id} value={typeof v === "string" ? v : ""} onChange={(e) => set(def.key, e.target.value)} />
                )}
                {def.type === "dateRange" && (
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
                )}
              </td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
};

/** 구조화 양식 값 보기 (문서 상세) */
export const FormFieldsView: React.FC<{ defs: FormFieldDef[]; values: FormFieldValues }> = ({ defs, values }) => (
  <table className="form-fields">
    <tbody>
      {defs.map((def) => {
        const v = values[def.key];
        const r = (typeof v === "object" ? v : null) as Range | null;
        return (
          <tr key={def.key}>
            <th>{def.label}</th>
            <td style={{ whiteSpace: "pre-wrap" }}>
              {r ? `${r.from ?? ""} ~ ${r.to ?? ""}${r.days != null ? ` (사용일수 ${r.days}일)` : ""}` : (typeof v === "string" ? v : "-")}
            </td>
          </tr>
        );
      })}
    </tbody>
  </table>
);

/** 상신 전 필수 항목 확인 (서버도 같은 검사를 한다). 빠진 첫 항목 이름, 다 채웠으면 null */
export const missingRequired = (defs: FormFieldDef[], values: FormFieldValues): string | null => {
  for (const def of defs) {
    if (!def.required) continue;
    const v = values[def.key];
    const filled = typeof v === "object" ? !!v?.from : typeof v === "string" && v.trim() !== "";
    if (!filled) return def.label;
  }
  return null;
};
