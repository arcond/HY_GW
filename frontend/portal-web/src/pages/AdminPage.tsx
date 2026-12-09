import React, { useEffect, useState } from "react";
import { ApprovalFormTemplate, CompanyCode, FormCategory, LineEntryType, OrgTree, RoleDeptMapping, SecurityLevel, TemplateStep, useGroupware } from "../context/GroupwareContext";
import { memberLabel } from "../components/ApprovalLineDialog";
import { FormDesigner } from "../components/designer/FormDesigner";

const ROLE_LABEL: Record<string, string> = { DEPT_HEAD: "기안자 부서장", ENTITY_HEAD: "법인장", GA_TEAM: "총무팀 (역할 매핑 부서장)" };
const DEFAULT_STEPS: TemplateStep[] = [{ type: "APPROVAL", role: "DEPT_HEAD" }, { type: "APPROVAL", role: "ENTITY_HEAD" }];

/** 양식 기본 결재선 편집: 단계마다 결재/합의 + 역할 또는 특정인. 특정인은 법인 양식에서만 (ALL 양식은 법인마다 사람이 달라서) */
const TemplateStepsEditor: React.FC<{ steps: TemplateStep[]; onChange: (s: TemplateStep[]) => void; allowPerson: boolean; org: OrgTree | null }> =
  ({ steps, onChange, allowPerson, org }) => {
    const set = (i: number, st: TemplateStep) => onChange(steps.map((x, j) => (j === i ? st : x)));
    const people = (org?.members ?? []).filter((m, i, arr) => arr.findIndex((x) => x.userId === m.userId) === i);
    return (
      <div>
        {steps.map((st, i) => (
          <div key={i} style={{ display: "flex", gap: 6, alignItems: "center", marginBottom: 4 }}>
            <span style={{ width: 18 }}>{i + 1}</span>
            <select value={st.type} aria-label="결재 유형" onChange={(e) => set(i, { ...st, type: e.target.value as LineEntryType })}>
              <option value="APPROVAL">결재</option>
              <option value="AGREEMENT">합의</option>
            </select>
            <select value={st.userId !== undefined ? "USER" : "ROLE"} aria-label="지정 방식"
              onChange={(e) => set(i, e.target.value === "USER" ? { type: st.type, userId: people[0]?.userId ?? "" } : { type: st.type, role: "DEPT_HEAD" })}>
              <option value="ROLE">역할</option>
              {allowPerson && <option value="USER">특정인</option>}
            </select>
            {st.userId !== undefined ? (
              <select value={st.userId} aria-label="결재자" onChange={(e) => set(i, { type: st.type, userId: e.target.value })}>
                {people.map((m) => <option key={m.userId} value={m.userId}>{memberLabel(org, m.userId)} ({m.userId})</option>)}
              </select>
            ) : (
              <select value={st.role} aria-label="역할" onChange={(e) => set(i, { type: st.type, role: e.target.value })}>
                {Object.entries(ROLE_LABEL).map(([k, label]) => <option key={k} value={k}>{label}</option>)}
                {st.role && !ROLE_LABEL[st.role] && <option value={st.role}>{st.role}</option>}
              </select>
            )}
            <button type="button" className="btn btn-sm" aria-label="삭제" disabled={steps.length <= 1}
              onClick={() => onChange(steps.filter((_, j) => j !== i))}>✕</button>
          </div>
        ))}
        <button type="button" className="btn btn-sm" disabled={steps.length >= 10}
          onClick={() => onChange([...steps, { type: "APPROVAL", role: "DEPT_HEAD" }])}>+ 단계 추가</button>
      </div>
    );
  };

