@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json

import io.kotest.assertions.json.shouldEqualJson
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import kotlin.test.Test

class SerialNameReflectionTest {
    private val pkg = "me.kpavlov.kt.schema.generator.json.SerialNameReflectionTest"

    //region Test models

    @Serializable
    @SerialName("PersonRecord")
    data class PersonWithRenamedProperties(
        val id: Int,
        @property:SerialName("user_name") val userName: String,
        @property:SerialName("email_address") val emailAddress: String = "n/a",
    )

    @Serializable
    @SerialName("Priority")
    @Suppress("unused")
    enum class PriorityWithRenamedEntries {
        @SerialName("p0_critical")
        CRITICAL,

        @SerialName("p1_high")
        HIGH,

        @SerialName("p2_low")
        LOW,
    }

    @Serializable
    @SerialName("TaskWithPriority")
    data class TaskWithPriority(
        val title: String,
        val priority: PriorityWithRenamedEntries,
    )

    @Serializable
    sealed interface Shape {
        @Serializable
        @SerialName("item")
        data class Item(
            val radius: Double,
        ) : Shape
    }

    @Serializable
    sealed interface Event {
        @Serializable
        @SerialName("item")
        data class Item(
            val name: String,
            val count: Int,
        ) : Event
    }

    @Serializable
    data class SubtypeClashHolder(
        val shape: Shape,
        val event: Event,
    )

    //endregion

    private val generator = ReflectionClassJsonSchemaGenerator()

