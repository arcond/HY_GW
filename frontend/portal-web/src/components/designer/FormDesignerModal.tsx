import React, { useEffect, useRef, useState } from "react";
import { ApprovalFormTemplate, CompanyCode, FormCategory, LineEntryType, OrgTree, SecurityLevel, TemplateStep, useGroupware } from "../../context/GroupwareContext";
import { memberLabel } from "../ApprovalLineDialog";
import { DesignerHandle, FormDesigner } from "./FormDesigner";

export const ROLE_LABEL: Record<string, string> = { DEPT_HEAD: "기안자 부서장", ENTITY_HEAD: "법인장", GA_TEAM: "총무팀 (역할 매핑 부서장)" };
const DEFAULT_STEPS: TemplateStep[] = [{ type: "APPROVAL", role: "DEPT_HEAD" }, { type: "APPROVAL", role: "ENTITY_HEAD" }];

/** 양식 기본 결재선 편집: 단계마다 결재/합의 + 역할 또는 특정인. 특정인은 법인 양식에서만 (ALL 양식은 법인마다 사람이 달라서) */
const TemplateStepsEditor: React.FC<{ steps: TemplateStep[]; onChange: (s: TemplateStep[]) => void; allowPerson: boolean; org: OrgTree | null }> =
  ({ steps, onChange, allowPerson, org }) => {
    // 결재 유형·지정 방식·사람을 바꿔도 그 단계의 처리 기한(timeoutHours)은 그대로 둔다 (S04 보완 A)
    const set = (i: number, st: TemplateStep) =>
      onChange(steps.map((x, j) => (j === i ? (x.timeoutHours !== undefined ? { ...st, timeoutHours: x.timeoutHours } : st) : x)));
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
            <label style={{ fontSize: 12.5, whiteSpace: "nowrap" }}>
              기한{" "}
              <input type="number" min={1} max={720} step={1} style={{ width: 64 }} aria-label={`${i + 1}단계 처리 기한(시간)`}
                placeholder="24" value={st.timeoutHours ?? ""}
                onChange={(e) => {
                  // 비우면 서버 기본(24시간). 범위(1~720)는 서버가 다시 맞춘다
                  const n = e.target.value === "" ? undefined : Math.round(Number(e.target.value));
                  const { timeoutHours: _drop, ...rest } = st; // eslint-disable-line @typescript-eslint/no-unused-vars
                  onChange(steps.map((x, j) => (j === i ? (n === undefined || Number.isNaN(n) ? rest : { ...rest, timeoutHours: n }) : x)));
                }} />시간
            </label>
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
export const COMPANY_OPTIONS: [CompanyCode | "ALL", string][] = [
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

/** 저장된 양식 → 편집 값 (카테고리 이름 → 코드는 분류 목록을 읽은 뒤에 찾는다) */
const fromForm = (f: ApprovalFormTemplate, categories: FormCategory[]): FormDraft => ({
  formId: f.formId, companyCode: f.companyCode, formCode: f.formCode, formName: f.formName,
  workflowType: f.workflowType, minSecurityLevel: f.minSecurityLevel, steps: f.defaultSteps,
  categoryCode: categories.find((c) => c.categoryName === f.category)?.categoryCode ?? "",
  allowTrailingAgreement: f.allowTrailingAgreement === true,
});
const message = (e: unknown) => (e instanceof Error ? e.message : String(e));

/**
 * S03.1 결재양식 디자이너 모달: 양식 정보(이름·법인·카테고리·기본 결재선)와 3단 디자이너를 한 화면에서 설계한다.
 * - 새 양식: 「저장」 한 번으로 정보 + 정의를 POST (서버가 정의를 검증하고 v1 게시). 목록을 거쳐 다시 들어올 필요가 없다.
 * - 기존 양식: 「저장」은 바뀐 쪽만 보낸다(정보는 PUT, 설계는 초안 버전). 게시·폐기는 디자이너 도구 막대에서 따로 한다.
 * - 닫기: 배경 클릭·취소·ESC. 저장 안 한 변경이 있으면 확인한다. 열려 있는 동안 뒤 화면 스크롤을 잠근다.
 * 권한은 서버가 다시 판정한다 (ALL 양식은 SYSTEM_ADMIN, 법인 양식은 그 법인 관리자).
 */
export const FormDesignerModal: React.FC<{ form: ApprovalFormTemplate | null; onClose: () => void }> = ({ form, onClose }) => {
  const { addApprovalForm, updateApprovalForm, loadFormCategories, loadOrg, activeCompany } = useGroupware();
  const isNew = form == null;
  const [org, setOrg] = useState<OrgTree | null>(null);
  useEffect(() => { loadOrg().then(setOrg).catch(() => setOrg(null)); }, [activeCompany, loadOrg]);
  const [categories, setCategories] = useState<FormCategory[]>([]);
  const [draft, setDraft] = useState<FormDraft>(() => (form ? fromForm(form, []) : newDraft()));
  /** 마지막으로 불러온 정보 (바뀐 게 있는지 비교용) */
  const [base, setBase] = useState(() => JSON.stringify(draft));
  useEffect(() => {
    loadFormCategories().then((c) => {
      setCategories(c);
      // 기존 양식: 카테고리 이름 → 코드만 채운다 (응답 전 입력한 다른 값은 그대로 둔다)
      const code = form ? fromForm(form, c).categoryCode : "";
      if (code) {
        setDraft((d) => (d.categoryCode ? d : { ...d, categoryCode: code }));
        setBase((b) => { const o = JSON.parse(b) as FormDraft; return o.categoryCode ? b : JSON.stringify({ ...o, categoryCode: code }); });
      }
    }).catch(() => setCategories([]));
  }, [loadFormCategories]); // eslint-disable-line react-hooks/exhaustive-deps
  const dirty = JSON.stringify(draft) !== base;
  const [designDirty, setDesignDirty] = useState(false);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const savingRef = useRef(false);
  const designer = useRef<DesignerHandle>(null);
  const boxRef = useRef<HTMLDivElement>(null);
  /** 누르기가 배경에서 시작됐는지 (입력칸에서 끌다가 배경에서 놓아도 닫히지 않게) */
  const downOnBackdrop = useRef(false);
  const set = (patch: Partial<FormDraft>) => { setDraft((d) => ({ ...d, ...patch })); setError(""); };

  // 뒤 화면 스크롤 잠금 + 처음 포커스를 모달로. 닫으면 스크롤과 포커스(연 버튼)를 원래대로
  useEffect(() => {
    const prev = document.body.style.overflow;
    const opener = document.activeElement as HTMLElement | null;
    document.body.style.overflow = "hidden";
    boxRef.current?.focus();
    return () => { document.body.style.overflow = prev; opener?.focus?.(); };
  }, []);
  // ESC: 미리보기 창은 자기 ESC 를 stopPropagation 하므로 여기까지 오지 않는다
  const closeRef = useRef<() => void>(() => {});
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape") closeRef.current(); };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, []);

  /** 배경 클릭·취소·ESC: 저장 안 한 변경이 있을 때만 확인한다 */
  const requestClose = () => {
    if (saving) return;
    if ((dirty || designDirty) && !confirm("저장하지 않은 변경이 있습니다. 버리고 닫을까요?")) return;
    onClose();
  };
  closeRef.current = requestClose;

  const save = async () => {
    if (!draft.formName.trim() || (isNew && !draft.formCode.trim())) { setError("양식 코드와 이름을 입력하세요."); return; }
    // 전사 공통 양식은 법인마다 사람이 달라서 특정인 단계를 뺀다 (기존 규칙)
    const steps = draft.companyCode === "ALL" ? draft.steps.filter((st) => st.userId === undefined) : draft.steps;
    if (!steps.some((st) => st.type === "APPROVAL")) { setError("기본 결재선에 결재 단계가 하나 이상 있어야 합니다."); return; }
    const category = draft.categoryCode ? { categoryCode: draft.categoryCode } : {};
    if (savingRef.current) return;
    savingRef.current = true;
    setSaving(true); setError("");
    try {
      if (isNew) {
        // 설계 검증(편의) → 정보와 정의를 한 번에 만든다. 최종 판정은 서버(ApprovalFormFields)
        const schema = designer.current?.check();
        if (!schema) { setError("입력 항목 설계에 고칠 곳이 있습니다. 표시된 항목을 확인하세요."); return; }
        try {
          await addApprovalForm({
            ...category, schema, companyCode: draft.companyCode, formCode: draft.formCode.trim().toUpperCase(), formName: draft.formName.trim(),
            category: categories.find((c) => c.categoryCode === draft.categoryCode)?.categoryName ?? "일반",
            workflowType: draft.workflowType, slaHours: SLA_HOURS[draft.workflowType], minSecurityLevel: draft.minSecurityLevel, defaultSteps: steps,
            allowTrailingAgreement: draft.allowTrailingAgreement,
          });
        } catch (e) { designer.current?.fail(e); throw e; }
      } else {
        // 설계 초안을 먼저 저장 (실패하면 디자이너가 문구·항목을 표시하고 모달은 열어 둔다)
        if (!(await (designer.current?.saveIfDirty() ?? Promise.resolve(true)))) return;
        // schema 를 보내지 않으면 서버가 정의·버전을 그대로 둔다
        if (dirty) {
          await updateApprovalForm(form.formId, {
            ...category,
            formName: draft.formName.trim(), workflowType: draft.workflowType, minSecurityLevel: draft.minSecurityLevel, defaultSteps: steps,
            allowTrailingAgreement: draft.allowTrailingAgreement,
          });
        }
      }
      onClose();
    } catch (e) {
      setError(message(e));
    } finally {
      savingRef.current = false;
      setSaving(false);
    }
  };

  return (
    <div className="modal-overlay"
      onMouseDown={(e) => { downOnBackdrop.current = e.target === e.currentTarget; }}
      onClick={(e) => { if (downOnBackdrop.current && e.target === e.currentTarget) requestClose(); }}>
      <div ref={boxRef} tabIndex={-1} className="modal modal-xl" role="dialog" aria-modal="true" aria-labelledby="fdm-title">
        <div className="card-header modal-xl-head">
          <span id="fdm-title" className="card-title">
            {isNew ? "새 결재 양식" : form.formName}
            {(dirty || designDirty) && <span className="badge badge-amber" style={{ marginLeft: 8 }}>저장 안 됨</span>}
          </span>
          <div className="admin-form-actions">
            <button type="button" className="btn btn-primary" disabled={saving || (!isNew && !dirty && !designDirty)} onClick={() => void save()}>
              {saving ? "저장 중…" : "저장"}
            </button>
            <button type="button" className="btn" disabled={saving} onClick={requestClose}>취소</button>
          </div>
        </div>
        <div className="modal-xl-body">
          {error && <div role="alert" className="designer-error">{error}</div>}
          <section className="fdm-info" aria-label="양식 정보">
            <div className="field">
              <label htmlFor="af-company">적용 법인</label>
              <select id="af-company" value={draft.companyCode} disabled={!isNew}
                onChange={(e) => set({ companyCode: e.target.value as CompanyCode | "ALL" })}>
                {COMPANY_OPTIONS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
              </select>
            </div>
            <div className="field">
              <label htmlFor="af-code">양식 코드</label>
              <input id="af-code" value={draft.formCode} disabled={!isNew} placeholder="예: BIZ_TRIP" onChange={(e) => set({ formCode: e.target.value })} />
            </div>
            <div className="field">
              <label htmlFor="af-name">양식 이름</label>
              <input id="af-name" value={draft.formName} placeholder="예: 해외출장 신청서" onChange={(e) => set({ formName: e.target.value })} />
            </div>
            <div className="field">
              <label htmlFor="af-cat">카테고리</label>
              <select id="af-cat" value={draft.categoryCode} onChange={(e) => set({ categoryCode: e.target.value })}>
                <option value="">(선택 안 함)</option>
                {categories.map((c) => <option key={c.categoryCode} value={c.categoryCode}>{c.categoryName}</option>)}
              </select>
            </div>
            <div className="field">
              <label htmlFor="af-wf">처리 기한</label>
              <select id="af-wf" value={draft.workflowType} onChange={(e) => set({ workflowType: e.target.value as WorkflowType })}>
                {(Object.keys(WF_LABEL) as WorkflowType[]).map((k) => <option key={k} value={k}>{WF_LABEL[k]}</option>)}
              </select>
            </div>
            <div className="field">
              <label htmlFor="af-sec">최소 보안 등급</label>
              <select id="af-sec" value={draft.minSecurityLevel} onChange={(e) => set({ minSecurityLevel: e.target.value as SecurityLevel })}>
                <option value="PUBLIC">PUBLIC (일반)</option>
                <option value="INTERNAL">INTERNAL (사내한)</option>
                <option value="CONFIDENTIAL">CONFIDENTIAL (대외비)</option>
              </select>
            </div>
            <div className="field fdm-info-wide">
              <label>기본 결재선 (기안자가 상신할 때 바꿀 수 있음{draft.companyCode === "ALL" ? ", 전사 공통 양식은 역할만" : ""})</label>
              <TemplateStepsEditor steps={draft.steps} onChange={(steps) => set({ steps })} allowPerson={draft.companyCode !== "ALL"} org={org} />
              <label style={{ display: "block", marginTop: 6, fontSize: 12.5 }}>
                <input type="checkbox" checked={draft.allowTrailingAgreement} onChange={(e) => set({ allowTrailingAgreement: e.target.checked })} />
                {" "}결재 뒤 합의 허용 (예: 부서장 결재 → 총무팀 합의. 끄면 마지막 단계는 결재여야 함)
              </label>
            </div>
          </section>
          <FormDesigner formId={form?.formId ?? null} handleRef={designer} onDirtyChange={setDesignDirty}
            meta={{ formName: draft.formName, defaultSteps: draft.steps, companyCode: draft.companyCode, minSecurityLevel: draft.minSecurityLevel }} />
        </div>
      </div>
    </div>
  );
};
