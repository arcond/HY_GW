/**
 * S03 디자이너 상태 모델 자체 점검 (새 의존성 없음).
 * 실행: node scripts/designer-selfcheck.ts   (Node 22.6+ 의 TypeScript 형식 제거 실행)
 * tsconfig include("src") 밖이라 vite 빌드·타입 검사에는 들어가지 않는다.
 */
import assert from "node:assert/strict";
import {
  addField, commit, duplicateField, errorKey, findCell, nudge, normalize, place, redo, removeField, removeSection, renameKey,
  ruleAccess, setAccess, setSpan, stageAccess, startHistory, toV2, undo, updateSection, validate, type Schema,
} from "../src/components/designer/designerModel.ts";

const v1: Schema = {
  retentionYears: 5,
  fields: [
    { key: "leaveType", label: "휴가 종류", type: "select", options: ["연차", "반차"] },
    { key: "period", label: "기간", type: "dateRange", halfDayField: "leaveType" },
    { key: "reason", label: "사유", type: "textarea" },
  ],
};

// 1) v1 → v2: 모든 항목이 한 번씩 배치되고 검증 통과
let s = toV2(v1);
assert.equal(s.schemaVersion, 2);
assert.deepEqual(validate(s), []);
assert.equal(s.layout!.sections![0].rows.length, 3);

// 2) 2열로 바꾸고 기간을 휴가 종류 옆으로 옮김 (옮기기 전 위치 기준 보정)
s = updateSection(s, 0, { columns: 2, title: "신청 내용" });
s = setSpan(s, "leaveType", 1);
s = place(s, "period", { s: 0, r: 0, c: 1 }, 1);
assert.deepEqual(s.layout!.sections![0].rows.map((r) => r.map((c) => c.field)), [["leaveType", "period"], ["reason"]]);
assert.deepEqual(validate(s), []);

// 3) 꽉 찬 줄에 놓으면 아래 새 줄로 (span 합이 열 수를 넘지 않음)
s = place(s, "reason", { s: 0, r: 0, c: 0 });
assert.deepEqual(s.layout!.sections![0].rows.map((r) => r.map((c) => c.field)), [["leaveType", "period"], ["reason"]]);

// 4) 새 항목 추가 + 권한: 기안 숨김, 총무팀 합의 편집
const added = addField(s, "textarea");
s = added.schema;
assert.equal(added.key, "textarea1");
s = { ...s, permissions: setAccess(s.permissions, "DRAFT", undefined, added.key, "hidden") };
s = { ...s, permissions: setAccess(s.permissions, "AGREEMENT", "GA_TEAM", added.key, "editable") };
assert.equal(stageAccess(s.permissions, added.key, "DRAFT"), "hidden");
assert.equal(stageAccess(s.permissions, added.key, "AGREEMENT", "GA_TEAM"), "editable");
assert.equal(stageAccess(s.permissions, added.key, "AGREEMENT"), "readonly"); // 역할을 안 맡으면 기본값
assert.equal(stageAccess(s.permissions, "reason", "DRAFT"), "editable");
assert.equal(ruleAccess(s.permissions, "AGREEMENT", undefined, added.key), null);
// 같은 단계·역할에 다시 지정하면 규칙이 옮겨지고, 빈 규칙은 사라진다
s = { ...s, permissions: setAccess(s.permissions, "DRAFT", undefined, added.key, "readonly") };
assert.equal(ruleAccess(s.permissions, "DRAFT", undefined, added.key), "readonly");
assert.equal(s.permissions!.filter((p) => p.stage === "DRAFT").length, 1);
s = { ...s, permissions: setAccess(s.permissions, "DRAFT", undefined, added.key, "hidden") };

// 5) key 바꾸기: 배치·권한·반차 참조까지
const renamed = renameKey(s, "leaveType", "kind");
assert.notEqual(typeof renamed, "string");
s = renamed as Schema;
assert.ok(findCell(s, "kind") && !findCell(s, "leaveType"));
assert.equal(s.fields.find((f) => f.key === "period")!.halfDayField, "kind");
assert.equal(typeof renameKey(s, "kind", "period"), "string"); // 중복
assert.equal(typeof renameKey(s, "kind", "1bad"), "string"); // 규칙 위반
const r2 = renameKey(s, added.key, "gaMemo") as Schema;
assert.equal(stageAccess(r2.permissions, "gaMemo", "AGREEMENT", "GA_TEAM"), "editable");
s = r2;

