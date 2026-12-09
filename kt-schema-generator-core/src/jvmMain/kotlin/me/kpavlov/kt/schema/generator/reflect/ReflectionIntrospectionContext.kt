package me.kpavlov.kt.schema.generator.reflect

import me.kpavlov.kt.schema.generator.core.Config
import me.kpavlov.kt.schema.generator.core.InternalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.core.defaultPrimitiveTypeKinds
import me.kpavlov.kt.schema.generator.core.ir.AnyNode
import me.kpavlov.kt.schema.generator.core.ir.BaseIntrospectionContext
import me.kpavlov.kt.schema.generator.core.ir.Constraint
import me.kpavlov.kt.schema.generator.core.ir.Discriminator
import me.kpavlov.kt.schema.generator.core.ir.EnumNode
import me.kpavlov.kt.schema.generator.core.ir.Introspections
import me.kpavlov.kt.schema.generator.core.ir.ListNode
import me.kpavlov.kt.schema.generator.core.ir.Literal
import me.kpavlov.kt.schema.generator.core.ir.MapNode
import me.kpavlov.kt.schema.generator.core.ir.ObjectNode
import me.kpavlov.kt.schema.generator.core.ir.PolymorphicNode
import me.kpavlov.kt.schema.generator.core.ir.PrimitiveKind
import me.kpavlov.kt.schema.generator.core.ir.PrimitiveNode
import me.kpavlov.kt.schema.generator.core.ir.Property
import me.kpavlov.kt.schema.generator.core.ir.PropertyValue
import me.kpavlov.kt.schema.generator.core.ir.SubtypeRef
import me.kpavlov.kt.schema.generator.core.ir.TypeId
import me.kpavlov.kt.schema.generator.core.ir.TypeRef
import me.kpavlov.kt.schema.generator.core.ir.builtInConstraintsFor
import me.kpavlov.kt.schema.generator.core.ir.toLiteral
import me.kpavlov.kt.schema.generator.core.ir.withAddedConstraints
import me.kpavlov.kt.schema.generator.core.ir.withNullable
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.KTypeProjection
import kotlin.reflect.KVisibility
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.createType
import kotlin.reflect.full.withNullability
import kotlin.reflect.typeOf

/**
 * Reflection-based introspection context based on [KType].
 *
 * Only [KClass] classifiers are supported. Generic objects are resolved against their type arguments,
 * with each application getting its own definition; a star projection is treated as `Any?`.
 */
@OptIn(InternalSchemaGeneratorApi::class)
@Suppress("TooManyFunctions")
internal class ReflectionIntrospectionContext : BaseIntrospectionContext<KType>() {
    /**
     * This is a shared instance, so different schema generation runs would reuse the same class metadata cache.
     */
    private val defaultValueExtractor = DefaultValueExtractor

    /**
     * Converts a [KType] to a [TypeRef].
     * This is the main entry point for type conversion.
     *
     * Handles:
     * - Nullability from descriptor.isNullable
     * - Primitives (inlined)
     * - Collections (List, Map) (inlined)
     * - Inline value classes (flattened to their wrapped element's type)
     * - Enums (referenced via TypeId)
     * - Objects/Classes (referenced via TypeId)
     * - Polymorphic types (referenced via TypeId)
     */
    @Suppress("ReturnCount")
    override fun toRef(type: KType): TypeRef {
        val klass = type.klass
        val nullable = type.effectiveNullable()

        // Check cache first
        typeRefCache[type]?.let { cachedRef ->
            return if (nullable && !cachedRef.nullable) {
                cachedRef.withNullable(true)
            } else {
                cachedRef
            }
        }

        // kotlin.Any / java.lang.Object: any value — emit empty schema {}
        if (klass == Any::class) {
            return TypeRef.Inline(AnyNode(), nullable)
        }

        // Opaque types (kotlinx.serialization.json and Jackson databind node hierarchy):
        // treated as any JSON value — emit empty schema {}
        if (klass.qualifiedName in Config.opaqueTypeNames) {
            return TypeRef.Inline(AnyNode(), nullable)
        }

        // Try to convert to primitive type — either a Kotlin built-in or a known third-party
        // type with a single well-defined JSON primitive shape (e.g. Jackson's StringNode).
        primitiveKindFor(klass)?.let { primitiveKind ->
            val ref = TypeRef.Inline(PrimitiveNode(primitiveKind), nullable, builtInConstraintsFor(klass.qualifiedName))
            if (!nullable) typeRefCache[type] = ref
            return ref
        }

        // @JvmInline value classes serialize as their wrapped value, not as an object with one
        // property, so flatten them to the wrapped type's schema (same idea as the kotlinx.serialization
        // front end's descriptor.isInline handling, just reached via reflection here).
        if (klass.isValue) return flattenInlineValueClass(type)

        // Handle different kinds
        return when {
            isListLike(klass) -> handleListType(type)
            isMapLike(klass) -> handleMapType(type)
            isEnumClass(klass) -> handleEnumType(type)
            klass.isSealed -> handleSealedType(type)
            else -> handleObjectType(type)
        }
    }

