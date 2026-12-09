@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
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
        names.getValue(TypeId("a.Item")) shouldBe "item"
        names.getValue(TypeId("a.Other")) shouldBe "Third.item"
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
        val item = contexts.getValue("a.Shape.Item")
        item.explicitName shouldBe "item"
        item.parentNames shouldBe listOf("Shape")
        item.defaultCandidates shouldBe listOf("item")
        val shape = contexts.getValue("a.Shape")
        shape.explicitName shouldBe null
        shape.parentNames shouldBe emptyList()
        shape.defaultCandidates shouldBe listOf("a.Shape")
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
                listOf("Same", "Same.${context.id.value.substringAfterLast('.')}")
            }

        // Act
        val names = graph.jsonTypeNames(strategy)

        // Assert
        names.byValue() shouldBe mapOf("a.X" to "Same.X", "b.Y" to "Same.Y")
    }

    @Test
    fun `should fail when a strategy returns no candidates`() {
        val graph = graphOf("a.X" to obj("a.X"))

        val error = shouldThrow<IllegalStateException> { graph.jsonTypeNames(DefinitionNamingStrategy { emptyList() }) }

        error.message shouldStartWith "DefinitionNamingStrategy returned no candidates for 'a.X'"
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
    fun `should resolve built-in strategies like the boolean flag`() {
        val graph = twoParentsWithSameSubtypeName

        graph.jsonTypeNames(shortNames = false) shouldBe graph.jsonTypeNames(DefinitionNamingStrategy.Qualified)
        graph.jsonTypeNames(shortNames = true) shouldBe graph.jsonTypeNames(DefinitionNamingStrategy.Short)
    }
}
