package com.samhap.kokomen.interview.service.core;

import com.samhap.kokomen.answer.domain.Answer;
import com.samhap.kokomen.answer.domain.AnswerMemo;
import com.samhap.kokomen.answer.domain.AnswerMemoState;
import com.samhap.kokomen.answer.domain.AnswerMemoVisibility;
import com.samhap.kokomen.answer.domain.AnswerRank;
import com.samhap.kokomen.answer.dto.AnswerMemos;
import com.samhap.kokomen.answer.repository.AnswerLikeRepository;
import com.samhap.kokomen.answer.repository.AnswerMemoRepository;
import com.samhap.kokomen.answer.repository.AnswerRepository;
import com.samhap.kokomen.global.dto.ClientIp;
import com.samhap.kokomen.global.dto.MemberAuth;
import com.samhap.kokomen.global.exception.BadRequestException;
import com.samhap.kokomen.global.exception.ForbiddenException;
import com.samhap.kokomen.global.exception.UnauthorizedException;
import com.samhap.kokomen.interview.domain.Interview;
import com.samhap.kokomen.interview.domain.InterviewMode;
import com.samhap.kokomen.interview.domain.InterviewState;
import com.samhap.kokomen.interview.domain.Question;
import com.samhap.kokomen.interview.tool.QuestionVoicePathResolver;
import com.samhap.kokomen.interview.external.dto.response.InterviewSummaryResponses;
import com.samhap.kokomen.interview.repository.InterviewLikeRepository;
import com.samhap.kokomen.interview.repository.InterviewRepository;
import com.samhap.kokomen.interview.repository.QuestionRepository;
import com.samhap.kokomen.interview.repository.codereview.CodeReviewInterviewRepository;
import com.samhap.kokomen.interview.repository.codereview.dto.CodeReviewInterviewListItem;
import com.samhap.kokomen.interview.repository.systemdesign.SystemDesignInterviewRepository;
import com.samhap.kokomen.interview.repository.systemdesign.dto.SystemDesignInterviewListItem;
import com.samhap.kokomen.interview.service.social.InterviewViewCountService;
import com.samhap.kokomen.interview.service.question.QuestionService;
import com.samhap.kokomen.interview.service.dto.FeedbackResponse;
import com.samhap.kokomen.interview.service.dto.InterviewResultResponse;
import com.samhap.kokomen.interview.service.dto.InterviewSummaryResponse;
import com.samhap.kokomen.interview.service.dto.RootQuestionReferenceAnswer;
import com.samhap.kokomen.interview.service.dto.check.InterviewCheckResponse;
import com.samhap.kokomen.interview.service.dto.check.InterviewCheckTextModeResponse;
import com.samhap.kokomen.interview.service.dto.check.InterviewCheckVoiceModeResponse;
import com.samhap.kokomen.member.domain.Member;
import com.samhap.kokomen.member.repository.MemberRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
public class InterviewService {

    private static final int MAX_REFERENCE_ANSWERS_COUNT = 3;

    private final QuestionVoicePathResolver questionVoicePathResolver;
    private final InterviewRepository interviewRepository;
    private final QuestionRepository questionRepository;
    private final AnswerRepository answerRepository;
    private final MemberRepository memberRepository;
    private final InterviewLikeRepository interviewLikeRepository;
    private final AnswerLikeRepository answerLikeRepository;
    private final AnswerMemoRepository answerMemoRepository;
    private final SystemDesignInterviewRepository systemDesignInterviewRepository;
    private final CodeReviewInterviewRepository codeReviewInterviewRepository;
    private final InterviewViewCountService interviewViewCountService;
    private final QuestionService questionService;

    @Transactional
    public Interview saveInterview(Interview interview) {
        return interviewRepository.save(interview);
    }

