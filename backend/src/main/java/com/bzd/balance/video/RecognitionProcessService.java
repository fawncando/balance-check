package com.bzd.balance.video;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.bzd.balance.common.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;

@Service
public class RecognitionProcessService {

    private static final Logger log = LoggerFactory.getLogger(RecognitionProcessService.class);

    private final ObjectMapper objectMapper;
    private final String configuredPython;
    private final String configuredScript;
    private final String configuredFfmpeg;
    private final long timeoutSeconds;

    public RecognitionProcessService(
            ObjectMapper objectMapper,
            @Value("${app.recognition.python-command:../analysis/.venv/Scripts/python.exe}")
            String configuredPython,
            @Value("${app.recognition.script-path:../analysis/analyze_video.py}")
            String configuredScript,
            @Value("${app.recognition.ffmpeg-command:ffmpeg}")
            String configuredFfmpeg,
            @Value("${app.recognition.timeout-seconds:600}")
            long timeoutSeconds) {
        this.objectMapper = objectMapper;
        this.configuredPython = configuredPython;
        this.configuredScript = configuredScript;
        this.configuredFfmpeg = configuredFfmpeg;
        this.timeoutSeconds = timeoutSeconds;
    }

    public RecognitionResult run(Path videoPath, String profile,
                                 List<BigDecimal> nominals) {
        Path resultFile = null;
        Path logFile = null;
        try {
            Path tempRoot = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath();
            Files.createDirectories(tempRoot);
            String runId = UUID.randomUUID().toString().replace("-", "");
            resultFile = tempRoot.resolve("balance-recognition-" + runId + ".json");
            logFile = Files.createTempFile(tempRoot, "balance-recognition-", ".log");
            List<String> command = new ArrayList<>();
            command.add(resolveExecutable(configuredPython));
            command.add(resolveScript().toString());
            command.add("--video");
            command.add(videoPath.toString());
            command.add("--profile");
            command.add(profile);
            command.add("--ffmpeg");
            command.add(resolveExecutable(configuredFfmpeg));
            command.add("--out");
            command.add(resultFile.toString());
            if (nominals != null && !nominals.isEmpty()) {
                command.add("--nominals");
                command.add(nominals.stream()
                        .map(BigDecimal::stripTrailingZeros)
                        .map(BigDecimal::toPlainString)
                        .collect(java.util.stream.Collectors.joining(",")));
            }

            ProcessBuilder builder = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(logFile.toFile());
            builder.environment().put("PYTHONIOENCODING", "utf-8");
            String analysisTempDir = System.getProperty("java.io.tmpdir");
            builder.environment().put("TMP", analysisTempDir);
            builder.environment().put("TEMP", analysisTempDir);
            builder.environment().put("TMPDIR", analysisTempDir);
            log.info("启动识别进程：profile={}，python={}，script={}，temp={}",
                    profile, resolveExecutable(configuredPython), resolveScript(), analysisTempDir);
            Process process = builder.start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new BizException(500, "视频识别超时");
            }
            if (process.exitValue() != 0) {
                log.error("识别进程失败：profile={}，视频={}，exit={}，日志尾部={}",
                        profile, videoPath, process.exitValue(), tail(logFile, 4000));
                throw new BizException(500, RecognitionMessages.PROCESS_FAILURE);
            }
            String json = Files.readString(resultFile);
            RecognitionResult result = objectMapper.readValue(json, RecognitionResult.class);
            int readingCount = result.getWeighings() == null ? 0 : result.getWeighings().size();
            log.info("识别结果：profile={}，称量次数={}，结果字节={}",
                    profile, readingCount, json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            return result;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BizException(500, "视频识别被中断");
        } catch (IOException ex) {
            log.error("启动识别进程失败：profile={}，视频={}", profile, videoPath, ex);
            throw new BizException(500, RecognitionMessages.START_FAILURE);
        } finally {
            deleteQuietly(resultFile);
            deleteQuietly(logFile);
        }
    }

    private Path resolveScript() {
        Path configured = Path.of(configuredScript);
        if (configured.isAbsolute() && Files.isRegularFile(configured)) {
            return configured.normalize();
        }
        Path workingDirectory = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        List<Path> candidates = List.of(
                workingDirectory.resolve(configured),
                workingDirectory.resolve("../analysis/analyze_video.py"),
                workingDirectory.resolve("analysis/analyze_video.py"));
        return candidates.stream()
                .map(path -> path.toAbsolutePath().normalize())
                .filter(Files::isRegularFile)
                .findFirst()
                .orElseThrow(() -> {
                    log.error("找不到视频识别脚本：{}", configuredScript);
                    return new BizException(500, RecognitionMessages.NOT_READY);
                });
    }

    private String resolveExecutable(String configured) {
        Path path = Path.of(configured);
        if (path.isAbsolute() && Files.isRegularFile(path)) {
            return path.normalize().toString();
        }
        if (!path.isAbsolute()) {
            Path relative = Path.of(System.getProperty("user.dir"))
                    .resolve(path)
                    .toAbsolutePath()
                    .normalize();
            if (Files.isRegularFile(relative)) {
                return relative.toString();
            }
        }
        return configured;
    }

    private String tail(Path file, int maxChars) {
        try {
            String text = Files.readString(file).strip();
            if (text.length() <= maxChars) {
                return text;
            }
            return text.substring(text.length() - maxChars);
        } catch (IOException ex) {
            return ex.getMessage();
        }
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Temporary files are best-effort cleanup.
        }
    }
}
