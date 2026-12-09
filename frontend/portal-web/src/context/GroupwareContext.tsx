import React, { createContext, useCallback, useContext, useEffect, useState } from "react";
import { BASE, LOGIN_URL } from "../api/bffClient";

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
  /** 양식 기본 결재선: 단계마다 역할(DEPT_HEAD 등) 또는 특정인(userId) */
  defaultSteps: TemplateStep[];
  /** 양식 선택 창 트리 순서 (분류 sort_order) */
  categorySort: number;
  /** 보존연한(년), 없으면 null */
  retentionYears: number | null;
  /** 구조화 입력 항목. 비어 있으면 자유 양식(본문 입력) */
  fields: FormFieldDef[];
  /** 양식 아래 안내문 */
  notes: string[];
  /** 결재 뒤 합의(예: 부서장 결재 → 총무팀 합의)를 허용하는 양식 */
  allowTrailingAgreement?: boolean;
  /** S02: 1 = 평면 항목, 2 = layout·permissions 포함 */
  schemaVersion?: number;
  layout?: FormLayout;
  /** 단계별 항목 권한 (서버가 다시 강제한다. 화면은 잠금·숨김 표시용) */
  permissions?: FormPermission[];
  /** 새 문서에 쓰이는 게시 버전 */
  currentVersionId?: number | null;
}

/** 구조화 양식 항목 정의 (서버 schema_json.fields 와 같은 모양, 서버가 같은 규칙으로 다시 검증한다) */
export interface FormFieldDef {
  key: string;
  label: string;
  /** number·date·user·dept·file·app_lookup·label 은 S02(schemaVersion 2) 추가 형식 */
  type: "text" | "textarea" | "select" | "dateRange" | "richtext" | "grid" | "cascade"
    | "number" | "date" | "user" | "dept" | "file" | "app_lookup" | "label";
  required?: boolean;
  /** 연속된 inline 항목은 가로 표 한 줄로 */
  inline?: boolean;
  placeholder?: string;
  /** 입력 도움말. label 형식은 이 글을 그대로 보여 준다 */
  help?: string;
  /** grid 행: v1 은 행 이름 목록, v2 는 행 수 */
  rows?: string[] | number;
  /** grid 열: v1 은 열 이름, v2 는 열 객체 */
  columns?: (string | GridColumn)[];
  levels?: string[];
  tree?: CascadeNode[];
  options?: string[];
  countDays?: boolean;
  halfDayField?: string;
  halfDayOptions?: string[];
  min?: number;
  max?: number;
  lookup?: { source: string; multiple?: boolean; filter?: Record<string, string | number | boolean>; copyFields?: Record<string, string> };
  file?: { maxFiles?: number };
}
export interface GridColumn { key: string; label: string; type?: "text" | "number" | "date" | "select"; options?: string[] }
export interface CascadeNode { label: string; children?: CascadeNode[] }
/** 조회 항목(user·dept·app_lookup) 값: 서버가 id 로 다시 조회해 display 를 채운다 */
export interface FieldRef { id: string; display?: string; source?: string }
/**
 * 값: 글/선택은 문자열, 기간은 {from,to,days}, 연결 목록은 고른 라벨 배열, 표는 {행번호:{열번호:글}},
 * 숫자는 number, 조회 항목은 FieldRef(여럿이면 배열), 파일은 이 문서 첨부 번호 배열
 */
export type FormFieldValues = Record<string, string | number | string[] | number[] | FieldRef | FieldRef[]
  | { from?: string; to?: string; days?: number } | Record<string, Record<string, string>>>;
/** 종이 양식 배치 (schemaVersion 2). 없으면 항목 순서대로 한 줄씩 */
export interface FormLayout {
  paper?: "A4" | "A4_LANDSCAPE";
  header?: { title?: string; showApprovalBox?: boolean; showDocNo?: boolean };
  sections?: { title?: string; columns?: number; rows: { field: string; span?: number }[][] }[];
}
export interface FormPermission { stage: string; role?: string; fields: string[]; access: "editable" | "readonly" | "hidden" }
export interface FormCategory { categoryCode: string; categoryName: string; sortOrder: number }
/** 관리자가 보내는 양식 설계: schema 는 서버 schema_json 모양, categoryCode 는 분류 코드 */
export interface FormDesignPayload {
  schema?: { schemaVersion?: number; retentionYears?: number; notes?: string[]; fields: FormFieldDef[]; layout?: FormLayout; permissions?: FormPermission[] };
  categoryCode?: string;
}
/** 양식 버전 (관리자). DRAFT → PUBLISHED → RETIRED, isCurrent 가 새 문서에 쓰이는 버전 */
export interface FormVersion {
  versionId: number; versionNo: number; status: "DRAFT" | "PUBLISHED" | "RETIRED";
  createdBy: string; createdAtUtc: string; publishedAtUtc: string | null; isCurrent: boolean; schemaJson: string;
  /** S04: 버전이 만들어진 경로 (직접 설계 / v1→v2 자동 변환 / 구 HTML 가져오기)와 가져온 파일 이름 */
  origin: "MANUAL" | "V1_UPGRADE" | "HTML_IMPORT"; sourceFileName: string | null;
}

/** S04 관리자 양식 목록 한 줄: 사용 중지 양식도 포함, 현재·초안 버전과 마지막 수정 정보 */
export interface AdminFormRow extends ApprovalFormTemplate {
  active: boolean; categoryCode: string;
  currentVersionNo: number | null; draftVersionId: number | null; draftVersionNo: number | null;
  /** 현재 게시 버전의 정의 형식 (1 또는 2). 게시 버전이 없으면 null */
  currentSchemaVersion: number | null;
  updatedBy: string; updatedAtUtc: string | null; docCount: number;
}
/** 구 양식 HTML 가져오기 결과 (파일마다). error 가 있으면 그 파일은 만들지 않았다 */
export interface FormImportReport {
  fileName: string; formName?: string; fieldCount?: number; warnings: string[];
  formId?: number; formCode?: string; versionId?: number; error?: string;
}
/** v1→v2 일괄 변환 결과 (양식마다). skipped 가 있으면 건너뛴 이유 */
export interface FormUpgradeReport { formId: number; formName?: string; versionId?: number; versionNo?: number; skipped?: string }

/** 서버가 정하는 양식 정보 (관리자 양식 추가 요청에는 없다) */
type FormSchemaKeys = "categorySort" | "retentionYears" | "fields" | "notes" | "schemaVersion" | "layout" | "permissions" | "currentVersionId";

/** 후결(POST_APPROVAL)은 결재선 맨 끝, 최종 승인 뒤 확인만 한다 */
export type LineEntryType = "APPROVAL" | "AGREEMENT" | "POST_APPROVAL";
/** timeoutHours: 단계 처리 기한(1~720시간). 없으면 서버가 24시간으로 본다. 저장할 때 빠뜨리면 기존 값이 지워지므로 그대로 들고 다닌다 */
export interface TemplateStep { type: LineEntryType; role?: string; userId?: string; timeoutHours?: number }
/** 기안자가 정한 결재선 한 줄 (순서대로) */
export interface LineEntry { type: LineEntryType; userId: string }
export type AgreementMode = "SEQUENTIAL" | "PARALLEL";

/** 결재 정보 창의 조직도 */
export interface OrgTree {
  departments: { deptId: string; deptName: string; parentDeptId: string | null }[];
  members: { deptId: string; userId: string; fullName: string; positionTitle: string; isPrimary: boolean }[];
}

/** 사이드 메뉴 조직도: 본사(ERP) + 해외 사업장(표시 전용 명부). 연락처는 없으면 빈 문자열 */
export interface OrgPerson { id: string; deptId: string; name: string; title: string; empNo: string; email: string; ext: string; mobile: string }
export interface OrgChart { departments: OrgTree["departments"]; people: OrgPerson[] }

export interface MyApprovalLine { lineId: number; name: string; entries: LineEntry[]; agreementMode: AgreementMode }

/** 결재선 행 유형: 결재, 합의, 후결, 참조·열람·부서참조(순서 없음) */
export type ApprovalStepType = "APPROVAL" | "AGREEMENT" | "POST_APPROVAL" | "REFERENCE" | "VIEWER" | "DEPT_REFERENCE";

