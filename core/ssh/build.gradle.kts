plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:setup"))
    api(libs.sshj)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.bcprov)
    implementation(libs.bcpkix)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mina.sshd.core)
    testImplementation(libs.mina.sshd.sftp)
    testRuntimeOnly(libs.slf4j.nop)
}
