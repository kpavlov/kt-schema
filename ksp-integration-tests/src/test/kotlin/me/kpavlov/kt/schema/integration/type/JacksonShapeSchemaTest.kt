package me.kpavlov.kt.schema.integration.type

import io.kotest.assertions.json.shouldEqualJson
import kotlin.test.Test

/**
 * Tests for Jackson @JsonTypeName polymorphic subtype naming.
 */
class JacksonShapeSchemaTest {
    @Test
    fun `@JsonTypeName overrides subtype names in defs and discriminator`() {
        val schema = JacksonShape::class.jsonSchemaString

        // language=json
        schema shouldEqualJson
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "me.kpavlov.kt.schema.integration.type.JacksonShape",
              "description": "A shape described with Jackson @JsonTypeName annotations.",
              "type": "object",
              "oneOf": [
                {
                  "$ref": "#/$defs/circle"
                },
                {
                  "$ref": "#/$defs/square"
                }
              ],
              "$defs": {
                "circle": {
                  "type": "object",
                  "properties": {
                    "type": {
                      "type": "string",
                      "const": "circle"
                    },
                    "radius": {
                      "type": "number"
                    }
                  },
                  "required": [
                    "type",
                    "radius"
                  ],
                  "additionalProperties": false
                },
                "square": {
                  "type": "object",
                  "properties": {
                    "type": {
                      "type": "string",
                      "const": "square"
                    },
                    "side": {
                      "type": "number"
                    }
                  },
                  "required": [
                    "type",
                    "side"
                  ],
                  "additionalProperties": false
                }
              }
            }
            """.trimIndent()
    }

    @Test
    fun `subtypes sharing a @JsonTypeName keep it as discriminator and are qualified by parent in defs`() {
        val schema = JacksonResults::class.jsonSchemaString

        // language=json
        schema shouldEqualJson
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "me.kpavlov.kt.schema.integration.type.JacksonResults",
              "type": "object",
              "properties": {
                "a": { "$ref": "#/$defs/me.kpavlov.kt.schema.integration.type.JacksonResultA" },
                "b": { "$ref": "#/$defs/me.kpavlov.kt.schema.integration.type.JacksonResultB" }
              },
              "required": ["a", "b"],
              "additionalProperties": false,
              "$defs": {
                "me.kpavlov.kt.schema.integration.type.JacksonResultA": {
                  "oneOf": [ { "$ref": "#/$defs/JacksonResultA.Success" } ]
                },
                "JacksonResultA.Success": {
                  "type": "object",
                  "properties": {
                    "type": { "type": "string", "const": "Success" },
                    "value": { "type": "string" }
                  },
                  "required": ["type", "value"],
                  "additionalProperties": false
                },
                "me.kpavlov.kt.schema.integration.type.JacksonResultB": {
                  "oneOf": [ { "$ref": "#/$defs/JacksonResultB.Success" } ]
                },
                "JacksonResultB.Success": {
                  "type": "object",
                  "properties": {
                    "type": { "type": "string", "const": "Success" },
                    "code": { "type": "integer" }
                  },
                  "required": ["type", "code"],
                  "additionalProperties": false
                }
              }
            }
            """.trimIndent()

        JacksonResults::class.jsonSchema.toString() shouldEqualJson schema
    }
}