export interface ApprovalStep {
  stepOrder: number;
  /** 부서 참조 행은 사람이 없어 빈 값 */
  approverId: string;
  approverName: string;
  role: string;
  stepType: ApprovalStepType;
  /** 참조 행은 UNREAD/READ, 합의 행은 AGREED/DISAGREED, 후결은 WAITING→PENDING→POST_APPROVED, 전결로 닫힌 단계는 SKIPPED */
  decisionStatus: "PENDING" | "APPROVED" | "REJECTED" | "DELEGATED" | "ARBITRARY_APPROVED"
    | "AGREED" | "DISAGREED" | "UNREAD" | "READ" | "WAITING" | "POST_APPROVED" | "SKIPPED";
  dueAtUtc?: string;
  targetDeptId?: string;
  targetDeptName?: string;
  actedBy?: string;
  comment?: string;
  decidedAtUtc?: string;
  /** 결재자 직위·소속 (결재란·결재선 패널 표시용, ERP 사용자에 없으면 빈 값) */
  approverTitle: string;
  approverDept: string;
}

export interface ApprovalDocument {
  docId: number;
  /** 임시 저장 문서는 문서번호가 없다 */
  docNo: string | null;
  urgent: boolean;
  /** 임시 저장 문서의 결재선·참조·열람자 (이어서 작성용). 옛 임시 저장본은 line 없이 agreementUserIds 만 있다 */
  draftLine?: {
    line?: LineEntry[]; agreementMode: AgreementMode; agreementUserIds: string[]; referenceUserIds: string[]; viewerUserIds: string[];
    deptReferenceIds: string[]; receiverDeptIds: string[];
  };
  drafterId: string;
  companyCode: CompanyCode;
  deptName: string;
  formId: number;
  formName: string;
  drafterName: string;
  drafterTitle: string;
  title: string;
  content: string;
  /** 구조화 양식 항목 값 (서버가 정규화, 기간에는 서버가 센 사용일수 days) */
  fields: FormFieldValues;
  /** 기안 때 서버가 저장한 항목 정의 (양식을 나중에 고쳐도 옛 문서가 깨지지 않게). 없으면 양식의 현재 항목 */
  fieldDefs?: FormFieldDef[];
  /** 기안 때 저장한 배치 (v2 문서만) */
  formLayout?: FormLayout;
  /** 지금 내 결재 단계에서 고칠 수 있는 항목 키 (서버 판정, 없으면 빈 배열) */
  editableFields: string[];
  /** 상신 때 남긴 기안의견 */
  opinion: string;
  securityLevel: SecurityLevel;
  status: "DRAFT" | "IN_PROGRESS" | "APPROVED" | "REJECTED";
  currentStepOrder: number;
  steps: ApprovalStep[];
  createdAtUtc: string;
  /** 완료(승인·반려) 시각 */
  completedAtUtc: string | null;
  /** 서버가 대외비 조건 밖이라 제목·내용을 가린 문서 */
  masked: boolean;
  attachments: { fileId: number; originalName: string; fileSizeBytes: number }[];
  /** 처리 기한·지연 (서버가 조회 시 계산). 기한이 없거나 닫힌 문서는 NONE */
  dueAtUtc: string | null;
  delay: ApprovalDelay;
  dwellHours: number | null;
  /** 재기안 문서의 원문서 */
  originDocId: number | null;
  /** INTERNAL = 일반, OUTBOUND = 공문(수신 부서 지정) */
  docKind: "INTERNAL" | "OUTBOUND";
  receipts: ApprovalReceipt[];
  /** S03.1 문서정보: 공개여부 (저장·표시만, 열람 권한엔 아직 반영 안 함) */
  isPublic: boolean;
  /** 문서에 고른 보존연한(년, 0 = 영구). null 이면 양식 기본값 */
  retentionYears: number | null;
  /** 실제 적용 보존연한 (문서 값 → 양식 기본값, 서버 계산). 둘 다 없으면 null */
  effectiveRetentionYears: number | null;
}

export type ApprovalDelay = "NONE" | "ON_TRACK" | "AT_RISK" | "OVERDUE";

/** 공문 수신 행: 결재 완료 뒤 RECEIVED → 접수(ASSIGNED) → 처리 완료(DONE) */
export interface ApprovalReceipt {
  receiptId: number;
  receiverDeptId: string;
  receiverDeptName: string;
  status: "WAITING" | "RECEIVED" | "ASSIGNED" | "DONE" | "CANCELLED";
  assigneeUserId: string | null;
  assigneeName: string | null;
  receivedAtUtc: string | null;
}

/** 결재 처리 이력 (상신·결재·회수·재기안 등) */
export interface ApprovalHistoryEntry {
  historyId: number;
  actionType: string;
  actorName: string;
  stepOrder: number | null;
  fromStatus: string;
  toStatus: string;
  comments: string;
  occurredAtUtc: string;
}

/** 부재·대결 설정 (위임자는 항상 서버가 로그인 사용자로 정한다) */
export interface ApprovalAgency {
  agencyId: number;
  granterUserId: string;
  granterName: string;
  agencyUserId: string;
  agencyName: string;
  scope: SecurityLevel;
  validFromUtc: string;
  validToUtc: string;
  active: boolean;
}

/** 결재 역할 → 부서 매핑 (예: GA_TEAM = 총무팀) */
export interface RoleDeptMapping { roleCode: string; deptId: string; deptName: string }

/** 결재 문서함 (서버 box 파라미터와 같은 값) */
export type ApprovalBox = "TODO" | "UPCOMING" | "DRAFTED" | "DECIDED" | "REFERENCE" | "TEMP" | "DEPT_DONE" | "RECEIVED" | "ALL";

/** 결재 문서 댓글 (상신된 문서의 관여자만, 본인 것만 삭제) */
export interface ApprovalComment { commentId: number; authorName: string; authorTitle: string; body: string; createdAtUtc: string; mine: boolean }

export interface ApprovalCounts {
  todo: number;
  upcoming: number;
  referenceUnread: number;
  draftedInProgress: number;
  temp: number;
  /** 우리 부서가 아직 접수하지 않은 공문 */
  received: number;
  /** 내 후결 대기 (todo 에 이미 포함) */
  postApproval: number;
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
  /** 소유 법인 외에 읽기를 공유받은 법인 */
  sharedCompanies: string[];
  /** 활성 법인 소유가 아닌 공유받은 게시판 여부 */
  shared: boolean;
}

export interface BoardComment {
  commentId: number;
  authorName: string;
  content: string;
  isSecret: boolean;
  createdAtUtc: string;
}

/** 게시글 첨부 메타데이터 (파일 내용은 다운로드 API에서 서버가 권한을 다시 판정한 뒤 내려준다) */
export interface BoardAttachment {
  fileId: number;
  name: string;
  sizeBytes: number;
  securityLevel: SecurityLevel;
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
  attachments: BoardAttachment[];
  readCount?: number;
  viewCount: number;
  canEdit: boolean;
  comments: BoardComment[];
  createdAtUtc: string;
  updatedAtUtc: string;
}

/** 게시글 목록 행 (본문·첨부·댓글 내용 없음) */
export interface BoardPostSummary {
  postId: number;
  boardId: number;
  companyCode: CompanyCode | "ALL";
  authorUserId: string;
  title: string;
  securityLevel: SecurityLevel;
  isPinned: boolean;
  viewCount: number;
  commentCount: number;
  attachmentCount: number;
  createdAtUtc: string;
  updatedAtUtc: string;
}

export interface BoardPostPage {
  items: BoardPostSummary[];
  total: number;
  page: number;
  size: number;
}

export interface BoardPostQuery {
  page?: number;
  size?: number;
  field?: "TITLE_CONTENT" | "TITLE" | "AUTHOR";
  q?: string;
  from?: string;
  to?: string;
}

export interface BoardPostInput {
  title: string;
  content: string;
  securityLevel: SecurityLevel;
  isPinned: boolean;
}

export type NewBoard = Omit<BoardMaster, "boardId" | "sharedCompanies" | "shared"> & { sharedCompanies?: string[] };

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

/** 서버(/bff/v1/me)가 세션과 ERP 디렉터리로 계산한 로그인 사용자 정보 */
export interface CurrentUser {
  userId: string;
  activeCompany: CompanyCode;
  allowedCompanies: CompanyCode[];
  deptId: string;
  roles: string[];
  employmentType: string;
  internalNetwork: boolean;
}

