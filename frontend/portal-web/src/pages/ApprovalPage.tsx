import React, { useRef, useState } from "react";
import { SecurityLevel, useGroupware } from "../context/GroupwareContext";

/** [전자결재 모듈] — 결재함 · 기안 작성 · 승인/반려/대결/전결 · 전자서명 캔버스 · ABAC PDF 출력 */
export const ApprovalPage: React.FC = () => {
  const {
    activeCompany, internalNetwork, userName, userId,
    forms, documents, draftDocument, decideDocument, downloadApprovalPdf,
    signatureDataUrl, setSignatureDataUrl, formatUtcToLocal,
  } = useGroupware();

  const [subTab, setSubTab] = useState<"inbox" | "draft" | "sign">("inbox");
  const [selectedDocId, setSelectedDocId] = useState<number | null>(null);
  const [decisionComment, setDecisionComment] = useState("");

  // 기안 작성 폼 상태
  const availableForms = forms.filter((f) => f.companyCode === "ALL" || f.companyCode === activeCompany);
  const [selectedFormId, setSelectedFormId] = useState<number>(availableForms[0]?.formId ?? 1);
  const [draftTitle, setDraftTitle] = useState("");
  const [draftContent, setDraftContent] = useState("");
  const [draftSec, setDraftSec] = useState<SecurityLevel>("INTERNAL");

  // 전자서명 캔버스 Ref
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const [drawing, setDrawing] = useState(false);

  const companyDocs = documents.filter((d) => d.companyCode === activeCompany);
  const selectedDoc = companyDocs.find((d) => d.docId === selectedDocId) ?? companyDocs[0] ?? null;

  const canViewSelected =
    !selectedDoc ||
    selectedDoc.securityLevel !== "CONFIDENTIAL" ||
    internalNetwork;

  const handleDraftSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const form = availableForms.find((f) => f.formId === selectedFormId) ?? availableForms[0];
    if (!draftTitle.trim() || !form) return;
    void draftDocument({
      formId: form.formId,
      companyCode: activeCompany,
      deptName: `${activeCompany} 사업부`,
      formName: form.formName,
      drafterName: userName,
      title: draftTitle,
      content: draftContent,
      securityLevel: draftSec,
      steps: [
        { stepOrder: 1, approverId: "admin.kr", approverName: "김관리자", role: "DEPT_HEAD", decisionStatus: "PENDING" },
        { stepOrder: 2, approverId: "ceo.kr", approverName: "법인장", role: "ENTITY_HEAD", decisionStatus: "PENDING" },
      ],
    });
    setDraftTitle("");
    setDraftContent("");
    setSubTab("inbox");
  };

  const handlePdfExport = () => {
    if (!selectedDoc) return;
    if (!internalNetwork && selectedDoc.securityLevel !== "PUBLIC") {
      alert("[ABAC 차단] 사외망 환경에서는 내부/대외비 결재 문서 PDF 다운로드가 차단됩니다.");
      return;
    }
    void downloadApprovalPdf(selectedDoc.docId, selectedDoc.docNo);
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

  return (
    <div>
      <div className="tabs">
        <button className={`tab-btn ${subTab === "inbox" ? "active" : ""}`} onClick={() => setSubTab("inbox")}>
          결재 문서함 ({companyDocs.length})
        </button>
        <button className={`tab-btn ${subTab === "draft" ? "active" : ""}`} onClick={() => setSubTab("draft")}>
          + 새 기안 작성
        </button>
        <button className={`tab-btn ${subTab === "sign" ? "active" : ""}`} onClick={() => setSubTab("sign")}>
          전자서명 관리
        </button>
      </div>

      {subTab === "inbox" && (
        <div className="grid-2">
          <div className="card">
            <div className="card-header">
              <span className="card-title">{activeCompany} 법인 결재 목록</span>
              <span className="badge badge-slate">RLS 격리 적용</span>
            </div>
            {companyDocs.length === 0 ? (
              <p style={{ color: "#64748b" }}>이 법인에 등록된 결재 문서가 없습니다. 새 기안을 작성해 보세요.</p>
            ) : (
              <table className="table">
                <thead>
                  <tr><th>문서번호</th><th>양식 / 제목</th><th>보안</th><th>상태</th></tr>
                </thead>
                <tbody>
                  {companyDocs.map((d) => (
                    <tr
                      key={d.docId}
                      style={{ cursor: "pointer", background: selectedDoc?.docId === d.docId ? "#eff6ff" : undefined }}
                      onClick={() => setSelectedDocId(d.docId)}
                    >
                      <td style={{ whiteSpace: "nowrap" }}>{d.docNo}</td>
                      <td>
                        <div style={{ fontSize: 11.5, color: "#64748b" }}>{d.formName}</div>
                        <strong>{d.title}</strong>
                      </td>
                      <td><span className={`badge ${d.securityLevel === "CONFIDENTIAL" ? "badge-red" : "badge-slate"}`}>{d.securityLevel}</span></td>
                      <td>
                        <span className={`badge ${d.status === "APPROVED" ? "badge-green" : d.status === "REJECTED" ? "badge-red" : "badge-amber"}`}>
                          {d.status === "IN_PROGRESS" ? "진행중" : d.status === "APPROVED" ? "승인" : "반려"}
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
            ) : !canViewSelected ? (
              <div className="security-banner">
                <strong>[ABAC 접근 차단 — 대외비 문서]</strong><br />
                현재 사외망 환경으로 설정되어 있어 대외비(CONFIDENTIAL) 결재 문서({selectedDoc.docNo}) 열람 및 PDF 다운로드가 차단되었습니다. 우측 상단에서 <strong>사내망/VPN</strong>으로 전환해 확인하세요.
              </div>
            ) : (
              <div>
                <div className="card-header">
                  <div>
                    <span className="badge badge-blue">{selectedDoc.docNo}</span>{" "}
                    <span className={`badge ${selectedDoc.securityLevel === "CONFIDENTIAL" ? "badge-red" : "badge-slate"}`}>{selectedDoc.securityLevel}</span>
                    <h3 style={{ marginTop: 6 }}>{selectedDoc.title}</h3>
                  </div>
                  <button className="btn btn-sm" onClick={handlePdfExport}>PDF 출력</button>
                </div>

                <div style={{ fontSize: 12.5, color: "#475569", marginBottom: 12 }}>
                  기안자: <strong>{selectedDoc.drafterName}</strong> ({selectedDoc.deptName}) · 기안시각({activeCompany}): {formatUtcToLocal(selectedDoc.createdAtUtc)}
                </div>

                <div className="step-chain">
                  {selectedDoc.steps.map((s) => (
                    <div key={s.stepOrder} className={`step-box ${selectedDoc.status === "IN_PROGRESS" && selectedDoc.currentStepOrder === s.stepOrder ? "current" : ""}`}>
                      <div style={{ fontSize: 11, color: "#64748b" }}>STEP {s.stepOrder} · {s.role}</div>
                      <div style={{ fontWeight: 700, margin: "2px 0" }}>{s.approverName}</div>
                      <span className={`badge ${s.decisionStatus === "APPROVED" || s.decisionStatus === "ARBITRARY_APPROVED" ? "badge-green" : s.decisionStatus === "REJECTED" ? "badge-red" : "badge-amber"}`}>
                        {s.decisionStatus}
                      </span>
                      {s.decidedAtUtc && <div style={{ fontSize: 11, color: "#64748b", marginTop: 4 }}>{formatUtcToLocal(s.decidedAtUtc)}</div>}
                    </div>
                  ))}
                </div>

                <div style={{ background: "#f8fafc", padding: 14, borderRadius: 8, margin: "12px 0", whiteSpace: "pre-wrap" }}>
                  {selectedDoc.content}
                </div>

                {/* 지정 결재자·대결자 여부와 전결 가능 여부는 서버가 판정한다 (권한 없으면 403) */}
                {selectedDoc.status === "IN_PROGRESS" && userId !== "" && (
                  <div style={{ borderTop: "1px solid #e2e8f0", paddingTop: 14, marginTop: 14 }}>
                    <div className="field">
                      <label>결재 의견</label>
                      <input value={decisionComment} onChange={(e) => setDecisionComment(e.target.value)} placeholder="승인/반려/대결 사유를 입력하세요" />
                    </div>
                    <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                      <button className="btn btn-success" onClick={() => { decideDocument(selectedDoc.docId, "APPROVE", decisionComment); setDecisionComment(""); }}>승인</button>
                      <button className="btn btn-warning" onClick={() => { decideDocument(selectedDoc.docId, "DELEGATE", decisionComment); setDecisionComment(""); }}>대결(위임)</button>
                      <button className="btn btn-primary" onClick={() => { decideDocument(selectedDoc.docId, "ARBITRARY", decisionComment); setDecisionComment(""); }}>전결 완료</button>
                      <button className="btn btn-danger" onClick={() => { decideDocument(selectedDoc.docId, "REJECT", decisionComment); setDecisionComment(""); }}>반려</button>
                    </div>
                  </div>
                )}
              </div>
            )}
          </div>
        </div>
      )}

      {subTab === "draft" && (
        <form className="card" onSubmit={handleDraftSubmit} style={{ maxWidth: 720 }}>
          <div className="card-header">
            <span className="card-title">새 결재 기안 작성 ({activeCompany} 법인)</span>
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
            <textarea required value={draftContent} onChange={(e) => setDraftContent(e.target.value)} placeholder="품의 상세 내용을 입력하세요" />
          </div>
          <button type="submit" className="btn btn-primary">결재 상신</button>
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
