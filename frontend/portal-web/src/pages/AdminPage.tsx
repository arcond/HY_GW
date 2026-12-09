import React, { useCallback, useEffect, useMemo, useState } from "react";
import { AdminFormRow, CompanyCode, FormUpgradeReport, OrgTree, RoleDeptMapping, useGroupware } from "../context/GroupwareContext";
import { COMPANY_OPTIONS, FormDesignerModal, ROLE_LABEL } from "../components/designer/FormDesignerModal";
import { FormImportDialog } from "../components/FormImportDialog";


const errText = (e: unknown) => (e instanceof Error ? e.message : String(e));

/** S04 복제 창: 원본의 현재 게시 정의·설정으로 새 양식을 사용 중지 상태로 만든다. 대상은 현재 법인 또는 ALL(SYSTEM_ADMIN) */
const CloneDialog: React.FC<{ source: AdminFormRow; onClose: (newFormId?: number) => void }> = ({ source, onClose }) => {
  const { cloneApprovalForm, activeCompany, activeRole } = useGroupware();
  const [formCode, setFormCode] = useState(`${source.formCode}_COPY`.slice(0, 50));
  const [formName, setFormName] = useState(`${source.formName} (복사본)`.slice(0, 150));
  const [target, setTarget] = useState<string>(activeCompany);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const submit = async () => {
    if (!/^[A-Z][A-Z0-9_]{1,49}$/.test(formCode.trim().toUpperCase())) { setError("양식 코드는 영문 대문자로 시작하고 영문·숫자·_ 2~50자로 입력하세요."); return; }
    if (!formName.trim()) { setError("양식 이름을 입력하세요."); return; }
    setBusy(true); setError("");
    try {
      const out = await cloneApprovalForm(source.formId, { formCode: formCode.trim().toUpperCase(), formName: formName.trim(), targetCompany: target });
      onClose(out.formId);
    } catch (e) { setError(errText(e)); } finally { setBusy(false); }
  };
  return (
    <div className="modal-overlay" onClick={(e) => { if (e.target === e.currentTarget && !busy) onClose(); }}>
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="fcl-title" style={{ width: "min(520px, 94vw)" }}>
        <div className="card-header"><span id="fcl-title" className="card-title">양식 복제: {source.formName}</span></div>
        <p style={{ fontSize: 13, color: "#475569", marginTop: 0 }}>현재 게시된 정의와 기본 결재선을 복사해 <b>사용 중지 상태</b>의 새 양식을 만듭니다. 확인한 뒤 사용으로 바꾸세요.</p>
        {error && <div role="alert" className="designer-error">{error}</div>}
        <div className="field">
          <label htmlFor="fcl-target">대상 법인</label>
          <select id="fcl-target" value={target} onChange={(e) => setTarget(e.target.value)}>
            <option value={activeCompany}>{activeCompany} (현재 법인)</option>
            {activeRole === "SYSTEM_ADMIN" && <option value="ALL">전사 공통 (ALL)</option>}
          </select>
          {target === "ALL" && <small style={{ color: "#64748b" }}>전사 공통 양식에는 특정인 결재 단계가 복사되지 않습니다.</small>}
        </div>
        <div className="field"><label htmlFor="fcl-code">새 양식 코드</label><input id="fcl-code" maxLength={50} value={formCode} onChange={(e) => setFormCode(e.target.value)} /></div>
        <div className="field"><label htmlFor="fcl-name">새 양식 이름</label><input id="fcl-name" maxLength={150} value={formName} onChange={(e) => setFormName(e.target.value)} /></div>
        <div style={{ display: "flex", justifyContent: "flex-end", gap: 6 }}>
          <button type="button" className="btn" disabled={busy} onClick={() => onClose()}>취소</button>
          <button type="button" className="btn btn-primary" disabled={busy} onClick={() => void submit()}>{busy ? "복제 중…" : "복제"}</button>
        </div>
      </div>
    </div>
  );
};

