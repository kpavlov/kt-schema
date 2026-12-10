package me.kpavlov.kt.schema.generator.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.ir.AbstractTypeGraphTransformer
import me.kpavlov.kt.schema.generator.core.ir.AnyNode
import me.kpavlov.kt.schema.generator.core.ir.EnumNode
import me.kpavlov.kt.schema.generator.core.ir.ListNode
import me.kpavlov.kt.schema.generator.core.ir.MapNode
import me.kpavlov.kt.schema.generator.core.ir.NamedTypeNode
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
import me.kpavlov.kt.schema.json.ArrayPropertyDefinition
import me.kpavlov.kt.schema.json.BooleanPropertyDefinition
import me.kpavlov.kt.schema.json.Discriminator
import me.kpavlov.kt.schema.json.GenericPropertyDefinition
import me.kpavlov.kt.schema.json.JsonSchema
import me.kpavlov.kt.schema.json.JsonSchemaConstants.JSON_SCHEMA_ID_DRAFT202012
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.ARRAY
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.ARRAY_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.ARRAY_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.BOOLEAN
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.BOOLEAN_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.BOOLEAN_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.INTEGER_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.INTEGER_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.NULL
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.NUMBER
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.NUMBER_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.NUMBER_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.OBJECT
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.OBJECT_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.OBJECT_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.STRING
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.STRING_OR_NULL_TYPE
import me.kpavlov.kt.schema.json.JsonSchemaConstants.Types.STRING_TYPE
import me.kpavlov.kt.schema.json.NumericPropertyDefinition
import me.kpavlov.kt.schema.json.ObjectPropertyDefinition
import me.kpavlov.kt.schema.json.OneOfPropertyDefinition
import me.kpavlov.kt.schema.json.PropertyDefinition
import me.kpavlov.kt.schema.json.ReferencePropertyDefinition
import me.kpavlov.kt.schema.json.StringPropertyDefinition
import kotlin.jvm.JvmOverloads

/**
 * Type list accepting any JSON value, equivalent to an empty schema `{}`.
 * `integer` is omitted as a subset of `number`.
 */
private val ANY_TYPE: List<String> = listOf(ARRAY, BOOLEAN, NULL, NUMBER, OBJECT, STRING)

/**
 * Transforms [TypeGraph] IR into JSON Schema Draft 2020-12 format.
 *
 * Converts type graphs from introspectors (reflection, KSP) into JSON Schema definitions.
 * Supports primitives, collections, objects, enums, and sealed hierarchies with discriminators.
 * All named types (objects, enums, sealed hierarchies) are emitted as `$ref` with definitions
 * registered in `$defs` exactly once, regardless of nullability. Nullable named types use
 * `oneOf: [{type: null}, {$ref}]`, or a plain `$ref` when the config emits no null markers.
 *
 * @param json JSON encoder for schema elements
 */
