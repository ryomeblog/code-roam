plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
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

    // 結合テスト用 SSH サーバー（他の core モジュールのテストからも使う）
    testFixturesApi(libs.mina.sshd.core)
    testFixturesApi(libs.mina.sshd.sftp)
    testFixturesApi(libs.bcprov)
    testFixturesApi(project(":core:setup"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.slf4j.nop)
}