    //region KClass type matchers

    /**
     * Whether [this] type should be treated as nullable — either natively (Kotlin `?`) or by
     * convention (its resolved class's simple name matches a configured nullable-type-name
     * glob pattern, e.g. `*Opt`).
     */
    private fun KType.effectiveNullable(): Boolean =
        isMarkedNullable || Introspections.isNullableTypeName(klass.simpleName)

    /**
     * Checks and maps a class to its corresponding [PrimitiveKind] — either a Kotlin built-in
     * primitive, or a known third-party type with a single well-defined JSON primitive shape
     * (currently Jackson's databind leaf/numeric-abstraction node types, e.g. StringNode, IntNode).
     * Returns null if the class is not a supported primitive type.
     */
    private fun primitiveKindFor(klass: KClass<*>): PrimitiveKind? =
        when (klass) {
            String::class -> PrimitiveKind.STRING
            Boolean::class -> PrimitiveKind.BOOLEAN
            Byte::class, Short::class, Int::class, UByte::class, UShort::class, UInt::class -> PrimitiveKind.INT
            Long::class, ULong::class -> PrimitiveKind.LONG
            Float::class -> PrimitiveKind.FLOAT
            Double::class -> PrimitiveKind.DOUBLE
            Char::class -> PrimitiveKind.STRING
            else -> PRIMITIVE_TYPE_KINDS[klass.qualifiedName]
        }

    /**
     * Checks if a class is list-like (List, Collection, or Iterable).
     */
    private fun isListLike(klass: KClass<*>): Boolean = Iterable::class.java.isAssignableFrom(klass.java)

    /**
     * Checks if a class is a map-like type (Map).
     */
    private fun isMapLike(klass: KClass<*>): Boolean = Map::class.java.isAssignableFrom(klass.java)

    /**
     * Checks if a class is an enum class.
     */
    private fun isEnumClass(klass: KClass<*>): Boolean = !klass.isData && klass.java.isEnum

    /**
     * Extracts a type argument from a supertype of [klass].
     * Searches through direct supertypes using [superType]'s `isAssignableFrom` to match
     * both the exact type and its subtypes (e.g., [Iterable] matches [List]/[Collection]).
     * Returns null if no matching supertype is found or the argument index is out of bounds.
     */
    private fun superTypeArg(
        klass: KClass<*>,
        superType: KClass<*>,
        argumentIndex: Int,
    ): KType? {
        val found =
            klass.supertypes.firstOrNull {
                val classifier = it.classifier as? KClass<*> ?: return@firstOrNull false
                superType.java.isAssignableFrom(classifier.java)
            } ?: return null
        return found.arguments.getOrNull(argumentIndex)?.type
    }

    //endregion

    //region KType to TypeRef conversion handlers

    /**
     * Handles list-like types (List, Collection, Iterable).
     * Falls back to supertype type arguments when the direct type arguments are unavailable
     * (e.g., for classes like [kotlinx.serialization.json.JsonArray] that implement
     * [List] with concrete type arguments).
     */
    private fun handleListType(type: KType): TypeRef {
        // Only fall back to supertype arguments for non-generic wrappers (e.g. JsonArray).
        // When the type already declares arguments, honour them so star projections like
        // List<*> resolve to a null element instead of leaking a raw type parameter.
        val elementType =
            if (type.arguments.isEmpty()) {
                superTypeArg(type.klass, Iterable::class, 0)
            } else {
                type.arguments.firstOrNull()?.type
            }

        val elementRef =
            elementType
                ?.let { toRef(it) }
                ?: TypeRef.Inline(PrimitiveNode(PrimitiveKind.STRING), false)

        val ref = TypeRef.Inline(ListNode(elementRef), type.effectiveNullable())
        if (!type.effectiveNullable()) typeRefCache[type] = ref
        return ref
    }

