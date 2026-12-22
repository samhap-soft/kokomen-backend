package com.samhap.kokomen.interview.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.samhap.kokomen.global.BaseControllerTest;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewMockContract;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProceedStateTestSupport;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.interview.service.codereview.CodeReviewProceedStateStore;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 프론트가 실제로 기대하는 계약인 dev.kokomen.kr 목(codereview/mock-contract)과 백엔드 응답을 단계마다 비교한다. 같은 입력(리뷰 코멘트·
 * 총평·답변)과 목이 흉내 낸 것과 같은 판정으로 상태를 만들고(CodeReviewInterviewTestSupport), 키 집합·null 위치·값 타입·배열 길이와
 * 단계·상태·개수 같은 값을 맞춘다. 면접 id는 목이 지어낸 값이라 비교하지 않는다.
 */
class CodeReviewMockContractTest extends BaseControllerTest {

    private static final String INTERVIEW_URL = "/api/v1/interviews/code-review/{interviewId}";
    private static final String REVIEW_URL = "/api/v1/interviews/code-review/{interviewId}/review";
    private static final String ANSWER_RESULT_URL =
            "/api/v1/interviews/code-review/{interviewId}/questions/{questionId}";
    private static final String REPORT_URL = "/api/v1/interviews/code-review/{interviewId}/report";
    private static final String FAILED_REVIEW_SUMMARY = "[평가 실패 시연]";
    // 면접 조회에서 목과 값까지 같아야 하는 자리. interview_id만 뺀다.
    private static final Set<String> INTERVIEW_EXACT_PATHS = Set.of(
            "interview_type", "interview_state", "difficulty", "stage",
            "problem.title", "problem.description", "problem.file_name", "problem.language", "problem.code",
            "review.comments[].comment_id", "review.comments[].start_line", "review.comments[].end_line",
            "review.comments[].body", "review.summary",
            "cur_question_id", "cur_question",
            "prev_questions_and_answers[].question_id", "prev_questions_and_answers[].question",
            "prev_questions_and_answers[].answer",
            "cur_question_count", "max_question_count", "cur_answer_proceed_state");
    // 폴링 응답은 모든 값이 목과 같아야 한다(리뷰 등급은 같은 판정으로 서버가 계산한 값이다).
    private static final Set<String> STEP_RESULT_EXACT_PATHS = Set.of(
            "proceed_state", "interview_state", "stage", "cur_answer_rank", "next_question_id", "next_question");

    // 리포트에서 목과 값까지 같아야 하는 자리. 점수(목은 등급 평균, 백엔드는 발견률 + 등급 평균)·피드백·판정 이유·회원 점수는 목이
    // 흉내 낸 값이라 키와 타입만 맞춘다. user_cur_rank·user_prev_rank는 백엔드에 두지 않기로 해서(결정 3) 목에서 뺀다.
    private static final Set<String> REPORT_EXACT_PATHS = Set.of(
            "difficulty", "difficulty_comment",
            "problem.title", "problem.description", "problem.file_name", "problem.language", "problem.code",
            "review.comments[].comment_id", "review.comments[].start_line", "review.comments[].end_line",
            "review.comments[].body", "review.summary", "review.answer_rank",
            "core_points[].id", "core_points[].kind", "core_points[].line_range", "core_points[].description",
            "core_points[].is_found", "core_points[].matched_comment_ids",
            "comment_evaluations[].comment_id", "comment_evaluations[].verdict",
            "comment_evaluations[].matched_point_ids",
            "core_found_count", "core_total_count", "extra_valid_count",
            "feedbacks[].question_id", "feedbacks[].question", "feedbacks[].answer", "feedbacks[].answer_rank");

    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewProceedStateTestSupport stateTestSupport;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private ObjectMapper objectMapper;

