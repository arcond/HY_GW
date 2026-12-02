import React, { useState } from "react";
import { useAuth } from "../context/AuthContext";
import { bffFetch } from "../api/bffClient";

/** [전자결재 화면 — 일반 결재(승인/반려/대결/전결) + 관리자 동적 양식/SLA 규칙 추가] */
export const ApprovalPage: React.FC = () => {
  const { session, activeCompany } = useAuth();
  const isAdmin = session.roles.includes("SYSTEM_ADMIN");
  const [formCode, setFormCode] = useState("");
  const [formName, setFormName] = useState("");
  const [workflowType, setWorkflowType] = useState("STANDARD");

  const handleAddForm = async () => {
    await bffFetch("/v1/admin/approval-forms", activeCompany, {
      method: "POST",
      body: JSON.stringify({
        categoryId: 1,
        companyCode: activeCompany,
        formCode,
        formName,
        workflowType,
        schemaJson: JSON.stringify({ fields: ["title", "amount", "reason"] }),
        defaultStepsJson: JSON.stringify([{ role: "DEPT_HEAD", timeoutHours: 24 }]),
        minSecurityLevel: "INTERNAL",
      }),
    });
    alert("신규 전자결재 양식이 추가되었습니다.");
  };

  return (
    <section>
      <h2>전자결재 ({activeCompany} 법인)</h2>
      <p>승인 · 반려 · 대결(위임) · 전결 및 PostgreSQL RLS / 대외비 ABAC 통제가 적용됩니다.</p>
      {isAdmin && (
        <div style={{ border: "1px solid #cbd5e1", padding: "12px", borderRadius: "8px", marginTop: "12px" }}>
          <h3>[관리자 전용] 전자결재 양식 및 워크플로우 규칙 추가</h3>
          <input placeholder="양식 코드 (예: CAPEX_REQ)" value={formCode} onChange={(e) => setFormCode(e.target.value)} />{" "}
          <input placeholder="양식 명칭 (예: 설비투자 품의서)" value={formName} onChange={(e) => setFormName(e.target.value)} />{" "}
          <select value={workflowType} onChange={(e) => setWorkflowType(e.target.value)}>
            <option value="STANDARD">STANDARD</option>
            <option value="FAST_TRACK">FAST_TRACK</option>
            <option value="CRITICAL">CRITICAL</option>
          </select>{" "}
          <button onClick={handleAddForm}>양식 추가</button>
        </div>
      )}
    </section>
  );
};
