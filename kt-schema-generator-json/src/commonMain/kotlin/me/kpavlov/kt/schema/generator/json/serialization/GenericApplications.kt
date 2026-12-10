package me.kpavlov.kt.schema.generator.json.serialization

import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.nonNullOriginal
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
 * name. Descriptors of different applications mostly differ though, as a generated descriptor's equality includes its
 * type parameters and the serial names and kinds of its elements, but not their element names. So [idOf] hands out
 * a provisional id per distinct descriptor of a type, where descriptors count as the same only if they are equal and
 * have the same identity key: the identities of the types of their elements, and of the elements of those, down to
 * [MAX_LABEL_DEPTH] levels. [finalIds] names the types with more than one application after the elements that differ
 * between them, e.g. `pkg.Box<kotlin.String>`.
 * Classes that share a serial name and element names but differ in their element types are told apart the same way,
 * generic or not. A type with one distinct descriptor keeps its id, so schemas without such types don't change.
 *
 * Labels are built from serial names, never from ids: an id is internal, see [INTERNAL_ID_SEPARATOR].
 *
 * Applications whose labels coincide, because the argument types share a serial name, are numbered `_1`, `_2`, ...
 * in a stable order of their identity keys, so not by the order they were met in. Only applications with equal
 * identity keys, such as ones differing in a phantom type parameter, are numbered in the order met.
 *
 * Limitations: generic sealed hierarchies are not told apart, and applications that differ only below
 * [MAX_LABEL_DEPTH] levels of nested types can't be told apart either.
 */
internal class GenericApplications(
    /** Returns the id of the type that a descriptor is an application of, or `null` if it is not a class-like type. */
    private val typeOf: (SerialDescriptor) -> TypeId?,
) {
    private val applications = mutableMapOf<TypeId, MutableList<SerialDescriptor>>()
    private val identityKeys = mutableMapOf<DescriptorKey, String>()

    /** Returns the provisional id of [descriptor], an application of [type]: [type] itself for the first one. */
    fun idOf(
        descriptor: SerialDescriptor,
        type: TypeId,
    ): TypeId {
        val known = applications.getOrPut(type) { mutableListOf() }
        val original = descriptor.nonNullOriginal
        // Descriptors of classes that differ in element names only are equal, so their identity keys are compared too.
        val key = lazy { identityKey(original) }
        val index =
            known.indexOfFirst { it == original && identityKey(it) == key.value }.takeIf { it >= 0 }
                ?: known.size.also { known += original }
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
                    val arguments = arguments(group)
                    // Stable: applications that the types of their elements can't tell apart stay in the order met.
                    group.indices
                        .sortedBy { identityKey(group[it]) }
                        .map { Triple(provisionalId(type, it), name, arguments[it]) }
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
     * Returns the structure below [descriptor]: its elements named by the identities of their types, each expanded
     * into its own elements down to [MAX_LABEL_DEPTH] levels. It depends on the descriptor only, not on what was met
     * before, so applications that differ at any depth above that limit get different keys.
     */
    private fun identityKey(descriptor: SerialDescriptor): String =
        identityKeys.getOrPut(DescriptorKey(descriptor)) {
            signatures(descriptor, listOf(descriptor), ::identityName, expandAll = true).joinToString(",")
        }

    private fun identityName(descriptor: SerialDescriptor): String =
        typeOf(descriptor)?.value ?: descriptor.unwrapSerialName()

    /**
     * Returns for each application in [group] the signatures of the elements that differ between its members, which
     * are the ones typed by a type parameter. Falls back to all elements if none differs.
     *
     * Applications that still coincide, because the argument types share a serial name, are numbered by [finalIds]:
     * in a stable order of the identities of those types if they have any, else in the order they were met, as for
     * a phantom type parameter or a difference hidden below [MAX_LABEL_DEPTH] levels.
     */
    private fun arguments(group: List<SerialDescriptor>): List<List<String>> {
        val signatures = group.map { signatures(it, listOf(it), SerialDescriptor::unwrapSerialName) }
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
        nameOf: (SerialDescriptor) -> String,
        expandAll: Boolean = false,
    ): List<String> =
        List(descriptor.elementsCount) { signature(descriptor.getElementDescriptor(it), stack, nameOf, expandAll) }

    private fun label(
        descriptor: SerialDescriptor,
        stack: List<SerialDescriptor>,
        nameOf: (SerialDescriptor) -> String,
        expandAll: Boolean,
    ): String = appliedTypeId(nameOf(descriptor), signatures(descriptor, stack, nameOf, expandAll)).value

    /**
     * Names [descriptor] for use in a label, with [nameOf] naming the types; [stack] holds the labels being built, to
     * cut recursive types. Expands the applications of generic classes, or every type if [expandAll].
     */
    private fun signature(
        descriptor: SerialDescriptor,
        stack: List<SerialDescriptor>,
        nameOf: (SerialDescriptor) -> String,
        expandAll: Boolean,
    ): String {
        val original = descriptor.nonNullOriginal
        val name = original.unwrapSerialName()
        val base =
            when {
                original.kind == StructureKind.LIST -> {
                    appliedTypeId(LIST, signatures(original, stack, nameOf, expandAll)).value
                }

                original.kind == StructureKind.MAP -> {
                    appliedTypeId(MAP, signatures(original, stack, nameOf, expandAll)).value
                }

                (expandAll || applications[typeOf(original) ?: TypeId(name)].orEmpty().size > 1) &&
                    stack.size < MAX_LABEL_DEPTH &&
                    original !in stack -> {
                    label(original, stack + original, nameOf, expandAll)
                }

                else -> {
                    nameOf(original)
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
 * Separates the parts of an id that the introspector makes up, so that such an id never equals a serial name: a
 * `@SerialName` can be anything, so an id such as `Box#2` could be one. A serial name containing this character is
 * not supported.
 */
// ponytail: an id built from a serial name that contains U+0000 could clash with one of these; no real name does.
internal const val INTERNAL_ID_SEPARATOR: Char = '\u0000'

/** Returns this graph with the ids in [mapping] replaced, including the names of the objects they identify. */
internal fun TypeGraph.renameIds(mapping: Map<TypeId, TypeId>): TypeGraph =
    if (mapping.isEmpty()) this else IdRenamer(mapping).rename(this)

private class IdRenamer(
    private val mapping: Map<TypeId, TypeId>,
) {
    fun rename(graph: TypeGraph): TypeGraph {
        val nodes =
            graph.nodes.entries.associate { (id, node) ->
                val renamed = id.renamed()
                val rename = node is ObjectNode && id in mapping
                renamed to if (rename) named(node as ObjectNode, renamed) else node(node)
            }
        check(nodes.size == graph.nodes.size) {
            val merged = graph.nodes.keys.groupBy { it.renamed() }.filterValues { it.size > 1 }
            "Renaming would merge distinct types into one node: " +
                merged.entries.joinToString { (target, ids) -> "${ids.joinToString { it.value }} -> ${target.value}" }
        }
        return TypeGraph(root = ref(graph.root), nodes = nodes)
    }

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