    @Test
    fun `@SerialName on properties produces custom keys in properties and required`() {
        val schema = generator.generateSchemaString(PersonWithRenamedProperties::class)

        schema shouldEqualJson
            // language=JSON
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "PersonRecord",
              "type": "object",
              "properties": {
                "id": { "type": "integer" },
                "user_name": { "type": "string" },
                "email_address": { "type": "string" }
              },
              "required": ["id", "user_name", "email_address"],
              "additionalProperties": false
            }
            """.trimIndent()
    }

    @Test
    fun `@SerialName on enum entries produces custom values in enum array`() {
        val schema = generator.generateSchemaString(PriorityWithRenamedEntries::class)

        schema shouldEqualJson
            // language=JSON
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "Priority",
              "type": "string",
              "enum": ["p0_critical", "p1_high", "p2_low"]
            }
            """.trimIndent()
    }

    @Test
    fun `@SerialName on enum class affects defs key and ref target`() {
        val schema = generator.generateSchemaString(TaskWithPriority::class)

        schema shouldEqualJson
            // language=JSON
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "TaskWithPriority",
              "type": "object",
              "properties": {
                "title": { "type": "string" },
                "priority": { "$ref": "#/$defs/Priority" }
              },
              "required": ["title", "priority"],
              "additionalProperties": false,
              "$defs": {
                "Priority": {
                  "type": "string",
                  "enum": ["p0_critical", "p1_high", "p2_low"]
                }
              }
            }
            """.trimIndent()
    }

    @Test
    fun `subtypes of different sealed types sharing a @SerialName are qualified by their parent`() {
        val schema = generator.generateSchemaString(SubtypeClashHolder::class)

        schema shouldEqualJson
            // language=JSON
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "$$pkg.SubtypeClashHolder",
              "type": "object",
              "properties": {
                "shape": { "$ref": "#/$defs/$$pkg.Shape" },
                "event": { "$ref": "#/$defs/$$pkg.Event" }
              },
              "required": ["shape", "event"],
              "additionalProperties": false,
              "$defs": {
                "$$pkg.Shape": { "oneOf": [ { "$ref": "#/$defs/Shape.item" } ] },
                "Shape.item": {
                  "type": "object",
                  "properties": {
                    "type": { "type": "string", "const": "item" },
                    "radius": { "type": "number" }
                  },
                  "required": ["type", "radius"],
                  "additionalProperties": false
                },
                "$$pkg.Event": { "oneOf": [ { "$ref": "#/$defs/Event.item" } ] },
                "Event.item": {
                  "type": "object",
                  "properties": {
                    "type": { "type": "string", "const": "item" },
                    "name": { "type": "string" },
                    "count": { "type": "integer" }
                  },
                  "required": ["type", "name", "count"],
                  "additionalProperties": false
                }
              }
            }
            """.trimIndent()
    }

    @Test
    fun `OpenAPI discriminator mapping keys stay the wire values and point at the qualified refs`() {
        val openApiGenerator =
            ReflectionClassJsonSchemaGenerator(
                json = Json { encodeDefaults = false },
                config = JsonSchemaConfig.OpenAPI,
            )

        val schema = openApiGenerator.generateSchemaString(SubtypeClashHolder::class)

        schema shouldEqualJson
            // language=JSON
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "$$pkg.SubtypeClashHolder",
              "type": "object",
              "properties": {
                "shape": { "$ref": "#/$defs/$$pkg.Shape" },
                "event": { "$ref": "#/$defs/$$pkg.Event" }
              },
              "required": ["shape", "event"],
              "additionalProperties": false,
              "$defs": {
                "$$pkg.Shape": {
                  "oneOf": [ { "$ref": "#/$defs/Shape.item" } ],
                  "discriminator": {
                    "propertyName": "type",
                    "mapping": { "item": "#/$defs/Shape.item" }
                  }
                },
                "Shape.item": {
                  "type": "object",
                  "properties": {
                    "type": { "type": "string", "const": "item" },
                    "radius": { "type": "number" }
                  },
                  "required": ["type", "radius"],
                  "additionalProperties": false
                },
                "$$pkg.Event": {
                  "oneOf": [ { "$ref": "#/$defs/Event.item" } ],
                  "discriminator": {
                    "propertyName": "type",
                    "mapping": { "item": "#/$defs/Event.item" }
                  }
                },
                "Event.item": {
                  "type": "object",
                  "properties": {
                    "type": { "type": "string", "const": "item" },
                    "name": { "type": "string" },
                    "count": { "type": "integer" }
                  },
                  "required": ["type", "name", "count"],
                  "additionalProperties": false
                }
              }
            }
            """.trimIndent()
    }

    @Test
    fun `a custom definition naming strategy renames definitions but not the wire values`() {
        // Arrange
        val strategy =
            DefinitionNamingStrategy { type ->
                type.parentNames.singleOrNull()?.let { listOf("Item_of_$it") } ?: type.defaultCandidates
            }
        val customGenerator =
            ReflectionClassJsonSchemaGenerator(
                json = Json { encodeDefaults = false },
                config = JsonSchemaConfig.Default.withDefinitionNamingStrategy(strategy),
            )

        // Act
        val schema = customGenerator.generateSchemaString(SubtypeClashHolder::class)

        // Assert
        val definitions = Json.parseToJsonElement(schema).jsonObject.getValue($$"$defs").jsonObject
        definitions.keys shouldContainExactlyInAnyOrder
            listOf("$pkg.Shape", "$pkg.Event", "Item_of_Shape", "Item_of_Event")
        definitions
            .getValue("Item_of_Shape")
            .jsonObject
            .getValue("properties")
            .jsonObject
            .getValue("type")
            .jsonObject
            .getValue("const")
            .jsonPrimitive.content shouldBe "item"
    }

    @Serializable
    sealed interface Animal {
        @Serializable
        @SerialName("wire.child")
        data class Child(
            val age: Int,
        ) : Animal
    }

    @Serializable
    data class AnimalHolder(
        val animal: Animal,
    )

    @Test
    fun `a custom definition naming strategy keeps the serial name of a unique subtype as its wire value`() {
        // Arrange
        val strategy = DefinitionNamingStrategy { listOf(it.defaultCandidates.first().substringAfterLast('.')) }
        val customGenerator =
            ReflectionClassJsonSchemaGenerator(
                json = Json { encodeDefaults = false },
                config = JsonSchemaConfig.Default.withDefinitionNamingStrategy(strategy),
            )

        // Act
        val schema = customGenerator.generateSchemaString(AnimalHolder::class)

        // Assert
        val child =
            Json.parseToJsonElement(schema).jsonObject
                .getValue($$"$defs").jsonObject
                .getValue("child").jsonObject
        child.getValue("properties").jsonObject
            .getValue("type").jsonObject
            .getValue("const").jsonPrimitive.content shouldBe "wire.child"
    }

    @Serializable
    sealed interface Plant {
        @Serializable
        @SerialName("me.kpavlov.kt.schema.generator.json.SerialNameReflectionTest.Plant.Tree")
        data class Tree(
            val height: Int,
        ) : Plant
    }

    @Serializable
    data class PlantHolder(
        val plant: Plant,
    )

    @Test
    fun `a custom definition naming strategy keeps a serial name equal to the qualified name as the wire value`() {
        // Arrange
        val strategy = DefinitionNamingStrategy { listOf(it.defaultCandidates.first().substringAfterLast('.')) }
        val customGenerator =
            ReflectionClassJsonSchemaGenerator(
                json = Json { encodeDefaults = false },
                config = JsonSchemaConfig.Default.withDefinitionNamingStrategy(strategy),
            )

        // Act
        val schema = customGenerator.generateSchemaString(PlantHolder::class)

        // Assert
        val tree =
            Json.parseToJsonElement(schema).jsonObject
                .getValue($$"$defs").jsonObject
                .getValue("Tree").jsonObject
        tree.getValue("properties").jsonObject
            .getValue("type").jsonObject
            .getValue("const").jsonPrimitive.content shouldBe "$pkg.Plant.Tree"
    }
}
