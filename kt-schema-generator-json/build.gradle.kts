plugins {
    kotlin("plugin.serialization")
    id("dokka-convention")
    id("kotlin-multiplatform-convention")
    id("publishing-convention")
}

dokka {
    dokkaSourceSets.configureEach {
    }
}

kotlin {

    sourceSets {
        commonMain {
            dependencies {
                api(libs.kotlinx.serialization.json)
                api(project(":kt-schema-annotations"))
                api(project(":kt-schema-generator-core"))
                api(project(":kt-schema-json"))
            }
        }

        commonTest {
            dependencies {
                implementation(libs.kotest.assertions.core)
                implementation(libs.kotest.assertions.json)
                implementation(libs.kotlin.test)
            }
        }
        jvmTest {
            dependencies {
                implementation(libs.junit.pioneer)
                implementation(libs.junit.jupiter.params)
                implementation(libs.mockk)
                implementation(libs.networknt.json.schema.validator)
                implementation(project(":test-fixtures"))
                implementation(dependencies.platform(libs.jackson.bom))
                implementation(libs.jackson.annotations)
                runtimeOnly(libs.slf4j.simple)
            }
        }
    }

    compilerOptions {
        optIn.set(
            listOf(
                "kotlinx.serialization.ExperimentalSerializationApi",
                "me.kpavlov.kt.schema.generator.core.InternalSchemaGeneratorApi",
            ),
        )
    }
}
