import React from "react";
import type { FormVersion } from "../../context/GroupwareContext";

const STATUS_LABEL: Record<FormVersion["status"], string> = { DRAFT: "초안", PUBLISHED: "게시", RETIRED: "폐기" };
export type PreviewMode = "drafter" | "approver" | "print";

/**
 * 상단 도구 막대: 버전 선택, 되돌리기·다시하기, 임시 저장(DRAFT), 게시, 새 버전으로 복사, 폐기, 미리보기 3종.
 * 버튼 노출은 편의이고 상태 전이 규칙은 서버가 강제한다 (어긋나면 409·400 문구를 그대로 보여 준다).
 */
export const Toolbar: React.FC<{
  versions: FormVersion[]; versionId: number | null; onVersion: (id: number) => void;
  canEdit: boolean; dirty: boolean; busy: boolean; canUndo: boolean; canRedo: boolean;
  onUndo: () => void; onRedo: () => void; onSave: () => void; onPublish: () => void; onCopy: () => void; onRetire: () => void;
  onPreview: (m: PreviewMode) => void;
}> = (p) => {
  const v = p.versions.find((x) => x.versionId === p.versionId);
  const isDraft = v?.status === "DRAFT";
  return (
    <div className="dz-toolbar" role="toolbar" aria-label="양식 디자이너 도구">
      {/* 새 양식(S03.1)은 아직 버전이 없다: 버전 고르기를 숨긴다 */}
      {p.versions.length > 0 && (
        <select aria-label="양식 버전" value={p.versionId ?? ""} disabled={p.busy} onChange={(e) => p.onVersion(Number(e.target.value))}>
          {p.versions.map((x) => (
            <option key={x.versionId} value={x.versionId}>v{x.versionNo} {STATUS_LABEL[x.status]}{x.isCurrent ? " · 사용 중" : ""}</option>
          ))}
        </select>
      )}
      {/* S04: 자동으로 만들어진 버전은 출처를 보여 준다 (게시 전 검토용) */}
      {v?.origin === "HTML_IMPORT" && <span className="badge badge-blue" title={v.sourceFileName ?? undefined}>구 양식 가져옴{v.sourceFileName ? ` · ${v.sourceFileName}` : ""}</span>}
      {v?.origin === "V1_UPGRADE" && <span className="badge badge-blue">v1→v2 자동 변환</span>}
      {v && !isDraft && <span className="badge badge-slate">읽기 전용</span>}
      {p.dirty && <span className="badge badge-amber">저장 안 됨</span>}
      <span className="dz-toolbar-gap" />
      <button type="button" className="btn btn-sm" title="되돌리기 (Ctrl+Z)" disabled={!p.canUndo || p.busy} onClick={p.onUndo}>↶ 되돌리기</button>
      <button type="button" className="btn btn-sm" title="다시하기 (Ctrl+Y)" disabled={!p.canRedo || p.busy} onClick={p.onRedo}>↷ 다시하기</button>
      <span className="dz-toolbar-gap" />
      <button type="button" className="btn btn-sm" onClick={() => p.onPreview("drafter")}>기안자 보기</button>
      <button type="button" className="btn btn-sm" onClick={() => p.onPreview("approver")}>결재자 보기</button>
      <button type="button" className="btn btn-sm" onClick={() => p.onPreview("print")}>인쇄 보기</button>
      <span className="dz-toolbar-gap" />
      {p.canEdit && isDraft && (
        <>
          <button type="button" className="btn btn-sm" disabled={p.busy || !p.dirty} onClick={p.onSave}>임시 저장</button>
          <button type="button" className="btn btn-sm btn-primary" disabled={p.busy} onClick={p.onPublish}>게시</button>
        </>
      )}
      {p.canEdit && v && !isDraft && <button type="button" className="btn btn-sm btn-primary" disabled={p.busy} onClick={p.onCopy}>새 버전으로 복사</button>}
      {p.canEdit && v?.status === "PUBLISHED" && !v.isCurrent && (
        <button type="button" className="btn btn-sm btn-danger" disabled={p.busy} onClick={p.onRetire}>폐기</button>
      )}
    </div>
  );
};
