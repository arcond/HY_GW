import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  ApprovalBox, ApprovalDocument, ApprovalParticipant, ApprovalStep, SecurityLevel, useGroupware,
} from "../context/GroupwareContext";

/** 문서함 탭 (운영 그룹웨어의 결재 대기·예정·기안·결재·참조 문서함 구성을 따른다) */
const BOXES: { key: ApprovalBox; label: string }[] = [
  { key: "TODO", label: "결재 대기" },
  { key: "UPCOMING", label: "결재 예정" },
  { key: "DRAFTED", label: "기안 문서함" },
  { key: "DECIDED", label: "결재 문서함" },
  { key: "REFERENCE", label: "참조/열람 문서함" },
  { key: "TEMP", label: "임시 저장" },
  { key: "DEPT_DONE", label: "부서 기안 완료함" },
];

const STEP_TYPE_LABEL: Record<string, string> = { APPROVAL: "결재", AGREEMENT: "합의", REFERENCE: "참조", VIEWER: "열람" };

const STATUS_LABEL: Record<string, string> = {
  PENDING: "대기", APPROVED: "승인", REJECTED: "반려", DELEGATED: "대결", ARBITRARY_APPROVED: "전결",
  AGREED: "합의", DISAGREED: "반대", UNREAD: "안 읽음", READ: "읽음",
};

const statusBadge = (s: ApprovalStep["decisionStatus"]) =>
  ["APPROVED", "ARBITRARY_APPROVED", "AGREED", "DELEGATED", "READ"].includes(s) ? "badge-green"
    : ["REJECTED", "DISAGREED"].includes(s) ? "badge-red" : "badge-amber";

