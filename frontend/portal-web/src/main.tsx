import React, { useState } from "react";
import ReactDOM from "react-dom/client";
import "./styles/portal.css";
import { CompanyCode, GroupwareProvider, useGroupware } from "./context/GroupwareContext";
import { DashboardPage } from "./pages/DashboardPage";
import { ApprovalPage } from "./pages/ApprovalPage";
import { BoardPage } from "./pages/BoardPage";
import { MailPage } from "./pages/MailPage";
import { AdminPage } from "./pages/AdminPage";
import { OrgChartDialog } from "./components/OrgChartDialog";

const COMPANY_LABELS: Record<string, string> = {
  KR: "한국 본사 (KR)",
  VN: "베트남 법인 (VN)",
  CN: "중국 법인 (CN)",
  ID: "인도네시아 법인 (ID)",
};

const PortalApp: React.FC = () => {
  const {
    backendConnected,
    activeCompany, setActiveCompany, allowedCompanies,
    activeRole, internalNetwork, userId, logout,
    approvalCounts, mails,
  } = useGroupware();

  const [activeTab, setActiveTab] = useState<string>("dashboard");
  const [orgOpen, setOrgOpen] = useState(false);

  // 내 차례인 결재·합의 건수 (서버 문서함 기준)
  const pendingCount = approvalCounts.todo;
  const unreadMailCount = mails.filter((m) => m.folder === "INBOX" && !m.isRead).length;

  const pageTitles: Record<string, string> = {
    dashboard: "통합 대시보드",
    approval: "전자결재",
    mail: "이메일 (Microsoft 365 / Mailpit)",
    board: "게시판",
    "admin-forms": "관리자: 결재양식 관리",
    "admin-boards": "관리자: 게시판 관리",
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
              <button className={`nav-btn ${activeTab === "admin-forms" ? "active" : ""}`} onClick={() => setActiveTab("admin-forms")}>
                <span>결재양식 관리</span>
              </button>
              <button className={`nav-btn ${activeTab === "admin-boards" ? "active" : ""}`} onClick={() => setActiveTab("admin-boards")}>
                <span>게시판 관리</span>
              </button>
            </>
          )}
        </nav>
        <div className="sidebar-org">
          <button className="nav-btn" onClick={() => setOrgOpen(true)}><span>조직도</span></button>
        </div>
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
              {/* 서버가 확인한 겸직 법인만 선택 가능 (서버에서도 다시 검증) */}
              <select value={activeCompany} onChange={(e) => {
                setActiveCompany(e.target.value as CompanyCode);
                if (activeTab.startsWith("admin")) setActiveTab("dashboard");
              }}>
                {(allowedCompanies.length > 0 ? allowedCompanies : [activeCompany]).map((c) => (
                  <option key={c} value={c}>{COMPANY_LABELS[c] ?? c}</option>
                ))}
              </select>
            </div>
            <div className="control-chip">
              <span>{userId || "로그인 확인 중"}</span>
              <span className="badge badge-blue">{activeRole}</span>
            </div>
            <div className="control-chip">
              <span>접속망:</span>
              <span className={`badge ${internalNetwork ? "badge-green" : "badge-red"}`}>
                {internalNetwork ? "사내망 / VPN" : "사외망"}
              </span>
            </div>
            <button className="btn" onClick={() => { void logout(); }}>로그아웃</button>
          </div>
        </header>

        <main className="content-wrap">
          {activeTab === "dashboard" && <DashboardPage onNavigate={setActiveTab} />}
          {activeTab === "approval" && <ApprovalPage />}
          {activeTab === "mail" && <MailPage />}
          {activeTab === "board" && <BoardPage />}
          {activeTab === "admin-forms" && <AdminPage section="forms" />}
          {activeTab === "admin-boards" && <AdminPage section="boards" />}
        </main>
      </div>
      {orgOpen && <OrgChartDialog onClose={() => setOrgOpen(false)} />}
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
