import React, { useEffect, useMemo, useState } from "react";
import { AgreementMode, LineEntry, LineEntryType, MyApprovalLine, OrgChart, OrgTree, useGroupware } from "../context/GroupwareContext";

export interface ApprovalLineValue {
  line: LineEntry[];
  agreementMode: AgreementMode;
  referenceIds: string[];
  viewerIds: string[];
  /** 부서 참조 (부서원 전체가 상신 직후부터 본다) */
  deptReferenceIds: string[];
  /** 공문 수신 부서. 비어 있지 않으면 공문(OUTBOUND)으로 상신한다 */
  receiverDeptIds: string[];
}

type RightTab = "line" | "ref" | "viewer" | "deptRef" | "receiver";
export const LINE_TYPE_LABEL: Record<LineEntryType, string> = { APPROVAL: "결재", AGREEMENT: "합의", POST_APPROVAL: "후결" };
/** 서버 상한과 같은 값 (서버가 다시 검증한다) */
const MAX_POST_APPROVALS = 3;
const MAX_DEPT_REFERENCES = 5;
const MAX_RECEIVER_DEPTS = 10;

/** 부서 표시: 이름 (조직도에 없으면 ID) */
export const deptLabel = (org: OrgTree | null, deptId: string) =>
  org?.departments.find((d) => d.deptId === deptId)?.deptName ?? deptId;

/** 사람 표시: 이름 직위 (조직도에 없으면 ID) */
export const memberLabel = (org: OrgTree | null, userId: string) => {
  const m = org?.members.find((x) => x.userId === userId);
  return m ? `${m.fullName}${m.positionTitle ? ` ${m.positionTitle}` : ""}` : userId;
};

/**
 * [결재 정보 창] 왼쪽 조직도·나의 결재선에서 사람을 골라 오른쪽 결재선(결재/합의 순서)·참조자·열람자에 넣는다.
 * 화면 검증은 편의용이고, 상신할 때 서버가 같은 규칙으로 다시 검증한다.
 */
