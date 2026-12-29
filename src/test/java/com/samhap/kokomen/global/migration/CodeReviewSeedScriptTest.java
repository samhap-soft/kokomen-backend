package com.samhap.kokomen.global.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePoint;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewCorePointKind;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewDifficulty;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewLanguage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblem;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblemState;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

// V60(코드 리뷰 시드 문제)을 실제로 적용해 검증한다.
//
// BaseTest(앱의 Spring 컨텍스트)를 쓰지 않는다. MySQLDatabaseCleaner가 매 테스트 전에 모든 테이블을 TRUNCATE하므로
// 앱 테스트에서는 Flyway 시드가 남지 않는다. SystemDesignSeedScriptTest처럼 스크래치 스키마를 따로 만들어 Flyway로
// SEED_VERSION까지만 적용하고 그 위에서 단정한다. 마이그레이션 번호를 바꾸면 SEED_VERSION도 함께 바꾼다.
//
// 기대 값은 목(dev.kokomen.kr의 MSW 목 핸들러 y)에서 바이트 그대로 뽑은 테스트 리소스와 그 sha256이다.
class CodeReviewSeedScriptTest {

    private static final String SEED_VERSION = "60";
    private static final String SCRATCH_SCHEMA = "kokomen_test_v" + SEED_VERSION + "_code_review_scratch";
    private static final String ADMIN_JDBC_URL = "jdbc:mysql://localhost:13306/?serverTimezone=Asia/Seoul";
    private static final String SCRATCH_JDBC_URL =
            "jdbc:mysql://localhost:13306/" + SCRATCH_SCHEMA + "?serverTimezone=Asia/Seoul&characterEncoding=UTF-8";

    private static SingleConnectionDataSource dataSource;
    private static JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void migrateScratchSchemaThroughSeedVersion() throws SQLException {
        recreateScratchSchema();
        Flyway.configure()
                .dataSource(SCRATCH_JDBC_URL, "root", "root")
                .target(SEED_VERSION)
                .load()
                .migrate();
        dataSource = new SingleConnectionDataSource(SCRATCH_JDBC_URL, "root", "root", true);
        jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @AfterAll
    static void dropScratchSchema() throws SQLException {
        // @BeforeAll이 마이그레이션 도중에 실패하면 dataSource가 없다. 원래 실패 원인을 NPE로 덮지 않는다.
        if (dataSource != null) {
            dataSource.destroy();
        }
        try (Connection adminConnection = DriverManager.getConnection(ADMIN_JDBC_URL, "root", "root");
             Statement statement = adminConnection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + SCRATCH_SCHEMA);
        }
    }

    private static void recreateScratchSchema() throws SQLException {
        try (Connection adminConnection = DriverManager.getConnection(ADMIN_JDBC_URL, "root", "root");
             Statement statement = adminConnection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + SCRATCH_SCHEMA);
            statement.execute(
                    "CREATE DATABASE " + SCRATCH_SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
        }
    }

    @Test
    void BASIC_ACTIVE_문제가_하나다() {
        List<Map<String, Object>> problems = jdbcTemplate.queryForList(
                "SELECT code, difficulty, state, language FROM code_review_problem ORDER BY id");

        // 엔티티는 enum 컬럼을 이름(EnumType.STRING)으로 읽는다. 시작 API는 BASIC·ACTIVE 문제만 찾는다.
        assertThat(problems).singleElement().satisfies(problem -> assertAll(
                () -> assertThat(problem.get("code")).isEqualTo(CodeReviewSeedProblem.CODE),
                () -> assertThat(CodeReviewDifficulty.valueOf((String) problem.get("difficulty")))
                        .isEqualTo(CodeReviewDifficulty.BASIC),
                () -> assertThat(CodeReviewProblemState.valueOf((String) problem.get("state")))
                        .isEqualTo(CodeReviewProblemState.ACTIVE),
                () -> assertThat(CodeReviewLanguage.valueOf((String) problem.get("language")))
                        .isEqualTo(CodeReviewLanguage.JAVA)
        ));
    }

