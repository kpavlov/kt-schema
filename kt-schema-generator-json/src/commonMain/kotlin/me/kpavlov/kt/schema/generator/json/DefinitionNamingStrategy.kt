package me.kpavlov.kt.schema.generator.json

import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.TypeId

/**
 * Chooses the names under which types appear in `$defs`, in `$ref` targets and as the root `$id`.
 *
 * A strategy only proposes names: [candidates] returns them in order of preference, and the generator
 * takes the first one that no other type claims. Names are always unique in the result. If every
 * candidate of several types is taken, they get a numeric suffix (`name_2`, `name_3`, ...) except for the root type or,
 * if the root is not among them, the first of them by id order.
 * A strategy therefore cannot merge two types into one definition.
 *
 * An explicit name such as `@SerialName` or `@JsonTypeName` stays the discriminator `const` of a polymorphic
 * subtype whatever the strategy returns. A subtype without one uses its definition name as the discriminator, so
 * the strategy changes it. It may move on to a later candidate, but generation fails if it would be numbered.
 *
 * Set a strategy with [withDefinitionNamingStrategy].
 */
@ExperimentalSchemaGeneratorApi
public fun interface DefinitionNamingStrategy {
    /**
     * Returns the candidate `$defs` names for [type], the most preferred first.
     *
     * The list must not be empty and its names must not be blank, or schema generation fails. Duplicates are ignored.
     */
    public fun candidates(type: DefinitionNamingContext): List<String>

    public companion object {
        /**
         * Names a type after its explicit name, or else its fully qualified name.
         *
         * A type with an explicit name that another type also claims, and that is a subtype of exactly one
         * polymorphic type, falls back to `<Parent>.<name>`.
         */
        public val Qualified: DefinitionNamingStrategy =
            DefinitionNamingStrategy { type -> type.withParentQualified(type.defaultCandidates) }

        /**
         * Names a type after its explicit name, or else the shortest unique dotted suffix of its qualified
         * name (`com.acme.Payload` becomes `Payload`). Colliding names grow one package segment at a time.
         *
         * Falls back to `<Parent>.<name>` like [Qualified].
         */
        public val Short: DefinitionNamingStrategy =
            DefinitionNamingStrategy { type ->
                val base =
                    if (type.explicitName != null) type.defaultCandidates else type.id.nameCandidates(shortNames = true)
                type.withParentQualified(base)
            }
    }
}

/**
 * Describes a type that a [DefinitionNamingStrategy] is asked to name.
 *
 * @property id opaque identity of the type, unique per type. For kotlinx.serialization types that share a serial
 * name its text is internal, so derive names from [explicitName] and [defaultCandidates], not from `id.value`.
 * @property explicitName name set by an annotation such as `@SerialName` or `@JsonTypeName`, or `null` if none. For
 * kotlinx.serialization it is `null` for a type alone under its serial name and for an application of a generic class
 * that is named after its type arguments, and that name for other types sharing a serial name.
 * @property parentNames names of the polymorphic types that list this type as a subtype: a parent's explicit name
 * if it has one, else its simple name, which for a generic parent is the rendered application (`Res_of_String`).
 * @property defaultCandidates candidates of [DefinitionNamingStrategy.Qualified] before any parent
 * qualification: the explicit name alone, or else the fully qualified name. A generic application has one candidate
 * per level of qualifying its type arguments, the shortest first.
 */
@ExperimentalSchemaGeneratorApi
public class DefinitionNamingContext(
    public val id: TypeId,
    public val explicitName: String?,
    public val parentNames: List<String>,
    public val defaultCandidates: List<String>,
) {
    override fun toString(): String =
        "DefinitionNamingContext(id=${explicitName ?: id.value}, explicitName=$explicitName, " +
            "parentNames=$parentNames, defaultCandidates=$defaultCandidates)"
}

@OptIn(ExperimentalSchemaGeneratorApi::class)
private fun DefinitionNamingContext.withParentQualified(candidates: List<String>): List<String> {
    val parent = parentNames.singleOrNull()
    return if (explicitName != null && parent != null) candidates + "$parent.$explicitName" else candidates
}
