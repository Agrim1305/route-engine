package routeengine.service;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * How often public mode lets routes be asked for: by one visitor, by everyone together, and in a day.
 * It is all kept in memory, so a new service starts afresh. Addresses are never logged.
 */
final class Limits {
    static final int DAILY = 2_000; // searches; the page makes two for a route
    static final int VISITORS = 10_000; // remembered at once
    private static final int VISITOR_BURST = 10;
    private static final double VISITOR_PER_SECOND = 1;
    private static final int EVERYONE_BURST = 16;
    private static final double EVERYONE_PER_SECOND = 5;
    private static final ZoneId ADELAIDE = ZoneId.of("Australia/Adelaide");
    private static final Pattern IPV4 = Pattern.compile("(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?!$)|$)){4}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F.]*:[0-9a-fA-F:.]*");

    /** Over a limit: which one, and the whole seconds until it is worth asking again. */
    record Over(String code, String message, long retrySeconds) {}

    private final InstantSource clock;
    private final Bucket everyone;
    private final Map<String, Bucket> visitors = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bucket> longestUnseen) {
            return size() > VISITORS;
        }
    };
    private LocalDate day = LocalDate.MIN;
    private int today;

    Limits(InstantSource clock) {
        this.clock = clock;
        this.everyone = new Bucket(EVERYONE_BURST, EVERYONE_PER_SECOND, clock.instant());
    }

    /** Counts a request from a visitor, or says why not. Null means go ahead. */
    synchronized Over visitor(String visitor) {
        Instant now = clock.instant();
        Bucket own = visitors.computeIfAbsent(visitor, v -> new Bucket(VISITOR_BURST, VISITOR_PER_SECOND, now));
        long wait = own.take(now);
        return wait == 0 ? null : new Over("visitor_limit", "too many requests from this address", wait);
    }

    /** Counts a search against everyone's limits, or says why not. Null means go ahead. */
    synchronized Over search() {
        Instant now = clock.instant();
        LocalDate date = LocalDate.ofInstant(now, ADELAIDE);
        if (!date.equals(day)) {
            day = date;
            today = 0;
        }
        if (today >= DAILY) {
            Instant midnight = date.plusDays(1).atStartOfDay(ADELAIDE).toInstant();
            return new Over("daily_limit", "today's routes are used up; they start again at midnight in Adelaide",
                    Duration.between(now, midnight).toSeconds() + 1);
        }
        long wait = everyone.take(now);
        if (wait > 0) {
            return new Over("rate_limit", "too many requests from everyone together", wait);
        }
        today++;
        return null;
    }

    /** Takes back the last {@link #search} from the day's count: there was no room to run it. */
    synchronized void notSearched() {
        today = Math.max(0, today - 1); // not below zero, if midnight came in between
    }

    /**
     * Who is asking. Behind a proxy that is the last address in X-Forwarded-For, the one the proxy added:
     * earlier ones are whatever the visitor sent. Otherwise it is the connection's own address.
     */
    static String visitorOf(String forwardedFor, InetAddress connection) {
        InetAddress address = connection;
        if (forwardedFor != null) {
            String last = forwardedFor.substring(forwardedFor.lastIndexOf(',') + 1).trim();
            try {
                if (IPV4.matcher(last).matches() || IPV6.matcher(last).matches()) { // never a name to look up
                    address = InetAddress.getByName(last);
                }
            } catch (UnknownHostException notAnAddress) {
                // keep the connection's
            }
        }
        byte[] bytes = address.getAddress();
        return Arrays.toString(bytes.length == 16 ? Arrays.copyOf(bytes, 8) : bytes); // a home has a whole IPv6 /64
    }

    /** Holds up to {@code size} turns, refilled at a steady rate. */
    private static final class Bucket {
        private final int size;
        private final double perSecond;
        private double turns;
        private Instant filled;

        Bucket(int size, double perSecond, Instant now) {
            this.size = size;
            this.perSecond = perSecond;
            this.turns = size;
            this.filled = now;
        }

        /** Takes a turn and gives 0, or takes none and gives the whole seconds until there is one. */
        long take(Instant now) {
            if (now.isAfter(filled)) { // a computer's clock can be set back
                turns = Math.min(size, turns + Duration.between(filled, now).toNanos() / 1e9 * perSecond);
            }
            filled = now;
            if (turns >= 1 - 1e-9) {
                turns--;
                return 0;
            }
            return (long) Math.ceil((1 - turns) / perSecond);
        }
    }
}
