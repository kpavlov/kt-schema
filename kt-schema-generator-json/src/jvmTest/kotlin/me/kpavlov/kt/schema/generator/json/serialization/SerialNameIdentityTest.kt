@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json.serialization

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.KSerializer
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.json.DefinitionNamingStrategy
import me.kpavlov.kt.schema.generator.json.JsonSchemaConfig
import me.kpavlov.kt.schema.generator.json.errorsOf
import me.kpavlov.kt.schema.generator.json.validatorOf
import me.kpavlov.kt.schema.generator.json.withDefinitionNamingStrategy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test

class SerialNameIdentityTest {
    //region Subtypes of different sealed types with equal shapes

    @Serializable
    sealed interface Parcel {
        @Serializable
        @SerialName("item")
        data class Item(
            val value: String,
        ) : Parcel
    }

    @Serializable
    sealed interface Ticket {
        @Serializable
        @SerialName("item")
        data class Item(
            val value: Int,
        ) : Ticket
    }

    @Serializable
    data class SameShapeHolder(
        val parcel: Parcel,
        val ticket: Ticket,
    )

    //endregion

    //region A plain class sharing a serial name with a generic one

    @Serializable
    @SerialName("Box")
    data class GenericBox<T>(
        val value: T,
    )

    @Serializable
    @SerialName("Box")
    data class PlainBox(
        val other: String,
    )

    @Serializable
    data class PlainLastHolder(
        val a: GenericBox<String>,
        val b: GenericBox<Int>,
        val c: GenericBox<Boolean>,
        val o: PlainBox,
    )

    @Serializable
    data class PlainFirstHolder(
        val o: PlainBox,
        val a: GenericBox<String>,
        val b: GenericBox<Int>,
        val c: GenericBox<Boolean>,
    )

    //endregion

    //region A serial name that looks like an internal id

    @Serializable
    @SerialName("Shared")
    data class SharedText(
        val text: String,
    )

    @Serializable
    @SerialName("Shared")
    data class SharedCount(
        val count: Int,
    )

    @Serializable
    @SerialName("Shared#1")
    data class Literal(
        val literal: String,
    )

    @Serializable
    data class LiteralHolder(
        val text: SharedText,
        val count: SharedCount,
        val literal: Literal,
    )

    //endregion

    //region A wire value that a naming strategy must not change

    @Serializable
    sealed interface Animal {
        @Serializable
        @SerialName("wire.child")
        data class Child(
            val age: Int,
        ) : Animal
    }

    //endregion

    //region Names that are not safe in a JSON pointer

    @Serializable
    data class RefChild(
        val age: Int,
    )

    @Serializable
    data class RefHolder(
        val child: RefChild,
    )

    //endregion

    //region Order independence

    @Serializable
    @SerialName("Shared")
    data class OrderX(
        val x: String,
    )

    @Serializable
    @SerialName("Shared")
    data class OrderY(
        val y: Int,
    )

    @Serializable
    data class XThenY(
        val a: OrderX,
        val b: OrderY,
    )

    @Serializable
    data class YThenX(
        val b: OrderY,
        val a: OrderX,
    )

    //endregion

    private val json = Json.Default

    private fun schemaOf(
        serializer: KSerializer<*>,
        config: JsonSchemaConfig = JsonSchemaConfig.Default,
    ): String =
        SerializationClassJsonSchemaGenerator(json = json, jsonSchemaConfig = config)
            .generateSchemaString(serializer.descriptor)

    private fun JsonObject.definitions(): JsonObject = getValue($$"$defs").jsonObject

    /** Returns the definition that the property [name] of the root object refers to, with its `$defs` key. */
    private fun JsonObject.definitionOf(name: String): Pair<String, JsonObject> {
        val ref = getValue("properties").jsonObject.getValue(name).jsonObject.getValue($$"$ref").jsonPrimitive.content
        val key = ref.removePrefix($$"#/$defs/")
        return key to definitions().getValue(key).jsonObject
    }

    private fun JsonObject.propertyNames(): Set<String> = getValue("properties").jsonObject.keys

    private fun String.withoutRefPrefixes(): String = replace("\"#/\$defs/", "\"")

    //region kotlinx-schema#382 with equal shapes

    @Test
    fun `should keep subtypes of different sealed types apart when their shapes are equal`() {
        // Arrange
        val schema = schemaOf(SameShapeHolder.serializer())
        val validator = validatorOf(schema)
        val holder = SameShapeHolder(Parcel.Item("x"), Ticket.Item(1))
        val payload = json.encodeToString(SameShapeHolder.serializer(), holder)
        val swapped = """{"parcel":{"type":"item","value":1},"ticket":{"type":"item","value":"x"}}"""

        // Act
        val valid = validator.errorsOf(payload)
        val invalid = validator.errorsOf(swapped)

        // Assert
        valid.shouldBeEmpty()
        invalid.shouldNotBeEmpty()
    }

    //endregion

    //region Internal ids and user names

