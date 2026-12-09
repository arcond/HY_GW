import React, { useEffect, useState } from "react";
import type { CascadeNode, FormFieldDef, GridColumn } from "../../context/GroupwareContext";
import { PermissionMatrix } from "./PermissionMatrix";
import { KEY_RE, Schema, TYPE_LABEL, updateField } from "./designerModel";

const lines = (t: string) => t.split("\n").map((l) => l.trim()).filter(Boolean);

const treeToText = (nodes: CascadeNode[] = [], depth = 0): string[] =>
  nodes.flatMap((n) => [`${"  ".repeat(depth)}${n.label}`, ...treeToText(n.children, depth + 1)]);

/** 들여쓰기(2칸=한 단계) 글 → 트리. 단계를 건너뛰면 오류 (옛 설계 화면에서 옮김) */
const textToTree = (t: string): CascadeNode[] => {
  const root: CascadeNode[] = [];
  const stack: CascadeNode[][] = [root];
  for (const raw of t.split("\n")) {
    if (!raw.trim()) continue;
    const depth = Math.floor((raw.length - raw.trimStart().length) / 2);
    if (depth >= stack.length) throw new Error(`연결 목록 "${raw.trim()}" 의 들여쓰기가 한 단계보다 깊습니다.`);
    stack.length = depth + 1;
    const node: CascadeNode = { label: raw.trim() };
    stack[depth].push(node);
    const children: CascadeNode[] = [];
    node.children = children;
    stack.push(children);
  }
  // 맨 아래 단계는 children 을 두지 않는다
  const prune = (ns: CascadeNode[]) => ns.forEach((n) => { if (n.children?.length) prune(n.children); else delete n.children; });
  prune(root);
  return root;
};

/** v1 표의 열 이름(문자열)은 열 객체로 바꿔 편집한다 (값은 열 번호로 저장되므로 옛 문서 영향 없음) */
const gridCols = (d: FormFieldDef): GridColumn[] =>
  (d.columns ?? []).map((c, i) => (typeof c === "string" ? { key: `c${i + 1}`, label: c } : c));

/** 줄 단위 글 입력: 입력 중에는 글 그대로 두고, 바뀔 때마다 목록으로 바꿔 올린다 */
const LinesInput: React.FC<{ label: string; value: string[]; disabled: boolean; rows?: number; onChange: (v: string[]) => void }> = ({ label, value, disabled, rows = 4, onChange }) => {
  const [text, setText] = useState(value.join("\n"));
  useEffect(() => { if (lines(text).join("\n") !== value.join("\n")) setText(value.join("\n")); }, [value]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <div className="field">
      <label>{label}</label>
      <textarea rows={rows} value={text} disabled={disabled} onChange={(e) => { setText(e.target.value); onChange(lines(e.target.value)); }} />
    </div>
  );
};

/**
 * 오른쪽 속성 패널. 아무것도 고르지 않으면 양식 속성(용지·머리글·보존연한·안내문),
 * 항목을 고르면 속성 탭과 단계별 권한 탭.
 * onChange 의 tag 가 같으면 1초 안의 연속 입력을 되돌리기 한 단계로 묶는다.
 */
