import React, { createContext, useContext, useState } from "react";

export type CompanyCode = "KR" | "CN" | "VN" | "ID";
export type SecurityLevel = "PUBLIC" | "INTERNAL" | "CONFIDENTIAL";

export interface ApprovalFormTemplate {
  formId: number;
  companyCode: CompanyCode | "ALL";
  formCode: string;
  formName: string;
  category: string;
  workflowType: "STANDARD" | "FAST_TRACK" | "CRITICAL";
  slaHours: number;
  minSecurityLevel: SecurityLevel;
  defaultLineRoles: string[];
}

export interface ApprovalStep {
  stepOrder: number;
  approverId: string;
  approverName: string;
  role: string;
  decisionStatus: "PENDING" | "APPROVED" | "REJECTED" | "DELEGATED" | "ARBITRARY_APPROVED";
  actedBy?: string;
  comment?: string;
  decidedAtUtc?: string;
}

export interface ApprovalDocument {
  docId: number;
  docNo: string;
  companyCode: CompanyCode;
  deptName: string;
  formName: string;
  drafterName: string;
  title: string;
  content: string;
  securityLevel: SecurityLevel;
  status: "IN_PROGRESS" | "APPROVED" | "REJECTED";
  currentStepOrder: number;
  steps: ApprovalStep[];
  createdAtUtc: string;
}

export interface BoardMaster {
  boardId: number;
  companyCode: CompanyCode | "ALL";
  boardCode: string;
  boardName: string;
  description: string;
  allowSecretComment: boolean;
  allowAttachment: boolean;
  trackReadReceipt: boolean;
}

export interface BoardComment {
  commentId: number;
  authorName: string;
  content: string;
  isSecret: boolean;
  createdAtUtc: string;
}

export interface BoardPost {
  postId: number;
  boardId: number;
  companyCode: CompanyCode | "ALL";
  authorName: string;
  title: string;
  content: string;
  securityLevel: SecurityLevel;
  isPinned: boolean;
  attachmentName?: string;
  readByUsers: string[];
  comments: BoardComment[];
  createdAtUtc: string;
}

export interface MailItem {
  mailId: string;
  folder: "INBOX" | "SENT";
  companyCode: CompanyCode;
  from: string;
  to: string;
  subject: string;
  body: string;
  receivedAtUtc: string;
  isRead: boolean;
}

interface GroupwareContextValue {
  activeCompany: CompanyCode;
  setActiveCompany: (c: CompanyCode) => void;
  activeRole: "SYSTEM_ADMIN" | "DEPT_HEAD" | "EMPLOYEE";
  setActiveRole: (r: "SYSTEM_ADMIN" | "DEPT_HEAD" | "EMPLOYEE") => void;
  internalNetwork: boolean;
  setInternalNetwork: (v: boolean) => void;
  userId: string;
  userName: string;
  signatureDataUrl: string | null;
  setSignatureDataUrl: (url: string | null) => void;
  formatUtcToLocal: (utcIso: string) => string;

  forms: ApprovalFormTemplate[];
  addApprovalForm: (f: Omit<ApprovalFormTemplate, "formId">) => void;
  documents: ApprovalDocument[];
  draftDocument: (d: Omit<ApprovalDocument, "docId" | "docNo" | "status" | "currentStepOrder" | "createdAtUtc">) => void;
  decideDocument: (docId: number, action: "APPROVE" | "REJECT" | "DELEGATE" | "ARBITRARY", comment: string) => void;

  boards: BoardMaster[];
  addBoard: (b: Omit<BoardMaster, "boardId">) => void;
  posts: BoardPost[];
  addPost: (p: Omit<BoardPost, "postId" | "readByUsers" | "comments" | "createdAtUtc">) => void;
  addComment: (postId: number, content: string, isSecret: boolean) => void;
  markPostRead: (postId: number) => void;

  mails: MailItem[];
  sendMail: (to: string, subject: string, body: string) => void;
}

const COMPANY_TZ: Record<CompanyCode, string> = {
  KR: "Asia/Seoul",
  CN: "Asia/Shanghai",
  VN: "Asia/Ho_Chi_Minh",
  ID: "Asia/Jakarta",
};

const GroupwareContext = createContext<GroupwareContextValue | null>(null);

