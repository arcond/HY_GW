import React from "react";
import { useAuth } from "../context/AuthContext";

export const MailPage: React.FC = () => {
  const { activeCompany } = useAuth();
  return (
    <section>
      <h2>이메일 ({activeCompany} 법인 — Mailpit 개발 / M365 Graph 상용 어댑터)</h2>
      <p>개발 환경 메일함 확인: http://localhost:8025 (Mailpit)</p>
    </section>
  );
};
