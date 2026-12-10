@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json

import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.AppliedTypeName
import me.kpavlov.kt.schema.generator.core.ir.NamedTypeNode
import me.kpavlov.kt.schema.generator.core.ir.PolymorphicNode
import me.kpavlov.kt.schema.generator.core.ir.SubtypeRef
import me.kpavlov.kt.schema.generator.core.ir.TypeGraph
import me.kpavlov.kt.schema.generator.core.ir.TypeId
import me.kpavlov.kt.schema.generator.core.ir.TypeNode
import me.kpavlov.kt.schema.generator.core.ir.TypeRef
import me.kpavlov.kt.schema.generator.core.ir.parseApplied

/**
 * Resolves the JSON type name for every node id in the graph, used for `$defs` keys, `$ref`
 * targets and the root `$id`. Discriminator values are the subtypes' [SubtypeRef.discriminatorValue], else the
 * explicit name of the subtype's node, else these names.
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
 * A candidate can end up unused: if ids A and B have the candidates `[X, Y]` and id C has `[Y]`, then A and B move on
 * from `X` because they claim it together, and the three ids resolve to `Y`, `Y_2` and `Y_3`.
 *
 * Ids still colliding after their last candidate keep the name for the root if it is one of them, else for the first
 * id (ordered by value), and get `_2`, `_3`, ... for the others, so the names do not depend on the order of the
 * graph's nodes. They depend on the order the types were met in only if the front end builds that order into the
 * ids. The serialization front end does so only for applications of generic classes that differ in a phantom type
 * parameter alone, or in a type argument more than four levels of nested types down, which it numbers in the order
 * they were met.
 *
 * @throws IllegalStateException if [naming] returns no candidates or a blank candidate for an id, if two subtypes
 * of one polymorphic type share a wire name, or if an id that would be numbered is a subtype without a wire value
 * of its own (neither a [SubtypeRef.discriminatorValue] nor an explicit name), as numbering would change its wire
 * value.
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
            val readableName = explicitName ?: id.value
            naming.candidates(context).distinct().also { names ->
                check(names.isNotEmpty()) { "DefinitionNamingStrategy returned no candidates for '$readableName'." }
                check(names.none { it.isBlank() }) {
                    "DefinitionNamingStrategy returned a blank candidate for '$readableName'."
                }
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
    val named = chosen.mapValues { (id, index) -> candidates.getValue(id)[index] }
    val resolved = named.withNumericSuffixes(root = (root as? TypeRef.Ref)?.id)
    checkNoNumberedSubtypeUsesItsName(named, resolved)
    checkDistinctWireNames(resolved)
    return resolved
}

/**
 * Returns the value that identifies [subtype] on the wire, as its discriminator `const` and OpenAPI mapping key:
 * [SubtypeRef.discriminatorValue] if the front end knows it, else the explicit name of the subtype's node, else the
 * subtype's [definitionName].
 */
internal fun TypeGraph.wireName(
    subtype: SubtypeRef,
    definitionName: String,
): String = subtype.discriminatorValue ?: nodes[subtype.id].explicitName(subtype.id) ?: definitionName

/**
 * Returns the `$ref` to the `$defs` entry [name]: a JSON Pointer (RFC 6901) in a URI fragment (RFC 3986), so `/` and
 * `~` are escaped as `~1` and `~0`, and everything a fragment can't hold is percent-encoded. Letters, digits and
 * `-._~!$&'()*+,;=:@?` stay as they are; non-ASCII text is percent-encoded as UTF-8.
 */
internal fun defRef(name: String): String = $$"#/$defs/" + name.replace("~", "~0").replace("/", "~1").uriEncoded()

/**
 * Returns the root `$id` for the definition name [name], percent-encoding characters a URI reference cannot hold,
 * such as `#` and spaces.
 */
internal fun schemaId(name: String): String = name.uriEncoded()

/** Percent-encodes the UTF-8 bytes of this string, except ASCII letters, digits and [URI_SAFE] characters. */
private fun String.uriEncoded(): String =
    buildString {
        for (byte in encodeToByteArray()) {
            val char = byte.toInt().toChar()
            if (byte >= 0 && (char.isLetterOrDigit() || char in URI_SAFE)) {
                append(char)
            } else {
                append('%').append((byte.toInt() and BYTE_MASK).toString(HEX_RADIX).uppercase().padStart(2, '0'))
            }
        }
    }

private const val BYTE_MASK = 0xFF
private const val HEX_RADIX = 16
private const val URI_SAFE = "-._~!$&'()*+,;=:@?/"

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

/**
 * Gives `_2`, `_3`, ... to every id of those sharing a name but one, skipping taken names. The one that keeps the name
 * is [root] if it is among them, else the first by id value.
 */
private fun Map<TypeId, String>.withNumericSuffixes(root: TypeId?): Map<TypeId, String> {
    val taken = values.toMutableSet()
    val renamed = mutableMapOf<TypeId, String>()
    entries
        .groupBy({ it.value }, { it.key })
        .filterValues { it.size > 1 }
        .entries
        .sortedBy { it.key }
        .forEach { (name, ids) ->
            val free = generateSequence(2) { it + 1 }.map { "${name}_$it" }.filter { it !in taken }.iterator()
            for (id in ids.sortedWith(compareBy({ it != root }, { it.value })).drop(1)) {
                val unique = free.next()
                taken += unique
                renamed[id] = unique
            }
        }
    return mapValues { (id, name) -> renamed[id] ?: name }
}

/** Fails if a numbered id is a subtype whose wire value is its definition name, as numbering would change it. */
private fun TypeGraph.checkNoNumberedSubtypeUsesItsName(
    named: Map<TypeId, String>,
    resolved: Map<TypeId, String>,
) {
    val refs = nodes.values.flatMap { (it as? PolymorphicNode)?.subtypes.orEmpty() }.groupBy { it.id }
    for ((id, name) in named) {
        val usesDefinitionName =
            resolved[id] != name &&
                nodes[id].explicitName(id) == null &&
                refs[id].orEmpty().any { it.discriminatorValue == null }
        check(!usesDefinitionName) {
            val declarations = named.filterValues { it == name }.keys.map { it.value }.sorted().joinToString()
            "Type name '$name' is used by multiple declarations: $declarations. " +
                "Give them distinct @JsonTypeName/@SerialName values or distinct candidates in the naming strategy."
        }
    }
}

private fun TypeGraph.checkDistinctWireNames(names: Map<TypeId, String>) {
    for (node in nodes.values) {
        if (node !is PolymorphicNode) continue
        node.subtypes
            .distinctBy { it.id }
            .mapNotNull { subtype -> names[subtype.id]?.let { wireName(subtype, it) to subtype.id } }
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