    /**
     * Handles Map types.
     * Falls back to supertype type arguments when the direct type arguments are unavailable
     * (e.g., for classes like [kotlinx.serialization.json.JsonObject] that implement
     * [Map] with concrete type arguments).
     */
    private fun handleMapType(type: KType): TypeRef {
        // Only fall back to supertype arguments for non-generic wrappers (e.g. JsonObject).
        // When the type already declares arguments, honour them so star projections like
        // Map<*, *> resolve to null key/value instead of leaking raw type parameters.
        val hasArguments = type.arguments.isNotEmpty()
        val keyType =
            if (hasArguments) type.arguments.getOrNull(0)?.type else superTypeArg(type.klass, Map::class, 0)
        val valueType =
            if (hasArguments) type.arguments.getOrNull(1)?.type else superTypeArg(type.klass, Map::class, 1)

        val keyRef =
            keyType
                ?.let { toRef(it) }
                ?: TypeRef.Inline(PrimitiveNode(PrimitiveKind.STRING), false)

        val valueRef =
            valueType
                ?.let { toRef(it) }
                ?: TypeRef.Inline(PrimitiveNode(PrimitiveKind.STRING), false)

        val ref = TypeRef.Inline(MapNode(keyRef, valueRef), type.effectiveNullable())
        if (!type.effectiveNullable()) typeRefCache[type] = ref
        return ref
    }

    /**
     * Flattens an inline value class to the schema of its single wrapped property.
     *
     * On the JVM, a `@JvmInline value class` is erased to its wrapped value at the call site
     * (e.g. a `Double`), never boxed as `{"value": 14.5}`, so the schema must follow suit.
     *
     * For a generic value class (`value class Wrapper<T>(val value: T)`), the type parameters in
     * the wrapped type are substituted with the use-site type arguments (`Wrapper<Int>` flattens
     * to an integer) before it is resolved.
     *
     * A class-level `@Description` on the value class is carried over onto the flattened
     * node, since there is no wrapper object left to attach it to.
     *
     * Recursive value classes are handled by [flattenValueClass].
     *
     * Falls back to [handleObjectType] when the wrapped property can't be determined.
     */
    private fun flattenInlineValueClass(type: KType): TypeRef {
        val klass = type.klass
        val declaredWrappedType =
            findPrimaryConstructor(klass)?.parameters?.singleOrNull()?.type ?: return handleObjectType(type)

        val bindings = typeArgumentBindings(type)
        val wrappedType =
            if (bindings.isEmpty()) declaredWrappedType else substituteTypeParameters(declaredWrappedType, bindings)

        val nullable = type.effectiveNullable()
        val wrappedRef =
            flattenValueClass(
                key = type.withNullability(false),
                id = createAppliedTypeId(type),
                nullable = nullable,
                wrappedNullable = wrappedType.isMarkedNullable,
                description = extractDescription(klass.java.annotations.toList()),
            ) { toRef(wrappedType) }

        val ref = if (nullable && !wrappedRef.nullable) wrappedRef.withNullable(true) else wrappedRef
        if (!nullable) typeRefCache[type] = ref
        return ref
    }

    /**
     * Returns [type] with every [KTypeParameter] found in [bindings] replaced by its bound type,
     * recursing into type arguments (e.g. `List<T>` becomes `List<Int>`).
     *
     * Rebuilding the type, rather than resolving parameters during [toRef], keeps [typeRefCache]
     * correct: `List<Int>` and `List<String>` are distinct keys, whereas `List<T>` would be shared.
     * A `T?` use keeps its nullability. Parameters without a binding are left as is.
     */
    private fun substituteTypeParameters(
        type: KType,
        bindings: Map<KTypeParameter, KType>,
    ): KType =
        when (val classifier = type.classifier) {
            is KTypeParameter -> {
                bindings[classifier]?.let { bound ->
                    if (type.isMarkedNullable) bound.withNullability(true) else bound
                } ?: type
            }

            is KClass<*> -> {
                if (type.arguments.isEmpty()) {
                    type
                } else {
                    classifier.createType(
                        arguments =
                            type.arguments.map { projection ->
                                projection.type?.let {
                                    KTypeProjection(projection.variance, substituteTypeParameters(it, bindings))
                                } ?: projection
                            },
                        nullable = type.isMarkedNullable,
                    )
                }
            }

            else -> {
                type
            }
        }