export const ApprovalLineDialog: React.FC<{
  org: OrgTree | null;
  formId: number;
  value: ApprovalLineValue;
  /** 양식이 결재 뒤 합의를 허용하는지 (예: 휴가신청서 총무팀 합의) */
  allowTrailingAgreement?: boolean;
  onApply: (v: ApprovalLineValue) => void;
  onClose: () => void;
}> = ({ org, formId, value, allowTrailingAgreement = false, onApply, onClose }) => {
  const { userId: me, loadDefaultLine, loadMyLines, saveMyLine, deleteMyLine, loadOrgChart } = useGroupware();
  const [v, setV] = useState<ApprovalLineValue>(value);
  const [leftTab, setLeftTab] = useState<"org" | "mine">("org");
  const [rightTab, setRightTab] = useState<RightTab>("line");
  const [query, setQuery] = useState("");
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const [myLines, setMyLines] = useState<MyApprovalLine[]>([]);

  const reloadMine = () => loadMyLines().then(setMyLines).catch(() => setMyLines([]));
  useEffect(() => { void reloadMine(); }, []); // eslint-disable-line react-hooks/exhaustive-deps

  // 왼쪽 트리는 사이드 메뉴 조직도와 같은 데이터. 못 불러오면 결재용 조직도(org)로 대신한다.
  const [chart, setChart] = useState<OrgChart | null>(null);
  useEffect(() => {
    loadOrgChart().then((c) => {
      setChart(c);
      setExpanded(new Set(c.departments.filter((d) => !d.parentDeptId).map((d) => d.deptId)));
    }).catch(() => setChart(null));
  }, [loadOrgChart]);
  const tree: OrgTree | null = useMemo(() => chart?.departments.length ? {
    departments: chart.departments,
    // ERP 사용자 ID = 사번. 사번이 없는 명부 사람(CSV-)은 ERP 계정이 없어 결재선에 넣을 수 없다.
    members: chart.people.map((p) => ({ deptId: p.deptId, userId: p.empNo || p.id, fullName: p.name, positionTitle: p.title, isPrimary: true })),
  } : org, [chart, org]);

  const children = useMemo(() => {
    const map = new Map<string | null, OrgTree["departments"]>();
    const ids = new Set(tree?.departments.map((d) => d.deptId));
    for (const d of tree?.departments ?? []) {
      const parent = d.parentDeptId && ids.has(d.parentDeptId) ? d.parentDeptId : null;
      map.set(parent, [...(map.get(parent) ?? []), d]);
    }
    return map;
  }, [tree]);

  const used = new Set([...v.line.map((e) => e.userId), ...v.referenceIds, ...v.viewerIds]);

  const add = (uid: string) => {
    if (uid === me) { alert("기안자 본인은 넣을 수 없습니다."); return; }
    if (used.has(uid)) { alert("이미 결재선·참조자·열람자에 들어 있는 사람입니다."); return; }
    if (rightTab === "deptRef" || rightTab === "receiver") { alert("부서 참조·수신처에는 부서 이름 옆 '부서 추가'로 넣으세요."); return; }
    if (rightTab === "line") {
      if (v.line.length >= 15) { alert("결재선은 15명까지입니다."); return; }
      setV({ ...v, line: [...v.line, { type: "APPROVAL", userId: uid }] });
    } else if (rightTab === "ref") setV({ ...v, referenceIds: [...v.referenceIds, uid] });
    else {
      if (v.viewerIds.length >= 10) { alert("열람자는 10명까지입니다."); return; }
      setV({ ...v, viewerIds: [...v.viewerIds, uid] });
    }
  };

  const setLine = (line: LineEntry[]) => setV({ ...v, line });
  const move = (i: number, d: -1 | 1) => {
    const j = i + d;
    if (j < 0 || j >= v.line.length) return;
    const line = [...v.line];
    [line[i], line[j]] = [line[j], line[i]];
    setLine(line);
  };

  /** 부서 참조·수신처에 부서 추가 (같은 법인 활성 부서인지는 서버가 확인) */
  const addDept = (deptId: string) => {
    const key = rightTab === "deptRef" ? "deptReferenceIds" : "receiverDeptIds";
    const max = rightTab === "deptRef" ? MAX_DEPT_REFERENCES : MAX_RECEIVER_DEPTS;
    if (v[key].includes(deptId)) return;
    if (v[key].length >= max) { alert(`${rightTab === "deptRef" ? "부서 참조" : "수신 부서"}는 ${max}개까지입니다.`); return; }
    setV({ ...v, [key]: [...v[key], deptId] });
  };
  const deptTab = rightTab === "deptRef" || rightTab === "receiver";

  const apply = () => {
    const ordered = v.line.filter((e) => e.type !== "POST_APPROVAL");
    const firstPost = v.line.findIndex((e) => e.type === "POST_APPROVAL");
    if (!ordered.some((e) => e.type === "APPROVAL")) { alert("결재자를 한 명 이상 넣으세요."); return; }
    if (firstPost >= 0 && v.line.slice(firstPost).some((e) => e.type !== "POST_APPROVAL")) { alert("후결은 결재선 맨 끝에만 둘 수 있습니다."); return; }
    if (v.line.length - ordered.length > MAX_POST_APPROVALS) { alert(`후결은 ${MAX_POST_APPROVALS}명까지입니다.`); return; }
    if (!allowTrailingAgreement && ordered[ordered.length - 1].type !== "APPROVAL") { alert("마지막 단계는 결재여야 합니다."); return; }
    onApply(v);
  };

  const resetToDefault = async () => {
    try { setLine(await loadDefaultLine(formId)); } catch (e) { alert(`기본 결재선을 불러오지 못했습니다: ${e instanceof Error ? e.message : String(e)}`); }
  };

  const saveMine = async () => {
    const name = prompt("저장할 결재선 이름");
    if (!name?.trim()) return;
    try { await saveMyLine(name.trim(), v.line, v.agreementMode); await reloadMine(); setLeftTab("mine"); }
    catch (e) { alert(`저장이 거부되었습니다: ${e instanceof Error ? e.message : String(e)}`); }
  };

  const removeMine = async (l: MyApprovalLine) => {
    if (!confirm(`나의 결재선 "${l.name}"을(를) 삭제하시겠습니까?`)) return;
    try { await deleteMyLine(l.lineId); await reloadMine(); } catch (e) { alert(String(e)); }
  };

  const memberRow = (m: OrgTree["members"][number], depth = 0) => (
    <div key={`${m.deptId}-${m.userId}`} className="line-org-member" style={{ paddingLeft: 8 + depth * 14 }}>
      <span>👤 {m.fullName} {m.positionTitle} <small>({m.userId.startsWith("CSV-") ? "ERP 계정 없음" : m.userId})</small></span>
      <button type="button" className="btn btn-sm" disabled={used.has(m.userId) || m.userId === me || m.userId.startsWith("CSV-")} onClick={() => add(m.userId)}>추가</button>
    </div>
  );

  const renderDept = (d: OrgTree["departments"][number], depth: number): React.ReactNode => {
    const open = expanded.has(d.deptId);
    const toggle = () => setExpanded((s) => { const n = new Set(s); if (open) n.delete(d.deptId); else n.add(d.deptId); return n; });
    return (
      <div key={d.deptId}>
        <div className="line-org-dept" style={{ paddingLeft: 8 + depth * 14 }} onClick={toggle} role="button" tabIndex={0}
          onKeyDown={(e) => { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); toggle(); } }} aria-expanded={open}>
          {open ? "▾" : "▸"} {d.deptName}
          {deptTab && (
            <button type="button" className="btn btn-sm" style={{ marginLeft: 8 }} disabled={(rightTab === "deptRef" ? v.deptReferenceIds : v.receiverDeptIds).includes(d.deptId)}
              onClick={(e) => { e.stopPropagation(); addDept(d.deptId); }}>부서 추가</button>
          )}
        </div>
        {open && tree?.members.filter((m) => m.deptId === d.deptId).map((m) => memberRow(m, depth + 1))}
        {open && (children.get(d.deptId) ?? []).map((c) => renderDept(c, depth + 1))}
      </div>
    );
  };

  const q = query.trim().toLowerCase();
  const searchHits = q
    ? (tree?.members ?? []).filter((m) => [m.fullName, m.userId, m.positionTitle].some((s) => s.toLowerCase().includes(q)))
      .filter((m, i, arr) => arr.findIndex((x) => x.userId === m.userId) === i)
    : [];

  const simpleList = (ids: string[], key: "referenceIds" | "viewerIds" | "deptReferenceIds" | "receiverDeptIds") => (
    <table className="table">
      <tbody>
        {ids.length === 0 && <tr><td style={{ color: "#64748b" }}>왼쪽 조직도에서 추가하세요.</td></tr>}
        {ids.map((id) => (
          <tr key={id}>
            <td>{key === "deptReferenceIds" || key === "receiverDeptIds" ? `🏢 ${deptLabel(tree, id)}` : memberLabel(org, id)} <small>({id})</small></td>
            <td style={{ width: 40 }}>
              <button type="button" className="btn btn-sm" aria-label="삭제" onClick={() => setV({ ...v, [key]: ids.filter((x) => x !== id) })}>✕</button>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );

  return (
    <div className="modal-overlay" role="dialog" aria-modal="true" aria-label="결재 정보">
      <div className="modal line-dialog">
        <div className="card-header">
          <span className="card-title">결재 정보</span>
          <button type="button" className="btn btn-sm" onClick={onClose} aria-label="닫기">✕</button>
        </div>
        <div className="line-dialog-body">
          <div className="line-dialog-left">
            <div className="tabs">
              <button type="button" className={`tab-btn ${leftTab === "org" ? "active" : ""}`} onClick={() => setLeftTab("org")}>조직도</button>
              <button type="button" className={`tab-btn ${leftTab === "mine" ? "active" : ""}`} onClick={() => setLeftTab("mine")}>나의 결재선</button>
            </div>
            {leftTab === "org" && (
              <>
                <input value={query} onChange={(e) => setQuery(e.target.value)} placeholder="이름·ID·직위 검색" aria-label="사람 검색" />
                <div className="line-org">
                  {!tree && <span style={{ color: "#64748b", fontSize: 12 }}>조직도를 불러오는 중입니다.</span>}
                  {q ? searchHits.map((m) => memberRow(m)) : (children.get(null) ?? []).map((d) => renderDept(d, 0))}
                </div>
              </>
            )}
            {leftTab === "mine" && (
              <div className="line-org">
                {myLines.length === 0 && <span style={{ color: "#64748b", fontSize: 12 }}>저장된 결재선이 없습니다.</span>}
                {myLines.map((l) => (
                  <div key={l.lineId} className="line-org-member">
                    <span title={l.entries.map((e) => `${LINE_TYPE_LABEL[e.type]} ${memberLabel(org, e.userId)}`).join(" → ")}>
                      {l.name} <small>({l.entries.length}명{l.agreementMode === "PARALLEL" ? ", 병렬 합의" : ""})</small>
                    </span>
                    <span style={{ display: "flex", gap: 4 }}>
                      <button type="button" className="btn btn-sm"
                        onClick={() => setV({ ...v, line: l.entries.filter((e) => !v.referenceIds.includes(e.userId) && !v.viewerIds.includes(e.userId)), agreementMode: l.agreementMode })}>
                        불러오기
                      </button>
                      <button type="button" className="btn btn-sm btn-danger" onClick={() => void removeMine(l)}>삭제</button>
                    </span>
                  </div>
                ))}
              </div>
            )}
          </div>

          <div className="line-dialog-right">
            <div className="tabs">
              <button type="button" className={`tab-btn ${rightTab === "line" ? "active" : ""}`} onClick={() => setRightTab("line")}>결재선 ({v.line.length})</button>
              <button type="button" className={`tab-btn ${rightTab === "ref" ? "active" : ""}`} onClick={() => setRightTab("ref")}>참조자 ({v.referenceIds.length})</button>
              <button type="button" className={`tab-btn ${rightTab === "viewer" ? "active" : ""}`} onClick={() => setRightTab("viewer")}>열람자 ({v.viewerIds.length})</button>
              <button type="button" className={`tab-btn ${rightTab === "deptRef" ? "active" : ""}`} onClick={() => { setRightTab("deptRef"); setLeftTab("org"); }}>부서 참조 ({v.deptReferenceIds.length})</button>
              <button type="button" className={`tab-btn ${rightTab === "receiver" ? "active" : ""}`} onClick={() => { setRightTab("receiver"); setLeftTab("org"); }}>공문 수신처 ({v.receiverDeptIds.length})</button>
            </div>
            {rightTab === "line" && (
              <>
                <table className="table">
                  <thead><tr><th style={{ width: 40 }}>순서</th><th style={{ width: 90 }}>유형</th><th>이름</th><th style={{ width: 110 }} /></tr></thead>
                  <tbody>
                    <tr><td>-</td><td>기안</td><td>{memberLabel(org, me)}</td><td /></tr>
                    {v.line.map((e, i) => (
                      <tr key={e.userId}>
                        <td>{i + 1}</td>
                        <td>
                          <select value={e.type} aria-label="결재 유형"
                            onChange={(ev) => setLine(v.line.map((x, j) => (j === i ? { ...x, type: ev.target.value as LineEntryType } : x)))}>
                            <option value="APPROVAL">결재</option>
                            <option value="AGREEMENT">합의</option>
                            <option value="POST_APPROVAL">후결</option>
                          </select>
                        </td>
                        <td>{memberLabel(org, e.userId)} <small>({e.userId})</small></td>
                        <td style={{ whiteSpace: "nowrap" }}>
                          <button type="button" className="btn btn-sm" aria-label="위로" onClick={() => move(i, -1)}>↑</button>
                          <button type="button" className="btn btn-sm" aria-label="아래로" onClick={() => move(i, 1)}>↓</button>
                          <button type="button" className="btn btn-sm" aria-label="삭제" onClick={() => setLine(v.line.filter((_, j) => j !== i))}>✕</button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
                <div style={{ display: "flex", gap: 12, alignItems: "center", flexWrap: "wrap", marginTop: 8, fontSize: 12.5 }}>
                  <span>합의 방식:</span>
                  <label><input type="radio" checked={v.agreementMode === "SEQUENTIAL"} onChange={() => setV({ ...v, agreementMode: "SEQUENTIAL" })} /> 순차</label>
                  <label><input type="radio" checked={v.agreementMode === "PARALLEL"} onChange={() => setV({ ...v, agreementMode: "PARALLEL" })} /> 병렬 (연속된 합의자가 동시에)</label>
                  <span style={{ flex: 1 }} />
                  <button type="button" className="btn btn-sm" onClick={() => void resetToDefault()}>양식 기본값</button>
                  <button type="button" className="btn btn-sm" disabled={v.line.length === 0} onClick={() => void saveMine()}>개인 결재선으로 저장</button>
                </div>
              </>
            )}
            {rightTab === "ref" && simpleList(v.referenceIds, "referenceIds")}
            {rightTab === "viewer" && simpleList(v.viewerIds, "viewerIds")}
            {rightTab === "deptRef" && (
              <>
                <p className="line-dialog-hint">지정한 부서의 부서원 모두가 상신 직후부터 참조함에서 봅니다 (최대 {MAX_DEPT_REFERENCES}개).</p>
                {simpleList(v.deptReferenceIds, "deptReferenceIds")}
              </>
            )}
            {rightTab === "receiver" && (
              <>
                <p className="line-dialog-hint">수신처를 넣으면 공문으로 상신됩니다. 결재가 끝나면 수신 부서의 수신 문서함에 도착합니다 (같은 법인, 최대 {MAX_RECEIVER_DEPTS}개).</p>
                {simpleList(v.receiverDeptIds, "receiverDeptIds")}
              </>
            )}
            {rightTab === "line" && (
              <p className="line-dialog-hint">
                후결은 맨 끝에 두며 최종 승인 뒤 확인만 합니다 (최대 {MAX_POST_APPROVALS}명).
                {allowTrailingAgreement ? " 이 양식은 결재 뒤 합의(예: 총무팀 합의)를 허용합니다." : ""}
              </p>
            )}
          </div>
        </div>
        <div style={{ display: "flex", gap: 8, justifyContent: "flex-end", marginTop: 12 }}>
          <button type="button" className="btn" onClick={onClose}>취소</button>
          <button type="button" className="btn btn-primary" onClick={apply}>확인</button>
        </div>
      </div>
    </div>
  );
};
