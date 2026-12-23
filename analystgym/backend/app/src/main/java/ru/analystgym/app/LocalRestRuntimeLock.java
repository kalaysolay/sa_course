package ru.analystgym.app;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Исключительное владение локальным REST-рантаймом до подтверждения остановки старого поколения. */
final class LocalRestRuntimeLock implements AutoCloseable {
    private static final Set<String> RUNTIMES = Set.of(
            "ru.analystgym.labs.runtime.ApplicationsSupervisor", "ru.analystgym.labs.runtime.ApplicationsTarget");
    private static final Set<Path> OWNED = new java.util.HashSet<>();
    private final Path file;
    private final FileChannel channel;
    private final FileLock lock;

    private LocalRestRuntimeLock(Path file, FileChannel channel, FileLock lock) {
        this.file = file;
        this.channel = channel;
        this.lock = lock;
    }

    /** Разные написания loopback-адреса одной БД должны использовать один файл владения. */
    static synchronized LocalRestRuntimeLock acquire(String databaseUrl) throws IOException {
        String identity;
        try {
            var uri = URI.create(databaseUrl.startsWith("jdbc:") ? databaseUrl.substring(5) : "");
            if (!"postgresql".equals(uri.getScheme()) || uri.getHost() == null
                    || !Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost().toLowerCase(java.util.Locale.ROOT))
                    || uri.getUserInfo() != null || uri.getPath() == null || uri.getPath().length() < 2) {
                throw new IllegalArgumentException();
            }
            identity = "localhost:" + (uri.getPort() == -1 ? 5432 : uri.getPort()) + uri.getPath();
        } catch (IllegalArgumentException error) {
            throw new IOException("Автовосстановление REST разрешено только для локальной PostgreSQL без реквизитов в URL");
        }
        var id = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        var file = Path.of(System.getProperty("java.io.tmpdir"), "analystgym-rest-" + id + ".lock");
        if (OWNED.contains(file)) throw new IOException("REST-рантайм этой БД уже запущен другим локальным приложением");
        var channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            var lock = channel.tryLock();
            if (lock == null) throw new IOException("REST-рантайм этой БД уже запущен другим локальным приложением");
            OWNED.add(file);
            return new LocalRestRuntimeLock(file, channel, lock);
        } catch (IOException | RuntimeException error) {
            channel.close();
            if (error instanceof OverlappingFileLockException) {
                throw new IOException("REST-рантайм этой БД уже запущен другим локальным приложением");
            }
            throw error;
        }
    }

    /** Проверка процессов обязательна: истёкший heartbeat сам по себе не доказывает остановку JVM. */
    static void requireStopped() throws IOException {
        if (System.getProperty("os.name").startsWith("Windows")) {
            requireStoppedOnWindows();
            return;
        }
        try (var processes = ProcessHandle.allProcesses()) {
            var active = processes.filter(process -> process.pid() != ProcessHandle.current().pid())
                    .filter(process -> {
                        var info = process.info();
                        boolean runtime = info.arguments().map(args -> java.util.Arrays.stream(args).anyMatch(RUNTIMES::contains)).orElse(false)
                                || RUNTIMES.stream().anyMatch(name -> info.commandLine().orElse("").contains(name));
                        String executable = info.command().orElse("").replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
                        boolean unreadableJava = (executable.endsWith("/java") || executable.endsWith("/java.exe"))
                                && info.arguments().isEmpty() && info.commandLine().isEmpty();
                        return (runtime || unreadableJava) && process.isAlive();
                    }).map(ProcessHandle::pid).toList();
            if (!active.isEmpty()) throw new IllegalStateException(
                    "Старые REST/неопознанные Java-процессы ещё работают (PID " + active + "). Восстановление не выполнено");
        }
    }

    /** На Windows ProcessHandle не предоставляет аргументы JVM, поэтому запрашиваем только безопасные признаки через CIM. */
    private static void requireStoppedOnWindows() throws IOException {
        var executable = Path.of(System.getenv().getOrDefault("SystemRoot", "C:/Windows"),
                "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        String script = """
                $ErrorActionPreference='Stop'
                Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" | ForEach-Object {
                  if (-not $_.CommandLine) { 'unknown:' + $_.ProcessId }
                  elseif ($_.CommandLine -match '(?:^|\\s)"?ru\\.analystgym\\.labs\\.runtime\\.Applications(?:Supervisor|Target)"?(?:\\s|$)') {
                    'runtime:' + $_.ProcessId
                  }
                }
                """;
        // EncodedCommand сохраняет кавычки фильтра при передаче через командную строку Windows.
        String encoded = java.util.Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        var builder = new ProcessBuilder(executable.toString(), "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().keySet().removeIf(name -> !Set.of("SYSTEMROOT", "WINDIR", "TEMP", "TMP", "PATH")
                .contains(name.toUpperCase(java.util.Locale.ROOT)));
        var process = builder.start();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) throw new IOException("Проверка локальных REST-процессов не завершилась");
            if (process.exitValue() != 0) throw new IOException("Не удалось проверить локальные REST-процессы Windows");
            String result = new String(process.getInputStream().readNBytes(65536), StandardCharsets.UTF_8);
            var active = new java.util.ArrayList<Long>();
            for (String line : result.lines().filter(row -> !row.isBlank()).toList()) {
                if (!line.matches("(?:runtime|unknown):[0-9]+")) throw new IOException("Не удалось разобрать список REST-процессов Windows");
                long pid = Long.parseLong(line.substring(line.indexOf(':') + 1));
                if (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)) active.add(pid);
            }
            if (!active.isEmpty()) throw new IllegalStateException(
                    "Старые REST/неопознанные Java-процессы ещё работают (PID " + active + "). Восстановление не выполнено");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Проверка REST-процессов прервана");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    /** Файл не удаляется: удаление открыло бы гонку с другим ожидающим приложением. */
    @Override
    public void close() throws IOException {
        synchronized (LocalRestRuntimeLock.class) {
            try { lock.release(); }
            finally {
                try { channel.close(); }
                finally { OWNED.remove(file); }
            }
        }
    }
}
