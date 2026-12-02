import React from "react";
import ReactDOM from "react-dom/client";
import { AuthProvider, useAuth } from "./context/AuthContext";
import { ApprovalPage } from "./pages/ApprovalPage";
import { BoardPage } from "./pages/BoardPage";
import { MailPage } from "./pages/MailPage";

const PortalShell: React.FC = () => {
  const { session, activeCompany, setActiveCompany } = useAuth();
  return (
    <div style={{ fontFamily: "sans-serif", padding: "20px", maxWidth: "960px", margin: "0 auto" }}>
      <header style={{ display: "flex", justifyContent: "space-between", borderBottom: "1px solid #e2e8f0", paddingBottom: "12px" }}>
        <strong>Global Enterprise Groupware Portal (v2)</strong>
        <div>
          <span>{session.fullName} | 활성 법인: </span>
          <select value={activeCompany} onChange={(e) => setActiveCompany(e.target.value)}>
            {session.allowedCompanies.map((c) => <option key={c} value={c}>{c}</option>)}
          </select>
        </div>
      </header>
      <main style={{ display: "grid", gap: "24px", marginTop: "20px" }}>
        <ApprovalPage />
        <BoardPage />
        <MailPage />
      </main>
    </div>
  );
};

ReactDOM.createRoot(document.getElementById("root")!).render(
  <React.StrictMode>
    <AuthProvider>
      <PortalShell />
    </AuthProvider>
  </React.StrictMode>
);
