package me.kpavlov.kt.schema.apt

import java.io.StringWriter
import java.net.URI
import java.nio.file.Path
import javax.annotation.processing.Processor
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.ToolProvider

/**
 * Builds in-memory [JavaFileObject]s for compiler tests, inferring the fully qualified
 * name from the source so `javac` can process sources written as strings, and compiles them.
 */
internal object JavaSources {
    fun of(code: String): JavaFileObject {
        val pkg = Regex("""package\s+(\S+);""").find(code)?.groupValues?.get(1) ?: ""
        val cls =
            Regex("""(?:public\s+)?(?:record|class|interface|enum)\s+(\w+)""").find(code)?.groupValues?.get(1)
                ?: error("Cannot infer class name from source:\n$code")
        val fqn = "$pkg.$cls"
        return object : SimpleJavaFileObject(
            URI.create("string:///${fqn.replace('.', '/')}${JavaFileObject.Kind.SOURCE.extension}"),
            JavaFileObject.Kind.SOURCE,
        ) {
            override fun getCharContent(ignoreEncodingErrors: Boolean) = code
        }
    }

    /** Compiles [sources] into [outputDir] with [processor]; throws with javac diagnostics on failure. */
    fun compile(
        sources: List<String>,
        outputDir: Path,
        processor: Processor,
        options: List<String> = emptyList(),
    ) {
        val compiler =
            ToolProvider.getSystemJavaCompiler()
                ?: error("No system Java compiler available — run on JDK, not JRE")
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        val writer = StringWriter()
        val task =
            compiler.getTask(
                writer,
                null,
                diagnostics,
                listOf("-d", outputDir.toFile().absolutePath) + options,
                null,
                sources.map(::of),
            )
        task.setProcessors(listOf(processor))

        if (!task.call()) {
            val messages = diagnostics.diagnostics.joinToString("\n") { it.toString() }
            error(
                """
                |Compilation failed:
                |$messages
                |Compiler output:
                |$writer
                """.trimMargin(),
            )
        }
    }
}