// 6) 복제·삭제: 권한 규칙도 따라감, 빈 규칙 정리
const dup = duplicateField(s, "gaMemo");
assert.equal(stageAccess(dup.schema.permissions, dup.key, "DRAFT"), "hidden");
assert.deepEqual(validate(dup.schema), []);
s = removeField(dup.schema, "gaMemo");
s = removeField(s, dup.key);
assert.equal(s.permissions!.length, 0);
assert.deepEqual(validate(s), []);

// 7) 키보드 이동: 같은 줄 좌우, 줄에서 빠져 아래 새 줄, 혼자인 줄은 윗줄 끝으로 합침
s = nudge(s, "period", "left");
assert.deepEqual(s.layout!.sections![0].rows[0].map((c) => c.field), ["period", "kind"]);
s = nudge(s, "period", "down");
assert.deepEqual(s.layout!.sections![0].rows.map((r) => r.map((c) => c.field)), [["kind"], ["period"], ["reason"]]);
s = nudge(s, "period", "up");
assert.deepEqual(s.layout!.sections![0].rows.map((r) => r.map((c) => c.field)), [["kind", "period"], ["reason"]]);

// 8) 열 수를 줄이면 넘치는 줄을 나눔
s = updateSection(s, 0, { columns: 1 });
assert.deepEqual(validate(s), []);
assert.equal(s.layout!.sections![0].rows.length, 3);

// 9) 저장 정리: 항목 순서 = 배치 순서, 빈 권한 제거
const out = normalize(s);
assert.deepEqual(out.fields.map((f) => f.key), ["kind", "period", "reason"]);
assert.equal(out.permissions, undefined);

// 9-1) 빈 구역 제목·머리글 제목은 저장 정의에서 빠진다 (서버는 있으면 1~100자 요구, 9443에서 400으로 발견)
const titled = normalize(updateSection({ ...s, layout: { ...s.layout, header: { title: " " } } }, 0, { title: "" }));
assert.equal("title" in titled.layout!.sections![0], false);
assert.equal(titled.layout!.header!.title, undefined);
assert.equal(normalize(updateSection(s, 0, { title: " 신청 내용 " })).layout!.sections![0].title, "신청 내용");

// 10) 구역 삭제는 안의 항목도 지움
assert.equal(removeSection(s, 0).fields.length, 0);

// 11) 서버 400 문구 → 항목
assert.equal(errorKey(s, "배치에 놓이지 않은 항목이 있습니다: reason"), "reason");
assert.equal(errorKey(s, "사유: 내용이 너무 깁니다."), "reason");
assert.equal(errorKey(s, "알 수 없는 오류"), undefined);

// 12) 되돌리기: 50단계 제한, 같은 tag 1초 안 입력은 한 단계
let h = startHistory(s);
for (let i = 0; i < 60; i++) h = commit(h, { ...h.present, retentionYears: i + 1 }, undefined, i * 2000);
assert.equal(h.past.length, 50);
h = commit(h, { ...h.present, notes: ["a"] }, "notes", 200000);
h = commit(h, { ...h.present, notes: ["ab"] }, "notes", 200500);
assert.equal(h.past.length, 50);
h = undo(h);
assert.equal(h.present.retentionYears, 60);
assert.equal(h.present.notes, undefined);
h = redo(h);
assert.deepEqual(h.present.notes, ["ab"]);

// S04 보완 D: 표의 선택 열은 선택지가 있어야 한다
const gridSchema = (options?: string[]): Schema => ({
  schemaVersion: 2,
  fields: [{ key: "items", label: "품목", type: "grid", rows: 0, columns: [{ key: "c1", label: "구분", type: "select", ...(options ? { options } : {}) }] }],
  layout: { sections: [{ columns: 1, rows: [[{ field: "items" }]] }] },
} as Schema);
assert.ok(validate(gridSchema()).some((e) => e.message.includes("선택 열")));
assert.ok(validate(gridSchema([" "])).some((e) => e.message.includes("선택 열")));
assert.ok(!validate(gridSchema(["소모품", "비품"])).some((e) => e.message.includes("선택 열")));

console.log("designer-selfcheck: 모두 통과");