    /**
     * Handles enum types by creating an EnumNode and adding it to discovered nodes.
     */
    private fun handleEnumType(type: KType): TypeRef {
        val id = createTypeId(type.klass)
        val ref = namedRef(type, id, type.effectiveNullable()) { createEnumNode(type.klass) }
        if (!type.effectiveNullable()) typeRefCache[type] = ref
        return ref
    }

    /**
     * Handles object/class types by creating an ObjectNode.
     */
    private fun handleObjectType(type: KType): TypeRef {
        val klass = type.klass
        if (type.arguments.isNotEmpty() && exceedsApplicationNesting { it.classifier == klass }) {
            return TypeRef.Inline(AnyNode(), type.effectiveNullable())
        }
        val id = createAppliedTypeId(type)

        withCycleDetection(type, id) {
            createObjectNode(klass, id, typeArgumentBindings(type))
        }

        val ref = TypeRef.Ref(id, type.effectiveNullable())
        if (!type.effectiveNullable()) typeRefCache[type] = ref
        return ref
    }

    /**
     * Handles sealed types by creating a PolymorphicNode and processing each sealed subclass.
     */
    private fun handleSealedType(type: KType): TypeRef {
        val klass = type.klass
        val id = createTypeId(klass)

        withCycleDetection(type, id) {
            val filteredSubclasses = klass.filteredSealedSubclasses()
            val polymorphicNode = createPolymorphicNode(klass, filteredSubclasses)

            filteredSubclasses.forEach { subclass ->
                toRef(subclass.createType())
            }

            polymorphicNode
        }

        val ref = TypeRef.Ref(id, type.effectiveNullable())
        if (!type.effectiveNullable()) typeRefCache[type] = ref
        return ref
    }

    //endregion

    //region Create methods

    /**
     * Creates a [TypeId] from the declaration identity of a [KClass]: its qualified name, or the
     * JVM class name for local and anonymous classes. Name overrides do not affect it.
     */
    private fun createTypeId(klass: KClass<*>): TypeId = TypeId(klass.qualifiedName ?: klass.java.name)

    /**
     * Creates the [TypeId] of [type] including its type arguments, such as `pkg.Box<kotlin.String?>`, see
     * [applicationId].
     */
    private fun createAppliedTypeId(type: KType): TypeId =
        applicationId(createTypeId(type.klass).value, type.arguments.map(::argumentId))

    private fun argumentId(projection: KTypeProjection): String? {
        val type = projection.type?.takeIf { it.classifier is KClass<*> } ?: return null
        return createAppliedTypeId(type).value + if (type.isMarkedNullable) "?" else ""
    }

    /** Binds each type parameter of [type]'s class to its argument; a star projection binds `Any?`. */
    private fun typeArgumentBindings(type: KType): Map<KTypeParameter, KType> =
        type.klass.typeParameters.zip(type.arguments).associate { (parameter, argument) ->
            parameter to (argument.type ?: typeOf<Any?>())
        }

    /**
     * Creates an [EnumNode] from an enum [KClass].
     *
     * Respects `@SerialName` on the enum class (overrides the class name)
     * and on individual enum entries (overrides the entry name in the schema).
     */
    private fun createEnumNode(klass: KClass<*>): EnumNode {
        @Suppress("UNCHECKED_CAST")
        val enumConstants = (klass.java as Class<out Enum<*>>).enumConstants
        var defaultValue: String? = null
        val entries =
            enumConstants.map { constant ->
                val annotations = enumEntryAnnotations(constant)
                val entryName = enumEntryName(constant, annotations)
                if (defaultValue == null && isEnumDefaultAnnotated(annotations)) defaultValue = entryName
                entryName
            }
        val nameOverride = extractNameOverride(klass.java.annotations.toList())
        return EnumNode(
            name = nameOverride ?: klass.qualifiedName ?: klass.simpleName ?: "UnknownEnum",
            entries = entries,
            defaultValue = defaultValue,
            description = extractDescription(klass.java.annotations.toList()),
        )
    }

