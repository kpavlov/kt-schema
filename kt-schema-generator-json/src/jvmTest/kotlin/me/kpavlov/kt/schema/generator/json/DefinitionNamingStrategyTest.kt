@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.Discriminator
import me.kpavlov.kt.schema.generator.core.ir.ObjectNode
import me.kpavlov.kt.schema.generator.core.ir.PolymorphicNode
import me.kpavlov.kt.schema.generator.core.ir.SubtypeRef
import me.kpavlov.kt.schema.generator.core.ir.TypeGraph
import me.kpavlov.kt.schema.generator.core.ir.TypeId
import me.kpavlov.kt.schema.generator.core.ir.TypeNode
import me.kpavlov.kt.schema.generator.core.ir.TypeRef
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test

class DefinitionNamingStrategyTest {
    private fun obj(name: String) = ObjectNode(name = name, properties = emptyList())

    private fun sealedParent(
        name: String,
        vararg subtypes: String,
        wireNames: Map<String, String> = emptyMap(),
    ) = PolymorphicNode(
        name = name,
        subtypes = subtypes.map { SubtypeRef(TypeId(it), discriminatorValue = wireNames[it]) },
        discriminator = Discriminator(name = "type"),
    )

    private fun graphOf(vararg nodes: Pair<String, TypeNode>): TypeGraph {
        val byId = nodes.associate { (id, node) -> TypeId(id) to node }
        return TypeGraph(root = TypeRef.Ref(byId.keys.first()), nodes = byId)
    }

    private fun Map<TypeId, String>.byValue(): Map<String, String> = mapKeys { it.key.value }

    private val twoParentsWithSameSubtypeName =
        graphOf(
            "a.Shape" to sealedParent("a.Shape", "a.Shape.Item"),
            "a.Event" to sealedParent("a.Event", "a.Event.Item"),
            "a.Shape.Item" to obj("item"),
            "a.Event.Item" to obj("item"),
        )

    @Test
    fun `should qualify a clashing explicit name by its only parent`() {
        // Act
        val names = twoParentsWithSameSubtypeName.jsonTypeNames(DefinitionNamingStrategy.Qualified)

        // Assert
        names.byValue() shouldBe
            mapOf(
                "a.Shape" to "a.Shape",
                "a.Event" to "a.Event",
                "a.Shape.Item" to "Shape.item",
                "a.Event.Item" to "Event.item",
            )
    }

    @Test
    fun `should qualify a clashing explicit name by its only parent with short names`() {
        // Act
        val names = twoParentsWithSameSubtypeName.jsonTypeNames(DefinitionNamingStrategy.Short)

        // Assert
        names.byValue() shouldBe
            mapOf(
                "a.Shape" to "Shape",
                "a.Event" to "Event",
                "a.Shape.Item" to "Shape.item",
                "a.Event.Item" to "Event.item",
            )
    }

    @Test
    fun `should keep an explicit name that does not clash`() {
        // Arrange
        val graph =
            graphOf(
                "a.Shape" to sealedParent("a.Shape", "a.Shape.Item"),
                "a.Shape.Item" to obj("item"),
            )

        // Act
        val names = graph.jsonTypeNames(DefinitionNamingStrategy.Qualified)

        // Assert
        names.getValue(TypeId("a.Shape.Item")) shouldBe "item"
    }

    @Test
    fun `should not qualify the name of a type that has several parents`() {
        // Arrange
        val graph =
            graphOf(
                "a.Shape" to sealedParent("a.Shape", "a.Item"),
                "a.Event" to sealedParent("a.Event", "a.Item"),
                "a.Third" to sealedParent("a.Third", "a.Other"),
                "a.Item" to obj("item"),
                "a.Other" to obj("item"),
            )

        // Act
        val names = graph.jsonTypeNames(DefinitionNamingStrategy.Qualified)

        // Assert
        assertSoftly(names) {
            getValue(TypeId("a.Item")) shouldBe "item"
            getValue(TypeId("a.Other")) shouldBe "Third.item"
        }
    }

    @Test
    fun `should pass the type, its explicit name, parents and default candidates to the strategy`() {
        // Arrange
        val contexts = mutableMapOf<String, DefinitionNamingContext>()
        val strategy =
            DefinitionNamingStrategy { context ->
                contexts[context.id.value] = context
                context.defaultCandidates
            }

        // Act
        twoParentsWithSameSubtypeName.jsonTypeNames(strategy)

        // Assert
        assertSoftly(contexts.getValue("a.Shape.Item")) {
            explicitName shouldBe "item"
            parentNames shouldBe listOf("Shape")
            defaultCandidates shouldBe listOf("item")
        }
        assertSoftly(contexts.getValue("a.Shape")) {
            explicitName shouldBe null
            parentNames shouldBe emptyList()
            defaultCandidates shouldBe listOf("a.Shape")
        }
    }

