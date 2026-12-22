package com.samhap.kokomen.interview.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.restdocs.headers.HeaderDocumentation.headerWithName;
import static org.springframework.restdocs.headers.HeaderDocumentation.requestHeaders;
import static org.springframework.restdocs.mockmvc.MockMvcRestDocumentation.document;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.get;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.post;
import static org.springframework.restdocs.payload.PayloadDocumentation.fieldWithPath;
import static org.springframework.restdocs.payload.PayloadDocumentation.requestFields;
import static org.springframework.restdocs.payload.PayloadDocumentation.responseFields;
import static org.springframework.restdocs.request.RequestDocumentation.parameterWithName;
import static org.springframework.restdocs.request.RequestDocumentation.pathParameters;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.global.BaseControllerTest;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProceedStateTestSupport;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewAnswerEvaluation;
import com.samhap.kokomen.interview.external.dto.response.CodeReviewEndEvaluation;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.tool.CodeReviewAnswerCommand;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.restdocs.payload.JsonFieldType;

class CodeReviewAnswerControllerTest extends BaseControllerTest {

    private static final String SUBMIT_ANSWER_URL =
            "/api/v1/interviews/code-review/{interviewId}/questions/{questionId}/answers";
    private static final String ANSWER_RESULT_URL =
            "/api/v1/interviews/code-review/{interviewId}/questions/{questionId}";
    private static final String ANSWER = "두 요청이 동시에 30줄의 재고 검사를 통과하면 둘 다 재고를 줄여서 마지막 1개를 두 번 팔 수 있어요.";
    private static final String NEXT_QUESTION = "쿠폰을 적용하는 부분에서, 이 요청을 보낸 회원과 쿠폰의 관계는 어떻게 확인되나요?";

    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewProceedStateTestSupport stateTestSupport;
    @Autowired
    private InterviewRepository interviewRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private RedisService redisService;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    @Test
    void 꼬리질문에_답하면_202이고_채점이_끝나면_폴링이_등급과_다음_질문을_준다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        given(codeReviewBedrockClient.evaluateAnswer(any()))
                .willReturn(new CodeReviewAnswerEvaluation(AnswerRank.B, "피드백", NEXT_QUESTION));
        MockHttpSession session = loginSession(member);

