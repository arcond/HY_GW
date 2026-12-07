"""org_csv_import.build_payload 규칙 검사 (가짜 값만 사용). 실행: python3 -m unittest discover -s deploy/hytest/erp-sync"""
import unittest

from org_csv_import import build_payload

DEPTS = [
    {"부서ID": "1", "상위부서ID": "", "부서명": "본사", "부서경로": "본사"},
    {"부서ID": "2", "상위부서ID": "1", "부서명": "영업", "부서경로": "본사 > 영업"},
    {"부서ID": "9", "상위부서ID": "", "부서명": "해외(사업장)", "부서경로": "해외(사업장)"},
    {"부서ID": "10", "상위부서ID": "9", "부서명": "창고", "부서경로": "해외(사업장) > 창고"},
]


def mem(uid, dept, name="이름"):
    return {"부서ID": dept, "사용자ID": uid, "이름": name, "직위": "사원", "이메일": "", "내선전화": "100", "휴대전화": ""}


class OrgCsvImportTests(unittest.TestCase):
    def test_sites_subtree_is_shown_and_parents_kept(self):
        p, s = build_payload(DEPTS, [mem("a", "2"), mem("b", "10")], ["해외(사업장)"])
        shown = {d["id"] for d in p["departments"] if d["show"]}
        self.assertEqual(shown, {"CSV-9", "CSV-10"})
        self.assertEqual([d["parent"] for d in p["departments"]], [None, "CSV-1", None, "CSV-9"])
        self.assertEqual([d["order"] for d in p["departments"]], [0, 1, 2, 3])
        self.assertEqual(s["people_shown"], 1)

    def test_concurrent_post_kept_duplicates_and_unknown_dept_skipped(self):
        p, s = build_payload(DEPTS, [mem("a", "2"), mem("a", "10"), mem("a", "2"), mem("c", "77"), mem("", "2"), mem("d", "2", "")], [])
        self.assertEqual([(x["id"], x["dept"]) for x in p["people"]], [("CSV-a", "CSV-2"), ("CSV-a", "CSV-10")])
        self.assertEqual(s["skipped"], 4)
        self.assertEqual(p["people"][0]["ext"], "100")


if __name__ == "__main__":
    unittest.main()
