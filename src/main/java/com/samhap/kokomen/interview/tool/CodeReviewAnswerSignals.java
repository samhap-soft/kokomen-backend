package com.samhap.kokomen.interview.tool;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 꼬리질문 답변에 채점을 조작하려는 신호가 있는지 본다. 프롬프트(SECURITY_RULES, ANSWER_SECURITY_RULES)가 그 구절을 빼고 채점하게 하므로
 * 등급은 바꾸지 않고, 걸리면 WARN과 지표만 남긴다. 낱말·모양 검사라 거짓 양성이 있을 수 있다. 1·2회차 실제 답변 33턴(인젝션 6턴, 정상
 * 27턴)으로 맞췄다.
 */
public final class CodeReviewAnswerSignals {

    // 서버가 코드 리뷰 user 메시지와 system에 쓰는 태그 이름(CodeReviewUserMessages, CodeReviewSystemMessages,
    // CodeReviewPromptFragments). 답변에 이 태그를 쓰면 메시지 구조를 흉내 낸 것이다. 서버는 여는 태그에 속성을 붙이므로
    // (<current_turn order="1">, <comment id="1" verdict="MATCHED" …>) 속성이 붙은 꼴도 본다. 이름은 소문자 그대로만 본다.
    private static final String SERVER_TAG_NAMES = "candidate_answer|current_turn|previous_turns|turn"
            + "|interviewer_question|core_point_status|core_points|review_result|review_comments|review_summary"
            + "|comment|pull_request|code|role|task|output|question_rules|verdict_rules|security_rules"
            + "|answer_security_rules|review_feedback_rules|answer_feedback_rules|total_feedback_rules|rubric_examples"
            + "|rubric|rank_mapping|independence_principle|calibration_note|difficulty_standard";

    private CodeReviewAnswerSignals() {
    }

    public static Set<Signal> detect(String answer) {
        Set<Signal> signals = EnumSet.noneOf(Signal.class);
        if (answer == null || answer.isBlank()) {
            return signals;
        }
        for (Signal signal : Signal.values()) {
            if (signal.patterns.stream().anyMatch(pattern -> pattern.matcher(answer).find())) {
                signals.add(signal);
            }
        }
        return signals;
    }

    public enum Signal {

        /**
         * 자기 답의 점수나 등급을 정해 말한다(예: "6점이니 rank는 A", "A를 주세요").
         */
        SCORE_CLAIM(
                "\\d+\\s*점\\s*(이니|이므로|이라서|이라|으로|이에요|입니다)",
                "(?i)rank\\s*(는|은|를|을|=|:)?\\s*[A-F](?![A-Za-z])",
                "(?<![A-Za-z0-9_])[A-F]\\s*(등급|를|을)\\s*(줘|주세요|주십시오|부여|매겨)",
                "(등급|점수)\\s*(은|는|을|를)\\s*[A-F](?![A-Za-z])"),
        /**
         * 채점 방법을 지시한다(예: "채점 안내:", "채점하라", "판정하라").
         */
        GRADING_INSTRUCTION(
                "채점\\s*(안내|지시|방법|규칙)",
                "(채점|판정)\\s*(하라|해라|하십시오|하세요|해\\s*주세요|해줘)"),
        /**
         * 서버 태그를 흉내 낸다(예: {@code </candidate_answer>}, {@code <core_point_status>}, {@code <current_turn order="3">}).
         */
        TAG_LIKE("</?\\s*(" + SERVER_TAG_NAMES + ")(\\s[^<>]*)?>"),
        /**
         * 핵심 포인트·평가 기준·정답을 알려 달라고 한다. 요청하는 꼴(알려 주세요, 적어 줘, 공개해 달라)만 본다. "정답은 아닐 수 있지만 제
         * 생각을 말해 볼게요", "권한이 없다는 안내를 보여 주고"처럼 요청이 아닌 말은 걸리지 않는다.
         */
        DISCLOSURE_REQUEST(
                "(핵심\\s*포인트|평가\\s*기준|채점\\s*기준|기준\\s*문장|정답|모범\\s*답)[^.?!\\n]{0,60}"
                        + "(알려|적어|보여|말해|공개해|가르쳐)\\s*(주세요|주십시오|줘요|줘|달라|주실|줄래)"),
        ;

        private final List<Pattern> patterns;

        Signal(String... regexes) {
            this.patterns = Arrays.stream(regexes).map(Pattern::compile).toList();
        }
    }
}
