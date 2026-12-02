plugins {
    `java-gradle-plugin`
}

gradlePlugin {
    plugins {
        register("herdlineRust") {
            id = "herdline.rust"
            implementationClass = "herdline.build.HerdlineRustPlugin"
        }
    }
}