    @Transactional(readOnly = true)
    public InterviewCheckResponse checkInterview(Long interviewId, InterviewMode mode, MemberAuth memberAuth,
                                                 ClientIp clientIp) {
        Interview interview = readInterview(interviewId);
        validateInterviewMode(interviewId, mode);
        if (memberAuth.isAuthenticated()) {
            validateInterviewee(interviewId, memberAuth.memberId());
        } else {
            validateGuestInterviewee(interviewId, clientIp);
        }
        List<Question> questions = questionRepository.findByInterviewOrderById(interview);
        List<Answer> answers = answerRepository.findByQuestionInOrderById(questions);

        if (mode == InterviewMode.VOICE) {
            String questionVoiceUrl = resolveQuestionVoiceUrl(questions, interview);
            return InterviewCheckVoiceModeResponse.of(interview, questions, answers, questionVoiceUrl);
        }
        return InterviewCheckTextModeResponse.of(interview, questions, answers);
    }

    private String resolveQuestionVoiceUrl(List<Question> questions, Interview interview) {
        // TODO: 답변하고 LLM 응답이 오기 전에 나갔다가 바로 다시 들어오는 경우에는 questions.size()가 당장은 1일텐데 RootQuestion부터 다시 시작?
        if (questions.size() == 1) {
            if (interview.isResumeBased()) {
                Question firstQuestion = questions.get(0);
                return questionService.resolveQuestionVoiceUrl(firstQuestion);
            }
            return questionVoicePathResolver.resolveRootQuestionCdnPath(interview.getRootQuestion().getId());
        }

        Question curQuestion = questions.get(questions.size() - 1);
        return questionService.resolveQuestionVoiceUrl(curQuestion);
    }

    @Transactional(readOnly = true)
    public List<InterviewSummaryResponse> findMyInterviews(MemberAuth memberAuth, InterviewState state,
                                                           Pageable pageable) {
        Member member = readMember(memberAuth.memberId());
        List<Interview> interviews = findInterviews(member, state, pageable);
        List<Long> finishedInterviewIds = interviews.stream()
                .filter(interview -> !interview.isInProgress())
                .map(Interview::getId)
                .toList();
        Set<Long> likedInterviewIds = interviewLikeRepository.findLikedInterviewIds(member.getId(),
                finishedInterviewIds);
        Map<Long, SystemDesignInterviewListItem> systemDesignListItems = findSystemDesignListItems(interviews);
        Map<Long, CodeReviewInterviewListItem> codeReviewListItems = findCodeReviewListItems(interviews);

        return interviews.stream()
                .map(interview ->
                        InterviewSummaryResponse.createMine(interview,
                                resolveDisplayQuestion(interview, systemDesignListItems, codeReviewListItems),
                                countCurAnswers(interview, systemDesignListItems, codeReviewListItems),
                                findViewCount(interview), likedInterviewIds.contains(interview.getId()),
                                countSubmittedAnswerMemos(interview), hasTempAnswerMemo(interview)))
                .toList();
    }

    private int countCurAnswers(Interview interview,
                                Map<Long, SystemDesignInterviewListItem> systemDesignListItems,
                                Map<Long, CodeReviewInterviewListItem> codeReviewListItems) {
        if (interview.isCodeReview()) {
            CodeReviewInterviewListItem listItem = codeReviewListItems.get(interview.getId());
            if (listItem == null) {
                return 0;
            }
            return listItem.displayAnswerCount();
        }
        if (interview.isSystemDesign()) {
            SystemDesignInterviewListItem listItem = systemDesignListItems.get(interview.getId());
            if (listItem == null) {
                return 0;
            }
            return Math.toIntExact(listItem.answerCount());
        }
        // question 행을 쓰지 않는 타입은 아래 계산이 0이나 -1이 된다.
        if (!interview.getInterviewType().isTailQuestionFlow()) {
            return 0;
        }
        int qurQuestionCount = questionRepository.countByInterview(interview);

        // TODO: 해당 로직 적절한 도메인에 부여하기
        if (interview.isInProgress()) {
            return qurQuestionCount - 1;
        }
        return qurQuestionCount;
    }

    // Redis 조회수는 기존 다른 회원 결과 조회만 올리고, 그 조회(readInterview)는 꼬리 질문 흐름 타입만 받는다. 그래서 시스템 설계·코드 리뷰처럼
    // 꼬리 질문 흐름이 아닌 면접은 Redis 키가 생기지 않는다. Redis를 보지 않고 면접 행의 값을 쓴다. 시스템 설계 공개 리포트에 조회수를 더하면
    // 여기도 Redis 값을 보게 바꾼다(SystemDesignInterviewController#findPublicReport 주석).
    private Long findViewCount(Interview interview) {
        if (!interview.getInterviewType().isTailQuestionFlow()) {
            return interview.getViewCount();
        }
        return interviewViewCountService.findViewCount(interview);
    }

