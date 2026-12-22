package com.samhap.kokomen.interview.controller;

import static org.springframework.restdocs.headers.HeaderDocumentation.headerWithName;
import static org.springframework.restdocs.headers.HeaderDocumentation.requestHeaders;
import static org.springframework.restdocs.mockmvc.MockMvcRestDocumentation.document;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.get;
import static org.springframework.restdocs.payload.PayloadDocumentation.fieldWithPath;
import static org.springframework.restdocs.payload.PayloadDocumentation.responseFields;
import static org.springframework.restdocs.request.RequestDocumentation.parameterWithName;
import static org.springframework.restdocs.request.RequestDocumentation.pathParameters;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.samhap.kokomen.global.BaseControllerTest;
import com.samhap.kokomen.global.fixture.codereview.CodeReviewInterviewTestSupport;
import com.samhap.kokomen.global.fixture.member.MemberFixtureBuilder;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.restdocs.payload.JsonFieldType;

class CodeReviewReportControllerTest extends BaseControllerTest {

    private static final String REPORT_URL = "/api/v1/interviews/code-review/{interviewId}/report";

    @Autowired
    private CodeReviewInterviewTestSupport interviewTestSupport;
    @Autowired
    private MemberRepository memberRepository;

    @BeforeEach
    void setUp() {
        interviewTestSupport.saveOtherMemberRecords();
    }

    @Test
    void 끝난_면접의_리포트를_준다() throws Exception {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().score(100).build());
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(REPORT_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.interview_id").value(interviewId))
                .andExpect(jsonPath("$.total_score").value(61))
                .andExpect(jsonPath("$.review.comments[0].comment_id").value(2))
                .andExpect(jsonPath("$.review.answer_rank").value("B"))
                .andExpect(jsonPath("$.core_points[1].is_found").value(false))
                .andExpect(jsonPath("$.core_points[1].line_range.start_line").value(30))
                .andExpect(jsonPath("$.core_points[2].matched_comment_ids[0]").value(1))
                .andExpect(jsonPath("$.comment_evaluations[0].comment_id").value(2))
                .andExpect(jsonPath("$.comment_evaluations[0].matched_point_ids[0]").value(1))
                .andExpect(jsonPath("$.core_found_count").value(2))
                .andExpect(jsonPath("$.core_total_count").value(3))
                .andExpect(jsonPath("$.extra_valid_count").value(1))
                .andExpect(jsonPath("$.feedbacks.length()").value(3))
                .andExpect(jsonPath("$.user_cur_score").value(110))
                .andExpect(jsonPath("$.user_prev_score").value(100))
                .andExpect(jsonPath("$.user_cur_rank").doesNotExist())
                .andDo(document("code-review-report",
                        requestHeaders(
                                headerWithName("Cookie").description("로그인 세션을 위한 JSESSIONID 쿠키")
                        ),
                        pathParameters(
                                parameterWithName("interviewId").description("코드 리뷰 면접 ID")
                        ),
                        responseFields(
                                fieldWithPath("interview_id").description("코드 리뷰 면접 ID"),
                                fieldWithPath("difficulty").description("문제 난이도. 지금은 BASIC뿐"),
                                fieldWithPath("problem").description("문제(PR). 면접 조회의 problem과 같다"),
                                fieldWithPath("problem.title").description("PR 제목"),
                                fieldWithPath("problem.description").description("PR 설명. 코드가 해야 하는 일과 요구사항"),
                                fieldWithPath("problem.file_name").description("추가된 파일 이름"),
                                fieldWithPath("problem.language")
                                        .description("코드 언어 (JAVASCRIPT, TYPESCRIPT, PYTHON, JAVA, CPP)"),
                                fieldWithPath("problem.code").description("추가된 파일 내용. 줄바꿈은 \\n"),
                                fieldWithPath("total_score").description("리포트 점수(0~100). round(100 × (0.5 × 찾은 핵심 "
                                        + "포인트 수 / 핵심 포인트 수 + 0.5 × 등급 평균)). 등급은 리뷰 1개와 꼬리질문 답변 3개이고 "
                                        + "A 1.0, B 0.75, C 0.5, D 0.25, F 0으로 바꾼다"),
                                fieldWithPath("total_feedback").description("면접 전체의 종합 피드백"),
                                fieldWithPath("difficulty_comment").description("이 문제에서 면접관이 기대한 기준"),
                                fieldWithPath("review").description("낸 리뷰와 그 평가"),
                                fieldWithPath("review.comments").description("코멘트. 시작 줄, 그다음 comment_id 순서"),
                                fieldWithPath("review.comments[].comment_id").description("코멘트 번호(제출 순서, 1부터)"),
                                fieldWithPath("review.comments[].start_line").description("코멘트의 시작 줄(1부터)"),
                                fieldWithPath("review.comments[].end_line").description("코멘트의 끝 줄(이 줄까지 포함)"),
                                fieldWithPath("review.comments[].body").description("코멘트 본문(받은 그대로)"),
                                fieldWithPath("review.summary").description("전체 총평. 코멘트만 냈으면 빈 문자열"),
                                fieldWithPath("review.answer_rank").description("리뷰 등급(A~F). 서버가 판정으로 계산한다. "
                                        + "핵심 포인트를 모두 찾으면 A, 1개 놓치면 B, 2개 놓치면 C, 3개 이상 놓치면 D, 하나도 못 "
                                        + "찾으면 D(유효한 추가 지적이 없으면 F). 유효한 추가 지적이 2개 이상이면 한 단계 올린다"),
                                fieldWithPath("review.answer_feedback").description("리뷰 전체에 대한 피드백"),
                                fieldWithPath("core_points").description("면접관이 정해 둔 핵심 포인트. 번호 순서"),
                                fieldWithPath("core_points[].id").description("핵심 포인트 번호(1부터)"),
                                fieldWithPath("core_points[].kind").description("종류 (BUG: 버그, IMPROVEMENT: 개선점)"),
                                fieldWithPath("core_points[].line_range").type(JsonFieldType.OBJECT).optional()
                                        .description("그 문제가 드러나는 대표 줄 범위. 줄 범위가 없는 포인트는 키가 없다"),
                                fieldWithPath("core_points[].line_range.start_line").type(JsonFieldType.NUMBER).optional()
                                        .description("시작 줄"),
                                fieldWithPath("core_points[].line_range.end_line").type(JsonFieldType.NUMBER).optional()
                                        .description("끝 줄(포함)"),
                                fieldWithPath("core_points[].description").description("핵심 포인트 설명"),
                                fieldWithPath("core_points[].is_found").description("리뷰(코멘트나 총평)가 이 포인트를 짚었는지"),
                                fieldWithPath("core_points[].matched_comment_ids")
                                        .description("이 포인트를 짚은 코멘트 번호(오름차순). 총평에서만 짚었으면 빈 배열"),
                                fieldWithPath("comment_evaluations").description("코멘트별 판정. review.comments와 같은 순서"),
                                fieldWithPath("comment_evaluations[].comment_id").description("코멘트 번호"),
                                fieldWithPath("comment_evaluations[].verdict").description("판정 (MATCHED: 핵심 포인트를 "
                                        + "짚음, VALID_EXTRA: 유효한 추가 지적, MINOR: 사소한 지적, INVALID: 틀리거나 근거가 없는 "
                                        + "지적)"),
                                fieldWithPath("comment_evaluations[].matched_point_ids")
                                        .description("MATCHED이면 짚은 핵심 포인트 번호(오름차순), 아니면 빈 배열"),
                                fieldWithPath("comment_evaluations[].reason").description("판정 이유"),
                                fieldWithPath("core_found_count").description("찾은 핵심 포인트 수"),
                                fieldWithPath("core_total_count").description("핵심 포인트 수"),
                                fieldWithPath("extra_valid_count").description("유효한 추가 지적(VALID_EXTRA) 코멘트 수"),
                                fieldWithPath("feedbacks").description("꼬리질문 답변 피드백. 순번 순서"),
                                fieldWithPath("feedbacks[].question_id").description("꼬리질문 순번(1~3)"),
                                fieldWithPath("feedbacks[].question").description("꼬리질문 문장"),
                                fieldWithPath("feedbacks[].answer").description("답변"),
                                fieldWithPath("feedbacks[].answer_rank").description("답변 등급(A~F)"),
                                fieldWithPath("feedbacks[].answer_feedback").description("답변 피드백"),
                                fieldWithPath("user_cur_score").description("면접자의 지금 랭킹 점수"),
                                fieldWithPath("user_prev_score").description("이 면접 전의 랭킹 점수(지금 점수 − 이 면접의 등급 "
                                        + "점수 합)")
                        )
                ));
    }

