import React from "react";
import { useGroupware } from "../context/GroupwareContext";

interface Props { onNavigate: (tab: string) => void; }

/** [포털 메인 대시보드] — 활성 법인(company_code) 기준으로 모든 KPI·문서·공지를 실시간 격리 표시 */
export const DashboardPage: React.FC<Props> = ({ onNavigate }) => {
  const { activeCompany, activeRole, internalNetwork, documents, approvalCounts, posts, mails, formatUtcToLocal } = useGroupware();

  // 서버가 내려주는 문서는 본인이 관여한 문서뿐이다 (기안·결재·합의·참조)
  const companyDocs = documents.filter((d) => d.companyCode === activeCompany);
  const companyPosts = posts.filter((p) => p.companyCode === "ALL" || p.companyCode === activeCompany);
  const unreadMails = mails.filter((m) => m.folder === "INBOX" && !m.isRead);

  return (
    <div>
      <div className="grid-4">
        <div className="card" style={{ cursor: "pointer" }} onClick={() => onNavigate("approval")}>
          <div className="kpi-label">결재 대기 문서 ({activeCompany})</div>
          <div className="kpi-value" style={{ color: "#2563eb" }}>{approvalCounts.todo}건</div>
          <div className="kpi-sub">결재 예정 {approvalCounts.upcoming}건 · 안 읽은 참조 {approvalCounts.referenceUnread}건</div>
        </div>
        <div className="card" style={{ cursor: "pointer" }} onClick={() => onNavigate("mail")}>
          <div className="kpi-label">안 읽은 메일 (M365 / Mailpit)</div>
          <div className="kpi-value">{unreadMails.length}통</div>
          <div className="kpi-sub">Keycloak SAML 2.0 SSO 연동</div>
        </div>
        <div className="card" style={{ cursor: "pointer" }} onClick={() => onNavigate("board")}>
          <div className="kpi-label">법인 공지 · 게시글</div>
          <div className="kpi-value">{companyPosts.length}건</div>
          <div className="kpi-sub">전사(ALL) + {activeCompany} 법인 격리</div>
        </div>
        <div className="card">
          <div className="kpi-label">보안 · 권한 세션 상태</div>
          <div style={{ marginTop: 8, display: "flex", gap: 6, flexWrap: "wrap" }}>
            <span className="badge badge-blue">{activeRole}</span>
            <span className={`badge ${internalNetwork ? "badge-green" : "badge-red"}`}>
              {internalNetwork ? "사내망/VPN" : "사외망 (대외비 차단)"}
            </span>
          </div>
          <div className="kpi-sub">4계층 RLS + ABAC 활성화</div>
        </div>
      </div>

      <div className="grid-2">
        <div className="card">
          <div className="card-header">
            <span className="card-title">내 최근 전자결재 ({activeCompany} 법인)</span>
            <button className="btn btn-sm" onClick={() => onNavigate("approval")}>전체 보기</button>
          </div>
          {companyDocs.length === 0 ? (
            <p style={{ color: "#64748b" }}>현재 선택된 {activeCompany} 법인의 결재 문서가 없습니다.</p>
          ) : (
            <table className="table">
              <thead>
                <tr><th>문서번호</th><th>제목</th><th>보안</th><th>상태</th></tr>
              </thead>
              <tbody>
                {companyDocs.slice(0, 5).map((d) => (
                  <tr key={d.docId}>
                    <td>{d.docNo}</td>
                    <td>{d.title}</td>
                    <td><span className={`badge ${d.securityLevel === "CONFIDENTIAL" ? "badge-red" : "badge-slate"}`}>{d.securityLevel}</span></td>
                    <td>
                      <span className={`badge ${d.status === "APPROVED" ? "badge-green" : d.status === "REJECTED" ? "badge-red" : "badge-amber"}`}>
                        {d.status === "IN_PROGRESS" ? "진행중" : d.status === "APPROVED" ? "승인완료" : "반려"}
                      </span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>

        <div className="card">
          <div className="card-header">
            <span className="card-title">최근 공지 · 게시판 ({activeCompany} 법인)</span>
            <button className="btn btn-sm" onClick={() => onNavigate("board")}>전체 보기</button>
          </div>
          <table className="table">
            <thead>
              <tr><th>구분</th><th>제목</th><th>작성시각 ({activeCompany} 현지)</th></tr>
            </thead>
            <tbody>
              {companyPosts.slice(0, 5).map((p) => (
                <tr key={p.postId}>
                  <td><span className="badge badge-blue">{p.companyCode}</span></td>
                  <td>{p.isPinned ? "📌 " : ""}{p.title}</td>
                  <td style={{ whiteSpace: "nowrap", color: "#64748b" }}>{formatUtcToLocal(p.createdAtUtc)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};
