@file:OptIn(InternalSchemaGeneratorApi::class, ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json

import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.InternalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.AppliedTypeName
import me.kpavlov.kt.schema.generator.core.ir.NamedTypeNode
import me.kpavlov.kt.schema.generator.core.ir.PolymorphicNode
import me.kpavlov.kt.schema.generator.core.ir.SubtypeRef
import me.kpavlov.kt.schema.generator.core.ir.TypeGraph
import me.kpavlov.kt.schema.generator.core.ir.TypeId
import me.kpavlov.kt.schema.generator.core.ir.TypeNode
import me.kpavlov.kt.schema.generator.core.ir.parseApplied

/**
 * Resolves the JSON type name for every node id in the graph, used for `$defs` keys, `$ref`
 * targets and the root `$id`. Discriminator values are the subtypes' [SubtypeRef.discriminatorValue], else
 * these names.
 *
 * Each id is named by the first candidate of [naming] that no other id claims. With the built-in
 * strategies an explicit name (a node name differing from its id, e.g. from `@JsonTypeName`) is the
 * first candidate, and names derived from the id are the full id, or with
 * [DefinitionNamingStrategy.Short] start as the simple name and grow one package segment at a time
 * while they collide.
 *
 * A generic application such as `pkg.Box<kotlin.String>` is named after its type arguments,
 * `Box_of_String`: `_of_` precedes the arguments, `_and_` separates them and `nullable_` marks a
 * nullable one. Arguments use simple names; a collision expands the declaration and every argument
 * by one package segment together. With [DefinitionNamingStrategy.Qualified] the declaration stays
 * fully qualified.
 *
 * Ids still colliding after their last candidate keep the name for the first id (ordered by value)
 * and get `_2`, `_3`, ... for the others, so the names do not depend on the order of the graph's nodes. They
 * depend on the order the ids were handed out in only if the front end makes ids up in that order, which the
 * serialization front end does not.
 *
 * @throws IllegalStateException if [naming] returns no candidates for an id, or if two subtypes of one
 * polymorphic type share a wire name.
 *
 * Callers should compute the map once per graph (O(n)) and look up by id (O(1)).
 */
internal fun TypeGraph.jsonTypeNames(
    naming: DefinitionNamingStrategy = DefinitionNamingStrategy.Qualified,
): Map<TypeId, String> {
    val parentIds = polymorphicParents()
    val candidates =
        nodes.mapValues { (id, node) ->
            val explicitName = node.explicitName(id)
            val context =
                DefinitionNamingContext(
                    id = id,
                    explicitName = explicitName,
                    parentNames = parentIds[id].orEmpty().map { simpleName(it, nodes[it]) },
                    defaultCandidates = explicitName?.let(::listOf) ?: id.nameCandidates(shortNames = false),
                )
            naming.candidates(context).distinct().also {
                check(it.isNotEmpty()) { "DefinitionNamingStrategy returned no candidates for '${id.value}'." }
            }
        }
    val chosen = candidates.mapValuesTo(LinkedHashMap()) { 0 }
    var changed = true
    while (changed) {
        changed = false
        val collidingNames =
            chosen
                .map { (id, index) -> candidates.getValue(id)[index] }
                .groupingBy { it }
                .eachCount()
                .filterValues { count -> count > 1 }
                .keys
        for ((id, index) in chosen) {
            val options = candidates.getValue(id)
            if (options[index] in collidingNames && index < options.lastIndex) {
                chosen[id] = index + 1
                changed = true
            }
        }
    }
    val resolved = chosen.mapValues { (id, index) -> candidates.getValue(id)[index] }.withNumericSuffixes()
    checkDistinctWireNames(resolved)
    return resolved
}

/** Resolves names with the built-in [DefinitionNamingStrategy.Short] if [shortNames], else the qualified one. */
internal fun TypeGraph.jsonTypeNames(shortNames: Boolean): Map<TypeId, String> =
    jsonTypeNames(if (shortNames) DefinitionNamingStrategy.Short else DefinitionNamingStrategy.Qualified)

/**
 * Returns the value that identifies this subtype on the wire, as its discriminator `const` and OpenAPI mapping
 * key: [SubtypeRef.discriminatorValue] if the front end knows it, else the subtype's [definitionName].
 */
internal fun SubtypeRef.wireName(definitionName: String): String = discriminatorValue ?: definitionName

/**
 * Returns the `$ref` to the `$defs` entry [name]: a JSON Pointer (RFC 6901) in a URI fragment (RFC 3986), so `/` and
 * `~` are escaped as `~1` and `~0`, and ASCII characters a fragment can't hold are percent-encoded. Letters, digits
 * and `-._$:@!&'()*+,;=?` stay as they are, and so does non-ASCII text, which an IRI allows.
 */
internal fun defRef(name: String): String =
    buildString {
        append($$"#/$defs/")
        for (char in name) {
            when {
                char == '~' -> append("~0")
                char == '/' -> append("~1")
                char.code >= ASCII_LIMIT || char in FRAGMENT_SAFE || char.isLetterOrDigit() -> append(char)
                else -> append('%').append(char.code.toString(HEX_RADIX).uppercase().padStart(2, '0'))
            }
        }
    }

private const val ASCII_LIMIT = 128
private const val HEX_RADIX = 16
private const val FRAGMENT_SAFE = "-._!$&'()*+,;=:@?"

private fun TypeNode?.explicitName(id: TypeId): String? = (this as? NamedTypeNode)?.name?.takeIf { it != id.value }

private fun simpleName(
    id: TypeId,
    node: TypeNode?,
): String = node.explicitName(id) ?: id.nameCandidates(shortNames = true).first()

/** Maps each subtype id to the ids of the polymorphic nodes that list it. */
private fun TypeGraph.polymorphicParents(): Map<TypeId, List<TypeId>> =
    nodes
        .flatMap { (id, node) -> (node as? PolymorphicNode)?.subtypes.orEmpty().map { it.id to id } }
        .groupBy({ it.first }, { it.second })
        .mapValues { it.value.distinct() }

/** Gives `_2`, `_3`, ... to every id after the first (by id value) of those sharing a name, skipping taken names. */
private fun Map<TypeId, String>.withNumericSuffixes(): Map<TypeId, String> {
    val taken = values.toMutableSet()
    val renamed = mutableMapOf<TypeId, String>()
    entries
        .groupBy({ it.value }, { it.key })
        .filterValues { it.size > 1 }
        .entries
        .sortedBy { it.key }
        .forEach { (name, ids) ->
            for (id in ids.sortedBy { it.value }.drop(1)) {
                val unique = generateSequence(2) { it + 1 }.map { "${name}_$it" }.first { it !in taken }
                taken += unique
                renamed[id] = unique
            }
        }
    return mapValues { (id, name) -> renamed[id] ?: name }
}

private fun TypeGraph.checkDistinctWireNames(names: Map<TypeId, String>) {
    for (node in nodes.values) {
        if (node !is PolymorphicNode) continue
        node.subtypes
            .distinctBy { it.id }
            .mapNotNull { subtype -> names[subtype.id]?.let { subtype.wireName(it) to subtype.id } }
            .groupBy({ it.first }, { it.second })
            .forEach { (wireName, ids) ->
                check(ids.size == 1) {
                    val declarations = ids.map { it.value }.sorted().joinToString()
                    "Type name '$wireName' is used by multiple declarations: $declarations. " +
                        "Give them distinct @JsonTypeName/@SerialName values."
                }
            }
    }
}

/** The most dotted segments of any declaration in this type. */
private fun AppliedTypeName.maxSegments(): Int =
    maxOf(declaration.count { it == '.' } + 1, arguments.maxOfOrNull { it.type.maxSegments() } ?: 0)

/** Renders with each declaration cut to its last [segments] segments; the root one stays full if [keepRoot]. */
private fun AppliedTypeName.render(
    segments: Int,
    keepRoot: Boolean,
): String {
    val name = if (keepRoot) declaration else declaration.split('.').takeLast(segments).joinToString(".")
    if (arguments.isEmpty()) return name
    return arguments.joinToString("_and_", "${name}_of_") {
        (if (it.nullable) "nullable_" else "") + it.type.render(segments, keepRoot = false)
    }
}

/**
 * Candidate names for an id, shortest first: each step grows every declaration by one package segment.
 * Without [shortNames] the root declaration stays fully qualified, so only its arguments grow.
 */
internal fun TypeId.nameCandidates(shortNames: Boolean): List<String> {
    val name = parseApplied() ?: AppliedTypeName(value)
    return (1..name.maxSegments()).map { name.render(it, keepRoot = !shortNames) }.distinct()
}
