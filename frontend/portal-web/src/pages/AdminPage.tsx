import React, { useState } from "react";
import { CompanyCode, SecurityLevel, useGroupware } from "../context/GroupwareContext";

/** [관리자 전용 콘솔] — 전자결재 양식·워크플로우 규칙 동적 추가 & 신규 게시판 동적 추가 */
export const AdminPage: React.FC = () => {
  const { activeRole, forms, addApprovalForm, boards, addBoard } = useGroupware();

  // 결재 양식 추가 폼
  const [fCompany, setFCompany] = useState<CompanyCode | "ALL">("ALL");
  const [fCode, setFCode] = useState("");
  const [fName, setFName] = useState("");
  const [fCat, setFCat] = useState("재무/구매");
  const [fType, setFType] = useState<"STANDARD" | "FAST_TRACK" | "CRITICAL">("STANDARD");
  const [fSec, setFSec] = useState<SecurityLevel>("INTERNAL");

  // 게시판 추가 폼
  const [bCompany, setBCompany] = useState<CompanyCode | "ALL">("KR");
  const [bCode, setBCode] = useState("");
  const [bName, setBName] = useState("");
  const [bDesc, setBDesc] = useState("");
  const [bSecret, setBSecret] = useState(true);
  const [bReceipt, setBReceipt] = useState(false);
  const [bShared, setBShared] = useState<CompanyCode[]>([]);
  const shareCandidates = (["KR", "VN", "CN", "ID"] as CompanyCode[]).filter((c) => c !== bCompany);

  if (activeRole !== "SYSTEM_ADMIN") {
    return (
      <div className="security-banner">
        <strong>[RBAC 권한 차단 — 403 Forbidden]</strong><br />
        전자결재 양식 및 게시판 동적 추가는 <strong>SYSTEM_ADMIN</strong> 역할만 접근할 수 있습니다.
      </div>
    );
  }

  const submitForm = (e: React.FormEvent) => {
    e.preventDefault();
    if (!fCode.trim() || !fName.trim()) return;
    addApprovalForm({
      companyCode: fCompany, formCode: fCode.toUpperCase(), formName: fName,
      category: fCat, workflowType: fType, slaHours: fType === "FAST_TRACK" ? 12 : 24,
      minSecurityLevel: fSec, defaultLineRoles: ["DEPT_HEAD", "ENTITY_HEAD"],
    });
    setFCode(""); setFName("");
    alert("새 전자결재 양식이 추가되었습니다. 전자결재 > 새 기안 작성에서 바로 사용할 수 있습니다.");
  };

  const submitBoard = (e: React.FormEvent) => {
    e.preventDefault();
    if (!bCode.trim() || !bName.trim()) return;
    addBoard({
      companyCode: bCompany, boardCode: bCode.toUpperCase(), boardName: bName,
      description: bDesc || `${bCompany} 법인 전용 게시판`,
      allowSecretComment: bSecret, allowAttachment: true, trackReadReceipt: bReceipt,
      sharedCompanies: bCompany === "ALL" ? [] : bShared.filter((c) => c !== bCompany),
    });
    setBShared([]);
    setBCode(""); setBName(""); setBDesc("");
    alert("새 게시판이 추가되었습니다. 게시판 메뉴에서 바로 확인할 수 있습니다.");
  };

  return (
    <div className="grid-2">
      <div className="card">
        <div className="card-header"><span className="card-title">전자결재 양식 · 워크플로우 동적 추가</span></div>
        <form onSubmit={submitForm}>
          <div className="form-grid">
            <div className="field">
              <label>적용 법인</label>
              <select value={fCompany} onChange={(e) => setFCompany(e.target.value as CompanyCode | "ALL")}>
                <option value="ALL">전사 공통 (ALL)</option>
                <option value="KR">한국 본사 (KR)</option>
                <option value="CN">중국 법인 (CN)</option>
                <option value="VN">베트남 법인 (VN)</option>
                <option value="ID">인도네시아 법인 (ID)</option>
              </select>
            </div>
            <div className="field">
              <label>워크플로우 규칙</label>
              <select value={fType} onChange={(e) => setFType(e.target.value as "STANDARD" | "FAST_TRACK" | "CRITICAL")}>
                <option value="STANDARD">STANDARD (24h SLA)</option>
                <option value="FAST_TRACK">FAST_TRACK (12h SLA)</option>
                <option value="CRITICAL">CRITICAL (48h SLA)</option>
              </select>
            </div>
          </div>
          <div className="form-grid">
            <div className="field"><label>양식 코드</label><input required value={fCode} onChange={(e) => setFCode(e.target.value)} placeholder="예: BIZ_TRIP" /></div>
            <div className="field"><label>양식 명칭</label><input required value={fName} onChange={(e) => setFName(e.target.value)} placeholder="예: 해외출장 신청서" /></div>
          </div>
          <div className="form-grid">
            <div className="field"><label>카테고리</label><input value={fCat} onChange={(e) => setFCat(e.target.value)} /></div>
            <div className="field">
              <label>기본 보안 등급</label>
              <select value={fSec} onChange={(e) => setFSec(e.target.value as SecurityLevel)}>
                <option value="PUBLIC">PUBLIC</option>
                <option value="INTERNAL">INTERNAL</option>
                <option value="CONFIDENTIAL">CONFIDENTIAL</option>
              </select>
            </div>
          </div>
          <button type="submit" className="btn btn-primary">결재 양식 추가</button>
        </form>
        <div style={{ marginTop: 18 }}>
          <strong style={{ fontSize: 12.5 }}>등록된 양식 ({forms.length})</strong>
          <table className="table" style={{ marginTop: 6 }}>
            <thead><tr><th>법인</th><th>코드</th><th>양식명</th><th>유형</th></tr></thead>
            <tbody>
              {forms.map((f) => (
                <tr key={f.formId}>
                  <td><span className="badge badge-slate">{f.companyCode}</span></td>
                  <td>{f.formCode}</td><td>{f.formName}</td><td>{f.workflowType}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      <div className="card">
        <div className="card-header"><span className="card-title">신규 게시판 동적 추가</span></div>
        <form onSubmit={submitBoard}>
          <div className="form-grid">
            <div className="field">
              <label>적용 법인 (격리 범위)</label>
              <select value={bCompany} onChange={(e) => setBCompany(e.target.value as CompanyCode | "ALL")}>
                <option value="ALL">전사 공통 (ALL)</option>
                <option value="KR">한국 본사 (KR)</option>
                <option value="CN">중국 법인 (CN)</option>
                <option value="VN">베트남 법인 (VN)</option>
                <option value="ID">인도네시아 법인 (ID)</option>
              </select>
            </div>
            <div className="field"><label>게시판 코드</label><input required value={bCode} onChange={(e) => setBCode(e.target.value)} placeholder="예: ID_SAFETY" /></div>
          </div>
          <div className="field"><label>게시판 명칭</label><input required value={bName} onChange={(e) => setBName(e.target.value)} placeholder="예: 인도네시아 안전보건 게시판" /></div>
          <div className="field"><label>설명</label><input value={bDesc} onChange={(e) => setBDesc(e.target.value)} placeholder="게시판 용도 설명" /></div>
          <div style={{ display: "flex", gap: 16, marginBottom: 14, fontSize: 13 }}>
            <label><input type="checkbox" checked={bSecret} onChange={(e) => setBSecret(e.target.checked)} /> 비밀댓글 허용</label>
            <label><input type="checkbox" checked={bReceipt} onChange={(e) => setBReceipt(e.target.checked)} /> 공지 읽음 확인</label>
          </div>
          {bCompany !== "ALL" && (
            <fieldset style={{ border: "none", padding: 0, margin: "0 0 14px", fontSize: 13 }}>
              <legend style={{ fontWeight: 600, marginBottom: 4 }}>공유 법인 (읽기·댓글 공유)</legend>
              <div style={{ display: "flex", gap: 16 }}>
                {shareCandidates.map((c) => (
                  <label key={c}>
                    <input
                      type="checkbox"
                      checked={bShared.includes(c)}
                      onChange={(e) => setBShared(e.target.checked ? [...bShared, c] : bShared.filter((x) => x !== c))}
                    /> {c}
                  </label>
                ))}
              </div>
            </fieldset>
          )}
          <button type="submit" className="btn btn-primary">게시판 추가</button>
        </form>
        <div style={{ marginTop: 18 }}>
          <strong style={{ fontSize: 12.5 }}>등록된 게시판 ({boards.length})</strong>
          <table className="table" style={{ marginTop: 6 }}>
            <thead><tr><th>법인</th><th>코드</th><th>게시판명</th><th>옵션</th></tr></thead>
            <tbody>
              {boards.map((b) => (
                <tr key={b.boardId}>
                  <td><span className="badge badge-slate">{b.companyCode}</span></td>
                  <td>{b.boardCode}</td><td>{b.boardName}</td>
                  <td>{b.trackReadReceipt ? "읽음확인" : "일반"}{b.sharedCompanies.length > 0 && ` · 공유: ${b.sharedCompanies.join(", ")}`}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};
