package routeengine.route;

import java.util.Arrays;

/** A binary min-heap of primitive longs, so that searches do not allocate an object per entry. */
final class LongHeap {
    private long[] items = new long[64];
    private int size;

    void push(long value) {
        if (size == items.length) {
            items = Arrays.copyOf(items, size * 2);
        }
        int i = size++;
        while (i > 0 && items[(i - 1) / 2] > value) {
            items[i] = items[(i - 1) / 2];
            i = (i - 1) / 2;
        }
        items[i] = value;
    }

    /** Removes and returns the smallest value. The heap must not be empty. */
    long pop() {
        long smallest = items[0];
        long last = items[--size];
        int i = 0;
        while (2 * i + 1 < size) {
            int child = 2 * i + 1;
            if (child + 1 < size && items[child + 1] < items[child]) {
                child++;
            }
            if (items[child] >= last) {
                break;
            }
            items[i] = items[child];
            i = child;
        }
        items[i] = last;
        return smallest;
    }

    boolean isEmpty() {
        return size == 0;
    }
}
