package me.kpavlov.kt.schema.generator.json.serialization

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.nonNullOriginal
import me.kpavlov.kt.schema.generator.core.InternalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.Discriminator
import me.kpavlov.kt.schema.generator.core.ir.ListNode
import me.kpavlov.kt.schema.generator.core.ir.MapNode
import me.kpavlov.kt.schema.generator.core.ir.ObjectNode
import me.kpavlov.kt.schema.generator.core.ir.PolymorphicNode
import me.kpavlov.kt.schema.generator.core.ir.SubtypeRef
import me.kpavlov.kt.schema.generator.core.ir.TypeGraph
import me.kpavlov.kt.schema.generator.core.ir.TypeId
import me.kpavlov.kt.schema.generator.core.ir.TypeNode
import me.kpavlov.kt.schema.generator.core.ir.TypeRef
import me.kpavlov.kt.schema.generator.core.ir.appliedTypeId

/**
 * Tells apart the applications of generic classes met while introspecting descriptors.
 *
 * A descriptor doesn't say which of its elements are type arguments, and all applications of a class share its serial
 * name. Descriptors of different applications are not equal though, as a generated descriptor's equality includes its
 * type parameters. So [idOf] hands out a provisional id per distinct descriptor of a type, and [finalIds] names the
 * types with more than one application after the elements that differ between them, e.g. `pkg.Box<kotlin.String>`.
 * A type used once keeps its id, so schemas without generic applications don't change.
 *
 * Labels are built from serial names, never from ids: an id is internal, see [INTERNAL_ID_SEPARATOR].
 *
 * Limitations: generic sealed hierarchies are not told apart, and applications that differ only below
 * [MAX_LABEL_DEPTH] levels of nested generic classes are numbered in the order they were met.
 */
@OptIn(ExperimentalSerializationApi::class, InternalSchemaGeneratorApi::class)
internal class GenericApplications(
    /** Returns the id of the type that [descriptor] is an application of, or `null` if it is not one met. */
    private val typeOf: (SerialDescriptor) -> TypeId?,
) {
    private val applications = mutableMapOf<TypeId, MutableList<SerialDescriptor>>()

    /** Returns the provisional id of [descriptor], an application of [type]: [type] itself for the first one. */
    fun idOf(
        descriptor: SerialDescriptor,
        type: TypeId,
    ): TypeId {
        val known = applications.getOrPut(type) { mutableListOf() }
        val original = descriptor.nonNullOriginal
        val index = known.indexOf(original).takeIf { it >= 0 } ?: known.size.also { known += original }
        return provisionalId(type, index)
    }

    /**
     * Returns the final id of every provisional id of a type with more than one application, which makes
     * the result independent of the order the applications were met in.
     */
    fun finalIds(): Map<TypeId, TypeId> {
        val labelled =
            applications
                .filterValues { it.size > 1 }
                .entries
                .sortedBy { it.key.value }
                .flatMap { (type, group) ->
                    val name = group.first().unwrapSerialName()
                    arguments(group).mapIndexed { index, args -> Triple(provisionalId(type, index), name, args) }
                }
        // Applications of distinct types that share a serial name may still coincide: number them.
        val coinciding = labelled.groupingBy { it.second to it.third }.eachCount()
        val numbers = mutableMapOf<Pair<String, List<String>>, Int>()
        return labelled.associate { (id, name, arguments) ->
            val key = name to arguments
            val label =
                if (coinciding.getValue(key) == 1) {
                    appliedTypeId(name, arguments)
                } else {
                    val number = (numbers[key] ?: 0) + 1
                    numbers[key] = number
                    appliedTypeId(name, arguments + number.toString())
                }
            id to label
        }
    }

    /**
     * Returns for each application in [group] the signatures of the elements that differ between its members, which
     * are the ones typed by a type parameter. Falls back to all elements if none differs.
     *
     * Applications that still coincide are numbered by [finalIds] in the order they were met. That only happens
     * when the difference is hidden infinitely deep, as in a polymorphically recursive class.
     */
    private fun arguments(group: List<SerialDescriptor>): List<List<String>> {
        val signatures = group.map { descriptor -> signatures(descriptor, listOf(descriptor)) }
        val elements = signatures.first().indices
        val varying = elements.filter { index -> signatures.map { it[index] }.distinct().size > 1 }
        return signatures.map { signature -> varying.ifEmpty { elements.toList() }.map(signature::get) }
    }

    private fun provisionalId(
        type: TypeId,
        index: Int,
    ) = if (index == 0) type else TypeId("$INTERNAL_ID_SEPARATOR$index$INTERNAL_ID_SEPARATOR${type.value}")

    private fun signatures(
        descriptor: SerialDescriptor,
        stack: List<SerialDescriptor>,
    ): List<String> = List(descriptor.elementsCount) { signature(descriptor.getElementDescriptor(it), stack) }

    private fun label(
        descriptor: SerialDescriptor,
        stack: List<SerialDescriptor>,
    ): String = appliedTypeId(descriptor.unwrapSerialName(), signatures(descriptor, stack)).value

    /** Names [descriptor] for use in a label; [stack] holds the labels being built, to cut recursive types. */
    private fun signature(
        descriptor: SerialDescriptor,
        stack: List<SerialDescriptor>,
    ): String {
        val original = descriptor.nonNullOriginal
        val name = original.unwrapSerialName()
        val base =
            when {
                original.kind == StructureKind.LIST -> {
                    appliedTypeId(LIST, listOf(signature(original.getElementDescriptor(0), stack))).value
                }

                original.kind == StructureKind.MAP -> {
                    appliedTypeId(MAP, List(2) { signature(original.getElementDescriptor(it), stack) }).value
                }

                applications[typeOf(original) ?: TypeId(name)].orEmpty().size > 1 &&
                    stack.size < MAX_LABEL_DEPTH &&
                    original !in stack -> {
                    label(original, stack + original)
                }

                else -> {
                    name
                }
            }
        return if (descriptor.isNullable) "$base?" else base
    }

    private companion object {
        const val LIST = "kotlin.collections.List"
        const val MAP = "kotlin.collections.Map"

        /** Bounds the nesting of a label: polymorphically recursive classes have descriptors without end. */
        const val MAX_LABEL_DEPTH = 4
    }
}

