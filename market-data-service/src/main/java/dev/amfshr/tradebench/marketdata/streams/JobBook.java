package dev.amfshr.tradebench.marketdata.streams;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.ig.IgEnvironment;

/**
 * The stream jobs, judged whole (E10-T3): one invalid job refuses them all, naming the job and the rule (P9). The
 * rules are the collector's — IG's hard limits and D41's shape; the per-user stream quota is {@code control-service}'s
 * (D41). A job needs an id and a version (both positive), a user, an environment {@code demo} or {@code live}, a key
 * and at least one market, none named twice; {@code public} may be left out (not public). Across the jobs: ids are
 * unique; a key belongs to one user and one environment; a user holds at most one demo key and one live key (D41);
 * and a key streams at most {@value #MARKETS_A_KEY} markets — IG's 40 subscriptions a connection, two a market.
 */
public final class JobBook {

    public static final int MARKETS_A_KEY = 20;

    private final Map<String, KeyJobs> byKey;

    private JobBook(Map<String, KeyJobs> byKey) {
        this.byKey = byKey;
    }

    public static JobBook from(JobSource source) {
        List<StreamJob> jobs = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        for (JobDefinition definition : source.load()) {
            StreamJob job = checked(definition);
            if (!ids.add(job.id())) {
                throw new InvalidJobsException("job " + job.id() + " is defined twice");
            }
            jobs.add(job);
        }
        Map<String, List<StreamJob>> grouped = new LinkedHashMap<>();
        jobs.forEach(job -> grouped.computeIfAbsent(job.key(), k -> new ArrayList<>()).add(job));
        Map<String, KeyJobs> byKey = new LinkedHashMap<>();
        Map<String, String> keyFor = new HashMap<>(); // "<user> <environment>" → its one key
        for (Map.Entry<String, List<StreamJob>> entry : grouped.entrySet()) {
            KeyJobs key = keyJobs(entry.getKey(), entry.getValue());
            String slot = key.user() + " " + key.environment();
            String other = keyFor.putIfAbsent(slot, key.key());
            if (other != null) {
                throw new InvalidJobsException("user " + key.user() + " has two " + name(key.environment()) + " keys, "
                        + other + " and " + key.key() + " — one demo key and one live key a user (D41)");
            }
            byKey.put(key.key(), key);
        }
        return new JobBook(byKey);
    }

    /** What this key streams; a key no job names is refused — a process for it would stream nothing. */
    public KeyJobs forKey(String key) {
        KeyJobs found = byKey.get(key);
        if (found == null) {
            throw new InvalidJobsException("no job names key " + key);
        }
        return found;
    }

    private static KeyJobs keyJobs(String key, List<StreamJob> jobs) {
        StreamJob first = jobs.getFirst();
        Set<String> markets = new LinkedHashSet<>();
        for (StreamJob job : jobs) {
            if (!job.user().equals(first.user())) {
                throw new InvalidJobsException("key " + key + " is named by jobs of two users, " + first.user() + " and "
                        + job.user() + " (jobs " + first.id() + ", " + job.id() + ") — a key is its owner's alone (D41)");
            }
            if (job.environment() != first.environment()) {
                throw new InvalidJobsException("key " + key + " is named for both demo and live (jobs " + first.id() + ", "
                        + job.id() + ") — a key belongs to one environment");
            }
            markets.addAll(job.markets());
        }
        if (markets.size() > MARKETS_A_KEY) {
            throw new InvalidJobsException("key " + key + " would stream " + markets.size() + " markets — at most "
                    + MARKETS_A_KEY + " (IG's 40 subscriptions a connection, two a market)");
        }
        return new KeyJobs(key, first.user(), first.environment(), List.copyOf(markets), List.copyOf(jobs));
    }

    private static StreamJob checked(JobDefinition d) {
        String which = d.id() == null ? "a job without an id" : "job " + d.id();
        long id = positive(d.id(), which, "id");
        long version = positive(d.version(), which, "version");
        String user = present(d.user(), which, "user");
        IgEnvironment environment = environment(d.environment(), which);
        String key = present(d.key(), which, "key");
        List<String> markets = d.markets();
        if (markets == null || markets.isEmpty()) {
            throw new InvalidJobsException(which + " names no market");
        }
        Set<String> seen = new HashSet<>();
        for (String market : markets) {
            if (market == null || market.isBlank()) {
                throw new InvalidJobsException(which + " names a blank market");
            }
            if (!seen.add(market)) {
                throw new InvalidJobsException(which + " names " + market + " twice");
            }
        }
        return new StreamJob(id, version, user, environment, key, List.copyOf(markets), Boolean.TRUE.equals(d.isPublic()));
    }

    private static long positive(@Nullable Long value, String which, String field) {
        if (value == null || value < 1) {
            throw new InvalidJobsException(which + " needs a positive " + field);
        }
        return value;
    }

    private static String present(@Nullable String value, String which, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidJobsException(which + " names no " + field);
        }
        return value;
    }

    private static IgEnvironment environment(@Nullable String value, String which) {
        if ("demo".equals(value)) {
            return IgEnvironment.DEMO;
        }
        if ("live".equals(value)) {
            return IgEnvironment.LIVE;
        }
        throw new InvalidJobsException(which + (value == null ? " names no environment" : " names environment '" + value
                + "'") + " — it must be demo or live (D41)");
    }

    private static String name(IgEnvironment environment) {
        return environment == IgEnvironment.DEMO ? "demo" : "live";
    }
}