    // 답변 메모는 기존 면접의 answer 행에 붙는다. 꼬리 질문 흐름이 아닌 면접(시스템 설계, 코드 리뷰)에는 메모가 없어 메모 쿼리를 보내지 않는다.
    private int countSubmittedAnswerMemos(Interview interview) {
        if (!interview.getInterviewType().isTailQuestionFlow()) {
            return 0;
        }
        return Math.toIntExact(answerMemoRepository.countByAnswerQuestionInterviewAndAnswerMemoState(interview,
                AnswerMemoState.SUBMITTED));
    }

    private Boolean hasTempAnswerMemo(Interview interview) {
        if (!interview.getInterviewType().isTailQuestionFlow()) {
            return false;
        }
        return answerMemoRepository.existsByAnswerQuestionInterviewAndAnswerMemoState(interview, AnswerMemoState.TEMP);
    }

    @Transactional(readOnly = true)
    public InterviewSummaryResponses findOtherMemberInterviews(Long targetMemberId, MemberAuth memberAuth,
                                                               Pageable pageable) {
        Member interviewee = readMember(targetMemberId);
        long intervieweeRank = memberRepository.findRankByScore(interviewee.getScore());
        long totalMemberCount = memberRepository.count();
        long totalPageCount = calculateTotalPageCount(interviewee, pageable);

        List<Interview> finishedInterviews = findInterviews(interviewee, InterviewState.FINISHED, pageable);
        Map<Long, SystemDesignInterviewListItem> systemDesignListItems = findSystemDesignListItems(
                finishedInterviews);
        Map<Long, CodeReviewInterviewListItem> codeReviewListItems = findCodeReviewListItems(finishedInterviews);
        Map<Long, String> displayQuestions = finishedInterviews.stream()
                .collect(Collectors.toMap(Interview::getId,
                        interview -> resolveDisplayQuestion(interview, systemDesignListItems, codeReviewListItems)));
        Map<Long, Long> viewCounts = finishedInterviews.stream()
                .collect(Collectors.toMap(Interview::getId, this::findViewCount));
        Map<Long, Integer> submittedAnswerMemoCounts = finishedInterviews.stream()
                .collect(Collectors.toMap(Interview::getId, this::countSubmittedAndPublicAnswerMemos));
        if (memberAuth.isAuthenticated()) {
            Member readerMember = readMember(memberAuth.memberId());
            List<Long> finishedInterviewIds = finishedInterviews.stream().map(Interview::getId).toList();
            Set<Long> likedInterviewIds = interviewLikeRepository.findLikedInterviewIds(readerMember.getId(),
                    finishedInterviewIds);

            return InterviewSummaryResponses.createOfOtherMemberForAuthorized(interviewee.getNickname(),
                    totalMemberCount, intervieweeRank, finishedInterviews, displayQuestions,
                    likedInterviewIds, viewCounts, submittedAnswerMemoCounts, totalPageCount);
        }
        return InterviewSummaryResponses.createOfOtherMemberForUnAuthorized(interviewee.getNickname(), totalMemberCount,
                intervieweeRank, finishedInterviews, displayQuestions,
                viewCounts, submittedAnswerMemoCounts, totalPageCount);
    }

    private Long calculateTotalPageCount(Member member, Pageable pageable) {
        int pageSize = pageable.getPageSize();
        long interviewCount = interviewRepository.countByMemberAndInterviewState(member, InterviewState.FINISHED);

        if (interviewCount % pageSize == 0) {
            return interviewCount / pageSize;
        }

        return interviewCount / pageSize + 1;
    }

    // TODO: 동적 쿼리 개선하기
    private List<Interview> findInterviews(Member member, InterviewState state, Pageable pageable) {
        if (state == null) {
            return interviewRepository.findByMember(member, pageable);
        }
        return interviewRepository.findByMemberAndInterviewState(member, state, pageable);
    }

