import React, { createContext, useCallback, useContext, useEffect, useState } from "react";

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
  readCount?: number;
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
  backendConnected: boolean;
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
  addApprovalForm: (f: Omit<ApprovalFormTemplate, "formId">) => Promise<void>;
  documents: ApprovalDocument[];
  draftDocument: (d: Omit<ApprovalDocument, "docId" | "docNo" | "status" | "currentStepOrder" | "createdAtUtc"> & { formId?: number }) => Promise<void>;
  decideDocument: (docId: number, action: "APPROVE" | "REJECT" | "DELEGATE" | "ARBITRARY", comment: string) => Promise<void>;
  downloadApprovalPdf: (docId: number, docNo: string) => Promise<void>;

  boards: BoardMaster[];
  addBoard: (b: Omit<BoardMaster, "boardId">) => Promise<void>;
  posts: BoardPost[];
  loadBoardPosts: (boardId: number) => Promise<void>;
  addPost: (p: Omit<BoardPost, "postId" | "readByUsers" | "comments" | "createdAtUtc">) => Promise<void>;
  addComment: (postId: number, content: string, isSecret: boolean) => Promise<void>;
  markPostRead: (postId: number) => Promise<void>;

  mails: MailItem[];
  sendMail: (to: string, subject: string, body: string) => Promise<void>;
}

const COMPANY_TZ: Record<CompanyCode, string> = {
  KR: "Asia/Seoul",
  CN: "Asia/Shanghai",
  VN: "Asia/Ho_Chi_Minh",
  ID: "Asia/Jakarta",
};

const GroupwareContext = createContext<GroupwareContextValue | null>(null);

