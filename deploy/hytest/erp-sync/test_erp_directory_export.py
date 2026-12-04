"""build_payload 규칙 검사 (가짜 값만 사용). 실행: python3 -m unittest discover -s deploy/hytest/erp-sync"""
import unittest

from erp_directory_export import build_payload, rank_of

TREE = [
    {"code": "R", "name": "본사", "parent": ""},
    {"code": "A", "name": "영업", "parent": "R"},
    {"code": "A1", "name": "영업1", "parent": "A"},
]


def emp(no, dept, rank, stat="HR125100", hire="20200101"):
    return {"emp_no": no, "emp_nm": f"이름{no}", "dept_cd": dept, "high_bc": f"HR151{rank}", "stat_bc": stat, "hire_dt": hire}


class BuildPayloadTests(unittest.TestCase):
    def build(self, employees, contacts=()):
        return build_payload("KR", TREE, list(employees), list(contacts))

    def test_departments_and_parents(self):
        p, _ = self.build([emp("E1", "A1", 180)])
        self.assertEqual(p["departments"], [
            {"id": "ERP-R", "name": "본사", "parent": None},
            {"id": "ERP-A", "name": "영업", "parent": "ERP-R"},
            {"id": "ERP-A1", "name": "영업1", "parent": "ERP-A"},
        ])

    def test_status_filter_and_skip(self):
        p, s = self.build([
            emp("E1", "A1", 180),
            emp("E2", "A1", 180, stat="HR125200"),   # 휴직: 활성
            emp("E3", "A1", 180, stat="HR125400"),   # 퇴직: 제외
            emp("E4", "ZZ", 180),                    # 조직도에 없는 부서: 건너뜀
            emp("E1", "A1", 180),                    # 중복
        ])
        self.assertEqual([u["id"] for u in p["users"]], ["E1", "E2"])
        self.assertEqual(s["skipped"], 2)
        self.assertNotIn("_rank", p["users"][0])

    def test_email_real_placeholder_and_shared(self):
        p, s = self.build(
            [emp("E1", "A", 180), emp("E2", "A", 180), emp("E3", "A", 180), emp("E4", "A", 180)],
            [{"emp_no": "E1", "email": "e1@hy.example"}, {"emp_no": "E2", "email": "team@hy.example"},
             {"emp_no": "E3", "email": "TEAM@hy.example"}, {"emp_no": "E4", "email": "not-an-email"}],
        )
        self.assertEqual([u["email"] for u in p["users"]],
                         ["e1@hy.example", "E2@erp.invalid", "E3@erp.invalid", "E4@erp.invalid"])
        self.assertEqual(s["real_email"], 1)

    def test_heads(self):
        p, s = self.build([
            emp("C1", "R", 100),                    # 회장 → 대표
            emp("P1", "R", 110),                    # 사장 → 본사 부서장 후보
            emp("G1", "A", 120),                    # 고문 → 부서장 아님
            emp("M1", "A", 140, hire="20150101"),
            emp("M2", "A", 140, hire="20100101"),   # 같은 직위면 먼저 입사한 사람
            emp("S1", "A1", 180),                   # 과장 미만뿐인 부서 → 부서장 없음 (상위로 올라감)
        ])
        roles = {(r["role"], r["dept"]): r["user"] for r in p["roles"]}
        self.assertEqual(roles, {("ENTITY_HEAD", "ERP-R"): "C1", ("DEPT_HEAD", "ERP-R"): "P1", ("DEPT_HEAD", "ERP-A"): "M2"})
        self.assertEqual((s["dept_heads"], s["entity_heads"]), (2, 1))

    def test_title_from_rank_names(self):
        p, _ = build_payload("KR", TREE, [emp("E1", "A", 140), emp("E2", "A", 999)], [], {"HR151140": " 부장 "})
        self.assertEqual([u["title"] for u in p["users"]], ["부장", None])

    def test_rank_of(self):
        self.assertEqual(rank_of("HR151140"), 140)
        self.assertEqual(rank_of("HR1511301"), 130)
        self.assertIsNone(rank_of(None))
        self.assertIsNone(rank_of("HR152140"))


if __name__ == "__main__":
    unittest.main()