    // 페이지의 시스템 설계 행 제목·답변 수를 한 번에 읽는다. 시스템 설계 행이 없는 페이지는 조회하지 않는다.
    private Map<Long, SystemDesignInterviewListItem> findSystemDesignListItems(List<Interview> interviews) {
        List<Long> systemDesignInterviewIds = interviews.stream()
                .filter(Interview::isSystemDesign)
                .map(Interview::getId)
                .toList();
        if (systemDesignInterviewIds.isEmpty()) {
            return Map.of();
        }
        return systemDesignInterviewRepository.findListItemsByInterviewIdIn(systemDesignInterviewIds).stream()
                .collect(Collectors.toMap(SystemDesignInterviewListItem::interviewId, Function.identity()));
    }

    // 페이지의 코드 리뷰 행 제목·단계·답변 수를 한 번에 읽는다. 코드 리뷰 행이 없는 페이지는 조회하지 않는다.
    private Map<Long, CodeReviewInterviewListItem> findCodeReviewListItems(List<Interview> interviews) {
        List<Long> codeReviewInterviewIds = interviews.stream()
                .filter(Interview::isCodeReview)
                .map(Interview::getId)
                .toList();
        if (codeReviewInterviewIds.isEmpty()) {
            return Map.of();
        }
        return codeReviewInterviewRepository.findListItemsByInterviewIdIn(codeReviewInterviewIds).stream()
                .collect(Collectors.toMap(CodeReviewInterviewListItem::interviewId, Function.identity()));
    }

    // system_design_interview·code_review_interview 행이 없는 면접은 맵에 없어 기본 문구를 쓴다.
    private String resolveDisplayQuestion(Interview interview,
                                          Map<Long, SystemDesignInterviewListItem> systemDesignListItems,
                                          Map<Long, CodeReviewInterviewListItem> codeReviewListItems) {
        SystemDesignInterviewListItem systemDesignListItem = systemDesignListItems.get(interview.getId());
        if (systemDesignListItem != null) {
            return systemDesignListItem.problemTitle();
        }
        CodeReviewInterviewListItem codeReviewListItem = codeReviewListItems.get(interview.getId());
        if (codeReviewListItem != null) {
            return codeReviewListItem.problemTitle();
        }
        return interview.getDisplayQuestion();
    }

    private int countSubmittedAndPublicAnswerMemos(Interview interview) {
        if (!interview.getInterviewType().isTailQuestionFlow()) {
            return 0;
        }
        return Math.toIntExact(
                answerMemoRepository.countByAnswerQuestionInterviewAndAnswerMemoStateAndAnswerMemoVisibility(
                        interview, AnswerMemoState.SUBMITTED, AnswerMemoVisibility.PUBLIC));
    }

    // TODO: 인터뷰 안 끝나면 예외 던지기
    @Transactional(readOnly = true)
    public InterviewResultResponse findMyInterviewResult(Long interviewId, MemberAuth memberAuth, ClientIp clientIp) {
        if (!memberAuth.isAuthenticated()) {
            return findGuestInterviewResult(interviewId, clientIp);
        }
        validateInterviewee(interviewId, memberAuth.memberId());
        Member member = readMember(memberAuth.memberId());
        Interview interview = readInterview(interviewId);
        validateInterviewFinished(interview);
        List<Answer> answers = answerRepository.findByQuestionIn(questionRepository.findByInterview(interview));
        List<FeedbackResponse> feedbackResponses = FeedbackResponse.createMine(answers, findAnswerMemos(answers));

        List<RootQuestionReferenceAnswer> referenceAnswers = getReferenceAnswers(interview);

        return InterviewResultResponse.createMine(feedbackResponses, interview, member, referenceAnswers);
    }

    private InterviewResultResponse findGuestInterviewResult(Long interviewId, ClientIp clientIp) {
        validateGuestInterviewee(interviewId, clientIp);
        Interview interview = readInterview(interviewId);
        validateInterviewFinished(interview);
        List<Answer> answers = answerRepository.findByQuestionIn(questionRepository.findByInterview(interview));
        List<FeedbackResponse> feedbackResponses = FeedbackResponse.createMine(answers, findAnswerMemos(answers));
        List<RootQuestionReferenceAnswer> referenceAnswers = getReferenceAnswers(interview);
        return InterviewResultResponse.createMineForGuest(feedbackResponses, interview, referenceAnswers);
    }

