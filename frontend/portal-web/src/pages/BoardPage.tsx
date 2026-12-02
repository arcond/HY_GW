import React, { useState } from "react";
import { useAuth } from "../context/AuthContext";
import { bffFetch } from "../api/bffClient";

/** [게시판 화면 — 법인 격리 게시판 + 비밀댓글/읽음확인 + 관리자 동적 게시판 추가] */
export const BoardPage: React.FC = () => {
  const { session, activeCompany } = useAuth();
  const isAdmin = session.roles.includes("SYSTEM_ADMIN");
  const [boardCode, setBoardCode] = useState("");
  const [boardName, setBoardName] = useState("");
  const [trackReadReceipt, setTrackReadReceipt] = useState(false);

  const handleAddBoard = async () => {
    await bffFetch("/v1/admin/boards", activeCompany, {
      method: "POST",
      body: JSON.stringify({
        companyCode: activeCompany,
        boardCode,
        boardName,
        allowSecretComment: true,
        allowAttachment: true,
        trackReadReceipt,
      }),
    });
    alert("신규 게시판이 추가되었습니다.");
  };

  return (
    <section>
      <h2>게시판 ({activeCompany} 법인)</h2>
      {isAdmin && (
        <div style={{ border: "1px solid #cbd5e1", padding: "12px", borderRadius: "8px", marginTop: "12px" }}>
          <h3>[관리자 전용] 신규 게시판 추가</h3>
          <input placeholder="게시판 코드 (예: VN_NOTICE)" value={boardCode} onChange={(e) => setBoardCode(e.target.value)} />{" "}
          <input placeholder="게시판 이름 (예: 베트남 공지)" value={boardName} onChange={(e) => setBoardName(e.target.value)} />{" "}
          <label>
            <input type="checkbox" checked={trackReadReceipt} onChange={(e) => setTrackReadReceipt(e.target.checked)} />
            공지 읽음 확인
          </label>{" "}
          <button onClick={handleAddBoard}>게시판 추가</button>
        </div>
      )}
    </section>
  );
};
