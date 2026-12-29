package com.samhap.kokomen.interview.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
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

import com.samhap.kokomen.global.BaseControllerTest;
import com.samhap.kokomen.global.exception.ExternalApiException;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewEvaluationFixture;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewProceedStateTestSupport;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.global.fixture.token.TokenFixtureBuilder;
import com.samhap.kokomen.global.service.RedisService;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewComment;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewStage;
import com.samhap.kokomen.interview.domain.codereview.CodeReviewSubmission.Comment;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewCommentRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.service.InterviewProceedFacadeService;
import com.samhap.kokomen.interview.service.codereview.CodeReviewProceedStateStore;
import com.samhap.kokomen.interview.service.systemdesign.SystemDesignProceedLock;
import com.samhap.kokomen.interview.tool.CodeReviewReviewCommand;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import com.samhap.kokomen.token.domain.TokenType;
import com.samhap.kokomen.token.repository.TokenRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.restdocs.payload.JsonFieldType;
import org.springframework.restdocs.payload.ResponseFieldsSnippet;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

class CodeReviewReviewControllerTest extends BaseControllerTest {

    private static final String REVIEW_URL = "/api/v1/interviews/code-review/{interviewId}/review";

    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private CodeReviewProceedStateTestSupport stateTestSupport;
    @Autowired
    private SystemDesignProceedLock proceedLock;
    @Autowired
    private CodeReviewInterviewRepository codeReviewInterviewRepository;
    @Autowired
    private CodeReviewCommentRepository commentRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private TokenRepository tokenRepository;
    @Autowired
    private RedisService redisService;
    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    @Test
    void 리뷰를_내면_202이고_평가가_끝나면_결과_폴링이_리뷰_등급과_첫_꼬리질문을_준다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        given(codeReviewBedrockClient.evaluateReview(any())).willReturn(CodeReviewEvaluationFixture.review());
        MockHttpSession session = loginSession(member);