interface GroupwareContextValue {
  backendConnected: boolean;
  currentUser: CurrentUser | null;
  activeCompany: CompanyCode;
  setActiveCompany: (c: CompanyCode) => void;
  allowedCompanies: CompanyCode[];
  /** 화면 표시용 역할 요약. 실제 권한 판정은 서버가 한다. */
  activeRole: "SYSTEM_ADMIN" | "DEPT_HEAD" | "EMPLOYEE";
  internalNetwork: boolean;
  logout: () => Promise<void>;
  userId: string;
  userName: string;
  signatureDataUrl: string | null;
  /** 서버 검증(PNG/JPEG, 512KB, 빈 서명 거부)을 통과해 저장되면 true */
  setSignatureDataUrl: (url: string | null) => Promise<boolean>;
  formatUtcToLocal: (utcIso: string) => string;

  forms: ApprovalFormTemplate[];
  addApprovalForm: (f: Omit<ApprovalFormTemplate, "formId" | FormSchemaKeys> & FormDesignPayload) => Promise<void>;
  loadFormCategories: () => Promise<FormCategory[]>;
  /** 관리자: 양식 이름·기본 결재선 등 수정. 서버가 거부하면 오류를 던진다 */
  updateApprovalForm: (formId: number, patch: Partial<Pick<ApprovalFormTemplate, "formName" | "workflowType" | "minSecurityLevel" | "defaultSteps" | "allowTrailingAgreement">> & FormDesignPayload & { active?: boolean }) => Promise<void>;
  /** 관리자: 결재 역할 → 부서 매핑 (deptId 가 비면 삭제) */
  loadRoleDepts: () => Promise<RoleDeptMapping[]>;
  saveRoleDept: (roleCode: string, deptId: string) => Promise<void>;
  loadOrg: () => Promise<OrgTree>;
  loadOrgChart: () => Promise<OrgChart>;
  /** 양식 기본 결재선을 로그인 사용자 기준 실제 사람으로 */
  loadDefaultLine: (formId: number) => Promise<LineEntry[]>;
  loadMyLines: () => Promise<MyApprovalLine[]>;
  saveMyLine: (name: string, entries: LineEntry[], agreementMode: AgreementMode) => Promise<void>;
  deleteMyLine: (lineId: number) => Promise<void>;
  documents: ApprovalDocument[];
  /** 성공 시 docId, 서버가 거부하면 null */
  draftDocument: (d: DraftRequest) => Promise<number | null>;
  updateDraft: (docId: number, d: DraftRequest) => Promise<number | null>;
  uploadApprovalAttachment: (docId: number, file: File) => Promise<boolean>;
  deleteApprovalAttachment: (fileId: number) => Promise<boolean>;
  downloadApprovalAttachment: (fileId: number, name: string) => Promise<void>;
  discardDraft: (docId: number) => Promise<boolean>;
  approvalCounts: ApprovalCounts;
  loadApprovalBox: (box: ApprovalBox) => Promise<ApprovalDocument[]>;
  markReferenceRead: (docId: number) => Promise<void>;
  /** 처리되면 true, 서버가 거부하면 false (사유는 alert) */
  /** fields: 이 단계에서 고칠 수 있는 항목 값 (서버가 단계 권한을 다시 확인, 아니면 403) */
  decideDocument: (docId: number, action: "APPROVE" | "REJECT" | "DELEGATE" | "ARBITRARY", comment: string, fields?: FormFieldValues) => Promise<boolean>;
  /** 조회 항목 검색 (user=erp_user, dept=erp_department, app_lookup=양식의 source). 최대 20건 */
  searchLookup: (source: string, q: string, filter?: Record<string, string | number | boolean>) => Promise<FieldRef[]>;
  /** 관리자 양식 버전: 목록·초안 생성(schema 없으면 현재 버전 복제)·초안 수정·게시·폐기 */
  loadFormVersions: (formId: number) => Promise<FormVersion[]>;
  createFormVersion: (formId: number, schema?: FormDesignPayload["schema"]) => Promise<void>;
  updateFormVersion: (formId: number, versionId: number, schema: FormDesignPayload["schema"]) => Promise<void>;
  publishFormVersion: (formId: number, versionId: number) => Promise<void>;
  retireFormVersion: (formId: number, versionId: number) => Promise<void>;
  /** S04 관리자 양식 목록 (사용 중지 포함). company: 법인 코드 또는 ALL, status: ACTIVE/INACTIVE */
  loadAdminForms: (filter?: { company?: string; category?: string; status?: "ACTIVE" | "INACTIVE" }) => Promise<AdminFormRow[]>;
  /** S04 복제: 새 양식은 사용 중지 상태로 만들어진다. targetCompany 없으면 현재 법인 */
  cloneApprovalForm: (formId: number, req: { formCode: string; formName: string; targetCompany?: string }) => Promise<{ formId: number }>;
  /** S04 구 양식 HTML 가져오기 (HTML 파일만, 파일당 1MB·20개). 파일마다 결과를 돌려준다 */
  importLegacyForms: (files: File[], companyCode: string, categoryCode: string) => Promise<FormImportReport[]>;
  /** S04 v1→v2 변환 초안 만들기. formIds 없으면 관리할 수 있는 전체 */
  upgradeFormsToV2: (formIds?: number[]) => Promise<FormUpgradeReport[]>;
  loadApprovalComments: (docId: number) => Promise<ApprovalComment[]>;
  addApprovalComment: (docId: number, body: string) => Promise<ApprovalComment[]>;
  deleteApprovalComment: (commentId: number) => Promise<void>;
  downloadApprovalPdf: (docId: number, docNo: string) => Promise<void>;
  /** 결재 이력 (참여자가 아니면 서버가 403) */
  loadApprovalHistory: (docId: number) => Promise<ApprovalHistoryEntry[]>;
  /** 회수: 1단계 미처리 진행 문서를 임시 저장으로 되돌린다. 성공 시 true */
  withdrawDocument: (docId: number) => Promise<boolean>;
  /** 재기안: 완료·반려 문서를 새 임시 저장 문서로 복사. 성공 시 새 docId */
  redraftDocument: (docId: number) => Promise<number | null>;
  /** 공문 접수(담당자 지정)·처리 완료. 성공 시 true */
  assignReceipt: (receiptId: number, assigneeUserId: string) => Promise<boolean>;
  completeReceipt: (receiptId: number) => Promise<boolean>;
  loadAgencies: () => Promise<ApprovalAgency[]>;
  /** validTo: ISO-8601 (오프셋 포함). 서버가 기간 90일·대결자 재직 여부를 검증한다 */
  createAgency: (agencyUserId: string, scope: SecurityLevel, validFrom: string, validTo: string) => Promise<void>;
  revokeAgency: (agencyId: number) => Promise<void>;

  boards: BoardMaster[];
  addBoard: (b: NewBoard) => Promise<void>;
  /** 대시보드용 최근 게시글 (첫 게시판 1페이지) */
  recentPosts: BoardPostSummary[];
  recentPostsTotal: number;
  boardPage: BoardPostPage;
  loadBoardPosts: (boardId: number, query?: BoardPostQuery) => Promise<BoardPostPage>;
  /** 상세 조회 — 서버가 조회수·읽음을 함께 기록한다 */
  loadPostDetail: (postId: number) => Promise<BoardPost>;
  addPost: (boardId: number, p: BoardPostInput, file?: File) => Promise<void>;
  updatePost: (postId: number, p: BoardPostInput) => Promise<void>;
  deletePost: (postId: number) => Promise<void>;
  downloadAttachment: (fileId: number, name: string) => Promise<void>;
  addComment: (postId: number, content: string, isSecret: boolean) => Promise<void>;

  mails: MailItem[];
  sendMail: (to: string, subject: string, body: string) => Promise<void>;
}

