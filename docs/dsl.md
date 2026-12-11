---
title: JSON Schema DSL
description: Build JSON Schema Draft 2020-12 documents by hand with the type-safe Kotlin DSL in the kt-schema-json module.
menus:
  main:
    name: JSON Schema DSL
    weight: 70
---

# JSON Schema DSL

For manual schema construction, use the [**kt-schema-json**](../kt-schema-json) module.
It provides type-safe Kotlin models compliant with
the [JSON Schema Draft 2020-12](https://json-schema.org/draft/2020-12/schema) specification
and a DSL for building JSON Schema definitions programmatically, with full kotlinx-serialization support.

```kotlin
dependencies {
    implementation("me.kpavlov.kt.schema:kt-schema-json:<version>")
}
```

## Quick Example

<!--- CLEAR -->
<!--- INCLUDE
import me.kpavlov.kt.schema.json.jsonSchema
-->

```kotlin
val schema = jsonSchema {
    property("id") {
        required = true
        string { format = "uuid" }
    }
    property("email") {
        required = true
        string { format = "email" }
    }
    property("age") {
        integer {
            minimum = 0.0
            maximum = 150.0
        }
    }
    // Polymorphic types with discriminators
    property("role") {
        oneOf {
            discriminator(propertyName = "type") {
                "admin" mappedTo "#/definitions/AdminRole"
                "user" mappedTo {
                    property("type") { string { constValue = "user" } }
                    property("permissions") { array { ofString() } }
                }
            }
        }
    }
}
```

<!--- KNIT example-knit-dsl-01.kt -->

## Nullable string enums

To accept JSON `null` for a string enum, include it in both the type union and the enumeration.

<!--- CLEAR -->
<!--- INCLUDE
import io.kotest.assertions.json.shouldEqualJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.kpavlov.kt.schema.json.encodeToString
import me.kpavlov.kt.schema.json.jsonSchema

fun main() {
-->
```kotlin
val schema = jsonSchema {
    property("status") {
        string {
            type = listOf("string", "null")
            enum = listOf("active", "inactive", null)
        }
    }
}
```
<!--- SUFFIX
    val status = Json.parseToJsonElement(schema.encodeToString()).jsonObject
        .getValue("properties").jsonObject.getValue("status")
    status.toString() shouldEqualJson
        """{"type":["string","null"],"enum":["active","inactive",null]}"""
}
-->
<!--- KNIT example-knit-dsl-02.kt -->

`StringPropertyDefinition.enum` exposes the values as `List<String?>?`. The DSL also accepts
`JsonNull` as a list item, and JSON round-trips preserve it as a null value.

## Features

- ✅ Type-safe property definitions (string, number, integer, boolean, array, object, reference)
- ✅ **Polymorphism**: oneOf, anyOf, allOf with elegant discriminator support
- ✅ **Type-safe enums**: Native Kotlin types such as `List<String?>` and `List<Number>`
- ✅ Constraints: required, nullable, enum, const, min/max, format validation
- ✅ Nested schemas and arrays of complex types
- ✅ Full kotlinx-serialization integration
- ✅ Kotlin Multiplatform support

**📖 For comprehensive documentation, see [kt-schema-json/README.md](../kt-schema-json/README.md)** covering:

- Complete DSL reference and type-safe enum API
- Polymorphism patterns (oneOf, anyOf, allOf) with discriminators
- Generic properties with heterogeneous enums
- Working with nested objects and arrays
- Serialization/deserialization examples
- Function calling schema for LLM APIs

## See Also

- [Generated Schemas](generated.md) — the same model, produced from your classes instead of by hand
- [Validation Constraints](constraints.md) — the keywords generators emit from annotations
