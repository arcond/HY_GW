import React from "react";
import type { SecurityLevel } from "../context/GroupwareContext";

/** 기안자가 고르는 문서정보 (서버가 허용값·최소 보안등급을 다시 검증한다) */
export interface DocInfoValue {
  securityLevel: SecurityLevel;
  isPublic: boolean;
  /** null = 양식 기본값 */
  retentionYears: number | null;
  urgent: boolean;
}

const SEC_ORDER: SecurityLevel[] = ["PUBLIC", "INTERNAL", "CONFIDENTIAL"];
const SEC_LABEL: Record<SecurityLevel, string> = { PUBLIC: "PUBLIC (일반)", INTERNAL: "INTERNAL (사내한)", CONFIDENTIAL: "CONFIDENTIAL (대외비)" };
/** 서버 허용값과 같다 (ApprovalController.RETENTION_YEARS, DB CHECK) */
const RETENTION_CHOICES = [1, 3, 5, 10, 30, 0];
export const retentionLabel = (y: number | null | undefined) => (y == null ? "-" : y === 0 ? "영구" : `${y}년`);

/**
 * S03.1 우측 사이드바 「문서정보」 탭. 기안·임시 저장은 편집, 상신·완료 문서는 같은 배치로 읽기 전용(fieldset disabled, 편집 버튼 없음).
 * 읽기 전용이어도 서버가 상신 뒤 변경을 409로 막는다 (requireOwnDraft).
 * 전사문서함·부서문서함은 문서함 기능 전까지 「미지정」 표시만 한다. 기안부서는 서버가 정한 현재 활성 부서다.
 */
export const DocInfoPanel: React.FC<{
  value: DocInfoValue;
  onChange?: (v: DocInfoValue) => void;
  readOnly: boolean;
  docNo: string | null;
  deptName: string;
  /** 양식 기본 보존연한 (기본값 표시용) */
  formRetentionYears: number | null;
  /** 이 양식의 최소 보안등급 (그보다 낮은 선택지는 막는다) */
  minSecurityLevel?: SecurityLevel;
  references: string[];
  viewers: string[];
  /** 문서참조·문서열람 지정 (결재선 창). 읽기 전용이면 넘기지 않는다 */
  onEditLine?: () => void;
  /** 상세 화면 전용 추가 줄 (상태·기한 등) */
  children?: React.ReactNode;
}> = ({ value, onChange, readOnly, docNo, deptName, formRetentionYears, minSecurityLevel, references, viewers, onEditLine, children }) => {
  const set = (patch: Partial<DocInfoValue>) => onChange?.({ ...value, ...patch });
  const editLine = !readOnly && onEditLine;
  return (
    <fieldset className="appr-docinfo" disabled={readOnly}>
      <legend className="sr-only">문서정보</legend>
      <dl>
        <dt>문서번호</dt><dd>{docNo ?? "상신할 때 부여"}</dd>
        <dt>공개여부</dt>
        <dd>
          <label><input type="radio" name="doc-public" checked={value.isPublic} onChange={() => set({ isPublic: true })} /> 공개</label>{" "}
          <label><input type="radio" name="doc-public" checked={!value.isPublic} onChange={() => set({ isPublic: false })} /> 비공개</label>
        </dd>
        <dt><label htmlFor="doc-sec">보안등급</label></dt>
        <dd>
          <select id="doc-sec" value={value.securityLevel} onChange={(e) => set({ securityLevel: e.target.value as SecurityLevel })}>
            {SEC_ORDER.map((v) => (
              <option key={v} value={v} disabled={!!minSecurityLevel && SEC_ORDER.indexOf(v) < SEC_ORDER.indexOf(minSecurityLevel)}>{SEC_LABEL[v]}</option>
            ))}
          </select>
        </dd>
        <dt>전사문서함</dt><dd className="appr-docinfo-muted">미지정</dd>
        <dt><label htmlFor="doc-ret">보존연한</label></dt>
        <dd>
          <select id="doc-ret" value={value.retentionYears ?? ""} onChange={(e) => set({ retentionYears: e.target.value === "" ? null : Number(e.target.value) })}>
            <option value="">양식 기본 ({retentionLabel(formRetentionYears)})</option>
            {RETENTION_CHOICES.map((y) => <option key={y} value={y}>{retentionLabel(y)}</option>)}
          </select>
        </dd>
        <dt>기안부서</dt><dd>{deptName}</dd>
        <dt>부서문서함</dt><dd className="appr-docinfo-muted">미지정</dd>
        <dt>문서참조</dt>
        <dd>
          {references.join(", ") || <span className="appr-docinfo-muted">없음</span>}
          {editLine && <button type="button" className="btn btn-sm appr-docinfo-btn" onClick={onEditLine}>지정</button>}
        </dd>
        <dt>문서열람</dt>
        <dd>
          {viewers.join(", ") || <span className="appr-docinfo-muted">없음</span>}
          {editLine && <button type="button" className="btn btn-sm appr-docinfo-btn" onClick={onEditLine}>지정</button>}
        </dd>
        <dt>긴급문서</dt>
        <dd>
          <label><input type="checkbox" checked={value.urgent} onChange={(e) => set({ urgent: e.target.checked })} /> 긴급</label>
          <div className="appr-docinfo-muted">결재자의 대기문서 가장 상단에 표시됩니다.</div>
        </dd>
        {children}
      </dl>
    </fieldset>
  );
};
