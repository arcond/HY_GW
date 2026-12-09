import React from "react";
import type { FormFieldDef } from "../../context/GroupwareContext";
import { TYPE_LABEL } from "./designerModel";

/** 끌어 놓기 데이터 종류: 새 형식 / 캔버스에 있는 항목 key */
export const DND_TYPE = "application/x-gw-type";
export const DND_FIELD = "application/x-gw-field";

const ORDER: FormFieldDef["type"][] = ["text", "textarea", "number", "date", "dateRange", "select", "grid", "cascade", "user", "dept", "file", "app_lookup", "label", "richtext"];

/** 왼쪽 필드 팔레트: 캔버스로 끌어 놓거나, 누르면(Enter 포함) 고른 항목 뒤 또는 맨 끝에 추가 */
export const Palette: React.FC<{ disabled: boolean; onAdd: (type: FormFieldDef["type"]) => void; onAddSection: () => void }> = ({ disabled, onAdd, onAddSection }) => (
  <div className="dz-palette" aria-label="항목 팔레트">
    <div className="dz-pane-title">항목</div>
    {ORDER.map((t) => (
      <button key={t} type="button" className="dz-palette-item" disabled={disabled} draggable={!disabled}
        onDragStart={(e) => { e.dataTransfer.setData(DND_TYPE, t); e.dataTransfer.effectAllowed = "copy"; }}
        onClick={() => onAdd(t)}>{TYPE_LABEL[t]}</button>
    ))}
    <div className="dz-pane-title" style={{ marginTop: 10 }}>배치</div>
    <button type="button" className="dz-palette-item" disabled={disabled} onClick={onAddSection}>+ 구역 추가</button>
    <p className="dz-hint">끌어서 캔버스에 놓거나 눌러서 추가합니다. 고른 항목은 Alt+방향키로 옮기고 Delete로 지웁니다.</p>
  </div>
);