type WorkflowType = ApprovalFormTemplate["workflowType"];
const WF_LABEL: Record<WorkflowType, string> = { STANDARD: "일반 (처리 기한 24시간)", FAST_TRACK: "신속 (12시간)", CRITICAL: "중요 (48시간)" };
const SLA_HOURS: Record<WorkflowType, number> = { STANDARD: 24, FAST_TRACK: 12, CRITICAL: 48 };
const COMPANY_OPTIONS: [CompanyCode | "ALL", string][] = [
  ["ALL", "전사 공통 (ALL)"], ["KR", "한국 본사 (KR)"], ["CN", "중국 법인 (CN)"], ["VN", "베트남 법인 (VN)"], ["ID", "인도네시아 법인 (ID)"],
];

/** 편집 중인 양식 (formId 가 null 이면 새 양식) */
interface FormDraft {
  formId: number | null; companyCode: CompanyCode | "ALL"; formCode: string; formName: string;
  workflowType: WorkflowType; minSecurityLevel: SecurityLevel; steps: TemplateStep[];
  /** 분류 코드 (입력 항목 정의는 S03 디자이너가 버전 API 로 따로 저장한다) */
  categoryCode: string;
  /** 결재 뒤 합의 허용 (예: 부서장 결재 → 총무팀 합의) */
  allowTrailingAgreement: boolean;
}
const newDraft = (): FormDraft => ({
  formId: null, companyCode: "ALL", formCode: "", formName: "", workflowType: "STANDARD", minSecurityLevel: "INTERNAL",
  steps: DEFAULT_STEPS, categoryCode: "", allowTrailingAgreement: false,
});

