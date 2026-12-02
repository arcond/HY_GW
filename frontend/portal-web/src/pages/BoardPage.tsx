import React, { useState } from "react";
import { SecurityLevel, useGroupware } from "../context/GroupwareContext";

/** [게시판 모듈] — 법인 격리 게시판 목록 · 글쓰기 · 비밀댓글 · 공지 읽음확인 · ABAC 첨부 다운로드 */
export const BoardPage: React.FC = () => {
  const {
    activeCompany, internalNetwork, userName,
    boards, posts, loadBoardPosts, addPost, addComment, markPostRead, formatUtcToLocal,
  } = useGroupware();

  const visibleBoards = boards.filter((b) => b.companyCode === "ALL" || b.companyCode === activeCompany);
  const [selectedBoardId, setSelectedBoardId] = useState<number>(visibleBoards[0]?.boardId ?? 1);
  const currentBoard = visibleBoards.find((b) => b.boardId === selectedBoardId) ?? visibleBoards[0];

  const [selectedPostId, setSelectedPostId] = useState<number | null>(null);
  const [writing, setWriting] = useState(false);
  const [search, setSearch] = useState("");

  // 글쓰기 상태
  const [title, setTitle] = useState("");
  const [content, setContent] = useState("");
  const [secLevel, setSecLevel] = useState<SecurityLevel>("INTERNAL");
  const [fileName, setFileName] = useState("");

  // 댓글 상태
  const [commentText, setCommentText] = useState("");
  const [isSecret, setIsSecret] = useState(false);

  const boardPosts = posts.filter(
    (p) => p.boardId === currentBoard?.boardId &&
           (p.companyCode === "ALL" || p.companyCode === activeCompany) &&
           (!search.trim() || p.title.toLowerCase().includes(search.toLowerCase()))
  );
  const selectedPost = boardPosts.find((p) => p.postId === selectedPostId) ?? null;

  const handleWriteSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!currentBoard || !title.trim()) return;
    addPost({
      boardId: currentBoard.boardId,
      companyCode: currentBoard.companyCode === "ALL" ? "ALL" : activeCompany,
      authorName: userName,
      title,
      content,
      securityLevel: secLevel,
      isPinned: false,
      attachmentName: fileName || undefined,
    });
    setTitle(""); setContent(""); setFileName(""); setWriting(false);
  };

  const handleDownload = (attachment: string, level: SecurityLevel) => {
    if (!internalNetwork && level !== "PUBLIC") {
      alert("[ABAC 차단] 사외망 환경에서는 사내한/대외비 첨부파일 다운로드가 제한됩니다.");
      return;
    }
    alert(`첨부파일 다운로드 허용: ${attachment} (보안등급: ${level})`);
  };

  return (
    <div className="split-layout">
      <div className="card" style={{ height: "fit-content" }}>
        <div className="card-header">
          <span className="card-title">게시판 ({activeCompany})</span>
        </div>
        {visibleBoards.map((b) => (
          <div
            key={b.boardId}
            className={`list-item ${currentBoard?.boardId === b.boardId ? "active" : ""}`}
            onClick={() => { setSelectedBoardId(b.boardId); setSelectedPostId(null); setWriting(false); void loadBoardPosts(b.boardId); }}
          >
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <strong style={{ fontSize: 13 }}>{b.boardName}</strong>
              <span className="badge badge-slate">{b.companyCode}</span>
            </div>
            <div style={{ fontSize: 11.5, color: "#64748b", marginTop: 2 }}>{b.description}</div>
          </div>
        ))}
      </div>

      <div className="card">
        <div className="card-header">
          <div>
            <span className="card-title">{currentBoard?.boardName}</span>
            <div style={{ fontSize: 12, color: "#64748b" }}>{currentBoard?.description}</div>
          </div>
          <div style={{ display: "flex", gap: 8 }}>
            <input
              placeholder="제목 검색..."
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              style={{ padding: "6px 10px", border: "1px solid #cbd5e1", borderRadius: 7, fontSize: 13 }}
            />
            <button className="btn btn-primary" onClick={() => { setWriting(!writing); setSelectedPostId(null); }}>
              {writing ? "목록으로" : "+ 글쓰기"}
            </button>
          </div>
        </div>

        {writing ? (
          <form onSubmit={handleWriteSubmit}>
            <div className="form-grid">
              <div className="field">
                <label>제목</label>
                <input required value={title} onChange={(e) => setTitle(e.target.value)} placeholder="게시글 제목" />
              </div>
              <div className="field">
                <label>보안 등급</label>
                <select value={secLevel} onChange={(e) => setSecLevel(e.target.value as SecurityLevel)}>
                  <option value="PUBLIC">PUBLIC (Edge 캐시 허용)</option>
                  <option value="INTERNAL">INTERNAL (사내한)</option>
                  <option value="CONFIDENTIAL">CONFIDENTIAL (대외비)</option>
                </select>
              </div>
            </div>
            <div className="field">
              <label>본문</label>
              <textarea required value={content} onChange={(e) => setContent(e.target.value)} placeholder="내용을 입력하세요" />
            </div>
            {currentBoard?.allowAttachment && (
              <div className="field">
                <label>첨부파일 (확장자 화이트리스트 검증)</label>
                <input type="file" onChange={(e) => setFileName(e.target.files?.[0]?.name ?? "")} />
              </div>
            )}
            <button type="submit" className="btn btn-primary">등록</button>
          </form>
        ) : selectedPost ? (
          <div>
            <button className="btn btn-sm" onClick={() => setSelectedPostId(null)} style={{ marginBottom: 12 }}>← 목록으로</button>
            <h3>{selectedPost.isPinned ? "📌 " : ""}{selectedPost.title}</h3>
            <div style={{ fontSize: 12, color: "#64748b", margin: "6px 0 14px" }}>
              작성자: {selectedPost.authorName} · {formatUtcToLocal(selectedPost.createdAtUtc)} · 보안등급: <strong>{selectedPost.securityLevel}</strong>
              {currentBoard?.trackReadReceipt && ` · 읽음 확인: ${selectedPost.readByUsers.length}명`}
            </div>
            <div style={{ background: "#f8fafc", padding: 16, borderRadius: 8, whiteSpace: "pre-wrap", marginBottom: 14 }}>
              {selectedPost.content}
            </div>
            {selectedPost.attachmentName && (
              <div style={{ marginBottom: 16 }}>
                <button className="btn btn-sm" onClick={() => handleDownload(selectedPost.attachmentName!, selectedPost.securityLevel)}>
                  📎 {selectedPost.attachmentName} 다운로드
                </button>
              </div>
            )}
            <div style={{ borderTop: "1px solid #e2e8f0", paddingTop: 14 }}>
              <strong style={{ fontSize: 13 }}>댓글 ({selectedPost.comments.length})</strong>
              <div style={{ margin: "10px 0", display: "flex", flexDirection: "column", gap: 8 }}>
                {selectedPost.comments.map((c) => (
                  <div key={c.commentId} style={{ padding: "8px 12px", background: "#f8fafc", borderRadius: 6, fontSize: 13 }}>
                    <strong>{c.authorName}</strong> {c.isSecret && <span className="badge badge-amber">비밀댓글</span>}
                    <div style={{ marginTop: 3 }}>{c.content}</div>
                  </div>
                ))}
              </div>
              <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
                <input
                  style={{ flex: 1, padding: "8px 10px", border: "1px solid #cbd5e1", borderRadius: 7 }}
                  placeholder="댓글을 입력하세요..."
                  value={commentText}
                  onChange={(e) => setCommentText(e.target.value)}
                />
                {currentBoard?.allowSecretComment && (
                  <label style={{ fontSize: 12.5, display: "flex", alignItems: "center", gap: 4 }}>
                    <input type="checkbox" checked={isSecret} onChange={(e) => setIsSecret(e.target.checked)} /> 비밀댓글
                  </label>
                )}
                <button className="btn btn-primary btn-sm" onClick={() => { if (commentText.trim()) { addComment(selectedPost.postId, commentText, isSecret); setCommentText(""); } }}>등록</button>
              </div>
            </div>
          </div>
        ) : (
          <table className="table">
            <thead>
              <tr><th>제목</th><th>작성자</th><th>보안</th><th>작성시각</th></tr>
            </thead>
            <tbody>
              {boardPosts.map((p) => (
                <tr key={p.postId} style={{ cursor: "pointer" }} onClick={() => { setSelectedPostId(p.postId); markPostRead(p.postId); }}>
                  <td>{p.isPinned ? "📌 " : ""}<strong>{p.title}</strong> {p.attachmentName ? "📎" : ""}</td>
                  <td>{p.authorName}</td>
                  <td><span className="badge badge-slate">{p.securityLevel}</span></td>
                  <td style={{ color: "#64748b", whiteSpace: "nowrap" }}>{formatUtcToLocal(p.createdAtUtc)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </div>
  );
};
