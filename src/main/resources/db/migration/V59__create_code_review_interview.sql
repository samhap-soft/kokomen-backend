-- 코드 리뷰 면접.
-- interview 행(interview_type = 'CODE_REVIEW')이 부모이고, 코드 리뷰에만 있는 데이터를 아래 7개 테이블에 둔다.
-- interview_type은 VARCHAR(50)이라 새 값에 DDL이 필요 없다(V33).
-- 테이블명은 엔티티 클래스명의 snake_case와 같아야 하고, 모든 테이블에 id 컬럼이 있어야 한다.
-- docs 프로파일의 H2AutoIncrementCleaner가 엔티티명으로 테이블을 추측해 ALTER TABLE ... ALTER COLUMN ID를 실행한다.
-- enum 성격의 컬럼은 V56(시스템 설계)처럼 VARCHAR로 둔다. 글자 수 한도는 API 검증(JS .length 기준)과 같다.

-- 문제(시드). 동료가 새 파일 하나를 추가한 PR이다. 면접 기록이 문제·핵심 포인트 행을 참조하므로 한 번 넣은 행의 내용은 고치지 않는다.
-- 내용을 바꿀 때는 새 code로 문제를 넣고 이전 문제의 state를 INACTIVE로 바꾼다.
-- source_code는 PR에 추가된 파일 내용(API의 problem.code)이고 줄바꿈은 \n이다. 줄 번호는 프론트와 같이 split("\n")의 순서다.
CREATE TABLE code_review_problem
(
    id                 BIGINT        NOT NULL AUTO_INCREMENT,
    code               VARCHAR(50)   NOT NULL,
    difficulty         VARCHAR(20)   NOT NULL,
    state              VARCHAR(20)   NOT NULL,
    title              VARCHAR(200)  NOT NULL,
    description        VARCHAR(2000) NOT NULL,
    file_name          VARCHAR(100)  NOT NULL,
    language           VARCHAR(20)   NOT NULL,
    source_code        TEXT          NOT NULL,
    difficulty_comment VARCHAR(500)  NOT NULL,
    created_at         DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_code_review_problem_code UNIQUE (code),
    -- 시작 API가 난이도별 ACTIVE 문제를 찾는다.
    KEY idx_code_review_problem_difficulty_state (difficulty, state)
);

-- 핵심 포인트. 운영자가 문제마다 2~4개 정한다. point_no는 문제 안 번호(1부터)이고 API의 core_points[].id다.
-- 특정 줄에 묶기 어려운 항목은 줄 범위가 없다(둘 다 NULL). 면접이 끝나기 전에는 어떤 응답에도 넣지 않는다.
CREATE TABLE code_review_core_point
(
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    problem_id  BIGINT       NOT NULL,
    point_no    INT          NOT NULL,
    kind        VARCHAR(20)  NOT NULL,
    description VARCHAR(300) NOT NULL,
    start_line  INT          NULL,
    end_line    INT          NULL,
    created_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    -- leftmost가 problem_id라서 FK가 요구하는 인덱스도 이것이 겸한다.
    CONSTRAINT uk_code_review_core_point_no UNIQUE (problem_id, point_no),
    CONSTRAINT fk_code_review_core_point_problem
        FOREIGN KEY (problem_id) REFERENCES code_review_problem (id),
    CONSTRAINT chk_code_review_core_point_lines
        CHECK ((start_line IS NULL AND end_line IS NULL)
            OR (start_line IS NOT NULL AND end_line IS NOT NULL AND start_line >= 1 AND start_line <= end_line))
);

-- 면접과 1:1. interview 행이 소유자·면접 상태·종료 시각·종합 피드백·등급 합 점수를, 이 행이 단계·리뷰 제출본(총평)·리뷰 평가·리포트
-- 점수를 갖는다. review_summary가 NULL이면 리뷰를 내지 않았고, 코멘트만 낸 리뷰는 빈 문자열이다. 리뷰 제출본은 평가 전에 저장한다.
-- interview_id를 공유 PK로 쓰지 않고 별도 id를 두는 이유는 위의 H2AutoIncrementCleaner 제약이다.
CREATE TABLE code_review_interview
(
    id                 BIGINT        NOT NULL AUTO_INCREMENT,
    interview_id       BIGINT        NOT NULL,
    problem_id         BIGINT        NOT NULL,
    stage              VARCHAR(20)   NOT NULL,
    review_summary     VARCHAR(2000) NULL,
    review_answer_rank VARCHAR(20)   NULL,
    review_feedback    VARCHAR(2000) NULL,
    report_score       INT           NULL,
    created_at         DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_code_review_interview_interview_id UNIQUE (interview_id),
    KEY idx_code_review_interview_problem_id (problem_id),
    CONSTRAINT fk_code_review_interview_interview
        FOREIGN KEY (interview_id) REFERENCES interview (id),
    CONSTRAINT fk_code_review_interview_problem
        FOREIGN KEY (problem_id) REFERENCES code_review_problem (id),
    CONSTRAINT chk_code_review_interview_report_score
        CHECK (report_score IS NULL OR report_score BETWEEN 0 AND 100)
);

