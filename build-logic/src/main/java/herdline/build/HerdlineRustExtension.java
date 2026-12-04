package herdline.build;

import org.gradle.api.provider.Property;

public interface HerdlineRustExtension {
    /** The NDK version cargo-ndk uses when ANDROID_NDK_HOME is not set. */
    Property<String> getNdkVersion();
}
