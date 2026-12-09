package me.kpavlov.kt.schema.generator.json

import com.networknt.schema.Error
import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion

/** Returns a validator for [schema], a generated JSON Schema document. */
internal fun validatorOf(schema: String): Schema =
    SchemaRegistry
        .withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
        .getSchema(
            // The generated `$id` is relative, so it needs an absolute base to resolve against.
            SchemaLocation.of("https://example.com/schema.json"),
            schema,
            InputFormat.JSON,
        )

/** Returns the validation errors of the JSON [payload]; empty if it is valid. */
internal fun Schema.errorsOf(payload: String): List<Error> = validate(payload, InputFormat.JSON)