/** [전자결재 모듈] — 문서함 · 기안(합의·참조 지정) · 결재/합의 처리 · 전자서명 · ABAC PDF 출력 */
export const ApprovalPage: React.FC = () => {
  const {
    activeCompany, internalNetwork, userId,
    forms, draftDocument, updateDraft, discardDraft, decideDocument, downloadApprovalPdf,
    uploadApprovalAttachment, deleteApprovalAttachment, downloadApprovalAttachment,
    approvalCounts, loadApprovalBox, loadParticipants, markReferenceRead,
    signatureDataUrl, setSignatureDataUrl, formatUtcToLocal,
  } = useGroupware();

  const [subTab, setSubTab] = useState<"inbox" | "draft" | "sign">("inbox");
  const [box, setBox] = useState<ApprovalBox>("TODO");
  const [boxDocs, setBoxDocs] = useState<ApprovalDocument[]>([]);
  const [selectedDocId, setSelectedDocId] = useState<number | null>(null);
  const [decisionComment, setDecisionComment] = useState("");

  // 기안 작성 폼 상태 (결재자는 서버가 계산, 기안자는 합의자·참조자만 추가)
  const availableForms = forms.filter((f) => f.companyCode === "ALL" || f.companyCode === activeCompany);
  const [selectedFormId, setSelectedFormId] = useState<number>(availableForms[0]?.formId ?? 1);
  const [draftTitle, setDraftTitle] = useState("");
  const [draftContent, setDraftContent] = useState("");
  const [draftSec, setDraftSec] = useState<SecurityLevel>("INTERNAL");
  const [participants, setParticipants] = useState<ApprovalParticipant[]>([]);
  const [agreementIds, setAgreementIds] = useState<string[]>([]);
  const [referenceIds, setReferenceIds] = useState<string[]>([]);
  const [viewerIds, setViewerIds] = useState<string[]>([]);
  const [urgent, setUrgent] = useState(false);
  /** 임시 저장 문서를 이어서 작성 중이면 그 docId (저장·상신이 PUT 으로 간다) */
  const [editingDocId, setEditingDocId] = useState<number | null>(null);
  const [pendingFiles, setPendingFiles] = useState<File[]>([]);
  const [existingFiles, setExistingFiles] = useState<ApprovalDocument["attachments"]>([]);

  // 전자서명 캔버스 Ref
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const [drawing, setDrawing] = useState(false);

  const reloadBox = useCallback(async (target: ApprovalBox) => {
    try {
      setBoxDocs(await loadApprovalBox(target));
    } catch {
      setBoxDocs([]);
    }
  }, [loadApprovalBox]);

  useEffect(() => { if (subTab === "inbox") void reloadBox(box); }, [subTab, box, activeCompany, approvalCounts, reloadBox]);

  useEffect(() => {
    if (subTab !== "draft") return;
    loadParticipants().then(setParticipants).catch(() => setParticipants([]));
  }, [subTab, activeCompany, loadParticipants]);

  const selectedDoc = boxDocs.find((d) => d.docId === selectedDocId) ?? boxDocs[0] ?? null;
  const orderedSteps = selectedDoc?.steps.filter((s) => s.stepType !== "REFERENCE" && s.stepType !== "VIEWER") ?? [];
  const referenceSteps = selectedDoc?.steps.filter((s) => s.stepType === "REFERENCE" || s.stepType === "VIEWER") ?? [];
  const currentStep = orderedSteps.find((s) => s.stepOrder === selectedDoc?.currentStepOrder);
  const myUnreadReference = referenceSteps.find((s) => s.approverId === userId && s.decisionStatus === "UNREAD");
  const isTempBox = box === "TEMP";

  // 참조자가 문서를 열면 읽음 처리
  useEffect(() => {
    if (selectedDoc && myUnreadReference) void markReferenceRead(selectedDoc.docId);
  }, [selectedDoc?.docId, myUnreadReference, markReferenceRead]); // eslint-disable-line react-hooks/exhaustive-deps

  const toggle = (list: string[], set: (v: string[]) => void, id: string) =>
    set(list.includes(id) ? list.filter((x) => x !== id) : [...list, id]);

  const resetCompose = () => {
    setEditingDocId(null);
    setDraftTitle("");
    setDraftContent("");
    setAgreementIds([]);
    setReferenceIds([]);
    setViewerIds([]);
    setUrgent(false);
    setPendingFiles([]);
    setExistingFiles([]);
  };

  const formatSize = (bytes: number) =>
    bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)}MB` : `${Math.max(1, Math.round(bytes / 1024))}KB`;

  const removeExistingFile = async (fileId: number) => {
    if (await deleteApprovalAttachment(fileId)) setExistingFiles((fs) => fs.filter((f) => f.fileId !== fileId));
  };

  const saveDraftForm = async (saveAsDraft: boolean) => {
    const form = availableForms.find((f) => f.formId === selectedFormId) ?? availableForms[0];
    if (!draftTitle.trim() || !form) { alert("제목을 입력하세요."); return; }
    if (!saveAsDraft && !draftContent.trim()) { alert("기안 내용을 입력하세요."); return; }
    const req = {
      formId: form.formId,
      title: draftTitle,
      content: draftContent,
      securityLevel: draftSec,
      urgent,
      agreementUserIds: agreementIds,
      referenceUserIds: referenceIds,
      viewerUserIds: viewerIds,
      saveAsDraft,
    };
    const send = (r: typeof req) => (editingDocId == null ? draftDocument(r) : updateDraft(editingDocId, r));
    // 첨부가 있으면 먼저 임시 저장으로 문서를 만들고(또는 갱신하고) 업로드한 뒤, 상신이면 PUT 으로 상신한다
    const docId = await send(pendingFiles.length > 0 ? { ...req, saveAsDraft: true } : req);
    if (docId == null) return;
    if (pendingFiles.length > 0) {
      const failed: File[] = [];
      for (const f of pendingFiles) if (!(await uploadApprovalAttachment(docId, f))) failed.push(f);
      if (failed.length > 0) {
        // 상신하지 않고 임시 저장 상태로 남긴다. 실패한 파일만 남겨 다시 시도할 수 있게 한다.
        setEditingDocId(docId);
        setPendingFiles(failed);
        return;
      }
      if (!saveAsDraft && (await updateDraft(docId, req)) == null) { setEditingDocId(docId); setPendingFiles([]); return; }
    }
    resetCompose();
    setSelectedDocId(null);
    setBox(saveAsDraft ? "TEMP" : "DRAFTED");
    setSubTab("inbox");
  };

  const handleDraftSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    void saveDraftForm(false);
  };

  const continueDraft = (d: ApprovalDocument) => {
    setSelectedFormId(d.formId);
    setDraftTitle(d.title);
    setDraftContent(d.content);
    setDraftSec(d.securityLevel);
    setUrgent(d.urgent);
    setAgreementIds(d.draftLine?.agreementUserIds ?? []);
    setReferenceIds(d.draftLine?.referenceUserIds ?? []);
    setViewerIds(d.draftLine?.viewerUserIds ?? []);
    setEditingDocId(d.docId);
    setExistingFiles(d.attachments);
    setPendingFiles([]);
    setSubTab("draft");
  };

  const removeDraft = async (d: ApprovalDocument) => {
    if (!confirm(`임시 저장 문서 "${d.title}"을(를) 삭제하시겠습니까?`)) return;
    if (await discardDraft(d.docId)) setSelectedDocId(null);
  };

  const decide = async (action: "APPROVE" | "REJECT" | "DELEGATE" | "ARBITRARY") => {
    if (!selectedDoc) return;
    await decideDocument(selectedDoc.docId, action, decisionComment);
    setDecisionComment("");
  };

  const handlePdfExport = () => {
    if (!selectedDoc) return;
    if (!internalNetwork && selectedDoc.securityLevel !== "PUBLIC") {
      alert("[ABAC 차단] 사외망 환경에서는 내부/대외비 결재 문서 PDF 다운로드가 차단됩니다.");
      return;
    }
    void downloadApprovalPdf(selectedDoc.docId, selectedDoc.docNo ?? String(selectedDoc.docId));
  };

  // 전자서명 캔버스 드로잉
  const startDraw = (e: React.MouseEvent<HTMLCanvasElement>) => {
    const ctx = canvasRef.current?.getContext("2d");
    if (!ctx || !canvasRef.current) return;
    const rect = canvasRef.current.getBoundingClientRect();
    ctx.beginPath();
    ctx.moveTo(e.clientX - rect.left, e.clientY - rect.top);
    setDrawing(true);
  };
  const draw = (e: React.MouseEvent<HTMLCanvasElement>) => {
    if (!drawing || !canvasRef.current) return;
    const ctx = canvasRef.current.getContext("2d");
    if (!ctx) return;
    const rect = canvasRef.current.getBoundingClientRect();
    ctx.lineWidth = 2.2;
    ctx.strokeStyle = "#0f172a";
    ctx.lineTo(e.clientX - rect.left, e.clientY - rect.top);
    ctx.stroke();
  };
  const saveSignature = async () => {
    if (!canvasRef.current) return;
    const saved = await setSignatureDataUrl(canvasRef.current.toDataURL("image/png"));
    alert(saved
      ? "전자서명이 등록되었습니다."
      : "서명을 저장하지 못했습니다. 서명을 그린 뒤 다시 시도하세요 (빈 서명·512KB 초과는 거부됩니다).");
  };
  const clearCanvas = () => {
    const ctx = canvasRef.current?.getContext("2d");
    if (ctx && canvasRef.current) ctx.clearRect(0, 0, canvasRef.current.width, canvasRef.current.height);
  };

  const boxCount = (key: ApprovalBox) =>
    key === "TODO" ? approvalCounts.todo
      : key === "UPCOMING" ? approvalCounts.upcoming
      : key === "REFERENCE" ? approvalCounts.referenceUnread
      : key === "TEMP" ? approvalCounts.temp : 0;

  const participantLabel = (p: ApprovalParticipant) => `${p.fullName} (${p.userId}) · ${p.deptName}`;

  return (
    <div>
      <div className="tabs">
        <button className={`tab-btn ${subTab === "inbox" ? "active" : ""}`} onClick={() => setSubTab("inbox")}>
          결재 문서함
        </button>
        <button className={`tab-btn ${subTab === "draft" ? "active" : ""}`} onClick={() => setSubTab("draft")}>
          + 새 기안 작성
        </button>
        <button className={`tab-btn ${subTab === "sign" ? "active" : ""}`} onClick={() => setSubTab("sign")}>
          전자서명 관리
        </button>
      </div>

      {subTab === "inbox" && (
        <>
          <div style={{ display: "flex", gap: 6, flexWrap: "wrap", marginBottom: 12 }}>
            {BOXES.map((b) => (
              <button
                key={b.key}
                className={`btn btn-sm ${box === b.key ? "btn-primary" : ""}`}
                onClick={() => { setBox(b.key); setSelectedDocId(null); }}
              >
                {b.label}{boxCount(b.key) > 0 && <span className="nav-badge" style={{ marginLeft: 6 }}>{boxCount(b.key)}</span>}
              </button>
            ))}
          </div>

          <div className="grid-2">
            <div className="card">
              <div className="card-header">
                <span className="card-title">{BOXES.find((b) => b.key === box)?.label} ({activeCompany})</span>
                <span className="badge badge-slate">{box === "DEPT_DONE" ? "내 부서에서 기안해 완료된 문서" : "내가 관여한 문서만 표시"}</span>
              </div>
              {boxDocs.length === 0 ? (
                <p style={{ color: "#64748b" }}>문서가 없습니다.</p>
              ) : (
                <table className="table">
                  <thead>
                    <tr><th>기안일</th><th>문서번호</th><th>양식 / 제목</th><th>기안자</th><th>첨부</th><th>보안</th><th>상태</th></tr>
                  </thead>
                  <tbody>
                    {boxDocs.map((d) => (
                      <tr
                        key={d.docId}
                        style={{ cursor: "pointer", background: selectedDoc?.docId === d.docId ? "#eff6ff" : undefined }}
                        onClick={() => setSelectedDocId(d.docId)}
                      >
                        <td style={{ whiteSpace: "nowrap", fontSize: 12 }}>{formatUtcToLocal(d.createdAtUtc).slice(0, 12)}</td>
                        <td style={{ whiteSpace: "nowrap", fontSize: 12 }}>{d.docNo ?? "-"}</td>
                        <td>
                          <div style={{ fontSize: 11.5, color: "#64748b" }}>{d.formName}</div>
                          {d.urgent && <span className="badge badge-red" style={{ marginRight: 6 }}>긴급</span>}
                          <strong>{d.title}</strong>
                        </td>
                        <td>{d.drafterName}</td>
                        <td style={{ whiteSpace: "nowrap" }}>{d.attachments.length > 0 ? `📎 ${d.attachments.length}` : ""}</td>
                        <td><span className={`badge ${d.securityLevel === "CONFIDENTIAL" ? "badge-red" : "badge-slate"}`}>{d.securityLevel}</span></td>
                        <td>
                          <span className={`badge ${d.status === "APPROVED" ? "badge-green" : d.status === "REJECTED" ? "badge-red" : d.status === "DRAFT" ? "badge-slate" : "badge-amber"}`}>
                            {d.status === "DRAFT" ? "임시 저장" : d.status === "IN_PROGRESS" ? "진행중" : d.status === "APPROVED" ? "완료" : "반려"}
                          </span>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </div>

            <div className="card">
              {!selectedDoc ? (
                <p style={{ color: "#64748b" }}>좌측 목록에서 결재 문서를 선택하세요.</p>
              ) : selectedDoc.masked ? (
                <div className="security-banner">
                  <strong>[ABAC 접근 차단 — 대외비 문서]</strong><br />
                  대외비(CONFIDENTIAL) 문서({selectedDoc.docNo ?? "임시 저장"})는 정규직 + 사내망/VPN 접속에서만 제목·내용을 볼 수 있습니다. 서버가 내용을 가렸습니다.
                </div>
              ) : (
                <div>
                  <div className="card-header">
                    <div>
                      <span className="badge badge-blue">{selectedDoc.docNo ?? "임시 저장"}</span>{" "}
                      {selectedDoc.urgent && <span className="badge badge-red">긴급</span>}{" "}
                      <span className={`badge ${selectedDoc.securityLevel === "CONFIDENTIAL" ? "badge-red" : "badge-slate"}`}>{selectedDoc.securityLevel}</span>
                      <h3 style={{ marginTop: 6 }}>{selectedDoc.title}</h3>
                    </div>
                    {isTempBox && selectedDoc.status === "DRAFT" ? (
                      <div style={{ display: "flex", gap: 6 }}>
                        <button className="btn btn-sm btn-primary" onClick={() => continueDraft(selectedDoc)}>이어서 작성</button>
                        <button className="btn btn-sm btn-danger" onClick={() => void removeDraft(selectedDoc)}>삭제</button>
                      </div>
                    ) : (
                      <button className="btn btn-sm" onClick={handlePdfExport}>PDF 출력</button>
                    )}
                  </div>

                  <div style={{ fontSize: 12.5, color: "#475569", marginBottom: 12 }}>
                    기안자: <strong>{selectedDoc.drafterName}</strong> ({selectedDoc.deptName}) · 기안시각({activeCompany}): {formatUtcToLocal(selectedDoc.createdAtUtc)}
                  </div>

                  {/* 결재선: 결재 → 합의 순서. 현재 차례 단계를 강조 */}
                  <div className="step-chain">
                    {orderedSteps.map((s) => (
                      <div key={`${s.stepType}-${s.stepOrder}`} className={`step-box ${selectedDoc.status === "IN_PROGRESS" && selectedDoc.currentStepOrder === s.stepOrder ? "current" : ""}`}>
                        <div style={{ fontSize: 11, color: "#64748b" }}>{s.stepOrder}단계 · {STEP_TYPE_LABEL[s.stepType] ?? s.stepType}</div>
                        <div style={{ fontWeight: 700, margin: "2px 0" }}>{s.approverName}</div>
                        <span className={`badge ${statusBadge(s.decisionStatus)}`}>{STATUS_LABEL[s.decisionStatus] ?? s.decisionStatus}</span>
                        {s.actedBy && <div style={{ fontSize: 11, color: "#64748b" }}>대결: {s.actedBy}</div>}
                        {s.decidedAtUtc && <div style={{ fontSize: 11, color: "#64748b", marginTop: 4 }}>{formatUtcToLocal(s.decidedAtUtc)}</div>}
                        {s.comment && <div style={{ fontSize: 11.5, marginTop: 4 }}>“{s.comment}”</div>}
                      </div>
                    ))}
                  </div>
                  {referenceSteps.length > 0 && (
                    <div style={{ fontSize: 12.5, color: "#475569", marginTop: 8 }}>
                      참조/열람:{" "}
                      {referenceSteps.map((s) => (
                        <span key={`${s.stepType}-${s.approverId}`} className={`badge ${statusBadge(s.decisionStatus)}`} style={{ marginRight: 4 }}>
                          {s.stepType === "VIEWER" ? "열람 " : ""}{s.approverName} · {STATUS_LABEL[s.decisionStatus] ?? s.decisionStatus}
                        </span>
                      ))}
                    </div>
                  )}

                  <div style={{ background: "#f8fafc", padding: 14, borderRadius: 8, margin: "12px 0", whiteSpace: "pre-wrap" }}>
                    {selectedDoc.content}
                  </div>
                  {selectedDoc.attachments.length > 0 && (
                    <div style={{ marginBottom: 12, display: "flex", flexWrap: "wrap", gap: 6 }}>
                      {/* 다운로드 허용 여부는 서버가 판정한다 (문서 참여자 + 사외망·대외비 조건은 403으로 돌아옴) */}
                      {selectedDoc.attachments.map((a) => (
                        <button key={a.fileId} className="btn btn-sm" onClick={() => void downloadApprovalAttachment(a.fileId, a.originalName)}>
                          📎 {a.originalName} ({formatSize(a.fileSizeBytes)})
                        </button>
                      ))}
                    </div>
                  )}

                  {/* 결재 차례·대결·전결 가능 여부는 서버가 판정한다 (권한 없으면 403). 여기서는 버튼 구성만 단계 유형에 맞춘다 */}
                  {selectedDoc.status === "IN_PROGRESS" && box === "TODO" && currentStep && (
                    <div style={{ borderTop: "1px solid #e2e8f0", paddingTop: 14, marginTop: 14 }}>
                      <div className="field">
                        <label>{currentStep.stepType === "AGREEMENT" ? "합의 의견" : "결재 의견"}</label>
                        <input value={decisionComment} onChange={(e) => setDecisionComment(e.target.value)} placeholder="의견을 입력하세요" />
                      </div>
                      <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                        {currentStep.stepType === "AGREEMENT" ? (
                          <>
                            <button className="btn btn-success" onClick={() => void decide("APPROVE")}>합의</button>
                            <button className="btn btn-danger" onClick={() => void decide("REJECT")}>반대 (반려)</button>
                            {currentStep.approverId !== userId && (
                              <button className="btn btn-warning" onClick={() => void decide("DELEGATE")}>대결 합의</button>
                            )}
                          </>
                        ) : (
                          <>
                            <button className="btn btn-success" onClick={() => void decide("APPROVE")}>승인</button>
                            {currentStep.approverId !== userId && (
                              <button className="btn btn-warning" onClick={() => void decide("DELEGATE")}>대결(위임)</button>
                            )}
                            <button className="btn btn-primary" onClick={() => void decide("ARBITRARY")}>전결 완료</button>
                            <button className="btn btn-danger" onClick={() => void decide("REJECT")}>반려</button>
                          </>
                        )}
                      </div>
                    </div>
                  )}
                </div>
              )}
            </div>
          </div>
        </>
      )}

      {subTab === "draft" && (
        <form className="card" onSubmit={(e) => void handleDraftSubmit(e)} style={{ maxWidth: 760 }}>
          <div className="card-header">
            <span className="card-title">{editingDocId == null ? "새 결재 기안 작성" : "임시 저장 문서 이어서 작성"} ({activeCompany} 법인)</span>
            {editingDocId != null && <button type="button" className="btn btn-sm" onClick={resetCompose}>새 문서로</button>}
          </div>
          <div className="form-grid">
            <div className="field">
              <label>결재 양식 선택 (관리자 동적 추가 반영)</label>
              <select value={selectedFormId} onChange={(e) => setSelectedFormId(Number(e.target.value))}>
                {availableForms.map((f) => (
                  <option key={f.formId} value={f.formId}>[{f.category}] {f.formName} ({f.workflowType})</option>
                ))}
              </select>
            </div>
            <div className="field">
              <label>보안 등급 (ABAC 통제 기준)</label>
              <select value={draftSec} onChange={(e) => setDraftSec(e.target.value as SecurityLevel)}>
                <option value="PUBLIC">PUBLIC (일반)</option>
                <option value="INTERNAL">INTERNAL (사내한)</option>
                <option value="CONFIDENTIAL">CONFIDENTIAL (대외비 — 사내망 전용)</option>
              </select>
            </div>
          </div>
          <div className="field">
            <label>기안 제목</label>
            <input required value={draftTitle} onChange={(e) => setDraftTitle(e.target.value)} placeholder="결재 문서 제목을 입력하세요" />
          </div>
          <div className="field">
            <label>기안 내용</label>
            <textarea value={draftContent} onChange={(e) => setDraftContent(e.target.value)} placeholder="품의 상세 내용을 입력하세요" />
          </div>

          <div className="field">
            <label>첨부파일 (최대 10개, 파일당 20MB)</label>
            <input
              type="file"
              multiple
              onChange={(e) => { const picked = Array.from(e.target.files ?? []); setPendingFiles((fs) => [...fs, ...picked]); e.target.value = ""; }}
            />
            <div style={{ display: "flex", flexWrap: "wrap", gap: 6, marginTop: 6 }}>
              {existingFiles.map((a) => (
                <span key={a.fileId} className="badge badge-slate">
                  📎 {a.originalName} ({formatSize(a.fileSizeBytes)}){" "}
                  <button type="button" className="btn btn-sm btn-danger" onClick={() => void removeExistingFile(a.fileId)}>삭제</button>
                </span>
              ))}
              {pendingFiles.map((f, i) => (
                <span key={`${f.name}-${i}`} className="badge badge-amber">
                  {f.name} ({formatSize(f.size)}){" "}
                  <button type="button" className="btn btn-sm" onClick={() => setPendingFiles((fs) => fs.filter((_, j) => j !== i))}>제거</button>
                </span>
              ))}
            </div>
          </div>

          <label style={{ display: "flex", gap: 6, alignItems: "center", marginBottom: 10 }}>
            <input type="checkbox" checked={urgent} onChange={(e) => setUrgent(e.target.checked)} />
            긴급
          </label>
          <div className="form-grid">
            <div className="field">
              <label>합의자 추가 (결재 후 순서대로 합의)</label>
              <div style={{ border: "1px solid #e2e8f0", borderRadius: 6, padding: 8, maxHeight: 160, overflowY: "auto" }}>
                {participants.length === 0 && <span style={{ color: "#64748b", fontSize: 12 }}>선택할 수 있는 사용자가 없습니다.</span>}
                {participants.map((p) => (
                  <label key={p.userId} style={{ display: "flex", gap: 6, fontSize: 12.5, fontWeight: 400 }}>
                    <input
                      type="checkbox"
                      checked={agreementIds.includes(p.userId)}
                      disabled={referenceIds.includes(p.userId) || viewerIds.includes(p.userId)}
                      onChange={() => toggle(agreementIds, setAgreementIds, p.userId)}
                    />
                    {participantLabel(p)}
                  </label>
                ))}
              </div>
              {agreementIds.length > 0 && (
                <div style={{ fontSize: 12, color: "#475569", marginTop: 4 }}>합의 순서: {agreementIds.join(" → ")}</div>
              )}
            </div>
            <div className="field">
              <label>참조자 추가 (열람만, 결재 권한 없음)</label>
              <div style={{ border: "1px solid #e2e8f0", borderRadius: 6, padding: 8, maxHeight: 160, overflowY: "auto" }}>
                {participants.map((p) => (
                  <label key={p.userId} style={{ display: "flex", gap: 6, fontSize: 12.5, fontWeight: 400 }}>
                    <input
                      type="checkbox"
                      checked={referenceIds.includes(p.userId)}
                      disabled={agreementIds.includes(p.userId) || viewerIds.includes(p.userId)}
                      onChange={() => toggle(referenceIds, setReferenceIds, p.userId)}
                    />
                    {participantLabel(p)}
                  </label>
                ))}
              </div>
            </div>
            <div className="field">
              <label>열람자 추가 (최종 승인 후 열람, 최대 10명)</label>
              <div style={{ border: "1px solid #e2e8f0", borderRadius: 6, padding: 8, maxHeight: 160, overflowY: "auto" }}>
                {participants.map((p) => (
                  <label key={p.userId} style={{ display: "flex", gap: 6, fontSize: 12.5, fontWeight: 400 }}>
                    <input
                      type="checkbox"
                      checked={viewerIds.includes(p.userId)}
                      disabled={agreementIds.includes(p.userId) || referenceIds.includes(p.userId)}
                      onChange={() => toggle(viewerIds, setViewerIds, p.userId)}
                    />
                    {participantLabel(p)}
                  </label>
                ))}
              </div>
            </div>
          </div>
          <p style={{ fontSize: 12, color: "#64748b" }}>
            결재자는 양식과 조직도로 서버가 정합니다. 양식 결재자와 같은 사람은 합의·참조로 추가할 수 없습니다.
          </p>
          <div style={{ display: "flex", gap: 8 }}>
            <button type="button" className="btn" onClick={() => void saveDraftForm(true)}>임시 저장</button>
            <button type="submit" className="btn btn-primary">결재 상신</button>
          </div>
        </form>
      )}

      {subTab === "sign" && (
        <div className="card" style={{ maxWidth: 520 }}>
          <div className="card-header">
            <span className="card-title">내 전자서명 등록 (Base64 PNG + SHA-256)</span>
          </div>
          <p style={{ fontSize: 12.5, color: "#64748b", marginBottom: 12 }}>
            아래 캔버스에 마우스로 서명을 그린 뒤 저장하세요.
          </p>
          <canvas
            ref={canvasRef}
            width={460}
            height={160}
            style={{ border: "1px dashed #94a3b8", borderRadius: 8, background: "#fff", cursor: "crosshair" }}
            onMouseDown={startDraw}
            onMouseMove={draw}
            onMouseUp={() => setDrawing(false)}
            onMouseLeave={() => setDrawing(false)}
          />
          <div style={{ display: "flex", gap: 8, marginTop: 12 }}>
            <button className="btn btn-primary" onClick={() => void saveSignature()}>서명 저장</button>
            <button className="btn" onClick={clearCanvas}>지우기</button>
          </div>
          {signatureDataUrl && (
            <div style={{ marginTop: 16 }}>
              <div style={{ fontSize: 12, fontWeight: 600, marginBottom: 6 }}>현재 등록된 전자서명:</div>
              <img src={signatureDataUrl} alt="등록된 서명" style={{ border: "1px solid #e2e8f0", borderRadius: 6, maxHeight: 80 }} />
            </div>
          )}
        </div>
      )}
    </div>
  );
};
