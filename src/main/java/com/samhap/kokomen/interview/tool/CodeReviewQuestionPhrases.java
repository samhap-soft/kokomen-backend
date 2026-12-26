package com.samhap.kokomen.interview.tool;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 꼬리질문에 QUESTION_RULES가 금지한 말이 있는지 본다. 빠진 처리를 드러내는 말("바로", "그대로", "~만 하고", "확인 없이", "하지 않고")과
 * 결함이 생기는 자리·순간을 가리키는 말("같은 값을 읽는다", "저장하기 전에", "통과", "두 단계 사이", "끼어든다")을 찾는다. "바로",
 * "그대로", "같은 값을 읽", "통과", "끼어"는 어간으로 찾아 활용형도 걸리고("통과한", "끼어들면"), "만 하고", "확인 없이", "하지 않고",
 * "저장하기 전에", "두 단계 사이"는 그 꼴(띄어쓰기 차이만 허용)로만 찾는다("확인하지 않은 채", "조회만 한 뒤"는 걸리지 않는다). "바로잡다"는
 * 고친다는 뜻이라 뺀다.
 *
 * <p>막지 않고 관측만 한다(질문은 그대로 저장하고 WARN과 지표만 남긴다). 낱말 검사라 의미 수준의 노출(빠진 검사의 이름, 면접자 단어
 * 되풀이)은 못 잡고, 면접자가 짚은 포인트를 깊게 묻는 질문에서는 거짓 양성이 난다. 목록은 시드 문제의 1·2회차 실제 질문으로 맞췄다.
 */
public final class CodeReviewQuestionPhrases {

    private static final List<Phrase> PHRASES = List.of(
            new Phrase("바로", "바로(?!잡)"),
            new Phrase("그대로", "그대로"),
            new Phrase("만 하고", "만\\s?하고"),
            new Phrase("확인 없이", "확인\\s*없이"),
            new Phrase("하지 않고", "하지\\s*않고"),
            new Phrase("같은 값을 읽", "같은\\s*값을\\s*읽"),
            new Phrase("저장하기 전에", "저장하기\\s*전에"),
            new Phrase("통과", "통과"),
            new Phrase("두 단계 사이", "두\\s*단계\\s*사이"),
            new Phrase("끼어", "끼어"));

    private CodeReviewQuestionPhrases() {
    }

    /**
     * @return 질문에 들어 있는 금지 말의 이름(위 목록 순서). 없으면 빈 목록
     */
    public static List<String> find(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        return PHRASES.stream()
                .filter(phrase -> phrase.pattern().matcher(question).find())
                .map(Phrase::label)
                .toList();
    }

    private record Phrase(
            String label,
            Pattern pattern
    ) {

        private Phrase(String label, String regex) {
            this(label, Pattern.compile(regex));
        }
    }
}