    private fun enumEntryAnnotations(constant: Enum<*>): List<Annotation> =
        constant.declaringJavaClass
            .getField(constant.name)
            .annotations
            .toList()

    /** The entry name emitted in the schema's `enum` array: the name override if present, else the constant name. */
    private fun enumEntryName(
        constant: Enum<*>,
        annotations: List<Annotation> = enumEntryAnnotations(constant),
    ): String = extractNameOverride(annotations) ?: constant.name

    /**
     * Creates an [ObjectNode] for the application of [klass] identified by [id], resolving the type
     * parameters of its properties with [bindings].
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun createObjectNode(
        klass: KClass<*>,
        id: TypeId,
        bindings: Map<KTypeParameter, KType>,
    ): ObjectNode {
        val properties = mutableListOf<Property>()

        // Find sealed parent classes to inherit property descriptions
        val sealedParents =
            klass.supertypes
                .mapNotNull { it.classifier as? KClass<*> }
                .filter { it.isSealed }

        // Build a map of parent property descriptions, name overrides and properties
        val parentPropertyDescriptions = mutableMapOf<String, String>()
        val parentPropertyNameOverrides = mutableMapOf<String, String>()
        val parentPropertyConstraints = mutableMapOf<String, List<Constraint>>()
        val parentProperties = mutableSetOf<String>()
        sealedParents.forEach { parent ->
            parent.members
                .filterIsInstance<KProperty<*>>()
                .forEach { prop ->
                    parentProperties.add(prop.name)
                    // Use the full annotation set (incl. `@get:`-targeted) so idiomatic Jackson
                    // placements like `@get:JsonProperty` on the parent are recognized too.
                    val parentAnnotations = collectPropertyAnnotations(prop)
                    extractDescription(parentAnnotations)?.let { parentPropertyDescriptions[prop.name] = it }
                    extractNameOverride(parentAnnotations)?.let { parentPropertyNameOverrides[prop.name] = it }
                    extractConstraints(parentAnnotations)
                        .takeIf { it.isNotEmpty() }
                        ?.let { parentPropertyConstraints[prop.name] = it }
                }
        }

        // Try to extract default values by creating an instance
        val defaultValues = defaultValueExtractor.extractDefaultValues(klass)

        // Extract properties from primary constructor using shared method
        val constructorProperties = extractConstructorProperties(klass, defaultValues, bindings)

        // Track which properties were processed from constructor
        val processedProperties = constructorProperties.map { it.name }.toMutableSet()

        // Original (pre-rename) constructor parameter names, used to detect sealed-parent
        // properties already satisfied via a renamed constructor override (see below) —
        // `processedProperties` above holds the emitted/renamed names, not the declaration names.
        val constructorParameterNames =
            findPrimaryConstructor(klass)
                ?.parameters
                ?.mapNotNull { it.name }
                ?.toSet()
                .orEmpty()

        // If there are sealed parents, inherit descriptions and constraints from the parent if needed
        if (sealedParents.isNotEmpty()) {
            constructorProperties.forEach { prop ->
                val updatedProp =
                    prop.copy(
                        description = prop.description ?: parentPropertyDescriptions[prop.name],
                        type =
                            prop.type.withAddedConstraints("${klass.qualifiedName}.${prop.name}") {
                                parentPropertyConstraints[prop.name].orEmpty()
                            },
                    )
                properties += updatedProp
            }
        } else {
            properties += constructorProperties
        }

        // Add inherited properties from sealed parents that weren't in the constructor
        val inheritedPropertyNames = parentProperties - constructorParameterNames
        inheritedPropertyNames.forEach { propertyName ->
            // Find the property in the current class (inherited)
            val property = findPropertyByName(klass, propertyName) ?: return@forEach
            val extra =
                buildExtraProperty(
                    property = property,
                    bindings = bindings,
                    defaultValues = defaultValues,
                    fallbackDescription = parentPropertyDescriptions[propertyName],
                    fallbackNameOverride = parentPropertyNameOverrides[propertyName],
                ) ?: return@forEach

            properties += extra
            processedProperties += propertyName
            processedProperties += extra.name
        }

        // Add public properties for objects (singletons) that weren't in the constructor or from parents
        if (klass.objectInstance != null) {
            klass.members
                .filterIsInstance<KProperty<*>>()
                .filter { it.visibility == KVisibility.PUBLIC }
                .forEach { prop ->
                    if (prop.name in processedProperties) return@forEach
                    val extra = buildExtraProperty(prop, bindings, defaultValues) ?: return@forEach

                    properties += extra
                    processedProperties += prop.name
                    processedProperties += extra.name
                }
        }

        val nameOverride = extractNameOverride(klass.java.annotations.toList())
        // A local or anonymous class has no qualified name, so its simple name stands in for the id.
        val declaredName = if (klass.qualifiedName != null) id.value else klass.simpleName ?: "UnknownClass"
        return ObjectNode(
            name = nameOverride ?: declaredName,
            properties = properties,
            description = extractDescription(klass.java.annotations.toList()),
        )
    }

    /**
     * Builds a [Property] for a property discovered outside the primary constructor — either
     * inherited from a sealed parent or declared on a singleton object. Shared by both call
     * sites in [createObjectNode] so ignore/name-override/description resolution stays in sync.
     *
     * @param fallbackDescription description to use when [property]'s own annotations have none
     *   (e.g. inherited from the sealed parent's declaration)
     * @param fallbackNameOverride name override to use when [property]'s own annotations have
     *   none (e.g. declared only on the sealed parent's declaration)
     * @return the built [Property], or null if [property] is annotated as ignored
     */
    private fun buildExtraProperty(
        property: KProperty<*>,
        bindings: Map<KTypeParameter, KType>,
        defaultValues: Map<String, Any?>,
        fallbackDescription: String? = null,
        fallbackNameOverride: String? = null,
    ): Property? {
        val annotations = collectPropertyAnnotations(property)
        if (isSchemaIgnored(annotations)) return null

        val propertyType = substituteTypeParameters(property.returnType, bindings)
        val typeRef =
            toRef(propertyType)
                .let { if (isNullableAnnotated(annotations)) it.withNullable(true) else it }
                .withAddedConstraints(property.memberName()) { extractConstraints(annotations) }
        // An inherited property with a fixed value is a constant (and thus required);
        // otherwise it's optional by convention (type-name pattern or explicit optional annotation).
        val fixedValue = defaultValues[property.name]
        val annotationDefault = extractDefaultValueOverride(annotations)
        val fixedLiteral = fixedValue?.toLiteral(::enumEntryName)
        val value =
            when {
                fixedLiteral != null -> PropertyValue.Const(fixedLiteral)
                annotationDefault != null && fixedValue == null ->
                    PropertyValue.Default(Literal.Str(annotationDefault))

                else -> PropertyValue.None
            }
        return Property(
            name = extractNameOverride(annotations) ?: fallbackNameOverride ?: property.name,
            type = typeRef,
            description = extractDescription(annotations) ?: fallbackDescription,
            optional =
                fixedValue == null &&
                    (isOptionalTypeName(propertyType.klass) || isOptionalAnnotated(annotations)),
            value = value,
        )
    }

