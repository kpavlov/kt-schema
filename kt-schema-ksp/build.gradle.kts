plugins {
    id("dokka-convention")
    id("kotlin-jvm-convention")
    id("publishing-convention")
}

dokka {
    dokkaSourceSets.configureEach {
    }
}

kotlin {
    compilerOptions {
        optIn.set(
            listOf(
                "me.kpavlov.kt.schema.generator.core.InternalSchemaGeneratorApi",
            ),
        )
    }

    dependencies {
        implementation(project(":kt-schema-generator-json"))
        implementation(libs.ksp.api)
        // KSP runs this processor in an isolated worker with no consumer-provided logging
        // binding, so kotlin-logging (pulled in transitively) needs one bundled here.
        runtimeOnly(libs.slf4j.simple)

        testImplementation(libs.junit.jupiter.params)
        testImplementation(libs.kotest.assertions.core)
        testImplementation(libs.kotest.assertions.json)
        testImplementation(libs.kotlin.test)
        testImplementation(libs.mockk)
    }
}
