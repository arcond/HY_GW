import React, { useCallback, useEffect, useState } from "react";
import { FormVersion, useGroupware } from "../context/GroupwareContext";

const STATUS_LABEL: Record<FormVersion["status"], string> = { DRAFT: "초안", PUBLISHED: "게시", RETIRED: "폐기" };

/** 스키마 문자열을 보기 좋게 정렬한다. JSON 이 아니면 원문 그대로 보여 준다. */
function pretty(schemaJson: string): string {
  try { return JSON.stringify(JSON.parse(schemaJson), null, 2); } catch { return schemaJson; }
}

/**
 * 양식 버전 패널 (관리자, 읽기 전용 정의 보기).
 * 상태 전이(초안→게시→폐기)의 규칙은 서버가 강제한다. 버튼 노출 조건은 편의일 뿐이며,
 * 서버가 거부(403/409/400)하면 그 메시지를 그대로 화면에 보여 준다.
 * 초안 스키마 편집은 범위 밖(S03 디자이너).
 */
export function FormVersionPanel({ formId }: { formId: number }) {
  const { loadFormVersions, createFormVersion, publishFormVersion, retireFormVersion, formatUtcToLocal } = useGroupware();
  const [versions, setVersions] = useState<FormVersion[]>([]);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [openId, setOpenId] = useState<number | null>(null);

  const reload = useCallback(async () => {
    try { setVersions(await loadFormVersions(formId)); } catch (e) { setError(e instanceof Error ? e.message : String(e)); }
  }, [formId, loadFormVersions]);

  useEffect(() => { setOpenId(null); setError(""); void reload(); }, [reload]);

  // 작업 후에는 성공/실패와 관계없이 목록을 다시 읽어 서버 상태와 맞춘다.
  const run = async (action: () => Promise<void>) => {
    setBusy(true); setError("");
    try { await action(); } catch (e) { setError(e instanceof Error ? e.message : String(e)); }
    setBusy(false);
    await reload();
  };

  return (
    <div className="field">
      <label>양식 버전</label>
      <div style={{ marginBottom: 8 }}>
        <button type="button" className="btn btn-sm" disabled={busy} onClick={() => void run(() => createFormVersion(formId))}>새 초안 (현재 버전 복제)</button>
      </div>
      {error && <div role="alert" className="designer-error">{error}</div>}
      <table>
        <thead><tr><th>버전</th><th>상태</th><th>만든 사람</th><th>게시 시각</th><th>작업</th></tr></thead>
        <tbody>
          {versions.map((v) => (
            <React.Fragment key={v.versionId}>
              <tr>
                <td>v{v.versionNo}</td>
                <td>{STATUS_LABEL[v.status]} {v.isCurrent && <span className="badge badge-slate">사용 중</span>}</td>
                <td>{v.createdBy}</td>
                <td>{v.publishedAtUtc ? formatUtcToLocal(v.publishedAtUtc) : "-"}</td>
                <td>
                  <button type="button" className="btn btn-sm" onClick={() => setOpenId(openId === v.versionId ? null : v.versionId)}>
                    {openId === v.versionId ? "정의 닫기" : "정의 보기"}
                  </button>
                  {v.status === "DRAFT" && (
                    <button type="button" className="btn btn-sm" disabled={busy}
                      onClick={() => { if (confirm("게시하면 새 문서부터 이 버전을 씁니다. 기존 문서는 저장된 정의를 그대로 씁니다.")) void run(() => publishFormVersion(formId, v.versionId)); }}>게시</button>
                  )}
                  {v.status === "PUBLISHED" && !v.isCurrent && (
                    <button type="button" className="btn btn-sm btn-danger" disabled={busy}
                      onClick={() => { if (confirm(`v${v.versionNo} 버전을 폐기하시겠습니까?`)) void run(() => retireFormVersion(formId, v.versionId)); }}>폐기</button>
                  )}
                </td>
              </tr>
              {openId === v.versionId && (
                <tr><td colSpan={5}><pre style={{ margin: 0, maxHeight: 300, overflow: "auto" }}>{pretty(v.schemaJson)}</pre></td></tr>
              )}
            </React.Fragment>
          ))}
          {versions.length === 0 && <tr><td colSpan={5}>버전이 없습니다.</td></tr>}
        </tbody>
      </table>
    </div>
  );
}
