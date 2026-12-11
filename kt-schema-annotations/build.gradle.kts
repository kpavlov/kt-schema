plugins {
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

        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotest.assertions.core)
            }
        }

        jvmTest {
            dependencies {
                implementation(kotlin("reflect"))
            }
        }
    }
}