    /**
     * Creates a [PolymorphicNode] from a [KClass] using the given [sealedSubclasses]
     * (already filtered to exclude `@SchemaIgnore`-annotated subtypes).
     */
    private fun createPolymorphicNode(
        klass: KClass<*>,
        sealedSubclasses: List<KClass<*>>,
    ): PolymorphicNode {
        val annotations = klass.java.annotations.toList()
        val nameOverride = extractNameOverride(annotations)
        val name = nameOverride ?: klass.qualifiedName ?: klass.simpleName ?: "UnknownSealed"

        val subtypes =
            sealedSubclasses.map { subclass ->
                SubtypeRef(
                    id = createTypeId(subclass),
                    discriminatorValue = extractNameOverride(subclass.java.annotations.toList()),
                )
            }

        // Build discriminator mapping: wire name -> TypeId
        val discriminatorMapping =
            sealedSubclasses.associate { subclass ->
                (extractNameOverride(subclass.java.annotations.toList()) ?: createTypeId(subclass).value) to
                    createTypeId(subclass)
            }

        return PolymorphicNode(
            name = name,
            subtypes = subtypes,
            discriminator =
                Discriminator(
                    name = discriminatorPropertyName(klass),
                    mapping = discriminatorMapping,
                ),
            description = extractDescription(annotations),
        )
    }