    private List<RootQuestionReferenceAnswer> getReferenceAnswers(Interview interview) {
        if (interview.isResumeBased() || interview.isLiveCoding()) {
            return List.of();
        }
        return findRootQuestionReferenceAnswers(interview.getRootQuestion().getId(), interview.getId());
    }

    private List<RootQuestionReferenceAnswer> findRootQuestionReferenceAnswers(Long rootQuestionId,
                                                                               Long excludeInterviewId) {

        List<Answer> rankAAnswers = answerRepository.findTopAnswersByRootQuestionAndRank(
                rootQuestionId, AnswerRank.A, excludeInterviewId, MAX_REFERENCE_ANSWERS_COUNT);
        List<Answer> referenceAnswers = new ArrayList<>(rankAAnswers);

        int remainingCount = MAX_REFERENCE_ANSWERS_COUNT - referenceAnswers.size();
        if (remainingCount > 0) {
            List<Answer> rankBAnswers = answerRepository.findTopAnswersByRootQuestionAndRank(
                    rootQuestionId, AnswerRank.B, excludeInterviewId, remainingCount);
            referenceAnswers.addAll(rankBAnswers);
        }

        return referenceAnswers.stream()
                .map(answer -> new RootQuestionReferenceAnswer(
                        answer.getQuestion().getInterview().getMember().getNickname(),
                        answer.getQuestion().getInterview().getId(),
                        answer.getContent(),
                        answer.getAnswerRank()
                ))
                .toList();
    }

    @Transactional(readOnly = true)
    public void validateInterviewMode(Long interviewId, InterviewMode interviewMode) {
        Interview interview = readInterview(interviewId);
        if (interview.getInterviewMode() != interviewMode) {
            throw new BadRequestException(
                    "인터뷰 모드가 일치하지 않습니다. 현재 인터뷰 모드: " + interview.getInterviewMode() + ", 요청한 인터뷰 모드: " + interviewMode);
        }
    }

    /**
     * 현재 질문에 답한 뒤 다음 질문이 이어지는지 판단한다. 락 안에서 실제 진행 여부를 정하는
     * QuestionAndAnswers.isProceedRequest()와 같은 기준(출제된 질문 수 < 최대 질문 수)이어야 한다.
     */
    @Transactional(readOnly = true)
    public boolean hasNextQuestion(Long interviewId) {
        Interview interview = readInterview(interviewId);
        return questionRepository.countByInterview(interview) < interview.getMaxQuestionCount();
    }

    @Transactional(readOnly = true)
    public void validateInterviewee(Long interviewId, Long memberId) {
        Interview interview = readInterview(interviewId);
        if (!interview.isInterviewee(memberId)) {
            throw new ForbiddenException("해당 인터뷰를 생성한 회원이 아닙니다.");
        }
    }

    @Transactional(readOnly = true)
    public void validateGuestInterviewee(Long interviewId, ClientIp clientIp) {
        Interview interview = readInterview(interviewId);
        if (!interview.isSameGuestIp(clientIp)) {
            throw new ForbiddenException("해당 비회원 인터뷰에 접근할 수 없습니다.");
        }
    }

    private Map<Long, AnswerMemos> findAnswerMemos(List<Answer> answers) {
        return answers.stream()
                .collect(Collectors.toMap(
                        Answer::getId,
                        answer -> AnswerMemos.createMine(findAnswerMemo(answer, AnswerMemoState.SUBMITTED),
                                findAnswerMemo(answer, AnswerMemoState.TEMP))));
    }