export const PropertyPanel: React.FC<{
  schema: Schema; selected: string | null; disabled: boolean;
  onChange: (next: Schema, tag?: string) => void;
  onRename: (from: string, to: string) => string | null;
}> = ({ schema, selected, disabled, onChange, onRename }) => {
  const [tab, setTab] = useState<"props" | "perm">("props");
  const f = schema.fields.find((x) => x.key === selected);
  const [keyText, setKeyText] = useState(f?.key ?? "");
  const [keyError, setKeyError] = useState("");
  const [treeError, setTreeError] = useState("");
  const [treeText, setTreeText] = useState("");
  useEffect(() => { setKeyText(f?.key ?? ""); setKeyError(""); setTreeError(""); setTreeText(treeToText(f?.tree).join("\n")); }, [f?.key]); // eslint-disable-line react-hooks/exhaustive-deps

  if (!f) {
    const layout = schema.layout ?? {};
    const header = layout.header ?? {};
    const setLayout = (patch: Partial<NonNullable<Schema["layout"]>>, tag?: string) => onChange({ ...schema, layout: { ...layout, ...patch } }, tag);
    return (
      <div className="dz-props" aria-label="양식 속성">
        <div className="dz-pane-title">양식 속성</div>
        <div className="field">
          <label htmlFor="dz-paper">용지</label>
          <select id="dz-paper" value={layout.paper ?? "A4"} disabled={disabled} onChange={(e) => setLayout({ paper: e.target.value as "A4" | "A4_LANDSCAPE" })}>
            <option value="A4">A4 세로</option><option value="A4_LANDSCAPE">A4 가로</option>
          </select>
        </div>
        <div className="field">
          <label htmlFor="dz-title">양식 제목 (비우면 양식 이름)</label>
          <input id="dz-title" maxLength={100} value={header.title ?? ""} disabled={disabled}
            onChange={(e) => setLayout({ header: { ...header, title: e.target.value || undefined } }, "header.title")} />
        </div>
        <label className="dz-check"><input type="checkbox" checked={header.showApprovalBox !== false} disabled={disabled}
          onChange={(e) => setLayout({ header: { ...header, showApprovalBox: e.target.checked } })} /> 결재란 표시</label>
        <label className="dz-check"><input type="checkbox" checked={header.showDocNo !== false} disabled={disabled}
          onChange={(e) => setLayout({ header: { ...header, showDocNo: e.target.checked } })} /> 문서번호 표시</label>
        <div className="field">
          <label htmlFor="dz-ret">보존연한 (년, 1~99)</label>
          <input id="dz-ret" type="number" min={1} max={99} value={schema.retentionYears ?? ""} disabled={disabled}
            onChange={(e) => onChange({ ...schema, retentionYears: e.target.value === "" ? undefined : Number(e.target.value) }, "retentionYears")} />
        </div>
        <LinesInput label="양식 아래 안내문 (한 줄에 하나, 최대 10개)" value={schema.notes ?? []} disabled={disabled}
          onChange={(notes) => onChange({ ...schema, notes }, "notes")} />
        <p className="dz-hint">캔버스에서 항목을 고르면 항목 속성과 단계별 권한을 고칠 수 있습니다.</p>
      </div>
    );
  }

  const set = (patch: Partial<FormFieldDef>, prop: string) => onChange(updateField(schema, f.key, patch), `${f.key}.${prop}`);
  const num = (v: string) => (v === "" ? undefined : Number(v));
  const commitKey = () => {
    const to = keyText.trim();
    if (to === f.key) { setKeyError(""); return; }
    if (!KEY_RE.test(to)) { setKeyError("영문으로 시작하고 영문·숫자·_ 50자 이내로 입력하세요."); return; }
    const err = onRename(f.key, to);
    setKeyError(err ?? "");
  };
  const cols = gridCols(f);
  const setCols = (next: GridColumn[]) => set({ columns: next }, "columns");
  const otherSelects = schema.fields.filter((x) => x.type === "select" && x.key !== f.key);

  return (
    <div className="dz-props" aria-label="항목 속성">
      <div className="dz-pane-title">{TYPE_LABEL[f.type]}</div>
      <div className="dz-tabs" role="tablist">
        <button type="button" role="tab" aria-selected={tab === "props"} className={tab === "props" ? "active" : ""} onClick={() => setTab("props")}>속성</button>
        <button type="button" role="tab" aria-selected={tab === "perm"} className={tab === "perm" ? "active" : ""} onClick={() => setTab("perm")}>단계별 권한</button>
      </div>

      {tab === "perm" ? (
        <PermissionMatrix fieldKey={f.key} permissions={schema.permissions} disabled={disabled}
          onChange={(permissions) => onChange({ ...schema, permissions })} />
      ) : (
        <>
          <div className="field">
            <label htmlFor="dz-label">{f.type === "label" ? "제목" : "항목 이름"}</label>
            <input id="dz-label" maxLength={100} value={f.label} disabled={disabled} onChange={(e) => set({ label: e.target.value }, "label")} />
          </div>
          <div className="field">
            <label htmlFor="dz-key">키 (영문, 저장 데이터 이름)</label>
            <input id="dz-key" value={keyText} disabled={disabled} aria-invalid={!!keyError}
              onChange={(e) => setKeyText(e.target.value)} onBlur={commitKey} onKeyDown={(e) => { if (e.key === "Enter") commitKey(); }} />
            {keyError && <div role="alert" className="designer-error">{keyError}</div>}
          </div>
          {f.type !== "label" && (
            <label className="dz-check"><input type="checkbox" checked={!!f.required} disabled={disabled} onChange={(e) => set({ required: e.target.checked || undefined }, "required")} /> 필수</label>
          )}
          {["text", "textarea", "number"].includes(f.type) && (
            <div className="field">
              <label htmlFor="dz-ph">입력 안내 (placeholder)</label>
              <input id="dz-ph" maxLength={200} value={f.placeholder ?? ""} disabled={disabled} onChange={(e) => set({ placeholder: e.target.value || undefined }, "placeholder")} />
            </div>
          )}
          <div className="field">
            <label htmlFor="dz-help">{f.type === "label" ? "안내 문구" : "도움말"}</label>
            <textarea id="dz-help" rows={2} maxLength={500} value={f.help ?? ""} disabled={disabled} onChange={(e) => set({ help: e.target.value || undefined }, "help")} />
          </div>

          {f.type === "select" && <LinesInput label="선택지 (한 줄에 하나)" value={f.options ?? []} disabled={disabled} onChange={(options) => set({ options }, "options")} />}

          {f.type === "number" && (
            <div className="dz-row">
              <label>최솟값 <input type="number" value={f.min ?? ""} disabled={disabled} onChange={(e) => set({ min: num(e.target.value) }, "min")} /></label>
              <label>최댓값 <input type="number" value={f.max ?? ""} disabled={disabled} onChange={(e) => set({ max: num(e.target.value) }, "max")} /></label>
            </div>
          )}

          {f.type === "dateRange" && (
            <>
              <label className="dz-check"><input type="checkbox" checked={!!f.countDays} disabled={disabled} onChange={(e) => set({ countDays: e.target.checked || undefined }, "countDays")} /> 사용일수 계산</label>
              <div className="field">
                <label htmlFor="dz-half">반차 판정 항목 (선택 목록)</label>
                <select id="dz-half" value={f.halfDayField ?? ""} disabled={disabled}
                  onChange={(e) => set(e.target.value ? { halfDayField: e.target.value } : { halfDayField: undefined, halfDayOptions: undefined }, "halfDayField")}>
                  <option value="">(없음)</option>
                  {otherSelects.map((x) => <option key={x.key} value={x.key}>{x.label}</option>)}
                </select>
              </div>
              {f.halfDayField && <LinesInput label="반차로 볼 선택값 (한 줄에 하나)" rows={2} value={f.halfDayOptions ?? []} disabled={disabled} onChange={(halfDayOptions) => set({ halfDayOptions }, "halfDayOptions")} />}
            </>
          )}

          {f.type === "grid" && (
            <>
              {Array.isArray(f.rows)
                ? <LinesInput label="행 이름 (한 줄에 하나, 1~30개)" value={f.rows} disabled={disabled} onChange={(rows) => set({ rows }, "rows")} />
                : (
                  <div className="field">
                    <label htmlFor="dz-rows">행 수 (0이면 최대 100행 자유 입력)</label>
                    <input id="dz-rows" type="number" min={0} max={100} value={f.rows ?? 0} disabled={disabled} onChange={(e) => set({ rows: Number(e.target.value) }, "rows")} />
                  </div>
                )}
              <div className="field">
                <label>열 (1~6개)</label>
                {cols.map((c, i) => (
                  <React.Fragment key={i}>
                    <div className="dz-row">
                      <input aria-label={`${i + 1}열 이름`} value={c.label} disabled={disabled} onChange={(e) => setCols(cols.map((x, j) => (j === i ? { ...x, label: e.target.value } : x)))} />
                      <select aria-label={`${i + 1}열 형식`} value={c.type ?? "text"} disabled={disabled}
                        onChange={(e) => {
                          const type = e.target.value as GridColumn["type"];
                          // 선택 열이 아니게 되면 선택지를 지운다 (서버는 select 열에만 options 를 받는다)
                          setCols(cols.map((x, j) => (j === i ? (type === "select" ? { ...x, type, options: x.options ?? [] } : { key: x.key, label: x.label, type }) : x)));
                        }}>
                        <option value="text">글</option><option value="number">숫자</option><option value="date">날짜</option><option value="select">선택</option>
                      </select>
                      <button type="button" className="btn btn-sm" aria-label={`${i + 1}열 삭제`} disabled={disabled || cols.length <= 1} onClick={() => setCols(cols.filter((_, j) => j !== i))}>✕</button>
                    </div>
                    {/* S04 보완 D: 표의 선택 열 선택지 (가져온 양식의 select 열도 여기서 고친다). 1~100개는 서버가 검증 */}
                    {c.type === "select" && (
                      <LinesInput label={`${c.label || `${i + 1}열`} 선택지 (한 줄에 하나)`} rows={3} value={c.options ?? []} disabled={disabled}
                        onChange={(options) => setCols(cols.map((x, j) => (j === i ? { ...x, options } : x)))} />
                    )}
                  </React.Fragment>
                ))}
                <button type="button" className="btn btn-sm" disabled={disabled || cols.length >= 6}
                  onClick={() => { const used = new Set(cols.map((c) => c.key)); let n = cols.length + 1; while (used.has(`c${n}`)) n++; setCols([...cols, { key: `c${n}`, label: `${n}열` }]); }}>+ 열 추가</button>
              </div>
            </>
          )}

          {f.type === "cascade" && (
            <>
              <LinesInput label="단계 이름 (한 줄에 하나, 2~4개)" value={f.levels ?? []} disabled={disabled} onChange={(levels) => set({ levels }, "levels")} />
              <div className="field">
                <label htmlFor="dz-tree">목록 트리 (들여쓰기 2칸이 한 단계)</label>
                <textarea id="dz-tree" rows={6} value={treeText} disabled={disabled}
                  onChange={(e) => {
                    setTreeText(e.target.value);
                    try { set({ tree: textToTree(e.target.value) }, "tree"); setTreeError(""); } catch (err) { setTreeError(err instanceof Error ? err.message : String(err)); }
                  }} />
                {treeError && <div role="alert" className="designer-error">{treeError}</div>}
              </div>
            </>
          )}

          {f.type === "file" && (
            <div className="field">
              <label htmlFor="dz-files">첨부 개수 (1~10, 허용 형식·크기는 서버 고정)</label>
              <input id="dz-files" type="number" min={1} max={10} value={f.file?.maxFiles ?? 10} disabled={disabled}
                onChange={(e) => set({ file: { maxFiles: Number(e.target.value) } }, "file")} />
            </div>
          )}

          {f.type === "app_lookup" && (
            <>
              <div className="field">
                <label htmlFor="dz-src">조회 대상</label>
                <select id="dz-src" value={f.lookup?.source ?? "approval_document"} disabled={disabled}
                  onChange={(e) => set({ lookup: { ...f.lookup, source: e.target.value, filter: undefined } }, "lookup")}>
                  <option value="approval_document">결재 문서</option><option value="erp_user">사원</option><option value="erp_department">부서</option>
                </select>
              </div>
              {(f.lookup?.source ?? "approval_document") === "approval_document" && (
                <div className="field">
                  <label htmlFor="dz-status">문서 상태 조건</label>
                  <select id="dz-status" value={String(f.lookup?.filter?.status ?? "")} disabled={disabled}
                    onChange={(e) => set({ lookup: { source: "approval_document", ...f.lookup, filter: e.target.value ? { status: e.target.value } : undefined } }, "lookup")}>
                    <option value="">(전체)</option><option value="APPROVED">결재 완료</option><option value="IN_PROGRESS">진행 중</option><option value="REJECTED">반려</option>
                  </select>
                </div>
              )}
              <label className="dz-check"><input type="checkbox" checked={!!f.lookup?.multiple} disabled={disabled}
                onChange={(e) => set({ lookup: { source: "approval_document", ...f.lookup, multiple: e.target.checked } }, "lookup")} /> 여러 개 선택</label>
              <p className="dz-hint">조회 결과는 서버가 현재 법인·권한으로 거른 것만 보이고, 대외비 문서는 고를 수 없습니다.</p>
            </>
          )}
        </>
      )}
    </div>
  );
};