/** 기안 요청: 기안자가 정한 결재선(결재·합의 순서)과 참조·열람자. 서버가 사람을 다시 검증한다 */
export interface DraftRequest {
  formId: number;
  title: string;
  content: string;
  securityLevel: SecurityLevel;
  line: LineEntry[];
  agreementMode: AgreementMode;
  referenceUserIds: string[];
  viewerUserIds: string[];
  /** 부서 참조: 상신 직후부터 해당 부서원이 본다 */
  deptReferenceIds: string[];
  /** 공문이면 OUTBOUND + 수신 부서 (같은 법인) */
  docKind: "INTERNAL" | "OUTBOUND";
  receiverDeptIds: string[];
  urgent: boolean;
  /** 문서정보: 공개여부·보존연한(null = 양식 기본값). 서버가 허용값을 다시 검증한다 */
  isPublic: boolean;
  retentionYears: number | null;
  /** 구조화 양식 항목 값 */
  fields: FormFieldValues;
  /** 상신 때 기안의견 (임시 저장에는 쓰지 않는다) */
  opinion: string;
  /** true 면 임시 저장 (상신하지 않음) */
  saveAsDraft: boolean;
}

const EMPTY_COUNTS: ApprovalCounts = { todo: 0, upcoming: 0, referenceUnread: 0, draftedInProgress: 0, temp: 0, received: 0, postApproval: 0 };

const EMPTY_BOARD_PAGE: BoardPostPage = { items: [], total: 0, page: 1, size: 20 };

const mapPostPage = (r: Record<string, unknown>): BoardPostPage => ({
  items: ((Array.isArray(r.items) ? r.items : []) as Record<string, unknown>[]).map((p) => ({
    postId: Number(p.post_id),
    boardId: Number(p.board_id),
    companyCode: String(p.company_code) as CompanyCode | "ALL",
    authorUserId: String(p.author_user_id),
    title: String(p.title),
    securityLevel: String(p.security_level) as SecurityLevel,
    isPinned: Boolean(p.is_pinned),
    viewCount: Number(p.view_count || 0),
    commentCount: Number(p.comment_count || 0),
    attachmentCount: Number(p.attachment_count || 0),
    createdAtUtc: String(p.created_at_utc),
    updatedAtUtc: String(p.updated_at_utc || p.created_at_utc),
  })),
  total: Number(r.total || 0),
  page: Number(r.page || 1),
  size: Number(r.size || 20),
});

const mapPostDetail = (p: Record<string, unknown>): BoardPost => {
  const rawComments = (Array.isArray(p.comments) ? p.comments : []) as Record<string, unknown>[];
  const rawAttachments = (Array.isArray(p.attachments) ? p.attachments : []) as Record<string, unknown>[];
  return {
    postId: Number(p.post_id),
    boardId: Number(p.board_id),
    companyCode: String(p.company_code) as CompanyCode | "ALL",
    authorName: String(p.author_user_id),
    title: String(p.title),
    content: String(p.content_html || ""),
    securityLevel: String(p.security_level) as SecurityLevel,
    isPinned: Boolean(p.is_pinned),
    attachments: rawAttachments.map((a) => ({
      fileId: Number(a.file_id),
      name: String(a.original_name),
      sizeBytes: Number(a.file_size_bytes || 0),
      securityLevel: String(a.security_level) as SecurityLevel,
    })),
    readCount: Number(p.readCount || 0),
    viewCount: Number(p.view_count || 0),
    canEdit: Boolean(p.can_edit),
    createdAtUtc: String(p.created_at_utc),
    updatedAtUtc: String(p.updated_at_utc || p.created_at_utc),
    comments: rawComments.map((c) => ({
      commentId: Number(c.comment_id),
      authorName: String(c.author_user_id),
      content: String(c.content),
      isSecret: Boolean(c.is_secret),
      createdAtUtc: String(c.created_at_utc),
    })),
  };
};

/** 서버 문서 행 → 화면 모델 */
const mapComment = (c: Record<string, unknown>): ApprovalComment => ({
  commentId: Number(c.comment_id), authorName: String(c.author_name ?? ""), authorTitle: String(c.author_title ?? ""),
  body: String(c.body ?? ""), createdAtUtc: String(c.created_at_utc ?? ""), mine: c.mine === true,
});

const mapDocument = (d: Record<string, unknown>): ApprovalDocument => {
  let contentText = "";
  let fields: FormFieldValues = {};
  let fieldDefs: FormFieldDef[] | undefined;
  let formLayout: FormLayout | undefined;
  let opinion = "";
  let draftLine: ApprovalDocument["draftLine"];
  try {
    const parsed = JSON.parse(String(d.payload_json || "{}"));
    contentText = parsed.content || "";
    fields = parsed.fields && typeof parsed.fields === "object" ? parsed.fields : {};
    if (Array.isArray(parsed.fieldDefs)) fieldDefs = parsed.fieldDefs.filter((f: unknown) => f && typeof f === "object");
    if (parsed.formLayout && typeof parsed.formLayout === "object") formLayout = parsed.formLayout;
    opinion = typeof parsed.opinion === "string" ? parsed.opinion : "";
    const l = parsed.draftLine;
    if (l) {
      const ids = (v: unknown) => (Array.isArray(v) ? v.map(String) : []);
      draftLine = {
        line: Array.isArray(l.line) ? (l.line as Record<string, unknown>[]).map((e) => ({ type: String(e.type) as LineEntryType, userId: String(e.userId) })) : undefined,
        agreementMode: l.agreementMode === "PARALLEL" ? "PARALLEL" : "SEQUENTIAL",
        agreementUserIds: ids(l.agreementUserIds), referenceUserIds: ids(l.referenceUserIds), viewerUserIds: ids(l.viewerUserIds),
        deptReferenceIds: ids(l.deptReferenceIds), receiverDeptIds: ids(l.receiverDeptIds),
      };
    }
  } catch { contentText = ""; }
  const rawSteps = (Array.isArray(d.steps) ? d.steps : []) as Record<string, unknown>[];
  return {
    docId: Number(d.doc_id),
    docNo: d.doc_no ? String(d.doc_no) : null,
    urgent: Boolean(d.is_urgent),
    draftLine,
    drafterId: String(d.drafter_user_id ?? ""),
    companyCode: String(d.company_code) as CompanyCode,
    deptName: String(d.dept_name ?? d.dept_id),
    formId: Number(d.form_id),
    formName: String(d.form_name),
    drafterName: String(d.drafter_name ?? d.drafter_user_id),
    drafterTitle: d.drafter_title ? String(d.drafter_title) : "",
    title: String(d.title),
    content: contentText,
    fields,
    fieldDefs,
    formLayout,
    editableFields: Array.isArray(d.editable_fields) ? d.editable_fields.map(String) : [],
    opinion,
    securityLevel: String(d.security_level) as SecurityLevel,
    status: String(d.status) as ApprovalDocument["status"],
    currentStepOrder: Number(d.current_step_order),
    createdAtUtc: String(d.created_at_utc),
    completedAtUtc: d.completed_at_utc ? String(d.completed_at_utc) : null,
    masked: Boolean(d.masked),
    attachments: ((Array.isArray(d.attachments) ? d.attachments : []) as Record<string, unknown>[]).map((a) => ({
      fileId: Number(a.file_id),
      originalName: String(a.original_name),
      fileSizeBytes: Number(a.file_size_bytes || 0),
    })),
    dueAtUtc: d.due_at ? String(d.due_at) : null,
    delay: (["ON_TRACK", "AT_RISK", "OVERDUE"].includes(String(d.delay)) ? String(d.delay) : "NONE") as ApprovalDelay,
    dwellHours: d.dwell_hours == null ? null : Number(d.dwell_hours),
    originDocId: d.origin_doc_id == null ? null : Number(d.origin_doc_id),
    docKind: d.doc_kind === "OUTBOUND" ? "OUTBOUND" : "INTERNAL",
    isPublic: Boolean(d.is_public),
    retentionYears: d.retention_years == null ? null : Number(d.retention_years),
    effectiveRetentionYears: d.effective_retention_years == null ? null : Number(d.effective_retention_years),
    receipts: ((Array.isArray(d.receipts) ? d.receipts : []) as Record<string, unknown>[]).map((r) => ({
      receiptId: Number(r.receipt_id),
      receiverDeptId: String(r.receiver_dept_id),
      receiverDeptName: String(r.receiver_dept_name ?? r.receiver_dept_id),
      status: String(r.status) as ApprovalReceipt["status"],
      assigneeUserId: r.assignee_user_id ? String(r.assignee_user_id) : null,
      assigneeName: r.assignee_name ? String(r.assignee_name) : null,
      receivedAtUtc: r.received_at_utc ? String(r.received_at_utc) : null,
    })),
    steps: rawSteps.map((s) => ({
      stepOrder: Number(s.step_order),
      approverId: s.approver_user_id ? String(s.approver_user_id) : "",
      // 부서 참조 행은 사람 대신 부서 이름
      approverName: String(s.approver_name ?? s.target_dept_name ?? s.approver_user_id ?? ""),
      dueAtUtc: s.due_at ? String(s.due_at) : undefined,
      targetDeptId: s.target_dept_id ? String(s.target_dept_id) : undefined,
      targetDeptName: s.target_dept_name ? String(s.target_dept_name) : undefined,
      approverTitle: s.approver_title ? String(s.approver_title) : "",
      approverDept: s.approver_dept ? String(s.approver_dept) : "",
      role: String(s.step_type),
      stepType: (String(s.step_type || "APPROVAL") as ApprovalStepType),
      decisionStatus: String(s.decision_status) as ApprovalStep["decisionStatus"],
      actedBy: s.acted_by_user_id ? String(s.acted_by_user_id) : undefined,
      comment: s.comment ? String(s.comment) : undefined,
      decidedAtUtc: s.decided_at_utc ? String(s.decided_at_utc) : undefined,
    })),
  };
};

