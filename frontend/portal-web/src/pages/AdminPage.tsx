import React, { useEffect, useState } from "react";
import { CompanyCode, FormCategory, LineEntryType, OrgTree, SecurityLevel, TemplateStep, useGroupware } from "../context/GroupwareContext";
import { memberLabel } from "../components/ApprovalLineDialog";
import { FormDesign, FormDesigner, designFromForm, designToPayload, emptyDesign } from "../components/FormDesigner";

const ROLE_LABEL: Record<string, string> = { DEPT_HEAD: "기안자 부서장", ENTITY_HEAD: "법인장" };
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

/** [관리자 전용 콘솔] — 전자결재 양식·워크플로우 규칙 동적 추가 & 신규 게시판 동적 추가 */
export const AdminPage: React.FC = () => {
  const { activeRole, forms, addApprovalForm, updateApprovalForm, loadFormCategories, loadOrg, activeCompany, boards, addBoard } = useGroupware();
  const [org, setOrg] = useState<OrgTree | null>(null);
  useEffect(() => { if (activeRole === "SYSTEM_ADMIN") loadOrg().then(setOrg).catch(() => setOrg(null)); }, [activeRole, activeCompany, loadOrg]);
  const [categories, setCategories] = useState<FormCategory[]>([]);
  useEffect(() => { if (activeRole === "SYSTEM_ADMIN") loadFormCategories().then(setCategories).catch(() => setCategories([])); }, [activeRole, loadFormCategories]);
  const [fDesign, setFDesign] = useState<FormDesign>(emptyDesign);
  /** 항목(입력칸)을 고치는 중인 기존 양식 */
  const [designing, setDesigning] = useState<{ formId: number; design: FormDesign; error: string } | null>(null);
  const [fSteps, setFSteps] = useState<TemplateStep[]>(DEFAULT_STEPS);
  /** 기본 결재선을 고치는 중인 기존 양식 */
  const [editing, setEditing] = useState<{ formId: number; steps: TemplateStep[] } | null>(null);

  // 결재 양식 추가 폼
  const [fCompany, setFCompany] = useState<CompanyCode | "ALL">("ALL");
  const [fCode, setFCode] = useState("");
  const [fName, setFName] = useState("");
  const [fType, setFType] = useState<"STANDARD" | "FAST_TRACK" | "CRITICAL">("STANDARD");
  const [fSec, setFSec] = useState<SecurityLevel>("INTERNAL");

  // 게시판 추가 폼
  const [bCompany, setBCompany] = useState<CompanyCode | "ALL">("KR");
  const [bCode, setBCode] = useState("");
  const [bName, setBName] = useState("");
  const [bDesc, setBDesc] = useState("");
  const [bSecret, setBSecret] = useState(true);
  const [bReceipt, setBReceipt] = useState(false);
  const [bShared, setBShared] = useState<CompanyCode[]>([]);
  const shareCandidates = (["KR", "VN", "CN", "ID"] as CompanyCode[]).filter((c) => c !== bCompany);

  if (activeRole !== "SYSTEM_ADMIN") {
    return (
      <div className="security-banner">
        <strong>[RBAC 권한 차단 — 403 Forbidden]</strong><br />
        전자결재 양식 및 게시판 동적 추가는 <strong>SYSTEM_ADMIN</strong> 역할만 접근할 수 있습니다.
      </div>
    );
  }

  const hasApproval = (steps: TemplateStep[]) => steps.some((st) => st.type === "APPROVAL");

  const submitForm = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!fCode.trim() || !fName.trim()) return;
    const steps = fCompany === "ALL" ? fSteps.filter((st) => st.userId === undefined) : fSteps;
    if (!hasApproval(steps)) { alert("기본 결재선에 결재 단계가 하나 이상 있어야 합니다."); return; }
    try {
      await addApprovalForm({
        ...designToPayload(fDesign),
        companyCode: fCompany, formCode: fCode.toUpperCase(), formName: fName,
        category: categories.find((c) => c.categoryCode === fDesign.categoryCode)?.categoryName ?? "일반", workflowType: fType, slaHours: fType === "FAST_TRACK" ? 12 : 24,
        minSecurityLevel: fSec, defaultSteps: steps,
      });
    } catch (err) { alert(`양식 추가가 거부되었습니다: ${err instanceof Error ? err.message : String(err)}`); return; }
    setFCode(""); setFName(""); setFSteps(DEFAULT_STEPS); setFDesign(emptyDesign());
    alert("새 전자결재 양식이 추가되었습니다. 전자결재 > 새 기안 작성에서 바로 사용할 수 있습니다.");
  };

  const saveSteps = async () => {
    if (!editing) return;
    if (!hasApproval(editing.steps)) { alert("결재 단계가 하나 이상 있어야 합니다."); return; }
    try { await updateApprovalForm(editing.formId, { defaultSteps: editing.steps }); setEditing(null); }
    catch (err) { alert(`저장이 거부되었습니다: ${err instanceof Error ? err.message : String(err)}`); }
  };

  const openDesigner = (formId: number) => {
    const f = forms.find((x) => x.formId === formId);
    if (f) setDesigning({ formId, design: designFromForm(f, categories.find((c) => c.categoryName === f.category)?.categoryCode ?? ""), error: "" });
  };
  const saveDesign = async () => {
    if (!designing) return;
    try {
      // 항목을 모두 지우고 저장하면 항목 없는 자유 양식으로 돌아가므로 빈 schema 를 보낸다
      const payload = designToPayload(designing.design);
      await updateApprovalForm(designing.formId, { ...payload, schema: payload.schema ?? { fields: [] } });
      setDesigning(null);
    } catch (err) { setDesigning({ ...designing, error: err instanceof Error ? err.message : String(err) }); }
  };

  const stepsText = (steps: TemplateStep[]) => steps.map((st) =>
    `${st.type === "AGREEMENT" ? "합의" : "결재"} ${st.userId !== undefined ? memberLabel(org, st.userId) : ROLE_LABEL[st.role ?? ""] ?? st.role}`).join(" → ");
  const editingForm = editing ? forms.find((x) => x.formId === editing.formId) : undefined;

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
        <div className="card-header"><span className="card-title">전자결재 양식 · 워크플로우 동적 추가</span></div>
        <form onSubmit={(e) => void submitForm(e)}>
          <div className="form-grid">
            <div className="field">
              <label>적용 법인</label>
              <select value={fCompany} onChange={(e) => setFCompany(e.target.value as CompanyCode | "ALL")}>
                <option value="ALL">전사 공통 (ALL)</option>
                <option value="KR">한국 본사 (KR)</option>
                <option value="CN">중국 법인 (CN)</option>
                <option value="VN">베트남 법인 (VN)</option>
                <option value="ID">인도네시아 법인 (ID)</option>
              </select>
            </div>
            <div className="field">
              <label>워크플로우 규칙</label>
              <select value={fType} onChange={(e) => setFType(e.target.value as "STANDARD" | "FAST_TRACK" | "CRITICAL")}>
                <option value="STANDARD">STANDARD (24h SLA)</option>
                <option value="FAST_TRACK">FAST_TRACK (12h SLA)</option>
                <option value="CRITICAL">CRITICAL (48h SLA)</option>
              </select>
            </div>
          </div>
          <div className="form-grid">
            <div className="field"><label>양식 코드</label><input required value={fCode} onChange={(e) => setFCode(e.target.value)} placeholder="예: BIZ_TRIP" /></div>
            <div className="field"><label>양식 명칭</label><input required value={fName} onChange={(e) => setFName(e.target.value)} placeholder="예: 해외출장 신청서" /></div>
          </div>
          <div className="form-grid">
            <div className="field">
              <label htmlFor="add-cat">카테고리</label>
              <select id="add-cat" value={fDesign.categoryCode} onChange={(e) => setFDesign({ ...fDesign, categoryCode: e.target.value })}>
                <option value="">(기본)</option>
                {categories.map((c) => <option key={c.categoryCode} value={c.categoryCode}>{c.categoryName}</option>)}
              </select>
            </div>
            <div className="field">
              <label>기본 보안 등급</label>
              <select value={fSec} onChange={(e) => setFSec(e.target.value as SecurityLevel)}>
                <option value="PUBLIC">PUBLIC</option>
                <option value="INTERNAL">INTERNAL</option>
                <option value="CONFIDENTIAL">CONFIDENTIAL</option>
              </select>
            </div>
          </div>
          <div className="field">
            <label>기본 결재선 (기안자가 상신할 때 자유롭게 바꿀 수 있음{fCompany === "ALL" ? ", 전사 공통 양식은 역할만" : ""})</label>
            <TemplateStepsEditor steps={fSteps} onChange={setFSteps} allowPerson={fCompany !== "ALL"} org={org} />
          </div>
          <details className="field">
            <summary>입력 항목 설계 (비우면 본문 입력 양식)</summary>
            <FormDesigner value={fDesign} onChange={setFDesign} categories={categories} />
          </details>
          <button type="submit" className="btn btn-primary">결재 양식 추가</button>
        </form>
        <div style={{ marginTop: 18 }}>
          <strong style={{ fontSize: 12.5 }}>등록된 양식 ({forms.length})</strong>
          <table className="table" style={{ marginTop: 6 }}>
            <thead><tr><th>법인</th><th>코드</th><th>양식명</th><th>유형</th><th>기본 결재선</th></tr></thead>
            <tbody>
              {forms.map((f) => (
                <tr key={f.formId}>
                  <td><span className="badge badge-slate">{f.companyCode}</span></td>
                  <td>{f.formCode}</td><td>{f.formName}</td><td>{f.workflowType}</td>
                  <td style={{ fontSize: 12 }}>
                    {stepsText(f.defaultSteps)}{" "}
                    <button type="button" className="btn btn-sm" onClick={() => setEditing({ formId: f.formId, steps: f.defaultSteps })}>편집</button>{" "}
                    <button type="button" className="btn btn-sm" onClick={() => openDesigner(f.formId)}>항목 편집</button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {designing && (
            <div className="card" style={{ marginTop: 10 }}>
              <strong style={{ fontSize: 12.5 }}>{forms.find((x) => x.formId === designing.formId)?.formName} 입력 항목</strong>
              <FormDesigner value={designing.design} onChange={(design) => setDesigning({ ...designing, design })} categories={categories} />
              {designing.error && <div role="alert" className="designer-error">{designing.error}</div>}
              <div style={{ display: "flex", gap: 6, marginTop: 8 }}>
                <button type="button" className="btn btn-primary btn-sm" onClick={() => void saveDesign()}>저장</button>
                <button type="button" className="btn btn-sm" onClick={() => setDesigning(null)}>취소</button>
              </div>
            </div>
          )}
          {editing && (
            <div className="card" style={{ marginTop: 10 }}>
              <strong style={{ fontSize: 12.5 }}>{editingForm?.formName} 기본 결재선</strong>
              <TemplateStepsEditor steps={editing.steps} onChange={(steps) => setEditing({ ...editing, steps })}
                allowPerson={editingForm?.companyCode !== "ALL"} org={org} />
              <div style={{ display: "flex", gap: 6, marginTop: 8 }}>
                <button type="button" className="btn btn-primary btn-sm" onClick={() => void saveSteps()}>저장</button>
                <button type="button" className="btn btn-sm" onClick={() => setEditing(null)}>취소</button>
              </div>
            </div>
          )}
        </div>
      </div>

      <div className="card">
        <div className="card-header"><span className="card-title">신규 게시판 동적 추가</span></div>
        <form onSubmit={submitBoard}>
          <div className="form-grid">
            <div className="field">
              <label>적용 법인 (격리 범위)</label>
              <select value={bCompany} onChange={(e) => setBCompany(e.target.value as CompanyCode | "ALL")}>
                <option value="ALL">전사 공통 (ALL)</option>
                <option value="KR">한국 본사 (KR)</option>
                <option value="CN">중국 법인 (CN)</option>
                <option value="VN">베트남 법인 (VN)</option>
                <option value="ID">인도네시아 법인 (ID)</option>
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
        <div style={{ marginTop: 18 }}>
          <strong style={{ fontSize: 12.5 }}>등록된 게시판 ({boards.length})</strong>
          <table className="table" style={{ marginTop: 6 }}>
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
    </div>
  );
};
