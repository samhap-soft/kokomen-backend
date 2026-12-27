package com.samhap.kokomen.global.fixture.async;

import java.util.ArrayDeque;
import java.util.Deque;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 제출한 작업을 모아 두기만 하는 실행기. 테스트가 {@link #runNext}·{@link #runAll}로 정한 때에 호출 스레드에서 실행한다. 제출과 시작 사이에
 * 시계를 앞당겨 큐에서 기다린 시간을 만든다. 스레드 풀은 만들지 않는다(initialize를 부르지 않는다).
 */
public class ManualTaskExecutor extends ThreadPoolTaskExecutor {

    private final Deque<Runnable> tasks = new ArrayDeque<>();

    @Override
    public void execute(Runnable task) {
        tasks.addLast(task);
    }

    public void runNext() {
        Runnable task = tasks.pollFirst();
        if (task == null) {
            throw new IllegalStateException("실행할 작업이 없습니다.");
        }
        task.run();
    }

    public void runAll() {
        while (!tasks.isEmpty()) {
            runNext();
        }
    }

    public int pendingCount() {
        return tasks.size();
    }
}
