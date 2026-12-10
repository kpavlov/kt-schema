@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json.serialization

import io.kotest.assertions.json.shouldEqualJson
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.json.DefinitionNamingStrategy
import me.kpavlov.kt.schema.generator.json.JsonSchemaConfig
import me.kpavlov.kt.schema.generator.json.serialization.SerializationClassJsonSchemaGenerator.Companion.jsonSchemaOf
import me.kpavlov.kt.schema.generator.json.withDefinitionNamingStrategy
import me.kpavlov.kt.schema.json.encodeToString
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SerialNameCollisionTest {
    @Serializable
    @SerialName("Shared")
    data class TextValue(
        val text: String,
    )

    @Serializable
    @SerialName("Shared")
    data class CountValue(
        val count: Int,
    )

    @Serializable
    data class Holder(
        val textValue: TextValue,
        val countValue: CountValue,
    )

    @Serializable
    data class NullableHolder(
        val required: TextValue,
        val optional: TextValue?,
    )

    @Serializable
    data class Box<T>(
        val value: T,
    )

    @Serializable
    data class BoxHolder(
        val text: Box<String>,
        val number: Box<Int>,
    )

    @Serializable
    @SerialName("Palette")
    enum class Color { RED, GREEN }

    @Serializable
    @SerialName("Palette")
    enum class Shade { LIGHT, DARK }

    @Serializable
    data class EnumHolder(
        val color: Color,
        val shade: Shade,
    )

    @Serializable
    @SerialName("Mixed")
    enum class MixedEnum { ONLY }

    @Serializable
    @SerialName("Mixed")
    data class MixedClass(
        val only: String,
    )

    @Serializable
    data class EnumThenClassHolder(
        val first: MixedEnum,
        val second: MixedClass,
    )

    @Serializable
    data class ClassThenEnumHolder(
        val first: MixedClass,
        val second: MixedEnum,
    )

    @Serializable
    @SerialName("Renamed")
    data class Named(
        val text: String,
    )

    @Serializable
    @SerialName("Renamed")
    data class Labeled(
        val label: String,
    )

    @Serializable
    data class RenamedHolder(
        val named: Named,
        val labeled: Labeled,
    )

    @Serializable
    data class ListHolder(
        val named: List<Named>,
        val labeled: List<Labeled>,
    )

    @Serializable
    data class MapHolder(
        val named: Map<String, Named>,
        val labeled: Map<String, Labeled>,
    )

    @Serializable
    @SerialName("Result")
    sealed interface OkResult {
        @Serializable
        @SerialName("ok")
        data class Ok(
            val value: String,
        ) : OkResult
    }

    @Serializable
    @SerialName("Result")
    sealed interface ErrResult {
        @Serializable
        @SerialName("err")
        data class Err(
            val message: String,
        ) : ErrResult
    }

    @Serializable
    data class ResultHolder(
        val ok: OkResult,
        val err: ErrResult,
    )

    @Serializable
    data class SealedHolder(
        val required: OkResult,
        val optional: OkResult?,
        val all: List<OkResult>,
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

    @Serializable
    data class ReversedSubtypeClashHolder(
        val event: Event,
        val shape: Shape,
    )

    @Serializable
    @SerialName("Gen")
    data class GenFirst<T>(
        val value: T,
    )

    @Serializable
    @SerialName("Gen")
    data class GenSecond<T>(
        val other: T,
    )

    @Serializable
    data class GenericClashHolder(
        val text: GenFirst<String>,
        val number: GenFirst<Int>,
        val other: GenSecond<String>,
    )

    class V1 {
        @Serializable
        @SerialName("Event")
        sealed interface Event {
            @Serializable
            @SerialName("created")
            data class Created(
                val id: String,
            ) : Event
        }
    }

    class V2 {
        @Serializable
        @SerialName("Event")
        sealed interface Event {
            @Serializable
            @SerialName("deleted")
            data class Deleted(
                val id: String,
            ) : Event
        }
    }

    @Serializable
    data class EventHolder(
        val v1: V1.Event,
        val v2: V2.Event,
    )

    @Serializable
    @SerialName("Wrapper")
    @JvmInline
    value class NamedWrapper(
        val named: Named,
    )

    @Serializable
    @SerialName("Wrapper")
    @JvmInline
    value class LabeledWrapper(
        val labeled: Labeled,
    )

    @Serializable
    data class WrapperHolder(
        val named: NamedWrapper,
        val labeled: LabeledWrapper,
    )

    fun clashingHolders(): List<Arguments> =
        listOf(
            Arguments.of("classes with different property names", Holder.serializer(), listOf("Shared", "Shared_2")),
            Arguments.of("enums with different entries", EnumHolder.serializer(), listOf("Palette", "Palette_2")),
            Arguments.of("enum, then class", EnumThenClassHolder.serializer(), listOf("Mixed", "Mixed_2")),
            Arguments.of("class, then enum", ClassThenEnumHolder.serializer(), listOf("Mixed", "Mixed_2")),
            Arguments.of("classes as properties", RenamedHolder.serializer(), listOf("Renamed", "Renamed_2")),
            Arguments.of("classes in lists", ListHolder.serializer(), listOf("Renamed", "Renamed_2")),
            Arguments.of("classes in maps", MapHolder.serializer(), listOf("Renamed", "Renamed_2")),
            Arguments.of(
                "sealed types with different subtypes",
                ResultHolder.serializer(),
                listOf("Result", "Result_2", "ok", "err"),
            ),
            Arguments.of(
                "sealed types with equal names",
                EventHolder.serializer(),
                listOf("Event", "Event_2", "created", "deleted"),
            ),
            Arguments.of(
                "value classes wrapping clashing classes",
                WrapperHolder.serializer(),
                listOf("Renamed", "Renamed_2"),
            ),
        )

    @ParameterizedTest(name = "{0}")
    @MethodSource("clashingHolders")
    fun `should generate a definition for each type sharing a serial name`(
        @Suppress("UNUSED_PARAMETER") title: String,
        holder: KSerializer<*>,
        expectedDefinitions: List<String>,
    ) {
        val schema = SerializationClassJsonSchemaGenerator.Default.generateSchema(holder.descriptor)

        val definitions = Json.parseToJsonElement(schema.encodeToString()).jsonObject.getValue($$"$defs").jsonObject
        definitions.keys shouldContainExactlyInAnyOrder expectedDefinitions
    }

    @Test
    fun `should qualify subtypes of different sealed types sharing a serial name`() {
        // Act
        val schema = jsonSchemaOf<SubtypeClashHolder>()
        val schemaString =
            SerializationClassJsonSchemaGenerator.Default.generateSchemaString(
                serializer<SubtypeClashHolder>().descriptor,
            )

        // Assert
        val expected =
            // language=json
            $$"""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.SubtypeClashHolder",
              "type": "object",
              "properties": {
                "shape": { "$ref": "#/$defs/me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.Shape" },
                "event": { "$ref": "#/$defs/me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.Event" }
              },
              "required": ["shape", "event"],
              "additionalProperties": false,
              "$defs": {
                "me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.Shape": {
                  "oneOf": [ { "$ref": "#/$defs/Shape.item" } ]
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
                "me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.Event": {
                  "oneOf": [ { "$ref": "#/$defs/Event.item" } ]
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
        schema.encodeToString() shouldEqualJson expected
        schemaString shouldEqualJson expected
    }

    @Test
    fun `should not leak internal disambiguators into the schema`() {
        val schema = jsonSchemaOf<SubtypeClashHolder>().encodeToString()

        schema shouldNotContain "#1"
        schema shouldNotContain "#2"
    }

    @Test
    fun `should keep a custom definition naming strategy`() {
        // Arrange
        val strategy =
            DefinitionNamingStrategy { type ->
                listOf("def_${type.explicitName ?: type.defaultCandidates.first().substringAfterLast('.')}")
            }
        val generator =
            SerializationClassJsonSchemaGenerator(
                jsonSchemaConfig = JsonSchemaConfig.Default.withDefinitionNamingStrategy(strategy),
            )

        // Act
        val schema = generator.generateSchema(serializer<SubtypeClashHolder>().descriptor).encodeToString()

        // Assert
        val definitions = Json.parseToJsonElement(schema).jsonObject.getValue($$"$defs").jsonObject
        definitions.keys shouldContainExactlyInAnyOrder listOf("def_Shape", "def_Event", "def_item", "def_item_2")
    }

    @Test
    fun `should not shorten names for the built-in short strategy`() {
        val generator = SerializationClassJsonSchemaGenerator(jsonSchemaConfig = JsonSchemaConfig.Lenient)

        val schema = generator.generateSchema(serializer<SubtypeClashHolder>().descriptor).encodeToString()

        val definitions = Json.parseToJsonElement(schema).jsonObject.getValue($$"$defs").jsonObject
        definitions.keys shouldContainExactlyInAnyOrder
            listOf(
                "me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.Shape",
                "me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.Event",
                "Shape.item",
                "Event.item",
            )
    }

    @Test
    fun `should keep generic applications apart when distinct classes share a serial name`() {
        val schema = jsonSchemaOf<GenericClashHolder>().encodeToString()

        val definitions = Json.parseToJsonElement(schema).jsonObject.getValue($$"$defs").jsonObject
        definitions.keys shouldContainExactlyInAnyOrder listOf("Gen_of_String", "Gen_of_Int", "Gen")
    }

    @Test
    fun `should generate the same schema regardless of property order`() {
        val schema = jsonSchemaOf<ReversedSubtypeClashHolder>().encodeToString()

        schema shouldContain "\"Shape.item\""
        schema shouldContain "\"Event.item\""
    }

    @Test
    fun `should accept the same class used nullable and non-null`() {
        jsonSchemaOf<NullableHolder>()
    }

    @Test
    fun `should keep a definition per application of a generic class`() {
        val schema = Json.parseToJsonElement(jsonSchemaOf<BoxHolder>().encodeToString()).jsonObject

        schema.getValue($$"$defs").jsonObject.mapValues { (_, definition) ->
            definition.jsonObject
                .getValue("properties")
                .jsonObject
                .getValue("value")
                .jsonObject
                .getValue("type")
                .jsonPrimitive.content
        } shouldBe
            mapOf(
                "me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.Box_of_String" to "string",
                "me.kpavlov.kt.schema.generator.json.serialization.SerialNameCollisionTest.Box_of_Int" to "integer",
            )
    }

    @Test
    fun `should accept the same sealed type used nullable, non-null and in a list`() {
        jsonSchemaOf<SealedHolder>()
    }
}