export const GroupwareProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [activeCompany, setActiveCompany] = useState<CompanyCode>("KR");
  const [activeRole, setActiveRole] = useState<"SYSTEM_ADMIN" | "DEPT_HEAD" | "EMPLOYEE">("SYSTEM_ADMIN");
  const [internalNetwork, setInternalNetwork] = useState<boolean>(true);
  const [signatureDataUrl, setSignatureDataUrl] = useState<string | null>(null);

  const userId = "admin.kr";
  const userName = "김관리자 (해외사업팀장 · 베트남 법인장 겸직)";

  const [forms, setForms] = useState<ApprovalFormTemplate[]>([
    {
      formId: 1, companyCode: "ALL", formCode: "LEAVE_REQ", formName: "휴가 신청서",
      category: "인사", workflowType: "FAST_TRACK", slaHours: 12,
      minSecurityLevel: "INTERNAL", defaultLineRoles: ["DEPT_HEAD"],
    },
    {
      formId: 2, companyCode: "KR", formCode: "CAPEX_APPROVAL", formName: "설비투자 품의서",
      category: "재무/구매", workflowType: "CRITICAL", slaHours: 48,
      minSecurityLevel: "CONFIDENTIAL", defaultLineRoles: ["DEPT_HEAD", "ENTITY_HEAD"],
    },
    {
      formId: 3, companyCode: "VN", formCode: "VN_EXPENSE", formName: "베트남 법인 경비 지출결의서",
      category: "재무", workflowType: "STANDARD", slaHours: 24,
      minSecurityLevel: "INTERNAL", defaultLineRoles: ["DEPT_HEAD", "ENTITY_HEAD"],
    },
  ]);

  const [documents, setDocuments] = useState<ApprovalDocument[]>([
    {
      docId: 101, docNo: "KR-2026-00014", companyCode: "KR", deptName: "글로벌IT팀",
      formName: "설비투자 품의서", drafterName: "박지훈 대리",
      title: "본사-중국 법인 SD-WAN 전용선 장비 증설 품의",
      content: "중국 법인 로컬 Edge 노드 및 본사 게이트웨이 구간 지연 개선을 위한 SD-WAN 장비 도입 건입니다.",
      securityLevel: "CONFIDENTIAL", status: "IN_PROGRESS", currentStepOrder: 1,
      createdAtUtc: "2026-12-02T01:15:00Z",
      steps: [
        { stepOrder: 1, approverId: "admin.kr", approverName: "김관리자", role: "DEPT_HEAD", decisionStatus: "PENDING" },
        { stepOrder: 2, approverId: "ceo.kr", approverName: "이대표", role: "ENTITY_HEAD", decisionStatus: "PENDING" },
      ],
    },
    {
      docId: 102, docNo: "VN-2026-00008", companyCode: "VN", deptName: "베트남 생산관리팀",
      formName: "베트남 법인 경비 지출결의서", drafterName: "Nguyen Van A",
      title: "하노이 공장 안전장비 정기 교체 비용 승인 요청",
      content: "4분기 현장 작업자 안전장비 및 방진 마스크 교체 비용 지출 승인 요청드립니다.",
      securityLevel: "INTERNAL", status: "IN_PROGRESS", currentStepOrder: 1,
      createdAtUtc: "2026-12-02T02:00:00Z",
      steps: [
        { stepOrder: 1, approverId: "admin.kr", approverName: "김관리자 (겸직)", role: "ENTITY_HEAD", decisionStatus: "PENDING" },
      ],
    },
    {
      docId: 103, docNo: "KR-2026-00011", companyCode: "KR", deptName: "인사팀",
      formName: "휴가 신청서", drafterName: "최서연 과장",
      title: "연차 휴가 신청 (12/04 ~ 12/05)",
      content: "개인 사유로 2일간 연차 사용 신청합니다.",
      securityLevel: "INTERNAL", status: "APPROVED", currentStepOrder: 1,
      createdAtUtc: "2026-12-01T06:30:00Z",
      steps: [
        { stepOrder: 1, approverId: "admin.kr", approverName: "김관리자", role: "DEPT_HEAD", decisionStatus: "APPROVED", comment: "승인합니다.", decidedAtUtc: "2026-12-01T07:10:00Z" },
      ],
    },
  ]);

  const [boards, setBoards] = useState<BoardMaster[]>([
    {
      boardId: 1, companyCode: "ALL", boardCode: "NOTICE_ALL", boardName: "전사 공지사항",
      description: "한국 본사 및 전 해외 법인 공통 필독 공지",
      allowSecretComment: false, allowAttachment: true, trackReadReceipt: true,
    },
    {
      boardId: 2, companyCode: "KR", boardCode: "KR_GENERAL", boardName: "한국 본사 업무 공유",
      description: "한국 본사 임직원 전용 게시판 (타 법인 격리)",
      allowSecretComment: true, allowAttachment: true, trackReadReceipt: false,
    },
    {
      boardId: 3, companyCode: "VN", boardCode: "VN_NOTICE", boardName: "베트남 법인 공지/HR",
      description: "베트남 법인 전용 공지 및 인사 문의",
      allowSecretComment: true, allowAttachment: true, trackReadReceipt: true,
    },
    {
      boardId: 4, companyCode: "CN", boardCode: "CN_NOTICE", boardName: "중국 법인 로컬 공지",
      description: "중국 법인 전용 공지 (PIPL 준수)",
      allowSecretComment: true, allowAttachment: true, trackReadReceipt: true,
    },
  ]);

  const [posts, setPosts] = useState<BoardPost[]>([
    {
      postId: 1, boardId: 1, companyCode: "ALL", authorName: "보안관리팀",
      title: "[필독] 글로벌 그룹웨어 4계층 SSO(Keycloak) 및 대외비 다운로드 정책 안내",
      content: "사외망 접속 시 대외비(CONFIDENTIAL) 결재문서 및 첨부파일 다운로드가 자동 차단됩니다. 모든 감사 로그는 UTC 기준으로 중앙 저장됩니다.",
      securityLevel: "PUBLIC", isPinned: true, attachmentName: "Global_Security_Policy_v2.pdf",
      readByUsers: ["admin.kr"], comments: [], createdAtUtc: "2026-12-01T00:30:00Z",
    },
    {
      postId: 2, boardId: 2, companyCode: "KR", authorName: "경영지원팀",
      title: "2026년 12월 한국 본사 ERP 조직도 자동 동기화 일정",
      content: "매 10분마다 ERP 인사 마스터(SSOT)에서 입·퇴사 및 겸직 정보가 Keycloak과 그룹웨어에 자동 반영됩니다.",
      securityLevel: "INTERNAL", isPinned: false, readByUsers: [],
      comments: [
        { commentId: 1, authorName: "박지훈 대리", content: "겸직 발령도 자동으로 반영되나요?", isSecret: false, createdAtUtc: "2026-12-02T01:40:00Z" },
      ],
      createdAtUtc: "2026-12-02T01:00:00Z",
    },
    {
      postId: 3, boardId: 3, companyCode: "VN", authorName: "VN HR Team",
      title: "[VN] 2026년 하노이 법인 연말 정산 서류 제출 안내",
      content: "베트남 현지 민감 인사정보는 현지 분리 스키마(pii_vn_local)에만 보관됩니다.",
      securityLevel: "INTERNAL", isPinned: true, readByUsers: [], comments: [],
      createdAtUtc: "2026-12-02T02:15:00Z",
    },
  ]);

  const [mails, setMails] = useState<MailItem[]>([
    {
      mailId: "m-1", folder: "INBOX", companyCode: "KR",
      from: "approval-bot@company.local", to: "admin.kr@company.local",
      subject: "[결재 요청] 본사-중국 법인 SD-WAN 전용선 장비 증설 품의",
      body: "박지훈 대리님이 상신한 대외비 결재 문서(KR-2026-00014)가 결재 대기 중입니다. 사내망 환경에서 검토해 주세요.",
      receivedAtUtc: "2026-12-02T01:16:00Z", isRead: false,
    },
    {
      mailId: "m-2", folder: "INBOX", companyCode: "VN",
      from: "hr-sync@company.local", to: "admin.kr@company.local",
      subject: "[ERP-SSOT] 베트남 법인 신규 입사자 3명 M365 계정 자동 프로비저닝 완료",
      body: "Keycloak SAML 2.0 및 Microsoft 365 계정이 자동 생성되었습니다.",
      receivedAtUtc: "2026-12-02T00:45:00Z", isRead: true,
    },
  ]);

  const formatUtcToLocal = (utcIso: string) =>
    new Intl.DateTimeFormat("ko-KR", {
      timeZone: COMPANY_TZ[activeCompany],
      year: "numeric", month: "2-digit", day: "2-digit",
      hour: "2-digit", minute: "2-digit",
    }).format(new Date(utcIso));

  const addApprovalForm = (f: Omit<ApprovalFormTemplate, "formId">) => {
    setForms((prev) => [...prev, { ...f, formId: Date.now() }]);
  };

  const draftDocument = (d: Omit<ApprovalDocument, "docId" | "docNo" | "status" | "currentStepOrder" | "createdAtUtc">) => {
    const id = Date.now();
    const docNo = `${d.companyCode}-2026-${String(documents.length + 15).padStart(5, "0")}`;
    setDocuments((prev) => [
      { ...d, docId: id, docNo, status: "IN_PROGRESS", currentStepOrder: 1, createdAtUtc: new Date().toISOString() },
      ...prev,
    ]);
  };

  const decideDocument = (docId: number, action: "APPROVE" | "REJECT" | "DELEGATE" | "ARBITRARY", comment: string) => {
    setDocuments((prev) =>
      prev.map((doc) => {
        if (doc.docId !== docId) return doc;
        const now = new Date().toISOString();
        const updatedSteps = doc.steps.map((s) => {
          if (s.stepOrder !== doc.currentStepOrder) return s;
          const decisionStatus =
            action === "REJECT" ? "REJECTED" :
            action === "DELEGATE" ? "DELEGATED" :
            action === "ARBITRARY" ? "ARBITRARY_APPROVED" : "APPROVED";
          return { ...s, decisionStatus, actedBy: userId, comment: comment || "처리 완료", decidedAtUtc: now } as ApprovalStep;
        });

        let nextStatus: ApprovalDocument["status"] = doc.status;
        let nextOrder = doc.currentStepOrder;
        if (action === "REJECT") {
          nextStatus = "REJECTED";
        } else if (action === "ARBITRARY" || doc.currentStepOrder >= doc.steps.length) {
          nextStatus = "APPROVED";
        } else {
          nextOrder = doc.currentStepOrder + 1;
        }
        return { ...doc, status: nextStatus, currentStepOrder: nextOrder, steps: updatedSteps };
      })
    );
  };

  const addBoard = (b: Omit<BoardMaster, "boardId">) => {
    setBoards((prev) => [...prev, { ...b, boardId: Date.now() }]);
  };

  const addPost = (p: Omit<BoardPost, "postId" | "readByUsers" | "comments" | "createdAtUtc">) => {
    setPosts((prev) => [
      { ...p, postId: Date.now(), readByUsers: [userId], comments: [], createdAtUtc: new Date().toISOString() },
      ...prev,
    ]);
  };

  const addComment = (postId: number, content: string, isSecret: boolean) => {
    setPosts((prev) =>
      prev.map((post) =>
        post.postId === postId
          ? {
              ...post,
              comments: [
                ...post.comments,
                { commentId: Date.now(), authorName: userName, content, isSecret, createdAtUtc: new Date().toISOString() },
              ],
            }
          : post
      )
    );
  };

  const markPostRead = (postId: number) => {
    setPosts((prev) =>
      prev.map((p) =>
        p.postId === postId && !p.readByUsers.includes(userId)
          ? { ...p, readByUsers: [...p.readByUsers, userId] }
          : p
      )
    );
  };

  const sendMail = (to: string, subject: string, body: string) => {
    setMails((prev) => [
      {
        mailId: "m-" + Date.now(), folder: "SENT", companyCode: activeCompany,
        from: `${userId}@company.local`, to, subject, body,
        receivedAtUtc: new Date().toISOString(), isRead: true,
      },
      ...prev,
    ]);
  };

  return (
    <GroupwareContext.Provider value={{
      activeCompany, setActiveCompany, activeRole, setActiveRole,
      internalNetwork, setInternalNetwork, userId, userName,
      signatureDataUrl, setSignatureDataUrl, formatUtcToLocal,
      forms, addApprovalForm, documents, draftDocument, decideDocument,
      boards, addBoard, posts, addPost, addComment, markPostRead,
      mails, sendMail,
    }}>
      {children}
    </GroupwareContext.Provider>
  );
};

export const useGroupware = () => {
  const ctx = useContext(GroupwareContext);
  if (!ctx) throw new Error("GroupwareProvider 내부에서 사용해야 합니다.");
  return ctx;
};