        // when
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 1)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(answerJson(ANSWER)))
                .andExpect(status().isAccepted())
                .andDo(document("code-review-answer-submit",
                        requestHeaders(
                                headerWithName("Cookie").description("로그인 세션을 위한 JSESSIONID 쿠키")
                        ),
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID"),
                                parameterWithName("questionId").description("답하는 꼬리질문의 순번(1~3). 면접 조회의 cur_question_id")
                        ),
                        requestFields(
                                fieldWithPath("answer").description("답변. 1~3000자이고 공백만이면 안 된다. 받은 그대로 저장한다")
                        )
                ));
        awaitLockReleased(member);

        // then
        mockMvc.perform(get(ANSWER_RESULT_URL, interviewId, 1)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("COMPLETED"))
                .andExpect(jsonPath("$.interview_state").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.stage").value("FOLLOW_UP"))
                .andExpect(jsonPath("$.cur_answer_rank").value("B"))
                .andExpect(jsonPath("$.next_question_id").value(2))
                .andExpect(jsonPath("$.next_question").value(NEXT_QUESTION))
                .andDo(document("code-review-answer-result-completed",
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID"),
                                parameterWithName("questionId").description("꼬리질문 순번(1~3)")
                        ),
                        responseFields(
                                fieldWithPath("proceed_state").description("COMPLETED: 채점이 저장됐다"),
                                fieldWithPath("interview_state").description("그 답변을 처리한 뒤의 면접 상태. 3번째 답변이면 FINISHED"),
                                fieldWithPath("stage").description("FOLLOW_UP"),
                                fieldWithPath("cur_answer_rank").description("그 답변의 등급(A~F)"),
                                fieldWithPath("next_question_id").type(JsonFieldType.NUMBER).optional()
                                        .description("다음 꼬리질문 순번. 3번째 답변이면 null(키는 항상 있다)"),
                                fieldWithPath("next_question").type(JsonFieldType.STRING).optional()
                                        .description("다음 꼬리질문. 3번째 답변이면 null(키는 항상 있다)")
                        )
                ));
        assertThat(readTokenCount(member)).isZero();
    }

    // 마지막 답변의 폴링은 리포트까지 만든 뒤에 COMPLETED가 된다. 이때 바로 리포트를 볼 수 있다.
    @Test
    void 마지막_꼬리질문에_답하면_리포트까지_만들고_폴링이_면접_종료를_준다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 2).getInterview().getId();
        given(codeReviewBedrockClient.evaluateEnd(any()))
                .willReturn(new CodeReviewEndEvaluation(AnswerRank.A, "피드백", "종합 피드백이에요."));
        MockHttpSession session = loginSession(member);

        // when
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 3)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(answerJson("catch에서 예외를 삼키면 롤백되지 않아요.")))
                .andExpect(status().isAccepted());
        awaitLockReleased(member);

        // then
        mockMvc.perform(get(ANSWER_RESULT_URL, interviewId, 3).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("COMPLETED"))
                .andExpect(jsonPath("$.interview_state").value("FINISHED"))
                .andExpect(jsonPath("$.cur_answer_rank").value("A"))
                .andExpect(jsonPath("$.next_question_id").value(nullValue()))
                .andExpect(jsonPath("$.next_question").value(nullValue()))
                .andDo(document("code-review-answer-result-finished"));
        assertThat(interviewRepository.findById(interviewId).orElseThrow().isInProgress()).isFalse();
    }

    @Test
    void 답변_결과_폴링은_평가_중이면_LLM_PENDING이고_실패했거나_지금_질문에_기록이_없으면_LLM_FAILED다() throws Exception {
        // given
        Member member = saveMember(1);
        Long pendingId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        stateTestSupport.markPending(pendingId, 1);
        Long failedId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        stateTestSupport.markFailed(failedId, 1);
        Long noneId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(ANSWER_RESULT_URL, pendingId, 1).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("LLM_PENDING"))
                .andDo(document("code-review-answer-result-pending",
                        responseFields(fieldWithPath("proceed_state").description("LLM_PENDING: 채점 중"))));
        mockMvc.perform(get(ANSWER_RESULT_URL, failedId, 1).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("LLM_FAILED"))
                .andDo(document("code-review-answer-result-failed",
                        responseFields(fieldWithPath("proceed_state")
                                .description("LLM_FAILED: 채점 실패이거나 지금 질문에 낸 기록이 없음. 같은 질문에 다시 낼 수 있다"))));
        mockMvc.perform(get(ANSWER_RESULT_URL, noneId, 1).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("LLM_FAILED"));
    }

    @Test
    void 아직_없는_질문이나_숫자가_아닌_순번의_결과는_404다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(ANSWER_RESULT_URL, interviewId, 2).session(session))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("질문을 찾을 수 없어요."))
                .andDo(document("code-review-answer-result-not-found",
                        responseFields(fieldWithPath("message").description("아직 없는 질문일 때의 오류 문구"))));
        mockMvc.perform(get(ANSWER_RESULT_URL, interviewId, "abc").session(session))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("질문을 찾을 수 없어요."));
    }

    // 목과 같이 상태를 입력보다 먼저 본다: 끝난 면접 → 리뷰 평가 전 → 질문 순번 → 평가 중 → 답변 길이(400) 순서다.
    @Test
    void 답변_제출의_409는_끝난_면접_리뷰_단계_질문_순번_평가_중_순서이고_입력_검증보다_먼저다() throws Exception {
        // given
        Member member = saveMember(1);
        Long finishedId = interviewTestSupport.saveFinished(member).getInterview().getId();
        Long reviewingId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        Long followUpId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        Long pendingId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markPending(pendingId, 2);
        MockHttpSession session = loginSession(member);
        String blankAnswer = answerJson(" ");

        // when & then
        mockMvc.perform(post(SUBMIT_ANSWER_URL, finishedId, 3).session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(blankAnswer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이미 끝난 면접이에요."))
                .andDo(document("code-review-answer-submit-finished",
                        responseFields(fieldWithPath("message").description("면접이 끝났을 때의 오류 문구"))));
        mockMvc.perform(post(SUBMIT_ANSWER_URL, reviewingId, 1).session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(blankAnswer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("리뷰를 제출하고 평가가 끝난 뒤에 답할 수 있어요."))
                .andDo(document("code-review-answer-submit-review-not-evaluated",
                        responseFields(fieldWithPath("message").description("리뷰 평가가 끝나지 않았을 때의 오류 문구"))));
        mockMvc.perform(post(SUBMIT_ANSWER_URL, followUpId, 1).session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(blankAnswer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("지금 질문이 아니에요."))
                .andDo(document("code-review-answer-submit-not-current-question",
                        responseFields(fieldWithPath("message").description("지금 답할 질문이 아닐 때의 오류 문구"))));
        mockMvc.perform(post(SUBMIT_ANSWER_URL, followUpId, "abc").session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(blankAnswer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("지금 질문이 아니에요."));
        mockMvc.perform(post(SUBMIT_ANSWER_URL, pendingId, 2).session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(blankAnswer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이미 답변을 제출했어요."))
                .andDo(document("code-review-answer-submit-already-submitted",
                        responseFields(fieldWithPath("message").description("이 질문에 낸 답변을 채점 중일 때의 오류 문구"))));
        verify(codeReviewBedrockClient, never()).evaluateAnswer(any());
    }

    @Test
    void 답변이_비었거나_3000자를_넘으면_400이다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 1).session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(answerJson("가".repeat(3001))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("답변은 1~3000자로 적어 주세요."))
                .andDo(document("code-review-answer-submit-invalid",
                        responseFields(fieldWithPath("message").description("답변 길이 오류 문구"))));
        for (String body : List.of(answerJson(" \n"), "{}", "{\"answer\": 3}")) {
            mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 1).session(session)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("답변은 1~3000자로 적어 주세요."));
        }
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 1).session(session)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("답변은 1~3000자로 적어 주세요."));
        given(codeReviewBedrockClient.evaluateAnswer(any()))
                .willReturn(new CodeReviewAnswerEvaluation(AnswerRank.C, "피드백", NEXT_QUESTION));
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 1).session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(answerJson("가".repeat(3000))))
                .andExpect(status().isAccepted());
        awaitLockReleased(member);
    }

    @Test
    void 토큰이_없으면_답할_수_없다() throws Exception {
        // given
        Member member = saveMember(0);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();

        // when & then
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 1)
                        .session(loginSession(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(answerJson(ANSWER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("토큰 갯수가 부족합니다."))
                .andDo(document("code-review-answer-submit-not-enough-tokens",
                        responseFields(fieldWithPath("message").description("토큰이 1개보다 적을 때의 오류 문구"))));
    }

    @Test
    void 채점에_실패한_답변은_같은_질문에_다시_낼_수_있다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        stateTestSupport.markFailed(interviewId, 2);
        given(codeReviewBedrockClient.evaluateAnswer(any()))
                .willThrow(new ExternalApiException("코드 리뷰 답변 채점 호출에 실패했습니다."));
        MockHttpSession session = loginSession(member);

        // when
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 2).session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(answerJson("다시 낸 답변")))
                .andExpect(status().isAccepted());
        awaitLockReleased(member);

        // then
        ArgumentCaptor<CodeReviewAnswerCommand> captor = ArgumentCaptor.forClass(CodeReviewAnswerCommand.class);
        verify(codeReviewBedrockClient).evaluateAnswer(captor.capture());
        assertAll(
                () -> assertThat(captor.getValue().currentTurn().answer()).isEqualTo("다시 낸 답변"),
                () -> assertThat(captor.getValue().previousTurns()).hasSize(1),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
        mockMvc.perform(get(ANSWER_RESULT_URL, interviewId, 2).session(session))
                .andExpect(jsonPath("$.proceed_state").value("LLM_FAILED"));
    }

    @Test
    void 다른_회원의_면접에_답하거나_폴링하면_403이다() throws Exception {
        // given
        Long interviewId = interviewTestSupport.saveEvaluatedReview(saveMember(1), 0).getInterview().getId();
        MockHttpSession otherSession = loginSession(saveMember(1));

        // when & then
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 1).session(otherSession)
                        .contentType(MediaType.APPLICATION_JSON).content(answerJson(ANSWER)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(ANSWER_RESULT_URL, interviewId, 1).session(otherSession))
                .andExpect(status().isForbidden());
    }

    // 답변도 같다. 새 시도의 LLM_PENDING을 쓰다 Redis 응답을 잃으면 503이고, 준비가 롤백되면서 들어간 그 시도의 값을 지우고 진행 락을 푼다.
    // 지우지 않으면 5분 동안 그 질문에 다시 내지 못한다(409 이미 답변을 제출했어요).
    @Test
    void 새_시도의_LLM_PENDING을_쓰다_Redis_응답을_잃으면_503이고_채점_상태를_남기지_않는다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        stateTestSupport.loseResponseOnWrite(interviewId, 1);

        // when & then
        mockMvc.perform(post(SUBMIT_ANSWER_URL, interviewId, 1)
                        .session(loginSession(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(answerJson(ANSWER)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("일시적인 문제로 요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요."));
        assertAll(
                () -> assertThat(stateTestSupport.readRawValue(interviewId, 1)).isNull(),
                () -> assertThat(redisService.get(InterviewProceedFacadeService.createInterviewProceedLockKey(
                        member.getId()), String.class)).isEmpty(),
                () -> verify(codeReviewBedrockClient, never()).evaluateAnswer(any())
        );
    }

    private static String answerJson(String answer) {
        return "{\"answer\": \"" + answer.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"}";
    }

    private void awaitLockReleased(Member member) {
        await().atMost(Duration.ofSeconds(5)).until(() -> redisService.get(
                InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId()), String.class).isEmpty());
    }

    private Member saveMember(int freeTokenCount) {
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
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
}
