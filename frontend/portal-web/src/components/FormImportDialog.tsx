import React, { useEffect, useState } from "react";
import { FormCategory, FormImportReport, useGroupware } from "../context/GroupwareContext";

/** 서버와 같은 한도 (AttachmentValidator.MAX_FORM_HTML_BYTES, FormMigrationController 20개). 최종 판정은 서버 */
const MAX_BYTES = 1024 * 1024;
const MAX_FILES = 20;

/**
 * S04 구 양식 HTML 가져오기 창.
 * - 관리자가 구 그룹웨어에서 직접 내려받은 .html/.htm 파일을 올린다 (운영 시스템에 접속하지 않는다).
 * - 서버가 HTML 을 읽어 입력 항목 정의(JSON)로만 바꾼다. 원본 HTML·스크립트는 저장하지 않는다.
 * - 파일마다 사용 중지 양식 + 초안 버전이 생긴다. 디자이너에서 고친 뒤 게시하고 사용으로 바꾼다.
 */
export const FormImportDialog: React.FC<{ onClose: (changed: boolean) => void; onOpenForm: (formId: number) => void }> = ({ onClose, onOpenForm }) => {
  const { importLegacyForms, loadFormCategories, activeCompany, activeRole } = useGroupware();
  const [files, setFiles] = useState<File[]>([]);
  const [company, setCompany] = useState<string>(activeCompany);
  const [categoryCode, setCategoryCode] = useState("");
  const [categories, setCategories] = useState<FormCategory[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [report, setReport] = useState<FormImportReport[] | null>(null);
  useEffect(() => { loadFormCategories().then(setCategories).catch(() => setCategories([])); }, [loadFormCategories]);

  // ESC 로 닫기 (가져오는 중에는 막는다)
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape" && !busy) onClose(report != null); };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [busy, report, onClose]);

  /** 올리기 전 편의 점검 (확장자·크기·개수). 서버가 다시 검증한다 */
  const precheck = (list: File[]): string => {
    if (list.length === 0) return "가져올 HTML 파일을 고르세요.";
    if (list.length > MAX_FILES) return `한 번에 ${MAX_FILES}개까지 가져올 수 있습니다.`;
    const bad = list.find((f) => !/\.html?$/i.test(f.name));
    if (bad) return `${bad.name}: .html 또는 .htm 파일만 가져올 수 있습니다.`;
    const big = list.find((f) => f.size > MAX_BYTES);
    if (big) return `${big.name}: 양식 HTML 파일은 1MB 이하만 올릴 수 있습니다.`;
    return "";
  };

  const submit = async () => {
    const msg = precheck(files);
    if (msg) { setError(msg); return; }
    setBusy(true); setError("");
    try {
      setReport(await importLegacyForms(files, company, categoryCode));
    } catch (e) {
      // 한 파일이라도 보안 검증에 걸리면 서버가 전체를 거부한다 (아무 양식도 만들지 않음)
      setError(`가져오지 못했습니다: ${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const created = report?.filter((r) => r.formId != null) ?? [];
  return (
    <div className="modal-overlay" onClick={(e) => { if (e.target === e.currentTarget && !busy) onClose(report != null); }}>
      <div className="modal" role="dialog" aria-modal="true" aria-labelledby="fid-title" style={{ width: "min(760px, 94vw)" }}>
        <div className="card-header">
          <span id="fid-title" className="card-title">구 양식 HTML 가져오기</span>
          <button type="button" className="btn btn-sm" disabled={busy} onClick={() => onClose(report != null)}>닫기</button>
        </div>
        {report == null ? (
          <>
            <p style={{ fontSize: 13, color: "#475569", marginTop: 0 }}>
              구 그룹웨어에서 내려받은 양식 HTML(.html/.htm, 파일당 1MB, 한 번에 20개)을 올리면 입력 항목으로 바꿔
              <b> 사용 중지 상태의 초안</b>으로 만듭니다. 디자이너에서 확인·수정하고 게시한 뒤 사용으로 바꾸세요.
              원본 HTML 과 스크립트는 저장하지 않습니다. UTF-8 과 EUC-KR 파일을 읽을 수 있습니다.
            </p>
            {error && <div role="alert" className="designer-error">{error}</div>}
            <div className="form-grid">
              <div className="field">
                <label htmlFor="fid-company">적용 법인</label>
                <select id="fid-company" value={company} onChange={(e) => setCompany(e.target.value)}>
                  <option value={activeCompany}>{activeCompany} (현재 법인)</option>
                  {activeRole === "SYSTEM_ADMIN" && <option value="ALL">전사 공통 (ALL)</option>}
                </select>
              </div>
              <div className="field">
                <label htmlFor="fid-cat">카테고리</label>
                <select id="fid-cat" value={categoryCode} onChange={(e) => setCategoryCode(e.target.value)}>
                  <option value="">(일반)</option>
                  {categories.map((c) => <option key={c.categoryCode} value={c.categoryCode}>{c.categoryName}</option>)}
                </select>
              </div>
            </div>
            <div className="field">
              <label htmlFor="fid-files">HTML 파일</label>
              <input id="fid-files" type="file" accept=".html,.htm,text/html" multiple disabled={busy}
                onChange={(e) => { const list = Array.from(e.target.files ?? []); setFiles(list); setError(list.length ? precheck(list) : ""); }} />
              {files.length > 0 && <small style={{ color: "#64748b" }}>{files.length}개 선택 ({Math.ceil(files.reduce((n, f) => n + f.size, 0) / 1024)}KB)</small>}
            </div>
            <div style={{ display: "flex", justifyContent: "flex-end", gap: 6 }}>
              <button type="button" className="btn btn-primary" disabled={busy || files.length === 0} onClick={() => void submit()}>
                {busy ? "가져오는 중…" : "가져오기"}
              </button>
            </div>
          </>
        ) : (
          <>
            <p style={{ fontSize: 13, marginTop: 0 }}>
              {created.length}개 양식을 초안으로 만들었습니다{report.length > created.length ? `, ${report.length - created.length}개는 만들지 못했습니다` : ""}.
              경고는 자동 변환이 확실하지 않은 부분입니다. 디자이너에서 꼭 확인하세요.
            </p>
            <table className="table">
              <thead><tr><th>파일</th><th>결과</th><th /></tr></thead>
              <tbody>
                {report.map((r, i) => (
                  <tr key={i}>
                    <td style={{ wordBreak: "break-all" }}>{r.fileName}</td>
                    <td>
                      {r.error ? <span style={{ color: "#b91c1c" }}>{r.error}</span> : (
                        <>
                          <b>{r.formName}</b> <small>({r.formCode}, 항목 {r.fieldCount}개)</small>
                          {r.warnings.length > 0 && (
                            <details style={{ fontSize: 12.5 }}>
                              <summary>경고 {r.warnings.length}건</summary>
                              <ul style={{ margin: "4px 0", paddingLeft: 18 }}>{r.warnings.map((w, j) => <li key={j}>{w}</li>)}</ul>
                            </details>
                          )}
                        </>
                      )}
                    </td>
                    <td>{r.formId != null && <button type="button" className="btn btn-sm" onClick={() => onOpenForm(r.formId!)}>디자이너</button>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </>
        )}
      </div>
    </div>
  );
};
