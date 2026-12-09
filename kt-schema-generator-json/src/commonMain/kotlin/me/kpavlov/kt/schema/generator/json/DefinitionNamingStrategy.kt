package me.kpavlov.kt.schema.generator.json

import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.InternalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.TypeId

/**
 * Chooses the names under which types appear in `$defs`, in `$ref` targets and as the root `$id`.
 *
 * A strategy only proposes names: [candidates] returns them in order of preference, and the generator
 * takes the first one that no other type claims. Names are always unique in the result. If every
 * candidate of several types is taken, the later types get a numeric suffix (`name_2`, `name_3`, ...).
 * A strategy therefore cannot merge two types into one definition.
 *
 * The discriminator `const` of a polymorphic subtype is not affected by naming: an explicit name such as
 * `@SerialName` or `@JsonTypeName` stays the wire value.
 *
 * Set a strategy with [withDefinitionNamingStrategy].
 */
@ExperimentalSchemaGeneratorApi
public fun interface DefinitionNamingStrategy {
    /**
     * Returns the candidate `$defs` names for [type], the most preferred first.
     *
     * The list must not be empty. Duplicates are ignored.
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
        @OptIn(InternalSchemaGeneratorApi::class)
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
 * @property id identity of the type: its fully qualified name, or its serial name for kotlinx.serialization.
 * @property explicitName name set by an annotation such as `@SerialName` or `@JsonTypeName`, or `null` if none.
 * @property parentNames simple names of the polymorphic types that list this type as a subtype.
 * @property defaultCandidates candidates of [DefinitionNamingStrategy.Qualified] before any parent
 * qualification: the explicit name alone, or else the fully qualified name.
 */
@ExperimentalSchemaGeneratorApi
public class DefinitionNamingContext(
    public val id: TypeId,
    public val explicitName: String?,
    public val parentNames: List<String>,
    public val defaultCandidates: List<String>,
) {
    override fun toString(): String =
        "DefinitionNamingContext(id=${id.value}, explicitName=$explicitName, parentNames=$parentNames, " +
            "defaultCandidates=$defaultCandidates)"
}

@OptIn(ExperimentalSchemaGeneratorApi::class)
private fun DefinitionNamingContext.withParentQualified(candidates: List<String>): List<String> {
    val parent = parentNames.singleOrNull()
    return if (explicitName != null && parent != null) candidates + "$parent.$explicitName" else candidates
}
