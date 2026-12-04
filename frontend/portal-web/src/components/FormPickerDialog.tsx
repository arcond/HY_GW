import React, { useMemo, useState } from "react";
import { ApprovalFormTemplate } from "../context/GroupwareContext";

const WORKFLOW_LABEL: Record<ApprovalFormTemplate["workflowType"], string> = {
  STANDARD: "일반", FAST_TRACK: "신속", CRITICAL: "중요",
};

/** [결재양식 선택] 분류 트리 + 양식 검색 + 상세정보 (운영 그룹웨어의 "새 결재 진행" 창을 따른다) */
export const FormPickerDialog: React.FC<{
  forms: ApprovalFormTemplate[];
  /** 기안부서 표시용 (활성 부서) */
  deptLabel: string;
  initialFormId: number | null;
  onPick: (formId: number) => void;
  onClose: () => void;
}> = ({ forms, deptLabel, initialFormId, onPick, onClose }) => {
  const [query, setQuery] = useState("");
  const [picked, setPicked] = useState<number | null>(initialFormId);
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());

  // 분류 순서(sort_order) → 양식 이름 순. 검색어가 있으면 이름이 맞는 양식만 남긴다
  const groups = useMemo(() => {
    const q = query.trim().toLowerCase();
    const byCat = new Map<string, { sort: number; forms: ApprovalFormTemplate[] }>();
    for (const f of forms) {
      if (q && !f.formName.toLowerCase().includes(q)) continue;
      const g = byCat.get(f.category) ?? { sort: f.categorySort, forms: [] };
      g.forms.push(f);
      byCat.set(f.category, g);
    }
    return [...byCat.entries()].sort((a, b) => a[1].sort - b[1].sort || a[0].localeCompare(b[0]));
  }, [forms, query]);

  const selected = forms.find((f) => f.formId === picked) ?? null;
  const toggle = (cat: string) => setCollapsed((s) => {
    const next = new Set(s);
    if (next.has(cat)) next.delete(cat); else next.add(cat);
    return next;
  });

  return (
    <div className="modal-overlay" role="dialog" aria-modal="true" aria-label="결재양식 선택">
      <div className="modal form-picker">
        <div className="card-header">
          <span className="card-title">결재양식 선택</span>
          <button type="button" className="btn btn-sm" onClick={onClose} aria-label="닫기">✕</button>
        </div>
        <div className="form-picker-body">
          <div>
            <input
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="양식제목"
              aria-label="양식제목 검색"
              style={{ width: "100%", marginBottom: 8 }}
            />
            <div className="form-picker-tree" role="tree">
              {groups.length === 0 && <p style={{ color: "#64748b", padding: 8 }}>맞는 양식이 없습니다.</p>}
              {groups.map(([cat, g]) => {
                const open = query.trim() !== "" || !collapsed.has(cat);
                return (
                  <div key={cat} role="treeitem" aria-expanded={open}>
                    <button type="button" className="form-picker-cat" onClick={() => toggle(cat)}>
                      {open ? "▾" : "▸"} 📁 {cat}
                    </button>
                    {open && g.forms.map((f) => (
                      <button
                        key={f.formId}
                        type="button"
                        role="treeitem"
                        aria-selected={picked === f.formId}
                        className={`form-picker-form ${picked === f.formId ? "selected" : ""}`}
                        onClick={() => setPicked(f.formId)}
                        onDoubleClick={() => onPick(f.formId)}
                      >
                        📄 {f.formName}
                      </button>
                    ))}
                  </div>
                );
              })}
            </div>
          </div>
          <div className="form-picker-detail">
            <div className="form-picker-detail-head">상세정보</div>
            {!selected ? (
              <p style={{ color: "#64748b", padding: 12 }}>왼쪽에서 양식을 고르세요.</p>
            ) : (
              <dl>
                <dt>제목</dt><dd>{selected.formName}</dd>
                <dt>분류</dt><dd>{selected.category}</dd>
                <dt>보존연한</dt><dd>{selected.retentionYears ? `${selected.retentionYears}년` : "-"}</dd>
                <dt>기안부서</dt><dd>{deptLabel}</dd>
                <dt>처리 구분</dt><dd>{WORKFLOW_LABEL[selected.workflowType] ?? selected.workflowType}</dd>
                <dt>최소 보안등급</dt><dd>{selected.minSecurityLevel}</dd>
                <dt>입력 방식</dt><dd>{selected.fields.length > 0 ? `항목 입력 (${selected.fields.map((f) => f.label).join(", ")})` : "자유 양식 (본문 입력)"}</dd>
              </dl>
            )}
          </div>
        </div>
        <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, marginTop: 14 }}>
          <button type="button" className="btn btn-primary" disabled={!selected} onClick={() => selected && onPick(selected.formId)}>확인</button>
          <button type="button" className="btn" onClick={onClose}>취소</button>
        </div>
      </div>
    </div>
  );
};