export const GroupwareProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [backendConnected, setBackendConnected] = useState(false);
  const [activeCompany, setActiveCompany] = useState<CompanyCode>("KR");
  const [activeRole, setActiveRole] = useState<"SYSTEM_ADMIN" | "DEPT_HEAD" | "EMPLOYEE">("SYSTEM_ADMIN");
  const [internalNetwork, setInternalNetwork] = useState<boolean>(true);
  const [signatureDataUrl, setSignatureDataUrlState] = useState<string | null>(null);

  const userId = "admin.kr";
  const userName = "김관리자 (겸직 가능)";

  const [forms, setForms] = useState<ApprovalFormTemplate[]>([]);
  const [documents, setDocuments] = useState<ApprovalDocument[]>([]);
  const [boards, setBoards] = useState<BoardMaster[]>([]);
  const [posts, setPosts] = useState<BoardPost[]>([]);
  const [mails, setMails] = useState<MailItem[]>([]);

  const authHeaders = useCallback((): HeadersInit => ({
    "Content-Type": "application/json",
    "X-Auth-User-Id": userId,
    "X-Auth-Erp-EmpNo": "ERP-2020001",
    "X-Active-Company": activeCompany,
    "X-Allowed-Companies": "KR,CN,VN,ID",
    "X-Active-Dept-Id": `DEPT-${activeCompany}-IT`,
    "X-User-Roles": activeRole === "SYSTEM_ADMIN" ? "EMPLOYEE,DEPT_HEAD,SYSTEM_ADMIN" : activeRole,
    "X-Employment-Type": "REGULAR",
    "X-Internal-Network": String(internalNetwork),
  }), [activeCompany, activeRole, internalNetwork]);

  const api = useCallback(async <T,>(path: string, init: RequestInit = {}): Promise<T> => {
    const res = await fetch(`/bff/v1${path}`, {
      ...init,
      headers: { ...authHeaders(), ...(init.headers || {}) },
    });
    if (!res.ok) {
      const msg = await res.text();
      throw new Error(msg || `HTTP ${res.status}`);
    }
    return res.json() as Promise<T>;
  }, [authHeaders]);

  const refreshAll = useCallback(async () => {
    try {
      await api("/health");
      setBackendConnected(true);

      const [formRows, docRows, boardRows, mailRows, sigRow] = await Promise.all([
        api<Record<string, unknown>[]>("/approvals/forms"),
        api<Record<string, unknown>[]>("/approvals/documents"),
        api<Record<string, unknown>[]>("/boards"),
        api<Record<string, unknown>[]>("/mail/inbox"),
        api<Record<string, unknown>>("/approvals/signatures/me"),
      ]);

      setForms(formRows.map((r) => ({
        formId: Number(r.form_id),
        companyCode: String(r.company_code) as CompanyCode | "ALL",
        formCode: String(r.form_code),
        formName: String(r.form_name),
        category: "공통",
        workflowType: (String(r.workflow_type) as "STANDARD" | "FAST_TRACK" | "CRITICAL") || "STANDARD",
        slaHours: 24,
        minSecurityLevel: (String(r.min_security_level) as SecurityLevel) || "INTERNAL",
        defaultLineRoles: ["DEPT_HEAD", "ENTITY_HEAD"],
      })));

      setDocuments(docRows.map((d) => {
        let contentText = "";
        try {
          const parsed = JSON.parse(String(d.payload_json || "{}"));
          contentText = parsed.content || String(d.payload_json || "");
        } catch { contentText = String(d.payload_json || ""); }
        const rawSteps = (Array.isArray(d.steps) ? d.steps : []) as Record<string, unknown>[];
        return {
          docId: Number(d.doc_id),
          docNo: String(d.doc_no),
          companyCode: String(d.company_code) as CompanyCode,
          deptName: String(d.dept_id),
          formName: String(d.form_name),
          drafterName: String(d.drafter_user_id),
          title: String(d.title),
          content: contentText,
          securityLevel: String(d.security_level) as SecurityLevel,
          status: String(d.status) as ApprovalDocument["status"],
          currentStepOrder: Number(d.current_step_order),
          createdAtUtc: String(d.created_at_utc),
          steps: rawSteps.map((s) => ({
            stepOrder: Number(s.step_order),
            approverId: String(s.approver_user_id),
            approverName: String(s.approver_user_id),
            role: String(s.step_type),
            decisionStatus: String(s.decision_status) as ApprovalStep["decisionStatus"],
            actedBy: s.acted_by_user_id ? String(s.acted_by_user_id) : undefined,
            comment: s.comment ? String(s.comment) : undefined,
            decidedAtUtc: s.decided_at_utc ? String(s.decided_at_utc) : undefined,
          })),
        };
      }));

      const mappedBoards: BoardMaster[] = boardRows.map((b) => ({
        boardId: Number(b.board_id),
        companyCode: String(b.company_code) as CompanyCode | "ALL",
        boardCode: String(b.board_code),
        boardName: String(b.board_name),
        description: String(b.description || ""),
        allowSecretComment: Boolean(b.allow_secret_comment),
        allowAttachment: Boolean(b.allow_attachment),
        trackReadReceipt: Boolean(b.track_read_receipt),
      }));
      setBoards(mappedBoards);

      if (mappedBoards.length > 0) {
        const postRows = await api<Record<string, unknown>[]>(`/boards/${mappedBoards[0].boardId}/posts`);
        setPosts(mapPosts(postRows));
      }

      setMails(mailRows.map((m) => {
        const fromObj = (m.From as Record<string, string>) || {};
        const toArr = (Array.isArray(m.To) ? m.To : []) as Record<string, string>[];
        return {
          mailId: String(m.ID || Date.now()),
          folder: "INBOX",
          companyCode: activeCompany,
          from: fromObj.Address || "noreply@company.local",
          to: toArr[0]?.Address || "admin.kr@company.local",
          subject: String(m.Subject || "(제목 없음)"),
          body: String(m.Snippet || "Mailpit (:8025)에서 전체 본문을 확인할 수 있습니다."),
          receivedAtUtc: String(m.Created || new Date().toISOString()),
          isRead: Boolean(m.Read),
        };
      }));

      if (sigRow && typeof sigRow.image_base64 === "string") {
        setSignatureDataUrlState(sigRow.image_base64);
      }
    } catch {
      setBackendConnected(false);
    }
  }, [api, activeCompany]);

  useEffect(() => { void refreshAll(); }, [refreshAll]);

  const mapPosts = (rows: Record<string, unknown>[]): BoardPost[] =>
    rows.map((p) => {
      const rawComments = (Array.isArray(p.comments) ? p.comments : []) as Record<string, unknown>[];
      return {
        postId: Number(p.post_id),
        boardId: Number(p.board_id),
        companyCode: String(p.company_code) as CompanyCode | "ALL",
        authorName: String(p.author_user_id),
        title: String(p.title),
        content: String(p.content_html || ""),
        securityLevel: String(p.security_level) as SecurityLevel,
        isPinned: Boolean(p.is_pinned),
        readByUsers: [],
        readCount: Number(p.readCount || 0),
        createdAtUtc: String(p.created_at_utc),
        comments: rawComments.map((c) => ({
          commentId: Number(c.comment_id),
          authorName: String(c.author_user_id),
          content: String(c.content),
          isSecret: Boolean(c.is_secret),
          createdAtUtc: String(c.created_at_utc),
        })),
      };
    });

  const formatUtcToLocal = (utcIso: string) => {
    try {
      return new Intl.DateTimeFormat("ko-KR", {
        timeZone: COMPANY_TZ[activeCompany],
        year: "numeric", month: "2-digit", day: "2-digit",
        hour: "2-digit", minute: "2-digit",
      }).format(new Date(utcIso));
    } catch { return utcIso; }
  };

  const setSignatureDataUrl = (url: string | null) => {
    setSignatureDataUrlState(url);
    if (url) {
      void api("/approvals/signatures", { method: "POST", body: JSON.stringify({ imageBase64: url }) });
    }
  };

  const addApprovalForm = async (f: Omit<ApprovalFormTemplate, "formId">) => {
    await api("/admin/approval-forms", { method: "POST", body: JSON.stringify(f) });
    await refreshAll();
  };

  const draftDocument = async (d: Omit<ApprovalDocument, "docId" | "docNo" | "status" | "currentStepOrder" | "createdAtUtc"> & { formId?: number }) => {
    await api("/approvals/documents", {
      method: "POST",
      body: JSON.stringify({
        formId: d.formId ?? forms[0]?.formId ?? 1,
        title: d.title,
        content: d.content,
        securityLevel: d.securityLevel,
      }),
    });
    await refreshAll();
  };

  const decideDocument = async (docId: number, action: "APPROVE" | "REJECT" | "DELEGATE" | "ARBITRARY", comment: string) => {
    await api(`/approvals/documents/${docId}/decision`, {
      method: "POST",
      body: JSON.stringify({ decisionType: action, comment }),
    });
    await refreshAll();
  };

  const downloadApprovalPdf = async (docId: number, docNo: string) => {
    const res = await fetch(`/bff/v1/approvals/documents/${docId}/pdf`, { headers: authHeaders() });
    if (!res.ok) {
      alert(`[서버 ABAC 차단 (${res.status})] 사외망 또는 권한 부족으로 PDF 다운로드가 거부되었습니다.`);
      return;
    }
    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `${docNo}.pdf`;
    a.click();
    URL.revokeObjectURL(url);
  };

  const addBoard = async (b: Omit<BoardMaster, "boardId">) => {
    await api("/admin/boards", { method: "POST", body: JSON.stringify(b) });
    await refreshAll();
  };

  const loadBoardPosts = async (boardId: number) => {
    const rows = await api<Record<string, unknown>[]>(`/boards/${boardId}/posts`);
    setPosts(mapPosts(rows));
  };

  const addPost = async (p: Omit<BoardPost, "postId" | "readByUsers" | "comments" | "createdAtUtc">) => {
    await api(`/boards/${p.boardId}/posts`, { method: "POST", body: JSON.stringify(p) });
    await loadBoardPosts(p.boardId);
  };

  const addComment = async (postId: number, content: string, isSecret: boolean) => {
    await api(`/boards/posts/${postId}/comments`, { method: "POST", body: JSON.stringify({ content, isSecret }) });
    const target = posts.find((p) => p.postId === postId);
    if (target) await loadBoardPosts(target.boardId);
  };

  const markPostRead = async (postId: number) => {
    await api(`/boards/posts/${postId}/read`, { method: "POST" });
  };

  const sendMail = async (to: string, subject: string, body: string) => {
    await api("/mail/send", { method: "POST", body: JSON.stringify({ to, subject, body }) });
    await refreshAll();
  };

  return (
    <GroupwareContext.Provider value={{
      backendConnected, activeCompany, setActiveCompany, activeRole, setActiveRole,
      internalNetwork, setInternalNetwork, userId, userName,
      signatureDataUrl, setSignatureDataUrl, formatUtcToLocal,
      forms, addApprovalForm, documents, draftDocument, decideDocument, downloadApprovalPdf,
      boards, addBoard, posts, loadBoardPosts, addPost, addComment, markPostRead,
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
