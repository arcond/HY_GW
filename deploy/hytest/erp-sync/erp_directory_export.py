#!/usr/bin/env python3
"""ERP 직원·부서 스냅샷 내보내기 (읽기 전용). hytest 에서 hy0000 으로 실행한다.

- 기존 승인된 읽기 전용 경로(hy-erp-live-query 소켓, 서비스 계정)만 쓴다. ERP 에 쓰지 않는다.
- 조회 화면: hra220_dept_tree(조직 LIST), hra100_g10(사원검색, 부서별), hra150_g10(전화번호현황, 이메일만 사용)
- 개인정보는 이름·사번·부서·직위·회사 이메일만 남긴다 (주민번호·주소·전화는 읽어도 버린다).
- 결과 JSON 은 stdout, 건수 요약은 stderr. 그룹웨어 반영은 run-erp-sync.sh 가 gw_sync_erp_directory() 로 한다.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import re
import sys
from pathlib import Path

# 인사 상태(HR125): 근무·휴직·공상은 활성 (2026-12-04 사용자 결정)
ACTIVE_STATUS = {"HR125100", "HR125200", "HR125300"}
# 직위(HR151) 뒤 3자리: 100 회장, 110 사장, 120 고문, ... 150 과장, 180 사원
ENTITY_HEAD_RANKS = {100, 110}
NOT_DEPT_HEAD_RANKS = {120}  # 고문
DEPT_HEAD_MAX_RANK = 150     # 과장 이상만 부서장 후보
EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")
PLACEHOLDER_DOMAIN = "erp.invalid"


def rank_of(high_bc) -> int | None:
    """'HR151140' → 140, 'HR1511301'(연구소장) → 130. 알 수 없으면 None."""
    s = str(high_bc or "")
    return int(s[5:8]) if s.startswith("HR151") and s[5:8].isdigit() else None


def dept_id(code) -> str:
    return f"ERP-{str(code).strip()}"


def build_payload(company: str, tree: list[dict], employees: list[dict], contacts: list[dict],
                  rank_names: dict[str, str] | None = None) -> tuple[dict, dict]:
    rank_names = rank_names or {}
    codes = {str(r["code"]).strip() for r in tree}
    departments = [
        {
            "id": dept_id(r["code"]),
            "name": str(r.get("name") or r["code"]).strip()[:100],
            "parent": dept_id(r["parent"]) if str(r.get("parent") or "").strip() in codes else None,
        }
        for r in tree
    ]

    emails: dict[str, str] = {}
    for r in contacts:
        e = str(r.get("email") or "").strip()
        if EMAIL_RE.fullmatch(e) and len(e) <= 150:
            emails[str(r["emp_no"]).strip()] = e
    taken = [e.casefold() for e in emails.values()]
    shared = {e for e in taken if taken.count(e) > 1}  # 공용 주소는 UNIQUE 위반이라 누구에게도 주지 않는다

    users, skipped, seen = [], 0, set()
    for r in employees:
        emp = str(r.get("emp_no") or "").strip()
        dept = str(r.get("dept_cd") or "").strip()
        if r.get("stat_bc") not in ACTIVE_STATUS:
            continue
        if not emp or len(emp) > 60 or dept not in codes or emp in seen:
            skipped += 1
            continue
        seen.add(emp)
        email = emails.get(emp)
        if not email or email.casefold() in shared:
            email = f"{emp}@{PLACEHOLDER_DOMAIN}"
        users.append({
            "id": emp,
            "name": str(r.get("emp_nm") or emp).strip()[:100],
            "email": email,
            "dept": dept_id(dept),
            "title": (rank_names.get(str(r.get("high_bc") or "").strip()) or "").strip()[:50] or None,
            "_rank": rank_of(r.get("high_bc")),
            "_hire": str(r.get("hire_dt") or "99999999"),
        })

    def seniority(u):
        return (u["_rank"], u["_hire"], u["id"])

    roles = []
    ranked = [u for u in users if u["_rank"] is not None]
    entity = min((u for u in ranked if u["_rank"] in ENTITY_HEAD_RANKS), key=seniority, default=None)
    if entity:
        roles.append({"user": entity["id"], "dept": entity["dept"], "role": "ENTITY_HEAD"})
    by_dept: dict[str, list] = {}
    for u in ranked:
        if u is not entity and u["_rank"] <= DEPT_HEAD_MAX_RANK and u["_rank"] not in NOT_DEPT_HEAD_RANKS:
            by_dept.setdefault(u["dept"], []).append(u)
    for d, members in sorted(by_dept.items()):
        roles.append({"user": min(members, key=seniority)["id"], "dept": d, "role": "DEPT_HEAD"})

    for u in users:
        del u["_rank"], u["_hire"]
    summary = {
        "departments": len(departments),
        "users": len(users),
        "skipped": skipped,
        "real_email": sum(1 for u in users if not u["email"].endswith("@" + PLACEHOLDER_DOMAIN)),
        "dept_heads": sum(1 for r in roles if r["role"] == "DEPT_HEAD"),
        "entity_heads": sum(1 for r in roles if r["role"] == "ENTITY_HEAD"),
    }
    return {"company": company, "departments": departments, "users": users, "roles": roles}, summary


async def fetch(client, actor: str) -> tuple[list[dict], list[dict], list[dict], dict[str, str]]:
    async def q(code, params):
        reply = await client.request("query_workset", actor=actor, workset_code=code, parameters=params, max_rows=500)
        r = reply.get("result", reply)
        rows = [dict(zip(r["columns"], x)) for x in r["rows"]]
        if len(rows) >= 500:  # 상한에 닿으면 잘린 것일 수 있으니 반영하지 않는다
            raise RuntimeError(f"{code} {params}: 500행 상한 도달")
        return rows

    tree = await q("hra220_dept_tree", {})
    employees = []
    for r in tree:
        employees += await q("hra100_g10", {"f_dept_cd": str(r["code"]).strip()})
    contacts = []
    for stat in sorted(ACTIVE_STATUS):
        contacts += await q("hra150_g10", {"stat_bc": stat})
    # 직위 코드(HR151) 이름: 기초코드소분류
    rank_names = {str(r["base_cd"]).strip(): str(r.get("nm1") or "") for r in await q("bca100L_g20", {"main_cd": "HR151"})}
    return tree, employees, contacts, rank_names


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--live-query-dir", default="/opt/hy-erp-live-inventory")
    ap.add_argument("--company", default="KR")
    ap.add_argument("--actor", default="gw-erp-sync")
    args = ap.parse_args()
    sys.path.insert(0, str(Path(args.live_query_dir)))
    from live_query_client import LiveQueryClient  # noqa: E402

    tree, employees, contacts, rank_names = asyncio.run(fetch(LiveQueryClient(), args.actor))
    payload, summary = build_payload(args.company, tree, employees, contacts, rank_names)
    json.dump(payload, sys.stdout, ensure_ascii=False, separators=(",", ":"))
    print(json.dumps(summary, ensure_ascii=False), file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