/** schema_json → 보존연한·구조화 항목·안내문 (옛 자유 양식의 문자열 fields 는 무시) */
const parseSchema = (raw: unknown): Pick<ApprovalFormTemplate, "retentionYears" | "fields" | "notes" | "schemaVersion" | "layout" | "permissions"> => {
  try {
    const s = JSON.parse(String(raw || "{}"));
    return {
      retentionYears: typeof s.retentionYears === "number" ? s.retentionYears : null,
      fields: Array.isArray(s.fields) ? s.fields.filter((f: unknown) => f && typeof f === "object") as FormFieldDef[] : [],
      notes: Array.isArray(s.notes) ? s.notes.map(String) : [],
      schemaVersion: typeof s.schemaVersion === "number" ? s.schemaVersion : 1,
      layout: s.layout && typeof s.layout === "object" ? s.layout : undefined,
      permissions: Array.isArray(s.permissions) ? s.permissions : undefined,
    };
  } catch {
    return { retentionYears: null, fields: [], notes: [] };
  }
};

const parseSteps = (raw: unknown): TemplateStep[] => {
  try {
    const arr = typeof raw === "string" ? JSON.parse(raw) : raw;
    return (Array.isArray(arr) ? arr : []).map((s: Record<string, unknown>) => ({
      type: (s.type === "AGREEMENT" ? "AGREEMENT" : "APPROVAL") as LineEntryType,
      ...(s.userId ? { userId: String(s.userId) } : { role: String(s.role || "DEPT_HEAD") }),
      ...(typeof s.timeoutHours === "number" ? { timeoutHours: s.timeoutHours } : {}),
    }));
  } catch { return []; }
};

/** 양식 행(기안 목록·관리자 목록 공통) → 화면 양식 */
const mapForm = (r: Record<string, unknown>): ApprovalFormTemplate => ({
  formId: Number(r.form_id),
  companyCode: String(r.company_code) as CompanyCode | "ALL",
  formCode: String(r.form_code),
  formName: String(r.form_name),
  category: String(r.category_name || "일반"),
  workflowType: (String(r.workflow_type) as "STANDARD" | "FAST_TRACK" | "CRITICAL") || "STANDARD",
  slaHours: 24,
  minSecurityLevel: (String(r.min_security_level) as SecurityLevel) || "INTERNAL",
  defaultSteps: parseSteps(r.default_steps_json),
  categorySort: Number(r.category_sort ?? 99),
  allowTrailingAgreement: r.allow_trailing_agreement === true,
  currentVersionId: r.current_version_id == null ? null : Number(r.current_version_id),
  ...parseSchema(r.schema_json),
});

const COMPANY_TZ: Record<CompanyCode, string> = {
  KR: "Asia/Seoul",
  CN: "Asia/Shanghai",
  VN: "Asia/Ho_Chi_Minh",
  ID: "Asia/Jakarta",
};

const GroupwareContext = createContext<GroupwareContextValue | null>(null);

const readCookie = (name: string): string | null => {
  const match = document.cookie.split("; ").find((c) => c.startsWith(`${name}=`));
  return match ? decodeURIComponent(match.substring(name.length + 1)) : null;
};

