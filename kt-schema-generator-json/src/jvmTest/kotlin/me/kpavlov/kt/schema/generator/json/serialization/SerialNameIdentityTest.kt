@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json.serialization

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.KSerializer
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.ObjectNode
import me.kpavlov.kt.schema.generator.core.ir.TypeGraph
import me.kpavlov.kt.schema.generator.core.ir.TypeId
import me.kpavlov.kt.schema.generator.core.ir.TypeRef
import me.kpavlov.kt.schema.generator.json.DefinitionNamingStrategy
import me.kpavlov.kt.schema.generator.json.JsonSchemaConfig
import me.kpavlov.kt.schema.generator.json.TypeGraphToFunctionCallingSchemaTransformer
import me.kpavlov.kt.schema.generator.json.errorsOf
import me.kpavlov.kt.schema.generator.json.validatorOf
import me.kpavlov.kt.schema.generator.json.withDefinitionNamingStrategy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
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

    @Serializable
    data class SubtypesFirstHolder(
        val parcelItem: Parcel.Item,
        val ticketItem: Ticket.Item,
        val parcel: Parcel,
        val ticket: Ticket,
    )

    //endregion

    //region A generic sealed subtype met as a subtype and as a property

    @Serializable
    sealed interface Res<out T>

    @Serializable
    data class Ok<T>(
        val value: T,
    ) : Res<T>

    @Serializable
    data class Err(
        val msg: String,
    ) : Res<Nothing>

    @Serializable
    data class ResHolder(
        val r: Res<String>,
        val ok: Ok<Int>,
    )

    //endregion

    //region A recursive value class sharing a serial name with a class

    @Serializable
    @JvmInline
    @SerialName("Twin")
    value class Tree(
        val children: List<Tree>,
    )

    @Serializable
    @SerialName("Twin")
    data class TreeNamesake(
        val value: String,
    )

    @Serializable
    data class TreeHolder(
        val tree: Tree,
        val namesake: TreeNamesake,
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

    //region A serial name equal to the label of a generic application

    @Serializable
    @SerialName("GBox")
    data class LabelBox<T>(
        val value: T,
    )

    @Serializable
    @SerialName("GBox<kotlin.String>")
    data class LabelNamesake(
        val weird: Boolean,
    )

    @Serializable
    data class LabelHolder(
        val s: LabelBox<String>,
        val i: LabelBox<Int>,
        val w: LabelNamesake,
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

    //region Two generic classes with one serial name whose applications cannot be told apart

    @Serializable
    @SerialName("Phantom")
    data class PhantomOne<T>(
        val value: Int,
    )

    @Serializable
    @SerialName("Phantom")
    data class PhantomTwo<T>(
        val value: Int,
    )

    @Serializable
    data class PhantomsOneFirst(
        val a: PhantomOne<String>,
        val b: PhantomTwo<Boolean>,
    )

    @Serializable
    data class PhantomsTwoFirst(
        val b: PhantomTwo<Boolean>,
        val a: PhantomOne<String>,
    )

    //endregion

    //region Applications of one generic class to arguments that share a serial name

    @Serializable
    @SerialName("item")
    data class ShapeItem(
        val shape: String,
    )

    @Serializable
    @SerialName("item")
    data class EventItem(
        val event: Int,
    )

    @Serializable
    @SerialName("Crate")
    data class ItemCrate<T>(
        val value: T,
    )

    @Serializable
    data class CratesShapeFirst(
        val a: ItemCrate<ShapeItem>,
        val b: ItemCrate<EventItem>,
    )

    @Serializable
    data class CratesEventFirst(
        val b: ItemCrate<EventItem>,
        val a: ItemCrate<ShapeItem>,
    )

    //endregion

    //region Applications of one generic class to distinct classes that share a serial name and element types

    @Serializable
    @SerialName("inner")
    data class InnerP(
        val p: Int,
    )

    @Serializable
    @SerialName("inner")
    data class InnerQ(
        val q: Int,
    )

    @Serializable
    @SerialName("Wrap")
    data class Wrap<T>(
        val v: T,
    )

    @Serializable
    data class WrapsPFirst(
        val a: Wrap<InnerP>,
        val b: Wrap<InnerQ>,
    )

    @Serializable
    data class WrapsQFirst(
        val b: Wrap<InnerQ>,
        val a: Wrap<InnerP>,
    )

    @Serializable
    data class ListWrapsPFirst(
        val a: Wrap<List<InnerP>>,
        val b: Wrap<List<InnerQ>>,
    )

    @Serializable
    data class ListWrapsQFirst(
        val b: Wrap<List<InnerQ>>,
        val a: Wrap<List<InnerP>>,
    )

    //endregion

    //region Nested applications and wrappers that differ only below the first level

    @Serializable
    data class Outer<T>(
        val box: Wrap<T>,
    )

    @Serializable
    data class OutersPFirst(
        val a: Outer<InnerP>,
        val b: Outer<InnerQ>,
    )

    @Serializable
    data class OutersQFirst(
        val b: Outer<InnerQ>,
        val a: Outer<InnerP>,
    )

    @Serializable
    data class BoxesBeforeOutersPFirst(
        val x: Wrap<InnerP>,
        val y: Wrap<InnerQ>,
        val a: Outer<InnerP>,
        val b: Outer<InnerQ>,
    )

    @Serializable
    data class BoxesBeforeOutersQFirst(
        val y: Wrap<InnerQ>,
        val x: Wrap<InnerP>,
        val b: Outer<InnerQ>,
        val a: Outer<InnerP>,
    )

    @Serializable
    data class BoxesAfterOutersPFirst(
        val a: Outer<InnerP>,
        val b: Outer<InnerQ>,
        val x: Wrap<InnerP>,
        val y: Wrap<InnerQ>,
    )

    @Serializable
    data class BoxesAfterOutersQFirst(
        val b: Outer<InnerQ>,
        val a: Outer<InnerP>,
        val y: Wrap<InnerQ>,
        val x: Wrap<InnerP>,
    )

    @Serializable
    @SerialName("w")
    data class WrapperP(
        val v: InnerP,
    )

    @Serializable
    @SerialName("w")
    data class WrapperQ(
        val v: InnerQ,
    )

    @Serializable
    data class DirectWrappersPFirst(
        val a: WrapperP,
        val b: WrapperQ,
    )

    @Serializable
    data class DirectWrappersQFirst(
        val b: WrapperQ,
        val a: WrapperP,
    )

    @Serializable
    data class NestedWrappersPFirst(
        val a: Wrap<WrapperP>,
        val b: Wrap<WrapperQ>,
    )

    @Serializable
    data class NestedWrappersQFirst(
        val b: Wrap<WrapperQ>,
        val a: Wrap<WrapperP>,
    )

    @Serializable
    @JvmInline
    @SerialName("v")
    value class ValueP(
        val a: InnerP,
    )

    @Serializable
    @JvmInline
    @SerialName("v")
    value class ValueQ(
        val a: InnerQ,
    )

    @Serializable
    data class DirectValuesPFirst(
        val a: ValueP,
        val b: ValueQ,
    )

    @Serializable
    data class DirectValuesQFirst(
        val b: ValueQ,
        val a: ValueP,
    )

    @Serializable
    data class NestedValuesPFirst(
        val a: Wrap<ValueP>,
        val b: Wrap<ValueQ>,
    )

    @Serializable
    data class NestedValuesQFirst(
        val b: Wrap<ValueQ>,
        val a: Wrap<ValueP>,
    )

    //endregion

    //region Applications of generic classes that share a serial name and have differing element names

    @Serializable
    @SerialName("Pair")
    data class FirstPair<T>(
        val first: T,
    )

    @Serializable
    @SerialName("Pair")
    data class SecondPair<T>(
        val second: T,
    )

    @Serializable
    data class FirstPairsFirst(
        val a: FirstPair<String>,
        val b: FirstPair<Int>,
        val c: SecondPair<String>,
        val d: SecondPair<Int>,
    )

    @Serializable
    data class SecondPairsFirst(
        val c: SecondPair<String>,
        val d: SecondPair<Int>,
        val a: FirstPair<String>,
        val b: FirstPair<Int>,
    )

    //endregion

    //region Types of different kinds with one serial name and equal element names

    @Serializable
    @SerialName("Mark")
    object MarkObject

    @Serializable
    @SerialName("Mark")
    class MarkClass

    @Serializable
    data class ObjectFirstHolder(
        val a: MarkObject,
        val b: MarkClass,
    )

    @Serializable
    data class ClassFirstHolder(
        val b: MarkClass,
        val a: MarkObject,
    )

    @Serializable
    @SerialName("Tag")
    enum class TagEnum {
        @SerialName("x")
        X,

        @SerialName("y")
        Y,
    }

    @Serializable
    @SerialName("Tag")
    data class TagClass(
        val x: String,
        val y: String,
    )

    @Serializable
    data class EnumFirstHolder(
        val a: TagEnum,
        val b: TagClass,
    )

    @Serializable
    data class TagClassFirstHolder(
        val b: TagClass,
        val a: TagEnum,
    )

    //endregion

    //region Sealed types with one serial name whose subtypes are declared in a different order

    @Serializable
    @SerialName("S")
    sealed interface BetaFirst {
        @Serializable
        @SerialName("beta")
        data class First(
            val v: Int,
        ) : BetaFirst

        @Serializable
        @SerialName("alpha")
        data class Second(
            val v: Int,
        ) : BetaFirst
    }

    @Serializable
    @SerialName("S")
    sealed interface AlphaFirst {
        @Serializable
        @SerialName("alpha")
        data class First(
            val v: Int,
        ) : AlphaFirst

        @Serializable
        @SerialName("beta")
        data class Second(
            val v: Int,
        ) : AlphaFirst
    }

    @Serializable
    data class SealedOrderHolder(
        val a: BetaFirst,
        val b: AlphaFirst,
    )

    //endregion

    //region Distinct classes that look alike to the descriptors

    @Serializable
    @SerialName("In")
    data class InOne(
        val x: String,
    )

    @Serializable
    @SerialName("In")
    data class InTwo(
        val x: String,
    )

    @Serializable
    @SerialName("Wrap")
    data class WrapOne(
        val v: InOne,
    )

    @Serializable
    @SerialName("Wrap")
    data class WrapTwo(
        val v: InTwo,
    )

    @Serializable
    data class WrapHolder(
        val a: WrapOne,
        val b: WrapTwo,
    )

    //endregion

    //region Sealed subtypes that are not classes

    @Serializable
    sealed interface Wrapped {
        @Serializable
        @JvmInline
        @SerialName("wrapped.text")
        value class Text(
            val text: String,
        ) : Wrapped
    }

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

    //region Recursive types sharing a serial name

    @Serializable
    @SerialName("node")
    data class NodeNext(
        val next: NodeNext?,
    )

    @Serializable
    @SerialName("node")
    data class NodeOther(
        val other: NodeOther?,
    )

    @Serializable
    data class NodesHolder(
        val a: NodeNext,
        val b: NodeOther,
    )

    //endregion

    private val json = Json.Default

    private val testClass = SerialNameIdentityTest::class.qualifiedName

    private fun schemaOf(
        serializer: KSerializer<*>,
        config: JsonSchemaConfig = JsonSchemaConfig.Default,
    ): String =
        SerializationClassJsonSchemaGenerator(json = json, jsonSchemaConfig = config)
            .generateSchemaString(serializer.descriptor)

    private fun JsonObject.definitions(): JsonObject = getValue($$"$defs").jsonObject

    // Returns the definition that the property [name] of the root object refers to, with its `$defs` key.
    private fun JsonObject.definitionOf(name: String): Pair<String, JsonObject> {
        val ref = getValue("properties").jsonObject.getValue(name).jsonObject.getValue($$"$ref").jsonPrimitive.content
        val key = ref.removePrefix($$"#/$defs/")
        return key to definitions().getValue(key).jsonObject
    }

    // Returns the `$defs` key that the property [name] of this definition refers to.
    private fun JsonObject.refOfProperty(name: String): String =
        getValue("properties").jsonObject.getValue(name).jsonObject.getValue($$"$ref").jsonPrimitive.content
            .removePrefix($$"#/$defs/")

    private fun JsonObject.propertyNames(): Set<String> = getValue("properties").jsonObject.keys

    private fun <T> schemaAndPayload(
        serializer: KSerializer<T>,
        value: T,
    ): Pair<String, String> = schemaOf(serializer) to json.encodeToString(serializer, value)

    // Returns the definition reached from the root by following the refs of the properties [path] one after another.
    private fun JsonObject.definitionAt(vararg path: String): JsonObject =
        path.fold(this) { current, name -> definitions().getValue(current.refOfProperty(name)).jsonObject }

    // Returns the type of the `value` property of the only subtype of the polymorphic property [name].
    private fun JsonObject.subtypeValueTypeOf(name: String): String {
        val ref = definitionOf(name).second.getValue("oneOf").jsonArray.single().jsonObject.getValue($$"$ref")
        val subtype = definitions().getValue(ref.jsonPrimitive.content.removePrefix($$"#/$defs/")).jsonObject
        val value = subtype.getValue("properties").jsonObject.getValue("value").jsonObject
        return value.getValue("type").jsonPrimitive.content
    }

    // Returns the `$defs` key that the only subtype of the polymorphic property [name] refers to.
    private fun JsonObject.subtypeKeyOf(name: String): String =
        definitionOf(name)
            .second
            .getValue("oneOf")
            .jsonArray
            .single()
            .jsonObject
            .getValue($$"$ref")
            .jsonPrimitive.content
            .removePrefix($$"#/$defs/")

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

    @ParameterizedTest
    @ValueSource(strings = ["parentsFirst", "subtypesFirst"])
    fun `should point each sealed type at its own subtype whatever the order they are met in`(order: String) {
        // Arrange
        val serializer = if (order == "parentsFirst") SameShapeHolder.serializer() else SubtypesFirstHolder.serializer()

        // Act
        val root = Json.parseToJsonElement(schemaOf(serializer)).jsonObject

        // Assert
        assertSoftly(root) {
            subtypeValueTypeOf("parcel") shouldBe "string"
            subtypeValueTypeOf("ticket") shouldBe "integer"
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["parentsFirst", "subtypesFirst"])
    fun `should name same-named subtypes by their element types whatever the order they are met in`(order: String) {
        // Arrange
        val serializer = if (order == "parentsFirst") SameShapeHolder.serializer() else SubtypesFirstHolder.serializer()

        // Act
        val root = Json.parseToJsonElement(schemaOf(serializer)).jsonObject

        // Assert
        assertSoftly(root) {
            subtypeKeyOf("parcel") shouldBe "item_of_String"
            subtypeKeyOf("ticket") shouldBe "item_of_Int"
            definitions().keys shouldContainExactlyInAnyOrder
                listOf("$testClass.Parcel", "$testClass.Ticket", "item_of_String", "item_of_Int")
        }
    }

    @Test
    fun `should keep a recursive value class and a class with one serial name apart`() {
        // Arrange
        val schema = schemaOf(TreeHolder.serializer())
        val validator = validatorOf(schema)

        // Act
        val valid = validator.errorsOf("""{"tree":[[]],"namesake":{"value":"x"}}""")
        val invalid = validator.errorsOf("""{"tree":{"value":"x"},"namesake":{"value":"x"}}""")
        val root = Json.parseToJsonElement(schema).jsonObject
        val (treeKey, tree) = root.definitionOf("tree")
        val (namesakeKey, namesake) = root.definitionOf("namesake")

        // Assert
        valid.shouldBeEmpty()
        invalid.shouldNotBeEmpty()
        schema shouldNotContain "\\u0000"
        listOf(treeKey, namesakeKey) shouldBe listOf("Twin", "Twin_2")
        tree.getValue("type").jsonPrimitive.content shouldBe "array"
        namesake.getValue("type").jsonPrimitive.content shouldBe "object"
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
    fun `should not merge a type whose serial name equals the label of a generic application`() {
        // Arrange
        val schema = schemaOf(LabelHolder.serializer())
        val validator = validatorOf(schema)
        val payload = """{"s":{"value":"x"},"i":{"value":1},"w":{"weird":true}}"""
        val wrongString = """{"s":{"value":true},"i":{"value":1},"w":{"weird":true}}"""

        // Act
        val valid = validator.errorsOf(payload)
        val invalid = validator.errorsOf(wrongString)

        // Assert
        valid.shouldBeEmpty()
        invalid.shouldNotBeEmpty()
        schema shouldNotContain "\\u0000"
        Json.parseToJsonElement(schema).jsonObject.definitions().size shouldBe 3
    }

    @Test
    fun `should name the type by its serial name when function-calling nesting is exceeded`() {
        // Arrange
        val graph = SerializationClassSchemaIntrospector().introspect(NodesHolder.serializer().descriptor)

        // Act
        val failure =
            shouldThrow<IllegalArgumentException> {
                TypeGraphToFunctionCallingSchemaTransformer().transform(graph, "NodesHolder")
            }

        // Assert
        val message = failure.message.orEmpty()
        message shouldContain "Type nesting exceeds"
        message shouldContain "at 'node'"
        message shouldNotContain "\u0000"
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

    //region Generic sealed subtypes

    @Test
    fun `should name a generic subtype by its application and keep its serial name as discriminator`() {
        // Arrange
        val schema = schemaOf(ResHolder.serializer())
        val validator = validatorOf(schema)
        val payload = json.encodeToString(ResHolder.serializer(), ResHolder(Ok("x"), Ok(1)))
        val errPayload = json.encodeToString(ResHolder.serializer(), ResHolder(Err("e"), Ok(1)))
        val wrongProperty = """{"r":{"type":"$testClass.Ok","value":"x"},"ok":{"value":"1"}}"""

        // Act
        val root = Json.parseToJsonElement(schema).jsonObject
        val branches = root.definitions().getValue("$testClass.Res").jsonObject.getValue("oneOf").jsonArray
        val okBranchKey =
            branches
                .map { it.jsonObject.getValue($$"$ref").jsonPrimitive.content.removePrefix($$"#/$defs/") }
                .single { it.endsWith("Ok_of_String") }
        val discriminator =
            root.definitions().getValue(okBranchKey).jsonObject
                .getValue("properties").jsonObject.getValue("type").jsonObject.getValue("const").jsonPrimitive.content

        // Assert
        assertSoftly(root) {
            definitions().keys shouldContainExactlyInAnyOrder
                listOf(
                    "$testClass.Res",
                    "$testClass.Err",
                    "$testClass.Ok_of_String",
                    "$testClass.Ok_of_Int",
                )
            definitionOf("ok").first shouldBe "$testClass.Ok_of_Int"
        }
        discriminator shouldBe "$testClass.Ok"
        validator.errorsOf(payload).shouldBeEmpty()
        validator.errorsOf(errPayload).shouldBeEmpty()
        validator.errorsOf(wrongProperty).shouldNotBeEmpty()
    }

    //endregion

    //region Wire value

    @Test
    fun `should keep the serial name as discriminator value whatever the naming strategy returns`() {
        // Arrange
        val strategy =
            DefinitionNamingStrategy { type -> listOf(type.defaultCandidates.first().substringAfterLast('.')) }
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
    @ValueSource(strings = ["wire/child", "a~b", "has space", "100%", "q?x#y", "café", "日本"])
    fun `should emit refs that resolve for definition names that are not safe in a pointer`(name: String) {
        // Arrange
        val strategy =
            DefinitionNamingStrategy { type ->
                if (type.defaultCandidates.first().endsWith("RefChild")) listOf(name) else type.defaultCandidates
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

    //region Root id

    @Test
    fun `should percent-encode the root id when the serial name has a fragment separator`() {
        // Arrange
        val schema = schemaOf(Literal.serializer())

        // Act
        val id = Json.parseToJsonElement(schema).jsonObject.getValue($$"$id").jsonPrimitive.content

        // Assert
        id shouldBe "Shared%231"
    }

    //endregion

    //region Generic classes sharing a serial name

    @ParameterizedTest
    @CsvSource(
        "oneFirst,Phantom_of_Int_and_1,Phantom_of_Int_and_2",
        "twoFirst,Phantom_of_Int_and_2,Phantom_of_Int_and_1",
    )
    fun `should number the applications of two generic classes with one serial name in the order they are met`(
        order: String,
        expectedOneKey: String,
        expectedTwoKey: String,
    ) {
        // Arrange
        val serializer = if (order == "oneFirst") PhantomsOneFirst.serializer() else PhantomsTwoFirst.serializer()
        val schema = schemaOf(serializer)

        // Act
        val root = Json.parseToJsonElement(schema).jsonObject

        // Assert
        assertSoftly(root) {
            definitionOf("a").first shouldBe expectedOneKey
            definitionOf("b").first shouldBe expectedTwoKey
            definitions().keys shouldContainExactlyInAnyOrder listOf(expectedOneKey, expectedTwoKey)
        }
        validatorOf(schema).errorsOf("""{"a":{"value":1},"b":{"value":2}}""").shouldBeEmpty()
    }

    @ParameterizedTest
    @ValueSource(strings = ["shapeFirst", "eventFirst"])
    fun `should number the applications to arguments that share a serial name by the arguments whatever the order`(
        order: String,
    ) {
        // Arrange
        val serializer = if (order == "shapeFirst") CratesShapeFirst.serializer() else CratesEventFirst.serializer()

        // Act
        val root = Json.parseToJsonElement(schemaOf(serializer)).jsonObject

        // Assert
        val (shapeKey, shapeCrate) = root.definitionOf("a")
        val (eventKey, eventCrate) = root.definitionOf("b")
        val shapeItem = root.definitions().getValue(shapeCrate.refOfProperty("value")).jsonObject
        val eventItem = root.definitions().getValue(eventCrate.refOfProperty("value")).jsonObject
        listOf(shapeKey, eventKey) shouldBe listOf("Crate_of_item_and_2", "Crate_of_item_and_1")
        shapeItem.propertyNames() shouldBe setOf("shape")
        eventItem.propertyNames() shouldBe setOf("event")
    }

    @ParameterizedTest
    @ValueSource(strings = ["firstPairsFirst", "secondPairsFirst"])
    fun `should number the coinciding applications of distinct types in the order of the types`(order: String) {
        // Arrange
        val serializer = if (order == "firstPairsFirst") FirstPairsFirst.serializer() else SecondPairsFirst.serializer()

        // Act
        val root = Json.parseToJsonElement(schemaOf(serializer)).jsonObject

        // Assert
        assertSoftly(root) {
            definitionOf("a").first shouldBe "Pair_of_String_and_1"
            definitionOf("c").first shouldBe "Pair_of_String_and_2"
            definitionOf("b").first shouldBe "Pair_of_Int_and_1"
            definitionOf("d").first shouldBe "Pair_of_Int_and_2"
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["pFirst", "qFirst"])
    fun `should keep applications to classes that share a serial name and element types apart`(order: String) {
        // Arrange
        val serializer = if (order == "pFirst") WrapsPFirst.serializer() else WrapsQFirst.serializer()
        val schema = schemaOf(serializer)

        // Act
        val root = Json.parseToJsonElement(schema).jsonObject

        // Assert
        val (pKey, pWrap) = root.definitionOf("a")
        val (qKey, qWrap) = root.definitionOf("b")
        assertSoftly(root) {
            listOf(pKey, qKey) shouldBe listOf("Wrap_of_inner_and_1", "Wrap_of_inner_and_2")
            pWrap.refOfProperty("v") shouldBe "inner"
            qWrap.refOfProperty("v") shouldBe "inner_2"
            definitions().getValue("inner").jsonObject.propertyNames() shouldBe setOf("p")
            definitions().getValue("inner_2").jsonObject.propertyNames() shouldBe setOf("q")
            definitions().keys shouldContainExactlyInAnyOrder listOf(pKey, qKey, "inner", "inner_2")
        }
        validatorOf(schema).errorsOf("""{"a":{"v":{"p":1}},"b":{"v":{"q":1}}}""").shouldBeEmpty()
    }

    @ParameterizedTest
    @ValueSource(strings = ["pFirst", "qFirst"])
    fun `should keep applications to lists of classes that share a serial name and element types apart`(
        order: String,
    ) {
        // Arrange
        val serializer = if (order == "pFirst") ListWrapsPFirst.serializer() else ListWrapsQFirst.serializer()
        val schema = schemaOf(serializer)

        // Act
        val root = Json.parseToJsonElement(schema).jsonObject

        // Assert
        assertSoftly(root) {
            definitionOf("a").first shouldBe "Wrap_of_List_of_inner_and_1"
            definitionOf("b").first shouldBe "Wrap_of_List_of_inner_and_2"
            definitions().keys shouldContainExactlyInAnyOrder
                listOf("Wrap_of_List_of_inner_and_1", "Wrap_of_List_of_inner_and_2", "inner", "inner_2")
        }
        validatorOf(schema).errorsOf("""{"a":{"v":[{"p":1}]},"b":{"v":[{"q":1}]}}""").shouldBeEmpty()
    }

    @ParameterizedTest
    @ValueSource(strings = ["outersAlone", "boxesBeforeOuters", "boxesAfterOuters"])
    fun `should keep nested applications to classes that share a serial name apart whatever the property order`(
        holder: String,
    ) {
        // Arrange
        val p = InnerP(1)
        val q = InnerQ(2)
        val outerP = Outer(Wrap(p))
        val outerQ = Outer(Wrap(q))
        val cases =
            when (holder) {
                "outersAlone" -> {
                    listOf(
                        schemaAndPayload(OutersPFirst.serializer(), OutersPFirst(outerP, outerQ)),
                        schemaAndPayload(OutersQFirst.serializer(), OutersQFirst(outerQ, outerP)),
                    )
                }

                "boxesBeforeOuters" -> {
                    listOf(
                        schemaAndPayload(
                            BoxesBeforeOutersPFirst.serializer(),
                            BoxesBeforeOutersPFirst(Wrap(p), Wrap(q), outerP, outerQ),
                        ),
                        schemaAndPayload(
                            BoxesBeforeOutersQFirst.serializer(),
                            BoxesBeforeOutersQFirst(Wrap(q), Wrap(p), outerQ, outerP),
                        ),
                    )
                }

                else -> {
                    listOf(
                        schemaAndPayload(
                            BoxesAfterOutersPFirst.serializer(),
                            BoxesAfterOutersPFirst(outerP, outerQ, Wrap(p), Wrap(q)),
                        ),
                        schemaAndPayload(
                            BoxesAfterOutersQFirst.serializer(),
                            BoxesAfterOutersQFirst(outerQ, outerP, Wrap(q), Wrap(p)),
                        ),
                    )
                }
            }

        // Act
        val roots = cases.map { Json.parseToJsonElement(it.first).jsonObject }

        // Assert
        roots.forEach { root ->
            assertSoftly(root) {
                definitions().size shouldBe 6
                definitionAt("a", "box", "v").propertyNames() shouldBe setOf("p")
                definitionAt("b", "box", "v").propertyNames() shouldBe setOf("q")
            }
        }
        roots.map { it.definitions().keys }.distinct().size shouldBe 1
        cases.forEach { (schema, payload) -> validatorOf(schema).errorsOf(payload).shouldBeEmpty() }
    }

    @ParameterizedTest
    @ValueSource(strings = ["direct", "nested"])
    fun `should keep wrappers that share a serial name apart whatever the property order`(form: String) {
        // Arrange
        val wrapperP = WrapperP(InnerP(1))
        val wrapperQ = WrapperQ(InnerQ(2))
        val direct = form == "direct"
        val cases =
            if (direct) {
                listOf(
                    schemaAndPayload(DirectWrappersPFirst.serializer(), DirectWrappersPFirst(wrapperP, wrapperQ)),
                    schemaAndPayload(DirectWrappersQFirst.serializer(), DirectWrappersQFirst(wrapperQ, wrapperP)),
                )
            } else {
                listOf(
                    schemaAndPayload(
                        NestedWrappersPFirst.serializer(),
                        NestedWrappersPFirst(Wrap(wrapperP), Wrap(wrapperQ)),
                    ),
                    schemaAndPayload(
                        NestedWrappersQFirst.serializer(),
                        NestedWrappersQFirst(Wrap(wrapperQ), Wrap(wrapperP)),
                    ),
                )
            }
        val path = if (direct) arrayOf("v") else arrayOf("v", "v")

        // Act
        val roots = cases.map { Json.parseToJsonElement(it.first).jsonObject }

        // Assert
        roots.forEach { root ->
            assertSoftly(root) {
                definitions().size shouldBe if (direct) 4 else 6
                definitionAt("a", *path).propertyNames() shouldBe setOf("p")
                definitionAt("b", *path).propertyNames() shouldBe setOf("q")
            }
        }
        roots.map { it.definitions().keys }.distinct().size shouldBe 1
        cases.forEach { (schema, payload) -> validatorOf(schema).errorsOf(payload).shouldBeEmpty() }
    }

    @ParameterizedTest
    @ValueSource(strings = ["direct", "nested"])
    fun `should keep value classes that share a serial name apart whatever the property order`(form: String) {
        // Arrange
        val valueP = ValueP(InnerP(1))
        val valueQ = ValueQ(InnerQ(2))
        val direct = form == "direct"
        val cases =
            if (direct) {
                listOf(
                    schemaAndPayload(DirectValuesPFirst.serializer(), DirectValuesPFirst(valueP, valueQ)),
                    schemaAndPayload(DirectValuesQFirst.serializer(), DirectValuesQFirst(valueQ, valueP)),
                )
            } else {
                listOf(
                    schemaAndPayload(NestedValuesPFirst.serializer(), NestedValuesPFirst(Wrap(valueP), Wrap(valueQ))),
                    schemaAndPayload(NestedValuesQFirst.serializer(), NestedValuesQFirst(Wrap(valueQ), Wrap(valueP))),
                )
            }
        val path = if (direct) emptyArray() else arrayOf("v")

        // Act
        val roots = cases.map { Json.parseToJsonElement(it.first).jsonObject }

        // Assert
        roots.forEach { root ->
            assertSoftly(root) {
                definitions().size shouldBe if (direct) 2 else 4
                definitionAt("a", *path).propertyNames() shouldBe setOf("p")
                definitionAt("b", *path).propertyNames() shouldBe setOf("q")
            }
        }
        roots.map { it.definitions().keys }.distinct().size shouldBe 1
        cases.forEach { (schema, payload) -> validatorOf(schema).errorsOf(payload).shouldBeEmpty() }
    }

    @ParameterizedTest
    @ValueSource(strings = ["objectFirst", "classFirst"])
    fun `should keep an object and a class with one serial name and no properties apart`(order: String) {
        // Arrange
        val serializer = if (order == "objectFirst") ObjectFirstHolder.serializer() else ClassFirstHolder.serializer()

        // Act
        val root = Json.parseToJsonElement(schemaOf(serializer)).jsonObject

        // Assert
        assertSoftly(root) {
            listOf(definitionOf("a").first, definitionOf("b").first) shouldBe listOf("Mark_2", "Mark")
            definitions().keys shouldContainExactlyInAnyOrder listOf("Mark", "Mark_2")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["enumFirst", "classFirst"])
    fun `should keep an enum and a class with one serial name and equal element names apart`(order: String) {
        // Arrange
        val serializer = if (order == "enumFirst") EnumFirstHolder.serializer() else TagClassFirstHolder.serializer()

        // Act
        val root = Json.parseToJsonElement(schemaOf(serializer)).jsonObject

        // Assert
        val (enumKey, enumDefinition) = root.definitionOf("a")
        val (classKey, classDefinition) = root.definitionOf("b")
        listOf(enumKey, classKey) shouldBe listOf("Tag_2", "Tag")
        enumDefinition.getValue("enum").jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("x", "y")
        classDefinition.propertyNames() shouldBe setOf("x", "y")
    }

    @Test
    fun `should share a definition between sealed types with one serial name and the same subtypes in any order`() {
        // Arrange
        val root = Json.parseToJsonElement(schemaOf(SealedOrderHolder.serializer())).jsonObject

        // Act
        val keys = listOf(root.definitionOf("a").first, root.definitionOf("b").first)

        // Assert
        keys shouldBe listOf("S", "S")
        root.definitions().keys shouldContainExactlyInAnyOrder listOf("S", "alpha", "beta")
    }

    //endregion

    //region Renaming

    @Test
    fun `should share a definition between classes with equal serial names, kinds and element names`() {
        // Arrange
        val root = Json.parseToJsonElement(schemaOf(WrapHolder.serializer())).jsonObject

        // Act
        val keys = listOf(root.definitionOf("a").first, root.definitionOf("b").first)

        // Assert
        keys shouldBe listOf("Wrap", "Wrap")
        root.definitions().keys shouldContainExactlyInAnyOrder listOf("Wrap", "In")
    }

    @Test
    fun `should refuse a renaming that merges two types`() {
        // Arrange
        val node = ObjectNode(name = "n", properties = emptyList())
        val graph =
            TypeGraph(
                root = TypeRef.Ref(TypeId("a")),
                nodes = mapOf(TypeId("a") to node, TypeId("b") to node),
            )

        // Act
        val mergingRenaming = mapOf(TypeId("a") to TypeId("c"), TypeId("b") to TypeId("c"))
        val error = shouldThrow<IllegalStateException> { graph.renameIds(mergingRenaming) }

        // Assert
        error.message shouldBe "Renaming would merge distinct types into one node: a, b -> c"
    }

    //endregion

    //region Sealed subtypes that are not classes

    @Test
    fun `should fail clearly when a sealed subtype is a value class over a primitive`() {
        // Act
        val error = shouldThrow<IllegalStateException> { schemaOf(Wrapped.serializer()) }

        // Assert
        error.message shouldBe
            "Sealed subtype 'wrapped.text' has no definition of its own. Sealed subtypes must be classes or " +
            "objects: value classes over non-class types, primitives and deeply nested generic applications are " +
            "not supported."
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
