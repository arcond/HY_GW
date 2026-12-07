import React, { useEffect, useMemo, useState } from "react";
import { OrgChart, OrgPerson, useGroupware } from "../context/GroupwareContext";

const label = (p: OrgPerson) => `${p.name}${p.title ? ` ${p.title}` : ""}`;
const digits = (s: string) => s.replace(/\D/g, "");

/** [조직도] 사이드 메뉴 아래 버튼으로 연다. 트리에는 이름·직위만, 이름을 누르면 프로필 창. */
export const OrgChartDialog: React.FC<{ onClose: () => void }> = ({ onClose }) => {
  const { loadOrgChart } = useGroupware();
  const [chart, setChart] = useState<OrgChart | null>(null);
  const [error, setError] = useState("");
  const [query, setQuery] = useState("");
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const [profile, setProfile] = useState<OrgPerson | null>(null);

  useEffect(() => {
    loadOrgChart().then((c) => {
      setChart(c);
      setExpanded(new Set(c.departments.filter((d) => !d.parentDeptId).map((d) => d.deptId)));
    }).catch((e) => setError(e instanceof Error ? e.message : String(e)));
  }, [loadOrgChart]);

  const { children, peopleOf, path } = useMemo(() => {
    const depts = chart?.departments ?? [];
    const byId = new Map(depts.map((d) => [d.deptId, d]));
    const children = new Map<string | null, typeof depts>();
    for (const d of depts) {
      const parent = d.parentDeptId && byId.has(d.parentDeptId) ? d.parentDeptId : null;
      children.set(parent, [...(children.get(parent) ?? []), d]);
    }
    const peopleOf = new Map<string, OrgPerson[]>();
    for (const p of chart?.people ?? []) peopleOf.set(p.deptId, [...(peopleOf.get(p.deptId) ?? []), p]);
    const path = (id: string) => {
      const names: string[] = [];
      for (let d = byId.get(id); d && names.length < 20; d = d.parentDeptId ? byId.get(d.parentDeptId) : undefined) names.unshift(d.deptName);
      return names.join(" > ");
    };
    return { children, peopleOf, path };
  }, [chart]);

  const person = (p: OrgPerson, depth: number, showDept = false) => (
    <button key={`${p.deptId}-${p.id}`} type="button" className="org-person" style={{ paddingLeft: 12 + depth * 16 }} onClick={() => setProfile(p)}>
      {label(p)}{showDept && <small> · {path(p.deptId)}</small>}
    </button>
  );

  const dept = (d: OrgChart["departments"][number], depth: number): React.ReactNode => {
    const open = expanded.has(d.deptId);
    const toggle = () => setExpanded((s) => { const n = new Set(s); if (open) n.delete(d.deptId); else n.add(d.deptId); return n; });
    return (
      <div key={d.deptId}>
        <button type="button" className="org-dept" style={{ paddingLeft: 12 + depth * 16 }} onClick={toggle} aria-expanded={open}>
          {open ? "▾" : "▸"} {d.deptName}
        </button>
        {open && (peopleOf.get(d.deptId) ?? []).map((p) => person(p, depth + 1))}
        {open && (children.get(d.deptId) ?? []).map((c) => dept(c, depth + 1))}
      </div>
    );
  };

  const q = query.trim().toLowerCase();
  const qDigits = digits(q);
  const hits = q ? (chart?.people ?? []).filter((p) =>
    [p.name, p.empNo, path(p.deptId), p.title, p.email].some((s) => s.toLowerCase().includes(q)) ||
    (qDigits.length >= 3 && [p.ext, p.mobile].some((s) => digits(s).includes(qDigits)))) : [];

  return (
    <div className="modal-overlay" role="dialog" aria-modal="true" aria-label="조직도">
      <div className="modal org-chart">
        <div className="card-header">
          <span className="card-title">조직도</span>
          <button type="button" className="btn btn-sm" onClick={onClose} aria-label="닫기">✕</button>
        </div>
        <input value={query} onChange={(e) => setQuery(e.target.value)} placeholder="이름/아이디/부서/직위/직책/전화" aria-label="조직도 검색" />
        <div className="org-tree">
          {error && <span className="org-empty">조직도를 불러오지 못했습니다: {error}</span>}
          {!chart && !error && <span className="org-empty">조직도를 불러오는 중입니다.</span>}
          {q
            ? (hits.length ? hits.map((p) => person(p, 0, true)) : <span className="org-empty">검색 결과가 없습니다.</span>)
            : (children.get(null) ?? []).map((d) => dept(d, 0))}
        </div>
      </div>

      {profile && (
        <div className="modal-overlay" role="dialog" aria-modal="true" aria-label={`${profile.name} 프로필`}>
          <div className="modal org-profile">
            <div className="card-header">
              <span className="card-title">{label(profile)}</span>
              <button type="button" className="btn btn-sm" onClick={() => setProfile(null)} aria-label="프로필 닫기">✕</button>
            </div>
            <dl className="submit-dialog">
              <dt>이름</dt><dd>{profile.name}</dd>
              <dt>직위</dt><dd>{profile.title || "-"}</dd>
              <dt>부서</dt><dd>{path(profile.deptId)}</dd>
              <dt>사번</dt><dd>{profile.empNo || "-"}</dd>
              <dt>이메일</dt><dd>{profile.email ? <a href={`mailto:${profile.email}`}>{profile.email}</a> : "-"}</dd>
              <dt>내선전화</dt><dd>{profile.ext || "-"}</dd>
              <dt>휴대전화</dt><dd>{profile.mobile || "-"}</dd>
            </dl>
          </div>
        </div>
      )}
    </div>
  );
};
