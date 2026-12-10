@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json

import io.kotest.matchers.shouldBe
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.Discriminator
import me.kpavlov.kt.schema.generator.core.ir.ObjectNode
import me.kpavlov.kt.schema.generator.core.ir.PolymorphicNode
import me.kpavlov.kt.schema.generator.core.ir.SubtypeRef
import me.kpavlov.kt.schema.generator.core.ir.TypeGraph
import me.kpavlov.kt.schema.generator.core.ir.TypeId
import me.kpavlov.kt.schema.generator.core.ir.TypeNode
import me.kpavlov.kt.schema.generator.core.ir.TypeRef
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JsonTypeNamesTest {
    /** (id, requested name); a name equal to the id means FQN-derived. */
    private fun graphOf(vararg entries: Pair<String, String>): TypeGraph {
        val nodes: Map<TypeId, TypeNode> =
            entries.associate { (id, name) -> TypeId(id) to ObjectNode(name = name, properties = emptyList()) }
        return TypeGraph(root = TypeRef.Ref(nodes.keys.minBy { it.value }), nodes = nodes)
    }

    fun cases(): List<Arguments> =
        buildList {
            addAll(plainCases())
            addAll(genericNameCases())
            addAll(genericCollisionCases())
            addAll(duplicateNameCases())
        }

    private fun plainCases(): List<Arguments> =
        listOf(
            Arguments.of(
                "short off keeps FQNs",
                false,
                listOf("com.acme.Payload" to "com.acme.Payload"),
                mapOf("com.acme.Payload" to "com.acme.Payload"),
            ),
            Arguments.of(
                "short off keeps a unique override",
                false,
                listOf("a.X" to "Thing", "b.Y" to "b.Y"),
                mapOf("a.X" to "Thing", "b.Y" to "b.Y"),
            ),
            Arguments.of(
                "simple name",
                true,
                listOf("com.acme.Payload" to "com.acme.Payload"),
                mapOf("com.acme.Payload" to "Payload"),
            ),
            Arguments.of(
                "suffix expanded on collision",
                true,
                listOf("a.ResultA.Success" to "a.ResultA.Success", "b.ResultB.Success" to "b.ResultB.Success"),
                mapOf("a.ResultA.Success" to "ResultA.Success", "b.ResultB.Success" to "ResultB.Success"),
            ),
            Arguments.of(
                "full id fallback",
                true,
                listOf("a.x.Item" to "a.x.Item", "b.x.Item" to "b.x.Item"),
                mapOf("a.x.Item" to "a.x.Item", "b.x.Item" to "b.x.Item"),
            ),
            Arguments.of(
                "unique override kept as is",
                true,
                listOf("c.Z" to "Thing", "a.X" to "a.X"),
                mapOf("c.Z" to "Thing", "a.X" to "X"),
            ),
            Arguments.of(
                "override colliding with a short name",
                true,
                listOf("com.acme.Payload" to "com.acme.Payload", "x.Other" to "Payload"),
                mapOf("com.acme.Payload" to "acme.Payload", "x.Other" to "Payload"),
            ),
            Arguments.of(
                "override containing dots is not shortened",
                true,
                listOf("a.X" to "my.Name"),
                mapOf("a.X" to "my.Name"),
            ),
        )

    private fun genericNameCases(): List<Arguments> =
        listOf(
            Arguments.of(
                "generic arguments are appended to the full id",
                false,
                listOf("com.acme.Box<kotlin.String>" to "com.acme.Box<kotlin.String>"),
                mapOf("com.acme.Box<kotlin.String>" to "com.acme.Box_of_String"),
            ),
            Arguments.of(
                "generic arguments are appended to the short name",
                true,
                listOf("com.acme.Box<kotlin.String>" to "com.acme.Box<kotlin.String>"),
                mapOf("com.acme.Box<kotlin.String>" to "Box_of_String"),
            ),
            Arguments.of(
                "nested, several and nullable arguments",
                true,
                listOf(
                    "a.Pair<kotlin.String,a.Box<kotlin.collections.List<kotlin.Int>>>" to
                        "a.Pair<kotlin.String,a.Box<kotlin.collections.List<kotlin.Int>>>",
                    "a.Box<kotlin.String?>" to "a.Box<kotlin.String?>",
                ),
                mapOf(
                    "a.Pair<kotlin.String,a.Box<kotlin.collections.List<kotlin.Int>>>" to
                        "Pair_of_String_and_Box_of_List_of_Int",
                    "a.Box<kotlin.String?>" to "Box_of_nullable_String",
                ),
            ),
            Arguments.of(
                "explicit name on an applied id is kept as is",
                true,
                listOf("a.Box<kotlin.String>" to "Thing"),
                mapOf("a.Box<kotlin.String>" to "Thing"),
            ),
        )

    private fun genericCollisionCases(): List<Arguments> =
        listOf(
            Arguments.of(
                "same argument name in different packages expands every name, short off",
                false,
                listOf("p.Box<a.User>" to "p.Box<a.User>", "p.Box<b.User>" to "p.Box<b.User>"),
                mapOf("p.Box<a.User>" to "p.Box_of_a.User", "p.Box<b.User>" to "p.Box_of_b.User"),
            ),
            Arguments.of(
                "same argument name in different packages expands every name, short on",
                true,
                listOf("p.Box<a.User>" to "p.Box<a.User>", "p.Box<b.User>" to "p.Box<b.User>"),
                mapOf("p.Box<a.User>" to "p.Box_of_a.User", "p.Box<b.User>" to "p.Box_of_b.User"),
            ),
            Arguments.of(
                "generic without a clash keeps its short name next to a clashing one",
                true,
                listOf(
                    "p.Box<a.User>" to "p.Box<a.User>",
                    "p.Box<b.User>" to "p.Box<b.User>",
                    "p.Box<kotlin.String>" to "p.Box<kotlin.String>",
                ),
                mapOf(
                    "p.Box<a.User>" to "p.Box_of_a.User",
                    "p.Box<b.User>" to "p.Box_of_b.User",
                    "p.Box<kotlin.String>" to "Box_of_String",
                ),
            ),
            Arguments.of(
                "same-named classes of different arity are told apart by package",
                true,
                listOf(
                    "p.Pair<x.Box<k.A>,k.B>" to "p.Pair<x.Box<k.A>,k.B>",
                    "p.Pair<y.Box<k.A,k.B>>" to "p.Pair<y.Box<k.A,k.B>>",
                ),
                mapOf(
                    "p.Pair<x.Box<k.A>,k.B>" to "p.Pair_of_x.Box_of_k.A_and_k.B",
                    "p.Pair<y.Box<k.A,k.B>>" to "p.Pair_of_y.Box_of_k.A_and_k.B",
                ),
            ),
            Arguments.of(
                "generic name colliding with a plain class escalates the generic one",
                false,
                listOf("a.Box<kotlin.String>" to "a.Box<kotlin.String>", "a.Box_of_String" to "a.Box_of_String"),
                mapOf("a.Box<kotlin.String>" to "a.Box_of_kotlin.String", "a.Box_of_String" to "a.Box_of_String"),
            ),
        )

    private fun duplicateNameCases(): List<Arguments> =
        listOf(
            Arguments.of(
                "duplicate overrides get a numeric suffix by id order",
                false,
                listOf("a.TextValue" to "Shared", "a.CountValue" to "Shared"),
                mapOf("a.CountValue" to "Shared", "a.TextValue" to "Shared_2"),
            ),
            Arguments.of(
                "duplicate overrides get a numeric suffix with short names",
                true,
                listOf("a.TextValue" to "Shared", "a.CountValue" to "Shared"),
                mapOf("a.CountValue" to "Shared", "a.TextValue" to "Shared_2"),
            ),
            Arguments.of(
                "one explicit name on two applications of a generic class",
                true,
                listOf("a.Box<kotlin.String>" to "Shared", "a.Box<kotlin.Int>" to "Shared"),
                mapOf("a.Box<kotlin.Int>" to "Shared", "a.Box<kotlin.String>" to "Shared_2"),
            ),
            Arguments.of(
                "override equal to another node's full id",
                false,
                listOf("com.example.X" to "com.example.X", "com.example.W" to "com.example.X"),
                mapOf("com.example.W" to "com.example.X", "com.example.X" to "com.example.X_2"),
            ),
            Arguments.of(
                "suffix skips a name that is taken",
                false,
                listOf("a.A" to "Shared", "a.B" to "Shared", "a.C" to "Shared_2"),
                mapOf("a.A" to "Shared", "a.B" to "Shared_3", "a.C" to "Shared_2"),
            ),
        )

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `should resolve names independently of insertion order`(
        @Suppress("UNUSED_PARAMETER") title: String,
        shortNames: Boolean,
        entries: List<Pair<String, String>>,
        expected: Map<String, String>,
    ) {
        // When
        val naming = if (shortNames) DefinitionNamingStrategy.Short else DefinitionNamingStrategy.Qualified
        val forward = graphOf(*entries.toTypedArray()).jsonTypeNames(naming)
        val reversed = graphOf(*entries.reversed().toTypedArray()).jsonTypeNames(naming)

        // Then
        forward.mapKeys { it.key.value } shouldBe expected
        reversed.mapKeys { it.key.value } shouldBe expected
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "com.acme.Payload|#/\$defs/com.acme.Payload",
            "com.acme.Outer\$Inner|#/\$defs/com.acme.Outer\$Inner",
            "pkg.Box_of_nullable_Int_and_String|#/\$defs/pkg.Box_of_nullable_Int_and_String",
            "wire/child|#/\$defs/wire~1child",
            "a~b|#/\$defs/a~0b",
            "has space|#/\$defs/has%20space",
            "Shared#1|#/\$defs/Shared%231",
            "100%|#/\$defs/100%25",
            "café|#/\$defs/caf%C3%A9",
            "日本|#/\$defs/%E6%97%A5%E6%9C%AC",
            "smile\uD83D\uDE00|#/\$defs/smile%F0%9F%98%80",
        ],
    )
    fun `should encode a definition name as a JSON pointer in a URI fragment`(
        name: String,
        expected: String,
    ) {
        defRef(name) shouldBe expected
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "com.acme.Payload|com.acme.Payload",
            "a/b|a/b",
            "has space|has%20space",
            "Shared#1|Shared%231",
            "café|caf%C3%A9",
        ],
    )
    fun `should percent-encode a root id but keep a slash`(
        name: String,
        expected: String,
    ) {
        schemaId(name) shouldBe expected
    }

    @ParameterizedTest
    @CsvSource("a.First,leaf,leaf_2", "b.Second,leaf_2,leaf")
    fun `should let the root keep the name that other types share`(
        root: String,
        expectedFirst: String,
        expectedSecond: String,
    ) {
        // Arrange
        val nodes: Map<TypeId, TypeNode> =
            mapOf(
                TypeId("a.First") to ObjectNode(name = "leaf", properties = emptyList()),
                TypeId("b.Second") to ObjectNode(name = "leaf", properties = emptyList()),
            )
        val graph = TypeGraph(root = TypeRef.Ref(TypeId(root)), nodes = nodes)

        // Act
        val names = graph.jsonTypeNames().mapKeys { it.key.value }

        // Assert
        names shouldBe mapOf("a.First" to expectedFirst, "b.Second" to expectedSecond)
    }

    @Test
    fun `should name a subtype listed twice by its polymorphic type as if it were listed once`() {
        // Arrange
        fun graphWith(shapeSubtypes: List<String>): TypeGraph {
            fun parent(
                id: String,
                subtypes: List<String>,
            ) = PolymorphicNode(
                name = id,
                subtypes = subtypes.map { SubtypeRef(TypeId(it)) },
                discriminator = Discriminator(name = "type"),
            )
            val nodes =
                mapOf(
                    TypeId("a.Shape") to parent("a.Shape", shapeSubtypes),
                    TypeId("a.Event") to parent("a.Event", listOf("a.Event.Item")),
                    TypeId("a.Shape.Item") to ObjectNode(name = "item", properties = emptyList()),
                    TypeId("a.Event.Item") to ObjectNode(name = "item", properties = emptyList()),
                )
            return TypeGraph(root = TypeRef.Ref(TypeId("a.Shape")), nodes = nodes)
        }

        // Act
        val once = graphWith(listOf("a.Shape.Item")).jsonTypeNames()
        val twice = graphWith(listOf("a.Shape.Item", "a.Shape.Item")).jsonTypeNames()

        // Assert
        twice shouldBe once
        twice.mapKeys { it.key.value }.filterKeys { it.endsWith(".Item") } shouldBe
            mapOf("a.Shape.Item" to "Shape.item", "a.Event.Item" to "Event.item")
    }
}
