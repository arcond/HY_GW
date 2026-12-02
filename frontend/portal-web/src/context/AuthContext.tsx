import React, { createContext, useContext, useState } from "react";

export interface UserSession {
  userId: string;
  fullName: string;
  allowedCompanies: string[];
  roles: string[];
  preferredTimezone: string;
}

interface AuthContextValue {
  session: UserSession;
  activeCompany: string;
  setActiveCompany: (code: string) => void;
  formatUtcToLocal: (utcIso: string) => string;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export const AuthProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [session] = useState<UserSession>({
    userId: "admin.kr",
    fullName: "김관리자 (겸직 가능)",
    allowedCompanies: ["KR", "CN", "VN", "ID"],
    roles: ["EMPLOYEE", "DEPT_HEAD", "SYSTEM_ADMIN"],
    preferredTimezone: Intl.DateTimeFormat().resolvedOptions().timeZone || "Asia/Seoul",
  });
  const [activeCompany, setActiveCompany] = useState<string>(session.allowedCompanies[0]);

  const formatUtcToLocal = (utcIso: string) =>
    new Intl.DateTimeFormat("ko-KR", {
      timeZone: session.preferredTimezone,
      dateStyle: "medium",
      timeStyle: "short",
    }).format(new Date(utcIso));

  return (
    <AuthContext.Provider value={{ session, activeCompany, setActiveCompany, formatUtcToLocal }}>
      {children}
    </AuthContext.Provider>
  );
};

export const useAuth = () => {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error("AuthProvider 내부에서 사용해야 합니다.");
  return ctx;
};
