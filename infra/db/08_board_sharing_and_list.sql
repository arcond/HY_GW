-- =============================================================================
-- [4계층] 게시판 법인 간 공유 + 목록/검색/조회수/소프트삭제 지원
-- - 공유 게시판: board_masters.company_code(소유 법인) + board_shared_companies(추가 열람 법인)
-- - 소유·공유 법인 구성원은 게시판/게시글/첨부/댓글 조회 가능, 쓰기는 자기 법인 행만 (WITH CHECK 불변)
-- - 07의 board_* 정책을 이 파일이 덮어쓴다 (정책 이름은 동일). 멱등: 재실행 가능.
-- =============================================================================

-- 소프트 삭제 + 목록 성능 인덱스
ALTER TABLE board_posts ADD COLUMN IF NOT EXISTS deleted_at_utc TIMESTAMPTZ;
ALTER TABLE board_posts ADD COLUMN IF NOT EXISTS deleted_by VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_board_posts_list
    ON board_posts (board_id, is_pinned DESC, post_id DESC) WHERE deleted_at_utc IS NULL;
CREATE INDEX IF NOT EXISTS idx_board_comments_post ON board_comments (post_id);
CREATE INDEX IF NOT EXISTS idx_board_attachments_post ON board_attachments (post_id);

-- 게시판 공유 대상 법인
CREATE TABLE IF NOT EXISTS board_shared_companies (
    board_id       BIGINT      NOT NULL REFERENCES board_masters(board_id),
    company_code   VARCHAR(10) NOT NULL REFERENCES companies(company_code),
    created_by     VARCHAR(64),
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (board_id, company_code)
);
GRANT SELECT, INSERT ON board_shared_companies TO gw_app;

-- 앱 계정이 임시 테이블로 정의자 함수의 테이블 이름을 가로채지 못하게 TEMP 권한을 회수한다.
DO $$ BEGIN EXECUTE format('REVOKE TEMP ON DATABASE %I FROM PUBLIC', current_database()); END $$;

-- SECURITY DEFINER: 정책에서 RLS 재귀 없이 공유 게시판 ID를 조회한다.
-- 소유자는 초기화 슈퍼유저여야 한다 (비 슈퍼유저 소유면 FORCE RLS가 함수 안에도 적용되어 재귀한다).
CREATE OR REPLACE FUNCTION gw_shared_board_ids() RETURNS SETOF bigint
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  -- 공유받은 게시판 + 내 법인이 소유하면서 공유 중인 게시판 (소유 법인도 공유 법인 직원의 글을 읽어야 함)
  SELECT s.board_id FROM board_shared_companies s
   WHERE s.company_code = gw_current_company()
      OR s.board_id IN (SELECT m.board_id FROM board_masters m WHERE m.company_code = gw_current_company())
$$;

-- 조회수 증가: 타 법인 소유 행은 RLS상 UPDATE 불가하므로 DEFINER 함수로만 허용 (가시성 조건은 함수 안에서 재확인)
CREATE OR REPLACE FUNCTION gw_bump_post_view(p_post_id bigint) RETURNS integer
LANGUAGE sql VOLATILE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  UPDATE board_posts SET view_count = view_count + 1
   WHERE post_id = p_post_id AND deleted_at_utc IS NULL
     AND (company_code = 'ALL' OR company_code = gw_current_company()
          OR board_id IN (SELECT gw_shared_board_ids()))
  RETURNING view_count
$$;

REVOKE ALL ON FUNCTION gw_shared_board_ids() FROM PUBLIC;
REVOKE ALL ON FUNCTION gw_bump_post_view(bigint) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION gw_shared_board_ids() TO gw_app;
GRANT EXECUTE ON FUNCTION gw_bump_post_view(bigint) TO gw_app;

-- RLS 정책 (07 덮어쓰기)
ALTER TABLE board_shared_companies ENABLE ROW LEVEL SECURITY;
ALTER TABLE board_shared_companies FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS tenant_rls_board_masters ON board_masters;
CREATE POLICY tenant_rls_board_masters ON board_masters
    USING (company_code = 'ALL' OR company_code = gw_current_company()
           OR board_id IN (SELECT gw_shared_board_ids()))
    WITH CHECK (company_code = gw_current_company() OR (company_code = 'ALL' AND gw_global_write_allowed()));

DROP POLICY IF EXISTS tenant_rls_board_posts ON board_posts;
CREATE POLICY tenant_rls_board_posts ON board_posts
    USING (company_code = 'ALL' OR company_code = gw_current_company()
           OR board_id IN (SELECT gw_shared_board_ids()))
    WITH CHECK (company_code = gw_current_company() OR (company_code = 'ALL' AND gw_global_write_allowed()));

DROP POLICY IF EXISTS tenant_rls_board_attachments ON board_attachments;
CREATE POLICY tenant_rls_board_attachments ON board_attachments
    USING (company_code = 'ALL' OR company_code = gw_current_company()
           OR post_id IN (SELECT post_id FROM board_posts WHERE board_id IN (SELECT gw_shared_board_ids())))
    WITH CHECK (company_code = gw_current_company() OR (company_code = 'ALL' AND gw_global_write_allowed()));

DROP POLICY IF EXISTS tenant_rls_board_comments ON board_comments;
CREATE POLICY tenant_rls_board_comments ON board_comments
    USING (company_code = gw_current_company()
           OR post_id IN (SELECT post_id FROM board_posts WHERE board_id IN (SELECT gw_shared_board_ids())))
    WITH CHECK (company_code = gw_current_company());

DROP POLICY IF EXISTS tenant_rls_board_shared_companies ON board_shared_companies;
CREATE POLICY tenant_rls_board_shared_companies ON board_shared_companies
    -- 공유받은 법인도 같은 게시판의 전체 공유 목록을 볼 수 있다 (정의자 함수라 재귀 없음)
    USING (company_code = gw_current_company()
           OR board_id IN (SELECT gw_shared_board_ids())
           OR board_id IN (SELECT board_id FROM board_masters WHERE company_code = gw_current_company()))
    WITH CHECK (board_id IN (SELECT board_id FROM board_masters WHERE company_code = gw_current_company()));

-- 시드: 4개 법인 공동 사용 ERP 수정요청 게시판 (슈퍼유저 실행이라 RLS 우회)
INSERT INTO board_masters (company_code, board_code, board_name, description, allow_secret_comment, allow_attachment, track_read_receipt, created_by)
VALUES ('KR', 'ERP_REQUEST', 'ERP 수정요청 (법인 공유)', '한국·베트남·중국·인도네시아 공동 사용', FALSE, TRUE, FALSE, 'SYSTEM')
ON CONFLICT DO NOTHING;

INSERT INTO board_shared_companies (board_id, company_code, created_by)
SELECT b.board_id, c.code, 'SYSTEM'
  FROM board_masters b CROSS JOIN (VALUES ('VN'), ('CN'), ('ID')) AS c(code)
 WHERE b.company_code = 'KR' AND b.board_code = 'ERP_REQUEST'
ON CONFLICT DO NOTHING;
