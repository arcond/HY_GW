import React, { useState } from "react";
import ReactDOM from "react-dom/client";
import "./styles/portal.css";
import { CompanyCode, GroupwareProvider, useGroupware } from "./context/GroupwareContext";
import { DashboardPage } from "./pages/DashboardPage";
import { ApprovalPage } from "./pages/ApprovalPage";
import { BoardPage } from "./pages/BoardPage";
import { MailPage } from "./pages/MailPage";
import { AdminPage } from "./pages/AdminPage";

const PortalApp: React.FC = () => {
  const {
    backendConnected,
    activeCompany, setActiveCompany,
    activeRole, setActiveRole,
    internalNetwork, setInternalNetwork,
    documents, mails,
  } = useGroupware();

  const [activeTab, setActiveTab] = useState<string>("dashboard");

  const pendingCount = documents.filter((d) => d.companyCode === activeCompany && d.status === "IN_PROGRESS").length;
  const unreadMailCount = mails.filter((m) => m.folder === "INBOX" && !m.isRead).length;

  const pageTitles: Record<string, string> = {
    dashboard: "통합 대시보드",
    approval: "전자결재",
    mail: "이메일 (Microsoft 365 / Mailpit)",
    board: "게시판",
    admin: "관리자: 양식 · 게시판 관리",
  };

  return (
    <div className="app-shell">
      <aside className="sidebar">
        <div className="sidebar-brand">
          <h1>Global Groupware</h1>
          <span>4-Tier Zero-Trust Portal</span>
        </div>
        <nav className="sidebar-nav">
          <div className="nav-section-label">업무 포털</div>
          <button className={`nav-btn ${activeTab === "dashboard" ? "active" : ""}`} onClick={() => setActiveTab("dashboard")}>
            <span>대시보드</span>
          </button>
          <button className={`nav-btn ${activeTab === "approval" ? "active" : ""}`} onClick={() => setActiveTab("approval")}>
            <span>전자결재</span>
            {pendingCount > 0 && <span className="nav-badge">{pendingCount}</span>}
          </button>
          <button className={`nav-btn ${activeTab === "mail" ? "active" : ""}`} onClick={() => setActiveTab("mail")}>
            <span>이메일</span>
            {unreadMailCount > 0 && <span className="nav-badge">{unreadMailCount}</span>}
          </button>
          <button className={`nav-btn ${activeTab === "board" ? "active" : ""}`} onClick={() => setActiveTab("board")}>
            <span>게시판</span>
          </button>

          {activeRole === "SYSTEM_ADMIN" && (
            <>
              <div className="nav-section-label">시스템 관리 (BFF 제어)</div>
              <button className={`nav-btn ${activeTab === "admin" ? "active" : ""}`} onClick={() => setActiveTab("admin")}>
                <span>결재양식 · 게시판 관리</span>
              </button>
            </>
          )}
        </nav>
        <div className="sidebar-footer">
          IdP: Keycloak (OIDC / SAML)<br />
          AuthZ: Hybrid RBAC + ABAC<br />
          DB: PostgreSQL 16 (RLS)
        </div>
      </aside>

      <div className="main-area">
        <header className="topbar">
          <div className="topbar-left">
            <span className="topbar-title">{pageTitles[activeTab]}</span>
            <span className="badge badge-blue">{activeCompany} 법인</span>
            <span className={`badge ${backendConnected ? "badge-green" : "badge-red"}`}>{backendConnected ? "● LIVE DB + Mailpit 연동됨" : "○ 백엔드 미연결 (docker compose up --build 필요)"}</span>
          </div>
          <div className="topbar-controls">
            <div className="control-chip">
              <span>겸직 법인:</span>
              <select value={activeCompany} onChange={(e) => setActiveCompany(e.target.value as CompanyCode)}>
                <option value="KR">한국 본사 (KR)</option>
                <option value="VN">베트남 법인 (VN)</option>
                <option value="CN">중국 법인 (CN)</option>
                <option value="ID">인도네시아 법인 (ID)</option>
              </select>
            </div>
            <div className="control-chip">
              <span>역할 테스트:</span>
              <select value={activeRole} onChange={(e) => {
                const role = e.target.value as "SYSTEM_ADMIN" | "DEPT_HEAD" | "EMPLOYEE";
                setActiveRole(role);
                if (role !== "SYSTEM_ADMIN" && activeTab === "admin") setActiveTab("dashboard");
              }}>
                <option value="SYSTEM_ADMIN">시스템 관리자 (SYSTEM_ADMIN)</option>
                <option value="DEPT_HEAD">부서장 (DEPT_HEAD)</option>
                <option value="EMPLOYEE">일반 임직원 (EMPLOYEE)</option>
              </select>
            </div>
            <div className="control-chip">
              <span>접속망:</span>
              <select value={internalNetwork ? "IN" : "OUT"} onChange={(e) => setInternalNetwork(e.target.value === "IN")}>
                <option value="IN">사내망 / VPN</option>
                <option value="OUT">사외망 (ABAC 차단 테스트)</option>
              </select>
            </div>
          </div>
        </header>

        <main className="content-wrap">
          {activeTab === "dashboard" && <DashboardPage onNavigate={setActiveTab} />}
          {activeTab === "approval" && <ApprovalPage />}
          {activeTab === "mail" && <MailPage />}
          {activeTab === "board" && <BoardPage />}
          {activeTab === "admin" && <AdminPage />}
        </main>
      </div>
    </div>
  );
};

ReactDOM.createRoot(document.getElementById("root")!).render(
  <React.StrictMode>
    <GroupwareProvider>
      <PortalApp />
    </GroupwareProvider>
  </React.StrictMode>
);
