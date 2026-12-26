// Security floors for AGP's build classpath. Keep these out of the app's runtime dependencies.
buildscript {
    dependencies {
        constraints {
            classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
            classpath("com.google.guava:guava:33.8.0-jre")
            classpath("org.apache.commons:commons-lang3:3.18.0")
            classpath("org.bitbucket.b_c:jose4j:0.9.6")
            classpath("org.jdom:jdom2:2.0.6.1")
            for (module in listOf("bcprov", "bcpkix", "bcutil")) {
                classpath("org.bouncycastle:$module-jdk18on:1.87")
            }
        }
    }
}
plugins { id("com.android.application") version "9.5.3" apply false }

// Keep formatting tools isolated from both the Android plugin and the shipped APK.
val ktlint by configurations.creating
dependencies {
    ktlint("com.pinterest.ktlint:ktlint-cli:1.7.1:all") { isTransitive = false }
}
for (mode in listOf("Check", "Format")) {
    tasks.register<JavaExec>("ktlint$mode") {
        group = "verification"
        classpath = ktlint
        mainClass.set("com.pinterest.ktlint.Main")
        if (mode == "Format") args("-F")
        args("app/src/**/*.kt", "!**/contract/ContractGenerated.kt")
    }
}
