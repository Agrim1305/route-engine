package routeengine.route;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class LongHeapTest {
    @Test
    void handsBackSmallestFirstWhilePushesAndPopsInterleave() {
        Random random = new Random(1);
        LongHeap heap = new LongHeap();
        long[] pushed = random.longs(5_000, 0, 1_000).toArray();
        long[] popped = new long[pushed.length];
        int out = 0;
        for (int i = 0; i < pushed.length; i++) {
            heap.push(pushed[i]);
            if (i % 3 == 0) {
                popped[out++] = heap.pop(); // taken early, so only ordered against what was there
            }
        }
        long last = Long.MIN_VALUE;
        while (!heap.isEmpty()) {
            long next = heap.pop();
            assertTrue(next >= last, "out of order");
            popped[out++] = last = next;
        }
        java.util.Arrays.sort(pushed);
        java.util.Arrays.sort(popped);
        assertArrayEquals(pushed, popped, "nothing lost or invented");
    }
}