    private Member member;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
        member = memberRepository.save(MemberFixtureBuilder.builder().build());
        session = new MockHttpSession();
        session.setAttribute("MEMBER_ID", member.getId());
    }

    @Test
    void 리뷰를_내기_전_면접_조회가_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();

        assertInterviewMatches("interview-writing", interviewId);
    }

    @Test
    void 리뷰_평가_중_면접_조회가_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markPending(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);

        assertInterviewMatches("interview-review-pending", interviewId);
    }

    @Test
    void 리뷰_평가_실패_면접_조회가_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveSubmittedReview(member, FAILED_REVIEW_SUMMARY).getInterview()
                .getId();
        stateTestSupport.markFailed(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);

        assertInterviewMatches("interview-review-failed", interviewId);
    }

    @Test
    void 꼬리질문_답_전_면접_조회가_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();

        assertInterviewMatches("interview-follow-up", interviewId);
    }

    @Test
    void 꼬리질문_답변_평가_중_면접_조회가_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        stateTestSupport.markPending(interviewId, 1);

        assertInterviewMatches("interview-follow-up-pending", interviewId);
    }

    @Test
    void 꼬리질문_답변_평가_실패_면접_조회가_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markFailed(interviewId, 2);

        assertInterviewMatches("interview-follow-up-failed", interviewId);
    }

    @Test
    void 끝난_면접_조회가_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();

        assertInterviewMatches("interview-finished", interviewId);
    }

    @Test
    void 리뷰_평가_중_폴링이_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markPending(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);

        assertStepResultMatches("review-result-pending", REVIEW_URL, interviewId);
    }

    @Test
    void 리뷰_평가_실패_폴링이_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveSubmittedReview(member, FAILED_REVIEW_SUMMARY).getInterview()
                .getId();
        stateTestSupport.markFailed(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);

        assertStepResultMatches("review-result-failed", REVIEW_URL, interviewId);
    }

    @Test
    void 리뷰_평가_완료_폴링이_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();

        assertStepResultMatches("review-result-completed", REVIEW_URL, interviewId);
    }

    @Test
    void 꼬리질문_답변_평가_중_폴링이_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        stateTestSupport.markPending(interviewId, 1);

        assertStepResultMatches("answer-result-pending", ANSWER_RESULT_URL, interviewId, 1);
    }

    @Test
    void 꼬리질문_답변_평가_실패_폴링이_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markFailed(interviewId, 2);

        assertStepResultMatches("answer-result-failed", ANSWER_RESULT_URL, interviewId, 2);
    }

    @Test
    void 꼬리질문_답변_완료_폴링이_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();

        assertStepResultMatches("answer-result-completed", ANSWER_RESULT_URL, interviewId, 1);
    }

    // 마지막 답변의 결과는 면접 종료(FINISHED)이고 다음 질문 자리는 키를 남긴 null이다.
    @Test
    void 마지막_꼬리질문_답변_완료_폴링이_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();

        assertStepResultMatches("answer-result-finished", ANSWER_RESULT_URL, interviewId, 3);
    }

    @Test
    void 리포트가_목과_같다() throws Exception {
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();
        JsonNode actual = readBody(mockMvc.perform(get(REPORT_URL, interviewId).session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        assertThat(CodeReviewMockContract.differences(CodeReviewMockContract.without(
                        CodeReviewMockContract.read("report"), "user_cur_rank", "user_prev_rank"), actual,
                REPORT_EXACT_PATHS)).isEmpty();
    }

    private void assertStepResultMatches(String fixtureName, String url, Object... uriVariables) throws Exception {
        JsonNode actual = readBody(mockMvc.perform(get(url, uriVariables).session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        assertThat(CodeReviewMockContract.differences(CodeReviewMockContract.read(fixtureName), actual,
                STEP_RESULT_EXACT_PATHS)).isEmpty();
    }

    private void assertInterviewMatches(String fixtureName, Long interviewId) throws Exception {
        JsonNode actual = readBody(mockMvc.perform(get(INTERVIEW_URL, interviewId).session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        assertThat(CodeReviewMockContract.differences(CodeReviewMockContract.read(fixtureName), actual,
                INTERVIEW_EXACT_PATHS)).isEmpty();
    }

    private JsonNode readBody(String body) {
        return objectMapper.readTree(body);
    }
}