    @ParameterizedTest
    @ValueSource(strings = ["plainLast", "plainFirst"])
    fun `should keep a plain class and the applications of a generic class with one serial name apart`(order: String) {
        // Arrange
        val serializer = if (order == "plainLast") PlainLastHolder.serializer() else PlainFirstHolder.serializer()
        val schema = schemaOf(serializer)
        val validator = validatorOf(schema)
        val payload = """{"a":{"value":"x"},"b":{"value":1},"c":{"value":true},"o":{"other":"y"}}"""
        val wrongPlain = """{"a":{"value":"x"},"b":{"value":1},"c":{"value":true},"o":{"value":true}}"""

        // Act
        val valid = validator.errorsOf(payload)
        val invalid = validator.errorsOf(wrongPlain)

        // Assert
        valid.shouldBeEmpty()
        invalid.shouldNotBeEmpty()
        schema.withoutRefPrefixes() shouldNotContain "#"
        schema shouldNotContain "\\u0000"
    }

    @Test
    fun `should not let a serial name that looks like an internal id overwrite a definition`() {
        // Arrange
        val schema = schemaOf(LiteralHolder.serializer())
        val validator = validatorOf(schema)
        val payload = """{"text":{"text":"x"},"count":{"count":1},"literal":{"literal":"z"}}"""
        val swapped = """{"text":{"count":1},"count":{"text":"x"},"literal":{"literal":"z"}}"""

        // Act
        val valid = validator.errorsOf(payload)
        val invalid = validator.errorsOf(swapped)

        // Assert
        valid.shouldBeEmpty()
        invalid.shouldNotBeEmpty()
        Json.parseToJsonElement(schema).jsonObject.definitions().size shouldBe 3
    }

    //endregion

    //region Wire value

    @Test
    fun `should keep the serial name as discriminator value whatever the naming strategy returns`() {
        // Arrange
        val strategy = DefinitionNamingStrategy { type -> listOf(type.id.value.substringAfterLast('.')) }
        val schema = schemaOf(Animal.serializer(), JsonSchemaConfig.Default.withDefinitionNamingStrategy(strategy))
        val payload = json.encodeToString(Animal.serializer(), Animal.Child(age = 3))

        // Act
        val errors = validatorOf(schema).errorsOf(payload)

        // Assert
        errors.shouldBeEmpty()
    }

    //endregion

    //region JSON pointer

    @ParameterizedTest
    @ValueSource(strings = ["wire/child", "a~b", "has space", "100%", "q?x#y"])
    fun `should emit refs that resolve for definition names that are not safe in a pointer`(name: String) {
        // Arrange
        val strategy =
            DefinitionNamingStrategy { type ->
                if (type.id.value.endsWith("RefChild")) listOf(name) else type.defaultCandidates
            }
        val schema = schemaOf(RefHolder.serializer(), JsonSchemaConfig.Default.withDefinitionNamingStrategy(strategy))
        val validator = validatorOf(schema)

        // Act
        val valid = validator.errorsOf("""{"child":{"age":3}}""")
        val invalid = validator.errorsOf("""{"child":{"age":"three"}}""")

        // Assert
        valid.shouldBeEmpty()
        invalid.shouldNotBeEmpty()
    }

    //endregion

    //region Order independence

    @ParameterizedTest
    @ValueSource(strings = ["xThenY", "yThenX"])
    fun `should name types sharing a serial name the same way whatever the property order`(order: String) {
        // Arrange
        val serializer = if (order == "xThenY") XThenY.serializer() else YThenX.serializer()

        // Act
        val root = Json.parseToJsonElement(schemaOf(serializer)).jsonObject

        // Assert
        val (xKey, xDefinition) = root.definitionOf("a")
        val (yKey, yDefinition) = root.definitionOf("b")
        xDefinition.propertyNames() shouldBe setOf("x")
        yDefinition.propertyNames() shouldBe setOf("y")
        listOf(xKey, yKey) shouldBe listOf("Shared", "Shared_2")
        root.definitions().keys shouldContainExactlyInAnyOrder listOf("Shared", "Shared_2")
    }

    //endregion

    //region Subtype lookup

    interface Base

    @Serializable
    class Leaf(
        val v: Int,
    ) : Base

    private class CountingSerializer(
        private val delegate: KSerializer<Leaf>,
    ) : KSerializer<Leaf> by delegate {
        var descriptorReads = 0

        override val descriptor
            get() = delegate.descriptor.also { descriptorReads++ }
    }

    @Test
    fun `should look up the subtypes of an open polymorphic type once`() {
        // Arrange
        val counting = CountingSerializer(Leaf.serializer())
        val openJson =
            Json {
                serializersModule = SerializersModule { polymorphic(Base::class) { subclass(Leaf::class, counting) } }
            }
        val readsBefore = counting.descriptorReads

        // Act
        SerializationClassJsonSchemaGenerator(json = openJson)
            .generateSchema(PolymorphicSerializer(Base::class).descriptor)

        // Assert
        counting.descriptorReads - readsBefore shouldBe 1
    }

    //endregion
}
