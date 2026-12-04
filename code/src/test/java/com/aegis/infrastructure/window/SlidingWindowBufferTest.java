package com.aegis.infrastructure.window;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * 滑动窗口行为回归
 *
 * 重点：句预算 / 字符预算 / 未完结半句 三者的交互；截断必须发生在句子边界上，
 * 否则窗口会造出"门"这类假词，反而制造误报。
 */
class SlidingWindowBufferTest {

    @Test
    void keepsOnlyLastSentencesWhenCharBudgetIsNotBinding() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        buffer.append("第一句话。");
        buffer.append("第二句话。");
        buffer.append("第三句话。");

        String snapshot = buffer.getSnapshot();

        assertFalse(snapshot.contains("第一句话"));
        assertTrue(snapshot.contains("第二句话"));
        assertTrue(snapshot.contains("第三句话"));
        assertEquals("第二句话。第三句话。", snapshot);
    }

    @Test
    void splitsMultipleSentencesDeliveredInOneFragment() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        buffer.append("第一句。第二句。第三句。");

        assertEquals("第二句。第三句。", buffer.getSnapshot());
    }

    @Test
    void capsSnapshotByCharBudget() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(10, 5);

        buffer.append("一二三四五。");
        buffer.append("六七八九十。");

        // 两句共 12 字超预算：从最旧内容开始截，最新一句始终保留
        assertEquals("六七八九十。", buffer.getSnapshot());
    }

    @Test
    void keepsUnfinishedTailAndServesItAsSentence() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        buffer.append("他说");
        buffer.append("明天上门");

        assertEquals("他说明天上门", buffer.getSnapshot());
        assertEquals(List.of("他说明天上门"), buffer.sentences());
    }

    @Test
    void tailOccupiesSentenceBudget() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        buffer.append("第一句。");
        buffer.append("第二句。");
        buffer.append("半");

        assertEquals(List.of("第二句。", "半"), buffer.sentences());
        assertEquals("第二句。半", buffer.getSnapshot());
    }

    @Test
    void doesNotSplitOnDecimalPoint() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        buffer.append("已还3.5万元。好的");

        assertEquals(List.of("已还3.5万元。", "好的"), buffer.sentences());
    }

    @Test
    void keepsNewestContentEvenWhenLongerThanCharBudget() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(5, 2);

        buffer.append("一二三四五六七八九十。");

        String snapshot = buffer.getSnapshot();

        assertFalse(snapshot.isEmpty());
        assertTrue(snapshot.length() <= 5, "快照不得超过字符预算，实测 " + snapshot.length());
        assertEquals("七八九十。", snapshot);
    }

    @Test
    void trimsUnfinishedTailToCharBudget() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(4, 2);

        buffer.append("一二三四五六七");

        assertEquals("四五六七", buffer.getSnapshot());
    }

    @Test
    void ignoresBlankFragmentsWithoutAdvancingSequence() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        buffer.append("第一句。");
        buffer.append("   ");
        buffer.append("");

        assertEquals(1, buffer.appendSeq());
        assertEquals("第一句。", buffer.getSnapshot());
    }

    @Test
    void advancesSequencePerNonBlankAppend() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        buffer.append("a");
        buffer.append("b");

        assertEquals(2, buffer.appendSeq());
    }

    @Test
    void resetClearsWindowAndSequence() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);
        buffer.append("第一句。");

        buffer.reset();

        assertTrue(buffer.isEmpty());
        assertEquals("", buffer.getSnapshot());
        assertEquals(0, buffer.appendSeq());
        assertTrue(buffer.sentences().isEmpty());
    }

    @Test
    void isEmptyDistinguishesTailFromEmptyWindow() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);
        assertTrue(buffer.isEmpty());

        buffer.append("半句");

        assertFalse(buffer.isEmpty());
        assertEquals(2, buffer.size());
    }

    @Test
    void appendAndSnapshotReturnsConsistentView() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        WindowFrame first = buffer.appendAndSnapshot("第一句。");
        WindowFrame second = buffer.appendAndSnapshot("第");

        assertEquals(new WindowFrame("第一句。", List.of("第一句。"), 1), first);
        assertEquals("第一句。第", second.snapshot());
        assertEquals(List.of("第一句。", "第"), second.sentences());
        assertEquals(2, second.appendSeq());
    }

    @Test
    void appendAndSnapshotIgnoresBlankFragmentConsistently() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);
        buffer.appendAndSnapshot("第一句。");

        WindowFrame blank = buffer.appendAndSnapshot("   ");

        assertEquals(1, blank.appendSeq());
        assertEquals("第一句。", blank.snapshot());
        assertEquals(List.of("第一句。"), blank.sentences());
    }

    @Test
    void rejectsInvalidCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new SlidingWindowBuffer(0, 2));
        assertThrows(IllegalArgumentException.class, () -> new SlidingWindowBuffer(-1, 2));
        assertThrows(IllegalArgumentException.class, () -> new SlidingWindowBuffer(200, 0));
    }

    @Test
    void rejectsNullFragment() {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 2);

        assertThrows(NullPointerException.class, () -> buffer.append(null));
    }

    @Test
    void concurrentAppendsKeepWindowConsistent() throws Exception {
        SlidingWindowBuffer buffer = new SlidingWindowBuffer(200, 4);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int worker = 0; worker < 4; worker++) {
                int id = worker;
                pool.submit(() -> {
                    for (int i = 0; i < 50; i++) {
                        buffer.append("第" + id + "号第" + i + "句。");
                        buffer.getSnapshot();
                    }
                });
            }
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "并发追加未在超时前结束");
        }

        assertTrue(buffer.appendSeq() == 200, "每次非空追加都应计入序号，实测 " + buffer.appendSeq());
        assertTrue(buffer.getSnapshot().length() <= 200);
        // 只断言与并发相关的性质：容量上限由独立用例覆盖，这里不预设各线程的句子分布
        assertFalse(buffer.getSnapshot().isEmpty());
        assertTrue(buffer.sentences().size() <= 4, "句数预算必须生效，实测 " + buffer.sentences().size());
    }
}
