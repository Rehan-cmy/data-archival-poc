package com.lifetrenz.darp.archivewriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs the real {@code sha256sum -c} and {@code zstd -t} (plan T09 "Done when"). sha256sum comes from the PATH or from
 * Git for Windows; zstd comes from the host PATH or, when the host has none, from a local container image that ships it
 * (postgres:16-alpine, already pulled for the Testcontainers tests; no network needed). The output of every run is kept
 * in {@code target/t09-proof} so the report can quote it. A tool that cannot be found is a failure, not a skip.
 */
final class ExternalTools {

    static final Path PROOF_DIR = Path.of("target", "t09-proof");
    private static final String ZSTD_IMAGE = "postgres:16-alpine";

    record Result(int exitCode, String output, String how) {
    }

    private ExternalTools() {
    }

    static Result sha256sumCheck(Path dir, String checksumsFile) throws IOException, InterruptedException {
        String exe = find("sha256sum", "C:\\Program Files\\Git\\usr\\bin\\sha256sum.exe");
        Result result = run(dir, List.of(exe, "-c", checksumsFile), "host sha256sum");
        keep("sha256sum-c-" + dir.getFileName() + ".txt", result);
        return result;
    }

    static Result zstdTest(Path file) throws IOException, InterruptedException {
        String host = findOrNull("zstd", null);
        Result result;
        if (host != null) {
            result = run(file.getParent(), List.of(host, "-t", file.getFileName().toString()), "host zstd");
        } else {
            result = run(file.getParent(), List.of("docker", "run", "--rm", "--entrypoint", "zstd", "-v",
                    file.getParent().toAbsolutePath() + ":/w:ro", ZSTD_IMAGE, "-t", "/w/" + file.getFileName()),
                    "zstd in container " + ZSTD_IMAGE);
        }
        keep("zstd-t-" + file.getFileName() + ".txt", result);
        return result;
    }

    private static void keep(String name, Result result) throws IOException {
        Files.createDirectories(PROOF_DIR);
        Files.writeString(PROOF_DIR.resolve(name), "[" + result.how() + "] exit " + result.exitCode() + "\n"
                + result.output(), StandardCharsets.UTF_8);
    }

    private static Result run(Path dir, List<String> command, String how) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError(how + " did not finish in 120 s");
        }
        return new Result(process.exitValue(), output.replace("\r\n", "\n"), how);
    }

    private static String find(String name, String gitFallback) {
        String found = findOrNull(name, gitFallback);
        if (found == null) {
            throw new AssertionError(name + " was not found on the PATH or in Git for Windows");
        }
        return found;
    }

    private static String findOrNull(String name, String fallback) {
        List<String> candidates = new ArrayList<>();
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(java.io.File.pathSeparator)) {
                candidates.add(Path.of(dir).resolve(name + ".exe").toString());
                candidates.add(Path.of(dir).resolve(name).toString());
            }
        }
        if (fallback != null) {
            candidates.add(fallback);
        }
        for (String candidate : candidates) {
            try {
                if (Files.isRegularFile(Path.of(candidate))) {
                    return candidate;
                }
            } catch (RuntimeException ignored) {
                // an invalid PATH entry
            }
        }
        return null;
    }
}