    @Test
    fun `should use the candidates of a custom strategy`() {
        // Arrange
        val graph =
            graphOf(
                "com.acme.Payload" to obj("com.acme.Payload"),
                "com.acme.billing.Invoice" to obj("com.acme.billing.Invoice"),
            )
        val stripAcme =
            DefinitionNamingStrategy { context -> context.defaultCandidates.map { it.removePrefix("com.acme.") } }

        // Act
        val names = graph.jsonTypeNames(stripAcme)

        // Assert
        names.byValue() shouldBe mapOf("com.acme.Payload" to "Payload", "com.acme.billing.Invoice" to "billing.Invoice")
    }

    @Test
    fun `should still produce unique names for a strategy that returns the same name for every type`() {
        // Arrange
        val graph = graphOf("a.X" to obj("a.X"), "b.Y" to obj("b.Y"), "c.Z" to obj("c.Z"))

        // Act
        val names = graph.jsonTypeNames(DefinitionNamingStrategy { listOf("Same", "Same") })

        // Assert
        names.byValue() shouldBe mapOf("a.X" to "Same", "b.Y" to "Same_2", "c.Z" to "Same_3")
    }

    @Test
    fun `should advance to the next candidate of a custom strategy on a clash`() {
        // Arrange
        val graph = graphOf("a.X" to obj("a.X"), "b.Y" to obj("b.Y"))
        val strategy =
            DefinitionNamingStrategy { context ->
                listOf("Same", "Same.${context.defaultCandidates.first().substringAfterLast('.')}")
            }

        // Act
        val names = graph.jsonTypeNames(strategy)

        // Assert
        names.byValue() shouldBe mapOf("a.X" to "Same.X", "b.Y" to "Same.Y")
    }

    @Test
    fun `should ignore duplicate candidates when advancing on a clash`() {
        // Arrange
        val graph = graphOf("a.X" to obj("a.X"), "b.Y" to obj("b.Y"))
        val strategy =
            DefinitionNamingStrategy { context ->
                if (context.id.value == "a.X") listOf("A", "A", "B") else listOf("A", "B")
            }

        // Act
        val names = graph.jsonTypeNames(strategy)

        // Assert
        names.byValue() shouldBe mapOf("a.X" to "B", "b.Y" to "B_2")
    }

    @Test
    fun `should number types that end up on one name and leave an earlier candidate unused`() {
        // Arrange
        val graph = graphOf("a.A" to obj("a.A"), "a.B" to obj("a.B"), "a.C" to obj("a.C"))
        val strategy =
            DefinitionNamingStrategy { context ->
                if (context.id.value == "a.C") listOf("Y") else listOf("X", "Y")
            }

        // Act
        val names = graph.jsonTypeNames(strategy)

        // Assert
        names.byValue() shouldBe mapOf("a.A" to "Y", "a.B" to "Y_2", "a.C" to "Y_3")
    }