/** S04 v1→v2 변환 결과 창 */
const UpgradeReportDialog: React.FC<{ report: FormUpgradeReport[]; onClose: () => void }> = ({ report, onClose }) => {
  const made = report.filter((r) => r.versionId != null);
  return (
    <div className="modal-overlay" onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="fup-title" style={{ width: "min(640px, 94vw)" }}>
        <div className="card-header">
          <span id="fup-title" className="card-title">v1 → v2 변환 결과</span>
          <button type="button" className="btn btn-sm" onClick={onClose}>닫기</button>
        </div>
        <p style={{ fontSize: 13, marginTop: 0 }}>
          {made.length}개 양식에 v2 초안을 만들었습니다. 디자이너에서 배치를 확인하고 게시하면 새 문서부터 적용됩니다 (기존 문서는 바뀌지 않음).
        </p>
        <table className="table">
          <thead><tr><th>양식</th><th>결과</th></tr></thead>
          <tbody>
            {[...made, ...report.filter((r) => r.versionId == null)].map((r) => (
              <tr key={r.formId}>
                <td>{r.formName ?? `#${r.formId}`}</td>
                <td>{r.versionId != null ? <span className="badge badge-green">v{r.versionNo} 초안 생성</span> : <small style={{ color: "#64748b" }}>건너뜀: {r.skipped}</small>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
};

/**
 * 결재양식 관리 (S03.1 → S04 리뉴얼)
 * - 관리자 목록 API 로 사용 중지 양식까지 모두 본다 (현재 법인 + ALL). 왼쪽 트리 = 법인 → 카테고리.
 * - 행마다 디자이너·복제·사용 전환, v1 양식은 v2 초안 만들기. 상단에서 구 양식 HTML 가져오기·v1 일괄 변환.
 * - 권한·범위는 서버가 다시 판정한다 (다른 법인 양식은 목록에 오지 않음, 게시 전 사용 전환은 409).
 */
const FormsAdmin: React.FC = () => {
  const { loadAdminForms, updateApprovalForm, upgradeFormsToV2, activeCompany, formatUtcToLocal } = useGroupware();
  const [rows, setRows] = useState<AdminFormRow[]>([]);
  const [loadError, setLoadError] = useState("");
  const [q, setQ] = useState("");
  const [status, setStatus] = useState<"" | "ACTIVE" | "INACTIVE">("");
  /** 왼쪽 트리 선택: 법인만, 또는 법인 + 카테고리. null 이면 전체 */
  const [node, setNode] = useState<{ company: string; category?: string } | null>(null);
  /** 열린 모달: "new" = 새 양식, 숫자 = 그 양식 고치기 */
  const [editing, setEditing] = useState<"new" | number | null>(null);
  const [cloning, setCloning] = useState<AdminFormRow | null>(null);
  const [importOpen, setImportOpen] = useState(false);
  const [upgradeReport, setUpgradeReport] = useState<FormUpgradeReport[] | null>(null);
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async () => {
    try { setRows(await loadAdminForms()); setLoadError(""); }
    catch (e) { setLoadError(errText(e)); }
  }, [loadAdminForms]);
  // loadAdminForms 는 법인이 바뀌면 새로 만들어진다 (X-Active-Company)
  useEffect(() => { setNode(null); void reload(); }, [reload, activeCompany]);

  const editingForm = typeof editing === "number" ? rows.find((f) => f.formId === editing) ?? null : null;

  // 트리: 법인(ALL 먼저) → 카테고리(분류 순서). 개수는 전체 양식 기준
  const tree = useMemo(() => {
    const byCompany = new Map<string, Map<string, { name: string; sort: number; count: number }>>();
    for (const f of rows) {
      const cats = byCompany.get(f.companyCode) ?? new Map<string, { name: string; sort: number; count: number }>();
      const c = cats.get(f.categoryCode) ?? { name: f.category, sort: f.categorySort, count: 0 };
      c.count++;
      cats.set(f.categoryCode, c);
      byCompany.set(f.companyCode, cats);
    }
    return [...byCompany.entries()]
      .sort(([a], [b]) => (a === "ALL" ? -1 : b === "ALL" ? 1 : a.localeCompare(b)))
      .map(([company, cats]) => ({
        company,
        count: [...cats.values()].reduce((n, c) => n + c.count, 0),
        categories: [...cats.entries()].map(([code, c]) => ({ code, ...c })).sort((a, b) => a.sort - b.sort || a.name.localeCompare(b.name, "ko")),
      }));
  }, [rows]);

  const needle = q.trim().toLowerCase();
  const shown = rows
    .filter((f) => !node || (f.companyCode === node.company && (node.category === undefined || f.categoryCode === node.category)))
    .filter((f) => !status || (status === "ACTIVE") === f.active)
    .filter((f) => !needle || `${f.formName} ${f.formCode}`.toLowerCase().includes(needle))
    .sort((a, b) => a.categorySort - b.categorySort || a.category.localeCompare(b.category, "ko") || a.formName.localeCompare(b.formName, "ko"));

  const toggleActive = async (f: AdminFormRow) => {
    if (!f.active && f.currentVersionId == null) { alert("게시된 버전이 없는 양식입니다. 디자이너에서 초안을 게시한 뒤 사용으로 바꾸세요."); return; }
    if (f.active && !confirm(`「${f.formName}」을(를) 사용 중지할까요?\n새 기안 목록에서 빠집니다. 이미 올린 문서는 그대로입니다.`)) return;
    try { await updateApprovalForm(f.formId, { active: !f.active }); await reload(); }
    catch (e) { alert(`바꾸지 못했습니다: ${errText(e)}`); }
  };

  const upgrade = async (formIds?: number[]) => {
    const what = formIds ? "이 양식에" : "게시된 v1 양식마다";
    if (!confirm(`${what} v2 초안 버전을 만듭니다.\n- 게시는 디자이너에서 확인한 뒤 따로 합니다 (기존 문서는 바뀌지 않음)\n- 본문 입력 양식·이미 초안이 있는 양식은 건너뜁니다`)) return;
    setBusy(true);
    try { setUpgradeReport(await upgradeFormsToV2(formIds)); await reload(); }
    catch (e) { alert(`변환하지 못했습니다: ${errText(e)}`); }
    finally { setBusy(false); }
  };

  const openAfterReload = async (formId: number) => { await reload(); setEditing(formId); };
  const nodeOn = (company: string, category?: string) => node?.company === company && node.category === category;

  return (
    <div className="card">
      <div className="card-header">
        <span className="card-title">결재양식 관리 <small style={{ color: "#64748b", fontWeight: 400 }}>({shown.length}/{rows.length}개)</small></span>
        <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
          <input aria-label="양식 검색" placeholder="양식 이름·코드 검색" value={q} onChange={(e) => setQ(e.target.value)} />
          <select aria-label="사용 상태" value={status} onChange={(e) => setStatus(e.target.value as typeof status)}>
            <option value="">전체 상태</option><option value="ACTIVE">사용 중</option><option value="INACTIVE">사용 중지</option>
          </select>
          <button type="button" className="btn btn-sm" disabled={busy} onClick={() => void upgrade()}>v1 → v2 일괄 변환</button>
          <button type="button" className="btn btn-sm" onClick={() => setImportOpen(true)}>구 양식 가져오기</button>
          <button type="button" className="btn btn-primary btn-sm" onClick={() => setEditing("new")}>+ 새 양식 만들기</button>
        </div>
      </div>
      {loadError && <div role="alert" className="designer-error">양식 목록을 불러오지 못했습니다: {loadError}</div>}
      <div style={{ display: "flex", gap: 14, alignItems: "flex-start" }}>
        <nav aria-label="법인·카테고리" style={{ width: 170, flex: "none", fontSize: 13 }}>
          <button type="button" className="appr-link" style={{ fontWeight: node == null ? 700 : 400 }} aria-current={node == null ? "true" : undefined}
            onClick={() => setNode(null)}>전체 ({rows.length})</button>
          {tree.map((t) => (
            <div key={t.company} style={{ marginTop: 6 }}>
              <button type="button" className="appr-link" style={{ fontWeight: nodeOn(t.company) ? 700 : 600 }}
                aria-current={nodeOn(t.company) ? "true" : undefined} onClick={() => setNode({ company: t.company })}>
                {t.company === "ALL" ? "전사 공통 (ALL)" : t.company} ({t.count})
              </button>
              <ul style={{ listStyle: "none", margin: "2px 0 0", paddingLeft: 12 }}>
                {t.categories.map((c) => (
                  <li key={c.code}>
                    <button type="button" className="appr-link" style={{ fontWeight: nodeOn(t.company, c.code) ? 700 : 400 }}
                      aria-current={nodeOn(t.company, c.code) ? "true" : undefined}
                      onClick={() => setNode({ company: t.company, category: c.code })}>{c.name} ({c.count})</button>
                  </li>
                ))}
              </ul>
            </div>
          ))}
        </nav>
        <div style={{ flex: 1, minWidth: 0, overflowX: "auto" }}>
          {shown.length === 0 ? <p className="appr-side-empty">양식이 없습니다.</p> : (
            <table className="table">
              <thead><tr style={{ whiteSpace: "nowrap" }}><th>카테고리</th><th>양식 이름</th><th>코드</th><th>법인</th><th>버전</th><th>문서</th><th>마지막 수정</th><th /></tr></thead>
              <tbody>
                {shown.map((f) => (
                  <tr key={f.formId} style={f.active ? undefined : { color: "#64748b" }}>
                    <td style={{ whiteSpace: "nowrap" }}>{f.category}</td>
                    <td style={{ minWidth: 120 }}>
                      <button type="button" className="appr-link" onClick={() => setEditing(f.formId)}>{f.formName}</button>
                      {!f.active && <span className="badge badge-slate" style={{ marginLeft: 6 }}>사용 중지</span>}
                      {f.draftVersionNo != null && <span className="badge badge-amber" style={{ marginLeft: 6 }}>초안 v{f.draftVersionNo}</span>}
                    </td>
                    <td>{f.formCode}</td>
                    <td><span className="badge badge-slate">{f.companyCode}</span></td>
                    <td style={{ whiteSpace: "nowrap" }}>
                      {f.currentVersionNo == null ? <small>게시 전</small> : (
                        <>v{f.currentVersionNo} <small style={{ color: "#64748b" }}>· 정의 {f.currentSchemaVersion === 2 ? "v2" : "v1"}</small></>
                      )}
                    </td>
                    <td style={{ whiteSpace: "nowrap" }}>{f.docCount}</td>
                    <td><small>{f.updatedBy || "-"}{f.updatedAtUtc ? ` · ${formatUtcToLocal(f.updatedAtUtc)}` : ""}</small></td>
                    <td style={{ minWidth: 190 }}><div style={{ display: "flex", flexWrap: "wrap", gap: 4 }}>
                      <button type="button" className="btn btn-sm" onClick={() => setEditing(f.formId)}>디자이너</button>
                      <button type="button" className="btn btn-sm" disabled={f.currentVersionId == null}
                        title={f.currentVersionId == null ? "게시된 버전이 있어야 복제할 수 있습니다" : undefined} onClick={() => setCloning(f)}>복제</button>
                      {f.currentSchemaVersion === 1 && f.draftVersionId == null && f.fields.length > 0 && (
                        <><button type="button" className="btn btn-sm" disabled={busy} onClick={() => void upgrade([f.formId])}>v2 초안</button></>
                      )}
                      <button type="button" className="btn btn-sm" onClick={() => void toggleActive(f)}>{f.active ? "사용 중지" : "사용"}</button>
                    </div></td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </div>
      {(editing === "new" || editingForm) && (
        <FormDesignerModal key={String(editing)} form={editingForm} onClose={() => { setEditing(null); void reload(); }} />
      )}
      {cloning && <CloneDialog source={cloning} onClose={(id) => { setCloning(null); if (id != null) void openAfterReload(id); }} />}
      {importOpen && (
        <FormImportDialog onClose={(changed) => { setImportOpen(false); if (changed) void reload(); }}
          onOpenForm={(id) => { setImportOpen(false); void openAfterReload(id); }} />
      )}
      {upgradeReport && <UpgradeReportDialog report={upgradeReport} onClose={() => setUpgradeReport(null)} />}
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