        // when
        mockMvc.perform(post(REVIEW_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewJson(CodeReviewInterviewTestSupport.REVIEW_COMMENTS,
                                CodeReviewInterviewTestSupport.REVIEW_SUMMARY)))
                .andExpect(status().isAccepted())
                .andDo(document("code-review-review-submit",
                        requestHeaders(
                                headerWithName("Cookie").description("로그인 세션을 위한 JSESSIONID 쿠키")
                        ),
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID")
                        ),
                        requestFields(
                                fieldWithPath("comments").description("코멘트. 0~30개"),
                                fieldWithPath("comments[].start_line")
                                        .description("시작 줄. 1 ≤ start_line ≤ end_line ≤ 코드 줄 수"
                                                + "(split(\"\\n\")의 길이)인 정수"),
                                fieldWithPath("comments[].end_line").description("끝 줄(이 줄까지 포함). 한 줄이면 start_line과 같다"),
                                fieldWithPath("comments[].body")
                                        .description("본문(마크다운). 1~1000자이고 공백만이면 안 된다. 받은 그대로 저장한다"),
                                fieldWithPath("summary").description("전체 총평. 0~2000자. 코멘트가 0개면 공백만이면 안 된다")
                        )
                ));
        awaitLockReleased(member);

        // then
        mockMvc.perform(get(REVIEW_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("COMPLETED"))
                .andExpect(jsonPath("$.interview_state").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.stage").value("FOLLOW_UP"))
                .andExpect(jsonPath("$.cur_answer_rank").value("B"))
                .andExpect(jsonPath("$.next_question_id").value(1))
                .andExpect(jsonPath("$.next_question").value(CodeReviewInterviewTestSupport.QUESTIONS.get(0)))
                .andDo(document("code-review-review-result-completed",
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID")
                        ),
                        completedResultFields("리뷰 등급(A~F). 서버가 핵심 포인트 발견 수와 유효한 추가 지적 수로 계산한다",
                                "첫 꼬리질문의 순번(1)", "첫 꼬리질문")
                ));
        assertAll(
                () -> assertThat(readTokenCount(member)).isZero(),
                () -> assertThat(codeReviewInterviewRepository.findByInterviewId(interviewId)).get()
                        .extracting(codeReviewInterview -> codeReviewInterview.getStage())
                        .isEqualTo(CodeReviewStage.FOLLOW_UP)
        );
    }

    @Test
    void 리뷰_결과_폴링은_평가_중이면_LLM_PENDING이다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markPending(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(REVIEW_URL, interviewId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("LLM_PENDING"))
                .andExpect(jsonPath("$.stage").doesNotExist())
                .andDo(document("code-review-review-result-pending",
                        responseFields(fieldWithPath("proceed_state").description("LLM_PENDING: 평가 중"))));
    }

    @Test
    void 리뷰_결과_폴링은_평가에_실패했거나_기록이_없으면_LLM_FAILED다() throws Exception {
        // given
        Member member = saveMember(1);
        Long failedId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(failedId, CodeReviewProceedStateStore.REVIEW_STEP);
        Long expiredId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(REVIEW_URL, failedId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("LLM_FAILED"))
                .andDo(document("code-review-review-result-failed",
                        responseFields(fieldWithPath("proceed_state")
                                .description("LLM_FAILED: 평가 실패. 리뷰도 토큰도 그대로라 같은 리뷰를 다시 낼 수 있다"))));
        mockMvc.perform(get(REVIEW_URL, expiredId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proceed_state").value("LLM_FAILED"));
    }

    @Test
    void 리뷰를_내지_않고_결과를_폴링하면_409() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();

        // when & then
        mockMvc.perform(get(REVIEW_URL, interviewId).session(loginSession(member)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("아직 리뷰를 제출하지 않았어요."))
                .andDo(document("code-review-review-result-not-submitted",
                        responseFields(fieldWithPath("message").description("리뷰를 아직 내지 않았을 때의 오류 문구"))));
    }

    // 목과 같이 상태를 입력보다 먼저 본다. 평가 중에 다시 내면 본문이 틀렸어도 400이 아니라 409다.
    @Test
    void 평가_중인_리뷰를_다시_내면_입력_검증보다_먼저_409다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markPending(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(post(REVIEW_URL, interviewId)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comments\": \"잘못된 형식\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이미 리뷰를 제출했어요."))
                .andDo(document("code-review-review-submit-already-submitted",
                        responseFields(fieldWithPath("message")
                                .description("리뷰가 평가 중이거나 평가가 끝났거나 면접이 끝났을 때의 오류 문구"))));
        verify(codeReviewBedrockClient, never()).evaluateReview(any());
    }

    @Test
    void 평가가_끝난_리뷰나_끝난_면접에는_리뷰를_다시_내지_못한다() throws Exception {
        // given
        Member member = saveMember(1);
        Long evaluatedId = interviewTestSupport.saveEvaluatedReview(member, 0).getInterview().getId();
        Long finishedId = interviewTestSupport.saveFinished(member).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when & then
        for (Long interviewId : List.of(evaluatedId, finishedId)) {
            mockMvc.perform(post(REVIEW_URL, interviewId)
                            .session(session)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(reviewJson(CodeReviewInterviewTestSupport.REVIEW_COMMENTS, "")))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("이미 리뷰를 제출했어요."));
        }
    }

    // 평가에 실패한 리뷰는 같은 리뷰를(또는 고쳐서) 다시 낸다. comment_id는 새 제출 기준으로 1부터 다시 붙인다.
    @Test
    void 평가에_실패한_리뷰는_다시_낼_수_있고_코멘트_번호를_다시_붙인다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveSubmittedReview(member).getInterview().getId();
        stateTestSupport.markFailed(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);
        given(codeReviewBedrockClient.evaluateReview(any()))
                .willThrow(new ExternalApiException("코드 리뷰 평가 호출에 실패했습니다."));
        List<Comment> resubmitted = List.of(new Comment(1, 30, 34, "두 요청이 동시에 재고 검사를 통과하면 초과 판매돼요."),
                new Comment(2, 23, 23, "트랜잭션이 없어요."));

        // when
        mockMvc.perform(post(REVIEW_URL, interviewId)
                        .session(loginSession(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewJson(resubmitted, "")))
                .andExpect(status().isAccepted());
        awaitLockReleased(member);

        // then
        ArgumentCaptor<CodeReviewReviewCommand> captor = ArgumentCaptor.forClass(CodeReviewReviewCommand.class);
        verify(codeReviewBedrockClient).evaluateReview(captor.capture());
        assertAll(
                () -> assertThat(captor.getValue().comments()).isEqualTo(resubmitted),
                () -> assertThat(commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(
                        codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow()))
                        .extracting(CodeReviewComment::getCommentNo).containsExactly(2, 1),
                () -> assertThat(readTokenCount(member)).isEqualTo(1)
        );
    }

    @Test
    void 리뷰_입력이_틀리면_목과_같은_문구의_400이다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(post(REVIEW_URL, interviewId)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewJson(List.of(new Comment(1, 60, 64, "범위 밖")), "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("코멘트 위치는 1~63줄 안에서 시작 줄부터 끝 줄 순서로 정해 주세요."))
                .andDo(document("code-review-review-submit-invalid",
                        responseFields(fieldWithPath("message").description("리뷰 입력 검증 오류 문구"))));
        Map<String, String> invalidBodies = new LinkedHashMap<>();
        invalidBodies.put("{\"comments\": [], \"summary\": \" \"}", "코멘트나 총평 중 하나는 적어 주세요.");
        invalidBodies.put("{\"comments\": [{\"start_line\": 1, \"end_line\": 1, \"body\": \"\"}], \"summary\": \"\"}",
                "코멘트 본문은 1~1000자로 적어 주세요.");
        invalidBodies.put("{\"comments\": {}, \"summary\": \"\"}", "리뷰 형식이 맞지 않아요.");
        invalidBodies.put("{\"comments\": [], \"summary\": \"" + "가".repeat(2001) + "\"}", "총평은 2000자까지 적을 수 있어요.");
        for (Map.Entry<String, String> invalid : invalidBodies.entrySet()) {
            mockMvc.perform(post(REVIEW_URL, interviewId)
                            .session(session)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(invalid.getKey()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(invalid.getValue()));
        }
        // 본문 없이 보내도 상태 검사 뒤 형식 오류다(목과 같다).
        mockMvc.perform(post(REVIEW_URL, interviewId).session(session).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("리뷰 형식이 맞지 않아요."));
        assertAll(
                () -> verify(codeReviewBedrockClient, never()).evaluateReview(any()),
                () -> assertThat(codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow()
                        .isReviewSubmitted()).isFalse()
        );
    }

    @Test
    void 토큰이_없으면_리뷰를_낼_수_없다() throws Exception {
        // given
        Member member = saveMember(0);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();

        // when & then
        mockMvc.perform(post(REVIEW_URL, interviewId)
                        .session(loginSession(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewJson(CodeReviewInterviewTestSupport.REVIEW_COMMENTS, "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("토큰 갯수가 부족합니다."))
                .andDo(document("code-review-review-submit-not-enough-tokens",
                        responseFields(fieldWithPath("message").description("토큰이 1개보다 적을 때의 오류 문구"))));
        assertThat(codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow().isReviewSubmitted())
                .isFalse();
    }

    // 진행 락은 회원 단위라 다른 면접(기존 면접·시스템 설계 포함)의 진행 요청이 처리 중이어도 409다.
    @Test
    void 같은_회원의_다른_진행_요청이_락을_쥐고_있으면_409다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        String otherLock = proceedLock.acquire(member.getId());

        // when & then
        mockMvc.perform(post(REVIEW_URL, interviewId)
                        .session(loginSession(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewJson(CodeReviewInterviewTestSupport.REVIEW_COMMENTS, "")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("이전 요청을 처리하고 있어요. 잠시 후 다시 시도해 주세요."))
                .andDo(document("code-review-review-submit-in-progress",
                        responseFields(fieldWithPath("message").description("같은 회원의 다른 진행 요청을 처리 중일 때의 문구"))));
        assertAll(
                () -> assertThat(redisService.get(lockKey(member), String.class)).contains(otherLock),
                () -> assertThat(codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow()
                        .isReviewSubmitted()).isFalse()
        );
    }

    // 탭 두 개에서 동시에 내면 하나만 받는다. 나머지는 락(409 이전 요청 처리 중)이나 평가 중(409 이미 리뷰를 제출했어요)에 걸린다.
    @Test
    void 같은_리뷰를_동시에_두_번_내면_하나만_받는다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        CountDownLatch evaluationStarted = new CountDownLatch(1);
        CountDownLatch releaseEvaluation = new CountDownLatch(1);
        given(codeReviewBedrockClient.evaluateReview(any())).willAnswer(invocation -> {
            evaluationStarted.countDown();
            releaseEvaluation.await(10, TimeUnit.SECONDS);
            return CodeReviewEvaluationFixture.review();
        });
        MockHttpSession session = loginSession(member);
        String body = reviewJson(CodeReviewInterviewTestSupport.REVIEW_COMMENTS, "");
        ExecutorService requests = Executors.newFixedThreadPool(2);

        // when
        List<Future<MvcResult>> results = new ArrayList<>();
        try {
            for (int count = 0; count < 2; count++) {
                results.add(requests.submit(() -> mockMvc.perform(post(REVIEW_URL, interviewId)
                                .session(session)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                        .andReturn()));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<MvcResult> result : results) {
                statuses.add(result.get(10, TimeUnit.SECONDS).getResponse().getStatus());
            }
            assertThat(evaluationStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // then
            assertThat(statuses).containsExactlyInAnyOrder(202, 409);
            for (Future<MvcResult> result : results) {
                MvcResult mvcResult = result.get();
                if (mvcResult.getResponse().getStatus() == 409) {
                    assertThat(objectMapper.readTree(mvcResult.getResponse().getContentAsString())
                            .get("message").asString())
                            .isIn("이미 리뷰를 제출했어요.", "이전 요청을 처리하고 있어요. 잠시 후 다시 시도해 주세요.");
                }
            }
        } finally {
            releaseEvaluation.countDown();
            requests.shutdown();
        }
        awaitLockReleased(member);
        verify(codeReviewBedrockClient, timeout(1000).times(1)).evaluateReview(any());
        assertThat(readTokenCount(member)).isZero();
    }

    // 새 시도의 LLM_PENDING을 쓰다 Redis 응답을 잃으면(값은 들어갔다) 제출은 503이고 아무것도 남기지 않는다. 준비 트랜잭션이 롤백되면서
    // 들어간 그 시도의 값을 지우고, 진행 락도 푼다. 그래서 다시 내면 처음부터 받는다(문서의 "Redis 장애 때 503, 아무것도 저장하지 않는다").
    @Test
    void 새_시도의_LLM_PENDING을_쓰다_Redis_응답을_잃으면_503이고_제출본과_평가_상태를_남기지_않는다() throws Exception {
        // given
        Member member = saveMember(1);
        Long interviewId = interviewTestSupport.saveInterview(member).getInterview().getId();
        stateTestSupport.loseResponseOnWrite(interviewId, CodeReviewProceedStateStore.REVIEW_STEP);

        // when & then
        mockMvc.perform(post(REVIEW_URL, interviewId)
                        .session(loginSession(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewJson(CodeReviewInterviewTestSupport.REVIEW_COMMENTS,
                                CodeReviewInterviewTestSupport.REVIEW_SUMMARY)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("일시적인 문제로 요청을 처리하지 못했어요. 잠시 후 다시 시도해 주세요."));
        assertAll(
                () -> assertThat(codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow()
                        .isReviewSubmitted()).isFalse(),
                () -> assertThat(commentRepository.findByCodeReviewInterviewOrderByStartLineAscCommentNoAsc(
                        codeReviewInterviewRepository.findByInterviewId(interviewId).orElseThrow())).isEmpty(),
                () -> assertThat(stateTestSupport.readRawValue(interviewId, CodeReviewProceedStateStore.REVIEW_STEP))
                        .isNull(),
                () -> assertThat(redisService.get(lockKey(member), String.class)).isEmpty(),
                () -> verify(codeReviewBedrockClient, never()).evaluateReview(any())
        );
    }

    @Test
    void 다른_회원의_면접에_리뷰를_내거나_폴링하면_403이고_없는_면접은_404다() throws Exception {
        // given
        Long interviewId = interviewTestSupport.saveInterview(saveMember(1)).getInterview().getId();
        MockHttpSession otherSession = loginSession(saveMember(1));

        // when & then
        mockMvc.perform(post(REVIEW_URL, interviewId)
                        .session(otherSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewJson(CodeReviewInterviewTestSupport.REVIEW_COMMENTS, "")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("본인의 면접만 볼 수 있어요."));
        mockMvc.perform(get(REVIEW_URL, interviewId).session(otherSession))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(REVIEW_URL, interviewId + 1000).session(otherSession))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("면접을 찾을 수 없어요."));
        mockMvc.perform(post(REVIEW_URL, "abc")
                        .session(otherSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound());
    }

    private static ResponseFieldsSnippet completedResultFields(String rankDescription, String nextIdDescription,
                                                               String nextQuestionDescription) {
        return responseFields(
                fieldWithPath("proceed_state").description("COMPLETED: 평가가 저장됐다"),
                fieldWithPath("interview_state").description("그 제출을 처리한 뒤의 면접 상태 (IN_PROGRESS, FINISHED)"),
                fieldWithPath("stage").description("FOLLOW_UP"),
                fieldWithPath("cur_answer_rank").description(rankDescription),
                fieldWithPath("next_question_id").type(JsonFieldType.NUMBER).optional()
                        .description(nextIdDescription + ". 면접이 끝났으면 null(키는 항상 있다)"),
                fieldWithPath("next_question").type(JsonFieldType.STRING).optional()
                        .description(nextQuestionDescription + ". 면접이 끝났으면 null(키는 항상 있다)")
        );
    }

    private String reviewJson(List<Comment> comments, String summary) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("comments", comments.stream()
                .map(comment -> {
                    Map<String, Object> value = new LinkedHashMap<>();
                    value.put("start_line", comment.startLine());
                    value.put("end_line", comment.endLine());
                    value.put("body", comment.body());
                    return value;
                })
                .toList());
        body.put("summary", summary);
        return objectMapper.writeValueAsString(body);
    }

    private void awaitLockReleased(Member member) {
        await().atMost(Duration.ofSeconds(5))
                .until(() -> redisService.get(lockKey(member), String.class).isEmpty());
    }

    private static String lockKey(Member member) {
        return InterviewProceedFacadeService.createInterviewProceedLockKey(member.getId());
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