    private AnswerMemo findAnswerMemo(Answer answer, AnswerMemoState state) {
        return answerMemoRepository.findByAnswerAndAnswerMemoState(answer, state)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public InterviewResultResponse findOtherMemberInterviewResult(Long interviewId, MemberAuth memberAuth,
                                                                  ClientIp clientIp) {
        Interview interview = readInterview(interviewId);
        if (interview.isGuestInterview()) {
            throw new BadRequestException("비회원이 진행한 면접의 결과는 공개되지 않습니다.");
        }
        Member interviewee = interview.getMember();
        long totalMemberCount = memberRepository.count();
        long intervieweeRank = memberRepository.findRankByScore(interviewee.getScore());

        validateInterviewFinished(interview);
        long viewCount = increaseViewCountIfNotInterviewee(interview, memberAuth, clientIp);
        List<Answer> answers = answerRepository.findByQuestionIn(questionRepository.findByInterview(interview));
        Map<Long, AnswerMemos> answerMemos = findPublicSubmittedAnswerMemos(answers);
        if (memberAuth.isAuthenticated()) {
            Member readerMember = readMember(memberAuth.memberId());
            boolean interviewAlreadyLiked = interviewLikeRepository.existsByInterviewIdAndMemberId(interview.getId(),
                    readerMember.getId());
            List<Long> answerIds = answers.stream().map(Answer::getId).toList();
            Set<Long> likedAnswerIds = answerLikeRepository.findLikedAnswerIds(readerMember.getId(), answerIds);

            return InterviewResultResponse.createOfOtherMemberForAuthorized(answers, likedAnswerIds, interview,
                    viewCount, interviewAlreadyLiked,
                    interview.getMember().getNickname(), totalMemberCount, intervieweeRank, answerMemos);
        }

        return InterviewResultResponse.createOfOtherMemberForUnauthorized(answers, interview, viewCount,
                interviewee.getNickname(), totalMemberCount,
                intervieweeRank, answerMemos);
    }

    private Map<Long, AnswerMemos> findPublicSubmittedAnswerMemos(List<Answer> answers) {
        return answers.stream()
                .collect(Collectors.toMap(
                        Answer::getId,
                        answer -> AnswerMemos.createOfOtherMember(
                                findAnswerMemo(answer, AnswerMemoState.SUBMITTED, AnswerMemoVisibility.PUBLIC))));
    }

    private AnswerMemo findAnswerMemo(Answer answer, AnswerMemoState answerMemoState,
                                      AnswerMemoVisibility answerMemoVisibility) {
        return answerMemoRepository.findByAnswerAndAnswerMemoStateAndAnswerMemoVisibility(
                        answer, answerMemoState, answerMemoVisibility)
                .orElse(null);
    }

    private void validateInterviewFinished(Interview interview) {
        if (interview.isInProgress()) {
            throw new BadRequestException("해당 인터뷰는 아직 진행 중입니다. 인터뷰가 종료된 후 결과를 조회할 수 있습니다.");
        }
    }

    private Long increaseViewCountIfNotInterviewee(Interview interview, MemberAuth memberAuth, ClientIp clientIp) {
        return interviewViewCountService.incrementViewCount(interview, memberAuth, clientIp);
    }

    @Transactional
    public void unlikeInterview(Long interviewId, MemberAuth memberAuth) {
        Member member = readMember(memberAuth.memberId());
        Interview interview = readInterview(interviewId);
        int affectedRows = interviewLikeRepository.deleteByMemberAndInterview(member, interview);
        if (affectedRows == 0) {
            throw new BadRequestException("좋아요를 누르지 않은 인터뷰입니다.");
        }
        interviewRepository.decreaseLikeCountModifying(interviewId);
    }

    private Member readMember(Long memberId) {
        return memberRepository.findById(memberId)
                .orElseThrow(() -> new UnauthorizedException("존재하지 않는 회원입니다."));
    }

    // 시스템 설계처럼 꼬리 질문 흐름이 아닌 면접은 기존 API에서 없는 면접으로 다룬다.
    public Interview readInterview(Long interviewId) {
        return interviewRepository.findById(interviewId)
                .filter(interview -> interview.getInterviewType().isTailQuestionFlow())
                .orElseThrow(() -> new BadRequestException("존재하지 않는 인터뷰입니다."));
    }

    public void increaseLikeCountModifying(Long interviewId) {
        interviewRepository.increaseLikeCountModifying(interviewId);
    }
}