    /** Resolves the discriminator name declared on [klass] or, for nested sealed types, on a supertype. */
    private fun discriminatorPropertyName(klass: KClass<*>): String =
        discriminatorName(sequenceOf(klass) + klass.allSuperclasses) {
            extractDiscriminatorPropertyName(it.java.annotations.toList())
        }

    /**
     * Returns sealed subclasses excluding those annotated with a recognized ignore annotation.
     */
    private fun KClass<*>.filteredSealedSubclasses(): List<KClass<*>> =
        sealedSubclasses.filter { !isSchemaIgnored(it.annotations) }

    //endregion

    /**
     * Extracts properties from the primary constructor of a class.
     *
     * This method processes constructor parameters to create Property objects,
     * handling type conversion, default values, descriptions, and nullability.
     *
     * @param klass The class whose constructor to analyse
     * @param defaultValues Map of property names to their default values (from DefaultValueExtractor)
     * @param bindings Type arguments of the class, applied to the types of its parameters
     * @return the constructor properties
     */
    private fun extractConstructorProperties(
        klass: KClass<*>,
        defaultValues: Map<String, Any?>,
        bindings: Map<KTypeParameter, KType>,
    ): List<Property> {
        val properties = mutableListOf<Property>()

        val constructor = findPrimaryConstructor(klass)

        constructor?.parameters?.forEach { param ->
            val kotlinName = param.name ?: return@forEach

            // Collect annotations from the parameter, property, getter, and backing field
            val annotations = collectConstructorAnnotations(klass, kotlinName, param.annotations)

            // Skip properties marked with an ignore annotation (e.g. @JsonIgnore)
            if (isSchemaIgnored(annotations)) return@forEach

            // Name override (e.g. @SerialName, @JsonProperty), else Kotlin property name
            val propertyName = extractNameOverride(annotations) ?: kotlinName

            val propertyType = substituteTypeParameters(param.type, bindings)
            val typeRef =
                toRef(propertyType)
                    .let { if (isNullableAnnotated(annotations)) it.withNullable(true) else it }
                    .withAddedConstraints("${klass.qualifiedName}.$kotlinName") { extractConstraints(annotations) }

            // A property is optional when it has a Kotlin default value, or when it's marked
            // optional by convention (type-name pattern or `@Nullable`-style annotation) — the latter
            // mainly matters for front ends without native default-value support, but applies
            // uniformly here for consistency.
            val optional =
                param.isOptional ||
                    isOptionalTypeName(propertyType.klass) ||
                    isOptionalAnnotated(annotations)

            properties +=
                Property(
                    name = propertyName,
                    type = typeRef,
                    description = extractDescription(annotations),
                    optional = optional,
                    value =
                        defaultValueOf(
                            param = param,
                            kotlinDefaults = defaultValues,
                            annotationDefault = extractDefaultValueOverride(annotations),
                        ),
                )
        }

        return properties
    }

    /**
     * Resolves the [PropertyValue] of a constructor [param]: a real Kotlin default takes precedence;
     * an annotation-provided default (e.g. `@JsonProperty(defaultValue = "...")`) fills in when there
     * is no real non-null value — mainly matters for front ends without native default-value support.
     */
    private fun defaultValueOf(
        param: KParameter,
        kotlinDefaults: Map<String, Any?>,
        annotationDefault: String?,
    ): PropertyValue {
        val obtained = param.isOptional && param.name in kotlinDefaults
        val kotlinValue = if (obtained) kotlinDefaults[param.name] else null
        return when {
            kotlinValue != null ->
                kotlinValue
                    .toLiteral(::enumEntryName)
                    ?.let(PropertyValue::Default)
                    ?: PropertyValue.UnknownDefault

            annotationDefault != null -> PropertyValue.Default(Literal.Str(annotationDefault))

            obtained -> PropertyValue.Default(Literal.Null)

            param.isOptional -> PropertyValue.UnknownDefault

            else -> PropertyValue.None
        }
    }

    private companion object {
        /**
         * Fully qualified third-party type names mapped to the [PrimitiveKind] they represent
         * (e.g. Jackson's `StringNode` -> `STRING`).
         */
        val PRIMITIVE_TYPE_KINDS: Map<String, PrimitiveKind> = defaultPrimitiveTypeKinds()
    }
}
