import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  ApprovalBox, ApprovalComment, ApprovalDocument, ApprovalStep, FormFieldValues, OrgTree, SecurityLevel, useGroupware,
} from "../context/GroupwareContext";
import { ApprovalLineDialog, ApprovalLineValue, LINE_TYPE_LABEL, deptLabel as deptName, memberLabel } from "../components/ApprovalLineDialog";
import { FormPickerDialog } from "../components/FormPickerDialog";
import { DocumentHistoryTab } from "../components/DocumentHistoryTab";
import { AgencySettings } from "../components/AgencySettings";
import { missingRequired } from "../components/FormFields";
import { FormRenderer, draftDefs } from "../components/FormRenderer";
import { DocInfoPanel, retentionLabel } from "../components/DocInfoPanel";

const SEC_ORDER: SecurityLevel[] = ["PUBLIC", "INTERNAL", "CONFIDENTIAL"];

/** 기안 도구 막대 아이콘 (선 아이콘, 글자색을 따른다) */
const TOOL_ICON: Record<string, string> = {
  submit: "M4 20h4L19 9l-4-4L4 16v4zM13.5 6.5l4 4",
  save: "M12 4v10m0 0-4-4m4 4 4-4M5 15v4h14v-4",
  preview: "M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12zm10 3a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
  cancel: "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM9 9l6 6m0-6-6 6",
  info: "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 8v5m0 3v.01",
};
const ToolIcon: React.FC<{ name: string }> = ({ name }) => (
  <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <path d={TOOL_ICON[name]} />
  </svg>
);

/** 왼쪽 문서함 메뉴 (운영 그룹웨어의 결재하기·개인 문서함·부서 문서함 구성). unread = 내가 아직 안 읽은 참조/열람만 */
type NavItem = { box: ApprovalBox; label: string; unread?: boolean };
const NAV: { group: string; items: NavItem[] }[] = [
  { group: "결재하기", items: [
    { box: "TODO", label: "결재 대기 문서" },
    { box: "REFERENCE", label: "참조/열람 대기 문서", unread: true },
    { box: "UPCOMING", label: "결재 예정 문서" },
  ] },
  { group: "개인 문서함", items: [
    { box: "DRAFTED", label: "기안 문서함" },
    { box: "TEMP", label: "임시 저장함" },
    { box: "DECIDED", label: "결재 문서함" },
    { box: "REFERENCE", label: "참조/열람 문서함" },
  ] },
  { group: "부서 문서함", items: [
    { box: "DEPT_DONE", label: "기안 완료함" },
    { box: "RECEIVED", label: "수신 문서함" },
  ] },
];
const isRefStep = (s: ApprovalStep) => s.stepType === "REFERENCE" || s.stepType === "VIEWER" || s.stepType === "DEPT_REFERENCE";
/** 결재란·순서 진행에 들어가는 단계 (후결·참조류 제외) */
const isOrderedStep = (s: ApprovalStep) => s.stepType === "APPROVAL" || s.stepType === "AGREEMENT";
/** 처리 기한 표시 (서버 판정값). 정상·없음은 표시하지 않는다 */
const DELAY_BADGE: Partial<Record<ApprovalDocument["delay"], [string, string]>> = {
  AT_RISK: ["기한 임박", "badge-amber"], OVERDUE: ["기한 초과", "badge-red"],
};
const RECEIPT_STATUS: Record<string, string> = { WAITING: "결재 대기", RECEIVED: "미접수", ASSIGNED: "접수(처리 중)", DONE: "처리 완료", CANCELLED: "취소" };
const DOC_STATUS: Record<ApprovalDocument["status"], [string, string]> = {
  DRAFT: ["임시 저장", "badge-slate"], IN_PROGRESS: ["진행중", "badge-amber"], APPROVED: ["완료", "badge-green"], REJECTED: ["반려", "badge-red"],
};
type SortCol = "created" | "done" | "form" | "title" | "drafter" | "docNo";

/** 결재란 도장 글자 (대기는 빈 칸) */
const STAMP: Partial<Record<ApprovalStep["decisionStatus"], string>> = {
  APPROVED: "승인", ARBITRARY_APPROVED: "전결", DELEGATED: "대결", REJECTED: "반려", AGREED: "합의", DISAGREED: "반대",
};

const STEP_TYPE_LABEL: Record<string, string> = {
  APPROVAL: "결재", AGREEMENT: "합의", POST_APPROVAL: "후결", REFERENCE: "참조", VIEWER: "열람", DEPT_REFERENCE: "부서참조",
};

const STATUS_LABEL: Record<string, string> = {
  PENDING: "대기", APPROVED: "승인", REJECTED: "반려", DELEGATED: "대결", ARBITRARY_APPROVED: "전결",
  AGREED: "합의", DISAGREED: "반대", UNREAD: "안 읽음", READ: "읽음",
  WAITING: "결재 완료 후", POST_APPROVED: "후결 확인", SKIPPED: "건너뜀",
};

const statusBadge = (s: ApprovalStep["decisionStatus"]) =>
  ["APPROVED", "ARBITRARY_APPROVED", "AGREED", "DELEGATED", "READ", "POST_APPROVED"].includes(s) ? "badge-green"
    : ["REJECTED", "DISAGREED"].includes(s) ? "badge-red" : ["SKIPPED", "WAITING"].includes(s) ? "badge-slate" : "badge-amber";

