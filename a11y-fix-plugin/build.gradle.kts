plugins {
    `kotlin-dsl`
}

gradlePlugin {
    plugins {
        create("a11yFix") {
            id = "com.openvm.a11y-fix"
            implementationClass = "com.openvm.build.A11yFixPlugin"
        }
    }
}

dependencies {
    compileOnly("com.android.tools.build:gradle:9.3.0")
    implementation("org.ow2.asm:asm:9.11.1")
    implementation("org.ow2.asm:asm-commons:9.11.1")
}
