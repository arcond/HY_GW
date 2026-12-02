import React, { useState } from "react";
import { useGroupware } from "../context/GroupwareContext";

/** [이메일 모듈] — 상용 Microsoft 365(Graph API + SAML 2.0) / 로컬 Mailpit 어댑터 UI */
export const MailPage: React.FC = () => {
  const { activeCompany, mails, sendMail, formatUtcToLocal } = useGroupware();
  const [folder, setFolder] = useState<"INBOX" | "SENT">("INBOX");
  const [selectedId, setSelectedId] = useState<string | null>(mails[0]?.mailId ?? null);
  const [composing, setComposing] = useState(false);

  const [to, setTo] = useState("");
  const [subject, setSubject] = useState("");
  const [body, setBody] = useState("");

  const folderMails = mails.filter((m) => m.folder === folder);
  const selectedMail = folderMails.find((m) => m.mailId === selectedId) ?? folderMails[0] ?? null;

  const handleSend = (e: React.FormEvent) => {
    e.preventDefault();
    if (!to.trim() || !subject.trim()) return;
    sendMail(to, subject, body);
    setTo(""); setSubject(""); setBody(""); setComposing(false); setFolder("SENT");
  };

  return (
    <div className="split-layout">
      <div className="card" style={{ height: "fit-content" }}>
        <button className="btn btn-primary" style={{ width: "100%", marginBottom: 14 }} onClick={() => setComposing(true)}>
          + 새 메일 쓰기
        </button>
        <div className={`list-item ${folder === "INBOX" ? "active" : ""}`} onClick={() => { setFolder("INBOX"); setComposing(false); }}>
          <strong>받은편지함</strong> ({mails.filter((m) => m.folder === "INBOX").length})
        </div>
        <div className={`list-item ${folder === "SENT" ? "active" : ""}`} onClick={() => { setFolder("SENT"); setComposing(false); }}>
          <strong>보낸편지함</strong> ({mails.filter((m) => m.folder === "SENT").length})
        </div>
        <div style={{ marginTop: 16, paddingTop: 12, borderTop: "1px solid #e2e8f0", fontSize: 11.5, color: "#64748b" }}>
          어댑터 표준: <strong>Microsoft 365 Graph</strong><br />
          로컬 테스트: <a href="http://localhost:8025" target="_blank" rel="noreferrer">Mailpit (:8025)</a>
        </div>
      </div>

      <div className="card">
        {composing ? (
          <form onSubmit={handleSend}>
            <div className="card-header"><span className="card-title">새 메일 작성 ({activeCompany} 법인)</span></div>
            <div className="field"><label>받는 사람</label><input required type="email" value={to} onChange={(e) => setTo(e.target.value)} placeholder="colleague@company.local" /></div>
            <div className="field"><label>제목</label><input required value={subject} onChange={(e) => setSubject(e.target.value)} placeholder="메일 제목" /></div>
            <div className="field"><label>본문</label><textarea required value={body} onChange={(e) => setBody(e.target.value)} placeholder="메일 내용을 입력하세요" /></div>
            <div style={{ display: "flex", gap: 8 }}>
              <button type="submit" className="btn btn-primary">발송</button>
              <button type="button" className="btn" onClick={() => setComposing(false)}>취소</button>
            </div>
          </form>
        ) : (
          <div className="grid-2">
            <div>
              <div className="card-header"><span className="card-title">{folder === "INBOX" ? "받은편지함" : "보낸편지함"}</span></div>
              {folderMails.map((m) => (
                <div key={m.mailId} className={`list-item ${selectedMail?.mailId === m.mailId ? "active" : ""}`} onClick={() => setSelectedId(m.mailId)}>
                  <div style={{ fontSize: 11.5, color: "#64748b" }}>{folder === "INBOX" ? m.from : m.to} · {formatUtcToLocal(m.receivedAtUtc)}</div>
                  <div style={{ fontWeight: m.isRead ? 500 : 700, marginTop: 2 }}>{m.subject}</div>
                </div>
              ))}
            </div>
            <div style={{ borderLeft: "1px solid #e2e8f0", paddingLeft: 18 }}>
              {selectedMail ? (
                <div>
                  <h3 style={{ marginBottom: 8 }}>{selectedMail.subject}</h3>
                  <div style={{ fontSize: 12, color: "#64748b", marginBottom: 14 }}>
                    보낸사람: {selectedMail.from}<br />
                    받는사람: {selectedMail.to}<br />
                    시각({activeCompany}): {formatUtcToLocal(selectedMail.receivedAtUtc)}
                  </div>
                  <div style={{ background: "#f8fafc", padding: 14, borderRadius: 8, whiteSpace: "pre-wrap" }}>{selectedMail.body}</div>
                </div>
              ) : (
                <p style={{ color: "#64748b" }}>메일을 선택하세요.</p>
              )}
            </div>
          </div>
        )}
      </div>
    </div>
  );
};
