import React, { useState } from "react";
import type { FormPermission } from "../../context/GroupwareContext";
import { Access, ROLES, STAGES, ruleAccess, setAccess, stageAccess } from "./designerModel";

const ACCESS: [Access, string][] = [["editable", "편집"], ["readonly", "읽기"], ["hidden", "숨김"]];
const ACCESS_LABEL: Record<Access, string> = { editable: "편집", readonly: "읽기", hidden: "숨김" };
const stageName = (s: string) => STAGES.find(([k]) => k === s)?.[1] ?? s;
const roleName = (r: string) => ROLES.find(([k]) => k === r)?.[1] ?? r;

/**
 * 단계별 권한 표 (한 항목): 기안·결재·합의·참조·열람 × 기본·편집·읽기·숨김, 그리고 역할(예: 총무팀 합의) 규칙.
 * 화면은 규칙(permissions)만 만든다. 결재 처리 때 서버(ApprovalFormAccess)가 같은 규칙으로 다시 강제한다.
 */
export const PermissionMatrix: React.FC<{
  fieldKey: string; permissions: FormPermission[] | undefined; disabled: boolean;
  onChange: (next: FormPermission[]) => void;
}> = ({ fieldKey, permissions, disabled, onChange }) => {
  // 아직 값을 고르지 않은 역할 줄 (값을 고르면 규칙이 생겨 아래 목록에 나온다)
  const [pending, setPending] = useState<{ stage: string; role: string }[]>([]);
  const [newStage, setNewStage] = useState("AGREEMENT");
  const [newRole, setNewRole] = useState("GA_TEAM");

  const roleRows = [
    ...(permissions ?? []).filter((p) => p.role && p.fields.includes(fieldKey)).map((p) => ({ stage: p.stage, role: p.role! })),
    ...pending,
  ].filter((r, i, all) => all.findIndex((x) => x.stage === r.stage && x.role === r.role) === i);

  const row = (stage: string, role: string | undefined, label: string) => {
    const cur = ruleAccess(permissions, stage, role, fieldKey);
    const name = `perm-${fieldKey}-${stage}-${role ?? ""}`;
    const pick = (a: Access | null) => {
      onChange(setAccess(permissions, stage, role, fieldKey, a));
      if (role && a == null) setPending((p) => p.filter((x) => !(x.stage === stage && x.role === role)));
    };
    // 기본값 칸: 규칙이 없을 때 실제로 적용되는 권한 (역할 줄은 일반 규칙을 따른다)
    const fallback = role ? stageAccess(permissions?.filter((p) => !p.role), fieldKey, stage) : stage === "DRAFT" ? "editable" : "readonly";
    return (
      <tr key={name}>
        {/* 좁은 패널(300px)에 맞게 글은 머리줄에만 두고, 칸에는 라디오만 (스크린 리더용 이름은 aria-label) */}
        <th scope="row">{label}<small className="dz-perm-default">기본 {ACCESS_LABEL[fallback]}</small></th>
        <td><input type="radio" name={name} aria-label={`${label} 기본(${ACCESS_LABEL[fallback]})`} disabled={disabled} checked={cur == null} onChange={() => pick(null)} /></td>
        {ACCESS.map(([a, l]) => (
          <td key={a}><input type="radio" name={name} aria-label={`${label} ${l}`} disabled={disabled} checked={cur === a} onChange={() => pick(a)} /></td>
        ))}
      </tr>
    );
  };

  return (
    <div className="dz-perm">
      <table className="dz-perm-table">
        <thead><tr><th>단계</th><th>기본</th>{ACCESS.map(([a, l]) => <th key={a}>{l}</th>)}</tr></thead>
        <tbody>
          {STAGES.map(([s, l]) => row(s, undefined, l))}
          {roleRows.map((r) => row(r.stage, r.role, `${stageName(r.stage)} · ${roleName(r.role)}`))}
          {(permissions ?? []).filter((p) => p.stage.startsWith("STEP:") && p.fields.includes(fieldKey)).map((p) => (
            <tr key={`${p.stage}-${p.role ?? ""}-${p.access}`}><th scope="row">{p.stage}{p.role ? ` · ${roleName(p.role)}` : ""}</th><td colSpan={4}>{ACCESS_LABEL[p.access]} (단계 번호 규칙, 정의에 그대로 보존)</td></tr>
          ))}
        </tbody>
      </table>
      <div className="dz-row">
        <select aria-label="역할 규칙 단계" value={newStage} disabled={disabled} onChange={(e) => setNewStage(e.target.value)}>
          {STAGES.map(([s, l]) => <option key={s} value={s}>{l}</option>)}
        </select>
        <select aria-label="역할" value={newRole} disabled={disabled} onChange={(e) => setNewRole(e.target.value)}>
          {ROLES.map(([r, l]) => <option key={r} value={r}>{l}</option>)}
        </select>
        <button type="button" className="btn btn-sm" disabled={disabled || roleRows.some((r) => r.stage === newStage && r.role === newRole)}
          onClick={() => setPending((p) => [...p, { stage: newStage, role: newRole }])}>역할 규칙 추가</button>
      </div>
      <p className="dz-hint">역할 규칙은 그 단계 담당자가 해당 역할(예: 총무팀)일 때만 적용되고, 일반 규칙보다 우선합니다. 권한은 서버가 결재 처리 때 다시 확인합니다.</p>
    </div>
  );
};
