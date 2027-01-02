package com.jigsaw.solver.cli.desktop;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.benjaminwan.ocrlibrary.Point;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import io.github.mymonstercat.Model;
import io.github.mymonstercat.ocr.InferenceEngine;
import io.github.mymonstercat.ocr.config.HardwareConfig;
import io.github.mymonstercat.ocr.config.ParamConfig;

/** Runs native OCR in a bounded child process so load failures cannot abort annotation. */
public final class BoxPieceCountReader {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NUMBER = "([1-9][0-9]{0,4}|[1-9][0-9]{0,1},[0-9]{3})";
    private static final Pattern COUNT = Pattern.compile("^" + NUMBER + "$");
    private static final Pattern LABEL = Pattern.compile("\\b(?:PIECES|PCS|TEILE|PIEZAS|PEZZI)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern COMBINED = Pattern.compile(
            "(?<![\\p{L}0-9,])" + NUMBER + "\\s*(?:PIECES|PCS|TEILE|PIEZAS|PEZZI)\\b",
            Pattern.CASE_INSENSITIVE);

    private BoxPieceCountReader() {
    }

    static Suggestion read(byte[] png) throws IOException {
        Path directory = Files.createTempDirectory("jigsaw-box-ocr-");
        Path input = directory.resolve("box.png");
        Path result = directory.resolve("result.json");
        Process process = null;
        try {
            Files.write(input, png);
            Path java = Path.of(System.getProperty("java.home"), "bin",
                    System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
            process = new ProcessBuilder(java.toString(), "-cp",
                    System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                    BoxPieceCountReader.class.getName(), input.toString(), result.toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(25, TimeUnit.SECONDS)) {
                throw new IOException("Box OCR timed out; enter the count manually or choose unknown.");
            }
            if (process.exitValue() != 0 || !Files.isRegularFile(result)) {
                throw new IOException("Box OCR is unavailable or failed; enter the count manually or choose unknown.");
            }
            if (Files.size(result) > 128_000) {
                throw new IOException("Box OCR returned too much data; enter the count manually.");
            }
            return JSON.readValue(result.toFile(), Suggestion.class);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Box OCR was interrupted.", exception);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly().onExit().join();
            }
            Files.deleteIfExists(input);
            Files.deleteIfExists(directory.resolve("variant.png"));
            Files.deleteIfExists(result);
            Files.delete(directory);
        }
    }

    static Suggestion suggest(List<Word> words) {
        Map<Integer, Double> candidates = new HashMap<>();
        for (Word word : words) {
            if (!Double.isFinite(word.confidence()) || word.confidence() < 0.75) {
                continue;
            }
            var combined = COMBINED.matcher(word.text());
            while (combined.find()) {
                add(candidates, combined.group(1), word.confidence());
            }
            var number = COUNT.matcher(word.text().trim());
            if (!number.matches()) {
                continue;
            }
            for (Word label : words) {
                if (label.confidence() >= 0.75 && LABEL.matcher(label.text()).find()
                        && nearby(word, label)) {
                    add(candidates, number.group(1), Math.min(word.confidence(), label.confidence()));
                }
            }
        }
        if (candidates.size() != 1) {
            return new Suggestion(null, 0, candidates.isEmpty()
                    ? "No reliable count label was read from the box."
                    : "Conflicting counts were read from the box.", !candidates.isEmpty());
        }
        var candidate = candidates.entrySet().iterator().next();
        return new Suggestion(candidate.getKey(), candidate.getValue(),
                "Unverified advertised count read from the box by RapidOCR.");
    }

    private static void add(Map<Integer, Double> candidates, String text, double confidence) {
        int count = Integer.parseInt(text.replace(",", ""));
        if (count > 0 && count <= 99999) {
            candidates.merge(count, confidence, Math::max);
        }
    }