/** [전자결재 모듈] — 문서함 · 기안(합의·참조 지정) · 결재/합의 처리 · 전자서명 · ABAC PDF 출력 */
export const ApprovalPage: React.FC = () => {
  const {
    activeCompany, internalNetwork, userId, currentUser,
    forms, draftDocument, updateDraft, discardDraft, decideDocument, downloadApprovalPdf,
    uploadApprovalAttachment, deleteApprovalAttachment, downloadApprovalAttachment,
    approvalCounts, loadApprovalBox, loadOrg, loadDefaultLine, markReferenceRead,
    loadApprovalComments, addApprovalComment, deleteApprovalComment,
    withdrawDocument, redraftDocument, assignReceipt, completeReceipt,
    signatureDataUrl, setSignatureDataUrl, formatUtcToLocal,
  } = useGroupware();

  const [subTab, setSubTab] = useState<"inbox" | "draft" | "sign" | "agency">("inbox");
  const [box, setBox] = useState<ApprovalBox>("TODO");
  const [boxDocs, setBoxDocs] = useState<ApprovalDocument[]>([]);
  const [selectedDocId, setSelectedDocId] = useState<number | null>(null);
  // 목록: 참조/열람 대기만, 구분(참조/열람), 검색, 정렬, 쪽
  const [unreadOnly, setUnreadOnly] = useState(false);
  const [kind, setKind] = useState<"ALL" | "REFERENCE" | "VIEWER">("ALL");
  const [query, setQuery] = useState("");
  const [sort, setSort] = useState<{ col: SortCol; desc: boolean }>({ col: "created", desc: true });
  const [pageSize, setPageSize] = useState(20);
  const [page, setPage] = useState(0);
  const [sideTab, setSideTab] = useState<"line" | "ref" | "info" | "history">("line");
  /** 공문 접수 때 고른 담당자 (수신 행별) */
  const [assignee, setAssignee] = useState<Record<number, string>>({});
  const [decisionComment, setDecisionComment] = useState("");
  const [decisionError, setDecisionError] = useState("");
  const decisionInputRef = useRef<HTMLTextAreaElement | null>(null);
  const [comments, setComments] = useState<ApprovalComment[]>([]);
  const [commentText, setCommentText] = useState("");

  // 기안 작성 폼 상태 (결재선은 양식 기본값에서 시작해 기안자가 결재 정보 창에서 바꾼다)
  const availableForms = forms.filter((f) => f.companyCode === "ALL" || f.companyCode === activeCompany);
  /** 고른 양식 (없으면 "새 결재 진행" 때 양식 선택 창을 연다) */
  const [selectedFormId, setSelectedFormId] = useState<number | null>(null);
  const selectedForm = availableForms.find((f) => f.formId === selectedFormId) ?? null;
  const [pickerOpen, setPickerOpen] = useState(false);
  const [previewOpen, setPreviewOpen] = useState(false);
  const [fieldValues, setFieldValues] = useState<FormFieldValues>({});
  const [submitOpen, setSubmitOpen] = useState(false);
  const [opinion, setOpinion] = useState("");
  const [draftTitle, setDraftTitle] = useState("");
  const [draftContent, setDraftContent] = useState("");
  const [draftSec, setDraftSec] = useState<SecurityLevel>("INTERNAL");
  const [org, setOrg] = useState<OrgTree | null>(null);
  const EMPTY_LINE: ApprovalLineValue = { line: [], agreementMode: "SEQUENTIAL", referenceIds: [], viewerIds: [], deptReferenceIds: [], receiverDeptIds: [] };
  const [lineValue, setLineValue] = useState<ApprovalLineValue>(EMPTY_LINE);
  /** 지금 결재선이 어느 양식의 기본값에서 왔는지 (다른 양식을 고르면 그 양식 기본값으로 바꾼다) */
  const [lineFormId, setLineFormId] = useState<number | null>(null);
  /** S04 보완 C: 기본 결재선을 못 풀었을 때 서버 사유 (예: 총무팀 역할 매핑 없음 422) */
  const [lineError, setLineError] = useState("");
  const [lineDialogOpen, setLineDialogOpen] = useState(false);
  const [urgent, setUrgent] = useState(false);
  /** S03.1 문서정보: 공개여부·보존연한(null = 양식 기본값). 상신 뒤에는 서버가 변경을 막는다 */
  const [docMeta, setDocMeta] = useState<{ isPublic: boolean; retentionYears: number | null }>({ isPublic: false, retentionYears: null });
  /** 기안 화면 우측 사이드바 탭 */
  const [composeTab, setComposeTab] = useState<"line" | "info">("line");
  /** 임시 저장 문서를 이어서 작성 중이면 그 docId (저장·상신이 PUT 으로 간다) */
  const [editingDocId, setEditingDocId] = useState<number | null>(null);
  const [pendingFiles, setPendingFiles] = useState<File[]>([]);
  const [existingFiles, setExistingFiles] = useState<ApprovalDocument["attachments"]>([]);

  // 전자서명 캔버스 Ref
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const [drawing, setDrawing] = useState(false);

  const reloadBox = useCallback(async (target: ApprovalBox) => {
    try {
      setBoxDocs(await loadApprovalBox(target));
    } catch {
      setBoxDocs([]);
    }
  }, [loadApprovalBox]);

  useEffect(() => { if (subTab === "inbox") void reloadBox(box); }, [subTab, box, activeCompany, approvalCounts, reloadBox]);

  // 조직도: 기안 결재선 표시와 공문 접수 담당자 선택에 쓴다
  useEffect(() => {
    if (subTab !== "draft" && subTab !== "inbox") return;
    loadOrg().then(setOrg).catch(() => setOrg(null));
  }, [subTab, activeCompany, loadOrg]);

  useEffect(() => {
    if (subTab !== "draft" || selectedFormId == null || lineFormId === selectedFormId) return;
    setLineFormId(selectedFormId);
    setLineError("");
    loadDefaultLine(selectedFormId)
      .then((line) => setLineValue((v) => ({ ...v, line })))
      .catch((e) => {
        setLineValue((v) => ({ ...v, line: [] }));
        setLineError(e instanceof Error ? e.message : String(e));
      });
  }, [subTab, selectedFormId, lineFormId, loadDefaultLine]);

  const selectedDoc = boxDocs.find((d) => d.docId === selectedDocId) ?? null;
  const orderedSteps = selectedDoc?.steps.filter(isOrderedStep) ?? [];
  const postSteps = selectedDoc?.steps.filter((s) => s.stepType === "POST_APPROVAL") ?? [];
  const referenceSteps = selectedDoc?.steps.filter(isRefStep) ?? [];
  const currentStep = orderedSteps.find((s) => s.stepOrder === selectedDoc?.currentStepOrder);
  /** 내 참조 행: 개인 참조·열람, 또는 내 부서가 지정된 부서 참조 */
  const isMyRef = (s: ApprovalStep) => isRefStep(s)
    && (s.approverId === userId || (s.stepType === "DEPT_REFERENCE" && !!currentUser?.deptId && s.targetDeptId === currentUser.deptId));
  const myUnreadReference = referenceSteps.find((s) => isMyRef(s) && s.decisionStatus === "UNREAD");
  // 후결 차례: 완료 문서의 대기 후결 (본인 또는 대결자 여부는 서버가 판정)
  const pendingPost = selectedDoc?.status === "APPROVED" ? postSteps.find((s) => s.decisionStatus === "PENDING") : undefined;
  const isMine = !!selectedDoc && selectedDoc.drafterId === userId;
  // 결재 단계 입력 항목: 서버가 판정한 editable_fields 가 있을 때만 (결재함 차례 문서). 값은 처리 요청에 함께 보내고 서버가 다시 확인한다
  const stepEditable = selectedDoc && selectedDoc.status === "IN_PROGRESS" && box === "TODO" ? selectedDoc.editableFields : [];
  const [stepValues, setStepValues] = useState<FormFieldValues>({});
  // 다른 문서를 열 때만 초기화 (목록 새로고침마다 입력 중인 값을 지우지 않게)
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { setStepValues(selectedDoc?.fields ?? {}); }, [selectedDoc?.docId]);
  const isTempBox = box === "TEMP";

  // 참조자가 문서를 열면 읽음 처리
  useEffect(() => {
    if (selectedDoc && myUnreadReference) void markReferenceRead(selectedDoc.docId);
  }, [selectedDoc?.docId, myUnreadReference, markReferenceRead]); // eslint-disable-line react-hooks/exhaustive-deps

  // 문서를 바꾸면 입력·댓글을 비우고, 상신된 문서면 댓글을 불러온다
  const commentsOn = !!selectedDoc && selectedDoc.status !== "DRAFT" && !selectedDoc.masked;
  useEffect(() => {
    setDecisionComment(""); setDecisionError(""); setCommentText(""); setComments([]); setSideTab("line");
    if (commentsOn && selectedDoc) loadApprovalComments(selectedDoc.docId).then(setComments).catch(() => setComments([]));
  }, [selectedDoc?.docId, commentsOn, loadApprovalComments]); // eslint-disable-line react-hooks/exhaustive-deps

  const resetCompose = () => {
    setEditingDocId(null);
    setDraftTitle("");
    setDraftContent("");
    setLineValue(EMPTY_LINE);
    setLineFormId(null);
    setUrgent(false);
    setDocMeta({ isPublic: false, retentionYears: null });
    setComposeTab("line");
    setPendingFiles([]);
    setExistingFiles([]);
    setFieldValues({});
    setOpinion("");
    setDraftSec("INTERNAL");
    setSelectedFormId(null);
  };

  /** 작성 중인 내용이 있는지 (버리기 전에 확인한다) */
  const composeDirty = editingDocId != null || !!draftTitle.trim() || !!draftContent.trim()
    || Object.keys(fieldValues).length > 0 || pendingFiles.length > 0;

  /** "새 결재 진행": 매번 빈 문서에서 양식 선택 창부터. 쓰던 내용이 있으면 버릴지 묻고, 아니면 그 문서로 돌아간다 */
  const startNewDraft = () => {
    setSubTab("draft");
    if (composeDirty && !window.confirm("작성 중인 내용을 버리고 새 결재를 시작할까요?")) return;
    resetCompose();
    setPickerOpen(true);
  };

  /** 도구 막대 「취소」: 작성 중인 내용을 버리고 문서함으로 (서버에 저장된 임시 저장본은 그대로 남는다) */
  const cancelCompose = () => {
    if (composeDirty && !window.confirm("작성 중인 내용을 버리고 나갈까요? (임시 저장한 문서는 임시 저장함에 남습니다)")) return;
    resetCompose();
    setSubTab("inbox");
  };

  const pickForm = (formId: number) => {
    // 다른 양식이면 항목 구성이 달라지므로 입력값을 비운다
    if (formId !== selectedFormId) setFieldValues({});
    // 양식 최소 보안등급보다 낮으면 서버가 거부하므로 올려 둔다 (예: 설비투자 품의서 = CONFIDENTIAL)
    const min = availableForms.find((f) => f.formId === formId)?.minSecurityLevel ?? "PUBLIC";
    if (SEC_ORDER.indexOf(draftSec) < SEC_ORDER.indexOf(min)) setDraftSec(min);
    setSelectedFormId(formId);
    setPickerOpen(false);
  };

  const deptLabel = org?.departments.find((d) => d.deptId === currentUser?.deptId)?.deptName ?? currentUser?.deptId ?? "-";

  const formatSize = (bytes: number) =>
    bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(1)}MB` : bytes === 0 ? "0KB" : `${Math.max(1, Math.round(bytes / 1024))}KB`;

  const removeExistingFile = async (fileId: number) => {
    if (await deleteApprovalAttachment(fileId)) setExistingFiles((fs) => fs.filter((f) => f.fileId !== fileId));
  };

  const saveDraftForm = async (saveAsDraft: boolean) => {
    const form = selectedForm;
    if (!form) { setPickerOpen(true); return; }
    if (!draftTitle.trim()) { alert("제목을 입력하세요."); return; }
    if (lineValue.line.length === 0) { alert("결재선을 지정하세요."); return; }
    const req = {
      formId: form.formId,
      title: draftTitle,
      content: draftContent,
      fields: fieldValues,
      opinion: saveAsDraft ? "" : opinion,
      securityLevel: draftSec,
      urgent,
      isPublic: docMeta.isPublic,
      retentionYears: docMeta.retentionYears,
      line: lineValue.line,
      agreementMode: lineValue.agreementMode,
      referenceUserIds: lineValue.referenceIds,
      viewerUserIds: lineValue.viewerIds,
      deptReferenceIds: lineValue.deptReferenceIds,
      // 수신처가 있으면 공문으로 상신한다
      docKind: (lineValue.receiverDeptIds.length > 0 ? "OUTBOUND" : "INTERNAL") as "INTERNAL" | "OUTBOUND",
      receiverDeptIds: lineValue.receiverDeptIds,
      saveAsDraft,
    };
    const send = (r: typeof req) => (editingDocId == null ? draftDocument(r) : updateDraft(editingDocId, r));
    // 첨부가 있으면 먼저 임시 저장으로 문서를 만들고(또는 갱신하고) 업로드한 뒤, 상신이면 PUT 으로 상신한다
    const docId = await send(pendingFiles.length > 0 ? { ...req, saveAsDraft: true } : req);
    if (docId == null) return;
    if (pendingFiles.length > 0) {
      const failed: File[] = [];
      for (const f of pendingFiles) if (!(await uploadApprovalAttachment(docId, f))) failed.push(f);
      if (failed.length > 0) {
        // 상신하지 않고 임시 저장 상태로 남긴다. 실패한 파일만 남겨 다시 시도할 수 있게 한다.
        setEditingDocId(docId);
        setPendingFiles(failed);
        return;
      }
      if (!saveAsDraft && (await updateDraft(docId, req)) == null) { setEditingDocId(docId); setPendingFiles([]); return; }
    }
    resetCompose();
    setSubmitOpen(false);
    setSelectedDocId(null);
    setBox(saveAsDraft ? "TEMP" : "DRAFTED");
    setSubTab("inbox");
  };

  /** "결재요청": 입력을 확인한 뒤 기안의견·긴급을 받는 창을 연다 (실제 상신은 그 창에서) */
  const handleDraftSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedForm) { setPickerOpen(true); return; }
    if (!draftTitle.trim()) { alert("제목을 입력하세요."); return; }
    // 기안자가 입력하는 항목만 필수 확인 (기안 단계 숨김·읽기 전용 항목은 뒤 단계에서 채운다)
    const missing = missingRequired(draftDefs(selectedForm.fields, selectedForm.permissions), fieldValues);
    if (missing) { alert(`${missing}을(를) 입력하세요.`); return; }
    if (selectedForm.fields.length === 0 && !draftContent.trim()) { alert("기안 내용을 입력하세요."); return; }
    if (lineValue.line.length === 0) { alert("결재선을 지정하세요."); return; }
    setSubmitOpen(true);
  };

  const continueDraft = (d: ApprovalDocument) => {
    setSelectedFormId(d.formId);
    setDraftTitle(d.title);
    setDraftContent(d.content);
    setFieldValues(d.fields);
    setDraftSec(d.securityLevel);
    setUrgent(d.urgent);
    setDocMeta({ isPublic: d.isPublic, retentionYears: d.retentionYears });
    // 결재선이 저장돼 있으면 그대로, 옛 임시 저장본(합의자만 저장)이면 양식 기본값을 다시 불러온다
    setLineValue({
      line: d.draftLine?.line ?? [],
      agreementMode: d.draftLine?.agreementMode ?? "SEQUENTIAL",
      referenceIds: d.draftLine?.referenceUserIds ?? [],
      viewerIds: d.draftLine?.viewerUserIds ?? [],
      deptReferenceIds: d.draftLine?.deptReferenceIds ?? [],
      receiverDeptIds: d.draftLine?.receiverDeptIds ?? [],
    });
    setLineFormId(d.draftLine?.line ? d.formId : null);
    setEditingDocId(d.docId);
    setExistingFiles(d.attachments);
    setPendingFiles([]);
    setSubTab("draft");
  };

  /** 회수: 첫 결재자가 처리하기 전이면 임시 저장함으로 돌아온다 (가능 여부는 서버가 판정, 409) */
  const withdraw = async (d: ApprovalDocument) => {
    if (!confirm(`"${d.title}" 문서를 회수하시겠습니까? 임시 저장함으로 돌아갑니다.`)) return;
    if (await withdrawDocument(d.docId)) { setSelectedDocId(null); setBox("TEMP"); }
  };

  /** 재기안: 완료·반려 문서를 복사한 새 임시 저장 문서를 바로 이어서 작성한다 */
  const redraft = async (d: ApprovalDocument) => {
    const newId = await redraftDocument(d.docId);
    if (newId == null) return;
    const copy = (await loadApprovalBox("TEMP")).find((x) => x.docId === newId);
    setSelectedDocId(null);
    if (copy) continueDraft(copy); else setBox("TEMP");
  };

  const assign = async (receiptId: number) => {
    const who = assignee[receiptId] || userId;
    await assignReceipt(receiptId, who);
  };

  const removeDraft = async (d: ApprovalDocument) => {
    if (!confirm(`임시 저장 문서 "${d.title}"을(를) 삭제하시겠습니까?`)) return;
    if (await discardDraft(d.docId)) setSelectedDocId(null);
  };

  const decide = async (action: "APPROVE" | "REJECT" | "DELEGATE" | "ARBITRARY") => {
    if (!selectedDoc) return;
    if (action === "REJECT" && !decisionComment.trim()) {
      setDecisionError(`${currentStep?.stepType === "AGREEMENT" ? "반대" : "반려"} 사유를 입력하세요.`);
      decisionInputRef.current?.focus();
      return;
    }
    setDecisionError("");
    // 반려에는 항목 값을 싣지 않는다. 그 밖의 처리는 이 단계 편집 항목만 골라 보낸다
    const fields = action !== "REJECT" && stepEditable.length > 0
      ? Object.fromEntries(stepEditable.filter((k) => k in stepValues).map((k) => [k, stepValues[k]]))
      : undefined;
    if (await decideDocument(selectedDoc.docId, action, decisionComment.trim(), fields)) setDecisionComment("");
  };

  const postComment = async () => {
    if (!selectedDoc || !commentText.trim()) return;
    try {
      setComments(await addApprovalComment(selectedDoc.docId, commentText.trim()));
      setCommentText("");
    } catch (e) {
      alert(`댓글을 등록하지 못했습니다: ${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const removeComment = async (c: ApprovalComment) => {
    if (!selectedDoc || !confirm("이 댓글을 삭제하시겠습니까?")) return;
    try {
      await deleteApprovalComment(c.commentId);
      setComments(await loadApprovalComments(selectedDoc.docId));
    } catch (e) {
      alert(`댓글을 삭제하지 못했습니다: ${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const handlePdfExport = () => {
    if (!selectedDoc) return;
    if (!internalNetwork && selectedDoc.securityLevel !== "PUBLIC") {
      alert("[ABAC 차단] 사외망 환경에서는 내부/대외비 결재 문서 PDF 다운로드가 차단됩니다.");
      return;
    }
    void downloadApprovalPdf(selectedDoc.docId, selectedDoc.docNo ?? String(selectedDoc.docId));
  };

  // 전자서명 캔버스 드로잉
  const startDraw = (e: React.MouseEvent<HTMLCanvasElement>) => {
    const ctx = canvasRef.current?.getContext("2d");
    if (!ctx || !canvasRef.current) return;
    const rect = canvasRef.current.getBoundingClientRect();
    ctx.beginPath();
    ctx.moveTo(e.clientX - rect.left, e.clientY - rect.top);
    setDrawing(true);
  };
  const draw = (e: React.MouseEvent<HTMLCanvasElement>) => {
    if (!drawing || !canvasRef.current) return;
    const ctx = canvasRef.current.getContext("2d");
    if (!ctx) return;
    const rect = canvasRef.current.getBoundingClientRect();
    ctx.lineWidth = 2.2;
    ctx.strokeStyle = "#0f172a";
    ctx.lineTo(e.clientX - rect.left, e.clientY - rect.top);
    ctx.stroke();
  };
  const saveSignature = async () => {
    if (!canvasRef.current) return;
    const saved = await setSignatureDataUrl(canvasRef.current.toDataURL("image/png"));
    alert(saved
      ? "전자서명이 등록되었습니다."
      : "서명을 저장하지 못했습니다. 서명을 그린 뒤 다시 시도하세요 (빈 서명·512KB 초과는 거부됩니다).");
  };
  const clearCanvas = () => {
    const ctx = canvasRef.current?.getContext("2d");
    if (ctx && canvasRef.current) ctx.clearRect(0, 0, canvasRef.current.width, canvasRef.current.height);
  };

  const boxCount = (key: ApprovalBox) =>
    key === "TODO" ? approvalCounts.todo
      : key === "UPCOMING" ? approvalCounts.upcoming
      : key === "REFERENCE" ? approvalCounts.referenceUnread
      : key === "TEMP" ? approvalCounts.temp
      : key === "RECEIVED" ? approvalCounts.received : 0;


  const navCount = (it: NavItem) =>
    it.unread ? approvalCounts.referenceUnread : it.box === "REFERENCE" ? 0 : boxCount(it.box);
  const openNav = (it: NavItem) => {
    setBox(it.box); setUnreadOnly(!!it.unread); setSubTab("inbox");
    setSelectedDocId(null); setKind("ALL"); setQuery(""); setPage(0);
  };
  const isActive = (it: NavItem) => subTab === "inbox" && box === it.box && (it.box !== "REFERENCE" || !!it.unread === unreadOnly);
  const navLabel = NAV.flatMap((g) => g.items).find(isActive)?.label ?? "";

  const myRefStep = (d: ApprovalDocument) => d.steps.find(isMyRef);
  const doneAt = (d: ApprovalDocument) => d.completedAtUtc ?? "";
  const day = (utc: string) => (utc ? formatUtcToLocal(utc).slice(0, 12).replace(/\. /g, "-") : "");
  const sortKey: Record<SortCol, (d: ApprovalDocument) => string> = {
    created: (d) => d.createdAtUtc, done: doneAt, form: (d) => d.formName, title: (d) => d.title,
    drafter: (d) => d.drafterName, docNo: (d) => d.docNo ?? "",
  };
  // shortcut: 검색·정렬·쪽 나누기는 브라우저에서 한다(서버가 문서함 전체를 준다). 문서함이 수천 건이 되면 서버 쪽 나누기로 바꾼다.
  const q = query.trim().toLowerCase();
  const rows = boxDocs
    .filter((d) => box !== "REFERENCE" || ((!unreadOnly || myRefStep(d)?.decisionStatus === "UNREAD") && (kind === "ALL" || myRefStep(d)?.stepType === kind)))
    .filter((d) => !q || [d.title, d.formName, d.drafterName, d.docNo ?? ""].some((x) => x.toLowerCase().includes(q)))
    .sort((a, b) => sortKey[sort.col](a).localeCompare(sortKey[sort.col](b), "ko") * (sort.desc ? -1 : 1));
  const pageCount = Math.max(1, Math.ceil(rows.length / pageSize));
  const curPage = Math.min(page, pageCount - 1);
  const pageRows = rows.slice(curPage * pageSize, (curPage + 1) * pageSize);
  const pageStart = Math.floor(curPage / 10) * 10;
  const th = (col: SortCol, label: string) => (
    <th aria-sort={sort.col === col ? (sort.desc ? "descending" : "ascending") : "none"}>
      <button type="button" className="appr-sort" onClick={() => setSort((x) => ({ col, desc: x.col === col ? !x.desc : col === "created" || col === "done" }))}>
        {label} {sort.col === col ? (sort.desc ? "▾" : "▴") : "↕"}
      </button>
    </th>
  );

  return (
    <div className="appr-layout">
      <nav className="appr-nav" aria-label="전자결재 메뉴">
        <button type="button" className="btn appr-new" onClick={startNewDraft}>새 결재 진행</button>
        {NAV.map((g) => (
          <div key={g.group} className="appr-nav-section">
            <div className="appr-nav-group">{g.group}</div>
            {g.items.map((it) => (
              <button key={it.label} type="button" className={`appr-nav-item ${isActive(it) ? "active" : ""}`} aria-current={isActive(it) ? "page" : undefined} onClick={() => openNav(it)}>
                {it.label}{navCount(it) > 0 && <span className="appr-nav-count">{navCount(it)}</span>}
              </button>
            ))}
          </div>
        ))}
        <div className="appr-nav-section">
          <div className="appr-nav-group">설정</div>
          <button type="button" className={`appr-nav-item ${subTab === "sign" ? "active" : ""}`} onClick={() => setSubTab("sign")}>전자서명 관리</button>
          <button type="button" className={`appr-nav-item ${subTab === "agency" ? "active" : ""}`} onClick={() => setSubTab("agency")}>부재·대결 설정</button>
        </div>
      </nav>

      <div className="appr-main">
      {subTab === "inbox" && (!selectedDoc ? (
        <div className="card">
          <div className="card-header">
            <span className="card-title">{navLabel} <small style={{ color: "#64748b", fontWeight: 400 }}>({activeCompany}, {rows.length}건)</small></span>
            <div style={{ display: "flex", gap: 8 }}>
              <input value={query} onChange={(e) => { setQuery(e.target.value); setPage(0); }} placeholder="제목·양식·기안자·문서번호" aria-label="문서 검색" />
              <select value={pageSize} onChange={(e) => { setPageSize(Number(e.target.value)); setPage(0); }} aria-label="쪽당 문서 수">
                {[10, 20, 50].map((n) => <option key={n} value={n}>{n}</option>)}
              </select>
            </div>
          </div>
          {box === "REFERENCE" && (
            <div className="tabs">
              {([["ALL", "전체"], ["REFERENCE", "참조"], ["VIEWER", "열람"]] as const).map(([k, l]) => (
                <button key={k} type="button" className={`tab-btn ${kind === k ? "active" : ""}`} onClick={() => { setKind(k); setPage(0); }}>{l}</button>
              ))}
            </div>
          )}
          {rows.length === 0 ? (
            <p style={{ color: "#64748b" }}>문서가 없습니다.</p>
          ) : (
            <div style={{ overflowX: "auto" }}>
            <table className="table appr-table">
              <thead>
                <tr>
                  {th("created", "기안일")}{th("done", "완료일")}
                  {box === "REFERENCE" && <th>구분</th>}
                  {th("form", "결재양식")}<th>긴급</th>{th("title", "제목")}<th>첨부</th>{th("drafter", "기안자")}{th("docNo", "문서번호")}<th>결재상태</th>
                </tr>
              </thead>
              <tbody>
                {pageRows.map((d) => {
                  const ref = myRefStep(d);
                  return (
                    <tr key={d.docId} className={ref?.decisionStatus === "UNREAD" ? "appr-unread" : undefined}>
                      <td>{day(d.createdAtUtc)}</td>
                      <td>{day(doneAt(d))}</td>
                      {box === "REFERENCE" && <td>{ref ? STEP_TYPE_LABEL[ref.stepType] : ""}</td>}
                      <td>{d.formName}</td>
                      <td>{d.urgent && <span className="badge badge-red">긴급</span>}</td>
                      <td className="appr-title">
                        <button type="button" className="appr-link" onClick={() => setSelectedDocId(d.docId)}>{d.title}</button>
                        {d.securityLevel === "CONFIDENTIAL" && <span className="badge badge-red" style={{ marginLeft: 6 }}>대외비</span>}
                      </td>
                      <td>{d.attachments.length > 0 ? `📎 ${d.attachments.length}` : ""}</td>
                      <td>{d.drafterName}</td>
                      <td>{d.docNo ?? "-"}</td>
                      <td>
                        <span className={`badge ${DOC_STATUS[d.status]?.[1] ?? "badge-slate"}`}>{DOC_STATUS[d.status]?.[0] ?? d.status}</span>
                        {DELAY_BADGE[d.delay] && <span className={`badge ${DELAY_BADGE[d.delay]![1]}`} style={{ marginLeft: 4 }}>{DELAY_BADGE[d.delay]![0]}</span>}
                        {d.docKind === "OUTBOUND" && <span className="badge badge-slate" style={{ marginLeft: 4 }}>공문</span>}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
            </div>
          )}
          {pageCount > 1 && (
            <nav className="appr-pager" aria-label="쪽 이동">
              <button type="button" className="btn btn-sm" disabled={curPage === 0} onClick={() => setPage(0)} aria-label="처음">«</button>
              <button type="button" className="btn btn-sm" disabled={curPage === 0} onClick={() => setPage(curPage - 1)} aria-label="이전">‹</button>
              {Array.from({ length: Math.min(10, pageCount - pageStart) }, (_, i) => pageStart + i).map((n) => (
                <button key={n} type="button" className={`btn btn-sm ${n === curPage ? "btn-primary" : ""}`} aria-current={n === curPage ? "page" : undefined} onClick={() => setPage(n)}>{n + 1}</button>
              ))}
              <button type="button" className="btn btn-sm" disabled={curPage >= pageCount - 1} onClick={() => setPage(curPage + 1)} aria-label="다음">›</button>
              <button type="button" className="btn btn-sm" disabled={curPage >= pageCount - 1} onClick={() => setPage(pageCount - 1)} aria-label="끝">»</button>
            </nav>
          )}
        </div>
      ) : (
            <div className="card">
              <div className="appr-doc-bar">
                <div>
                  <span className="appr-doc-title">{selectedDoc.masked ? "[대외비 문서]" : selectedDoc.title}</span>
                  <small className="appr-doc-form">in {selectedDoc.formName}</small>
                  {selectedDoc.urgent && <span className="badge badge-red" style={{ marginLeft: 8 }}>긴급</span>}
                  {selectedDoc.securityLevel === "CONFIDENTIAL" && <span className="badge badge-red" style={{ marginLeft: 6 }}>대외비</span>}
                </div>
                <div style={{ display: "flex", gap: 6 }}>
                  {isTempBox && selectedDoc.status === "DRAFT" && !selectedDoc.masked ? (
                    <>
                      <button type="button" className="btn btn-sm btn-primary" onClick={() => continueDraft(selectedDoc)}>이어서 작성</button>
                      <button type="button" className="btn btn-sm btn-danger" onClick={() => void removeDraft(selectedDoc)}>삭제</button>
                    </>
                  ) : !selectedDoc.masked && (
                    <>
                      {isMine && selectedDoc.status === "IN_PROGRESS" && (
                        <button type="button" className="btn btn-sm btn-warning" onClick={() => void withdraw(selectedDoc)}>회수</button>
                      )}
                      {isMine && (selectedDoc.status === "APPROVED" || selectedDoc.status === "REJECTED") && (
                        <button type="button" className="btn btn-sm" onClick={() => void redraft(selectedDoc)}>재기안</button>
                      )}
                      <button type="button" className="btn btn-sm" onClick={handlePdfExport}>PDF 출력</button>
                      {/* 화면에 보이는 문서(서버가 숨김 항목을 이미 뺀 것)를 그대로 인쇄한다 */}
                      <button type="button" className="btn btn-sm" onClick={() => window.print()}>인쇄</button>
                    </>
                  )}
                  <button type="button" className="btn btn-sm" onClick={() => setSelectedDocId(null)}>☰ 목록</button>
                </div>
              </div>
              {selectedDoc.masked ? (
                <div className="security-banner">
                  <strong>[ABAC 접근 차단 — 대외비 문서]</strong><br />
                  대외비(CONFIDENTIAL) 문서({selectedDoc.docNo ?? "임시 저장"})는 정규직 + 사내망/VPN 접속에서만 제목·내용을 볼 수 있습니다. 서버가 내용을 가렸습니다.
                </div>
              ) : (
                <div className="appr-doc-body">
                  <div>
                  <div className="appr-paper">
                    {selectedDoc.formLayout?.paper === "A4_LANDSCAPE" && <style>{"@page { size: A4 landscape; }"}</style>}
                    <h2 className="appr-paper-title">{selectedDoc.formLayout?.header?.title || selectedDoc.formName}</h2>
                    <div className="appr-paper-head">
                      <table className="appr-info">
                        <tbody>
                          <tr><th>기안자</th><td>{selectedDoc.drafterName}</td></tr>
                          <tr><th>소속</th><td>{selectedDoc.deptName}</td></tr>
                          <tr><th>기안일</th><td>{day(selectedDoc.createdAtUtc)}</td></tr>
                          <tr><th>문서번호</th><td>{selectedDoc.docNo ?? "-"}</td></tr>
                        </tbody>
                      </table>
                      <div className="appr-stamp-tables">
                        {([["결재", orderedSteps.filter((x) => x.stepType !== "AGREEMENT")], ["합의", orderedSteps.filter((x) => x.stepType === "AGREEMENT")]] as const)
                          .filter(([, list]) => list.length > 0)
                          .map(([label, list]) => (
                            <table key={label} className="appr-stamps">
                              <tbody>
                                <tr>
                                  <th rowSpan={4} className="appr-stamps-label">{label.split("").map((ch) => <div key={ch}>{ch}</div>)}</th>
                                  {label === "결재" && <td className="appr-stamp-head">{selectedDoc.drafterTitle || "기안"}</td>}
                                  {list.map((x) => <td key={`h-${x.stepOrder}-${x.approverId}`} className="appr-stamp-head">{x.approverTitle || STEP_TYPE_LABEL[x.stepType]}</td>)}
                                </tr>
                                <tr>
                                  {label === "결재" && <td className="appr-stamp-cell">{selectedDoc.status !== "DRAFT" && <span className="appr-stamp">상신</span>}</td>}
                                  {list.map((x) => (
                                    <td key={`s-${x.stepOrder}-${x.approverId}`} className={`appr-stamp-cell ${selectedDoc.status === "IN_PROGRESS" && selectedDoc.currentStepOrder === x.stepOrder ? "current" : ""}`}>
                                      {STAMP[x.decisionStatus] && <span className={`appr-stamp ${x.decisionStatus === "REJECTED" || x.decisionStatus === "DISAGREED" ? "no" : ""}`}>{STAMP[x.decisionStatus]}</span>}
                                    </td>
                                  ))}
                                </tr>
                                <tr>
                                  {label === "결재" && <td className="appr-stamp-name">{selectedDoc.drafterName}</td>}
                                  {list.map((x) => <td key={`n-${x.stepOrder}-${x.approverId}`} className="appr-stamp-name">{x.approverName}</td>)}
                                </tr>
                                <tr>
                                  {label === "결재" && <td className="appr-stamp-date">{day(selectedDoc.createdAtUtc).replace(/-/g, "/")}</td>}
                                  {list.map((x) => <td key={`d-${x.stepOrder}-${x.approverId}`} className="appr-stamp-date">{x.decidedAtUtc ? day(x.decidedAtUtc).replace(/-/g, "/") : ""}</td>)}
                                </tr>
                              </tbody>
                            </table>
                          ))}
                      </div>
                    </div>

                    <table className="appr-subject"><tbody><tr><th>제목</th><td>{selectedDoc.title}</td></tr></tbody></table>
                    {(() => {
                      const defs = selectedDoc.fieldDefs ?? forms.find((f) => f.formId === selectedDoc.formId)?.fields ?? [];
                      return defs.length > 0 && (
                        <div className="appr-paper-fields">
                          <FormRenderer mode="view" defs={defs} layout={selectedDoc.formLayout} ctx={{ files: selectedDoc.attachments }}
                            values={stepEditable.length > 0 ? stepValues : selectedDoc.fields}
                            editable={stepEditable} onChange={stepEditable.length > 0 ? setStepValues : undefined} />
                        </div>
                      );
                    })()}
                    {selectedDoc.content && <div className="appr-paper-content">{selectedDoc.content}</div>}

                    <div className="appr-paper-files">
                      📎 첨부파일 {selectedDoc.attachments.length}개 ({formatSize(selectedDoc.attachments.reduce((n, f) => n + f.fileSizeBytes, 0))})
                      {/* 다운로드 허용 여부는 서버가 판정한다 (문서 참여자 + 사외망·대외비 조건은 403으로 돌아옴) */}
                      {selectedDoc.attachments.map((f) => (
                        <button key={f.fileId} type="button" className="btn btn-sm" onClick={() => void downloadApprovalAttachment(f.fileId, f.originalName)}>
                          {f.originalName} ({formatSize(f.fileSizeBytes)})
                        </button>
                      ))}
                    </div>
                  </div>
                  {/* 결재 차례·대결·전결 가능 여부는 서버가 판정한다 (권한 없으면 403). 여기서는 버튼 구성만 단계 유형에 맞춘다 */}
                  {selectedDoc.status === "IN_PROGRESS" && box === "TODO" && currentStep && (
                    <div style={{ borderTop: "1px solid #e2e8f0", paddingTop: 14, marginTop: 14 }}>
                      <div className="field">
                        <label htmlFor="decision-comment">{currentStep.stepType === "AGREEMENT" ? "합의 의견" : "결재 의견"} <small>({currentStep.stepType === "AGREEMENT" ? "반대" : "반려"}할 때는 사유 필수)</small></label>
                        <textarea id="decision-comment" ref={decisionInputRef} rows={2} value={decisionComment}
                          onChange={(e) => { setDecisionComment(e.target.value); setDecisionError(""); }}
                          placeholder="의견 또는 반려 사유를 입력하세요" aria-invalid={!!decisionError} />
                        {decisionError && <div role="alert" className="field-error">{decisionError}</div>}
                      </div>
                      <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                        {currentStep.stepType === "AGREEMENT" ? (
                          <>
                            <button className="btn btn-success" onClick={() => void decide("APPROVE")}>합의</button>
                            <button className="btn btn-danger" onClick={() => void decide("REJECT")}>반대 (반려)</button>
                            {currentStep.approverId !== userId && (
                              <button className="btn btn-warning" onClick={() => void decide("DELEGATE")}>대결 합의</button>
                            )}
                          </>
                        ) : (
                          <>
                            <button className="btn btn-success" onClick={() => void decide("APPROVE")}>승인</button>
                            {currentStep.approverId !== userId && (
                              <button className="btn btn-warning" onClick={() => void decide("DELEGATE")}>대결(위임)</button>
                            )}
                            <button className="btn btn-primary" onClick={() => void decide("ARBITRARY")}>전결 완료</button>
                            <button className="btn btn-danger" onClick={() => void decide("REJECT")}>반려</button>
                          </>
                        )}
                      </div>
                    </div>
                  )}

                  {/* 후결: 최종 승인 뒤 확인만 (반려·전결 없음). 본인·대결자 여부는 서버가 판정 */}
                  {pendingPost && box === "TODO" && (
                    <div style={{ borderTop: "1px solid #e2e8f0", paddingTop: 14, marginTop: 14 }}>
                      <div className="field">
                        <label htmlFor="post-comment">후결 의견 <small>(결재가 끝난 문서를 확인합니다)</small></label>
                        <textarea id="post-comment" rows={2} value={decisionComment} onChange={(e) => setDecisionComment(e.target.value)} />
                      </div>
                      <div style={{ display: "flex", gap: 8 }}>
                        <button className="btn btn-success" onClick={() => void decide(pendingPost.approverId === userId ? "APPROVE" : "DELEGATE")}>
                          {pendingPost.approverId === userId ? "후결 확인" : "대결 후결 확인"}
                        </button>
                      </div>
                    </div>
                  )}

                  {/* 공문 수신: 수신 부서원만 접수(담당자 지정)하고 담당자만 처리 완료 (서버가 부서·재직 여부 재검증) */}
                  {selectedDoc.docKind === "OUTBOUND" && selectedDoc.receipts.length > 0 && (
                    <section className="appr-receipts" aria-label="공문 수신처">
                      <h4>공문 수신처</h4>
                      <table className="table">
                        <thead><tr><th>수신 부서</th><th>상태</th><th>담당자</th><th /></tr></thead>
                        <tbody>
                          {selectedDoc.receipts.map((r) => {
                            const mine = !!currentUser?.deptId && r.receiverDeptId === currentUser.deptId;
                            const members = (org?.members ?? []).filter((m) => m.deptId === r.receiverDeptId);
                            return (
                              <tr key={r.receiptId}>
                                <td>{r.receiverDeptName}</td>
                                <td>{RECEIPT_STATUS[r.status] ?? r.status}</td>
                                <td>{r.assigneeName ?? r.assigneeUserId ?? "-"}</td>
                                <td style={{ whiteSpace: "nowrap" }}>
                                  {mine && (r.status === "RECEIVED" || r.status === "ASSIGNED") && (
                                    <>
                                      <select aria-label="담당자" value={assignee[r.receiptId] ?? userId}
                                        onChange={(e) => setAssignee((a) => ({ ...a, [r.receiptId]: e.target.value }))}>
                                        <option value={userId}>나</option>
                                        {members.filter((m) => m.userId !== userId).map((m) => <option key={m.userId} value={m.userId}>{m.fullName} {m.positionTitle}</option>)}
                                      </select>{" "}
                                      <button type="button" className="btn btn-sm btn-primary" onClick={() => void assign(r.receiptId)}>{r.status === "RECEIVED" ? "접수" : "담당자 변경"}</button>
                                    </>
                                  )}
                                  {mine && r.status === "ASSIGNED" && r.assigneeUserId === userId && (
                                    <button type="button" className="btn btn-sm btn-success" style={{ marginLeft: 4 }} onClick={() => void completeReceipt(r.receiptId)}>처리 완료</button>
                                  )}
                                </td>
                              </tr>
                            );
                          })}
                        </tbody>
                      </table>
                    </section>
                  )}

                  {commentsOn && (
                    <section className="appr-comments" aria-label="댓글">
                      <h4>댓글 {comments.length}</h4>
                      {comments.length === 0 && <p className="appr-side-empty">아직 댓글이 없습니다.</p>}
                      <ul>
                        {comments.map((c) => (
                          <li key={c.commentId} className="appr-comment">
                            <div className="appr-comment-head">
                              <strong>{c.authorName} {c.authorTitle}</strong>
                              <small>{formatUtcToLocal(c.createdAtUtc)}</small>
                              {c.mine && <button type="button" className="btn btn-sm" onClick={() => void removeComment(c)}>삭제</button>}
                            </div>
                            <p>{c.body}</p>
                          </li>
                        ))}
                      </ul>
                      <div className="appr-comment-form">
                        <textarea aria-label="댓글 입력" rows={2} maxLength={2000} value={commentText}
                          onChange={(e) => setCommentText(e.target.value)} placeholder="댓글을 입력하세요 (Ctrl+Enter 등록)"
                          onKeyDown={(e) => { if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) { e.preventDefault(); void postComment(); } }} />
                        <button type="button" className="btn btn-primary" disabled={!commentText.trim()} onClick={() => void postComment()}>등록</button>
                      </div>
                    </section>
                  )}
                  </div>

                  <aside className="appr-side" aria-label="결재선과 문서 정보">
                    <div className="tabs">
                      <button type="button" className={`tab-btn ${sideTab === "line" ? "active" : ""}`} onClick={() => setSideTab("line")}>결재선</button>
                      <button type="button" className={`tab-btn ${sideTab === "ref" ? "active" : ""}`} onClick={() => setSideTab("ref")}>참조/열람 {referenceSteps.length}</button>
                      <button type="button" className={`tab-btn ${sideTab === "info" ? "active" : ""}`} onClick={() => setSideTab("info")}>문서정보</button>
                      {selectedDoc.status !== "DRAFT" && (
                        <button type="button" className={`tab-btn ${sideTab === "history" ? "active" : ""}`} onClick={() => setSideTab("history")}>이력</button>
                      )}
                    </div>
                    {sideTab === "history" ? (
                      <DocumentHistoryTab docId={selectedDoc.docId} />
                    ) : sideTab === "ref" ? (
                      referenceSteps.length === 0 ? <p className="appr-side-empty">참조·열람자가 없습니다.</p> : (
                        <ol className="appr-side-line">
                          {referenceSteps.map((x) => (
                            <li key={`${x.stepType}-${x.stepOrder}-${x.approverId}`}>
                              <strong>{x.approverName} {x.approverTitle}</strong>
                              {x.approverDept && <small>{x.approverDept}</small>}
                              <small>
                                {STEP_TYPE_LABEL[x.stepType]} <span className={`badge ${statusBadge(x.decisionStatus)}`}>{STATUS_LABEL[x.decisionStatus] ?? x.decisionStatus}</span>
                                {x.decidedAtUtc && ` | ${formatUtcToLocal(x.decidedAtUtc)}`}
                              </small>
                            </li>
                          ))}
                        </ol>
                      )
                    ) : sideTab === "line" ? (
                      <ol className="appr-side-line">
                        <li>
                          <strong>{selectedDoc.drafterName} {selectedDoc.drafterTitle}</strong>
                          <small>{selectedDoc.deptName}</small>
                          <small>기안 {selectedDoc.status === "DRAFT" ? "작성 중" : "상신"} | {formatUtcToLocal(selectedDoc.createdAtUtc)}</small>
                          {selectedDoc.opinion && <q>{selectedDoc.opinion}</q>}
                        </li>
                        {orderedSteps.map((x) => (
                          <li key={`${x.stepType}-${x.stepOrder}-${x.approverId}`} className={selectedDoc.status === "IN_PROGRESS" && selectedDoc.currentStepOrder === x.stepOrder ? "current" : undefined}>
                            <strong>{x.approverName} {x.approverTitle}</strong>
                            {x.decisionStatus === "REJECTED" && x.comment && (
                              <div className="appr-reject-reason">{x.stepType === "AGREEMENT" ? "반대" : "반려"} 사유: {x.comment}</div>
                            )}
                            {x.approverDept && <small>{x.approverDept}</small>}
                            <small>
                              {STEP_TYPE_LABEL[x.stepType]} <span className={`badge ${statusBadge(x.decisionStatus)}`}>{STATUS_LABEL[x.decisionStatus] ?? x.decisionStatus}</span>
                              {x.decidedAtUtc && ` | ${formatUtcToLocal(x.decidedAtUtc)}`}
                            </small>
                            {x.actedBy && <small>대결: {x.actedBy}</small>}
                            {x.decisionStatus === "PENDING" && x.dueAtUtc && <small>처리 기한 {formatUtcToLocal(x.dueAtUtc)}</small>}
                            {x.comment && x.decisionStatus !== "REJECTED" && <q>{x.comment}</q>}
                          </li>
                        ))}
                        {postSteps.map((x) => (
                          <li key={`post-${x.approverId}`}>
                            <strong>{x.approverName} {x.approverTitle}</strong>
                            {x.approverDept && <small>{x.approverDept}</small>}
                            <small>
                              후결 <span className={`badge ${statusBadge(x.decisionStatus)}`}>{STATUS_LABEL[x.decisionStatus] ?? x.decisionStatus}</span>
                              {x.decidedAtUtc && ` | ${formatUtcToLocal(x.decidedAtUtc)}`}
                            </small>
                            {x.actedBy && <small>대결: {x.actedBy}</small>}
                            {x.comment && <q>{x.comment}</q>}
                          </li>
                        ))}
                      </ol>
                    ) : (
                      <DocInfoPanel readOnly docNo={selectedDoc.docNo} deptName={selectedDoc.deptName}
                        value={{ securityLevel: selectedDoc.securityLevel, isPublic: selectedDoc.isPublic, retentionYears: selectedDoc.retentionYears, urgent: selectedDoc.urgent }}
                        formRetentionYears={selectedDoc.effectiveRetentionYears}
                        references={referenceSteps.filter((x) => x.stepType !== "VIEWER")
                          .map((x) => (x.stepType === "DEPT_REFERENCE" ? `${x.targetDeptName ?? x.targetDeptId ?? ""} (부서)` : `${x.approverName} ${x.approverTitle}`.trim()))}
                        viewers={referenceSteps.filter((x) => x.stepType === "VIEWER").map((x) => `${x.approverName} ${x.approverTitle}`.trim())}>
                        <dt>적용 보존연한</dt><dd>{retentionLabel(selectedDoc.effectiveRetentionYears)}</dd>
                        <dt>결재양식</dt><dd>{selectedDoc.formName}</dd>
                        <dt>상태</dt><dd>{DOC_STATUS[selectedDoc.status]?.[0] ?? selectedDoc.status}</dd>
                        <dt>문서 종류</dt><dd>{selectedDoc.docKind === "OUTBOUND" ? "공문" : "일반"}</dd>
                        <dt>기안일</dt><dd>{formatUtcToLocal(selectedDoc.createdAtUtc)}</dd>
                        <dt>완료일</dt><dd>{selectedDoc.completedAtUtc ? formatUtcToLocal(selectedDoc.completedAtUtc) : "-"}</dd>
                        <dt>처리 기한</dt>
                        <dd>
                          {selectedDoc.dueAtUtc ? formatUtcToLocal(selectedDoc.dueAtUtc) : "-"}
                          {DELAY_BADGE[selectedDoc.delay] && <span className={`badge ${DELAY_BADGE[selectedDoc.delay]![1]}`} style={{ marginLeft: 4 }}>{DELAY_BADGE[selectedDoc.delay]![0]}</span>}
                        </dd>
                        <dt>현 상태 경과</dt><dd>{selectedDoc.dwellHours != null ? `${selectedDoc.dwellHours}시간` : "-"}</dd>
                        {selectedDoc.originDocId != null && <><dt>원문서</dt><dd>재기안 (원문서 #{selectedDoc.originDocId})</dd></>}
                      </DocInfoPanel>
                    )}
                  </aside>
                </div>
              )}
            </div>
      ))}

      {subTab === "draft" && (
        <form className="card" onSubmit={(e) => void handleDraftSubmit(e)}>
          {/* 양식 이름 + 양식 바로 위 도구 막대 (결재요청·임시저장·미리보기·취소·결재 정보) */}
          <div className="appr-compose-head">
            <h2 className="appr-compose-title">{selectedForm?.formName ?? "새 결재 기안 작성"}
              <small className="appr-doc-form">{editingDocId != null ? " 임시 저장 문서" : ""} ({activeCompany} 법인)</small></h2>
            <div className="appr-toolbar" role="toolbar" aria-label="기안 작업">
              <button type="submit" className="appr-tool appr-tool-strong"><ToolIcon name="submit" />결재요청</button>
              <button type="button" className="appr-tool" onClick={() => void saveDraftForm(true)}><ToolIcon name="save" />임시저장</button>
              <button type="button" className="appr-tool" disabled={!selectedForm} onClick={() => setPreviewOpen(true)}><ToolIcon name="preview" />미리보기</button>
              <button type="button" className="appr-tool" onClick={cancelCompose}><ToolIcon name="cancel" />취소</button>
              <button type="button" className="appr-tool" disabled={selectedFormId == null} onClick={() => setLineDialogOpen(true)}
                title="결재선·참조·열람·수신처 지정"><ToolIcon name="info" />결재 정보</button>
            </div>
          </div>
          {/* S03.1: 왼쪽 종이(양식 본문) / 오른쪽 사이드바(결재선·문서정보). 상세 화면과 같은 2단 배치 */}
          <div className="appr-doc-body">
            <div className="appr-paper">
              <div className="field">
                <label>결재 양식</label>
                <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
                  <strong>{selectedForm ? `[${selectedForm.category}] ${selectedForm.formName}` : "선택 안 함"}</strong>
                  <button type="button" className="btn btn-sm" onClick={() => setPickerOpen(true)}>{selectedForm ? "양식 변경" : "양식 선택"}</button>
                </div>
              </div>
              <div className="field">
                <label htmlFor="draft-title">제목</label>
                <input id="draft-title" required value={draftTitle} onChange={(e) => setDraftTitle(e.target.value)} placeholder="결재 문서 제목을 입력하세요" />
              </div>
              {selectedForm && selectedForm.fields.length > 0 ? (
                <div className="field">
                  <FormRenderer mode="edit" defs={selectedForm.fields} layout={selectedForm.layout} permissions={selectedForm.permissions}
                    values={fieldValues} onChange={setFieldValues} ctx={{ files: existingFiles }} />
                  {selectedForm.notes.length > 0 && (
                    <ul className="form-notes">{selectedForm.notes.map((n) => <li key={n}>{n}</li>)}</ul>
                  )}
                </div>
              ) : (
                <div className="field">
                  <label htmlFor="draft-content">기안 내용</label>
                  <textarea id="draft-content" value={draftContent} onChange={(e) => setDraftContent(e.target.value)} placeholder="품의 상세 내용을 입력하세요" />
                </div>
              )}

              <div className="field">
                <label>첨부파일 (최대 10개, 파일당 20MB)</label>
                <input
                  type="file"
                  multiple
                  onChange={(e) => { const picked = Array.from(e.target.files ?? []); setPendingFiles((fs) => [...fs, ...picked]); e.target.value = ""; }}
                />
                <div style={{ display: "flex", flexWrap: "wrap", gap: 6, marginTop: 6 }}>
                  {existingFiles.map((a) => (
                    <span key={a.fileId} className="badge badge-slate">
                      📎 {a.originalName} ({formatSize(a.fileSizeBytes)}){" "}
                      <button type="button" className="btn btn-sm btn-danger" onClick={() => void removeExistingFile(a.fileId)}>삭제</button>
                    </span>
                  ))}
                  {pendingFiles.map((f, i) => (
                    <span key={`${f.name}-${i}`} className="badge badge-amber">
                      {f.name} ({formatSize(f.size)}){" "}
                      <button type="button" className="btn btn-sm" onClick={() => setPendingFiles((fs) => fs.filter((_, j) => j !== i))}>제거</button>
                    </span>
                  ))}
                </div>
              </div>
            </div>

            <aside className="appr-side" aria-label="결재선과 문서 정보">
              <div className="tabs">
                <button type="button" className={`tab-btn ${composeTab === "line" ? "active" : ""}`} onClick={() => setComposeTab("line")}>결재선</button>
                <button type="button" className={`tab-btn ${composeTab === "info" ? "active" : ""}`} onClick={() => setComposeTab("info")}>문서정보</button>
              </div>
              {composeTab === "line" ? (
                <>
                  {/* 결재선은 양식 기본값에서 시작한다. 순서·재직 여부 규칙은 상신 때 서버(ApprovalLineResolver)가 다시 확인한다 */}
                  <ol className="appr-side-line">
                    <li>
                      <strong>{currentUser ? memberLabel(org, currentUser.userId) : userId}</strong>
                      <small>{deptLabel}</small>
                      <small>기안 작성 중</small>
                    </li>
                    {lineValue.line.map((e, i) => (
                      <li key={`${e.type}-${e.userId}-${i}`}>
                        <strong>{memberLabel(org, e.userId)}</strong>
                        <small>{LINE_TYPE_LABEL[e.type]}{e.type === "AGREEMENT" && lineValue.agreementMode === "PARALLEL" ? " (병렬)" : ""} 예정</small>
                      </li>
                    ))}
                  </ol>
                  {lineValue.line.length === 0 && lineError && (
                    <p role="alert" className="appr-side-empty" style={{ color: "#b45309" }}>
                      기본 결재선을 불러오지 못했습니다: {lineError} 「결재선 편집」으로 직접 지정하거나 관리자에게 문의하세요.
                    </p>
                  )}
                  {lineValue.line.length === 0 && !lineError && <p className="appr-side-empty">결재선이 없습니다. 「결재선 편집」으로 지정하세요.</p>}
                  {(lineValue.deptReferenceIds.length > 0 || lineValue.receiverDeptIds.length > 0) && (
                    <div className="appr-side-extra">
                      {lineValue.deptReferenceIds.length > 0 && <div><b>부서 참조:</b> {lineValue.deptReferenceIds.map((id) => deptName(org, id)).join(", ")}</div>}
                      {lineValue.receiverDeptIds.length > 0 && <div><b>공문 수신처:</b> {lineValue.receiverDeptIds.map((id) => deptName(org, id)).join(", ")}</div>}
                    </div>
                  )}
                  <button type="button" className="btn btn-sm" style={{ marginTop: 8 }} disabled={selectedFormId == null}
                    onClick={() => setLineDialogOpen(true)}>결재선 편집</button>
                </>
              ) : (
                <DocInfoPanel readOnly={false} docNo={null} deptName={deptLabel}
                  value={{ securityLevel: draftSec, isPublic: docMeta.isPublic, retentionYears: docMeta.retentionYears, urgent }}
                  onChange={(v) => { setDraftSec(v.securityLevel); setUrgent(v.urgent); setDocMeta({ isPublic: v.isPublic, retentionYears: v.retentionYears }); }}
                  formRetentionYears={selectedForm?.retentionYears ?? null} minSecurityLevel={selectedForm?.minSecurityLevel}
                  references={[...lineValue.referenceIds.map((id) => memberLabel(org, id)), ...lineValue.deptReferenceIds.map((id) => `${deptName(org, id)} (부서)`)]}
                  viewers={lineValue.viewerIds.map((id) => memberLabel(org, id))}
                  onEditLine={selectedFormId == null ? undefined : () => setLineDialogOpen(true)} />
              )}
            </aside>
          </div>
          {lineDialogOpen && selectedFormId != null && (
            <ApprovalLineDialog
              org={org}
              formId={selectedFormId}
              value={lineValue}
              allowTrailingAgreement={selectedForm?.allowTrailingAgreement}
              onApply={(v) => { setLineValue(v); setLineDialogOpen(false); }}
              onClose={() => setLineDialogOpen(false)}
            />
          )}
        </form>
      )}

      {/* 미리보기: 결재자·인쇄 때 보일 모습 (입력값 그대로, 읽기 전용) */}
      {previewOpen && selectedForm && (
        <div className="modal-overlay" role="dialog" aria-modal="true" aria-label="미리보기"
          onClick={(e) => { if (e.target === e.currentTarget) setPreviewOpen(false); }}
          onKeyDown={(e) => { if (e.key === "Escape") setPreviewOpen(false); }}>
          <div className="modal dz-preview">
            <div className="card-header">
              <span className="card-title">미리보기 — {selectedForm.formName}</span>
              <button type="button" className="btn btn-sm" autoFocus onClick={() => setPreviewOpen(false)}>닫기</button>
            </div>
            <div className="appr-preview-body">
              <h3 className="appr-preview-title">{draftTitle || "(제목 없음)"}</h3>
              {selectedForm.fields.length > 0
                ? <FormRenderer mode="print" defs={draftDefs(selectedForm.fields, selectedForm.permissions)} layout={selectedForm.layout} values={fieldValues} ctx={{ files: existingFiles }} />
                : <div style={{ whiteSpace: "pre-wrap" }}>{draftContent || "(내용 없음)"}</div>}
            </div>
          </div>
        </div>
      )}

      {pickerOpen && (
        <FormPickerDialog
          forms={availableForms}
          deptLabel={deptLabel}
          initialFormId={selectedFormId}
          onPick={pickForm}
          onClose={() => setPickerOpen(false)}
        />
      )}

      {submitOpen && selectedForm && (
        <div className="modal-overlay" role="dialog" aria-modal="true" aria-label="결재요청">
          <div className="modal" style={{ width: "min(520px, 94vw)" }}>
            <div className="card-header">
              <span className="card-title">결재요청</span>
              <button type="button" className="btn btn-sm" onClick={() => setSubmitOpen(false)} aria-label="닫기">✕</button>
            </div>
            <dl className="submit-dialog">
              <dt>결재문서명</dt><dd>{selectedForm.formName}</dd>
              <dt><label htmlFor="draft-opinion">기안의견</label></dt>
              <dd>
                <textarea id="draft-opinion" value={opinion} maxLength={1000} onChange={(e) => setOpinion(e.target.value)} placeholder="의견을 작성해 주세요." />
              </dd>
              <dt>문서정보</dt>
              <dd style={{ fontSize: 12.5 }}>
                긴급 {urgent ? "예" : "아니오"} · {docMeta.isPublic ? "공개" : "비공개"} · 보안등급 {draftSec} · 보존연한 {docMeta.retentionYears == null ? `양식 기본(${retentionLabel(selectedForm.retentionYears)})` : retentionLabel(docMeta.retentionYears)}
                <div style={{ fontSize: 12, color: "#64748b" }}>바꾸려면 창을 닫고 오른쪽 「문서정보」 탭에서 고치세요.</div>
              </dd>
            </dl>
            <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, marginTop: 14 }}>
              <button type="button" className="btn btn-primary" onClick={() => void saveDraftForm(false)}>결재요청</button>
              <button type="button" className="btn" onClick={() => setSubmitOpen(false)}>취소</button>
            </div>
          </div>
        </div>
      )}

      {subTab === "agency" && <AgencySettings />}

      {subTab === "sign" && (
        <div className="card" style={{ maxWidth: 520 }}>
          <div className="card-header">
            <span className="card-title">내 전자서명 등록 (Base64 PNG + SHA-256)</span>
          </div>
          <p style={{ fontSize: 12.5, color: "#64748b", marginBottom: 12 }}>
            아래 캔버스에 마우스로 서명을 그린 뒤 저장하세요.
          </p>
          <canvas
            ref={canvasRef}
            width={460}
            height={160}
            style={{ border: "1px dashed #94a3b8", borderRadius: 8, background: "#fff", cursor: "crosshair" }}
            onMouseDown={startDraw}
            onMouseMove={draw}
            onMouseUp={() => setDrawing(false)}
            onMouseLeave={() => setDrawing(false)}
          />
          <div style={{ display: "flex", gap: 8, marginTop: 12 }}>
            <button className="btn btn-primary" onClick={() => void saveSignature()}>서명 저장</button>
            <button className="btn" onClick={clearCanvas}>지우기</button>
          </div>
          {signatureDataUrl && (
            <div style={{ marginTop: 16 }}>
              <div style={{ fontSize: 12, fontWeight: 600, marginBottom: 6 }}>현재 등록된 전자서명:</div>
              <img src={signatureDataUrl} alt="등록된 서명" style={{ border: "1px solid #e2e8f0", borderRadius: 6, maxHeight: 80 }} />
            </div>
          )}
        </div>
      )}
      </div>
    </div>
  );
};
