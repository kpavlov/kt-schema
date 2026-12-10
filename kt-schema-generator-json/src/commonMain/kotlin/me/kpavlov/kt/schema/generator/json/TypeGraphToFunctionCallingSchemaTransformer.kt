package me.kpavlov.kt.schema.generator.json

import kotlinx.serialization.json.JsonPrimitive
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.AbstractTypeGraphTransformer
import me.kpavlov.kt.schema.generator.core.ir.AnyNode
import me.kpavlov.kt.schema.generator.core.ir.EnumNode
import me.kpavlov.kt.schema.generator.core.ir.ListNode
import me.kpavlov.kt.schema.generator.core.ir.MapNode
import me.kpavlov.kt.schema.generator.core.ir.ObjectNode
import me.kpavlov.kt.schema.generator.core.ir.PolymorphicNode
import me.kpavlov.kt.schema.generator.core.ir.PrimitiveKind
import me.kpavlov.kt.schema.generator.core.ir.PrimitiveNode
import me.kpavlov.kt.schema.generator.core.ir.PropertyValue
import me.kpavlov.kt.schema.generator.core.ir.TypeGraph
import me.kpavlov.kt.schema.generator.core.ir.TypeId
import me.kpavlov.kt.schema.generator.core.ir.TypeNode
import me.kpavlov.kt.schema.generator.core.ir.TypeRef
import me.kpavlov.kt.schema.generator.core.ir.isPresenceRequired
import me.kpavlov.kt.schema.json.AdditionalPropertiesSchema
import me.kpavlov.kt.schema.json.AnyOfPropertyDefinition
import me.kpavlov.kt.schema.json.ArrayPropertyDefinition
import me.kpavlov.kt.schema.json.BooleanPropertyDefinition
import me.kpavlov.kt.schema.json.FunctionCallingSchema
import me.kpavlov.kt.schema.json.GenericPropertyDefinition
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.ARRAY_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.ARRAY_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.BOOLEAN_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.BOOLEAN_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.INTEGER_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.INTEGER_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.NUMBER_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.NUMBER_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.OBJECT_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.OBJECT_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.STRING_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.STRING_TYPE
import me.kpavlov.kt.schema.json.NumericPropertyDefinition
import me.kpavlov.kt.schema.json.ObjectPropertyDefinition
import me.kpavlov.kt.schema.json.PropertyDefinition
import me.kpavlov.kt.schema.json.StringPropertyDefinition
import kotlin.jvm.JvmOverloads

/**
 * Function schemas inline all types, so cyclic type graphs (e.g. a self-referencing `Node` type)
 * cannot be represented. The depth guard bounds nesting and turns a cycle into a clear error
 * instead of a `StackOverflowError`.
 */
private const val MAX_NESTING_DEPTH = 8

/**
 * Transforms a [TypeGraph] into a [FunctionCallingSchema] for tool/function schema representation.
 *
 * This transformer converts the IR representation of a function's parameters
 * into a tool schema suitable for LLM function calling APIs.
 *
 * ## Flat Schema Structure (Default)
 *
 * Function schemas use a **FLAT/INLINED structure** by default (`useDefsAndRefs = false`):
 * - Complex types are inlined at their point of use
 * - No `$defs` section or `$ref` references
 * - All type information embedded directly in parameters
 *
 * This design optimizes for:
 * - LLM parsing simplicity (no reference resolution)
 * - Self-contained schemas (single parameter object)
 * - API compatibility (OpenAI, Anthropic, etc.)
 *
 * Contrast with [TypeGraphToJsonSchemaTransformer] which can use `$defs`/`$ref` for type reuse.
 *
 * ## Nullable Types
 *
 * Nullable/optional fields follow [FunctionCallingSchemaConfig]: by default they are represented using union
 * types that include "null" (e.g., ["string", "null"]); with `useNullableField` they get `"nullable": true`;
 * with both disabled they carry no null marker and are never required, while nullable collection elements and
 * map values get an `anyOf` null branch.
 */
