import React, { useCallback, useEffect, useState } from "react";
import { BoardPost, BoardPostQuery, SecurityLevel, useGroupware } from "../context/GroupwareContext";

const PAGE_SIZES = [20, 40, 60, 80];
const MAX_PAGE_LINKS = 10;

/** [게시판 모듈] — 법인 격리·공유 게시판 목록(검색·페이징) · 글쓰기/수정/삭제 · 비밀댓글 · 조회수/읽음 · ABAC 첨부 다운로드 */
export const BoardPage: React.FC = () => {
  const {
    activeCompany, boards, boardPage, loadBoardPosts, loadPostDetail, addPost, updatePost, deletePost,
    downloadAttachment, addComment, formatUtcToLocal,
  } = useGroupware();

  // 서버가 활성 법인 소유·전사 공통·공유받은 게시판만 내려준다
  const [selectedBoardId, setSelectedBoardId] = useState<number>(boards[0]?.boardId ?? 1);
  const currentBoard = boards.find((b) => b.boardId === selectedBoardId) ?? boards[0];
  const currentBoardId = currentBoard?.boardId;

  const [selectedPost, setSelectedPost] = useState<BoardPost | null>(null);
  const [writing, setWriting] = useState(false);
  const [editingPostId, setEditingPostId] = useState<number | null>(null);

  // 검색 입력값과 실제 적용된 조건을 분리한다 (검색 버튼을 눌러야 적용)
  const [field, setField] = useState<NonNullable<BoardPostQuery["field"]>>("TITLE_CONTENT");
  const [q, setQ] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [size, setSize] = useState(20);
  const [applied, setApplied] = useState<BoardPostQuery>({ field: "TITLE_CONTENT", q: "", from: "", to: "", size: 20 });
  const [listError, setListError] = useState("");

  // 글쓰기·수정 상태
  const [title, setTitle] = useState("");
  const [content, setContent] = useState("");
  const [secLevel, setSecLevel] = useState<SecurityLevel>("INTERNAL");
  const [file, setFile] = useState<File | null>(null);

  // 댓글 상태
  const [commentText, setCommentText] = useState("");
  const [isSecret, setIsSecret] = useState(false);

  const fetchList = useCallback(async (query: BoardPostQuery) => {
    if (currentBoardId === undefined) return;
    try {
      setListError("");
      await loadBoardPosts(currentBoardId, query);
    } catch (e) {
      setListError(e instanceof Error ? e.message : String(e));
    }
  }, [currentBoardId, loadBoardPosts]);

  // 게시판(또는 활성 법인) 전환 시 1페이지부터 다시 조회
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { void fetchList({ ...applied, page: 1 }); }, [fetchList]);

  const runSearch = (e: React.FormEvent) => {
    e.preventDefault();
    const next: BoardPostQuery = { field, q, from, to, size };
    setApplied(next);
    void fetchList({ ...next, page: 1 });
  };

  const goPage = (page: number) => void fetchList({ ...applied, page });

  const changeSize = (n: number) => {
    setSize(n);
    const next = { ...applied, size: n };
    setApplied(next);
    void fetchList({ ...next, page: 1 });
  };

  // 상세 조회는 서버에서 조회수·읽음을 함께 기록한다
  const openPost = async (postId: number) => {
    try {
      setSelectedPost(await loadPostDetail(postId));
      setWriting(false);
    } catch (e) {
      alert(`게시글을 열 수 없습니다: ${e instanceof Error ? e.message : String(e)}`);
      void fetchList({ ...applied, page: boardPage.page });
    }
  };

  const backToList = () => {
    setSelectedPost(null); setWriting(false); setEditingPostId(null);
    void fetchList({ ...applied, page: boardPage.page }); // 조회수·댓글수 반영
  };

  const startWrite = () => {
    if (writing && editingPostId === null) { setWriting(false); return; }
    setEditingPostId(null); setTitle(""); setContent(""); setSecLevel("INTERNAL"); setFile(null);
    setSelectedPost(null); setWriting(true);
  };

  const startEdit = (p: BoardPost) => {
    setEditingPostId(p.postId); setTitle(p.title); setContent(p.content); setSecLevel(p.securityLevel); setFile(null);
    setWriting(true);
  };

  const handleWriteSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!currentBoard || !title.trim()) return;
    try {
      if (editingPostId !== null) {
        await updatePost(editingPostId, { title, content, securityLevel: secLevel, isPinned: selectedPost?.isPinned ?? false });
        setSelectedPost(await loadPostDetail(editingPostId));
      } else {
        await addPost(currentBoard.boardId, { title, content, securityLevel: secLevel, isPinned: false }, file ?? undefined);
        void fetchList({ ...applied, page: 1 });
      }
      setEditingPostId(null); setWriting(false);
      setTitle(""); setContent(""); setFile(null);
    } catch (err) {
      alert(`저장이 거부되었습니다: ${err instanceof Error ? err.message : String(err)}`);
    }
  };

  const handleDelete = async (p: BoardPost) => {
    if (!confirm("이 게시글을 삭제하시겠습니까?")) return;
    try {
      await deletePost(p.postId);
      backToList();
    } catch (err) {
      alert(`삭제가 거부되었습니다: ${err instanceof Error ? err.message : String(err)}`);
    }
  };

  const handleComment = async (p: BoardPost) => {
    if (!commentText.trim()) return;
    try {
      await addComment(p.postId, commentText, isSecret);
      setCommentText("");
      setSelectedPost(await loadPostDetail(p.postId));
    } catch (err) {
      alert(`댓글이 거부되었습니다: ${err instanceof Error ? err.message : String(err)}`);
    }
  };

  const formatSize = (bytes: number) =>
    bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)}MB` : `${Math.max(1, Math.round(bytes / 1024))}KB`;

  const totalPages = Math.max(1, Math.ceil(boardPage.total / boardPage.size));
  const firstLink = Math.min(Math.max(1, boardPage.page - Math.floor(MAX_PAGE_LINKS / 2)), Math.max(1, totalPages - MAX_PAGE_LINKS + 1));
  const pageLinks = Array.from({ length: Math.min(MAX_PAGE_LINKS, totalPages) }, (_, i) => firstLink + i);

  return (
    <div className="split-layout">
      <div className="card" style={{ height: "fit-content" }}>
        <div className="card-header">
          <span className="card-title">게시판 ({activeCompany})</span>
        </div>
        {boards.map((b) => (
          <div
            key={b.boardId}
            className={`list-item ${currentBoard?.boardId === b.boardId ? "active" : ""}`}
            onClick={() => { setSelectedBoardId(b.boardId); setSelectedPost(null); setWriting(false); setEditingPostId(null); }}
          >
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <strong style={{ fontSize: 13 }}>{b.boardName}</strong>
              <span style={{ display: "flex", gap: 4 }}>
                {b.shared && <span className="badge badge-blue">공유</span>}
                <span className="badge badge-slate">{b.companyCode}</span>
              </span>
            </div>
            <div style={{ fontSize: 11.5, color: "#64748b", marginTop: 2 }}>{b.description}</div>
            {b.sharedCompanies.length > 0 && (
              <div style={{ fontSize: 11, color: "#64748b", marginTop: 2 }}>공유 법인: {b.sharedCompanies.join(", ")}</div>
            )}
          </div>
        ))}
      </div>

      <div className="card">
        <div className="card-header">
          <div>
            <span className="card-title">{currentBoard?.boardName}</span>
            <div style={{ fontSize: 12, color: "#64748b" }}>{currentBoard?.description}</div>
          </div>
          <button className="btn btn-primary" onClick={startWrite}>
            {writing && editingPostId === null ? "목록으로" : "+ 글쓰기"}
          </button>
        </div>

        {writing ? (
          <form onSubmit={(e) => void handleWriteSubmit(e)}>
            <div className="form-grid">
              <div className="field">
                <label htmlFor="post-title">제목</label>
                <input id="post-title" required maxLength={255} value={title} onChange={(e) => setTitle(e.target.value)} placeholder="게시글 제목" />
              </div>
              <div className="field">
                <label htmlFor="post-sec">보안 등급</label>
                <select id="post-sec" value={secLevel} onChange={(e) => setSecLevel(e.target.value as SecurityLevel)}>
                  <option value="PUBLIC">PUBLIC (Edge 캐시 허용)</option>
                  <option value="INTERNAL">INTERNAL (사내한)</option>
                  <option value="CONFIDENTIAL">CONFIDENTIAL (대외비)</option>
                </select>
              </div>
            </div>
            <div className="field">
              <label htmlFor="post-content">본문</label>
              <textarea id="post-content" required value={content} onChange={(e) => setContent(e.target.value)} placeholder="내용을 입력하세요" />
            </div>
            {currentBoard?.allowAttachment && editingPostId === null && (
              <div className="field">
                <label htmlFor="post-file">첨부파일 (pdf·docx·xlsx·pptx·이미지·txt·csv·zip, 20MB 이하 — 보안등급은 게시글 등급을 따름)</label>
                <input id="post-file" type="file" accept=".pdf,.docx,.xlsx,.pptx,.png,.jpg,.jpeg,.gif,.txt,.csv,.zip" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
              </div>
            )}
            <div style={{ display: "flex", gap: 8 }}>
              <button type="submit" className="btn btn-primary">{editingPostId !== null ? "수정 저장" : "등록"}</button>
              {editingPostId !== null && (
                <button type="button" className="btn" onClick={() => { setEditingPostId(null); setWriting(false); }}>취소</button>
              )}
            </div>
          </form>
        ) : selectedPost ? (
          <div>
            <button className="btn btn-sm" onClick={backToList} style={{ marginBottom: 12 }}>← 목록으로</button>
            <h3>{selectedPost.isPinned ? "📌 " : ""}{selectedPost.title}</h3>
            <div style={{ fontSize: 12, color: "#64748b", margin: "6px 0 14px" }}>
              작성자: {selectedPost.authorName} · {formatUtcToLocal(selectedPost.createdAtUtc)}
              {selectedPost.updatedAtUtc !== selectedPost.createdAtUtc && ` (수정 ${formatUtcToLocal(selectedPost.updatedAtUtc)})`}
              {" "}· 보안등급: <strong>{selectedPost.securityLevel}</strong>
              {" "}· 조회수: {selectedPost.viewCount}
              {` · 읽음: ${selectedPost.readCount ?? 0}명`}
            </div>
            {selectedPost.canEdit && (
              <div style={{ display: "flex", gap: 6, marginBottom: 12 }}>
                <button className="btn btn-sm" onClick={() => startEdit(selectedPost)}>수정</button>
                <button className="btn btn-sm" onClick={() => void handleDelete(selectedPost)}>삭제</button>
              </div>
            )}
            <div style={{ background: "#f8fafc", padding: 16, borderRadius: 8, whiteSpace: "pre-wrap", marginBottom: 14 }}>
              {selectedPost.content}
            </div>
            {selectedPost.attachments.length > 0 && (
              <div style={{ marginBottom: 16, display: "flex", flexWrap: "wrap", gap: 6 }}>
                {/* 다운로드 허용 여부는 서버가 판정한다 (사외망·대외비 조건은 403으로 돌아옴) */}
                {selectedPost.attachments.map((a) => (
                  <button key={a.fileId} className="btn btn-sm" onClick={() => void downloadAttachment(a.fileId, a.name)}>
                    📎 {a.name} ({formatSize(a.sizeBytes)})
                  </button>
                ))}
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
                  aria-label="댓글 입력"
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
                <button className="btn btn-primary btn-sm" onClick={() => void handleComment(selectedPost)}>등록</button>
              </div>
            </div>
          </div>
        ) : (
          <div>
            <form onSubmit={runSearch} style={{ display: "flex", flexWrap: "wrap", gap: 8, alignItems: "center", marginBottom: 12, fontSize: 13 }}>
              <select aria-label="검색 대상" value={field} onChange={(e) => setField(e.target.value as NonNullable<BoardPostQuery["field"]>)}>
                <option value="TITLE_CONTENT">제목+내용</option>
                <option value="TITLE">제목</option>
                <option value="AUTHOR">작성자</option>
              </select>
              <input
                aria-label="검색어"
                maxLength={100}
                placeholder="검색어"
                value={q}
                onChange={(e) => setQ(e.target.value)}
                style={{ padding: "6px 10px", border: "1px solid #cbd5e1", borderRadius: 7, fontSize: 13 }}
              />
              <label>기간 <input type="date" aria-label="시작일" value={from} max={to || undefined} onChange={(e) => setFrom(e.target.value)} /></label>
              <label>~ <input type="date" aria-label="종료일" value={to} min={from || undefined} onChange={(e) => setTo(e.target.value)} /></label>
              <button type="submit" className="btn btn-primary btn-sm">검색</button>
              <label style={{ marginLeft: "auto" }}>
                표시 개수{" "}
                <select value={size} onChange={(e) => changeSize(Number(e.target.value))}>
                  {PAGE_SIZES.map((n) => <option key={n} value={n}>{n}개씩</option>)}
                </select>
              </label>
            </form>
            {listError && <div className="security-banner" role="alert">{listError}</div>}
            <table className="table">
              <thead>
                <tr><th>번호</th><th>제목</th><th>작성자</th><th>작성일</th><th>조회수</th></tr>
              </thead>
              <tbody>
                {boardPage.items.length === 0 && (
                  <tr><td colSpan={5} style={{ textAlign: "center", color: "#64748b" }}>게시글이 없습니다.</td></tr>
                )}
                {boardPage.items.map((p) => (
                  <tr key={p.postId} style={{ cursor: "pointer" }} onClick={() => void openPost(p.postId)}>
                    <td>{p.isPinned ? <span className="badge badge-red">공지</span> : p.postId}</td>
                    <td>
                      <strong>{p.title}</strong>
                      {p.commentCount > 0 && <span style={{ color: "#2563eb" }}> [{p.commentCount}]</span>}
                      {p.attachmentCount > 0 && " 📎"}
                      {p.securityLevel !== "INTERNAL" && <> <span className="badge badge-slate">{p.securityLevel}</span></>}
                    </td>
                    <td>{p.authorUserId}</td>
                    <td style={{ color: "#64748b", whiteSpace: "nowrap" }}>{formatUtcToLocal(p.createdAtUtc)}</td>
                    <td>{p.viewCount}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            <nav aria-label="페이지 이동" style={{ display: "flex", justifyContent: "center", gap: 4, marginTop: 12, flexWrap: "wrap" }}>
              <button className="btn btn-sm" disabled={boardPage.page <= 1} onClick={() => goPage(boardPage.page - 1)}>이전</button>
              {pageLinks.map((n) => (
                <button
                  key={n}
                  className={`btn btn-sm ${n === boardPage.page ? "btn-primary" : ""}`}
                  aria-current={n === boardPage.page ? "page" : undefined}
                  onClick={() => goPage(n)}
                >
                  {n}
                </button>
              ))}
              <button className="btn btn-sm" disabled={boardPage.page >= totalPages} onClick={() => goPage(boardPage.page + 1)}>다음</button>
            </nav>
            <div style={{ textAlign: "center", fontSize: 12, color: "#64748b", marginTop: 6 }}>총 {boardPage.total}건</div>
          </div>
        )}
      </div>
    </div>
  );
};
