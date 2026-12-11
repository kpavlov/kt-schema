---
title: Configuration
description: Choose a schema preset, customize definition names, and configure which annotations kt-schema recognizes.
menus:
  main:
    name: Configuration
    weight: 60
---

# Configuration

## Schema configuration

The `me.kpavlov.kt.schema.config` processor option selects the schema flavour for both KSP and the Java annotation
processor. Unset, classes use `strict` and KSP function schemas use `FunctionCallingSchemaConfig.Strict`. The value is
a case-insensitive shortcut:

| Value     | Schema                                                                                                                     |
|:----------|:---------------------------------------------------------------------------------------------------------------------------|
| `strict`  | All fields required, nullable types as `["string", "null"]`, `additionalProperties: false`.                                |
| `lenient` | Compact and permissive: only non-nullable fields without defaults are required, no null markers, extra properties allowed. |
| `openapi` | OpenAPI 3.0 flavour: nullable types use `"nullable": true`, `oneOf` schemas carry a `discriminator`.                       |

For OpenAPI 3.0, treat `openapi` output as a starting point. Class schemas retain `$schema`, `$id` and
`$defs`. When embedding them, remove `$schema` and `$id`, move definitions to `components.schemas` under valid
component names, and update references and discriminator mapping targets. Convert unsupported keywords such as
`const` to a single-value `enum`. For a nullable named type, use a nullable variant with an explicit `type`
and `nullable: true` in the same Schema Object. Keep the original definition for properties that require a
non-null value. Function schemas inline their types, so they skip the definition move.
See the [OpenAPI 3.0 Schema Object](https://spec.openapis.org/oas/v3.0.4.html#schema-object).

For OpenAPI 3.1 or later, use a Draft 2020-12 preset such as `strict` for the JSON Schema representation of nulls.
See the [OpenAPI 3.1 Schema Object](https://spec.openapis.org/oas/v3.1.1.html#schema-object).

```kotlin
// KSP
ksp {
    arg("me.kpavlov.kt.schema.config", "lenient")
}

// Java annotation processor
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ame.kpavlov.kt.schema.config=lenient")
}
```

Instead of a shortcut, the value can be the fully qualified name of your own `JsonSchemaConfig` class: a Kotlin
`object`, or a class with a public no-arg constructor. It must be on the processor classpath, i.e. provided by a
`ksp(...)` / `annotationProcessor(...)` dependency. For function schemas (KSP), a plain `JsonSchemaConfig` is copied
into a
`FunctionCallingSchemaConfig` with `strictMode = false`. An unresolvable value fails the build with an error listing the
valid shortcuts.

> [!IMPORTANT]
> `lenient` schemas express `null` as an absent field: a nullable property has no null marker and is never required.
> Nullable collection elements and map values can't be omitted, so they keep an `anyOf` branch with `{"type": "null"}`.
> Serialize payloads with `explicitNulls = false` (e.g. `Json { explicitNulls = false }`), otherwise an explicit
> `null` does not validate.

## Definition names

If two models claim the same definition name, kt-schema tries fallback names so that each `$ref` still points to
the intended type. The naming strategy also supplies the root `$id`.

| Strategy | Preferred name |
|:---------|:---------------|
| `DefinitionNamingStrategy.Qualified` (default) | An explicit annotation name or the fully qualified name. |
| `DefinitionNamingStrategy.Short` | An explicit annotation name or the shortest unique dotted suffix, such as `Payload` or `billing.Payload`. Also selected by `shortDefinitionNames = true`. |

Both built-ins can qualify a clashing explicit name with its sole polymorphic parent, such as `Shape.item`.
When candidates still collide, the root keeps its name if it is in the collision, and other definitions can gain
suffixes such as `_2`. See [how this interacts with discriminator values](generated.md#definition-keys-and-discriminator-values).
The kotlinx.serialization generator skips the built-in `Short` strategy and supports custom strategies.

### Customize the names

Starting in 0.11.0, use the experimental `withDefinitionNamingStrategy` extension when your schema consumers expect specific
identifiers. The strategy returns a non-empty list of non-blank candidates in preference order. Use
`defaultCandidates` as a fallback and treat the context's `id` as opaque.

<!--- CLEAR -->
<!--- INCLUDE
import io.kotest.assertions.json.shouldEqualJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
-->

```kotlin
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import me.kpavlov.kt.schema.generator.core.ExperimentalSchemaGeneratorApi
import me.kpavlov.kt.schema.generator.json.DefinitionNamingStrategy
import me.kpavlov.kt.schema.generator.json.JsonSchemaConfig
import me.kpavlov.kt.schema.generator.json.serialization.SerializationClassJsonSchemaGenerator
import me.kpavlov.kt.schema.generator.json.withDefinitionNamingStrategy

@Serializable
@SerialName("com.example.Address")
data class Address(val city: String)

@Serializable
@SerialName("com.example.Order")
data class Order(val shipping: Address)

@OptIn(ExperimentalSchemaGeneratorApi::class)
fun orderSchema(): String {
    val naming = DefinitionNamingStrategy { type ->
        if (type.defaultCandidates.first() == "com.example.Address") {
            listOf("shipping/Address") + type.defaultCandidates
        } else {
            type.defaultCandidates
        }
    }
    val generator = SerializationClassJsonSchemaGenerator(
        jsonSchemaConfig = JsonSchemaConfig.Default.withDefinitionNamingStrategy(naming),
    )
    return generator.generateSchemaString(Order.serializer().descriptor)
}
```
<!--- SUFFIX

fun main() {
    val schema = Json.parseToJsonElement(orderSchema()).jsonObject
    schema.getValue("properties").toString() shouldEqualJson
        $$"""{"shipping":{"$ref":"#/$defs/shipping~1Address"}}"""
    check("shipping/Address" in schema.getValue($$"$defs").jsonObject)
}
-->
<!--- KNIT example-knit-configuration-01.kt -->

The definition key is `shipping/Address`, so the shipping property references `#/$defs/shipping~1Address`.
The reference escapes the slash as part of a single [JSON Pointer token](https://datatracker.ietf.org/doc/html/rfc6901#section-6).

For KSP or Java APT, pass the strategy through the [custom processor configuration](#schema-configuration).
Function-calling schemas inline types and ignore the definition naming strategy.

## Upgrading from 0.10.0

Review these changes before adopting 0.11.0.

- **Regenerate schemas and review consumers that hard-code identifiers.** Adding a type with a conflicting name
  can change an existing `$defs` key. Reference fragments now escape JSON Pointer tokens and percent-encode
  characters such as spaces and non-ASCII text. The root `$id` is URI-encoded too, so `Order #1` becomes
  `Order%20%231`. Update snapshots, schema registries and external references that depend on the old text.
- **Update nullable enum handling.** A [nullable enum parameter](function-calling.md#nullable-parameters) now
  lists JSON `null` in `enum` when the schema represents explicit nulls. If you read
  `StringPropertyDefinition.enum`, handle nullable elements in its new `List<String?>?` type.
  See the [DSL example](dsl.md#nullable-string-enums).
- **Rebuild affected non-JVM binaries.** Recompile Native, JS and Wasm code compiled against the old
  six-parameter constructors of `JsonSchemaConfig` or `FunctionCallingSchemaConfig`.

See the [changelog](../CHANGELOG.md) for all changes and serialization edge cases.

## Multi-Framework Annotation Support

**You don't need to change your existing code!**

kt-schema recognizes description annotations from multiple frameworks by their **simple name**, allowing you to
generate schemas from code that uses annotations from other libraries.

### Supported Annotations

The library automatically recognizes these description annotations by default:

| Annotation                                                 | Simple Name               | Library/Framework | Example                               |
|------------------------------------------------------------|---------------------------|-------------------|---------------------------------------|
| `me.kpavlov.kt.schema.Description`                         | `Description`             | kt-schema         | `@Description("User name")`           |
| `ai.koog.agents.core.tools.annotations.LLMDescription`     | `LLMDescription`          | Koog AI agents    | `@LLMDescription("Query text")`       |
| `com.fasterxml.jackson.annotation.JsonPropertyDescription` | `JsonPropertyDescription` | Jackson           | `@JsonPropertyDescription("Email")`   |
| `com.fasterxml.jackson.annotation.JsonClassDescription`    | `JsonClassDescription`    | Jackson           | `@JsonClassDescription("User model")` |
| `dev.langchain4j.model.output.structured.P`                | `P`                       | LangChain4j       | `@P("Search query")`                  |

Beyond descriptions, kt-schema also recognizes **name overrides** and **ignore markers** by default:

**Name overrides** — matched by **fully qualified name** (case-sensitive):

| Annotation                                      | Maps to                                                        |
|-------------------------------------------------|----------------------------------------------------------------|
| `com.fasterxml.jackson.annotation.JsonProperty` | property **name** in `properties`/`required`                   |
| `com.fasterxml.jackson.annotation.JsonTypeName` | polymorphic subtype name (`$defs` key + discriminator `const`) |

**Ignore markers** — matched by **simple name** (case-insensitive), regardless of package:

| Annotation                 | Maps to                                     |
|----------------------------|---------------------------------------------|
| `JsonIgnore` (any package) | excludes the property/field from the schema |

**Default values** — matched by **fully qualified name** (case-sensitive); mainly useful for the KSP and Java APT
processors, which can't evaluate a real Kotlin/Java default-value expression at compile time:

| Annotation                                                       | Maps to                                                                                                    |
|------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------|
| `com.fasterxml.jackson.annotation.JsonEnumDefaultValue`          | the enum constant it's placed on becomes that enum type's `default` (on the enum's own schema, in `$defs`) |
| `com.fasterxml.jackson.annotation.JsonProperty(defaultValue=..)` | the property's default value, internally                                                                   |

> [!NOTE]
> The `@JsonEnumDefaultValue`-derived `default` always appears in the generated output, since it's a property of
> the enum's own schema. `@JsonProperty(defaultValue = "...")` is recognized and populates the property internally,
> but doesn't appear in — or exclude the property from `required` in — the KSP/APT processors' standard generated
> resource, since both mark every property required regardless of default presence. It does apply when building a
> schema through `TypeGraphToJsonSchemaTransformer` with a non-strict `JsonSchemaConfig` yourself.

### How It Works

Each annotation category (description, name-override, ignore) is configured with its own list of recognized names.
Within a list, entries containing a dot are matched **case-sensitively** against the fully qualified name; entries
without a dot are matched **case-insensitively** against the simple name. This means:

- ✅ No code changes needed to generate schemas from existing annotated classes
- ✅ Can migrate between annotation libraries without modifying code
- ✅ Generate schemas for third-party code that uses different annotations
- ✅ Use your preferred annotation library while still getting schema generation

> [!NOTE]
> Multi-framework annotation recognition applies to the **KSP processor**, the **Java APT processor**
> (via `AptIntrospectionContext`, which recognizes the same Jackson defaults), and **reflection-based generators**.
> The serialization-based generator (`SerializationClassJsonSchemaGenerator`) can only access annotations marked
> with `@SerialInfo` — see [Custom description extraction](serializable.md#custom-description-extraction) for
details.

### Customizing Annotation Detection

Annotation detection is configurable via `kt-schema.properties` loaded from the classpath.
The configuration file is **optional** — if not provided or fails to load, the library uses sensible defaults.

#### Default Configuration

By default, the library recognizes:

**Description annotations**: Description, LLMDescription, JsonPropertyDescription, JsonClassDescription, P **Description
attributes**: value, description **Ignore annotations**: SchemaIgnore, SerialSchemaIgnore, JsonIgnoreType, JsonIgnore
**Name-override annotations**: kotlinx.serialization.SerialName, com.fasterxml.jackson.annotation.JsonProperty,
com.fasterxml.jackson.annotation.JsonTypeName **Name-override attributes**: value **Enum-default annotations**:
com.fasterxml.jackson.annotation.JsonEnumDefaultValue **Default-value annotations**:
com.fasterxml.jackson.annotation.JsonProperty **Default-value attributes**: defaultValue **Discriminator annotations**:
kotlinx.serialization.json.JsonClassDiscriminator, com.fasterxml.jackson.annotation.JsonTypeInfo **Discriminator
attributes**: discriminator, property

> [!NOTE]
> Annotation names containing a dot (e.g., `kotlinx.serialization.SerialName`) are matched
> **case-sensitively** against the annotation's fully qualified name. Names without a dot
> are matched **case-insensitively** by simple name.

#### Adding Custom Annotations

To customize, place `kt-schema.properties` in your project's resources:

```properties
# Add your custom annotations to the defaults
introspector.annotations.description.names=Description,MyCustomAnnotation,DocString
introspector.annotations.description.attributes=value,description,text
# Name-override annotations (use FQN for precise matching)
introspector.annotations.name.names=kotlinx.serialization.SerialName
introspector.annotations.name.attributes=value
# Default-value annotations (use FQN for precise matching)
introspector.annotations.enumDefault.names=com.fasterxml.jackson.annotation.JsonEnumDefaultValue
introspector.annotations.defaultValue.names=com.fasterxml.jackson.annotation.JsonProperty
introspector.annotations.defaultValue.attributes=defaultValue
# Validation constraint annotations, mapped by simple name (Min, Max, Size, Pattern, ...)
introspector.annotations.constraint.names=jakarta.validation.constraints.*,javax.validation.constraints.*
# Polymorphic discriminator property name (reflection and KSP front ends; defaults to "type")
introspector.annotations.discriminator.names=kotlinx.serialization.json.JsonClassDiscriminator,com.fasterxml.jackson.annotation.JsonTypeInfo
introspector.annotations.discriminator.attributes=discriminator,property
```

**Note**: The library falls back to built-in defaults if the configuration file is missing or cannot be loaded.

#### Example: Adding Support for a Custom Framework

```kotlin
// Your custom annotation
package com.mycompany.annotations

annotation class ApiDoc(val text: String)

// Usage in your models
@ApiDoc(text = "Customer profile information")
data class Customer(
    @ApiDoc(text = "Unique customer identifier")
    val id: Long,
    val name: String
)
```

Update `kt-schema.properties`:

```properties
introspector.annotations.description.names=Description,ApiDoc
introspector.annotations.description.attributes=value,description,text
```

Now the schema generator will recognize `@ApiDoc` and extract descriptions from its `text` parameter.

### Example: Reusing Jackson Annotations

If your project already uses Jackson for JSON serialization, you can generate schemas from existing Jackson-annotated
classes without any modifications. This is particularly useful for REST APIs and Spring Boot applications where Jackson
annotations are already present.

<!--- CLEAR -->
<!--- INCLUDE
import me.kpavlov.kt.schema.generator.json.ReflectionClassJsonSchemaGenerator

annotation class JsonClassDescription(val value: String)
annotation class JsonPropertyDescription(val value: String)
-->

```kotlin
// Existing code with Jackson annotations - NO CHANGES NEEDED!
@JsonClassDescription("Customer profile data")
data class Customer(
    @JsonPropertyDescription("Unique customer ID")
    val id: Long,

    @JsonPropertyDescription("Full name")
    val name: String,

    @JsonPropertyDescription("Contact email")
    val email: String
)

// Generate JSON schema without modifying the code
val generator = me.kpavlov.kt.schema.generator.json.ReflectionClassJsonSchemaGenerator.Default
val schema = generator.generateSchema(Customer::class)

// Schema includes all Jackson descriptions!
```

<!--- KNIT example-knit-configuration-02.kt -->

### Example: LangChain4j Integration

LangChain4j uses the `@P` annotation for parameter descriptions in AI function calling. The library recognizes these
annotations automatically, enabling seamless integration with existing LangChain4j codebases.

<!--- CLEAR -->
<!--- INCLUDE
import me.kpavlov.kt.schema.generator.json.ReflectionFunctionCallingSchemaGenerator

annotation class P(val value: String)
-->

```kotlin
// Code using LangChain4j annotations
data class SearchQuery(
    @P("Search terms")
    val query: String,

    @P("Maximum results to return")
    val limit: Int = 10
)

// Generate schema for LLM function calling
val generator = ReflectionFunctionCallingSchemaGenerator.Default
val schema = generator.generateSchema(SearchQuery::class.constructors.first())
```

<!--- KNIT example-knit-configuration-03.kt -->

### Example: Koog AI Agents

Koog AI framework uses `@LLMDescription` for documenting agent tools and parameters. The library supports both the
verbose `description =` syntax and the shorthand form, making migration from Koog straightforward.

<!--- CLEAR -->
<!--- INCLUDE
import me.kpavlov.kt.schema.Schema

annotation class LLMDescription(val value: String = "", val description: String = "")
-->

```kotlin
@LLMDescription(description = "Product with pricing information")
@Schema
data class Product(
    @LLMDescription(description = "Product identifier")
    val id: Long,

    @LLMDescription("Product name")
    val name: String,

    @LLMDescription("Unit price")
    val price: Double,
)
```

<!--- KNIT example-knit-configuration-04.kt -->

### Precedence Rules

If multiple description annotations are present on the same element, the **first matching annotation in source-code
order** wins. There is no special priority for `@Description` over other recognized annotations — whichever recognized
annotation appears first on the declaration is used.

**Tip**: For predictability, place only one description annotation per element. If you use `@Description` from
kotlinx-schema alongside another recognized annotation, put `@Description` first in source order to ensure it wins.

## See Also

- [KSP Configuration Guide](ksp.md) and [Java Annotation Processor Guide](apt.md) — where the `config` option is set
- [Validation Constraints](constraints.md) — constraint annotation packages are configured the same way
- [Serialization-Based Schema Generation](serializable.md#configuration) — `JsonSchemaConfig` presets at runtime