-- 리뷰 코멘트와 그 판정. 리뷰를 낼 때 코멘트마다 한 행을 넣고, 평가가 끝나면 같은 행에 판정을 기록한다(평가 전에는 verdict, reason,
-- matched_point_nos가 NULL). comment_no는 면접 안에서 제출 순서대로 붙인 번호(1~30)이고 API의 comment_id다. 평가에 실패한 리뷰를
-- 다시 내면 이전 행을 지우고 1부터 다시 붙인다. matched_point_nos는 MATCHED일 때 짚은 핵심 포인트 번호의 JSON 배열이다.
-- problem_id는 면접의 문제를 그대로 옮긴 값이다. 운영자가 문제별 VALID_EXTRA 코멘트를 보고 핵심 포인트를 보강할 때 쓴다.
CREATE TABLE code_review_comment
(
    id                       BIGINT        NOT NULL AUTO_INCREMENT,
    code_review_interview_id BIGINT        NOT NULL,
    problem_id               BIGINT        NOT NULL,
    comment_no               INT           NOT NULL,
    start_line               INT           NOT NULL,
    end_line                 INT           NOT NULL,
    body                     VARCHAR(1000) NOT NULL,
    verdict                  VARCHAR(20)   NULL,
    reason                   VARCHAR(500)  NULL,
    matched_point_nos        JSON          NULL,
    created_at               DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_code_review_comment_no UNIQUE (code_review_interview_id, comment_no),
    KEY idx_code_review_comment_problem_verdict (problem_id, verdict),
    CONSTRAINT fk_code_review_comment_interview
        FOREIGN KEY (code_review_interview_id) REFERENCES code_review_interview (id),
    CONSTRAINT fk_code_review_comment_problem
        FOREIGN KEY (problem_id) REFERENCES code_review_problem (id),
    CONSTRAINT chk_code_review_comment_no
        CHECK (comment_no BETWEEN 1 AND 30),
    CONSTRAINT chk_code_review_comment_lines
        CHECK (start_line >= 1 AND start_line <= end_line)
);

-- 핵심 포인트 판정 결과. 리뷰 평가를 저장할 때 포인트마다 한 행씩 넣는다. found는 코멘트나 총평에서 짚었는지다(API의 is_found).
CREATE TABLE code_review_core_point_result
(
    id                       BIGINT      NOT NULL AUTO_INCREMENT,
    code_review_interview_id BIGINT      NOT NULL,
    core_point_id            BIGINT      NOT NULL,
    found                    BOOLEAN     NOT NULL,
    created_at               DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_code_review_core_point_result_point UNIQUE (code_review_interview_id, core_point_id),
    KEY idx_code_review_core_point_result_point_id (core_point_id),
    CONSTRAINT fk_code_review_core_point_result_interview
        FOREIGN KEY (code_review_interview_id) REFERENCES code_review_interview (id),
    CONSTRAINT fk_code_review_core_point_result_point
        FOREIGN KEY (core_point_id) REFERENCES code_review_core_point (id)
);

-- 꼬리질문. 1번은 리뷰 평가가, 2·3번은 앞 답변의 채점이 만들어 한 행씩 넣는다. question_order(1~3)는 API의 question_id로 쓴다.
-- (면접, 순번) 유니크가 같은 순번 질문의 중복 생성을 DB에서 막는다.
CREATE TABLE code_review_question
(
    id                       BIGINT       NOT NULL AUTO_INCREMENT,
    code_review_interview_id BIGINT       NOT NULL,
    question_order           INT          NOT NULL,
    content                  VARCHAR(500) NOT NULL,
    created_at               DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_code_review_question_order UNIQUE (code_review_interview_id, question_order),
    CONSTRAINT fk_code_review_question_interview
        FOREIGN KEY (code_review_interview_id) REFERENCES code_review_interview (id),
    CONSTRAINT chk_code_review_question_order
        CHECK (question_order BETWEEN 1 AND 3)
);

-- 꼬리질문 답변. 채점에 성공한 답변만 저장한다. 질문당 답변 1개를 DB가 강제한다.
CREATE TABLE code_review_answer
(
    id          BIGINT        NOT NULL AUTO_INCREMENT,
    question_id BIGINT        NOT NULL,
    content     VARCHAR(3000) NOT NULL,
    answer_rank VARCHAR(20)   NOT NULL,
    feedback    VARCHAR(2000) NOT NULL,
    created_at  DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_code_review_answer_question_id UNIQUE (question_id),
    CONSTRAINT fk_code_review_answer_question
        FOREIGN KEY (question_id) REFERENCES code_review_question (id)
);
