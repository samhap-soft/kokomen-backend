package com.samhap.kokomen.interview.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.springframework.restdocs.headers.HeaderDocumentation.headerWithName;
import static org.springframework.restdocs.headers.HeaderDocumentation.requestHeaders;
import static org.springframework.restdocs.mockmvc.MockMvcRestDocumentation.document;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.get;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.post;
import static org.springframework.restdocs.payload.PayloadDocumentation.fieldWithPath;
import static org.springframework.restdocs.payload.PayloadDocumentation.responseFields;
import static org.springframework.restdocs.request.RequestDocumentation.parameterWithName;
import static org.springframework.restdocs.request.RequestDocumentation.pathParameters;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.samhap.kokomen.global.BaseControllerTest;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemFixtureBuilder;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProblemTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProceedStateTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewSeedProblem;
import com.samhap.kokomen.global.fixture.interview.InterviewFixtureBuilder;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewType;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewInterview;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewProblemState;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.service.codereview.CodeReviewProceedStateStore;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.restdocs.payload.FieldDescriptor;
import org.springframework.restdocs.payload.JsonFieldType;
import org.springframework.restdocs.payload.ResponseFieldsSnippet;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class CodeReviewInterviewControllerTest extends BaseControllerTest {

    private static final String START_URL = "/api/v1/interviews/code-review";
    private static final String INTERVIEW_URL = "/api/v1/interviews/code-review/{interviewId}";

    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewProblemTestSupport problemTestSupport;
    @Autowired
    private CodeReviewProceedStateTestSupport stateTestSupport;
    @Autowired
    private CodeReviewInterviewRepository codeReviewInterviewRepository;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private ObjectMapper objectMapper;

    // 면접 id가 질문 순번·코멘트 번호와, 질문 PK가 순번과 우연히 같아지지 않게 다른 회원의 기록을 먼저 둔다.
    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    @Test
    void 코드_리뷰_면접을_시작한다() throws Exception {
        // given
        Member member = saveMemberWithTokens(4);
        problemTestSupport.saveProblem();
        MockHttpSession session = loginSession(member);

        // when
        MvcResult result = mockMvc.perform(post(START_URL)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                )
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.interview_id").isNumber())
                .andDo(document("code-review-interview-start",
                        requestHeaders(
                                headerWithName("Cookie").description("로그인 세션을 위한 JSESSIONID 쿠키")
                        ),
                        responseFields(
                                fieldWithPath("interview_id").description("생성된 코드 리뷰 면접 ID")
                        )
                ))
                .andReturn();

        // then
        Long interviewId = readBody(result).get("interview_id").asLong();
        Interview interview = interviewRepository.findById(interviewId).orElseThrow();
        assertAll(
                () -> assertThat(interview.getInterviewType()).isEqualTo(InterviewType.CODE_REVIEW),
                () -> assertThat(interview.getMember().getId()).isEqualTo(member.getId()),
                () -> assertThat(codeReviewInterviewRepository.findByInterviewId(interviewId)).get()
                        .extracting(CodeReviewInterview::getStage).isEqualTo(CodeReviewStage.REVIEW),
                () -> assertThat(readTokenCount(member)).isEqualTo(4)
        );
    }

    @Test
    void 토큰이_4개보다_적으면_시작할_수_없다() throws Exception {
        // given
        Member member = saveMemberWithTokens(3);
        problemTestSupport.saveProblem();
        MockHttpSession session = loginSession(member);
        long interviewCount = interviewRepository.count();

        // when & then
        mockMvc.perform(post(START_URL)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                )
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("토큰 갯수가 부족합니다."))
                .andDo(document("code-review-interview-start-not-enough-tokens",
                        responseFields(
                                fieldWithPath("message").description("FREE와 PAID 토큰을 합해 4개보다 적을 때의 오류 문구")
                        )
                ));
        assertThat(interviewRepository.count()).isEqualTo(interviewCount);
    }

    @Test
    void 출제할_문제가_없으면_시작할_수_없다() throws Exception {
        // given
        Member member = saveMemberWithTokens(4);
        problemTestSupport.saveProblem(
                CodeReviewProblemFixtureBuilder.builder().state(CodeReviewProblemState.INACTIVE));
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(post(START_URL)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                )
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("지금은 출제할 코드 리뷰 문제가 없어요. 잠시 후 다시 시도해 주세요."))
                .andDo(document("code-review-interview-start-no-problem",
                        responseFields(
                                fieldWithPath("message").description("출제할 문제가 없거나 문제 데이터가 잘못됐을 때의 안내 문구")
                        )
                ));
    }

    @Test
    void 시작과_조회는_로그인하지_않으면_401() throws Exception {
        // given
        problemTestSupport.saveProblem();
        Long interviewId = interviewTestSupport.saveInterview(saveMember()).getInterview().getId();
        long interviewCount = interviewRepository.count();

        // when & then
        mockMvc.perform(post(START_URL))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("로그인이 필요합니다"));
        mockMvc.perform(get(INTERVIEW_URL, interviewId))
                .andExpect(status().isUnauthorized());
        assertThat(interviewRepository.count()).isEqualTo(interviewCount);
    }

    // 문서는 모든 코드 리뷰 API가 로그인하지 않으면 401이라고 하고, 프론트는 401이면 로그인 화면으로 보낸다.
    @Test
    void 리뷰와_답변과_리포트도_로그인하지_않으면_401() throws Exception {
        // given
        Long interviewId = interviewTestSupport.saveInterview(saveMember()).getInterview().getId();
        String reviewBody = "{\"comments\": [], \"summary\": \"총평이에요.\"}";
        String answerBody = "{\"answer\": \"답변이에요.\"}";

        // when & then
        for (MockHttpServletRequestBuilder request : List.of(
                post(INTERVIEW_URL + "/review", interviewId)
                        .contentType(MediaType.APPLICATION_JSON).content(reviewBody),
                get(INTERVIEW_URL + "/review", interviewId),
                post(INTERVIEW_URL + "/questions/{questionId}/answers", interviewId, 1)
                        .contentType(MediaType.APPLICATION_JSON).content(answerBody),
                get(INTERVIEW_URL + "/questions/{questionId}", interviewId, 1),
                get(INTERVIEW_URL + "/report", interviewId))) {
            mockMvc.perform(request)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("로그인이 필요합니다"));
        }
        assertThat(codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow().isReviewSubmitted())
                .isFalse();
    }

    @Test
    void 리뷰를_내기_전의_면접을_조회한다() throws Exception {
        // given
        Member member = saveMember();
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when
        MvcResult result = mockMvc.perform(get(INTERVIEW_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.interview_id").value(interviewId))
                .andExpect(jsonPath("$.interview_type").value("CODE_REVIEW"))
                .andExpect(jsonPath("$.interview_state").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.difficulty").value("BASIC"))
                .andExpect(jsonPath("$.stage").value("REVIEW"))
                .andExpect(jsonPath("$.problem.title").value(CodeReviewSeedProblem.TITLE))
                .andExpect(jsonPath("$.problem.description").value(CodeReviewSeedProblem.DESCRIPTION))
                .andExpect(jsonPath("$.problem.file_name").value(CodeReviewSeedProblem.FILE_NAME))
                .andExpect(jsonPath("$.problem.language").value("JAVA"))
                .andExpect(jsonPath("$.problem.code").value(CodeReviewSeedProblem.SOURCE_CODE))
                .andExpect(jsonPath("$.review").value(nullValue()))
                .andExpect(jsonPath("$.cur_question_id").value(nullValue()))
                .andExpect(jsonPath("$.cur_question").value(nullValue()))
                .andExpect(jsonPath("$.prev_questions_and_answers", empty()))
                .andExpect(jsonPath("$.cur_question_count").value(0))
                .andExpect(jsonPath("$.max_question_count").value(4))
                .andExpect(jsonPath("$.cur_answer_proceed_state").value("NONE"))
                .andDo(document("code-review-interview-find-writing",
                        requestHeaders(
                                headerWithName("Cookie").description("로그인 세션을 위한 JSESSIONID 쿠키")
                        ),
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID")
                        ),
                        interviewResponseFields()
                ))
                .andReturn();

        // then: 프론트가 null !== review로 리뷰 제출 여부를 본다. 키가 빠지면 리뷰 초안을 지운다.
        JsonNode body = readBody(result);
        assertAll(
                () -> assertThat(body.has("review")).isTrue(),
                () -> assertThat(body.has("cur_question_id")).isTrue(),
                () -> assertThat(body.has("cur_question")).isTrue(),
                () -> assertThat(body.get("problem").has("core_points")).isFalse(),
                () -> assertThat(body.get("problem").has("difficulty_comment")).isFalse()
        );
    }

    @Test
    void 평가_중인_리뷰의_면접을_조회한다() throws Exception {
        // given
        Member member = saveMember();
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markPending(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(INTERVIEW_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("REVIEW"))
                .andExpect(jsonPath("$.review.summary").value(CodeReviewInterviewTestSupport.REVIEW_SUMMARY))
                .andExpect(jsonPath("$.review.comments[*].comment_id", contains(2, 3, 4, 1, 5)))
                .andExpect(jsonPath("$.review.comments[*].start_line", contains(23, 28, 37, 41, 49)))
                .andExpect(jsonPath("$.review.comments[3].end_line").value(45))
                .andExpect(jsonPath("$.review.comments[3].body")
                        .value(CodeReviewInterviewTestSupport.REVIEW_COMMENTS.get(0).body()))
                .andExpect(jsonPath("$.review.comments[0].verdict").doesNotExist())
                .andExpect(jsonPath("$.cur_question_id").value(nullValue()))
                .andExpect(jsonPath("$.cur_question_count").value(1))
                .andExpect(jsonPath("$.cur_answer_proceed_state").value("LLM_PENDING"))
                .andDo(document("code-review-interview-find-review-pending",
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID")
                        ),
                        interviewResponseFields()
                ));
    }

    @Test
    void 꼬리질문_단계의_면접을_조회한다() throws Exception {
        // given
        Member member = saveMember();
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markFailed(interviewId, 2);
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(INTERVIEW_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("FOLLOW_UP"))
                .andExpect(jsonPath("$.review.comments", hasSize(5)))
                .andExpect(jsonPath("$.cur_question_id").value(2))
                .andExpect(jsonPath("$.cur_question").value(CodeReviewInterviewTestSupport.QUESTIONS.get(1)))
                .andExpect(jsonPath("$.prev_questions_and_answers", hasSize(1)))
                .andExpect(jsonPath("$.prev_questions_and_answers[0].question_id").value(1))
                .andExpect(jsonPath("$.prev_questions_and_answers[0].question")
                        .value(CodeReviewInterviewTestSupport.QUESTIONS.get(0)))
                .andExpect(jsonPath("$.prev_questions_and_answers[0].answer")
                        .value(CodeReviewInterviewTestSupport.ANSWERS.get(0)))
                .andExpect(jsonPath("$.cur_question_count").value(3))
                .andExpect(jsonPath("$.cur_answer_proceed_state").value("LLM_FAILED"))
                .andDo(document("code-review-interview-find-follow-up",
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID")
                        ),
                        interviewResponseFields()
                ));
    }

    @Test
    void 끝난_면접을_조회한다() throws Exception {
        // given
        Member member = saveMember();
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when
        MvcResult result = mockMvc.perform(get(INTERVIEW_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.interview_state").value("FINISHED"))
                .andExpect(jsonPath("$.stage").value("FOLLOW_UP"))
                .andExpect(jsonPath("$.cur_question_id").value(nullValue()))
                .andExpect(jsonPath("$.cur_question").value(nullValue()))
                .andExpect(jsonPath("$.prev_questions_and_answers[*].question_id", contains(1, 2, 3)))
                .andExpect(jsonPath("$.cur_question_count").value(4))
                .andExpect(jsonPath("$.cur_answer_proceed_state").doesNotExist())
                .andDo(document("code-review-interview-find-finished",
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID")
                        ),
                        interviewResponseFields()
                ))
                .andReturn();

        // then
        JsonNode body = readBody(result);
        assertAll(
                () -> assertThat(body.has("cur_question_id")).isTrue(),
                () -> assertThat(body.has("cur_answer_proceed_state")).isFalse()
        );
    }

    // 핵심 포인트와 난이도 코멘트는 리포트에서만 보인다. 코멘트별 판정도 면접이 끝나기 전에는 내려 주지 않는다.
    @Test
    void 면접_중_조회_응답에는_핵심_포인트와_난이도_코멘트와_판정이_없다() throws Exception {
        // given
        Member member = saveMember();
        List<Long> interviewIds = List.of(
                interviewTestSupport.saveInterview(member).getInterview().getId(),
                interviewTestSupport.saveSubmittedReview(member).getInterview().getId(),
                interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId());
        MockHttpSession session = loginSession(member);

        for (Long interviewId : interviewIds) {
            // when
            String body = mockMvc.perform(get(INTERVIEW_URL, interviewId)
                            .header("Cookie", "JSESSIONID=" + session.getId())
                            .session(session))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            // then
            assertThat(body).doesNotContain(CodeReviewSeedProblem.DIFFICULTY_COMMENT, "core_points", "verdict",
                    "matched_point_ids", "is_found", "reason",
                    CodeReviewInterviewTestSupport.REVIEW_FEEDBACK);
            CodeReviewSeedProblem.CORE_POINTS.forEach(point -> assertThat(body).doesNotContain(point.description()));
        }
    }

    @Test
    void 없는_면접이나_숫자가_아닌_id나_코드_리뷰가_아닌_면접은_404() throws Exception {
        // given
        Member member = saveMember();
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        Interview systemDesign = interviewRepository.save(
                InterviewFixtureBuilder.systemDesign().member(member).build());
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(INTERVIEW_URL, interviewId + 1000)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("면접을 찾을 수 없어요."))
                .andDo(document("code-review-interview-not-found",
                        responseFields(
                                fieldWithPath("message").description("없는 면접이거나 코드 리뷰가 아닌 면접일 때의 오류 문구")
                        )
                ));
        for (Object badId : List.of("abc", " ", "99999999999999999999", systemDesign.getId())) {
            mockMvc.perform(get(INTERVIEW_URL, badId)
                            .header("Cookie", "JSESSIONID=" + session.getId())
                            .session(session))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.message").value("면접을 찾을 수 없어요."));
        }
    }

    @Test
    void 다른_회원의_면접은_403() throws Exception {
        // given
        Long interviewId = interviewTestSupport.saveInterview(saveMember()).getInterview().getId();
        MockHttpSession session = loginSession(saveMember());

        // when & then
        mockMvc.perform(get(INTERVIEW_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("본인의 면접만 볼 수 있어요."))
                .andDo(document("code-review-interview-forbidden",
                        responseFields(
                                fieldWithPath("message").description("다른 회원의 면접일 때의 오류 문구")
                        )
                ));
    }

    private static ResponseFieldsSnippet interviewResponseFields() {
        List<FieldDescriptor> fields = new ArrayList<>(List.of(
                fieldWithPath("interview_id").description("코드 리뷰 면접 ID"),
                fieldWithPath("interview_type").description("면접 유형. 항상 CODE_REVIEW"),
                fieldWithPath("interview_state").description("면접 상태 (IN_PROGRESS, FINISHED)"),
                fieldWithPath("difficulty").description("문제 난이도. 지금은 BASIC뿐"),
                fieldWithPath("stage").description("진행 단계 (REVIEW: 리뷰를 쓰거나 리뷰 평가 중, FOLLOW_UP: 꼬리질문). "
                        + "면접이 끝난 뒤에도 FOLLOW_UP"),
                fieldWithPath("problem").description("문제(PR). 핵심 포인트와 난이도 코멘트는 리포트에서만 준다"),
                fieldWithPath("problem.title").description("PR 제목"),
                fieldWithPath("problem.description").description("PR 설명. 코드가 해야 하는 일과 요구사항"),
                fieldWithPath("problem.file_name").description("추가된 파일 이름"),
                fieldWithPath("problem.language")
                        .description("코드 언어 (JAVASCRIPT, TYPESCRIPT, PYTHON, JAVA, CPP)"),
                fieldWithPath("problem.code").description("추가된 파일 내용. 줄바꿈은 \\n이고 줄 번호는 split(\"\\n\")의 순서"),
                fieldWithPath("review").type(JsonFieldType.OBJECT).optional()
                        .description("낸 리뷰. 리뷰를 내기 전에는 null(키는 항상 있다). 평가 중이거나 평가에 실패한 리뷰도 준다"),
                fieldWithPath("review.comments").type(JsonFieldType.ARRAY).optional()
                        .description("코멘트. 시작 줄, 그다음 comment_id 순서"),
                fieldWithPath("review.comments[].comment_id").type(JsonFieldType.NUMBER).optional()
                        .description("면접 안에서 제출 순서대로 붙인 코멘트 번호(1부터). 다시 낸 리뷰는 새 제출 기준으로 다시 붙인다"),
                fieldWithPath("review.comments[].start_line").type(JsonFieldType.NUMBER).optional()
                        .description("코멘트의 시작 줄(1부터)"),
                fieldWithPath("review.comments[].end_line").type(JsonFieldType.NUMBER).optional()
                        .description("코멘트의 끝 줄(이 줄까지 포함)"),
                fieldWithPath("review.comments[].body").type(JsonFieldType.STRING).optional()
                        .description("코멘트 본문(마크다운, 받은 그대로)"),
                fieldWithPath("review.summary").type(JsonFieldType.STRING).optional()
                        .description("전체 총평. 코멘트만 냈으면 빈 문자열"),
                fieldWithPath("cur_question_id").type(JsonFieldType.NUMBER).optional()
                        .description("답이 아직 없는 현재 꼬리질문의 순번(1~3). 리뷰 단계와 면접이 끝난 뒤에는 null(키는 항상 있다)"),
                fieldWithPath("cur_question").type(JsonFieldType.STRING).optional()
                        .description("현재 꼬리질문 문장. cur_question_id가 null이면 null"),
                fieldWithPath("prev_questions_and_answers").description("답변 채점이 끝난 꼬리질문. 순번 순서"),
                fieldWithPath("prev_questions_and_answers[].question_id").type(JsonFieldType.NUMBER).optional()
                        .description("꼬리질문 순번(1~3)"),
                fieldWithPath("prev_questions_and_answers[].question").type(JsonFieldType.STRING).optional()
                        .description("꼬리질문 문장"),
                fieldWithPath("prev_questions_and_answers[].answer").type(JsonFieldType.STRING).optional()
                        .description("저장된 답변"),
                fieldWithPath("cur_question_count")
                        .description("낸 수. 리뷰를 냈으면 1(평가 중·실패 포함) + 채점이 끝난 답변 수 + 현재 질문에 낸 답변이 평가 중이거나 "
                                + "실패했으면 1"),
                fieldWithPath("max_question_count").description("리뷰 1번 + 꼬리질문 3개 (4)"),
                fieldWithPath("cur_answer_proceed_state").type(JsonFieldType.STRING).optional()
                        .description("리뷰 단계면 리뷰 평가 상태, 꼬리질문 단계면 현재 질문에 낸 답변의 평가 상태 (NONE: 내지 않음, "
                                + "LLM_PENDING: 평가 중, LLM_FAILED: 평가 실패라 다시 낼 수 있음). 면접이 끝난 뒤에는 키가 없다")
        ));
        return responseFields(fields);
    }

    private Member saveMember() {
        return memberRepository.save(MemberFixtureBuilder.builder().build());
    }

    private Member saveMemberWithTokens(int freeTokenCount) {
        Member member = saveMember();
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.FREE).tokenCount(freeTokenCount).build());
        tokenRepository.save(TokenFixtureBuilder.builder()
                .memberId(member.getId()).type(TokenType.PAID).tokenCount(0).build());
        return member;
    }

    private int readTokenCount(Member member) {
        return tokenRepository.findByMemberIdAndType(member.getId(), TokenType.FREE).orElseThrow().getTokenCount()
                + tokenRepository.findByMemberIdAndType(member.getId(), TokenType.PAID).orElseThrow().getTokenCount();
    }

    private MockHttpSession loginSession(Member member) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("MEMBER_ID", member.getId());
        return session;
    }

    private JsonNode readBody(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
