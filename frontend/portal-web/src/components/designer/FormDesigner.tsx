import React, { useCallback, useEffect, useImperativeHandle, useMemo, useState } from "react";
import { ApprovalFormTemplate, FormFieldDef, FormFieldValues, FormVersion, TemplateStep, useGroupware } from "../../context/GroupwareContext";
import { FormRenderer } from "../FormRenderer";
import { Canvas } from "./Canvas";
import { Palette } from "./Palette";
import { PropertyPanel } from "./PropertyPanel";
import { PreviewMode, Toolbar } from "./Toolbar";
import {
  History, Problem, ROLES, STAGES, Schema, addField, addSection, commit, errorKey, findCell, normalize, redo, renameKey,
  stageAccess, startHistory, toV2, typeChanges, undo, validate,
} from "./designerModel";

/** 버전의 schema_json → 디자이너 상태 (v2). 옛 문자열 항목 등 객체가 아닌 항목은 버린다 */
const parse = (json: string): Schema => {
  let raw: Partial<Schema> = {};
  try { raw = JSON.parse(json) as Partial<Schema>; } catch { /* 잘못된 정의는 빈 양식으로 연다 */ }
  const fields = (Array.isArray(raw.fields) ? raw.fields : []).filter((f): f is FormFieldDef => !!f && typeof f === "object");
  return toV2({ ...raw, fields });
};
const message = (e: unknown) => (e instanceof Error ? e.message : String(e));

/** 모달이 디자이너에 요청하는 저장 동작 (S03.1: 양식 정보와 설계를 모달의 「저장」 하나로 저장) */
export interface DesignerHandle {
  /** 새 양식: 검증해 서버로 보낼 정의. 문제가 있으면 캔버스에 표시하고 null */
  check: () => Schema | null;
  /** 기존 양식: 바뀐 초안 버전을 저장. 실패 문구는 디자이너가 보인다 */
  saveIfDirty: () => Promise<boolean>;
  /** 서버 거부 문구를 보이고, 찾은 항목을 캔버스에 표시한다 */
  fail: (e: unknown) => void;
}

/** 디자이너가 쓰는 양식 정보: 모달에서 편집 중인 값 (새 양식은 아직 서버에 없다) */
export interface DesignerMeta {
  formName: string; defaultSteps: TemplateStep[];
  companyCode: ApprovalFormTemplate["companyCode"]; minSecurityLevel: ApprovalFormTemplate["minSecurityLevel"];
}

/**
 * S03 3단 노코드 양식 디자이너 (관리자 > 결재양식 관리).
 * 상태는 양식 정의 JSON 하나(되돌리기 50단계)이고, 저장은 S02 버전 API 로만 한다: 초안(DRAFT) 고치기·게시·새 버전 복사·폐기.
 * 게시된 버전은 읽기 전용. 대외비·전사 공통(ALL) 양식은 SYSTEM_ADMIN 역할만 편집 버튼이 보인다 (서버가 다시 막는다).
 * S03.1: formId 가 null 이면 새 양식 모드 — 버전 API 를 부르지 않고 정의를 화면에만 두며, 모달이 handleRef.check() 로 받아 양식과 함께 만든다.
 */
