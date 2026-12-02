-- =============================================================================
-- [4계층] 게시판 스키마 (antwork 카테고리/비밀댓글 + todakTodak 공지 읽음확인 + RLS)
-- =============================================================================
CREATE TABLE IF NOT EXISTS board_masters (
    board_id             BIGSERIAL PRIMARY KEY,
    company_code         VARCHAR(10)  NOT NULL,
    board_code           VARCHAR(50)  NOT NULL,
    board_name           VARCHAR(120) NOT NULL,
    description          TEXT,
    read_roles           TEXT[]       NOT NULL DEFAULT ARRAY['EMPLOYEE'],
    write_roles          TEXT[]       NOT NULL DEFAULT ARRAY['EMPLOYEE'],
    allow_secret_comment BOOLEAN      NOT NULL DEFAULT FALSE,
    allow_attachment     BOOLEAN      NOT NULL DEFAULT TRUE,
    track_read_receipt   BOOLEAN      NOT NULL DEFAULT FALSE, -- 공지사항 읽음 확인 여부
    active_yn            BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by           VARCHAR(64)  NOT NULL,
    created_at_utc       TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    UNIQUE (company_code, board_code)
);

CREATE TABLE IF NOT EXISTS board_posts (
    post_id        BIGSERIAL PRIMARY KEY,
    board_id       BIGINT       NOT NULL REFERENCES board_masters(board_id),
    company_code   VARCHAR(10)  NOT NULL,
    dept_id        VARCHAR(64)  NOT NULL,
    author_user_id VARCHAR(64)  NOT NULL,
    title          VARCHAR(255) NOT NULL,
    content_html   TEXT         NOT NULL,
    security_level VARCHAR(20)  NOT NULL DEFAULT 'INTERNAL',
    is_pinned      BOOLEAN      NOT NULL DEFAULT FALSE,
    view_count     INT          NOT NULL DEFAULT 0,
    created_at_utc TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    updated_at_utc TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);

CREATE TABLE IF NOT EXISTS board_comments (
    comment_id     BIGSERIAL PRIMARY KEY,
    post_id        BIGINT      NOT NULL REFERENCES board_posts(post_id) ON DELETE CASCADE,
    company_code   VARCHAR(10) NOT NULL,
    author_user_id VARCHAR(64) NOT NULL,
    content        TEXT        NOT NULL,
    is_secret      BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at_utc TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);

-- 공지사항 읽음 확인 테이블 (todakTodak NoCheckVO 패턴)
CREATE TABLE IF NOT EXISTS board_read_receipts (
    post_id        BIGINT      NOT NULL REFERENCES board_posts(post_id) ON DELETE CASCADE,
    user_id        VARCHAR(64) NOT NULL,
    company_code   VARCHAR(10) NOT NULL,
    read_at_utc    TIMESTAMPTZ NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
    PRIMARY KEY (post_id, user_id)
);

ALTER TABLE board_posts ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_rls_board_posts ON board_posts
    USING (company_code = 'ALL' OR company_code = current_setting('app.current_company_code', true));

-- [antwork BoardFileController 패턴] 게시판 첨부파일 메타데이터 테이블 (보안등급별 다운로드 통제)
CREATE TABLE IF NOT EXISTS board_attachments (
    file_id         BIGSERIAL PRIMARY KEY,
    post_id         BIGINT       NOT NULL REFERENCES board_posts(post_id) ON DELETE CASCADE,
    company_code    VARCHAR(10)  NOT NULL,
    original_name   VARCHAR(255) NOT NULL,
    stored_key      VARCHAR(255) UNIQUE NOT NULL, -- UUID 기반 객체 스토리지/로컬 저장 키 (Path Traversal 차단)
    content_type    VARCHAR(100) NOT NULL,
    file_size_bytes BIGINT       NOT NULL,
    security_level  VARCHAR(20)  NOT NULL DEFAULT 'INTERNAL', -- PUBLIC(Edge 캐시 허용) / INTERNAL / CONFIDENTIAL(no-store)
    uploaded_by     VARCHAR(64)  NOT NULL,
    uploaded_at_utc TIMESTAMPTZ  NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC')
);

ALTER TABLE board_attachments ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_rls_board_attachments ON board_attachments
    USING (company_code = 'ALL' OR company_code = current_setting('app.current_company_code', true));