    private static boolean nearby(Word number, Word label) {
        double dx = Math.max(0, Math.max(number.x() - label.x() - label.width(),
                label.x() - number.x() - number.width()));
        double dy = Math.max(0, Math.max(number.y() - label.y() - label.height(),
                label.y() - number.y() - number.height()));
        return Math.hypot(dx, dy) <= 2 * Math.max(number.height(), label.height());
    }

    record Word(String text, double confidence, int x, int y, int width, int height) {
    }

    record Suggestion(Integer count, double confidence, String message, boolean conflicting) {
        Suggestion(Integer count, double confidence, String message) {
            this(count, confidence, message, false);
        }
    }

    /** Child-process entry point; native failures are reported by its exit status. */
    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Expected box image and OCR result paths.");
        }
        OpenCvImages.loadRuntime();
        var engine = InferenceEngine.getInstance(Model.ONNX_PPOCR_V3, new HardwareConfig(2, -1));
        var config = ParamConfig.getDefaultConfig();
        Suggestion suggestion = suggest(recognize(engine, args[0], config));
        if (suggestion.count() == null && !suggestion.conflicting()) {
            Mat image = OpenCvImages.readColor(Path.of(args[0]));
            Mat scaled = new Mat();
            Mat rotated = new Mat();
            Path variant = Path.of(args[0]).resolveSibling("variant.png");
            Map<Integer, Double> candidates = new HashMap<>();
            try {
                double scale = Math.min(4, Math.max(1, 960.0 / Math.max(image.cols(), image.rows())));
                Imgproc.resize(image, scaled, new Size(Math.round(image.cols() * scale),
                        Math.round(image.rows() * scale)), 0, 0, Imgproc.INTER_CUBIC);
                for (int rotation = 0; rotation < 4; rotation++) {
                    if (rotation == 0) {
                        scaled.copyTo(rotated);
                    } else {
                        Core.rotate(scaled, rotated, rotation == 1
                                ? Core.ROTATE_90_CLOCKWISE
                                : rotation == 2 ? Core.ROTATE_180 : Core.ROTATE_90_COUNTERCLOCKWISE);
                    }
                    OpenCvImages.writeImage(variant, rotated);
                    Suggestion attempt = suggest(recognize(engine, variant.toString(), config));
                    if (attempt.conflicting()) {
                        candidates.clear();
                        suggestion = attempt;
                        break;
                    }
                    if (attempt.count() != null) {
                        candidates.merge(attempt.count(), attempt.confidence(), Math::max);
                    }
                }
                if (candidates.size() == 1) {
                    var candidate = candidates.entrySet().iterator().next();
                    suggestion = new Suggestion(candidate.getKey(), candidate.getValue(),
                            "Unverified advertised count read from the box by RapidOCR.");
                } else if (candidates.size() > 1) {
                    suggestion = new Suggestion(null, 0, "Conflicting counts were read from the box.", true);
                }
            } finally {
                image.release();
                scaled.release();
                rotated.release();
                Files.deleteIfExists(variant);
            }
        }
        JSON.writeValue(Path.of(args[1]).toFile(), suggestion);
    }

    private static List<Word> recognize(InferenceEngine engine, String image, ParamConfig config) {
        List<Word> words = new ArrayList<>();
        var result = engine.runOcr(image, config);
        for (var block : result.getTextBlocks()) {
            if (words.size() >= 200 || block.getText().length() > 160 || block.getBoxPoint().isEmpty()) {
                continue;
            }
            int x = block.getBoxPoint().stream().mapToInt(Point::getX).min().orElseThrow();
            int y = block.getBoxPoint().stream().mapToInt(Point::getY).min().orElseThrow();
            int right = block.getBoxPoint().stream().mapToInt(Point::getX).max().orElseThrow();
            int bottom = block.getBoxPoint().stream().mapToInt(Point::getY).max().orElseThrow();
            double confidence = 0;
            for (float score : block.getCharScores()) {
                confidence += score / block.getCharScores().length;
            }
            words.add(new Word(block.getText(), confidence, x, y, right - x, bottom - y));
        }
        return words;
    }
}