    @Test
    void 끝나지_않은_면접의_리포트는_409다() throws Exception {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Long interviewId = interviewTestSupport.saveEvaluatedReview(member, 1).getInterview().getId();
        MockHttpSession session = loginSession(member);

        // when & then
        mockMvc.perform(get(REPORT_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + session.getId())
                        .session(session))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("면접이 끝나야 리포트를 볼 수 있어요."))
                .andDo(document("code-review-report-not-finished",
                        responseFields(fieldWithPath("message").description("오류 문구"))));
    }

    @Test
    void 다른_회원의_리포트는_403이고_숫자가_아닌_면접_ID는_404다() throws Exception {
        // given
        Member member = memberRepository.save(MemberFixtureBuilder.builder().build());
        Member other = memberRepository.save(MemberFixtureBuilder.builder().nickname("남").build());
        Long interviewId = interviewTestSupport.saveFinished(member).getInterview().getId();
        MockHttpSession otherSession = loginSession(other);

        // when & then
        mockMvc.perform(get(REPORT_URL, interviewId)
                        .header("Cookie", "JSESSIONID=" + otherSession.getId())
                        .session(otherSession))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(REPORT_URL, "abc")
                        .header("Cookie", "JSESSIONID=" + otherSession.getId())
                        .session(otherSession))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("면접을 찾을 수 없어요."));
    }

    private MockHttpSession loginSession(Member member) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("MEMBER_ID", member.getId());
        return session;
    }
}