export const FormDesigner: React.FC<{
  formId: number | null; meta: DesignerMeta; handleRef?: React.Ref<DesignerHandle>; onDirtyChange?: (dirty: boolean) => void;
}> = ({ formId, meta, handleRef, onDirtyChange }) => {
  const { loadFormVersions, createFormVersion, updateFormVersion, publishFormVersion, retireFormVersion, currentUser } = useGroupware();
  const [versions, setVersions] = useState<FormVersion[]>([]);
  const [versionId, setVersionId] = useState<number | null>(null);
  const [hist, setHist] = useState<History>(() => startHistory(toV2({ fields: [] })));
  const [base, setBase] = useState("");
  const [selected, setSelected] = useState<string | null>(null);
  const [problems, setProblems] = useState<Problem[]>([]);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [busy, setBusy] = useState(false);
  const [preview, setPreview] = useState<PreviewMode | null>(null);
  const [values, setValues] = useState<FormFieldValues>({});
  const [pvStage, setPvStage] = useState("AGREEMENT");
  const [pvRole, setPvRole] = useState("");

  const schema = hist.present;
  const version = versions.find((v) => v.versionId === versionId);
  const isNew = formId == null;
  const restricted = meta.companyCode === "ALL" || meta.minSecurityLevel === "CONFIDENTIAL";
  const canEdit = !restricted || (currentUser?.roles ?? []).includes("SYSTEM_ADMIN");
  // 새 양식은 버전이 없으므로 처음부터 편집 가능 (만들 때 서버가 v1 게시)
  const readOnly = !canEdit || (!isNew && version?.status !== "DRAFT");
  const dirty = !readOnly && JSON.stringify(schema) !== base;
  useEffect(() => { onDirtyChange?.(dirty); }, [dirty, onDirtyChange]);

  const open = (v: FormVersion | undefined) => {
    const s = parse(v?.schemaJson ?? "{}");
    setVersionId(v?.versionId ?? null);
    setHist(startHistory(s));
    setBase(JSON.stringify(s));
    setSelected(null); setProblems([]); setValues({});
  };
  /** 버전 목록을 다시 읽고 고른다: 지정 id → 가장 최근 초안 → 사용 중 버전 */
  const reload = useCallback(async (pick?: number) => {
    if (formId == null) { setVersions([]); open(undefined); return; }
    const vs = await loadFormVersions(formId);
    setVersions(vs);
    open(vs.find((v) => v.versionId === pick) ?? vs.find((v) => v.status === "DRAFT") ?? vs.find((v) => v.isCurrent) ?? vs[0]);
  }, [formId, loadFormVersions]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { setError(""); setNotice(""); reload().catch((e) => setError(message(e))); }, [reload]);

  const change = (next: Schema, tag?: string) => { setHist((h) => commit(h, next, tag)); setProblems([]); setNotice(""); };

  /** 서버 거부 문구를 그대로 보이고, 문구에서 찾은 항목을 캔버스에 표시한다 */
  const fail = (e: unknown) => {
    const msg = message(e);
    setError(msg);
    const key = errorKey(schema, msg);
    if (key) { setProblems([{ key, message: msg }]); setSelected(key); }
  };
  const run = async (action: () => Promise<void>) => {
    setBusy(true); setError(""); setNotice("");
    try { await action(); } catch (e) { fail(e); }
    setBusy(false);
  };

  /** 초안 저장 (클라이언트 검증은 편의, 최종 판정은 서버) */
  const saveDraft = async (): Promise<boolean> => {
    const found = validate(schema);
    if (found.length) { setProblems(found); setError(found[0].message); if (found[0].key) setSelected(found[0].key); return false; }
    await updateFormVersion(formId!, versionId!, normalize(schema));
    setBase(JSON.stringify(schema));
    return true;
  };
  useImperativeHandle(handleRef, () => ({
    check: () => {
      const found = validate(schema);
      if (found.length) { setProblems(found); setError(found[0].message); if (found[0].key) setSelected(found[0].key); return null; }
      return normalize(schema);
    },
    saveIfDirty: async () => {
      if (!dirty) return true;
      try { return await saveDraft(); } catch (e) { fail(e); return false; }
    },
    fail,
  }));
  const published = useMemo(() => { const cur = versions.find((v) => v.isCurrent); return cur ? parse(cur.schemaJson) : null; }, [versions]);
  const changedTypes = readOnly ? [] : typeChanges(schema, published);

  const onSave = () => run(async () => { if (await saveDraft()) setNotice("초안을 저장했습니다."); });
  const onPublish = () => run(async () => {
    if (dirty && !(await saveDraft())) return;
    const warn = changedTypes.length ? `\n\n사용 중인 버전과 형식이 달라진 항목: ${changedTypes.join(", ")} (기존 문서는 저장된 정의를 그대로 씁니다)` : "";
    if (!confirm(`게시하면 새 문서부터 이 버전을 씁니다. 기존 문서는 저장된 정의를 그대로 씁니다.${warn}`)) return;
    const id = versionId!;
    await publishFormVersion(formId!, id);
    await reload(id);
    setNotice("게시했습니다. 새 결재부터 이 버전을 씁니다.");
  });
  const onCopy = () => run(async () => {
    await createFormVersion(formId!, normalize(schema));
    await reload();
    setNotice("새 초안을 만들었습니다. 고친 뒤 임시 저장·게시하세요.");
  });
  const onRetire = () => run(async () => {
    if (!version || !confirm(`v${version.versionNo} 버전을 폐기하시겠습니까?`)) return;
    await retireFormVersion(formId!, version.versionId);
    await reload(version.versionId);
  });
  const onVersion = (id: number) => {
    if (dirty && !confirm("저장하지 않은 변경이 있습니다. 버리고 다른 버전을 열까요?")) return;
    setError(""); setNotice("");
    open(versions.find((v) => v.versionId === id));
  };

  /** 팔레트 누르기: 고른 항목 바로 뒤(자리 없으면 아래 줄), 없으면 맨 끝 */
  const onAdd = (type: FormFieldDef["type"]) => {
    const at = selected ? findCell(schema, selected) : null;
    const r = addField(schema, type, at ? { ...at, c: at.c + 1 } : undefined);
    change(r.schema); setSelected(r.key);
  };
  const onRename = (from: string, to: string) => {
    const r = renameKey(schema, from, to);
    if (typeof r === "string") return r;
    change(r); setSelected(to);
    return null;
  };

  // 입력칸 밖에서 Ctrl+Z / Ctrl+Y (입력칸 안에서는 브라우저 글자 되돌리기를 그대로 둔다)
  const onKeyDown = (e: React.KeyboardEvent) => {
    if (readOnly || !(e.ctrlKey || e.metaKey) || (e.target as HTMLElement).closest("input, textarea, select, [contenteditable=true]")) return;
    const k = e.key.toLowerCase();
    if (k === "z" && !e.shiftKey) { e.preventDefault(); setHist(undo); }
    else if (k === "y" || (k === "z" && e.shiftKey)) { e.preventDefault(); setHist(redo); }
  };

  const errorKeys = useMemo(() => new Set(problems.map((p) => p.key).filter((k): k is string => !!k)), [problems]);
  const drafterDefs = schema.fields.filter((f) => stageAccess(schema.permissions, f.key, "DRAFT") !== "hidden");
  const approverDefs = schema.fields.filter((f) => stageAccess(schema.permissions, f.key, pvStage, pvRole || undefined) !== "hidden");
  const approverEditable = approverDefs.filter((f) => stageAccess(schema.permissions, f.key, pvStage, pvRole || undefined) === "editable").map((f) => f.key);

  return (
    <div className="dz" onKeyDown={onKeyDown}>
      <Toolbar versions={versions} versionId={versionId} onVersion={onVersion} canEdit={canEdit} dirty={dirty} busy={busy}
        canUndo={!readOnly && hist.past.length > 0} canRedo={!readOnly && hist.future.length > 0}
        onUndo={() => setHist(undo)} onRedo={() => setHist(redo)} onSave={() => void onSave()} onPublish={() => void onPublish()}
        onCopy={() => void onCopy()} onRetire={() => void onRetire()} onPreview={setPreview} />
      {isNew && canEdit && <div className="dz-hint">새 양식: 위 「저장」을 누르면 양식 정보와 이 설계가 함께 저장되고 v1로 게시됩니다.</div>}
      {!canEdit && <div className="admin-notice-ok" role="status">대외비·전사 공통 양식은 SYSTEM_ADMIN 역할만 고칠 수 있습니다. 보기만 가능합니다.</div>}
      {canEdit && version && version.status !== "DRAFT" && <div className="dz-hint">게시·폐기된 버전은 고칠 수 없습니다. "새 버전으로 복사"로 초안을 만들어 고치세요.</div>}
      {changedTypes.length > 0 && <div className="dz-warn" role="status">사용 중인 버전과 형식이 달라진 항목: {changedTypes.join(", ")}. 기존 문서는 저장된 정의로 그대로 보입니다.</div>}
      {notice && <div className="admin-notice-ok" role="status">{notice}</div>}
      {error && <div role="alert" className="designer-error">{error}</div>}

      <div className="dz-body">
        <Palette disabled={readOnly} onAdd={onAdd} onAddSection={() => change(addSection(schema))} />
        <Canvas schema={schema} formName={meta.formName} steps={meta.defaultSteps} selected={selected} errorKeys={errorKeys} disabled={readOnly}
          values={values} onValues={setValues} onSelect={setSelected} onChange={change} />
        <PropertyPanel schema={schema} selected={selected} disabled={readOnly} onChange={change} onRename={onRename} />
      </div>

      {preview && (
        <div className="modal-overlay" onClick={(e) => { e.stopPropagation(); setPreview(null); }}
          onKeyDown={(e) => { if (e.key === "Escape") { e.stopPropagation(); setPreview(null); } }}>
          <div className="modal dz-preview" role="dialog" aria-modal="true" aria-label="양식 미리보기" onClick={(e) => e.stopPropagation()}>
            <div className="dz-tabs" role="tablist">
              {([["drafter", "기안자 보기"], ["approver", "결재자 보기"], ["print", "인쇄 보기"]] as [PreviewMode, string][]).map(([m, l]) => (
                <button key={m} type="button" role="tab" aria-selected={preview === m} className={preview === m ? "active" : ""} onClick={() => setPreview(m)}>{l}</button>
              ))}
              <span className="dz-toolbar-gap" />
              <button type="button" className="btn btn-sm" autoFocus onClick={() => setPreview(null)}>닫기</button>
            </div>
            {preview === "approver" && (
              <div className="dz-row">
                <label>단계 <select value={pvStage} onChange={(e) => setPvStage(e.target.value)}>
                  {STAGES.filter(([s]) => s !== "DRAFT").map(([s, l]) => <option key={s} value={s}>{l}</option>)}
                </select></label>
                <label>맡은 역할 <select value={pvRole} onChange={(e) => setPvRole(e.target.value)}>
                  <option value="">(없음)</option>
                  {ROLES.map(([r, l]) => <option key={r} value={r}>{l}</option>)}
                </select></label>
                <span className="dz-hint">입력칸은 이 단계에서 고칠 수 있는 항목입니다.</span>
              </div>
            )}
            <div className={`dz-paper${schema.layout?.paper === "A4_LANDSCAPE" ? " dz-landscape" : ""}`}>
              <h3 className="dz-paper-title">{schema.layout?.header?.title || meta.formName}</h3>
              {preview === "drafter" && <FormRenderer mode="edit" defs={schema.fields} layout={schema.layout} permissions={schema.permissions} values={values} onChange={setValues} />}
              {preview === "approver" && <FormRenderer mode="view" defs={approverDefs} layout={schema.layout} values={values} onChange={setValues} editable={approverEditable} />}
              {preview === "print" && <FormRenderer mode="print" defs={drafterDefs} layout={schema.layout} values={values} />}
              {(schema.notes ?? []).length > 0 && <ul className="dz-notes">{(schema.notes ?? []).map((n, i) => <li key={i}>{n}</li>)}</ul>}
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