/**
 * Separates the parts of an id that the introspector makes up, which keeps it apart from every serial name: a
 * `@SerialName` can be anything, so an id such as `Box#2` could be one. A serial name containing this character is
 * not supported.
 *
 * ponytail: an id built from a serial name that contains U+0000 could clash with one of these; no real name does.
 */
internal const val INTERNAL_ID_SEPARATOR: Char = '\u0000'

/**
 * Returns this graph with the ids in [mapping] replaced, including the names of the objects they identify unless
 * [keepNames] is set.
 */
internal fun TypeGraph.renameIds(
    mapping: Map<TypeId, TypeId>,
    keepNames: Boolean = false,
): TypeGraph = if (mapping.isEmpty()) this else IdRenamer(mapping, keepNames).rename(this)

private class IdRenamer(
    private val mapping: Map<TypeId, TypeId>,
    private val keepNames: Boolean,
) {
    fun rename(graph: TypeGraph): TypeGraph =
        TypeGraph(
            root = ref(graph.root),
            nodes =
                graph.nodes.entries.associate { (id, node) ->
                    val renamed = id.renamed()
                    val rename = !keepNames && node is ObjectNode && id in mapping
                    renamed to if (rename) named(node as ObjectNode, renamed) else node(node)
                },
        )

    private fun TypeId.renamed(): TypeId = mapping[this] ?: this

    private fun named(
        node: ObjectNode,
        id: TypeId,
    ): TypeNode = (node(node) as ObjectNode).copy(name = id.value)

    private fun ref(type: TypeRef): TypeRef =
        when (type) {
            is TypeRef.Ref -> type.copy(id = type.id.renamed())
            is TypeRef.Inline -> type.copy(node = node(type.node))
        }

    private fun node(node: TypeNode): TypeNode =
        when (node) {
            is ObjectNode -> node.copy(properties = node.properties.map { it.copy(type = ref(it.type)) })
            is ListNode -> node.copy(element = ref(node.element))
            is MapNode -> node.copy(key = ref(node.key), value = ref(node.value))
            is PolymorphicNode ->
                node.copy(subtypes = node.subtypes.map { it.renamed() }, discriminator = node.discriminator.renamed())
            else -> node
        }

    private fun SubtypeRef.renamed() =
        copy(id = id.renamed(), ref = ref.copy(id = ref.id.renamed()))

    private fun Discriminator.renamed() = copy(mapping = mapping?.mapValues { it.value.renamed() })
}
