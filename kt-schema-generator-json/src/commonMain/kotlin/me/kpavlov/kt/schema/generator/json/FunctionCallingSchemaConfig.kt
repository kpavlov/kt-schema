@file:OptIn(ExperimentalSchemaGeneratorApi::class)

package me.kpavlov.kt.schema.generator.json

import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi

/**
 * Configuration for function calling schema transformers.
 *
 * Extends [JsonSchemaConfig] with defaults optimized for LLM function calling.
 * By default, uses strict mode settings to comply with OpenAI function calling requirements.
 *
 * @property strictMode Whether to set `strict: true` flag in function calling schema output.
 *                      Required for OpenAI Structured Outputs and function calling strict mode.
 *                      Requires [allowAdditionalProperties] to be `false`.
 *
 * @see [OpenAI Function Calling](https://developers.openai.com/api/docs/guides/function-calling)
 */
public class FunctionCallingSchemaConfig internal constructor(
    respectDefaultPresence: Boolean,
    requireNullableFields: Boolean,
    useUnionTypes: Boolean,
    useNullableField: Boolean,
    includePolymorphicDiscriminator: Boolean,
    /**
     * Whether to set the `strict: true` flag in function calling schema output.
     *
     * When `true`, the generated schema includes `"strict": true` in the JSON output.
     * Required for OpenAI Structured Outputs and function calling strict mode.
     *
     * Default: `true`
     */
    public val strictMode: Boolean,
    allowAdditionalProperties: Boolean,
    definitionNamingStrategy: DefinitionNamingStrategy?,
) : JsonSchemaConfig(
        respectDefaultPresence = respectDefaultPresence,
        requireNullableFields = requireNullableFields,
        useUnionTypes = useUnionTypes,
        useNullableField = useNullableField,
        includePolymorphicDiscriminator = includePolymorphicDiscriminator,
        includeOpenAPIPolymorphicDiscriminator = false,
        allowAdditionalProperties = allowAdditionalProperties,
        shortDefinitionNames = false,
        definitionNamingStrategy = definitionNamingStrategy,
    ) {
    /** Creates a configuration with the default values. */
    public constructor() : this(respectDefaultPresence = JsonSchemaConfig.Default.respectDefaultPresence)

    /** Creates a configuration; each parameter is documented on the property of the same name. */
    public constructor(
        respectDefaultPresence: Boolean = JsonSchemaConfig.Default.respectDefaultPresence,
        requireNullableFields: Boolean = JsonSchemaConfig.Default.requireNullableFields,
        useUnionTypes: Boolean = JsonSchemaConfig.Default.useUnionTypes,
        useNullableField: Boolean = JsonSchemaConfig.Default.useNullableField,
        includePolymorphicDiscriminator: Boolean = JsonSchemaConfig.Default.includePolymorphicDiscriminator,
        strictMode: Boolean = true,
        allowAdditionalProperties: Boolean = false,
    ) : this(
        respectDefaultPresence = respectDefaultPresence,
        requireNullableFields = requireNullableFields,
        useUnionTypes = useUnionTypes,
        useNullableField = useNullableField,
        includePolymorphicDiscriminator = includePolymorphicDiscriminator,
        strictMode = strictMode,
        allowAdditionalProperties = allowAdditionalProperties,
        definitionNamingStrategy = null,
    )

    // Binary compatibility with callers compiled before allowAdditionalProperties was added
    @Deprecated("Kept for binary compatibility", level = DeprecationLevel.HIDDEN)
    public constructor(
        respectDefaultPresence: Boolean,
        requireNullableFields: Boolean,
        useUnionTypes: Boolean,
        useNullableField: Boolean,
        includePolymorphicDiscriminator: Boolean,
        strictMode: Boolean,
    ) : this(
        respectDefaultPresence = respectDefaultPresence,
        requireNullableFields = requireNullableFields,
        useUnionTypes = useUnionTypes,
        useNullableField = useNullableField,
        includePolymorphicDiscriminator = includePolymorphicDiscriminator,
        strictMode = strictMode,
        allowAdditionalProperties = false,
    )

    init {
        require(!(strictMode && allowAdditionalProperties)) {
            "strictMode requires allowAdditionalProperties = false"
        }
    }

    // Function calling schemas have no `$defs`, so shortDefinitionNames is not carried over.
    override fun withNaming(
        shortDefinitionNames: Boolean,
        strategy: DefinitionNamingStrategy?,
    ): JsonSchemaConfig =
        FunctionCallingSchemaConfig(
            respectDefaultPresence = respectDefaultPresence,
            requireNullableFields = requireNullableFields,
            useUnionTypes = useUnionTypes,
            useNullableField = useNullableField,
            includePolymorphicDiscriminator = includePolymorphicDiscriminator,
            strictMode = strictMode,
            allowAdditionalProperties = allowAdditionalProperties,
            definitionNamingStrategy = strategy,
        )

    public companion object {
        /**
         * Strict configuration for function calling schemas (strict mode enabled).
         *
         * - Strict flag: enabled (`strict: true` in output)
         * - All fields required including nullables
         * - Union type nullable handling: `["string", "null"]`
         */
        public val Strict: FunctionCallingSchemaConfig =
            FunctionCallingSchemaConfig(
                respectDefaultPresence = JsonSchemaConfig.Strict.respectDefaultPresence,
                requireNullableFields = JsonSchemaConfig.Strict.requireNullableFields,
                useUnionTypes = JsonSchemaConfig.Strict.useUnionTypes,
                useNullableField = JsonSchemaConfig.Strict.useNullableField,
                includePolymorphicDiscriminator = JsonSchemaConfig.Strict.includePolymorphicDiscriminator,
                strictMode = true,
            )

        /**
         * Non-strict configuration for function calling schemas.
         *
         * - Strict flag: disabled
         * - Fields without a default or optional marker are required; nullable ones accept `null`
         * - Union type nullable handling
         */
        public val Simple: FunctionCallingSchemaConfig =
            FunctionCallingSchemaConfig(
                respectDefaultPresence = true,
                requireNullableFields = false,
                useUnionTypes = true,
                useNullableField = false,
                includePolymorphicDiscriminator = false,
                strictMode = false,
            )

        /**
         * Compact, permissive configuration for function calling schemas.
         *
         * Mirrors [JsonSchemaConfig.Lenient]: only non-nullable fields without defaults are required,
         * nullable properties carry no null marker, and extra properties are allowed.
         * The strict flag is disabled, so a missing field means `null`. An explicit `null` fails
         * validation, since there is no null marker. Decode with `explicitNulls = false` and
         * `ignoreUnknownKeys = true`.
         */
        public val Lenient: FunctionCallingSchemaConfig =
            FunctionCallingSchemaConfig(
                respectDefaultPresence = JsonSchemaConfig.Lenient.respectDefaultPresence,
                requireNullableFields = JsonSchemaConfig.Lenient.requireNullableFields,
                useUnionTypes = JsonSchemaConfig.Lenient.useUnionTypes,
                useNullableField = JsonSchemaConfig.Lenient.useNullableField,
                includePolymorphicDiscriminator = JsonSchemaConfig.Lenient.includePolymorphicDiscriminator,
                strictMode = false,
                allowAdditionalProperties = JsonSchemaConfig.Lenient.allowAdditionalProperties,
            )

        /**
         * OpenAPI 3.0 flavoured configuration for function calling schemas.
         *
         * Mirrors [JsonSchemaConfig.OpenAPI] (nullable types use `"nullable": true`), except for the
         * OpenAPI polymorphic discriminator, which function calling schemas do not support.
         * The strict flag is disabled. Function calling schemas inline every type, so unlike class
         * schemas they contain no `$defs` or `$ref`.
         */
        public val OpenAPI: FunctionCallingSchemaConfig =
            FunctionCallingSchemaConfig(
                respectDefaultPresence = JsonSchemaConfig.OpenAPI.respectDefaultPresence,
                requireNullableFields = JsonSchemaConfig.OpenAPI.requireNullableFields,
                useUnionTypes = JsonSchemaConfig.OpenAPI.useUnionTypes,
                useNullableField = JsonSchemaConfig.OpenAPI.useNullableField,
                includePolymorphicDiscriminator = JsonSchemaConfig.OpenAPI.includePolymorphicDiscriminator,
                strictMode = false,
                allowAdditionalProperties = JsonSchemaConfig.OpenAPI.allowAdditionalProperties,
            )

        /**
         * Same as [Strict].
         */
        @Deprecated(
            "Ambiguous; use FunctionCallingSchemaConfig.Strict",
            ReplaceWith("FunctionCallingSchemaConfig.Strict"),
            level = DeprecationLevel.WARNING,
        )
        public val Default: FunctionCallingSchemaConfig = Strict
    }
}