@Suppress("TooManyFunctions")
public class TypeGraphToJsonSchemaTransformer
    @JvmOverloads
    public constructor(
        public override val config: JsonSchemaConfig,
        public val json: Json = Json { encodeDefaults = false },
    ) : AbstractTypeGraphTransformer<JsonSchema, JsonSchemaConfig>(
            config = config,
        ) {
        /**
         * Transforms a type graph into a JSON Schema.
         *
         * @param graph Type graph with all type definitions
         * @param rootName Caller-provided root name; used only as the `$id` fallback for inline
         * roots (named roots resolve their name from the graph's node ids).
         * @return Complete JSON Schema definition
         */
        @OptIn(ExperimentalSchemaGeneratorApi::class)
        override fun transform(
            graph: TypeGraph,
            rootName: String,
        ): JsonSchema {
            val definitions = mutableMapOf<String, PropertyDefinition>()
            val jsonTypeNames = graph.jsonTypeNames(config.effectiveDefinitionNamingStrategy())
            // Resolve the root node directly to avoid the root becoming a bare $ref
            val (rootNode, rootJsonName) =
                when (val root = graph.root) {
                    is TypeRef.Inline -> {
                        root.node to schemaId((root.node as? NamedTypeNode)?.name ?: rootName.substringAfterLast('.'))
                    }

                    is TypeRef.Ref -> {
                        val node =
                            checkNotNull(graph.nodes[root.id]) {
                                "Root type '${root.id.value}' not found in type graph"
                            }
                        node to schemaId(jsonTypeNames.getValue(root.id))
                    }
                }
            // The root is resolved directly rather than as a `$ref`, so its usage-site constraints land on the schema
            val rootDefinition =
                convertNode(rootNode, nullable = false, graph, jsonTypeNames, definitions)
                    .applyConstraints(graph.root.constraints)
            val schemaDefinition =
                when (rootDefinition) {
                    is ObjectPropertyDefinition -> {
                        createObjectSchemaDefinition(rootJsonName, rootDefinition, definitions)
                    }

                    is OneOfPropertyDefinition -> {
                        createPolymorphicSchemaDefinition(
                            rootJsonName,
                            rootDefinition,
                            definitions,
                        )
                    }

                    is StringPropertyDefinition -> {
                        createStringSchemaDefinition(rootJsonName, rootDefinition, definitions)
                    }

                    is NumericPropertyDefinition -> {
                        createNumericSchemaDefinition(rootJsonName, rootDefinition, definitions)
                    }

                    is BooleanPropertyDefinition -> {
                        createBooleanSchemaDefinition(rootJsonName, rootDefinition, definitions)
                    }

                    is ArrayPropertyDefinition -> {
                        createArraySchemaDefinition(rootJsonName, rootDefinition, definitions)
                    }

                    is GenericPropertyDefinition -> {
                        createUnconstrainedSchemaDefinition(rootJsonName, rootDefinition, definitions)
                    }

                    else -> {
                        createDefaultSchemaDefinition(rootJsonName, definitions)
                    }
                }

            return schemaDefinition
        }

        /**
         * Creates schema definition for object types.
         */
        private fun createObjectSchemaDefinition(
            rootName: String,
            rootDefinition: ObjectPropertyDefinition,
            definitions: Map<String, PropertyDefinition>,
        ): JsonSchema =
            JsonSchema(
                schema = JSON_SCHEMA_ID_DRAFT202012,
                id = rootName,
                properties = rootDefinition.properties.orEmpty(),
                required = rootDefinition.required.orEmpty(),
                additionalProperties = rootDefinition.additionalProperties,
                description = rootDefinition.description,
                minProperties = rootDefinition.minProperties,
                maxProperties = rootDefinition.maxProperties,
                defs = definitions.takeIf { it.isNotEmpty() },
            )

        /**
         * Creates schema definition for polymorphic types (oneOf).
         */
        private fun createPolymorphicSchemaDefinition(
            rootName: String,
            rootDefinition: OneOfPropertyDefinition,
            definitions: Map<String, PropertyDefinition>,
        ): JsonSchema =
            JsonSchema(
                schema = JSON_SCHEMA_ID_DRAFT202012,
                id = rootName,
                properties = emptyMap(),
                required = emptyList(),
                additionalProperties = null,
                description = rootDefinition.description,
                oneOf = rootDefinition.oneOf,
                discriminator =
                    if (config.includeOpenAPIPolymorphicDiscriminator) {
                        rootDefinition.discriminator
                    } else {
                        null
                    },
                defs = definitions.takeIf { it.isNotEmpty() },
            )

        /**
         * Creates schema definition for string/enum root types.
         */
        private fun createStringSchemaDefinition(
            rootName: String,
            rootDefinition: StringPropertyDefinition,
            definitions: Map<String, PropertyDefinition>,
        ): JsonSchema =
            JsonSchema(
                schema = JSON_SCHEMA_ID_DRAFT202012,
                id = rootName,
                type = rootDefinition.type,
                `enum` = rootDefinition.enum?.map { JsonPrimitive(it) },
                description = rootDefinition.description,
                default = rootDefinition.default,
                minLength = rootDefinition.minLength,
                maxLength = rootDefinition.maxLength,
                pattern = rootDefinition.pattern,
                format = rootDefinition.format,
                properties = emptyMap(),
                required = emptyList(),
                additionalProperties = null,
                defs = definitions.takeIf { it.isNotEmpty() },
            )

        /**
         * Creates schema definition for numeric root types.
         */
        private fun createNumericSchemaDefinition(
            rootName: String,
            rootDefinition: NumericPropertyDefinition,
            definitions: Map<String, PropertyDefinition>,
        ): JsonSchema =
            JsonSchema(
                schema = JSON_SCHEMA_ID_DRAFT202012,
                id = rootName,
                type = rootDefinition.type,
                description = rootDefinition.description,
                minimum = rootDefinition.minimum,
                maximum = rootDefinition.maximum,
                exclusiveMinimum = rootDefinition.exclusiveMinimum,
                exclusiveMaximum = rootDefinition.exclusiveMaximum,
                properties = emptyMap(),
                required = emptyList(),
                additionalProperties = null,
                defs = definitions.takeIf { it.isNotEmpty() },
            )

        /**
         * Creates schema definition for boolean root types.
         */
        private fun createBooleanSchemaDefinition(
            rootName: String,
            rootDefinition: BooleanPropertyDefinition,
            definitions: Map<String, PropertyDefinition>,
        ): JsonSchema =
            JsonSchema(
                schema = JSON_SCHEMA_ID_DRAFT202012,
                id = rootName,
                type = rootDefinition.type,
                description = rootDefinition.description,
                properties = emptyMap(),
                required = emptyList(),
                additionalProperties = null,
                defs = definitions.takeIf { it.isNotEmpty() },
            )

        /**
         * Creates schema definition for array root types.
         */
        private fun createArraySchemaDefinition(
            rootName: String,
            rootDefinition: ArrayPropertyDefinition,
            definitions: Map<String, PropertyDefinition>,
        ): JsonSchema =
            JsonSchema(
                schema = JSON_SCHEMA_ID_DRAFT202012,
                id = rootName,
                type = rootDefinition.type,
                description = rootDefinition.description,
                items = rootDefinition.items,
                minItems = rootDefinition.minItems,
                maxItems = rootDefinition.maxItems,
                uniqueItems = rootDefinition.uniqueItems,
                properties = emptyMap(),
                required = emptyList(),
                additionalProperties = null,
                defs = definitions.takeIf { it.isNotEmpty() },
            )

        /**
         * Creates schema definition for unconstrained root types, accepting any JSON value.
         */
        private fun createUnconstrainedSchemaDefinition(
            rootName: String,
            rootDefinition: GenericPropertyDefinition,
            definitions: Map<String, PropertyDefinition>,
        ): JsonSchema =
            JsonSchema(
                schema = JSON_SCHEMA_ID_DRAFT202012,
                id = rootName,
                type = ANY_TYPE,
                description = rootDefinition.description,
                properties = emptyMap(),
                required = emptyList(),
                additionalProperties = null,
                defs = definitions.takeIf { it.isNotEmpty() },
            )

        /**
         * Creates default schema definition for other types.
         */
        private fun createDefaultSchemaDefinition(
            rootName: String,
            definitions: Map<String, PropertyDefinition>,
        ): JsonSchema =
            JsonSchema(
                schema = JSON_SCHEMA_ID_DRAFT202012,
                id = rootName,
                properties = emptyMap(),
                required = emptyList(),
                additionalProperties = config.objectAdditionalProperties,
                defs = definitions.takeIf { it.isNotEmpty() },
            )

        /**
         * Converts a type reference to a property definition.
         *
         * Named types ([TypeRef.Ref]) are always emitted as `$ref` with the definition registered
         * in `$defs` exactly once. Nullable named types use `oneOf: [{type: null}, {$ref}]`,
         * unless the config emits no null markers (then a plain `$ref`).
         * Inline types (primitives, lists, maps) are expanded directly.
         */
        @OptIn(ExperimentalSchemaGeneratorApi::class)
        private fun convertTypeRef(
            typeRef: TypeRef,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            definitions: MutableMap<String, PropertyDefinition>,
        ): PropertyDefinition =
            when (typeRef) {
                is TypeRef.Inline -> {
                    convertInlineNode(typeRef.node, typeRef.nullable, graph, jsonTypeNames, definitions)
                        .applyConstraints(typeRef.constraints)
                }

                is TypeRef.Ref -> {
                    val id = typeRef.id
                    val node =
                        checkNotNull(graph.nodes[id]) {
                            "Type reference '${id.value}' not found in type graph. " +
                                "This indicates a bug in the introspector - all referenced types " +
                                "should be present in the graph's nodes map."
                        }
                    ensureNodeInDefinitions(id, node, graph, jsonTypeNames, definitions)
                    val refDef =
                        ReferencePropertyDefinition(
                            ref = defRef(jsonTypeNames.getValue(id)),
                        ).withConstraints(node, typeRef.constraints)
                    if (typeRef.nullable && !config.omitsNullMarker) {
                        OneOfPropertyDefinition(
                            oneOf =
                                listOf(
                                    StringPropertyDefinition(type = NULL_TYPE, description = null, nullable = null),
                                    refDef,
                                ),
                            description = null,
                        )
                    } else {
                        refDef
                    }
                }
            }

        /**
         * Ensures [node] is registered in [definitions] under [id].
         * A placeholder is inserted first to safely handle circular type references.
         */
        private fun ensureNodeInDefinitions(
            id: TypeId,
            node: TypeNode,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            definitions: MutableMap<String, PropertyDefinition>,
        ) {
            val jsonName = jsonTypeNames.getValue(id)
            if (jsonName in definitions) return
            definitions[jsonName] = ReferencePropertyDefinition() // placeholder to break cycles
            definitions[jsonName] = convertNode(node, nullable = false, graph, jsonTypeNames, definitions)
        }

        /**
         * Converts inline type nodes (primitives, lists, maps) to property definitions.
         * Complex types must use named references.
         */
        private fun convertInlineNode(
            node: TypeNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            definitions: MutableMap<String, PropertyDefinition>,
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
                    convertList(node, nullable, graph, jsonTypeNames, definitions)
                }

                is MapNode -> {
                    convertMap(node, nullable, graph, jsonTypeNames, definitions)
                }

                else -> {
                    throw IllegalArgumentException(
                        "Unsupported inline node type: ${node::class.simpleName}. " +
                            "Only PrimitiveNode, AnyNode, ListNode, and MapNode can be inlined. " +
                            "Complex types like ObjectNode and EnumNode must use TypeRef.Ref.",
                    )
                }
            }

        /**
         * Converts any type node to a property definition.
         * Dispatches to specialized converters based on node type.
         */
        private fun convertNode(
            node: TypeNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            definitions: MutableMap<String, PropertyDefinition>,
        ): PropertyDefinition =
            when (node) {
                is PrimitiveNode -> convertPrimitive(node, nullable)

                // AnyNode emits {} which already accepts null — nullable flag intentionally ignored
                is AnyNode -> GenericPropertyDefinition(description = node.description)

                is ObjectNode -> convertObject(node, nullable, graph, jsonTypeNames, definitions)

                is EnumNode -> convertEnum(node, nullable)

                is ListNode -> convertList(node, nullable, graph, jsonTypeNames, definitions)

                is MapNode -> convertMap(node, nullable, graph, jsonTypeNames, definitions)

                is PolymorphicNode -> convertPolymorphic(node, nullable, graph, jsonTypeNames, definitions)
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

        /**
         * Converts object nodes (classes, data classes) to object property definitions.
         * Handles property mapping, required fields, and nullable optional properties based on config.
         */
        @Suppress("CyclomaticComplexMethod")
        private fun convertObject(
            node: ObjectNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            definitions: MutableMap<String, PropertyDefinition>,
        ): PropertyDefinition {
            // Build required list based on config flags
            val required =
                node.properties
                    .filter { property ->
                        property.value is PropertyValue.Const ||
                            when {
                                config.respectDefaultPresence -> {
                                    property.isPresenceRequired() ||
                                        (config.requireNullableFields && property.type.nullable)
                                }

                                config.requireNullableFields -> {
                                    true
                                }

                                else -> {
                                    !property.type.nullable
                                }
                            }
                    }.filterNot { config.omitsNullMarker && it.type.nullable && it.value !is PropertyValue.Const }
                    .map { it.name }
                    .toSet()

            // Convert all properties
            val properties =
                node.properties.associate { property ->
                    val isRequired = property.name in required

                    val propertyDef = convertTypeRef(property.type, graph, jsonTypeNames, definitions)

                    val withDefaultOrConst =
                        applyDefaultOrConst(propertyDef, property, isRequired, config.omitsNullMarker)

                    // Add description if available
                    val finalDef =
                        property.description?.let { desc ->
                            setDescription(withDefaultOrConst, desc)
                        } ?: withDefaultOrConst
                    property.name to finalDef
                }

            return ObjectPropertyDefinition(
                type = if (nullable && config.useUnionTypes) OBJECT_OR_NULL_TYPE else OBJECT_TYPE,
                description = node.description,
                nullable = config.nullableFlag(nullable),
                properties = properties,
                required = required.toList(),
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
                    enum = node.entries,
                )
            return node.defaultValue?.let { setDefaultValue(base, it) } ?: base
        }

        private fun convertList(
            node: ListNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            definitions: MutableMap<String, PropertyDefinition>,
        ): PropertyDefinition {
            val items = convertElement(node.element, graph, jsonTypeNames, definitions)
            return ArrayPropertyDefinition(
                type = if (nullable && config.useUnionTypes) ARRAY_OR_NULL_TYPE else ARRAY_TYPE,
                description = node.description,
                nullable = config.nullableFlag(nullable),
                items = items.takeIf { it !is GenericPropertyDefinition },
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
            definitions: MutableMap<String, PropertyDefinition>,
        ): PropertyDefinition =
            convertTypeRef(typeRef, graph, jsonTypeNames, definitions)
                .let { if (typeRef.nullable && config.omitsNullMarker) it.withNullBranch() else it }

        private fun convertMap(
            node: MapNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            definitions: MutableMap<String, PropertyDefinition>,
        ): PropertyDefinition {
            // Maps are represented as objects with additionalProperties
            // The value type determines what additionalProperties accepts
            val valuePropertyDef = convertElement(node.value, graph, jsonTypeNames, definitions)

            return ObjectPropertyDefinition(
                type = if (nullable && config.useUnionTypes) OBJECT_OR_NULL_TYPE else OBJECT_TYPE,
                description = node.description,
                nullable = config.nullableFlag(nullable),
                additionalProperties = AdditionalPropertiesSchema(valuePropertyDef),
            )
        }

        /**
         * Converts sealed class hierarchies to JSON Schema oneOf with $ref and $defs.
         *
         * Resolves each subtype node directly (bypassing `convertTypeRef`) so the full definition
         * is available for discriminator injection before registration in `$defs`.
         *
         * @param node Polymorphic node with subtypes and discriminator
         * @param nullable Unused — nullable wrapping is handled by [convertTypeRef]
         * @param graph Type graph with all definitions
         * @param definitions Map to collect type definitions for $defs
         * @return [OneOfPropertyDefinition] with `$ref` entries for each subtype
         */
        @Suppress("LongMethod", "UnusedParameter")
        private fun convertPolymorphic(
            node: PolymorphicNode,
            nullable: Boolean,
            graph: TypeGraph,
            jsonTypeNames: Map<TypeId, String>,
            definitions: MutableMap<String, PropertyDefinition>,
        ): PropertyDefinition {
            // Convert each subtype via ensureNodeInDefinitions, then inject discriminator
            val subtypeRefs =
                node.subtypes.map { subtypeRef ->
                    val subtypeNode =
                        checkNotNull(graph.nodes[subtypeRef.id]) {
                            "Subtype '${subtypeRef.id.value}' not found in type graph"
                        }
                    val typeName = jsonTypeNames.getValue(subtypeRef.id)
                    val wireName = graph.wireName(subtypeRef, typeName)

                    // Register subtype through the shared cycle-safe path
                    ensureNodeInDefinitions(subtypeRef.id, subtypeNode, graph, jsonTypeNames, definitions)

                    // Inject discriminator property into the registered definition if not already present
                    val registered = definitions[typeName]
                    if (registered is ObjectPropertyDefinition && config.includePolymorphicDiscriminator) {
                        val discriminatorProperty =
                            StringPropertyDefinition(
                                constValue = JsonPrimitive(wireName),
                            )
                        val existing = registered.properties.orEmpty()[node.discriminator.name]

                        if (existing == null) {
                            definitions[typeName] =
                                registered.copy(
                                    properties =
                                        mapOf(node.discriminator.name to discriminatorProperty) +
                                            registered.properties.orEmpty(),
                                    required = listOf(node.discriminator.name) + registered.required.orEmpty(),
                                )
                        } else {
                            // Already injected on an earlier visit; anything else is a real subtype property.
                            check(existing == discriminatorProperty) {
                                "Property '${node.discriminator.name}' of '$typeName' collides with the " +
                                    "polymorphic discriminator of '${node.name}'"
                            }
                        }
                    }

                    // Return a reference to this definition
                    ReferencePropertyDefinition(ref = defRef(typeName))
                }

            // Convert discriminator with proper $ref paths if OpenAPI polymorphic discriminator is enabled.
            // Mapping keys are the discriminator values and must match the subtype `const` values
            // injected above, so they are derived from the resolved type names of `node.subtypes`
            // rather than taken from the introspector-provided keys (front-end specific, may be absent).
            val discriminator =
                if (
                    config.includePolymorphicDiscriminator &&
                    config.includeOpenAPIPolymorphicDiscriminator
                ) {
                    node.discriminator.let { disc ->
                        val mapping =
                            disc.mapping?.let {
                                node.subtypes.associate { subtype ->
                                    val typeName = jsonTypeNames.getValue(subtype.id)
                                    graph.wireName(subtype, typeName) to defRef(typeName)
                                }
                            }
                        Discriminator(
                            propertyName = disc.name,
                            mapping = mapping,
                        )
                    }
                } else {
                    null
                }

            return OneOfPropertyDefinition(
                oneOf = subtypeRefs,
                discriminator = discriminator,
                description = node.description,
            )
        }
    }