    @Test
    fun `should fail when a strategy returns no candidates`() {
        val graph = graphOf("a.X" to obj("a.X"))

        val error = shouldThrow<IllegalStateException> { graph.jsonTypeNames(DefinitionNamingStrategy { emptyList() }) }

        error.message shouldStartWith "DefinitionNamingStrategy returned no candidates for 'a.X'"
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "  "])
    fun `should fail when a strategy returns a blank candidate`(blank: String) {
        val graph = graphOf("a.X" to obj("a.X"))

        val error =
            shouldThrow<IllegalStateException> { graph.jsonTypeNames(DefinitionNamingStrategy { listOf("X", blank) }) }

        error.message shouldStartWith "DefinitionNamingStrategy returned a blank candidate for 'a.X'"
    }

    @Test
    fun `should name the explicit name, not an internal id, when a strategy returns no candidates`() {
        // Arrange
        val graph = graphOf("\u00001\u0000Shared" to obj("Shared"))

        // Act
        val error = shouldThrow<IllegalStateException> { graph.jsonTypeNames(DefinitionNamingStrategy { emptyList() }) }

        // Assert
        assertSoftly(error.message.shouldNotBeNull()) {
            shouldContain("'Shared'")
            shouldNotContain("\u0000")
        }
    }

    @Test
    fun `should name the explicit name, not an internal id, when a strategy returns a blank candidate`() {
        // Arrange
        val graph = graphOf("\u00001\u0000Shared" to obj("Shared"))

        // Act
        val error = shouldThrow<IllegalStateException> { graph.jsonTypeNames(DefinitionNamingStrategy { listOf(" ") }) }

        // Assert
        assertSoftly(error.message.shouldNotBeNull()) {
            shouldContain("'Shared'")
            shouldNotContain("\u0000")
        }
    }

    @Test
    fun `should print the explicit name, not an internal id, in a naming context`() {
        // Arrange
        val context =
            DefinitionNamingContext(
                id = TypeId("\u00001\u0000Shared"),
                explicitName = "Shared",
                parentNames = listOf("Event"),
                defaultCandidates = listOf("Shared"),
            )

        // Act
        val text = context.toString()

        // Assert
        text shouldBe
            "DefinitionNamingContext(id=Shared, explicitName=Shared, parentNames=[Event], " +
            "defaultCandidates=[Shared])"
    }

    @Test
    fun `should fail when two subtypes of one sealed type share a wire name`() {
        // Arrange
        val graph =
            graphOf(
                "a.Shape" to
                    sealedParent(
                        "a.Shape",
                        "a.Shape.B",
                        "a.Shape.C",
                        wireNames = mapOf("a.Shape.B" to "same", "a.Shape.C" to "same"),
                    ),
                "a.Shape.B" to obj("same"),
                "a.Shape.C" to obj("same"),
            )

        // Act
        val error = shouldThrow<IllegalStateException> { graph.jsonTypeNames(DefinitionNamingStrategy.Qualified) }

        // Assert
        error.message shouldBe
            "Type name 'same' is used by multiple declarations: a.Shape.B, a.Shape.C. " +
            "Give them distinct @JsonTypeName/@SerialName values."
    }

    @Test
    fun `should fail when two subtypes without a discriminator value share an explicit node name`() {
        // Arrange
        val graph =
            graphOf(
                "a.Shape" to sealedParent("a.Shape", "a.Shape.B", "a.Shape.C"),
                "a.Shape.B" to obj("same"),
                "a.Shape.C" to obj("same"),
            )

        // Act
        val error = shouldThrow<IllegalStateException> { graph.jsonTypeNames(DefinitionNamingStrategy.Qualified) }

        // Assert
        error.message shouldBe
            "Type name 'same' is used by multiple declarations: a.Shape.B, a.Shape.C. " +
            "Give them distinct @JsonTypeName/@SerialName values."
    }

    @Test
    fun `should fail instead of numbering a subtype without a wire value`() {
        // Arrange
        val graph =
            graphOf(
                "rig.Holder" to obj("rig.Holder"),
                "rig.Aaa" to obj("rig.Base.Sub"),
                "rig.Base" to sealedParent("rig.Base", "rig.Base.Sub"),
                "rig.Base.Sub" to obj("rig.Base.Sub"),
            )

        // Act
        val error = shouldThrow<IllegalStateException> { graph.jsonTypeNames(DefinitionNamingStrategy.Qualified) }

        // Assert
        error.message shouldBe
            "Type name 'rig.Base.Sub' is used by multiple declarations: rig.Aaa, rig.Base.Sub. " +
            "Give them distinct @JsonTypeName/@SerialName values or distinct candidates in the naming strategy."
    }

    @Test
    fun `should fail when a strategy gives unannotated subtypes of different parents the same name`() {
        // Arrange
        val graph =
            graphOf(
                "a.Shape" to sealedParent("a.Shape", "a.Foo"),
                "b.Event" to sealedParent("b.Event", "b.Foo"),
                "a.Foo" to obj("a.Foo"),
                "b.Foo" to obj("b.Foo"),
            )
        val simpleNames = DefinitionNamingStrategy { context -> listOf(context.id.value.substringAfterLast('.')) }

        // Act
        val error = shouldThrow<IllegalStateException> { graph.jsonTypeNames(simpleNames) }

        // Assert
        error.message shouldBe
            "Type name 'Foo' is used by multiple declarations: a.Foo, b.Foo. " +
            "Give them distinct @JsonTypeName/@SerialName values or distinct candidates in the naming strategy."
    }

    @Test
    fun `should still number a subtype that has its own wire value`() {
        // Arrange
        val graph =
            graphOf(
                "a.Shape" to sealedParent("a.Shape", "a.Foo", wireNames = mapOf("a.Foo" to "foo")),
                "b.Event" to sealedParent("b.Event", "b.Foo", wireNames = mapOf("b.Foo" to "foo")),
                "a.Foo" to obj("a.Foo"),
                "b.Foo" to obj("b.Foo"),
            )
        val simpleNames = DefinitionNamingStrategy { context -> listOf(context.id.value.substringAfterLast('.')) }

        // Act
        val names = graph.jsonTypeNames(simpleNames)

        // Assert
        names.byValue().filterKeys { it.endsWith(".Foo") } shouldBe mapOf("a.Foo" to "Foo", "b.Foo" to "Foo_2")
    }
}
