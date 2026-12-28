package routeengine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends GETs to a port of this computer at a fixed rate, without waiting for earlier replies. A request
 * is sent once: whatever goes wrong is counted, never tried again. Speaks only as much HTTP/1.1 as the
 * service does, whose replies always have a Content-Length.
 */
final class LoadClient implements AutoCloseable {
    enum Outcome { OK, BUSY, COULD_NOT_CONNECT, CLOSED_WITHOUT_REPLY, TIMED_OUT, OTHER }

    /** {@code body} is null unless a whole reply came. */
    record Reply(Outcome outcome, byte[] body) {}

    /** What became of each request. Times are nanoseconds after it was due. */
    record Step(double sentPerSecond, long[] lateness, long[] latency, Reply[] replies, int connectionsOpened) {}

    private record Connection(Socket socket, long idleSince) {}

    private static final long IDLE_NANOS = TimeUnit.SECONDS.toNanos(10); // the server closes them after 30 s
    private static final Pattern STATUS = Pattern.compile("HTTP/1\\.1 (\\d{3})\\b.*");
    private static final Pattern LENGTH = Pattern.compile("(?im)^content-length: *(\\d{1,9})\\s*$");
    private static final Pattern CLOSE = Pattern.compile("(?im)^connection: *close\\s*$");

    private final InetSocketAddress address;
    private final long timeoutNanos;
    private final Deque<Connection> free = new ArrayDeque<>(); // the longest idle first
    private final AtomicInteger opened = new AtomicInteger();

    LoadClient(int port, int timeoutMillis) {
        this.address = new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
        this.timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
    }

    /** Asks for {@code paths} in turn, {@code count} requests in all, and waits until each has an outcome. */
    Step run(String[] paths, int perSecond, int count) throws InterruptedException {
        return run(paths, perSecond, count, System.nanoTime() + 5_000_000);
    }

    Step run(String[] paths, int perSecond, int count, long start) throws InterruptedException {
        long[] lateness = new long[count];
        long[] latency = new long[count];
        Reply[] replies = new Reply[count];
        CountDownLatch unfinished = new CountDownLatch(count);
        int openedBefore = opened.get();
        for (int i = 0; i < count; i++) {
            int request = i;
            long due = start + i * 1_000_000_000L / perSecond;
            for (long left; (left = due - System.nanoTime()) > 0; ) {
                LockSupport.parkNanos(left);
            }
            Thread.startVirtualThread(() -> {
                lateness[request] = System.nanoTime() - due;
                try {
                    replies[request] = get(paths[request % paths.length]);
                } catch (IOException | RuntimeException e) {
                    replies[request] = new Reply(Outcome.OTHER, null);
                }
                latency[request] = System.nanoTime() - due;
                unfinished.countDown();
            });
        }
        unfinished.await();
        long lastSent = 0; // after the start
        for (int i = 0; i < count; i++) {
            lastSent = Math.max(lastSent, i * 1_000_000_000L / perSecond + lateness[i]);
        }
        return new Step(count / (lastSent / 1e9 + 1.0 / perSecond), lateness, latency, replies,
                opened.get() - openedBefore);
    }

    /** One request, sent once. Throws only for what counts as {@link Outcome#OTHER}. */
    Reply get(String path) throws IOException {
        long deadline = System.nanoTime() + timeoutNanos;
        Socket socket = takeFree();
        if (socket == null) {
            socket = new Socket();
            try {
                socket.setTcpNoDelay(true);
                socket.connect(address, (int) TimeUnit.NANOSECONDS.toMillis(timeoutNanos));
            } catch (IOException e) {
                socket.close();
                return new Reply(Outcome.COULD_NOT_CONNECT, null);
            }
            opened.incrementAndGet();
        }
        boolean reusable = false;
        byte[] read = new byte[1024];
        int length = 0;
        try {
            socket.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            InputStream in = socket.getInputStream();
            String head = null;
            int end = Integer.MAX_VALUE; // of the reply, once its head has said
            while (length < end) {
                long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (left <= 0) {
                    return new Reply(Outcome.TIMED_OUT, null);
                }
                socket.setSoTimeout((int) left);
                if (length == read.length) {
                    read = Arrays.copyOf(read, 2 * length);
                }
                int more = in.read(read, length, read.length - length);
                if (more < 0) {
                    return new Reply(length == 0 ? Outcome.CLOSED_WITHOUT_REPLY : Outcome.OTHER, null);
                }
                length += more;
                if (head == null) {
                    String text = new String(read, 0, length, StandardCharsets.ISO_8859_1);
                    int blank = text.indexOf("\r\n\r\n");
                    if (blank >= 0) {
                        head = text.substring(0, blank);
                        Matcher size = LENGTH.matcher(head);
                        if (!size.find()) {
                            throw new IOException("a reply without a Content-Length: " + head);
                        }
                        end = blank + 4 + Integer.parseInt(size.group(1));
                    }
                }
            }
            Matcher status = STATUS.matcher(head.lines().findFirst().orElse(""));
            if (length > end || !status.matches()) {
                throw new IOException("not one HTTP/1.1 reply: " + head);
            }
            reusable = !CLOSE.matcher(head).find();
            byte[] body = Arrays.copyOfRange(read, head.length() + 4, end);
            return new Reply(switch (status.group(1)) {
                case "200" -> Outcome.OK;
                case "503" -> Outcome.BUSY;
                default -> Outcome.OTHER;
            }, body);
        } catch (SocketTimeoutException e) {
            return new Reply(Outcome.TIMED_OUT, null);
        } catch (SocketException e) { // reset, or closed before the request could be written
            return new Reply(length == 0 ? Outcome.CLOSED_WITHOUT_REPLY : Outcome.OTHER, null);
        } finally {
            if (reusable) {
                giveBack(socket);
            } else {
                socket.close();
            }
        }
    }

    /** The connection used most recently, or null. Closes any that have been idle too long. */
    private Socket takeFree() throws IOException {
        synchronized (free) {
            while (!free.isEmpty() && System.nanoTime() - free.peekFirst().idleSince > IDLE_NANOS) {
                free.pollFirst().socket.close();
            }
            Connection last = free.pollLast();
            return last == null ? null : last.socket;
        }
    }

    private void giveBack(Socket socket) {
        synchronized (free) {
            free.addLast(new Connection(socket, System.nanoTime()));
        }
    }

    @Override
    public void close() throws IOException {
        synchronized (free) {
            for (Connection connection : free) {
                connection.socket.close();
            }
            free.clear();
        }
    }
}
