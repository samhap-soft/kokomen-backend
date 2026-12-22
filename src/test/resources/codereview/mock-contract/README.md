# 코드 리뷰 면접 목 계약 원본

dev.kokomen.kr 프론트 번들의 MSW 목 핸들러(코드 리뷰 면접, `*/interviews/code-review`)를 그대로 실행해 얻은 응답 JSON이다.
목은 프론트가 실제로 기대하는 계약이다. `CodeReviewMockContractTest`가 같은 단계의 백엔드 응답과 키 집합·null 위치·값 타입·고정 값을
비교한다. 리포트의 `user_cur_rank`·`user_prev_rank`는 백엔드에 넣지 않기로 해서(결정 3) 비교에서 뺀다.

- 원본 번들: `mock-handlers.js`(2026-12-21 00:40 KST 확인), sha256 `cc788c785a60f0938a21edb6a3ea7ca240b26ba09cf48586fcc9d31c27eb9168`
- 만든 방법: Node `vm` 샌드박스에서 번들을 읽고 msw(`http`·`HttpResponse`)와 지연 함수만 스텁으로 바꿔 핸들러를 직접 불렀다.
  입력은 리뷰 코멘트 5개(41~45 쿠폰, 23 트랜잭션, 28 get(), 37 주문 시점 가격, 49~53 상수)와 총평, 꼬리질문 답변 3개이고,
  2번째 답변은 목의 실패 표시(`[평가 실패 시연]`)로 한 번 실패시킨 뒤 다시 냈다. 리뷰 실패 응답은 다른 면접에서 총평에 실패 표시를 넣어 만들었다.
- 파일
  - 면접 조회(5.2): `interview-writing`(리뷰 전), `interview-review-pending`, `interview-review-failed`, `interview-follow-up`(1번 질문, 답 전),
    `interview-follow-up-pending`, `interview-follow-up-failed`(2번 질문), `interview-finished`
  - 리뷰 결과(5.4): `review-result-pending`, `review-result-failed`, `review-result-completed`
  - 답변 결과(5.6): `answer-result-pending`, `answer-result-failed`, `answer-result-completed`(1번), `answer-result-finished`(3번)
  - 리포트(5.7): `report`
- 목의 꼬리질문·피드백·총점 문구는 흉내라 값으로 비교하지 않는다. 판정은 줄 범위 겹침으로 흉내 낸 값이고, 계약 테스트는 LLM 스텁이 같은
  판정을 내게 해 판정·등급·개수를 값까지 비교한다.
