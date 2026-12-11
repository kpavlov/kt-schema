package me.kpavlov.kt.schema.ksp

import io.kotest.matchers.shouldBe
import me.kpavlov.kt.schema.ksp.SourceCodeGeneratorHelpers.escapeForKotlinString
import kotlin.test.Test

class SourceCodeGeneratorHelpersTest {
    private val tripleQuote = "\"".repeat(3)

    @Test
    fun `should escape dollar sign in raw string literal`() {
        val literal = "price: \$id".escapeForKotlinString()

        literal shouldBe tripleQuote + $$"price: ${'$'}id" + tripleQuote
    }

    @Test
    fun `should break triple quotes in raw string literal`() {
        val literal = "a${tripleQuote}b".escapeForKotlinString()

        literal shouldBe tripleQuote + "a\"\"" + $$"${'\"'}b" + tripleQuote
    }
}