/** 결재양식 관리: 왼쪽 양식 목록에서 고르면 오른쪽에서 바로 보고 고친다 */
const FormsAdmin: React.FC = () => {
  const { forms, addApprovalForm, updateApprovalForm, loadFormCategories, loadOrg, activeCompany } = useGroupware();
  const [org, setOrg] = useState<OrgTree | null>(null);
  useEffect(() => { loadOrg().then(setOrg).catch(() => setOrg(null)); }, [activeCompany, loadOrg]);
  const [categories, setCategories] = useState<FormCategory[]>([]);
  useEffect(() => { loadFormCategories().then(setCategories).catch(() => setCategories([])); }, [loadFormCategories]);
  const [q, setQ] = useState("");
  const [draft, setDraft] = useState<FormDraft | null>(null);
  const [notice, setNotice] = useState("");
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  /** 마지막으로 불러오거나 저장한 상태 (바뀐 게 있는지 비교용) */
  const [base, setBase] = useState("");
  const dirty = draft != null && JSON.stringify(draft) !== base;
  /** 디자이너의 저장 안 된 초안 변경 (양식을 옮길 때 함께 확인) */
  const [designDirty, setDesignDirty] = useState(false);
  const leaveOk = () => !(dirty || designDirty) || confirm("저장하지 않은 변경이 있습니다. 버리고 이동할까요?");
  const load = (d: FormDraft | null) => { setDraft(d); setBase(d ? JSON.stringify(d) : ""); setError(""); setDesignDirty(false); };

  const open = (f: ApprovalFormTemplate) => {
    setNotice("");
    load({
      formId: f.formId, companyCode: f.companyCode, formCode: f.formCode, formName: f.formName,
      workflowType: f.workflowType, minSecurityLevel: f.minSecurityLevel, steps: f.defaultSteps,
      categoryCode: categories.find((c) => c.categoryName === f.category)?.categoryCode ?? "",
      allowTrailingAgreement: f.allowTrailingAgreement === true,
    });
  };
  const pick = (f: ApprovalFormTemplate) => { if (draft?.formId !== f.formId && leaveOk()) open(f); };
  const set = (patch: Partial<FormDraft>) => { if (draft) { setDraft({ ...draft, ...patch }); setNotice(""); } };
  const current = draft?.formId != null ? forms.find((f) => f.formId === draft.formId) : undefined;

  const save = async () => {
    if (!draft) return;
    if (!draft.formName.trim() || (draft.formId == null && !draft.formCode.trim())) { setError("양식 코드와 이름을 입력하세요."); return; }
    const steps = draft.companyCode === "ALL" ? draft.steps.filter((st) => st.userId === undefined) : draft.steps;
    if (!steps.some((st) => st.type === "APPROVAL")) { setError("기본 결재선에 결재 단계가 하나 이상 있어야 합니다."); return; }
    setSaving(true);
    try {
      const category = draft.categoryCode ? { categoryCode: draft.categoryCode } : {};
      if (draft.formId == null) {
        await addApprovalForm({
          // 새 양식은 항목 없는 본문 입력 양식으로 만들고, 항목은 추가한 뒤 디자이너에서 새 버전으로 설계한다
          ...category, schema: { fields: [] }, companyCode: draft.companyCode, formCode: draft.formCode.trim().toUpperCase(), formName: draft.formName.trim(),
          category: categories.find((c) => c.categoryCode === draft.categoryCode)?.categoryName ?? "일반",
          workflowType: draft.workflowType, slaHours: SLA_HOURS[draft.workflowType], minSecurityLevel: draft.minSecurityLevel, defaultSteps: steps,
        });
        load(null);
        setNotice(`"${draft.formName.trim()}" 양식을 추가했습니다. 전자결재 > 새 결재 진행에서 바로 쓸 수 있습니다.`);
      } else {
        // schema 를 보내지 않으면 서버가 정의·버전을 그대로 둔다. 입력 항목 정의는 디자이너의 버전 API 로만 바뀐다
        await updateApprovalForm(draft.formId, {
          ...category,
          formName: draft.formName.trim(), workflowType: draft.workflowType, minSecurityLevel: draft.minSecurityLevel, defaultSteps: steps,
          allowTrailingAgreement: draft.allowTrailingAgreement,
        });
        setBase(JSON.stringify(draft));
        setNotice("저장했습니다.");
      }
      setError("");
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  };

  const actions = draft && (
    <div className="admin-form-actions">
      <button type="button" className="btn btn-primary" disabled={saving || (draft.formId != null && !dirty)} onClick={() => void save()}>{draft.formId == null ? "양식 추가" : "저장"}</button>
      <button type="button" className="btn" disabled={saving || (current != null && !dirty)} onClick={() => (current ? open(current) : load(null))}>{current ? "되돌리기" : "취소"}</button>
    </div>
  );

  const needle = q.trim().toLowerCase();
  const shown = forms.filter((f) => !needle || `${f.formName} ${f.formCode}`.toLowerCase().includes(needle));
  const groups = [...new Set(shown.map((f) => f.category))];

  return (
    <div className="admin-forms">
      <div className="card admin-form-list">
        <div style={{ display: "flex", gap: 6 }}>
          <input aria-label="양식 검색" placeholder="양식 이름·코드 검색" value={q} onChange={(e) => setQ(e.target.value)} style={{ flex: 1, minWidth: 0 }} />
          <button type="button" className="btn btn-primary btn-sm" onClick={() => { if (leaveOk()) { setNotice(""); load(newDraft()); } }}>+ 새 양식</button>
        </div>
        {groups.length === 0 && <p className="appr-side-empty">양식이 없습니다.</p>}
        {groups.map((cat) => (
          <div key={cat}>
            <div className="admin-form-cat">{cat}</div>
            {shown.filter((f) => f.category === cat).map((f) => (
              <button key={f.formId} type="button" className={`admin-form-item ${draft?.formId === f.formId ? "active" : ""}`} onClick={() => pick(f)}>
                {f.formName} <small className="badge badge-slate">{f.companyCode}</small>
              </button>
            ))}
          </div>
        ))}
      </div>

      <div className="card">
        {notice && <div className="admin-notice-ok" role="status">{notice}</div>}
        {!draft ? (
          <p className="appr-side-empty">왼쪽에서 양식을 고르면 여기서 바로 보고 고칠 수 있습니다. 새 양식은 "+ 새 양식"을 누르세요.</p>
        ) : (
          <>
            <div className="card-header">
              <span className="card-title">{draft.formId == null ? "새 결재 양식" : current?.formName ?? draft.formName}
                {dirty && <span className="badge badge-amber" style={{ marginLeft: 8 }}>저장 안 됨</span>}</span>
              {actions}
            </div>
            <div className="form-grid">
              <div className="field">
                <label htmlFor="af-company">적용 법인</label>
                <select id="af-company" value={draft.companyCode} disabled={draft.formId != null}
                  onChange={(e) => set({ companyCode: e.target.value as CompanyCode | "ALL" })}>
                  {COMPANY_OPTIONS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                </select>
              </div>
              <div className="field">
                <label htmlFor="af-code">양식 코드</label>
                <input id="af-code" value={draft.formCode} disabled={draft.formId != null} placeholder="예: BIZ_TRIP" onChange={(e) => set({ formCode: e.target.value })} />
              </div>
            </div>
            <div className="form-grid">
              <div className="field">
                <label htmlFor="af-name">양식 이름</label>
                <input id="af-name" value={draft.formName} placeholder="예: 해외출장 신청서" onChange={(e) => set({ formName: e.target.value })} />
              </div>
              <div className="field">
                <label htmlFor="af-wf">처리 기한</label>
                <select id="af-wf" value={draft.workflowType} onChange={(e) => set({ workflowType: e.target.value as WorkflowType })}>
                  {(Object.keys(WF_LABEL) as WorkflowType[]).map((k) => <option key={k} value={k}>{WF_LABEL[k]}</option>)}
                </select>
              </div>
            </div>
            <div className="field">
              <label htmlFor="af-sec">최소 보안 등급</label>
              <select id="af-sec" value={draft.minSecurityLevel} onChange={(e) => set({ minSecurityLevel: e.target.value as SecurityLevel })}>
                <option value="PUBLIC">PUBLIC (일반)</option>
                <option value="INTERNAL">INTERNAL (사내한)</option>
                <option value="CONFIDENTIAL">CONFIDENTIAL (대외비)</option>
              </select>
            </div>
            <div className="field">
              <label>기본 결재선 (기안자가 상신할 때 바꿀 수 있음{draft.companyCode === "ALL" ? ", 전사 공통 양식은 역할만" : ""})</label>
              <TemplateStepsEditor steps={draft.steps} onChange={(steps) => set({ steps })} allowPerson={draft.companyCode !== "ALL"} org={org} />
              {draft.formId != null && (
                <label style={{ display: "block", marginTop: 6, fontSize: 12.5 }}>
                  <input type="checkbox" checked={draft.allowTrailingAgreement} onChange={(e) => set({ allowTrailingAgreement: e.target.checked })} />
                  {" "}결재 뒤 합의 허용 (예: 부서장 결재 → 총무팀 합의. 끄면 마지막 단계는 결재여야 함)
                </label>
              )}
            </div>
            <div className="field">
              <label htmlFor="af-cat">카테고리</label>
              <select id="af-cat" value={draft.categoryCode} onChange={(e) => set({ categoryCode: e.target.value })}>
                <option value="">(선택 안 함)</option>
                {categories.map((c) => <option key={c.categoryCode} value={c.categoryCode}>{c.categoryName}</option>)}
              </select>
            </div>
            {error && <div role="alert" className="designer-error">{error}</div>}
            <div style={{ marginTop: 10 }}>{actions}</div>
            <div className="field" style={{ marginTop: 16 }}>
              <label>입력 항목 설계 (항목이 없으면 본문 입력 양식)</label>
              {current
                ? <FormDesigner key={current.formId} form={current} onDirtyChange={setDesignDirty} />
                : <p className="appr-side-empty">양식을 추가한 뒤 여기서 입력 항목을 설계할 수 있습니다.</p>}
            </div>
          </>
        )}
      </div>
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
