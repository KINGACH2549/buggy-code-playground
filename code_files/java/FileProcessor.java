import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.stream.*;
import java.util.zip.*;

/**
 * File processing utilities: reading, writing, searching, checksums,
 * CSV parsing, directory walking, compression, and line transformations.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [parseCSV | ~line 164]:
 *   Data rows use split(",") with no limit argument (default limit=0), which
 *   silently drops trailing empty fields. Header row uses split(",", -1) which
 *   preserves them. Rows with trailing empty columns get fewer fields than
 *   headers, causing the last column to always be padded with "" even when data
 *   is present but empty-string in the source.
 *   INTER-CONNECTED → StudentManagement.java BUG #1: Enrollment.getGradePoints
 *   is unweighted; if student data is loaded from CSV, credit values parsed with
 *   the wrong split() produce wrong credit counts in addition to unweighted GPA.
 *
 * BUG #2 [unzip | ~line 197]:
 *   targetDir is not normalized before the path-traversal check. A zip entry
 *   like "../../etc/passwd" resolves to a path that starts with the un-normalized
 *   targetDir prefix by accident on some JVMs, bypassing the security check.
 */
public class FileProcessor {

    // -----------------------------------------------------------------------
    // File metadata
    // -----------------------------------------------------------------------

    public record FileInfo(Path path, long sizeBytes, Instant lastModified, boolean isDirectory) {
        public String prettySize() {
            if (sizeBytes < 1024) return sizeBytes + " B";
            if (sizeBytes < 1024 * 1024) return String.format("%.1f KB", sizeBytes / 1024.0);
            if (sizeBytes < 1024 * 1024 * 1024) return String.format("%.1f MB", sizeBytes / (1024.0 * 1024));
            return String.format("%.1f GB", sizeBytes / (1024.0 * 1024 * 1024));
        }

        @Override
        public String toString() {
            return String.format("%-50s %8s  %s  %s",
                    path.getFileName(), prettySize(), lastModified,
                    isDirectory ? "[DIR]" : "[FILE]");
        }
    }

