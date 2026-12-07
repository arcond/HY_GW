#!/usr/bin/env python3
"""조직도 CSV(부서·구성원) → gw_import_org_directory() 입력 JSON.

- 입력은 기존 그룹웨어에서 내려받은 hynux_org_chart_departments.csv / hynux_org_chart_members.csv.
- 개인정보가 들어 있으므로 결과 JSON 은 stdout 으로만 내보내고, 요약(건수)만 stderr 에 쓴다.
- 조직도는 이 명부가 기준이다 (ERP 는 사번·이메일 보강과, 가져온 뒤 새로 생긴 직원 추가에만 쓴다).
"""
from __future__ import annotations

import argparse
import csv
import json
import sys

def _clip(v, n: int) -> str:
    return str(v or "").strip()[:n]


def build_payload(depts: list[dict], members: list[dict]) -> tuple[dict, dict]:
    ids = {_clip(r["부서ID"], 50) for r in depts}
    departments = []
    for i, r in enumerate(depts):
        parent = _clip(r.get("상위부서ID"), 50)
        departments.append({
            "id": "CSV-" + _clip(r["부서ID"], 50),
            "parent": "CSV-" + parent if parent in ids else None,
            "name": _clip(r["부서명"], 100),
            "order": i,
        })
    people, seen, skipped = [], set(), 0
    for i, r in enumerate(members):
        dept, uid = _clip(r.get("부서ID"), 50), _clip(r.get("사용자ID"), 50)
        if dept not in ids or not uid or not _clip(r.get("이름"), 100) or (uid, dept) in seen:
            skipped += 1
            continue
        seen.add((uid, dept))
        people.append({
            "id": "CSV-" + uid, "dept": "CSV-" + dept, "name": _clip(r["이름"], 100),
            "title": _clip(r.get("직위"), 50), "email": _clip(r.get("이메일"), 150),
            "ext": _clip(r.get("내선전화"), 30), "mobile": _clip(r.get("휴대전화"), 30), "order": i,
        })
    summary = {"departments": len(departments), "people": len(people), "skipped": skipped}
    return {"departments": departments, "people": people}, summary


def _read(path: str) -> list[dict]:
    with open(path, encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("departments_csv")
    ap.add_argument("members_csv")
    args = ap.parse_args()
    payload, summary = build_payload(_read(args.departments_csv), _read(args.members_csv))
    json.dump(payload, sys.stdout, ensure_ascii=False, separators=(",", ":"))
    print(json.dumps(summary, ensure_ascii=False), file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
