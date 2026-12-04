package herdline.build;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.file.Directory;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Exec;

/**
 * Builds the Rust JNI library (crates/herdline) with cargo-ndk into build/rustJniLibs.
 * It needs Zig 0.15.2 for libghostty-vt; see README.md.
 */
public class HerdlineRustPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        HerdlineRustExtension rust = project.getExtensions().create("herdlineRust", HerdlineRustExtension.class);
        Provider<String> cargoProfile = project.getProviders().gradleProperty("herdr.rustProfile").orElse("release");
        project.getTasks().register("buildRust", Exec.class, task -> {
            Directory root = project.getRootProject().getLayout().getProjectDirectory();
            Directory crates = root.dir("crates");
            Provider<Directory> out = project.getLayout().getBuildDirectory().dir("rustJniLibs");
            task.setWorkingDir(crates.dir("herdline").getAsFile());
            // Rust sources and manifests of every workspace crate, plus the host
            // scripts and extensions embedded by herdline-core's host_assets.rs.
            task.getInputs().files(project.fileTree(crates, tree -> {
                tree.include("**/src/**", "**/Cargo.toml");
            }));
            task.getInputs().dir(root.dir("host"));
            task.getInputs().file(root.file("Cargo.toml"));
            task.getInputs().file(root.file("Cargo.lock"));
            task.getOutputs().dir(out);
            Properties local = new Properties();
            File localFile = project.getRootProject().file("local.properties");
            if (localFile.exists()) {
                try (InputStream in = new FileInputStream(localFile)) {
                    local.load(in);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            String sdk = local.getProperty("sdk.dir", System.getenv("ANDROID_HOME"));
            if (System.getenv("ANDROID_NDK_HOME") == null && sdk != null) {
                task.environment("ANDROID_NDK_HOME", sdk + "/ndk/" + rust.getNdkVersion().get());
            }
            String zig = local.getProperty("zig.dir");
            if (zig != null) {
                task.environment("PATH", zig + ":" + System.getenv("PATH"));
            }
            List<String> command = new ArrayList<>(List.of(
                    "cargo", "ndk", "-t", "arm64-v8a", "-t", "x86_64", "-P", "29",
                    "-o", out.get().getAsFile().getPath(), "build", "--locked"));
            if (cargoProfile.get().equals("release")) {
                command.add("--release");
            }
            task.commandLine(command);
        });
    }
}