    public static FileInfo inspect(Path path) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
        return new FileInfo(path, attrs.size(), attrs.lastModifiedTime().toInstant(), attrs.isDirectory());
    }

    // -----------------------------------------------------------------------
    // Text reading / writing
    // -----------------------------------------------------------------------

    public static List<String> readLines(Path path) throws IOException {
        return Files.readAllLines(path, StandardCharsets.UTF_8);
    }

    public static String readText(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    public static void writeText(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    public static void appendLine(Path path, String line) throws IOException {
        Files.writeString(path, line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    // -----------------------------------------------------------------------
    // Line transformations
    // -----------------------------------------------------------------------

    public static void transformLines(Path input, Path output,
                                       java.util.function.Function<String, String> transformer) throws IOException {
        List<String> lines = readLines(input);
        List<String> transformed = lines.stream().map(transformer).collect(Collectors.toList());
        Files.write(output, transformed, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    public static void removeBlankLines(Path input, Path output) throws IOException {
        transformLines(input, output, line -> null);  // filtered below
        List<String> lines = readLines(input).stream()
                .filter(l -> !l.isBlank()).collect(Collectors.toList());
        Files.write(output, lines, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    public static void numberLines(Path input, Path output) throws IOException {
        List<String> lines = readLines(input);
        List<String> numbered = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            numbered.add(String.format("%4d  %s", i + 1, lines.get(i)));
        }
        Files.write(output, numbered, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    // -----------------------------------------------------------------------
    // Search
    // -----------------------------------------------------------------------

    public record SearchResult(Path file, int lineNumber, String line) {
        @Override
        public String toString() {
            return String.format("%s:%d: %s", file, lineNumber, line.strip());
        }
    }

    public static List<SearchResult> grep(Path root, String pattern, String fileGlob) throws IOException {
        List<SearchResult> results = new ArrayList<>();
        PathMatcher matcher = root.getFileSystem().getPathMatcher("glob:" + fileGlob);
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> files = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> matcher.matches(p.getFileName()))
                    .collect(Collectors.toList());
            for (Path file : files) {
                List<String> lines = readLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).contains(pattern)) {
                        results.add(new SearchResult(file, i + 1, lines.get(i)));
                    }
                }
            }
        }
        return results;
    }

    // -----------------------------------------------------------------------
    // Checksum
    // -----------------------------------------------------------------------

    public static String md5(Path path) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        try (InputStream is = Files.newInputStream(path)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    public static String sha256(Path path) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream is = Files.newInputStream(path)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    // -----------------------------------------------------------------------
    // CSV parser
    // -----------------------------------------------------------------------

    public static List<Map<String, String>> parseCSV(Path path) throws IOException {
        List<String> lines = readLines(path);
        if (lines.isEmpty()) return Collections.emptyList();
        String[] headers = lines.get(0).split(",", -1);
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] cols = lines.get(i).split(","); // BUG #1: missing -1 limit; trailing empty fields are silently dropped, misaligning columns vs headers
            Map<String, String> row = new LinkedHashMap<>();
            for (int j = 0; j < headers.length; j++) {
                row.put(headers[j].trim(), j < cols.length ? cols[j].trim() : "");
            }
            rows.add(row);
        }
        return rows;
    }

    public static void writeCSV(Path path, List<Map<String, String>> rows) throws IOException {
        if (rows.isEmpty()) return;
        List<String> keys = new ArrayList<>(rows.get(0).keySet());
        List<String> lines = new ArrayList<>();
        lines.add(String.join(",", keys));
        for (Map<String, String> row : rows) {
            lines.add(keys.stream().map(k -> row.getOrDefault(k, "")).collect(Collectors.joining(",")));
        }
        Files.write(path, lines, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    // -----------------------------------------------------------------------
    // Compression
    // -----------------------------------------------------------------------

    public static void zipDirectory(Path source, Path zipOut) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(
                new BufferedOutputStream(Files.newOutputStream(zipOut)))) {
            try (Stream<Path> walk = Files.walk(source)) {
                walk.filter(Files::isRegularFile).forEach(file -> {
                    try {
                        ZipEntry entry = new ZipEntry(source.relativize(file).toString());
                        zos.putNextEntry(entry);
                        Files.copy(file, zos);
                        zos.closeEntry();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
            }
        }
    }

    public static void unzip(Path zipFile, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);
        // BUG #2: targetDir is not normalized; outPath.startsWith(targetDir) may pass for crafted paths like "../../etc"
        try (ZipInputStream zis = new ZipInputStream(
                new BufferedInputStream(Files.newInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                Path outPath = targetDir.resolve(entry.getName()).normalize();
                if (!outPath.startsWith(targetDir)) {  // BUG #2: should be targetDir.normalize() on right side
                    throw new IOException("Zip entry escapes target directory: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(outPath);
                } else {
                    Files.createDirectories(outPath.getParent());
                    Files.copy(zis, outPath, StandardCopyOption.REPLACE_EXISTING);
                }
                zis.closeEntry();
            }
        }
    }

    // -----------------------------------------------------------------------
    // Directory walker
    // -----------------------------------------------------------------------

    public static List<FileInfo> walk(Path root, int maxDepth) throws IOException {
        List<FileInfo> results = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root, maxDepth)) {
            stream.forEach(p -> {
                try { results.add(inspect(p)); } catch (IOException ignored) {}
            });
        }
        return results;
    }

    public static Map<String, Long> extensionStats(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .collect(Collectors.groupingBy(
                            p -> {
                                String name = p.getFileName().toString();
                                int dot = name.lastIndexOf('.');
                                return dot >= 0 ? name.substring(dot) : "(none)";
                            },
                            Collectors.counting()
                    ));
        }
    }

    // -----------------------------------------------------------------------
    // Main
    // -----------------------------------------------------------------------

    public static void main(String[] args) throws Exception {
        Path tmpDir = Files.createTempDirectory("fp_demo");
        Path sampleFile = tmpDir.resolve("sample.txt");

        writeText(sampleFile, String.join(System.lineSeparator(),
                "Alice,30,Engineer",
                "Bob,25,Designer",
                "Charlie,35,Manager",
                "",
                "Diana,28,Developer"
        ));

        System.out.println("=== File Info ===");
        System.out.println(inspect(sampleFile));

        System.out.println("\n=== Lines ===");
        readLines(sampleFile).forEach(System.out::println);

        System.out.println("\n=== Numbered ===");
        Path numbered = tmpDir.resolve("numbered.txt");
        numberLines(sampleFile, numbered);
        readLines(numbered).forEach(System.out::println);

        System.out.println("\n=== MD5 ===");
        System.out.println(md5(sampleFile));

        System.out.println("\n=== Extension Stats ===");
        extensionStats(tmpDir).forEach((ext, count) ->
                System.out.printf("  %-10s %d%n", ext, count));

        System.out.println("\nAll done. Temp dir: " + tmpDir);
    }
}