    // 프론트가 code.split("\n")으로 줄을 세고 코멘트 위치를 그 줄 번호로 보낸다. 서버와 줄 수가 어긋나면 코멘트 위치가 틀어진다.
    @Test
    void 코드와_설명은_목과_바이트가_같다() {
        Map<String, Object> problem = readProblem();
        String sourceCode = (String) problem.get("source_code");
        String description = (String) problem.get("description");

        assertAll(
                () -> assertThat(sourceCode).isEqualTo(CodeReviewSeedProblem.SOURCE_CODE),
                () -> assertThat(sha256(sourceCode)).isEqualTo(CodeReviewSeedProblem.SOURCE_CODE_SHA256),
                () -> assertThat(sourceCode.getBytes(StandardCharsets.UTF_8)).hasSize(2_089),
                () -> assertThat(sourceCode.split("\n", -1)).hasSize(CodeReviewSeedProblem.LINE_COUNT),
                () -> assertThat(sourceCode).doesNotContain("\r"),
                () -> assertThat(description).isEqualTo(CodeReviewSeedProblem.DESCRIPTION),
                () -> assertThat(sha256(description)).isEqualTo(CodeReviewSeedProblem.DESCRIPTION_SHA256)
        );
    }

    @Test
    void 제목_파일_이름_난이도_코멘트는_목과_같다() {
        Map<String, Object> problem = readProblem();

        assertAll(
                () -> assertThat(problem.get("title")).isEqualTo(CodeReviewSeedProblem.TITLE),
                () -> assertThat(problem.get("file_name")).isEqualTo(CodeReviewSeedProblem.FILE_NAME),
                () -> assertThat(problem.get("difficulty_comment")).isEqualTo(CodeReviewSeedProblem.DIFFICULTY_COMMENT)
        );
    }

    @Test
    void 핵심_포인트는_목의_세_개이고_줄이_코드_안이다() {
        List<Map<String, Object>> points = jdbcTemplate.queryForList("""
                SELECT p.point_no, p.kind, p.start_line, p.end_line, p.description
                FROM code_review_core_point p JOIN code_review_problem r ON r.id = p.problem_id
                WHERE r.code = ? ORDER BY p.point_no
                """, CodeReviewSeedProblem.CODE);

        assertAll(
                () -> assertThat(points)
                        .extracting(point -> point.get("point_no"), point -> point.get("kind"),
                                point -> point.get("start_line"), point -> point.get("end_line"),
                                point -> point.get("description"))
                        .containsExactly(CodeReviewSeedProblem.CORE_POINTS.stream()
                                .map(point -> tuple(point.pointNo(), point.kind().name(), point.startLine(),
                                        point.endLine(), point.description()))
                                .toArray(org.assertj.core.groups.Tuple[]::new)),
                () -> assertThat(points).allSatisfy(point -> assertThat(
                        CodeReviewCorePointKind.valueOf((String) point.get("kind"))).isNotNull())
        );
    }

    // 시작 API가 문제를 낼 때 보는 검사(CodeReviewProblem.isPlayableWith)를 시드 값이 통과해야 한다.
    @Test
    void 시드_문제는_출제_검사를_통과한다() {
        Map<String, Object> row = readProblem();
        CodeReviewProblem problem = new CodeReviewProblem((String) row.get("code"),
                CodeReviewDifficulty.valueOf((String) row.get("difficulty")),
                CodeReviewProblemState.valueOf((String) row.get("state")), (String) row.get("title"),
                (String) row.get("description"), (String) row.get("file_name"),
                CodeReviewLanguage.valueOf((String) row.get("language")), (String) row.get("source_code"),
                (String) row.get("difficulty_comment"));
        List<CodeReviewCorePoint> points = jdbcTemplate.query("""
                        SELECT point_no, kind, description, start_line, end_line FROM code_review_core_point
                        ORDER BY point_no
                        """,
                (rs, rowNum) -> new CodeReviewCorePoint(problem, rs.getInt("point_no"),
                        CodeReviewCorePointKind.valueOf(rs.getString("kind")), rs.getString("description"),
                        (Integer) rs.getObject("start_line"), (Integer) rs.getObject("end_line")));

        assertThat(problem.isPlayableWith(points)).isTrue();
    }

    // 목의 line_verdicts(줄별 흉내 판정)와 follow_up_questions(고정 꼬리질문)는 목 전용이라 시드에 넣지 않는다.
    @Test
    void 시드에는_면접_코멘트_판정_질문_답변_행이_없다() {
        assertAll(
                () -> assertThat(count("code_review_interview")).isZero(),
                () -> assertThat(count("code_review_comment")).isZero(),
                () -> assertThat(count("code_review_core_point_result")).isZero(),
                () -> assertThat(count("code_review_question")).isZero(),
                () -> assertThat(count("code_review_answer")).isZero()
        );
    }

    private static Map<String, Object> readProblem() {
        return jdbcTemplate.queryForMap("SELECT * FROM code_review_problem WHERE code = ?",
                CodeReviewSeedProblem.CODE);
    }

    private static long count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private static String sha256(String value) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