export const GroupwareProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [backendConnected, setBackendConnected] = useState(false);
  const [currentUser, setCurrentUser] = useState<CurrentUser | null>(null);
  // 사용자가 고른 겸직 법인. 선택 전에는 서버가 주 법인을 사용한다. (허용 여부는 서버가 검증)
  const [selectedCompany, setSelectedCompany] = useState<CompanyCode | null>(null);
  const [signatureDataUrl, setSignatureDataUrlState] = useState<string | null>(null);

  const activeCompany: CompanyCode = selectedCompany ?? currentUser?.activeCompany ?? "KR";
  const allowedCompanies: CompanyCode[] = currentUser?.allowedCompanies ?? [];
  const roles = currentUser?.roles ?? [];
  const activeRole: "SYSTEM_ADMIN" | "DEPT_HEAD" | "EMPLOYEE" =
    roles.includes("SYSTEM_ADMIN") || roles.includes("HR_ADMIN") ? "SYSTEM_ADMIN"
      : roles.includes("DEPT_HEAD") || roles.includes("ENTITY_HEAD") ? "DEPT_HEAD"
      : "EMPLOYEE";
  const internalNetwork = currentUser?.internalNetwork ?? false;
  const userId = currentUser?.userId ?? "";
  const userName = userId;
  const setActiveCompany = (c: CompanyCode) => setSelectedCompany(c);

  const [forms, setForms] = useState<ApprovalFormTemplate[]>([]);
  const [documents, setDocuments] = useState<ApprovalDocument[]>([]);
  const [approvalCounts, setApprovalCounts] = useState<ApprovalCounts>(EMPTY_COUNTS);
  const [boards, setBoards] = useState<BoardMaster[]>([]);
  const [recentPosts, setRecentPosts] = useState<BoardPostSummary[]>([]);
  const [recentPostsTotal, setRecentPostsTotal] = useState(0);
  const [boardPage, setBoardPage] = useState<BoardPostPage>(EMPTY_BOARD_PAGE);
  const [mails, setMails] = useState<MailItem[]>([]);

  // 신원·권한 헤더는 보내지 않는다. 인증은 HttpOnly 세션 쿠키, 쓰기 요청은 CSRF 토큰으로 보호된다.
  const requestHeaders = useCallback((method: string): Record<string, string> => {
    const headers: Record<string, string> = { "Content-Type": "application/json" };
    if (selectedCompany) headers["X-Active-Company"] = selectedCompany;
    if (method !== "GET" && method !== "HEAD") {
      const csrf = readCookie("XSRF-TOKEN");
      if (csrf) headers["X-XSRF-TOKEN"] = csrf;
    }
    return headers;
  }, [selectedCompany]);

  const api = useCallback(async <T,>(path: string, init: RequestInit = {}): Promise<T> => {
    const method = (init.method ?? "GET").toUpperCase();
    const res = await fetch(`${BASE}bff/v1${path}`, {
      ...init,
      credentials: "same-origin",
      headers: { ...requestHeaders(method), ...((init.headers as Record<string, string> | undefined) ?? {}) },
    });
    if (res.status === 401) {
      window.location.href = LOGIN_URL;
      throw new Error("로그인이 필요합니다.");
    }
    if (!res.ok) {
      const msg = await res.text();
      let detail = "";
      try { detail = String(JSON.parse(msg).detail ?? ""); } catch { /* JSON 이 아니면 원문 */ }
      throw new Error(detail || msg || `HTTP ${res.status}`);
    }
    return res.json() as Promise<T>;
  }, [requestHeaders]);

  const refreshAll = useCallback(async () => {
    try {
      await api("/health");
      setBackendConnected(true);
      setCurrentUser(await api<CurrentUser>("/me"));

      const [formRows, docRows, counts, boardRows, mailRows, sigRow] = await Promise.all([
        api<Record<string, unknown>[]>("/approvals/forms"),
        api<Record<string, unknown>[]>("/approvals/documents?box=ALL"),
        api<ApprovalCounts>("/approvals/inbox/counts"),
        api<Record<string, unknown>[]>("/boards"),
        api<Record<string, unknown>[]>("/mail/inbox"),
        api<Record<string, unknown>>("/approvals/signatures/me"),
      ]);

      setForms(formRows.map(mapForm));

      setDocuments(docRows.map(mapDocument));
      setApprovalCounts(counts);

      const mappedBoards: BoardMaster[] = boardRows.map((b) => ({
        boardId: Number(b.board_id),
        companyCode: String(b.company_code) as CompanyCode | "ALL",
        boardCode: String(b.board_code),
        boardName: String(b.board_name),
        description: String(b.description || ""),
        allowSecretComment: Boolean(b.allow_secret_comment),
        allowAttachment: Boolean(b.allow_attachment),
        trackReadReceipt: Boolean(b.track_read_receipt),
        sharedCompanies: Array.isArray(b.shared_companies) ? b.shared_companies.map(String) : [],
        shared: Boolean(b.shared),
      }));
      setBoards(mappedBoards);

      if (mappedBoards.length > 0) {
        const recent = mapPostPage(await api<Record<string, unknown>>(`/boards/${mappedBoards[0].boardId}/posts?page=1&size=20`));
        setRecentPosts(recent.items);
        setRecentPostsTotal(recent.total);
      } else {
        setRecentPosts([]);
        setRecentPostsTotal(0);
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

  const formatUtcToLocal = (utcIso: string) => {
    try {
      return new Intl.DateTimeFormat("ko-KR", {
        timeZone: COMPANY_TZ[activeCompany],
        year: "numeric", month: "2-digit", day: "2-digit",
        hour: "2-digit", minute: "2-digit",
      }).format(new Date(utcIso));
    } catch { return utcIso; }
  };

  const setSignatureDataUrl = async (url: string | null): Promise<boolean> => {
    if (!url) {
      setSignatureDataUrlState(null);
      return true;
    }
    try {
      await api("/approvals/signatures", { method: "POST", body: JSON.stringify({ imageBase64: url }) });
      setSignatureDataUrlState(url); // 서버가 받아들인 경우에만 화면에 반영
      return true;
    } catch {
      return false;
    }
  };

  const addApprovalForm: GroupwareContextValue["addApprovalForm"] = async (f) => {
    await api("/admin/approval-forms", { method: "POST", body: JSON.stringify(f) });
    await refreshAll();
  };

  const updateApprovalForm: GroupwareContextValue["updateApprovalForm"] = async (formId, patch) => {
    await api(`/admin/approval-forms/${formId}`, { method: "PUT", body: JSON.stringify(patch) });
    await refreshAll();
  };

  const loadFormCategories = useCallback(async (): Promise<FormCategory[]> =>
    (await api<Record<string, unknown>[]>("/admin/approval-form-categories")).map((c) => ({
      categoryCode: String(c.categoryCode), categoryName: String(c.categoryName), sortOrder: Number(c.sortOrder ?? 99),
    })), [api]);

  const loadOrg = useCallback(async (): Promise<OrgTree> => {
    const r = await api<{ departments: Record<string, unknown>[]; members: Record<string, unknown>[] }>("/approvals/org");
    return {
      departments: r.departments.map((d) => ({ deptId: String(d.dept_id), deptName: String(d.dept_name), parentDeptId: d.parent_dept_id ? String(d.parent_dept_id) : null })),
      members: r.members.map((m) => ({
        deptId: String(m.dept_id), userId: String(m.user_id), fullName: String(m.full_name || m.user_id),
        positionTitle: String(m.position_title || ""), isPrimary: Boolean(m.is_primary),
      })),
    };
  }, [api]);

  const loadOrgChart = useCallback(async (): Promise<OrgChart> => {
    const r = await api<{ departments: Record<string, unknown>[]; people: Record<string, unknown>[] }>("/org/chart");
    const str = (v: unknown) => (v == null ? "" : String(v));
    return {
      departments: r.departments.map((d) => ({ deptId: String(d.dept_id), deptName: String(d.dept_name), parentDeptId: d.parent_dept_id ? String(d.parent_dept_id) : null })),
      people: r.people.map((p) => ({
        id: String(p.id), deptId: String(p.dept_id), name: str(p.name), title: str(p.title), empNo: str(p.emp_no),
        email: str(p.email), ext: str(p.ext), mobile: str(p.mobile),
      })),
    };
  }, [api]);

  const loadDefaultLine = useCallback(async (formId: number): Promise<LineEntry[]> =>
    (await api<{ line: LineEntry[] }>(`/approvals/forms/${formId}/default-line`)).line
      .map((e) => ({ type: e.type, userId: e.userId })), [api]);

  const loadMyLines = useCallback(async (): Promise<MyApprovalLine[]> =>
    (await api<Record<string, unknown>[]>("/approvals/my-lines")).map((r) => ({
      lineId: Number(r.lineId), name: String(r.name),
      entries: (Array.isArray(r.entries) ? r.entries : []) as LineEntry[],
      agreementMode: r.agreementMode === "PARALLEL" ? "PARALLEL" : "SEQUENTIAL",
    })), [api]);

  const saveMyLine = useCallback(async (name: string, entries: LineEntry[], agreementMode: AgreementMode) => {
    await api("/approvals/my-lines", { method: "POST", body: JSON.stringify({ name, entries, agreementMode }) });
  }, [api]);

  const deleteMyLine = useCallback(async (lineId: number) => {
    await api(`/approvals/my-lines/${lineId}`, { method: "DELETE" });
  }, [api]);

  const draftBody = (d: DraftRequest) => JSON.stringify({
    formId: d.formId,
    title: d.title,
    content: d.content,
    securityLevel: d.securityLevel,
    urgent: d.urgent,
    isPublic: d.isPublic,
    retentionYears: d.retentionYears,
    line: d.line,
    agreementMode: d.agreementMode,
    referenceUserIds: d.referenceUserIds,
    viewerUserIds: d.viewerUserIds,
    deptReferenceIds: d.deptReferenceIds,
    docKind: d.docKind,
    receiverDeptIds: d.receiverDeptIds,
    fields: d.fields,
    opinion: d.opinion,
    saveAsDraft: d.saveAsDraft,
  });

  const sendDraft = async (path: string, method: "POST" | "PUT", d: DraftRequest): Promise<number | null> => {
    let docId: number;
    try {
      docId = Number((await api<{ docId: number }>(path, { method, body: draftBody(d) })).docId);
    } catch (e) {
      alert(`${d.saveAsDraft ? "임시 저장" : "기안"}이 거부되었습니다: ${e instanceof Error ? e.message : String(e)}`);
      return null;
    }
    await refreshAll();
    return docId;
  };

  const draftDocument = (d: DraftRequest) => sendDraft("/approvals/documents", "POST", d);
  const updateDraft = (docId: number, d: DraftRequest) => sendDraft(`/approvals/documents/${docId}`, "PUT", d);

  const discardDraft = async (docId: number): Promise<boolean> => {
    try {
      await api(`/approvals/documents/${docId}`, { method: "DELETE" });
    } catch (e) {
      alert(`삭제가 거부되었습니다: ${e instanceof Error ? e.message : String(e)}`);
      return false;
    }
    await refreshAll();
    return true;
  };

  // 화면 effect 의존성으로 쓰이므로 참조가 바뀌지 않게 메모이즈한다 (무한 재조회 방지)
  const loadApprovalBox = useCallback(async (box: ApprovalBox) =>
    (await api<Record<string, unknown>[]>(`/approvals/documents?box=${box}`)).map(mapDocument), [api]);

  const markReferenceRead = useCallback(async (docId: number) => {
    await api(`/approvals/documents/${docId}/read`, { method: "POST" });
    setApprovalCounts(await api<ApprovalCounts>("/approvals/inbox/counts"));
  }, [api]);

  const decideDocument = async (docId: number, action: "APPROVE" | "REJECT" | "DELEGATE" | "ARBITRARY", comment: string, fields?: FormFieldValues) => {
    let ok = true;
    try {
      await api(`/approvals/documents/${docId}/decision`, {
        method: "POST",
        body: JSON.stringify({ decisionType: action, comment, ...(fields ? { fields } : {}) }),
      });
    } catch (e) {
      // 결재 차례·전결 가능 여부·반려 사유는 서버가 판정한다 (403/400/409)
      alert(`처리가 거부되었습니다: ${e instanceof Error ? e.message : String(e)}`);
      ok = false;
    }
    await refreshAll();
    return ok;
  };

  const loadApprovalComments = useCallback(async (docId: number) =>
    (await api<Record<string, unknown>[]>(`/approvals/documents/${docId}/comments`)).map(mapComment), [api]);

  const addApprovalComment = async (docId: number, body: string) =>
    (await api<Record<string, unknown>[]>(`/approvals/documents/${docId}/comments`, { method: "POST", body: JSON.stringify({ body }) })).map(mapComment);

  const deleteApprovalComment = async (commentId: number) => {
    await api(`/approvals/comments/${commentId}`, { method: "DELETE" });
  };

  const downloadApprovalPdf = async (docId: number, docNo: string) => {
    const res = await fetch(`${BASE}bff/v1/approvals/documents/${docId}/pdf`, { credentials: "same-origin", headers: requestHeaders("GET") });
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

  const loadApprovalHistory = useCallback(async (docId: number): Promise<ApprovalHistoryEntry[]> =>
    (await api<Record<string, unknown>[]>(`/approvals/documents/${docId}/history`)).map((h) => ({
      historyId: Number(h.history_id), actionType: String(h.action_type ?? ""),
      actorName: String(h.actor_name ?? h.actor_user_id ?? ""), stepOrder: h.step_order == null ? null : Number(h.step_order),
      fromStatus: String(h.from_status ?? ""), toStatus: String(h.to_status ?? ""), comments: String(h.comments ?? ""),
      occurredAtUtc: String(h.occurred_at_utc ?? ""),
    })), [api]);

  /** 서버가 거부하면 사유를 alert 하고 false. 성공하면 목록·건수를 새로 고친다 */
  const runAction = async <T,>(label: string, path: string, body: unknown = {}): Promise<T | null> => {
    let out: T;
    try {
      out = await api<T>(path, { method: "POST", body: JSON.stringify(body) });
    } catch (e) {
      alert(`${label}이(가) 거부되었습니다: ${e instanceof Error ? e.message : String(e)}`);
      return null;
    }
    await refreshAll();
    return out;
  };

  const withdrawDocument = async (docId: number) =>
    (await runAction("회수", `/approvals/documents/${docId}/withdraw`)) != null;

  const redraftDocument = async (docId: number) => {
    const r = await runAction<{ docId: number }>("재기안", `/approvals/documents/${docId}/redraft`);
    return r ? Number(r.docId) : null;
  };

  const assignReceipt = async (receiptId: number, assigneeUserId: string) =>
    (await runAction("공문 접수", `/approvals/receipts/${receiptId}/assign`, { assigneeUserId })) != null;

  const completeReceipt = async (receiptId: number) =>
    (await runAction("공문 처리 완료", `/approvals/receipts/${receiptId}/complete`)) != null;

  const loadAgencies = useCallback(async (): Promise<ApprovalAgency[]> =>
    (await api<Record<string, unknown>[]>("/approvals/agencies")).map((g) => ({
      agencyId: Number(g.agency_id), granterUserId: String(g.granter_user_id), granterName: String(g.granter_name ?? g.granter_user_id),
      agencyUserId: String(g.agency_user_id), agencyName: String(g.agency_name ?? g.agency_user_id),
      scope: String(g.agency_scope) as SecurityLevel, validFromUtc: String(g.valid_from_utc), validToUtc: String(g.valid_to_utc),
      active: g.active_yn === true,
    })), [api]);

  const createAgency = async (agencyUserId: string, scope: SecurityLevel, validFrom: string, validTo: string) => {
    await api("/approvals/agencies", { method: "POST", body: JSON.stringify({ agencyUserId, scope, validFrom, validTo }) });
  };

  const revokeAgency = async (agencyId: number) => {
    await api(`/approvals/agencies/${agencyId}`, { method: "DELETE" });
  };

  const searchLookup = useCallback(async (source: string, q: string, filter?: Record<string, string | number | boolean>): Promise<FieldRef[]> => {
    const params = new URLSearchParams({ source, q });
    // 서버 상수 조건 이름만 (approval_document 의 status). 임의 조건은 서버가 무시·거부한다
    if (filter?.status != null) params.set("status", String(filter.status));
    return (await api<Record<string, unknown>[]>(`/approvals/lookup?${params}`))
      .map((r) => ({ id: String(r.id), display: String(r.display ?? r.id) }));
  }, [api]);

  const loadFormVersions = useCallback(async (formId: number): Promise<FormVersion[]> =>
    (await api<Record<string, unknown>[]>(`/admin/approval-forms/${formId}/versions`)).map((v) => ({
      versionId: Number(v.version_id), versionNo: Number(v.version_no),
      status: String(v.status) as FormVersion["status"], createdBy: String(v.created_by ?? ""),
      createdAtUtc: String(v.created_at_utc ?? ""), publishedAtUtc: v.published_at_utc ? String(v.published_at_utc) : null,
      isCurrent: v.is_current === true, schemaJson: String(v.schema_json ?? "{}"),
      origin: (v.origin === "V1_UPGRADE" || v.origin === "HTML_IMPORT" ? v.origin : "MANUAL") as FormVersion["origin"],
      sourceFileName: v.source_file_name ? String(v.source_file_name) : null,
    })), [api]);
  const createFormVersion = async (formId: number, schema?: FormDesignPayload["schema"]) => {
    await api(`/admin/approval-forms/${formId}/versions`, { method: "POST", body: JSON.stringify(schema ? { schema } : {}) });
  };
  const updateFormVersion = async (formId: number, versionId: number, schema: FormDesignPayload["schema"]) => {
    await api(`/admin/approval-forms/${formId}/versions/${versionId}`, { method: "PUT", body: JSON.stringify({ schema }) });
  };
  // 게시하면 새 문서부터 이 버전을 쓰므로 양식 목록(schema_json)을 다시 읽는다
  const publishFormVersion = async (formId: number, versionId: number) => {
    await api(`/admin/approval-forms/${formId}/versions/${versionId}/publish`, { method: "POST", body: "{}" });
    await refreshAll();
  };
  const retireFormVersion = async (formId: number, versionId: number) => {
    await api(`/admin/approval-forms/${formId}/versions/${versionId}/retire`, { method: "POST", body: "{}" });
  };

  const loadAdminForms = useCallback(async (filter: { company?: string; category?: string; status?: "ACTIVE" | "INACTIVE" } = {}): Promise<AdminFormRow[]> => {
    const params = new URLSearchParams();
    if (filter.company) params.set("company", filter.company);
    if (filter.category) params.set("category", filter.category);
    if (filter.status) params.set("status", filter.status);
    const q = params.toString();
    return (await api<Record<string, unknown>[]>(`/admin/approval-forms${q ? `?${q}` : ""}`)).map((r) => ({
      ...mapForm(r),
      active: r.active === true, categoryCode: String(r.category_code ?? ""),
      currentVersionNo: r.current_version_no == null ? null : Number(r.current_version_no),
      draftVersionId: r.draft_version_id == null ? null : Number(r.draft_version_id),
      draftVersionNo: r.draft_version_no == null ? null : Number(r.draft_version_no),
      currentSchemaVersion: r.schema_version == null ? null : Number(r.schema_version),
      updatedBy: String(r.updated_by ?? ""), updatedAtUtc: r.updated_at_utc ? String(r.updated_at_utc) : null,
      docCount: Number(r.doc_count ?? 0),
    }));
  }, [api]);
  const cloneApprovalForm: GroupwareContextValue["cloneApprovalForm"] = async (formId, req) => {
    const out = await api<{ formId: number }>(`/admin/approval-forms/${formId}/clone`, { method: "POST", body: JSON.stringify(req) });
    await refreshAll();
    return out;
  };
  const importLegacyForms: GroupwareContextValue["importLegacyForms"] = async (files, companyCode, categoryCode) => {
    const headers = requestHeaders("POST");
    delete headers["Content-Type"]; // 멀티파트 boundary는 브라우저가 정한다
    const form = new FormData();
    files.forEach((f) => form.append("files", f));
    form.append("companyCode", companyCode);
    if (categoryCode) form.append("categoryCode", categoryCode);
    const res = await fetch(`${BASE}bff/v1/admin/approval-forms/import`, { method: "POST", credentials: "same-origin", headers, body: form });
    if (res.status === 401) { window.location.href = LOGIN_URL; throw new Error("로그인이 필요합니다."); }
    if (!res.ok) {
      const msg = await res.text();
      let detail = "";
      try { detail = String(JSON.parse(msg).detail ?? ""); } catch { /* JSON 이 아니면 원문 */ }
      if (res.status === 413 && !detail) detail = "올린 파일이 너무 큽니다 (파일당 1MB, 한 번에 20개까지).";
      throw new Error(detail || msg || `HTTP ${res.status}`);
    }
    return (await res.json()) as FormImportReport[];
  };
  const upgradeFormsToV2: GroupwareContextValue["upgradeFormsToV2"] = async (formIds) =>
    api<FormUpgradeReport[]>("/admin/approval-forms/upgrade-v2", { method: "POST", body: JSON.stringify(formIds ? { formIds } : {}) });

  const loadRoleDepts = useCallback(async (): Promise<RoleDeptMapping[]> =>
    (await api<Record<string, unknown>[]>("/admin/approval-role-depts")).map((r) => ({
      roleCode: String(r.role_code), deptId: String(r.dept_id), deptName: String(r.dept_name ?? r.dept_id),
    })), [api]);

  const saveRoleDept = async (roleCode: string, deptId: string) => {
    await api("/admin/approval-role-depts", { method: "PUT", body: JSON.stringify({ roleCode, deptId }) });
  };

  const uploadApprovalAttachment = async (docId: number, file: File): Promise<boolean> => {
    const headers = requestHeaders("POST");
    delete headers["Content-Type"]; // 멀티파트 boundary는 브라우저가 정한다
    const form = new FormData();
    form.append("file", file);
    const res = await fetch(`${BASE}bff/v1/approvals/documents/${docId}/attachments`, {
      method: "POST", credentials: "same-origin", headers, body: form,
    });
    if (!res.ok) {
      alert(`첨부파일 "${file.name}" 업로드가 거부되었습니다 (${res.status}). 허용 형식·20MB 이하·문서당 10개 이하인지 확인하세요.`);
      return false;
    }
    await refreshAll();
    return true;
  };

  const deleteApprovalAttachment = async (fileId: number): Promise<boolean> => {
    const res = await fetch(`${BASE}bff/v1/approvals/attachments/${fileId}`, { method: "DELETE", credentials: "same-origin", headers: requestHeaders("DELETE") });
    if (!res.ok) {
      alert(`첨부파일 삭제가 거부되었습니다 (${res.status}).`);
      return false;
    }
    await refreshAll();
    return true;
  };

  const downloadApprovalAttachment = async (fileId: number, name: string) => {
    const res = await fetch(`${BASE}bff/v1/approvals/attachments/${fileId}`, { credentials: "same-origin", headers: requestHeaders("GET") });
    if (!res.ok) {
      alert(res.status === 403
        ? "[서버 ABAC 차단] 문서 참여자가 아니거나 사외망/대외비 조건을 만족하지 않아 다운로드가 거부되었습니다."
        : `첨부파일을 내려받을 수 없습니다 (${res.status}).`);
      return;
    }
    const url = URL.createObjectURL(await res.blob());
    const a = document.createElement("a");
    a.href = url;
    a.download = name;
    a.click();
    URL.revokeObjectURL(url);
  };

  const addBoard = async (b: NewBoard) => {
    await api("/admin/boards", { method: "POST", body: JSON.stringify(b) });
    await refreshAll();
  };

  const loadBoardPosts = useCallback(async (boardId: number, query: BoardPostQuery = {}) => {
    const qs = new URLSearchParams();
    qs.set("page", String(query.page ?? 1));
    qs.set("size", String(query.size ?? 20));
    qs.set("field", query.field ?? "TITLE_CONTENT");
    if (query.q?.trim()) qs.set("q", query.q.trim());
    if (query.from) qs.set("from", query.from);
    if (query.to) qs.set("to", query.to);
    const result = mapPostPage(await api<Record<string, unknown>>(`/boards/${boardId}/posts?${qs.toString()}`));
    setBoardPage(result);
    return result;
  }, [api]);

  const loadPostDetail = useCallback(async (postId: number) =>
    mapPostDetail(await api<Record<string, unknown>>(`/boards/posts/${postId}`)), [api]);

  const addPost = async (boardId: number, p: BoardPostInput, file?: File) => {
    const created = await api<{ postId: number }>(`/boards/${boardId}/posts`, { method: "POST", body: JSON.stringify(p) });
    if (file) {
      // 멀티파트 업로드: Content-Type은 브라우저가 boundary와 함께 정하도록 비워 둔다 (CSRF·법인 헤더만 전달)
      const headers = requestHeaders("POST");
      delete headers["Content-Type"];
      const form = new FormData();
      form.append("file", file);
      const res = await fetch(`${BASE}bff/v1/boards/posts/${created.postId}/attachments`, {
        method: "POST", credentials: "same-origin", headers, body: form,
      });
      if (!res.ok) {
        alert(`게시글은 등록됐지만 첨부파일 업로드가 거부되었습니다 (${res.status}). 허용 형식·20MB 이하인지 확인하세요.`);
      }
    }
  };

  const updatePost = async (postId: number, p: BoardPostInput) => {
    await api(`/boards/posts/${postId}`, { method: "PUT", body: JSON.stringify(p) });
  };

  const deletePost = async (postId: number) => {
    await api(`/boards/posts/${postId}`, { method: "DELETE" });
  };

  const downloadAttachment = async (fileId: number, name: string) => {
    const res = await fetch(`${BASE}bff/v1/boards/attachments/${fileId}`, { credentials: "same-origin", headers: requestHeaders("GET") });
    if (!res.ok) {
      alert(res.status === 403
        ? "[서버 ABAC 차단] 사외망이거나 열람 조건(대외비: 정규직 + 사내망)을 만족하지 않아 다운로드가 거부되었습니다."
        : `첨부파일을 내려받을 수 없습니다 (${res.status}).`);
      return;
    }
    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = name;
    a.click();
    URL.revokeObjectURL(url);
  };

  const addComment = async (postId: number, content: string, isSecret: boolean) => {
    await api(`/boards/posts/${postId}/comments`, { method: "POST", body: JSON.stringify({ content, isSecret }) });
  };

  const logout = async () => {
    // 서버가 정한 로그아웃 뒤 주소(SSO에서는 포털)로 간다. 그룹웨어 첫 화면으로 가면 SSO로 바로 다시 로그인된다.
    let next = BASE;
    try {
      const res = await fetch(`${BASE}bff/v1/logout`, { method: "POST", credentials: "same-origin", headers: requestHeaders("POST") });
      if (res.redirected) next = res.url;
    } finally {
      window.location.href = next;
    }
  };

  const sendMail = async (to: string, subject: string, body: string) => {
    await api("/mail/send", { method: "POST", body: JSON.stringify({ to, subject, body }) });
    await refreshAll();
  };

  return (
    <GroupwareContext.Provider value={{
      backendConnected, currentUser, activeCompany, setActiveCompany, allowedCompanies, activeRole,
      internalNetwork, logout, userId, userName,
      signatureDataUrl, setSignatureDataUrl, formatUtcToLocal,
      forms, addApprovalForm, updateApprovalForm, loadFormCategories, loadOrg, loadOrgChart, loadDefaultLine, loadMyLines, saveMyLine, deleteMyLine, documents, draftDocument, updateDraft, discardDraft,
      uploadApprovalAttachment, deleteApprovalAttachment, downloadApprovalAttachment, decideDocument, downloadApprovalPdf,
      approvalCounts, loadApprovalBox, markReferenceRead, loadApprovalComments, addApprovalComment, deleteApprovalComment,
      loadApprovalHistory, withdrawDocument, redraftDocument, assignReceipt, completeReceipt, loadAgencies, createAgency, revokeAgency,
      loadRoleDepts, saveRoleDept, searchLookup, loadFormVersions, createFormVersion, updateFormVersion, publishFormVersion, retireFormVersion,
      loadAdminForms, cloneApprovalForm, importLegacyForms, upgradeFormsToV2,
      boards, addBoard, recentPosts, recentPostsTotal, boardPage, loadBoardPosts, loadPostDetail, addPost, updatePost, deletePost,
      downloadAttachment, addComment,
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
