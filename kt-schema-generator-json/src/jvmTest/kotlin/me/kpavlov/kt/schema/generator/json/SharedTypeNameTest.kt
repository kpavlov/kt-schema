package me.kpavlov.kt.schema.generator.json

import com.fasterxml.jackson.annotation.JsonTypeName
import io.kotest.assertions.json.shouldEqualJson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import me.kpavlov.kt.schema.generator.core.SchemaGeneratorService
import me.kpavlov.kt.schema.json.JsonSchema
import me.kpavlov.kt.schema.json.encodeToString
import kotlin.reflect.KClass
import kotlin.test.Test

class SharedTypeNameTest {
    @JsonTypeName("Shared")
    data class TextValue(
        val text: String,
    )

    @JsonTypeName("Shared")
    data class CountValue(
        val count: Int,
    )

    data class Payload(
        val textValue: TextValue,
        val countValue: CountValue,
    )

    data class ReversedPayload(
        val countValue: CountValue,
        val textValue: TextValue,
    )

    sealed interface ResultA {
        @JsonTypeName("Success")
        data class Success(
            val value: String,
        ) : ResultA
    }

    sealed interface ResultB {
        @JsonTypeName("Success")
        data class Success(
            val data: Int,
        ) : ResultB
    }

    data class Results(
        val a: ResultA,
        val b: ResultB,
    )

    sealed interface Ambiguous {
        @JsonTypeName("Same")
        data class B(
            val x: String,
        ) : Ambiguous

        @JsonTypeName("Same")
        data class C(
            val y: Int,
        ) : Ambiguous
    }

    @JsonTypeName("me.kpavlov.kt.schema.generator.json.SharedTypeNameTest.Base.Sub")
    data class Aaa(
        val x: Int,
    )

    sealed interface Base {
        data class Sub(
            val y: String,
        ) : Base
    }

    data class HolderA(
        val other: Aaa,
        val base: Base,
    )

    @JsonTypeName("Node")
    data class TreeNode(
        val children: List<TreeNode>,
    )

    private val generator =
        requireNotNull(SchemaGeneratorService.getGenerator(KClass::class, JsonSchema::class))

    private val pkg = "me.kpavlov.kt.schema.generator.json.SharedTypeNameTest"

    @Test
    fun `should number classes that share a name override`() {
        // Act
        val schema = generator.generateSchema(Payload::class).encodeToString()

        // Assert
        schema shouldEqualJson
            // language=json
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "$$pkg.Payload",
              "type": "object",
              "properties": {
                "textValue": { "$ref": "#/$defs/Shared_2" },
                "countValue": { "$ref": "#/$defs/Shared" }
              },
              "required": ["textValue", "countValue"],
              "additionalProperties": false,
              "$defs": {
                "Shared_2": {
                  "type": "object",
                  "properties": { "text": { "type": "string" } },
                  "required": ["text"],
                  "additionalProperties": false
                },
                "Shared": {
                  "type": "object",
                  "properties": { "count": { "type": "integer" } },
                  "required": ["count"],
                  "additionalProperties": false
                }
              }
            }
            """.trimIndent()
    }

    @Test
    fun `should number the same classes the same way regardless of property order`() {
        // Act
        val schema = generator.generateSchema(ReversedPayload::class).encodeToString()

        // Assert
        schema shouldEqualJson
            // language=json
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "$$pkg.ReversedPayload",
              "type": "object",
              "properties": {
                "countValue": { "$ref": "#/$defs/Shared" },
                "textValue": { "$ref": "#/$defs/Shared_2" }
              },
              "required": ["countValue", "textValue"],
              "additionalProperties": false,
              "$defs": {
                "Shared": {
                  "type": "object",
                  "properties": { "count": { "type": "integer" } },
                  "required": ["count"],
                  "additionalProperties": false
                },
                "Shared_2": {
                  "type": "object",
                  "properties": { "text": { "type": "string" } },
                  "required": ["text"],
                  "additionalProperties": false
                }
              }
            }
            """.trimIndent()
    }

    @Test
    fun `should qualify subtypes of different hierarchies sharing a name override by their parent`() {
        // Act
        val schema = generator.generateSchema(Results::class).encodeToString()

        // Assert
        schema shouldEqualJson
            // language=json
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "$$pkg.Results",
              "type": "object",
              "properties": {
                "a": { "$ref": "#/$defs/$$pkg.ResultA" },
                "b": { "$ref": "#/$defs/$$pkg.ResultB" }
              },
              "required": ["a", "b"],
              "additionalProperties": false,
              "$defs": {
                "$$pkg.ResultA": { "oneOf": [ { "$ref": "#/$defs/ResultA.Success" } ] },
                "ResultA.Success": {
                  "type": "object",
                  "properties": {
                    "type": { "type": "string", "const": "Success" },
                    "value": { "type": "string" }
                  },
                  "required": ["type", "value"],
                  "additionalProperties": false
                },
                "$$pkg.ResultB": { "oneOf": [ { "$ref": "#/$defs/ResultB.Success" } ] },
                "ResultB.Success": {
                  "type": "object",
                  "properties": {
                    "type": { "type": "string", "const": "Success" },
                    "data": { "type": "integer" }
                  },
                  "required": ["type", "data"],
                  "additionalProperties": false
                }
              }
            }
            """.trimIndent()
    }

    @Test
    fun `should fail when two subtypes of one sealed type share a discriminator value`() {
        val error = shouldThrow<IllegalStateException> { generator.generateSchema(Ambiguous::class) }

        error.message shouldStartWith
            "Type name 'Same' is used by multiple declarations: $pkg.Ambiguous.B, $pkg.Ambiguous.C."
    }

    @Test
    fun `should fail instead of numbering an unannotated subtype whose name another type claims`() {
        val error = shouldThrow<IllegalStateException> { generator.generateSchema(HolderA::class) }

        error.message shouldBe
            "Type name '$pkg.Base.Sub' is used by multiple declarations: $pkg.Aaa, $pkg.Base.Sub. " +
            "Give them distinct @JsonTypeName/@SerialName values or distinct candidates in the naming strategy."
    }

    @Test
    fun `should resolve every ref of a recursive type with a name override`() {
        val schema = generator.generateSchema(TreeNode::class).encodeToString()

        schema shouldEqualJson
            // language=json
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "Node",
              "type": "object",
              "properties": {
                "children": { "type": "array", "items": { "$ref": "#/$defs/Node" } }
              },
              "required": ["children"],
              "additionalProperties": false,
              "$defs": {
                "Node": {
                  "type": "object",
                  "properties": {
                    "children": { "type": "array", "items": { "$ref": "#/$defs/Node" } }
                  },
                  "required": ["children"],
                  "additionalProperties": false
                }
              }
            }
            """.trimIndent()
    }
}
