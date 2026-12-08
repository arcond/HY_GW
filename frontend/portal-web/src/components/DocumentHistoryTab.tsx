import React, { useEffect, useState } from "react";
import { ApprovalHistoryEntry, useGroupware } from "../context/GroupwareContext";

/** 이력 동작 → 화면 이름 (모르는 값은 원문 그대로) */
const ACTION_LABEL: Record<string, string> = {
  SUBMIT: "상신", APPROVE: "승인", REJECT: "반려", DELEGATE: "대결", ARBITRARY: "전결", AGREE: "합의", DISAGREE: "반대",
  POST_APPROVE: "후결 확인", WITHDRAW: "회수", REDRAFT: "재기안",
};

/**
 * [결재 이력 탭] 문서의 처리 이력을 시간순으로 보여 준다.
 * 볼 수 있는지는 서버가 판정한다 (참여자가 아니거나 대외비 조건 밖이면 403 → 안내 문구).
 */
export const DocumentHistoryTab: React.FC<{ docId: number }> = ({ docId }) => {
  const { loadApprovalHistory, formatUtcToLocal } = useGroupware();
  const [rows, setRows] = useState<ApprovalHistoryEntry[] | null>(null);
  const [error, setError] = useState("");

  useEffect(() => {
    setRows(null); setError("");
    loadApprovalHistory(docId).then(setRows).catch(() => setError("이력을 볼 권한이 없거나 불러오지 못했습니다."));
  }, [docId, loadApprovalHistory]);

  if (error) return <p className="appr-side-empty">{error}</p>;
  if (!rows) return <p className="appr-side-empty">불러오는 중입니다.</p>;
  if (rows.length === 0) return <p className="appr-side-empty">이력이 없습니다.</p>;
  return (
    <ol className="appr-side-line">
      {rows.map((h) => (
        <li key={h.historyId}>
          <strong>{ACTION_LABEL[h.actionType] ?? h.actionType} · {h.actorName}</strong>
          <small>{h.occurredAtUtc ? formatUtcToLocal(h.occurredAtUtc) : ""}{h.stepOrder ? ` | ${h.stepOrder}단계` : ""}</small>
          {h.comments && <q>{h.comments}</q>}
        </li>
      ))}
    </ol>
  );
};