public class TypeGraphToFunctionCallingSchemaTransformer
    @JvmOverloads
    public constructor(
        public override val config: FunctionCallingSchemaConfig = FunctionCallingSchemaConfig.Strict,
    ) : AbstractTypeGraphTransformer<
            FunctionCallingSchema,
            FunctionCallingSchemaConfig,
        >(config = config) {
        @OptIn(ExperimentalSchemaGeneratorApi::class)
        public override fun transform(
            graph: TypeGraph,
            rootName: String,
        ): FunctionCallingSchema {
            val jsonTypeNames = graph.jsonTypeNames()
            return when (val rootRef = graph.root) {
                is TypeRef.Ref -> {
                    val node =
                        graph.nodes[rootRef.id]
                            ?: error(
                                "Type reference '${rootRef.id.value}' not found in type graph. " +
                                    "This indicates a bug in the introspector.",
                            )

                    when (node) {
                        is ObjectNode -> convertObjectNodeToToolSchema(node, graph, jsonTypeNames)

                        else -> throw IllegalArgumentException(
                            "Root node must be ObjectNode for tool schema, got: ${node::class.simpleName}",
                        )
                    }
                }

                is TypeRef.Inline -> {
                    throw IllegalArgumentException(
                        "Root cannot be inline for tool schema. Expected ObjectNode reference.",
                    )
                }
            }
        }

        @Suppress("CyclomaticComplexMethod")
        private fun convertObjectNodeToToolSchema(
            node: ObjectNode,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
        ): FunctionCallingSchema {
            val requiredFields = requiredFieldNames(node)
            val requiredSet = requiredFields.toSet()
            val properties =
                node.properties.associate { property ->
                    val isRequired = property.name in requiredSet
                    val finalDef =
                        convertTypeRef(property.type, graph, jsonTypeNames, depth = 0)
                            .let { def -> property.description?.let { setDescription(def, it) } ?: def }
                            .let { def -> applyDefaultOrConst(def, property, isRequired, config.omitsNullMarker) }
                    property.name to finalDef
                }

            return FunctionCallingSchema(
                name = node.name,
                description = node.description,
                strict = if (config.strictMode) true else null,
                parameters =
                    ObjectPropertyDefinition(
                        properties = properties,
                        required = requiredFields,
                        additionalProperties = config.objectAdditionalProperties,
                    ),
            )
        }

        private fun requiredFieldNames(node: ObjectNode): List<String> {
            val required =
                if (config.strictMode) {
                    node.properties.map { it.name }
                } else if (config.respectDefaultPresence) {
                    if (config.requireNullableFields) {
                        node.properties
                            .filter { it.isPresenceRequired() || it.type.nullable }
                            .map { it.name }
                    } else {
                        // Respects DefaultPresence
                        node.properties.filter { it.isPresenceRequired() }.map { it.name }
                    }
                } else if (config.requireNullableFields) {
                    // All properties are required (legacy strict mode from JsonSchemaConfig)
                    node.properties.map { it.name }
                } else {
                    // Only non-nullable properties are required
                    node.properties.filter { !it.type.nullable || it.value is PropertyValue.Const }.map { it.name }
                }
            if (config.strictMode || !config.omitsNullMarker) return required

            // Without a null marker a required nullable property could hold neither `null` nor a value
            val optional =
                node.properties
                    .filter { it.type.nullable && it.value !is PropertyValue.Const }
                    .map { it.name }
                    .toSet()
            return required.filterNot { it in optional }
        }

        @OptIn(ExperimentalSchemaGeneratorApi::class)
        private fun convertTypeRef(
            typeRef: TypeRef,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            depth: Int,
        ): PropertyDefinition =
            when (typeRef) {
                is TypeRef.Inline -> {
                    convertInlineNode(typeRef.node, typeRef.nullable, graph, jsonTypeNames, depth)
                        .applyConstraints(typeRef.constraints)
                }

                is TypeRef.Ref -> {
                    require(depth < MAX_NESTING_DEPTH) {
                        val name = jsonTypeNames[typeRef.id] ?: typeRef.id.value
                        "Type nesting exceeds $MAX_NESTING_DEPTH levels at '$name'. " +
                            "Recursive or too deeply nested types cannot be represented in a " +
                            "function-calling schema because all types are inlined."
                    }
                    val node =
                        checkNotNull(graph.nodes[typeRef.id]) {
                            "Type reference '${typeRef.id.value}' not found in type graph. " +
                                "This indicates a bug in the introspector - all referenced types " +
                                "should be present in the graph's nodes map."
                        }
                    convertNode(node, typeRef.nullable, graph, jsonTypeNames, depth + 1)
                        .applyConstraints(typeRef.constraints)
                }
            }

        private fun convertInlineNode(
            node: TypeNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            depth: Int,
        ): PropertyDefinition =
            when (node) {
                is PrimitiveNode -> {
                    convertPrimitive(node, nullable)
                }

                is AnyNode -> {
                    // AnyNode emits {} which already accepts null — nullable flag intentionally ignored
                    GenericPropertyDefinition(description = node.description)
                }

                is ListNode -> {
                    convertList(node, nullable, graph, jsonTypeNames, depth)
                }

                is MapNode -> {
                    convertMap(node, nullable, graph, jsonTypeNames, depth)
                }

                else -> {
                    throw IllegalArgumentException(
                        "Unsupported inline node type: ${node::class.simpleName}. " +
                            "Only PrimitiveNode, AnyNode, ListNode, and MapNode can be inlined.",
                    )
                }
            }

        private fun convertNode(
            node: TypeNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            depth: Int,
        ): PropertyDefinition =
            when (node) {
                is PrimitiveNode -> {
                    convertPrimitive(node, nullable)
                }

                is AnyNode -> {
                    GenericPropertyDefinition(description = node.description)
                }

                is ObjectNode -> {
                    convertObject(node, nullable, graph, jsonTypeNames, depth)
                }

                is EnumNode -> {
                    convertEnum(node, nullable)
                }

                is ListNode -> {
                    convertList(node, nullable, graph, jsonTypeNames, depth)
                }

                is MapNode -> {
                    convertMap(node, nullable, graph, jsonTypeNames, depth)
                }

                is PolymorphicNode -> {
                    convertPolymorphic(node, nullable, graph, jsonTypeNames, depth)
                }
            }

        private fun convertPrimitive(
            node: PrimitiveNode,
            nullable: Boolean,
        ): PropertyDefinition =
            when (node.kind) {
                PrimitiveKind.STRING -> {
                    StringPropertyDefinition(
                        type = if (nullable && config.useUnionTypes) STRING_OR_NULL_TYPE else STRING_TYPE,
                        description = node.description,
                        nullable = config.nullableFlag(nullable),
                    )
                }

                PrimitiveKind.BOOLEAN -> {
                    BooleanPropertyDefinition(
                        type = if (nullable && config.useUnionTypes) BOOLEAN_OR_NULL_TYPE else BOOLEAN_TYPE,
                        description = node.description,
                        nullable = config.nullableFlag(nullable),
                    )
                }

                PrimitiveKind.INT, PrimitiveKind.LONG -> {
                    NumericPropertyDefinition(
                        type = if (nullable && config.useUnionTypes) INTEGER_OR_NULL_TYPE else INTEGER_TYPE,
                        description = node.description,
                        nullable = config.nullableFlag(nullable),
                    )
                }

                PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> {
                    NumericPropertyDefinition(
                        type = if (nullable && config.useUnionTypes) NUMBER_OR_NULL_TYPE else NUMBER_TYPE,
                        description = node.description,
                        nullable = config.nullableFlag(nullable),
                    )
                }
            }

        @Suppress("CyclomaticComplexMethod")
        private fun convertObject(
            node: ObjectNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            depth: Int,
        ): PropertyDefinition {
            val requiredFields = requiredFieldNames(node)
            val requiredSet = requiredFields.toSet()
            val properties =
                node.properties.associate { property ->
                    val isRequired = property.name in requiredSet
                    val finalDef =
                        convertTypeRef(property.type, graph, jsonTypeNames, depth)
                            .let { def -> property.description?.let { setDescription(def, it) } ?: def }
                            .let { def -> applyDefaultOrConst(def, property, isRequired, config.omitsNullMarker) }
                    property.name to finalDef
                }

            return ObjectPropertyDefinition(
                type = if (nullable && config.useUnionTypes) OBJECT_OR_NULL_TYPE else OBJECT_TYPE,
                description = node.description,
                nullable = config.nullableFlag(nullable),
                properties = properties,
                required = requiredFields,
                additionalProperties = config.objectAdditionalProperties,
            )
        }

        private fun convertEnum(
            node: EnumNode,
            nullable: Boolean,
        ): PropertyDefinition {
            val base =
                StringPropertyDefinition(
                    type = if (nullable && config.useUnionTypes) STRING_OR_NULL_TYPE else STRING_TYPE,
                    description = node.description,
                    nullable = config.nullableFlag(nullable),
                    // "enum" must list null too, or it rejects the null that "type" or "nullable" allows.
                    enum = if (nullable && !config.omitsNullMarker) node.entries + null else node.entries,
                )
            // OpenAI structured-output strict mode disallows the "default" keyword entirely.
            return if (config.strictMode) {
                base
            } else {
                node.defaultValue?.let { setDefaultValue(base, it) } ?: base
            }
        }

        private fun convertList(
            node: ListNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            depth: Int,
        ): PropertyDefinition {
            val items = convertElement(node.element, graph, jsonTypeNames, depth)
            return ArrayPropertyDefinition(
                type = if (nullable && config.useUnionTypes) ARRAY_OR_NULL_TYPE else ARRAY_TYPE,
                description = node.description,
                nullable = config.nullableFlag(nullable),
                items = items,
            )
        }

        /**
         * Converts a collection element or map value. Without null markers, a nullable one keeps an explicit
         * `null` branch: unlike a property, it cannot express `null` by being omitted.
         */
        private fun convertElement(
            typeRef: TypeRef,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            depth: Int,
        ): PropertyDefinition =
            convertTypeRef(typeRef, graph, jsonTypeNames, depth)
                .let { if (typeRef.nullable && config.omitsNullMarker) it.withNullBranch() else it }

        private fun convertMap(
            node: MapNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            depth: Int,
        ): PropertyDefinition {
            val valuePropertyDef = convertElement(node.value, graph, jsonTypeNames, depth)
            return ObjectPropertyDefinition(
                type = if (nullable && config.useUnionTypes) OBJECT_OR_NULL_TYPE else OBJECT_TYPE,
                description = node.description,
                nullable = config.nullableFlag(nullable),
                additionalProperties = AdditionalPropertiesSchema(valuePropertyDef),
            )
        }

        private fun convertPolymorphic(
            node: PolymorphicNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            depth: Int,
        ): PropertyDefinition {
            // Get a list of subtype definitions
            val subtypeDefs =
                node.subtypes.map { subtypeRef ->
                    val subtypeDefinition = convertTypeRef(subtypeRef.ref, graph, jsonTypeNames, depth)
                    val typeName = jsonTypeNames.getValue(subtypeRef.id)
                    val wireName = graph.wireName(subtypeRef, typeName)
                    subtypeDefinition
                        .let { definition ->
                            @Suppress("UseCheckOrError")
                            definition as? ObjectPropertyDefinition
                                ?: throw IllegalStateException(
                                    "All subtypes of a polymorphic type must be objects. " +
                                        "Found subtype '$typeName' with type '${definition::class.simpleName}'.",
                                )
                        }.let { definition ->
                            // Append discriminator property to the definition if enabled
                            if (config.includePolymorphicDiscriminator) {
                                val discriminatorProperty =
                                    StringPropertyDefinition(
                                        constValue = JsonPrimitive(wireName),
                                    )
                                check(node.discriminator.name !in definition.properties.orEmpty()) {
                                    "Property '${node.discriminator.name}' of '$typeName' collides with the " +
                                        "polymorphic discriminator of '${node.name}'"
                                }

                                definition.copy(
                                    properties =
                                        mapOf(node.discriminator.name to discriminatorProperty) +
                                            definition.properties.orEmpty(),
                                    required = listOf(node.discriminator.name) + definition.required.orEmpty(),
                                )
                            } else {
                                definition
                            }
                        }
                }

            // oneOf is not supported by OpenAI-like JSON schemas, using anyOf instead
            val wrapInNull = nullable && config.useUnionTypes
            val anyOfDef =
                AnyOfPropertyDefinition(
                    anyOf = subtypeDefs,
                    description = if (wrapInNull) null else node.description,
                )

            // If nullable, wrap in additional anyOf with the 'null' option
            return if (wrapInNull) {
                AnyOfPropertyDefinition(
                    anyOf =
                        listOf(
                            anyOfDef,
                            StringPropertyDefinition(
                                type = NULL_TYPE,
                                description = null,
                                nullable = null,
                            ),
                        ),
                    description = null, // Description set by setDescription in convertObject
                )
            } else {
                anyOfDef
            }
        }
    }
