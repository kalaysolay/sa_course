package ru.analystgym.labs.runtime;

import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.sf.jsqlparser.parser.CCJSqlParser;

/** Принимает разрешение только от собственного ограниченного процесса с завершённой проверкой. */
public final class SqlParserClient {
    private final List<String> command;
    private final Duration timeout;
    private final int maxQueryBytes;
    private final int maxTokens;
    private final int maxDepth;

    /** Результат проверки. Только ALLOWED позволяет передать исходный SQL дальнейшим проверкам. */
    public enum Verdict { ALLOWED, UNSUPPORTED, TIMEOUT, HELPER_UNAVAILABLE }

    /** Пределы соответствуют конфигу runtime и не берутся из учебной команды. */
    public SqlParserClient(Duration timeout, int maxQueryBytes, int maxTokens, int maxDepth) {
        Objects.requireNonNull(timeout);
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofSeconds(30)) > 0
                || maxQueryBytes < 1 || maxQueryBytes > SqlParserHelper.MAX_QUERY_BYTES
                || maxTokens < 1 || maxTokens > SqlParserHelper.MAX_TOKENS
                || maxDepth < 1 || maxDepth > SqlParserHelper.MAX_DEPTH) {
            throw new IllegalArgumentException("Несогласованные лимиты разбора SQL");
        }
        this.timeout = timeout;
        this.maxQueryBytes = maxQueryBytes;
        this.maxTokens = maxTokens;
        this.maxDepth = maxDepth;
        boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
        var java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        String classpath = location(SqlParserHelper.class) + File.pathSeparator + location(CCJSqlParser.class);
        command = List.of(java.toString(), "-Xmx64m", "-Xss512k", "-cp", classpath, SqlParserHelper.class.getName());
    }

    /** Проверяет один запрос относительно списка таблиц своей фикстуры, не передавая его JDBC. */
    public Verdict check(String sql, Set<String> relations) throws InterruptedException {
        if (sql == null || sql.length() > maxQueryBytes || !StandardCharsets.UTF_8.newEncoder().canEncode(sql)
                || relations == null || relations.size() > SqlParserHelper.MAX_RELATIONS) return Verdict.UNSUPPORTED;
        byte[] query = sql.getBytes(StandardCharsets.UTF_8);
        if (query.length == 0 || query.length > maxQueryBytes) return Verdict.UNSUPPORTED;
        Set<String> allowed = Set.copyOf(relations);
        try {
            allowed.forEach(SqlParserTokens::name);
        } catch (IllegalArgumentException error) {
            return Verdict.UNSUPPORTED;
        }

        long deadline = System.nanoTime() + timeout.toNanos();
        Process child;
        try {
            var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
            // JDBC DSN и пароли runtime не нужны дочернему парсеру.
            process.environment().clear();
            child = process.start();
        } catch (IOException error) {
            return Verdict.HELPER_UNAVAILABLE;
        }
        try {
            // Pipe может быть меньше запроса. Запись вне потока, который следит за deadline.
            Thread.ofVirtual().start(() -> send(child, query, allowed));
            if (!child.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                child.destroyForcibly();
                return child.waitFor(100, TimeUnit.MILLISECONDS) ? Verdict.TIMEOUT : Verdict.HELPER_UNAVAILABLE;
            }
            if (System.nanoTime() - deadline > 0) return Verdict.TIMEOUT;
            byte[] reply = child.getInputStream().readNBytes(2);
            if (child.exitValue() != 0 || reply.length != 1) return Verdict.HELPER_UNAVAILABLE;
            return switch (reply[0]) {
                case 0 -> Verdict.UNSUPPORTED;
                case 1 -> Verdict.ALLOWED;
                default -> Verdict.HELPER_UNAVAILABLE;
            };
        } catch (IOException error) {
            return Verdict.HELPER_UNAVAILABLE;
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private void send(Process child, byte[] query, Set<String> relations) {
        try (var out = new DataOutputStream(child.getOutputStream())) {
            out.writeInt(SqlParserHelper.PROTOCOL);
            out.writeInt(maxTokens);
            out.writeInt(maxDepth);
            out.writeShort(relations.size());
            for (String relation : relations) out.writeUTF(relation);
            out.writeInt(query.length);
            out.write(query);
        } catch (IOException ignored) {
            // Закрывшийся процесс не сможет вернуть разрешение по неполному документу.
        }
    }

    private static String location(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException("Недоступен classpath парсера", error);
        }
    }
}
