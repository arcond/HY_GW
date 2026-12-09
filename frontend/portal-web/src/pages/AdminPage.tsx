import React, { useEffect, useState } from "react";
import { CompanyCode, OrgTree, RoleDeptMapping, useGroupware } from "../context/GroupwareContext";
import { COMPANY_OPTIONS, FormDesignerModal, ROLE_LABEL } from "../components/designer/FormDesignerModal";


/**
 * 결재양식 관리 (S03.1): 양식 표만 두고, 「+ 새 양식 만들기」와 양식 행 누르기 모두 같은 대형 모달 디자이너를 연다.
 * 저장하면 모달이 닫히고, 컨텍스트가 양식을 다시 읽어 표가 저절로 새로 고쳐진다.
 */
const FormsAdmin: React.FC = () => {
  const { forms } = useGroupware();
  const [q, setQ] = useState("");
  /** 열린 모달: "new" = 새 양식, 숫자 = 그 양식 고치기 */
  const [editing, setEditing] = useState<"new" | number | null>(null);
  const editingForm = typeof editing === "number" ? forms.find((f) => f.formId === editing) ?? null : null;

  const needle = q.trim().toLowerCase();
  const shown = forms
    .filter((f) => !needle || `${f.formName} ${f.formCode}`.toLowerCase().includes(needle))
    .sort((a, b) => a.categorySort - b.categorySort || a.category.localeCompare(b.category, "ko") || a.formName.localeCompare(b.formName, "ko"));

  return (
    <div className="card">
      <div className="card-header">
        <span className="card-title">결재양식 관리 <small style={{ color: "#64748b", fontWeight: 400 }}>({shown.length}개)</small></span>
        <div style={{ display: "flex", gap: 6 }}>
          <input aria-label="양식 검색" placeholder="양식 이름·코드 검색" value={q} onChange={(e) => setQ(e.target.value)} />
          <button type="button" className="btn btn-primary btn-sm" onClick={() => setEditing("new")}>+ 새 양식 만들기</button>
        </div>
      </div>
      {shown.length === 0 ? <p className="appr-side-empty">양식이 없습니다.</p> : (
        <div style={{ overflowX: "auto" }}>
          <table className="table">
            <thead><tr><th>카테고리</th><th>양식 이름</th><th>코드</th><th>법인</th><th>최소 보안 등급</th><th>처리 기한</th><th /></tr></thead>
            <tbody>
              {shown.map((f) => (
                <tr key={f.formId}>
                  <td>{f.category}</td>
                  <td><button type="button" className="appr-link" onClick={() => setEditing(f.formId)}>{f.formName}</button></td>
                  <td>{f.formCode}</td>
                  <td><span className="badge badge-slate">{f.companyCode}</span></td>
                  <td>{f.minSecurityLevel}</td>
                  <td>{f.slaHours}시간</td>
                  <td><button type="button" className="btn btn-sm" onClick={() => setEditing(f.formId)}>디자이너</button></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {(editing === "new" || editingForm) && (
        <FormDesignerModal key={String(editing)} form={editingForm} onClose={() => setEditing(null)} />
      )}
    </div>
  );
};

/**
 * 결재 역할 → 부서 매핑 (활성 법인). 예: GA_TEAM = 총무팀 → 결재선의 "총무팀" 단계가 그 부서의 부서장으로 풀린다.
 * 매핑이 없으면 그 역할을 쓰는 양식은 상신할 수 없다 (서버 422). 같은 법인 활성 부서인지는 서버가 검증한다.
 */
const RoleDeptAdmin: React.FC = () => {
  const { loadRoleDepts, saveRoleDept, loadOrg, activeCompany } = useGroupware();
  const [rows, setRows] = useState<RoleDeptMapping[]>([]);
  const [org, setOrg] = useState<OrgTree | null>(null);
  const [role, setRole] = useState("GA_TEAM");
  const [dept, setDept] = useState("");
  const reload = () => loadRoleDepts().then(setRows).catch(() => setRows([]));
  useEffect(() => { void reload(); loadOrg().then(setOrg).catch(() => setOrg(null)); }, [activeCompany]); // eslint-disable-line react-hooks/exhaustive-deps

  const save = async (roleCode: string, deptId: string) => {
    try { await saveRoleDept(roleCode, deptId); setDept(""); await reload(); }
    catch (e) { alert(`저장이 거부되었습니다: ${e instanceof Error ? e.message : String(e)}`); }
  };

  return (
    <div className="card" style={{ marginTop: 16 }}>
      <div className="card-header"><span className="card-title">결재 역할 부서 매핑 ({activeCompany})</span></div>
      <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
        <input aria-label="역할 코드" value={role} onChange={(e) => setRole(e.target.value.toUpperCase())} placeholder="예: GA_TEAM" style={{ width: 160 }} />
        <select aria-label="매핑 부서" value={dept} onChange={(e) => setDept(e.target.value)}>
          <option value="">부서 선택</option>
          {(org?.departments ?? []).map((d) => <option key={d.deptId} value={d.deptId}>{d.deptName} ({d.deptId})</option>)}
        </select>
        <button type="button" className="btn btn-primary btn-sm" disabled={!role.trim() || !dept} onClick={() => void save(role.trim(), dept)}>저장</button>
      </div>
      <table className="table" style={{ marginTop: 10 }}>
        <thead><tr><th>역할</th><th>부서</th><th /></tr></thead>
        <tbody>
          {rows.length === 0 && <tr><td colSpan={3} style={{ color: "#64748b" }}>매핑이 없습니다. 휴가신청서의 총무팀 합의를 쓰려면 GA_TEAM 을 매핑하세요.</td></tr>}
          {rows.map((r) => (
            <tr key={r.roleCode}>
              <td>{ROLE_LABEL[r.roleCode] ? `${r.roleCode} · ${ROLE_LABEL[r.roleCode]}` : r.roleCode}</td>
              <td>{r.deptName} <small>({r.deptId})</small></td>
              <td><button type="button" className="btn btn-sm btn-danger" onClick={() => { if (confirm(`${r.roleCode} 매핑을 삭제하시겠습니까?`)) void save(r.roleCode, ""); }}>삭제</button></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
};

/** 게시판 관리: 새 게시판 추가 + 등록된 게시판 */
const BoardsAdmin: React.FC = () => {
  const { boards, addBoard } = useGroupware();
  const [bCompany, setBCompany] = useState<CompanyCode | "ALL">("KR");
  const [bCode, setBCode] = useState("");
  const [bName, setBName] = useState("");
  const [bDesc, setBDesc] = useState("");
  const [bSecret, setBSecret] = useState(true);
  const [bReceipt, setBReceipt] = useState(false);
  const [bShared, setBShared] = useState<CompanyCode[]>([]);
  const shareCandidates = (["KR", "VN", "CN", "ID"] as CompanyCode[]).filter((c) => c !== bCompany);

  const submitBoard = (e: React.FormEvent) => {
    e.preventDefault();
    if (!bCode.trim() || !bName.trim()) return;
    addBoard({
      companyCode: bCompany, boardCode: bCode.toUpperCase(), boardName: bName,
      description: bDesc || `${bCompany} 법인 전용 게시판`,
      allowSecretComment: bSecret, allowAttachment: true, trackReadReceipt: bReceipt,
      sharedCompanies: bCompany === "ALL" ? [] : bShared.filter((c) => c !== bCompany),
    });
    setBShared([]);
    setBCode(""); setBName(""); setBDesc("");
    alert("새 게시판이 추가되었습니다. 게시판 메뉴에서 바로 확인할 수 있습니다.");
  };

  return (
    <div className="grid-2">
      <div className="card">
        <div className="card-header"><span className="card-title">새 게시판 추가</span></div>
        <form onSubmit={submitBoard}>
          <div className="form-grid">
            <div className="field">
              <label>적용 법인 (격리 범위)</label>
              <select value={bCompany} onChange={(e) => setBCompany(e.target.value as CompanyCode | "ALL")}>
                {COMPANY_OPTIONS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
              </select>
            </div>
            <div className="field"><label>게시판 코드</label><input required value={bCode} onChange={(e) => setBCode(e.target.value)} placeholder="예: ID_SAFETY" /></div>
          </div>
          <div className="field"><label>게시판 명칭</label><input required value={bName} onChange={(e) => setBName(e.target.value)} placeholder="예: 인도네시아 안전보건 게시판" /></div>
          <div className="field"><label>설명</label><input value={bDesc} onChange={(e) => setBDesc(e.target.value)} placeholder="게시판 용도 설명" /></div>
          <div style={{ display: "flex", gap: 16, marginBottom: 14, fontSize: 13 }}>
            <label><input type="checkbox" checked={bSecret} onChange={(e) => setBSecret(e.target.checked)} /> 비밀댓글 허용</label>
            <label><input type="checkbox" checked={bReceipt} onChange={(e) => setBReceipt(e.target.checked)} /> 공지 읽음 확인</label>
          </div>
          {bCompany !== "ALL" && (
            <fieldset style={{ border: "none", padding: 0, margin: "0 0 14px", fontSize: 13 }}>
              <legend style={{ fontWeight: 600, marginBottom: 4 }}>공유 법인 (읽기·댓글 공유)</legend>
              <div style={{ display: "flex", gap: 16 }}>
                {shareCandidates.map((c) => (
                  <label key={c}>
                    <input
                      type="checkbox"
                      checked={bShared.includes(c)}
                      onChange={(e) => setBShared(e.target.checked ? [...bShared, c] : bShared.filter((x) => x !== c))}
                    /> {c}
                  </label>
                ))}
              </div>
            </fieldset>
          )}
          <button type="submit" className="btn btn-primary">게시판 추가</button>
        </form>
      </div>
      <div className="card">
        <div className="card-header"><span className="card-title">등록된 게시판 ({boards.length})</span></div>
        <table className="table">
          <thead><tr><th>법인</th><th>코드</th><th>게시판명</th><th>옵션</th></tr></thead>
          <tbody>
            {boards.map((b) => (
              <tr key={b.boardId}>
                <td><span className="badge badge-slate">{b.companyCode}</span></td>
                <td>{b.boardCode}</td><td>{b.boardName}</td>
                <td>{b.trackReadReceipt ? "읽음확인" : "일반"}{b.sharedCompanies.length > 0 && ` · 공유: ${b.sharedCompanies.join(", ")}`}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
};

/** [관리자 전용] 결재양식 관리 / 게시판 관리 (메뉴가 따로) */
export const AdminPage: React.FC<{ section: "forms" | "boards" }> = ({ section }) => {
  const { activeRole } = useGroupware();
  if (activeRole !== "SYSTEM_ADMIN") {
    return (
      <div className="security-banner">
        <strong>[RBAC 권한 차단 — 403 Forbidden]</strong><br />
        결재양식·게시판 관리는 <strong>SYSTEM_ADMIN</strong> 역할만 접근할 수 있습니다.
      </div>
    );
  }
  return section === "forms" ? <><FormsAdmin /><RoleDeptAdmin /></> : <BoardsAdmin />;
};
